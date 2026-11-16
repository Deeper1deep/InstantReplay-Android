package com.deeper1deep.instantreplay.capture

import android.content.Context
import android.media.MediaMetadataRetriever
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.Effect
import androidx.media3.effect.Crop
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.deeper1deep.instantreplay.util.AppLog
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Size / bitrate of a clip as the viewer sees it (rotation metadata already applied). */
data class VideoInfo(val width: Int, val height: Int, val bitrate: Int, val durationMs: Long) {
    companion object {
        fun read(f: File): VideoInfo? = runCatching {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(f.absolutePath)
                val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                var w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: return null
                var h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: return null
                if (rot == 90 || rot == 270) { val t = w; w = h; h = t }
                val br = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull() ?: 0
                val d = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                VideoInfo(w, h, br, d)
            } finally { r.release() }
        }.getOrNull()
    }
}

/** Re-encoding export of a trimmed / cropped / rotated copy with progress and cancel. Never touches the source file. */
object EditExporter {
    private const val TAG = "EditExport"

    class Job { internal val cancelled = AtomicBoolean(false); fun cancel() { cancelled.set(true) } }

    /** Video effects for [s]: rotate first, then crop in the rotated frame (the crop rectangle is in displayed coordinates). */
    fun effects(s: EditState, dispW: Int, dispH: Int): List<Effect> {
        val out = ArrayList<Effect>()
        val q = ((s.quarterTurns % 4) + 4) % 4
        // Media3 rotates counter-clockwise; our quarter turns are clockwise.
        if (q != 0) out += ScaleAndRotateTransformation.Builder().setRotationDegrees(((4 - q) * 90).toFloat()).build()
        val px = CropMath.toPixels(s.crop, dispW, dispH)
        if (!CropMath.isFull(px, dispW, dispH)) { val n = CropMath.toNdc(px, dispW, dispH); out += Crop(n[0], n[1], n[2], n[3]) }
        return out
    }

    /**
     * Blocking: call from a background thread. Returns [dst] on success, null on failure or cancel.
     * [onProgress] receives 0..100 (called on a background thread).
     */
    fun export(context: Context, src: File, dst: File, s: EditState, info: VideoInfo, job: Job, onProgress: (Int) -> Unit): File? {
        dst.delete(); dst.parentFile?.mkdirs()
        // Frame size at crop time = source size after our own rotation.
        val (cw, ch) = CropMath.displaySize(info.width, info.height, s.quarterTurns)
        val latch = CountDownLatch(1)
        var ok = false
        val main = Handler(Looper.getMainLooper())
        var transformer: Transformer? = null
        val poll = object : Runnable {
            override fun run() {
                val t = transformer ?: return
                if (job.cancelled.get()) { runCatching { t.cancel() }; latch.countDown(); return }
                val h = ProgressHolder()
                if (t.getProgress(h) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(h.progress.coerceIn(0, 100))
                if (latch.count > 0) main.postDelayed(this, 250)
            }
        }
        main.post {
            try {
                val clip = MediaItem.ClippingConfiguration.Builder().setStartPositionMs(s.trimStart).setEndPositionMs(s.trimEnd).build()
                val item = EditedMediaItem.Builder(MediaItem.Builder().setUri(android.net.Uri.fromFile(src)).setClippingConfiguration(clip).build())
                    .setRemoveAudio(s.mute)
                    .setEffects(Effects(emptyList<AudioProcessor>(), effects(s, cw, ch)))
                    .build()
                val b = Transformer.Builder(context.applicationContext)
                if (info.bitrate > 0) {
                    // Keep roughly the source's bits-per-pixel so quality is not visibly reduced.
                    val outPx = CropMath.toPixels(s.crop, cw, ch).let { it.width.toLong() * it.height }
                    val srcPx = info.width.toLong() * info.height
                    val target = (info.bitrate.toLong() * outPx / srcPx).coerceIn(1_500_000L, 40_000_000L).toInt()
                    b.setEncoderFactory(DefaultEncoderFactory.Builder(context.applicationContext)
                        .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(target).build()).build())
                }
                val t = b.addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) { ok = true; latch.countDown() }
                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        AppLog.w(TAG, "export failed", exportException); latch.countDown()
                    }
                }).build()
                transformer = t
                t.start(item, dst.absolutePath)
                main.postDelayed(poll, 250)
            } catch (t: Throwable) { AppLog.w(TAG, "export setup failed", t); latch.countDown() }
        }
        val finished = latch.await(30, TimeUnit.MINUTES)
        main.removeCallbacks(poll)
        if (!finished || job.cancelled.get() || !ok || !dst.exists() || dst.length() == 0L) {
            if (!finished) main.post { runCatching { transformer?.cancel() } }
            dst.delete(); return null
        }
        onProgress(100)
        return dst
    }

    /** True when [out] has the pixel shape the preview promised (aspect within 1.5 %). */
    fun matchesPlan(out: File, s: EditState, info: VideoInfo): Boolean {
        val got = VideoInfo.read(out) ?: return false
        val (cw, ch) = CropMath.displaySize(info.width, info.height, s.quarterTurns)
        val px = CropMath.toPixels(s.crop, cw, ch)
        val want = px.width.toDouble() / px.height; val have = got.width.toDouble() / got.height
        val ok = abs(want - have) / want <= 0.015
        if (!ok) AppLog.w(TAG, "output ${got.width}x${got.height} does not match plan ${px.width}x${px.height}")
        return ok
    }
    private fun abs(d: Double) = if (d < 0) -d else d
}
