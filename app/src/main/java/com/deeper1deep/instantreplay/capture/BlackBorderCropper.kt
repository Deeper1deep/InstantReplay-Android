package com.deeper1deep.instantreplay.capture

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.effect.Crop
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Detects stable, near-black outer bars on several frames and crops only the saved export.
 * The rolling buffer and original source file are never modified unless export succeeds.
 */
object BlackBorderCropper {
    private const val TAG = "BlackBorderCropper"
    private const val ANALYSIS_WIDTH = 240
    private const val BLACK_LUMA = 22
    private const val MAX_WAIT_MINUTES = 3L

    private data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int, val width: Int, val height: Int)

    fun crop(context: Context, src: File): File? {
        if (!src.exists() || src.length() <= 0L) return null
        val bounds = detectBounds(src) ?: return null
        val leftRatio = bounds.left.toFloat() / bounds.width
        val topRatio = bounds.top.toFloat() / bounds.height
        val rightRatio = (bounds.width - bounds.right).toFloat() / bounds.width
        val bottomRatio = (bounds.height - bounds.bottom).toFloat() / bounds.height

        // Ignore tiny trims: they are more likely to be normal picture edges than letterboxing.
        if (leftRatio + rightRatio + topRatio + bottomRatio < 0.045f) return null
        if (bounds.right - bounds.left < bounds.width * 0.20f || bounds.bottom - bounds.top < bounds.height * 0.20f) return null

        val cropLeft = -1f + 2f * leftRatio
        val cropRight = 1f - 2f * rightRatio
        val cropBottom = -1f + 2f * bottomRatio
        val cropTop = 1f - 2f * topRatio
        if (cropLeft >= cropRight || cropBottom >= cropTop) return null

        val temp = File(src.parentFile, src.nameWithoutExtension + ".blackcrop.tmp.mp4")
        val backup = File(src.parentFile, src.nameWithoutExtension + ".blackcrop.bak.mp4")
        temp.delete()
        backup.delete()

        val latch = CountDownLatch(1)
        var success = false
        Handler(Looper.getMainLooper()).post {
            try {
                val item = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(src)))
                    .setEffects(Effects(emptyList(), listOf(Crop(cropLeft, cropRight, cropBottom, cropTop))))
                    .build()
                Transformer.Builder(context.applicationContext)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            success = true
                            latch.countDown()
                        }
                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                            Log.w(TAG, "transform failed: ${exportException.message}")
                            latch.countDown()
                        }
                    })
                    .build()
                    .start(item, temp.absolutePath)
            } catch (t: Throwable) {
                Log.w(TAG, "transform setup failed: ${t.message}")
                latch.countDown()
            }
        }

        if (!latch.await(MAX_WAIT_MINUTES, TimeUnit.MINUTES) || !success || !temp.exists() || temp.length() <= 0L) {
            temp.delete()
            return null
        }

        // Replace only after a complete non-empty output exists; restore the original on any rename failure.
        if (!src.renameTo(backup)) {
            temp.delete()
            return null
        }
        if (!temp.renameTo(src)) {
            backup.renameTo(src)
            temp.delete()
            return null
        }
        backup.delete()
        return src
    }

    private fun detectBounds(file: File): Bounds? {
        val retriever = MediaMetadataRetriever()
        val frames = mutableListOf<Bounds>()
        try {
            retriever.setDataSource(file.absolutePath)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: return null
            if (durationMs <= 0L) return null

            // Sample across the clip, avoiding exact first/last frames where encoders may output fades.
            val fractions = doubleArrayOf(0.08, 0.22, 0.36, 0.50, 0.64, 0.78, 0.92)
            for (fraction in fractions) {
                val frame = retriever.getFrameAtTime((durationMs * fraction * 1000.0).toLong(), MediaMetadataRetriever.OPTION_CLOSEST)
                    ?: continue
                try {
                    val targetW = ANALYSIS_WIDTH.coerceAtMost(frame.width)
                    val targetH = max(2, (frame.height.toDouble() * targetW / frame.width).roundToInt())
                    val scaled = if (frame.width == targetW && frame.height == targetH) frame
                        else Bitmap.createScaledBitmap(frame, targetW, targetH, true)
                    try {
                        findFrameBounds(scaled)?.let { frames.add(it) }
                    } finally {
                        if (scaled !== frame) scaled.recycle()
                    }
                } finally {
                    frame.recycle()
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "frame analysis failed: ${t.message}")
            return null
        } finally {
            runCatching { retriever.release() }
        }

        if (frames.size < 3) return null
        val left = median(frames.map { it.left })
        val top = median(frames.map { it.top })
        val right = median(frames.map { it.right })
        val bottom = median(frames.map { it.bottom })
        val width = frames.first().width
        val height = frames.first().height

        // Reject unstable detections (e.g. dark scenes or changing full-screen content).
        val toleranceX = max(3, (width * 0.045f).roundToInt())
        val toleranceY = max(3, (height * 0.045f).roundToInt())
        val stable = frames.count {
            abs(it.left - left) <= toleranceX && abs(it.right - right) <= toleranceX &&
                abs(it.top - top) <= toleranceY && abs(it.bottom - bottom) <= toleranceY
        }
        if (stable < max(3, (frames.size * 0.60f).roundToInt())) return null
        return Bounds(left, top, right, bottom, width, height)
    }

    private fun findFrameBounds(bitmap: Bitmap): Bounds? {
        val w = bitmap.width
        val h = bitmap.height
        val rowThreshold = max(2, (w * 0.025f).roundToInt())
        val colThreshold = max(2, (h * 0.025f).roundToInt())

        fun isBright(x: Int, y: Int): Boolean {
            val c = bitmap.getPixel(x, y)
            val r = (c shr 16) and 0xff
            val g = (c shr 8) and 0xff
            val b = c and 0xff
            // Luma approximation; near-black compression noise is treated as black.
            return (r * 299 + g * 587 + b * 114) / 1000 > BLACK_LUMA
        }
        fun activeRow(y: Int): Boolean {
            var count = 0
            for (x in 0 until w) if (isBright(x, y) && ++count >= rowThreshold) return true
            return false
        }
        fun activeColumn(x: Int): Boolean {
            var count = 0
            for (y in 0 until h) if (isBright(x, y) && ++count >= colThreshold) return true
            return false
        }

        var top = 0
        while (top < h && !activeRow(top)) top++
        var bottom = h
        while (bottom > top && !activeRow(bottom - 1)) bottom--
        var left = 0
        while (left < w && !activeColumn(left)) left++
        var right = w
        while (right > left && !activeColumn(right - 1)) right--

        if (left >= right || top >= bottom) return null
        // Require a meaningful active region and crop margins, not a tiny bright logo on a black frame.
        if (right - left < w * 0.20f || bottom - top < h * 0.20f) return null
        return Bounds(left, top, right, bottom, w, h)
    }

    private fun median(values: List<Int>): Int {
        val sorted = values.sorted()
        return sorted[sorted.size / 2]
    }
}
