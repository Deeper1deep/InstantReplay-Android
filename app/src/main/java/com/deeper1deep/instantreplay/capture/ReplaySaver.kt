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

    fun fileName(now: Long = System.currentTimeMillis()): String =
        "Replay_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(now)) + ".mp4"

    /** @return the output file, or null if there was nothing to save. */
    fun save(plan: ReplayPlan, out: File, includeAudio: Boolean = true): File? {
        if (plan.segments.isEmpty()) return null
        out.parentFile?.mkdirs()
        val tmp = File(out.parentFile, out.name + ".tmp")
        var muxer: MediaMuxer? = null
        var wrote = false
        try {
            muxer = MediaMuxer(tmp.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var vTrack = -1
            var aTrack = -1
            var offsetUs = 0L
            var started = false
            val buf = ByteBuffer.allocateDirect(2 * 1024 * 1024)
            val info = MediaCodec.BufferInfo()

            plan.segments.forEachIndexed { i, seg ->
                val ex = MediaExtractor()
                try {
                    ex.setDataSource(seg.file.absolutePath)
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
                    for ((idx, track) in listOf(vIdx to vTrack, aIdx to aTrack)) {
                        if (idx < 0 || track < 0) continue
                        ex.selectTrack(idx)
                        ex.seekTo(skipBeforeUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                        while (true) {
                            buf.clear()
                            val size = ex.readSampleData(buf, 0)
                            if (size < 0) break
                            val t = ex.sampleTime
                            if (t > endUs) break
                            if (t >= skipBeforeUs) {
                                val flags = if ((ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                                info.set(0, size, t - skipBeforeUs + offsetUs, flags)
                                muxer.writeSampleData(track, buf, info)
                                wrote = true
                                if (t - skipBeforeUs > segMax) segMax = t - skipBeforeUs
                            }
                            ex.advance()
                        }
                        ex.unselectTrack(idx)
                    }
                    offsetUs += segMax + FRAME_GAP_US
                } finally {
                    ex.release()
                }
            }
            if (started) muxer.stop()
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        } finally {
            runCatching { muxer?.release() }
        }
        if (!wrote) { tmp.delete(); return null }
        if (out.exists()) out.delete()
        return if (tmp.renameTo(out)) out else null
    }

    private const val FRAME_GAP_US = 33_000L
}
