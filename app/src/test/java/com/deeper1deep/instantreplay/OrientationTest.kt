package com.deeper1deep.instantreplay

import com.deeper1deep.instantreplay.capture.EncoderConfig
import com.deeper1deep.instantreplay.capture.ReplayPlanner
import com.deeper1deep.instantreplay.capture.Segment
import com.deeper1deep.instantreplay.capture.SegmentStore
import com.deeper1deep.instantreplay.data.Compression
import com.deeper1deep.instantreplay.data.Quality
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.math.abs

class OrientationTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun cfg(w: Int, h: Int, q: Quality = Quality.AUTO) = EncoderConfig.compute(w, h, q, 30, Compression.BALANCED, false)
    private fun ratioErr(w: Int, h: Int, o: EncoderConfig.Out) = abs(o.width.toDouble() / o.height - w.toDouble() / h) / (w.toDouble() / h)

    @Test fun landscapeAndPortraitFollowTheRealScreen() {
        val p = cfg(1080, 2340); val l = cfg(2340, 1080)
        assertEquals(1080 to 2340, p.width to p.height)
        assertEquals(2340 to 1080, l.width to l.height)           // rotation just swaps the sides, no letterbox
    }

    @Test fun noFixedAspectRatioAssumed() {
        listOf(1600 to 2560, 1200 to 1920, 1080 to 2520, 1440 to 3120, 800 to 1280, 1080 to 1080).forEach { (w, h) ->
            listOf(w to h, h to w).forEach { (a, b) ->
                val o = cfg(a, b)
                assertTrue("even sizes", o.width % 2 == 0 && o.height % 2 == 0)
                assertTrue("aspect kept for $a x $b -> ${o.width}x${o.height}", ratioErr(a, b, o) < 0.01)
            }
        }
    }

    @Test fun qualityScalesTheShortSideInBothOrientations() {
        val p = cfg(1080, 2340, Quality.P720); val l = cfg(2340, 1080, Quality.P720)
        assertEquals(720, p.width); assertEquals(720, l.height)
        assertTrue(ratioErr(1080, 2340, p) < 0.01 && ratioErr(2340, 1080, l) < 0.01)
    }

    @Test fun shrinkKeepsAspect() {
        val o = cfg(2340, 1080); val s = EncoderConfig.shrink(o)
        assertTrue(s.width < o.width && s.width % 2 == 0 && s.height % 2 == 0)
        assertTrue(abs(s.width.toDouble() / s.height - o.width.toDouble() / o.height) < 0.02)
    }

    private fun seg(s: Long, e: Long, w: Int, h: Int) = Segment(File("seg_${s}_${e}_${w}x$h.mp4"), s, e, w, h)
    // 0-15 s portrait, 15-30 s landscape (rotated), 30-40 s portrait again
    private val mixed = listOf(
        seg(0, 5000, 1080, 2340), seg(5000, 10000, 1080, 2340), seg(10000, 15000, 1080, 2340),
        seg(15000, 20000, 2340, 1080), seg(20000, 25000, 2340, 1080), seg(25000, 30000, 2340, 1080),
        seg(30000, 35000, 1080, 2340), seg(35000, 40000, 1080, 2340),
    )

    @Test fun replayNeverMixesSizes_lastSecondsAfterRotation() {
        val p = ReplayPlanner.plan(mixed, 60)!!
        assertTrue(p.segments.all { it.width == 1080 && it.height == 2340 })
        assertEquals(30000L, p.segments.first().startMs)
        assertTrue(p.cutByGeometry)
    }

    @Test fun replayInsideOneOrientationIsUntouched() {
        val p = ReplayPlanner.plan(mixed, 8)!!
        assertFalse(p.cutByGeometry); assertEquals(2, p.segments.size)
    }

    @Test fun timelineRangeSpanningRotationIsCutToTheEndOrientation() {
        val r = ReplayPlanner.planRange(mixed, 10_000, 28_000)!!       // portrait -> landscape
        assertTrue(r.plan.segments.all { it.width == 2340 })
        assertTrue(r.cutByGeometry && r.clamped)
        assertEquals(15_000L, r.actualStartMs); assertEquals(28_000L, r.actualEndMs)
        val inPortrait = ReplayPlanner.planRange(mixed, 2_000, 12_000)!!
        assertFalse(inPortrait.cutByGeometry); assertEquals(3, inPortrait.plan.segments.size)
    }

    @Test fun segmentNamesCarryTheirSizeAndOldNamesStillParse() {
        val dir = tmp.newFolder("b"); val store = SegmentStore(dir)
        val part = store.newPartFile(1000).apply { writeText("x") }
        val s = store.finish(part, 1000, 6000, 2340, 1080)!!
        assertEquals("seg_1000_6000_2340x1080.mp4", s.file.name)
        val parsed = SegmentStore.parse(s.file)!!
        assertEquals(2340 to 1080, parsed.width to parsed.height)
        val old = SegmentStore.parse(File("seg_1000_6000.mp4"))!!
        assertEquals(0 to 0, old.width to old.height)
        assertEquals(listOf(1000L), store.completed().map { it.startMs })
    }
}
