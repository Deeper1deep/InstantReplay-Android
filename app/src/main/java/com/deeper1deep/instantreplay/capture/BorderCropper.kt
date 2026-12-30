package com.deeper1deep.instantreplay.capture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.MediaMetadataRetriever
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.effect.Crop
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import com.deeper1deep.instantreplay.data.ClipMetaStore
import com.deeper1deep.instantreplay.util.AppLog
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Detects black bars in a saved clip and (optionally) writes a cropped copy. The rolling buffer is never touched. */
object BorderCropper {
    private const val TAG = "BorderCrop"
    private const val SAMPLES = 14
    private const val ANALYSIS_LONG_SIDE = 480

    data class Detection(val rect: CropRect, val videoWidth: Int, val videoHeight: Int, val removedFraction: Double)

    sealed interface Detect {
        data class Found(val d: Detection) : Detect
        data class None(val reason: String) : Detect
    }

    sealed interface Outcome {
        data class Cropped(val file: File, val replacedOriginal: Boolean, val removedFraction: Double) : Outcome
        data class Unchanged(val reason: String) : Outcome
        data class Failed(val reason: String) : Outcome
    }

    private fun videoSize(r: MediaMetadataRetriever): Triple<Int, Int, Long>? {
        val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        var w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: return null
        var h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: return null
        if (rot == 90 || rot == 270) { val t = w; w = h; h = t }
        val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: return null
        return Triple(w, h, dur)
    }

    private fun toLuma(b: Bitmap): LumaFrame {
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        val out = ByteArray(px.size)
        for (i in px.indices) {
            val c = px[i]
            out[i] = (((c shr 16 and 0xFF) * 299 + (c shr 8 and 0xFF) * 587 + (c and 0xFF) * 114) / 1000).toByte()
        }
        return LumaFrame(b.width, b.height, out)
    }

