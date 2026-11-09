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

    data class Info(val width: Int, val height: Int, val hasAudio: Boolean, val csd: List<ByteArray>, val durationMs: Long)

    /** Pure rule: clips may only be joined when their frame sizes are identical (no black bars, no stretching). */
    fun sameSize(infos: List<Info>) = infos.map { it.width to it.height }.distinct().size == 1

    /** Stream-copy is only safe when every clip carries identical codec setup data and the same audio layout. */
    fun canCopyStreams(infos: List<Info>) =
        infos.map { i -> i.csd.map { it.toList() } }.distinct().size == 1 && infos.map { it.hasAudio }.distinct().size == 1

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
            var audio = false; val csd = ArrayList<ByteArray>()
            for (t in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(t); val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) audio = true
                if (mime.startsWith("video/")) listOf("csd-0", "csd-1").forEach { k ->
                    f.getByteBuffer(k)?.let { b -> val c = b.duplicate(); val arr = ByteArray(c.remaining()); c.get(arr); csd.add(arr) }
                }
            }
            Info(w, h, audio, csd, dur)
        } finally { ex.release() }
    }.getOrNull()

    fun merge(context: Context, files: List<File>, dst: File): Result {
        if (files.size < 2) return Result.Fail("Pick at least two clips.")
        val infos = files.map { inspect(it) ?: return Result.Fail("Could not read ${it.name}.") }
        if (!sameSize(infos)) return Result.Fail("These clips have different frame sizes (for example portrait and landscape). They can’t be joined without black bars or stretching.")
        dst.parentFile?.mkdirs()
        if (canCopyStreams(infos)) {
            val segs = files.zip(infos).map { (f, i) -> Segment(f, 0L, i.durationMs) }
            val out = runCatching { ReplaySaver.save(ReplayPlan(segs, 0L), dst) }.onFailure { AppLog.w("Merge", "lossless merge failed", it) }.getOrNull()
            if (out != null && out.length() > 0) { AppLog.i("Merge", "lossless merge of ${files.size} clips"); return Result.Ok(out, lossless = true, audioDropped = false) }
            dst.delete()
        }
        val dropAudio = infos.map { it.hasAudio }.distinct().size > 1
        val out = reencode(context, files, dst, dropAudio) ?: return Result.Fail("Merging failed. Your original clips were not changed.")
        AppLog.i("Merge", "re-encoded merge of ${files.size} clips, audioDropped=$dropAudio")
        return Result.Ok(out, lossless = false, audioDropped = dropAudio)
    }

    private fun reencode(context: Context, files: List<File>, dst: File, removeAudio: Boolean): File? {
        dst.delete()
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
                    }).build().start(comp, dst.absolutePath)
            } catch (t: Throwable) { AppLog.w("Merge", "transformer start failed", t); latch.countDown() }
        }
        if (!latch.await(15, TimeUnit.MINUTES) || !ok || !dst.exists() || dst.length() == 0L) { dst.delete(); return null }
        return dst
    }
}
