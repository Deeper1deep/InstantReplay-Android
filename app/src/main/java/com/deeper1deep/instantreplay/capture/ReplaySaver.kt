package com.deeper1deep.instantreplay.capture

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Builds a standalone MP4 from buffer segments. All segments come from the same encoder session
 * so their codec configuration is identical and samples can be remuxed losslessly (no re-encode),
 * preserving A/V sync because each segment's timeline starts at 0 for both tracks.
 */
object ReplaySaver {

    /** Millisecond resolution: two saves inside the same second must not collide. */
    fun fileName(now: Long = System.currentTimeMillis()): String =
        "Replay_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date(now)) + ".mp4"

    /** Capacity needed for a sample of [needed] bytes given the current buffer size: grows with headroom, never shrinks. */
    fun grownCapacity(current: Int, needed: Int): Int =
        if (needed <= current) current else ((needed.toLong() * 3 / 2 + 65_535) / 65_536 * 65_536).coerceAtMost(Int.MAX_VALUE.toLong() / 2).toInt()

    /** Turns low-level failures into something the user can act on. */
    fun friendlyReason(t: Throwable): String {
        val m = t.message ?: t.javaClass.simpleName
        return when {
            m.contains("ENOSPC", true) || m.contains("No space", true) -> "Not enough free storage to save the clip."
            m.contains("ENOENT", true) || m.contains("No such file", true) -> "A buffer file disappeared while saving (the cache may have been cleared). Try again."
            else -> m
        }
    }

    /** @return the output file, or null if there was nothing to save. Throws with a readable message when a segment cannot be read or written. */
    fun save(plan: ReplayPlan, out: File, includeAudio: Boolean = true): File? {
        if (plan.segments.isEmpty()) return null
        out.parentFile?.mkdirs()
        val tmp = File(out.parentFile, out.name + ".tmp")
        tmp.delete()
        var muxer: MediaMuxer? = null
        var wrote = false
        try {
            muxer = MediaMuxer(tmp.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var vTrack = -1
            var aTrack = -1
            var offsetUs = 0L
            var started = false
            var buf = ByteBuffer.allocateDirect(1024 * 1024)   // grows to the real sample size, so large keyframes always fit
            val info = MediaCodec.BufferInfo()

            plan.segments.forEachIndexed { i, seg ->
                val ex = MediaExtractor()
                try {
                    try { ex.setDataSource(seg.file.absolutePath) }
                    catch (t: Throwable) { throw java.io.IOException("Segment ${seg.file.name} could not be read: ${friendlyReason(t)}", t) }
                    var vIdx = -1; var aIdx = -1
                    for (t in 0 until ex.trackCount) {
                        val mime = ex.getTrackFormat(t).getString(MediaFormat.KEY_MIME) ?: continue
                        if (mime.startsWith("video/") && vIdx < 0) vIdx = t
                        if (includeAudio && mime.startsWith("audio/") && aIdx < 0) aIdx = t
                    }
                    if (vIdx < 0) return@forEachIndexed
                    if (!started) {
                        vTrack = muxer.addTrack(ex.getTrackFormat(vIdx))
                        if (aIdx >= 0) aTrack = muxer.addTrack(ex.getTrackFormat(aIdx))
                        muxer.start(); started = true
                    }
                    val useAudio = aIdx >= 0 && aTrack >= 0
                    // Trim inside the first segment: start from the sync frame at/before trim point.
                    val trimUs = if (i == 0) plan.trimStartMs * 1000L else 0L
                    var skipBeforeUs = 0L
                    if (trimUs > 0) {
                        ex.selectTrack(vIdx)
                        ex.seekTo(trimUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                        skipBeforeUs = maxOf(0L, ex.sampleTime)
                        ex.unselectTrack(vIdx)
                    }
                    val endUs = if (i == plan.segments.lastIndex && plan.trimEndMs != null) plan.trimEndMs * 1000L else Long.MAX_VALUE
                    var segMax = 0L
                    // Read both tracks together so samples reach the muxer in time order (proper interleaving).
                    ex.selectTrack(vIdx); if (useAudio) ex.selectTrack(aIdx)
                    ex.seekTo(skipBeforeUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                    var live = if (useAudio) 2 else 1
                    while (live > 0) {
                        val srcTrack = ex.sampleTrackIndex
                        if (srcTrack < 0) break
                        val size = ex.sampleSize.toInt()
                        if (size > buf.capacity()) buf = ByteBuffer.allocateDirect(grownCapacity(buf.capacity(), size))
                        buf.clear()
                        val n = ex.readSampleData(buf, 0)
                        if (n < 0) break
                        val t = ex.sampleTime
                        if (t > endUs) { ex.unselectTrack(srcTrack); live--; continue }
                        if (t >= skipBeforeUs) {
                            val flags = if ((ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                            info.set(0, n, t - skipBeforeUs + offsetUs, flags)
                            muxer.writeSampleData(if (srcTrack == vIdx) vTrack else aTrack, buf, info)
                            wrote = true
                            if (t - skipBeforeUs > segMax) segMax = t - skipBeforeUs
                        }
                        ex.advance()
                    }
                    offsetUs += segMax + FRAME_GAP_US
                } finally {
                    ex.release()
                }
            }
            if (started) muxer.stop()
        } catch (t: Throwable) {
            tmp.delete()
            throw if (t is java.io.IOException && t.message?.startsWith("Segment ") == true) t else java.io.IOException(friendlyReason(t), t)
        } finally {
            runCatching { muxer?.release() }
        }
        if (!wrote) { tmp.delete(); return null }
        // Never overwrite an existing clip: if the target name is taken, pick the next free one.
        var target = out
        var n = 1
        while (target.exists()) {
            target = File(out.parentFile, out.nameWithoutExtension + "_" + n + "." + out.extension)
            n++
        }
        return if (tmp.renameTo(target)) target else { tmp.delete(); null }
    }

    private const val FRAME_GAP_US = 33_000L
}
