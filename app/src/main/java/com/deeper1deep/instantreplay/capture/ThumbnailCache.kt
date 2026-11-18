package com.deeper1deep.instantreplay.capture

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.util.LruCache
import com.deeper1deep.instantreplay.util.AppLog

/**
 * Small preview frames of finished buffer segments. Memory-bounded (LRU by bytes), keyed by segment + whole second so panning
 * reuses frames. Segments are locked while read, so the pruner cannot delete a file under the extractor. A failed extraction
 * returns null (the UI shows "unavailable"), it never invents a picture.
 */
object ThumbnailCache {
    private const val MAX_BYTES = 8 * 1024 * 1024
    private val cache = object : LruCache<String, Bitmap>(MAX_BYTES) { override fun sizeOf(key: String, value: Bitmap) = value.byteCount }

    fun peek(key: String): Bitmap? = cache.get(key)

    /** Extracts (or returns the cached) thumbnail of [seg] at wall-clock [wallMs]. Blocking: call from a background thread. */
    fun load(store: SegmentStore, seg: Segment, wallMs: Long, heightPx: Int = 160): Bitmap? {
        val key = TimelineMath.thumbKey(seg, wallMs)
        cache.get(key)?.let { return it }
        val bmp = extract(store, seg, wallMs - seg.startMs, heightPx, closest = false) ?: return null
        cache.put(key, bmp)
        return bmp
    }

    /** One larger frame for scrubbing (not cached). [maxSide] limits the longer side in pixels. */
    fun frame(store: SegmentStore, seg: Segment, wallMs: Long, maxSide: Int = 720): Bitmap? =
        extract(store, seg, wallMs - seg.startMs, maxSide, closest = true, bySide = true)

    private fun extract(store: SegmentStore, seg: Segment, offsetMs: Long, size: Int, closest: Boolean, bySide: Boolean = false): Bitmap? {
        store.lock(listOf(seg))
        val r = MediaMetadataRetriever()
        try {
            if (!seg.file.exists()) return null
            r.setDataSource(seg.file.absolutePath)
            val us = offsetMs.coerceAtLeast(0L) * 1000L
            val opt = if (closest) MediaMetadataRetriever.OPTION_CLOSEST else MediaMetadataRetriever.OPTION_CLOSEST_SYNC
            val w = seg.width; val h = seg.height
            return if (w > 0 && h > 0) {
                val (dw, dh) = if (bySide) { val s = size.toFloat() / maxOf(w, h); (w * s).toInt().coerceAtLeast(2) to (h * s).toInt().coerceAtLeast(2) }
                else (w * size.toLong() / h).toInt().coerceAtLeast(2) to size
                r.getScaledFrameAtTime(us, opt, dw, dh)
            } else r.getFrameAtTime(us, opt)
        } catch (t: Throwable) {
            AppLog.w("Thumbs", "no frame for ${seg.file.name}@${offsetMs}ms: ${t.message}")
            return null
        } finally {
            runCatching { r.release() }
            store.unlock(listOf(seg))
        }
    }

    fun clear() = cache.evictAll()
}
