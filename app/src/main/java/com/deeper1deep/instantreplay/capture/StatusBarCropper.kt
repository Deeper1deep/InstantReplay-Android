package com.deeper1deep.instantreplay.capture

import android.content.Context
import android.media.MediaMetadataRetriever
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

/** Removes the status-bar band from a saved clip (re-encodes). Returns null if anything fails. */
object StatusBarCropper {
    private const val TAG = "StatusBarCropper"

    /** Fraction of the frame height to remove, given status bar and screen heights in px. */
    fun cropRatio(statusBarPx: Int, screenHeightPx: Int): Double =
        if (statusBarPx <= 0 || screenHeightPx <= 0) 0.0 else statusBarPx.toDouble() / screenHeightPx

    /** True when [out] is a readable video of about the same length as [src] with a real picture. */
    private fun verify(src: File, out: File): Boolean {
        if (!out.exists() || out.length() == 0L) return false
        fun probe(f: File): Triple<Long, Int, Int>? = runCatching {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(f.absolutePath)
                Triple(
                    r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L,
                    r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0,
                    r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0,
                )
            } finally { r.release() }
        }.getOrNull()
        val a = probe(src) ?: return false
        val b = probe(out) ?: return false
        if (b.first <= 0 || b.second <= 0 || b.third <= 0) return false
        return kotlin.math.abs(a.first - b.first) <= maxOf(500L, a.first / 50)
    }

    /** Called from a background thread; blocks until finished (max ~3 min). */
    fun crop(context: Context, src: File, statusBarPx: Int, screenHeightPx: Int): File? {
        val ratio = cropRatio(statusBarPx, screenHeightPx)
        if (ratio <= 0.0) return null
        val dst = File(src.parentFile, src.nameWithoutExtension + ".crop.tmp.mp4")
        dst.delete()
        val latch = CountDownLatch(1)
        var ok = false
        Handler(Looper.getMainLooper()).post {
            try {
                val topNdc = (1.0 - 2.0 * ratio).toFloat()
                val item = EditedMediaItem.Builder(MediaItem.fromUri(android.net.Uri.fromFile(src)))
                    .setEffects(Effects(emptyList(), listOf(Crop(-1f, 1f, -1f, topNdc))))
                    .build()
                Transformer.Builder(context.applicationContext)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) { ok = true; latch.countDown() }
                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                            Log.w(TAG, "crop failed: ${exportException.message}"); latch.countDown()
                        }
                    })
                    .build()
                    .start(item, dst.absolutePath)
            } catch (t: Throwable) {
                Log.w(TAG, "crop setup failed: ${t.message}"); latch.countDown()
            }
        }
        if (!latch.await(3, TimeUnit.MINUTES) || !ok || !verify(src, dst)) {
            dst.delete(); return null
        }
        // Swap with a rollback path: the original is only removed once the cropped
        // file is verified and in place (same pattern as the editor replace).
        val bak = File(src.parentFile, src.name + ".bak")
        bak.delete()
        if (!src.renameTo(bak)) { dst.delete(); return null }
        if (!dst.renameTo(src)) { bak.renameTo(src); dst.delete(); return null }
        bak.delete()
        return src
    }
}
