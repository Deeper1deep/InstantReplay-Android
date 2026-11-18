package com.deeper1deep.instantreplay.capture

import kotlin.math.abs

/**
 * Presentation timestamps for the captured audio, derived from the number of samples actually received rather than from
 * the moment each piece happens to be handed to the encoder. Samples are the true audio clock; the wall clock (the same
 * monotonic base the video surface uses) only anchors the first chunk, slowly corrects clock drift, and resyncs after a
 * real gap (the app was paused, a read stalled). This keeps audio and video aligned in long recordings.
 */
class AudioClock(private val sampleRate: Int, private val resyncUs: Long = 80_000L, private val slew: Int = 64) {
    private var baseUs = Long.MIN_VALUE
    private var frames = 0L

    /**
     * @param frameCount PCM frames (one sample per channel) in the chunk just read
     * @param nowUs monotonic time right after the read returned, i.e. when the chunk's last frame was captured
     * @return timestamp of the chunk's first frame
     */
    @Synchronized fun next(frameCount: Int, nowUs: Long): Long {
        val chunkUs = frameCount * 1_000_000L / sampleRate
        val idealStart = nowUs - chunkUs
        if (baseUs == Long.MIN_VALUE) { baseUs = idealStart; frames = 0 }
        var pts = baseUs + frames * 1_000_000L / sampleRate
        val drift = idealStart - pts
        if (abs(drift) > resyncUs) { baseUs = idealStart; frames = 0; pts = idealStart }
        else baseUs += drift / slew                        // gentle pull towards the wall clock
        frames += frameCount
        return pts
    }

    /** Timestamp of the frame [offsetFrames] into a chunk that started at [chunkPts]. */
    fun at(chunkPts: Long, offsetFrames: Int) = chunkPts + offsetFrames * 1_000_000L / sampleRate
}
