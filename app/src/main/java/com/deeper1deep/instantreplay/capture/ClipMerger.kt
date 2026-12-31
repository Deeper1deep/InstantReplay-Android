package com.deeper1deep.instantreplay.capture

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import androidx.media3.common.MediaItem
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import com.deeper1deep.instantreplay.util.AppLog
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Joins saved clips (in the order given). Originals are never modified. */
object ClipMerger {
    sealed interface Result {
        data class Ok(val file: File, val lossless: Boolean, val audioDropped: Boolean) : Result
        data class Fail(val reason: String) : Result
    }

    data class Info(
        val width: Int, val height: Int, val hasAudio: Boolean, val csd: List<ByteArray>, val durationMs: Long,
        val videoMime: String = "", val profile: Int = -1, val frameRate: Int = -1,
        val audioMime: String = "", val sampleRate: Int = -1, val channels: Int = -1, val audioCsd: List<ByteArray> = emptyList(),
    )

    /** Pure rule: clips may only be joined when their frame sizes are identical (no black bars, no stretching). */
    fun sameSize(infos: List<Info>) = infos.map { it.width to it.height }.distinct().size == 1

    /**
     * Stream-copy is only safe when every clip carries identical codec setup data and the same audio layout:
     * video MIME, profile, frame rate (±1 fps), SPS/PPS, and audio MIME, sample rate, channels and codec config.
     */
    fun canCopyStreams(infos: List<Info>): Boolean {
        fun same(f: (Info) -> Any?) = infos.map(f).distinct().size == 1
        val rates = infos.map { it.frameRate }.filter { it > 0 }
        return same { i -> i.csd.map { it.toList() } } && same { it.hasAudio } && same { it.videoMime } && same { it.profile } &&
            (rates.isEmpty() || rates.max() - rates.min() <= 1) &&
            same { it.audioMime } && same { it.sampleRate } && same { it.channels } && same { i -> i.audioCsd.map { it.toList() } }
    }

    /** Why a lossless join is not possible, for the log; null when it is. */
    fun whyNotLossless(infos: List<Info>): String? = when {
        canCopyStreams(infos) -> null
        infos.map { it.videoMime }.distinct().size > 1 -> "different video codecs"
        infos.map { it.profile }.distinct().size > 1 -> "different video profiles"
        infos.map { it.hasAudio }.distinct().size > 1 -> "some clips have no audio"
        infos.map { it.audioMime to (it.sampleRate to it.channels) }.distinct().size > 1 -> "different audio formats"
        else -> "different codec setup data"
    }

    fun inspect(file: File): Info? = runCatching {
        val r = MediaMetadataRetriever()
        val (w, h, dur) = try {
            r.setDataSource(file.absolutePath)
            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            var ww = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)!!.toInt()
            var hh = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)!!.toInt()
            if (rot == 90 || rot == 270) { val t = ww; ww = hh; hh = t }
            Triple(ww, hh, r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L)
        } finally { r.release() }
        val ex = MediaExtractor()
        try {
            ex.setDataSource(file.absolutePath)
            var audio = false; val csd = ArrayList<ByteArray>(); val acsd = ArrayList<ByteArray>()
            var vMime = ""; var profile = -1; var fps = -1; var aMime = ""; var rate = -1; var ch = -1
            fun bytes(f: MediaFormat, k: String) = f.getByteBuffer(k)?.let { b -> val c = b.duplicate(); ByteArray(c.remaining()).also { a -> c.get(a) } }
            for (t in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(t); val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/") && !audio) {
                    audio = true; aMime = mime
                    if (f.containsKey(MediaFormat.KEY_SAMPLE_RATE)) rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    if (f.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) ch = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    bytes(f, "csd-0")?.let { acsd.add(it) }
                }
                if (mime.startsWith("video/") && vMime.isEmpty()) {
                    vMime = mime
                    if (f.containsKey(MediaFormat.KEY_PROFILE)) profile = f.getInteger(MediaFormat.KEY_PROFILE)
                    if (f.containsKey(MediaFormat.KEY_FRAME_RATE)) fps = runCatching { f.getInteger(MediaFormat.KEY_FRAME_RATE) }.getOrDefault(-1)
                    listOf("csd-0", "csd-1").forEach { k -> bytes(f, k)?.let { csd.add(it) } }
                }
            }
            Info(w, h, audio, csd, dur, vMime, profile, fps, aMime, rate, ch, acsd)
        } finally { ex.release() }
    }.getOrNull()

    fun merge(context: Context, files: List<File>, dst: File): Result {
        if (files.size < 2) return Result.Fail("Pick at least two clips.")
        val infos = files.map { inspect(it) ?: return Result.Fail("Could not read ${it.name}.") }
        if (!sameSize(infos)) return Result.Fail("These clips have different frame sizes (for example portrait and landscape). They can’t be joined without black bars or stretching.")
        dst.parentFile?.mkdirs()
        AppLog.i("Merge", "lossless merge ${whyNotLossless(infos)?.let { "not possible: $it" } ?: "possible"}")
        if (canCopyStreams(infos)) {
            val segs = files.zip(infos).map { (f, i) -> Segment(f, 0L, i.durationMs) }
            val out = runCatching { ReplaySaver.save(ReplayPlan(segs, 0L), dst) }.onFailure { AppLog.w("Merge", "lossless merge failed", it) }.getOrNull()
            if (out != null && out.length() > 0) { AppLog.i("Merge", "lossless merge of ${files.size} clips"); return Result.Ok(out, lossless = true, audioDropped = false) }
            // ReplaySaver writes via temp+rename and never overwrites, so dst may be a
            // pre-existing clip here: do not delete it. Fall through to re-encode.
        }
        val dropAudio = infos.map { it.hasAudio }.distinct().size > 1
        val out = reencode(context, files, dst, dropAudio) ?: return Result.Fail("Merging failed. Your original clips were not changed.")
        AppLog.i("Merge", "re-encoded merge of ${files.size} clips, audioDropped=$dropAudio")
        return Result.Ok(out, lossless = false, audioDropped = dropAudio)
    }

    private fun reencode(context: Context, files: List<File>, dst: File, removeAudio: Boolean): File? {
        // Write under a temp name so a half-written merge never appears in the library;
        // renamed to the final name only after the export completes.
        val tmp = File(dst.parentFile, dst.nameWithoutExtension + ".merge.tmp.mp4")
        tmp.delete()
        val latch = CountDownLatch(1)
        var ok = false
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            try {
                val items = files.map { f ->
                    EditedMediaItem.Builder(MediaItem.fromUri(android.net.Uri.fromFile(f))).setRemoveAudio(removeAudio).build()
                }
                val comp = Composition.Builder(EditedMediaItemSequence(items)).build()
                Transformer.Builder(context.applicationContext)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) { ok = true; latch.countDown() }
                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                            AppLog.w("Merge", "transformer error", exportException); latch.countDown()
                        }
                    }).build().start(comp, tmp.absolutePath)
            } catch (t: Throwable) { AppLog.w("Merge", "transformer start failed", t); latch.countDown() }
        }
        if (!latch.await(15, TimeUnit.MINUTES) || !ok || !tmp.exists() || tmp.length() == 0L) { tmp.delete(); return null }
        var target = dst; var n = 1
        while (target.exists()) { target = File(dst.parentFile, dst.nameWithoutExtension + "_" + n + ".mp4"); n++ }
        return if (tmp.renameTo(target)) target else { tmp.delete(); null }
    }
}
