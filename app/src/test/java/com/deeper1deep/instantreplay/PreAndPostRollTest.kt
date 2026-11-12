package com.deeper1deep.instantreplay

import com.deeper1deep.instantreplay.capture.ReplayPlanner
import com.deeper1deep.instantreplay.capture.Segment
import com.deeper1deep.instantreplay.capture.SegmentStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PreAndPostRollTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun segs(totalMs: Long, len: Long = 5_000L) =
        (0 until totalMs / len).map { Segment(File("seg_${it * len}_${(it + 1) * len}.mp4"), it * len, (it + 1) * len, 1080, 2340) }

    @Test fun fifteenBeforePlusFiveAfterIsTwentySecondsFromTheRealPress() {
        val press = 62_300L
        val rp = ReplayPlanner.planRange(segs(120_000), press - 15_000, press + 5_000)!!
        assertEquals(47_300L, rp.actualStartMs)
        assertEquals(67_300L, rp.actualEndMs)
        assertEquals(20_000L, rp.actualEndMs - rp.actualStartMs)
        assertFalse(rp.clamped)
        // 45 s..70 s segments are used; the clip starts 2.3 s into the first one and stops 2.3 s into the last one
        assertEquals(45_000L, rp.plan.segments.first().startMs)
        assertEquals(2_300L, rp.plan.trimStartMs)
        assertEquals(70_000L, rp.plan.segments.last().endMs)
        assertEquals(2_300L, rp.plan.trimEndMs)
    }

    @Test fun thirtyKeepsItsOwnBehaviour() {
        val plan = ReplayPlanner.plan(segs(120_000), 30)!!
        assertEquals(90_000L, plan.segments.first().startMs)   // exactly the last 30 s, no extra seconds added
        assertEquals(120_000L, plan.segments.last().endMs)
    }

    @Test fun footageForTheExtraSecondsIsMissingUntilItsSegmentCompletes() {
        val press = 62_300L
        // newest finished segment ends at 65 s, the target is 67.3 s → the saver must keep waiting
        val rp = ReplayPlanner.planRange(segs(65_000), press - 15_000, press + 5_000)!!
        assertTrue(rp.clamped)
        assertEquals(65_000L, rp.actualEndMs)
    }

    @Test fun overlappingSavesShareSegmentsSafely() {
        val dir = tmp.newFolder("locks")
        val store = SegmentStore(dir)
        File(dir, "seg_0_5000.mp4").writeBytes(ByteArray(4))
        File(dir, "seg_600000_605000.mp4").writeBytes(ByteArray(4))
        val old = store.completed().first { it.startMs == 0L }
        store.lock(listOf(old)); store.lock(listOf(old))          // two saves hold the same segment
        store.unlock(listOf(old))                                  // the first one finishes
        store.prune(605_000, 180_000, Long.MAX_VALUE)
        assertTrue("still needed by the second save", store.completed().any { it.startMs == 0L })
        store.unlock(listOf(old))
        store.prune(605_000, 180_000, Long.MAX_VALUE)
        assertTrue(store.completed().none { it.startMs == 0L })
    }
}