    /** Samples frames across the whole clip (not just one) and analyses them. Call from a background thread. */
    fun detect(file: File): Detect = try {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(file.absolutePath)
            val (vw, vh, durMs) = videoSize(r) ?: return Detect.None("Could not read the video size.")
            val scale = ANALYSIS_LONG_SIDE.toDouble() / maxOf(vw, vh)
            val sw = maxOf(16, (vw * scale).toInt()); val sh = maxOf(16, (vh * scale).toInt())
            val frames = ArrayList<LumaFrame>()
            for (i in 0 until SAMPLES) {
                val tUs = ((i + 0.5) / SAMPLES * durMs * 1000).toLong()
                val bmp = r.getScaledFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, sw, sh) ?: continue
                frames += toLuma(bmp); bmp.recycle()
            }
            when (val res = BorderAnalyzer.analyze(frames)) {
                is BorderAnalyzer.Result.Keep -> Detect.None(res.reason)
                is BorderAnalyzer.Result.Crop -> {
                    val fw = frames[0].width; val fh = frames[0].height
                    val full = BorderAnalyzer.scaleOutward(res.rect, fw, fh, vw, vh)
                    val removed = 1.0 - (full.width.toDouble() * full.height) / (vw.toDouble() * vh)
                    if (removed < 0.02) Detect.None("no black borders") else Detect.Found(Detection(full, vw, vh, removed))
                }
            }
        } finally { r.release() }
    } catch (t: Throwable) {
        AppLog.w(TAG, "detect failed for ${file.name}", t); Detect.None("Could not analyse the video.")
    }

    /** Middle frame of the clip: [before] with the crop outlined, and [after] cropped. For the preview dialog. */
    fun previewFrames(file: File, d: Detection): Pair<Bitmap, Bitmap>? = runCatching {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(file.absolutePath)
            val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val scale = 720.0 / maxOf(d.videoWidth, d.videoHeight)
            val sw = (d.videoWidth * scale).toInt(); val sh = (d.videoHeight * scale).toInt()
            val bmp = r.getScaledFrameAtTime(dur * 500, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, sw, sh) ?: return null
            val rc = BorderAnalyzer.scaleOutward(d.rect, d.videoWidth, d.videoHeight, bmp.width, bmp.height)
            val after = Bitmap.createBitmap(bmp, rc.left, rc.top, rc.width.coerceAtLeast(1), rc.height.coerceAtLeast(1))
            val before = bmp.copy(Bitmap.Config.ARGB_8888, true)
            val p = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 4f; color = Color.parseColor("#2BE4A0") }
            Canvas(before).drawRect(rc.left.toFloat(), rc.top.toFloat(), rc.right.toFloat(), rc.bottom.toFloat(), p)
            before to after
        } finally { r.release() }
    }.getOrNull()

    /** Writes [src] cropped to [d] into [dst] (re-encode; audio is carried over). Blocks; call from a background thread. */
    private fun encode(context: Context, src: File, dst: File, d: Detection): Boolean {
        dst.delete(); dst.parentFile?.mkdirs()
        val latch = CountDownLatch(1)
        var ok = false
        Handler(Looper.getMainLooper()).post {
            try {
                val rc = d.rect
                val left = -1f + 2f * rc.left / d.videoWidth; val right = -1f + 2f * rc.right / d.videoWidth
                val top = 1f - 2f * rc.top / d.videoHeight; val bottom = 1f - 2f * rc.bottom / d.videoHeight
                val item = EditedMediaItem.Builder(MediaItem.fromUri(android.net.Uri.fromFile(src)))
                    .setEffects(Effects(emptyList(), listOf(Crop(left, right, bottom, top))))
                    .build()
                Transformer.Builder(context.applicationContext)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) { ok = true; latch.countDown() }
                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                            AppLog.w(TAG, "crop export failed", exportException); latch.countDown()
                        }
                    }).build().start(item, dst.absolutePath)
            } catch (t: Throwable) { AppLog.w(TAG, "crop setup failed", t); latch.countDown() }
        }
        if (!latch.await(15, TimeUnit.MINUTES) || !ok || !dst.exists() || dst.length() == 0L) { dst.delete(); return false }
        return true
    }

    /** True when [out] looks like [src] cropped to [d]: same length, right picture shape, audio kept. */
    private fun verify(src: File, out: File, d: Detection): Boolean = runCatching {
        val a = MediaMetadataRetriever(); val b = MediaMetadataRetriever()
        try {
            a.setDataSource(src.absolutePath); b.setDataSource(out.absolutePath)
            val (_, _, durA) = videoSize(a)!!; val (ow, oh, durB) = videoSize(b)!!
            val okDur = kotlin.math.abs(durA - durB) <= maxOf(500L, durA / 50)
            val wantAspect = d.rect.width.toDouble() / d.rect.height; val gotAspect = ow.toDouble() / oh
            val okShape = kotlin.math.abs(wantAspect - gotAspect) / wantAspect <= 0.01 && ow <= d.videoWidth && oh <= d.videoHeight
            val okAudio = ClipTrimmer.hasAudio(src) == ClipTrimmer.hasAudio(out)
            if (!okDur || !okShape || !okAudio) AppLog.w(TAG, "verify failed dur=$okDur shape=$okShape(${ow}x$oh vs ${d.rect.width}x${d.rect.height}) audio=$okAudio")
            okDur && okShape && okAudio
        } finally { a.release(); b.release() }
    }.getOrDefault(false)

    private fun uniqueSibling(src: File): File {
        var f = File(src.parentFile, src.nameWithoutExtension + "_cropped.mp4"); var i = 2
        while (f.exists()) { f = File(src.parentFile, src.nameWithoutExtension + "_cropped$i.mp4"); i++ }
        return f
    }

    /** Applies a detection to [file]. The original is kept unless [keepOriginal] is false AND the new file verified. */
    fun apply(context: Context, file: File, d: Detection, keepOriginal: Boolean): Outcome {
        if (file.parentFile!!.usableSpace < file.length() * 2 + 50L * 1024 * 1024) return Outcome.Failed("Not enough storage space.")
        val tmp = File(context.cacheDir, "borders/${file.nameWithoutExtension}.tmp.mp4")
        try {
            if (!encode(context, file, tmp, d)) return Outcome.Failed("Cropping failed. Your original video was not changed.")
            if (!verify(file, tmp, d)) { tmp.delete(); return Outcome.Failed("The cropped video did not pass the check. Your original video was not changed.") }
            return if (keepOriginal) {
                val dst = uniqueSibling(file)
                if (!moveFile(tmp, dst)) return Outcome.Failed("Could not save the cropped video.")
                runCatching { val store = ClipMetaStore.of(context); store.get(file.name).tags.forEach { store.addTag(listOf(dst.name), it) } }
                Outcome.Cropped(dst, false, d.removedFraction)
            } else {
                // Backup sits next to the clip (filesDir), never in cache: cache can be purged
                // by the system, and this is the only copy of the original during the swap.
                // TempCleaner restores it if the process dies mid-swap.
                val bak = File(file.parentFile, file.name + ".bak")
                if (!moveFile(file, bak)) return Outcome.Failed("Could not replace the original.")
                if (!moveFile(tmp, file)) { moveFile(bak, file); return Outcome.Failed("Could not replace the original. It was restored.") }
                bak.delete()
                Outcome.Cropped(file, true, d.removedFraction)
            }
        } catch (t: Throwable) {
            AppLog.w(TAG, "apply failed", t); tmp.delete()
            return Outcome.Failed("Cropping failed. Your original video was not changed.")
        }
    }

    private fun moveFile(from: File, to: File): Boolean {
        to.parentFile?.mkdirs()
        if (from.renameTo(to)) return true
        return runCatching { from.copyTo(to, overwrite = true); from.delete(); true }.getOrDefault(false)
    }

    /** Detect + apply in one go (used for automatic cropping after a quick save). */
    fun process(context: Context, file: File, keepOriginal: Boolean): Outcome = when (val d = detect(file)) {
        is Detect.None -> Outcome.Unchanged(d.reason)
        is Detect.Found -> apply(context, file, d.d, keepOriginal)
    }
}
