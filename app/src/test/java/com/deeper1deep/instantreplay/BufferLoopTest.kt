package com.deeper1deep.instantreplay

import com.deeper1deep.instantreplay.capture.ReplayPlanner
import com.deeper1deep.instantreplay.capture.SegmentStore
import com.deeper1deep.instantreplay.data.BufferClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BufferLoopTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun counterLoopsInsideTheBufferLength() {
        val three = 3
        assertEquals(0, BufferClock.cycleSeconds(0, three))
        assertEquals(30, BufferClock.cycleSeconds(30_000, three))
        assertEquals(179, BufferClock.cycleSeconds(179_999, three))
        assertEquals(0, BufferClock.cycleSeconds(180_000, three))
        assertEquals(1, BufferClock.cycleSeconds(181_000, three))
        assertEquals(600 % 180, BufferClock.cycleSeconds(600_000, three))
    }

    @Test fun counterFollowsEveryBufferChoice() {
        listOf(1, 3, 5, 10, 15).forEach { m ->
            assertEquals(m * 60 - 1, BufferClock.cycleSeconds(m * 60_000L - 1, m))
            assertEquals(0, BufferClock.cycleSeconds(m * 60_000L, m))
            assertEquals(1, BufferClock.cycleSeconds(m * 60_000L + 1_000, m))
        }
    }

    /** Ten minutes of 5 s segments with a 3 min buffer, pruned the same way the engine does. */
    @Test fun bufferSlidesAndSavesStayCorrectAfterManyCycles() {
        val dir = tmp.newFolder("sim")
        val store = SegmentStore(dir)
        val seg = 5_000L
        val buffer = 3 * 60_000L
        var lastEnd = 0L
        var t = 0L
        while (t < 600_000L) {
            File(dir, "seg_${t}_${t + seg}.mp4").writeBytes(ByteArray(10))
            lastEnd = t + seg
            store.prune(lastEnd, buffer + seg * 3, Long.MAX_VALUE)
            val kept = store.completed()
            // never emptied, even right where the on-screen counter wraps (180 s, 360 s, 540 s)
            assertTrue("empty at ${lastEnd}ms", kept.isNotEmpty())
            if (lastEnd >= buffer) assertTrue("window shorter than buffer at ${lastEnd}ms", kept.last().endMs - kept.first().startMs >= buffer)
            t += seg
        }
        val all = store.completed()
        assertTrue(all.first().startMs >= 600_000L - buffer - seg * 4)      // oldest footage was dropped
        assertEquals(600_000L, all.last().endMs)                            // newest footage is there
        listOf(30, 60, 120, 180).forEach { secs ->
            val plan = ReplayPlanner.plan(all, secs)!!
            val begin = plan.segments.first().startMs + plan.trimStartMs
            assertEquals("last $secs s must start at the real time", 600_000L - secs * 1000L, begin)
            assertEquals(600_000L, plan.segments.last().endMs)
        }
    }

    @Test fun segmentsBeingSavedSurvivePruning() {
        val dir = tmp.newFolder("lock")
        val store = SegmentStore(dir)
        File(dir, "seg_0_5000.mp4").writeBytes(ByteArray(10))
        File(dir, "seg_600000_605000.mp4").writeBytes(ByteArray(10))
        val old = store.completed().first()
        store.lock(listOf(old))
        store.prune(605_000, 180_000, Long.MAX_VALUE)
        assertTrue(store.completed().any { it.startMs == 0L })
        store.unlock(listOf(old))
        store.prune(605_000, 180_000, Long.MAX_VALUE)
        assertTrue(store.completed().none { it.startMs == 0L })
    }
}
