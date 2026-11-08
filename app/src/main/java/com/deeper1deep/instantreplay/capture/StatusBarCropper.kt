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
        if (!latch.await(3, TimeUnit.MINUTES) || !ok || !dst.exists() || dst.length() == 0L) {
            dst.delete(); return null
        }
        if (!src.delete()) { dst.delete(); return null }
        return if (dst.renameTo(src)) src else dst
    }
}
