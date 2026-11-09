package com.deeper1deep.instantreplay.capture

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import com.deeper1deep.instantreplay.util.AppLog
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Trims a saved clip. Never modifies [src]; always writes a new file. */
object ClipTrimmer {

    /** Time (ms) of the last keyframe at or before [ms] — where a lossless cut will really start. */
    fun keyframeAtOrBefore(src: File, ms: Long): Long = runCatching {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(src.absolutePath)
            val v = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
                ?: return@runCatching ms
            ex.selectTrack(v)
            ex.seekTo(ms * 1000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            (ex.sampleTime / 1000L).coerceAtLeast(0L)
        } finally { ex.release() }
    }.getOrDefault(ms)

    /** Nominal frame duration in ms (from the track's frame rate, 30 fps if unknown). */
    fun frameMs(src: File): Long = runCatching {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(src.absolutePath)
            val v = (0 until ex.trackCount).first { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
            val f = ex.getTrackFormat(v)
            val fps = if (f.containsKey(MediaFormat.KEY_FRAME_RATE)) f.getInteger(MediaFormat.KEY_FRAME_RATE) else 30
            (1000L / fps.coerceIn(10, 120)).coerceAtLeast(8L)
        } finally { ex.release() }
    }.getOrDefault(33L)

    fun hasAudio(f: File): Boolean = runCatching {
        val ex = MediaExtractor()
        try { ex.setDataSource(f.absolutePath); (0 until ex.trackCount).any { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } } finally { ex.release() }
    }.getOrDefault(false)

    fun durationMs(f: File): Long = runCatching {
        val r = MediaMetadataRetriever()
        try { r.setDataSource(f.absolutePath); r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L } finally { r.release() }
    }.getOrDefault(0L)

    /**
     * Lossless cut (stream copy). The start snaps back to the previous keyframe (<= ~1 s with this app's
     * encoder settings); the end is exact to the sample. Returns [dst] or null.
     */
    fun trimLossless(src: File, dst: File, startMs: Long, endMs: Long, includeAudio: Boolean = true): File? {
        val total = durationMs(src)
        if (total <= 0 || endMs <= startMs) return null
        val plan = ReplayPlan(listOf(Segment(src, 0L, total)), startMs.coerceAtLeast(0L), trimEndMs = endMs.takeIf { it < total })
        return runCatching { ReplaySaver.save(plan, dst, includeAudio) }.onFailure { AppLog.w("Trim", "lossless trim failed", it) }.getOrNull()
    }

    /** Frame-accurate cut: re-encodes with Media3 Transformer. Blocking; call from a background thread. */
    fun trimExact(context: Context, src: File, dst: File, startMs: Long, endMs: Long, removeAudio: Boolean = false): File? {
        dst.delete()
        val latch = CountDownLatch(1)
        var ok = false
        Handler(Looper.getMainLooper()).post {
            try {
                val clip = MediaItem.ClippingConfiguration.Builder().setStartPositionMs(startMs).setEndPositionMs(endMs).build()
                val item = EditedMediaItem.Builder(MediaItem.Builder().setUri(android.net.Uri.fromFile(src)).setClippingConfiguration(clip).build()).setRemoveAudio(removeAudio).build()
                Transformer.Builder(context.applicationContext)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) { ok = true; latch.countDown() }
                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) { AppLog.w("Trim", "exact trim error", exportException); latch.countDown() }
                    })
                    .build().start(item, dst.absolutePath)
            } catch (t: Throwable) { latch.countDown() }
        }
        if (!latch.await(5, TimeUnit.MINUTES) || !ok || !dst.exists() || dst.length() == 0L) { dst.delete(); return null }
        return dst
    }
}
