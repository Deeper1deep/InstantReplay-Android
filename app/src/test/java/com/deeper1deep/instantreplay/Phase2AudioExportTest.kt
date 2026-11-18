package com.deeper1deep.instantreplay

import com.deeper1deep.instantreplay.capture.AudioClock
import com.deeper1deep.instantreplay.capture.ClipMerger
import com.deeper1deep.instantreplay.capture.ReplaySaver
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import kotlin.math.abs

class Phase2AudioExportTest {
    private val rate = 44_100
    private val frames = 2048                                   // one 8 KB read
    private val chunkUs = frames * 1_000_000L / rate

    @Test fun steadyAudioGetsEvenlySpacedStrictlyIncreasingTimestamps() {
        val c = AudioClock(rate); var now = 5_000_000L; var prev = -1L
        repeat(200) {
            now += chunkUs
            val pts = c.next(frames, now)
            if (prev >= 0) assertEquals(chunkUs.toDouble(), (pts - prev).toDouble(), 600.0)
            assertTrue(pts > prev); prev = pts
        }
    }

    @Test fun piecesOfOneReadNeverShareATimestamp() {
        val c = AudioClock(rate); val pts = c.next(frames, 1_000_000L)
        val a = c.at(pts, 0); val b = c.at(pts, 512); val d = c.at(pts, 1024)
        assertTrue(a < b && b < d)
        assertEquals(512 * 1_000_000L / rate, b - a)
    }

    @Test fun readJitterDoesNotShakeTheTimeline() {
        val c = AudioClock(rate); val rnd = java.util.Random(3); var now = 0L; var last = 0L
        repeat(500) { i ->
            now += chunkUs
            val pts = c.next(frames, now + rnd.nextInt(20_000) - 10_000)   // ±10 ms read jitter
            if (i > 0) assertTrue("step ${pts - last}", abs((pts - last) - chunkUs) < 1_500)
            last = pts
        }
    }

    @Test fun aStallIsResyncedInsteadOfLeavingAShiftedTimeline() {
        val c = AudioClock(rate); var now = 0L
        repeat(20) { now += chunkUs; c.next(frames, now) }
        now += 800_000L + chunkUs                                  // the capture stalled for 0.8 s
        val pts = c.next(frames, now)
        assertEquals(now - chunkUs, pts)                           // anchored to the wall clock again
    }

    @Test fun slowAudioClockStaysAlignedOverAnHour() {
        // The audio hardware runs 100 ppm slower than the monotonic clock; after an hour video and audio must still line up.
        val c = AudioClock(rate); val chunks = (3_600_000_000L / chunkUs).toInt()
        var maxErr = 0L
        for (i in 0 until chunks) {
            val wall = ((i + 1) * chunkUs * 1.0001).toLong()
            val pts = c.next(frames, wall)
            maxErr = maxOf(maxErr, abs(pts - (wall - chunkUs)))
        }
        assertTrue("max A/V error $maxErr us", maxErr < 40_000)
    }

    @Test fun sampleBufferGrowsToTheRealSampleSize() {
        assertEquals(1 shl 20, ReplaySaver.grownCapacity(1 shl 20, 300_000))
        val g = ReplaySaver.grownCapacity(1 shl 20, 6_000_000)
        assertTrue(g >= 6_000_000); assertEquals(0, g % 65_536)
        assertTrue(ReplaySaver.grownCapacity(2_000_000, 2_000_001) > 2_000_001)
    }

    @Test fun lowLevelFailuresBecomeReadableReasons() {
        assertTrue(ReplaySaver.friendlyReason(IOException("write failed: ENOSPC (No space left on device)")).contains("storage"))
        assertTrue(ReplaySaver.friendlyReason(IOException("open failed: ENOENT (No such file or directory)")).contains("buffer file"))
        assertEquals("boom", ReplaySaver.friendlyReason(IllegalStateException("boom")))
    }

    private fun info(audio: Boolean = true, csd: Byte = 1, mime: String = "video/avc", profile: Int = 8, fps: Int = 30,
                     aMime: String = "audio/mp4a-latm", rate: Int = 44_100, ch: Int = 2, acsd: Byte = 9) =
        ClipMerger.Info(1080, 2340, audio, listOf(byteArrayOf(csd)), 1000, mime, profile, fps, if (audio) aMime else "", if (audio) rate else -1, if (audio) ch else -1, if (audio) listOf(byteArrayOf(acsd)) else emptyList())

    @Test fun losslessJoinNeedsEverythingToMatch() {
        assertTrue(ClipMerger.canCopyStreams(listOf(info(), info())))
        assertTrue("1 fps difference is tolerated", ClipMerger.canCopyStreams(listOf(info(fps = 30), info(fps = 29))))
        assertFalse(ClipMerger.canCopyStreams(listOf(info(), info(csd = 2))))
        assertFalse(ClipMerger.canCopyStreams(listOf(info(), info(mime = "video/hevc"))))
        assertFalse(ClipMerger.canCopyStreams(listOf(info(), info(profile = 1))))
        assertFalse(ClipMerger.canCopyStreams(listOf(info(), info(fps = 60))))
        assertFalse(ClipMerger.canCopyStreams(listOf(info(), info(rate = 48_000))))
        assertFalse(ClipMerger.canCopyStreams(listOf(info(), info(ch = 1))))
        assertFalse(ClipMerger.canCopyStreams(listOf(info(), info(aMime = "audio/opus"))))
        assertFalse(ClipMerger.canCopyStreams(listOf(info(), info(acsd = 5))))
        assertFalse(ClipMerger.canCopyStreams(listOf(info(), info(audio = false))))
    }

    @Test fun theReasonForNotCopyingIsNamed() {
        assertNull(ClipMerger.whyNotLossless(listOf(info(), info())))
        assertEquals("different video profiles", ClipMerger.whyNotLossless(listOf(info(), info(profile = 1))))
        assertEquals("some clips have no audio", ClipMerger.whyNotLossless(listOf(info(), info(audio = false))))
        assertEquals("different audio formats", ClipMerger.whyNotLossless(listOf(info(), info(rate = 48_000))))
    }
}
