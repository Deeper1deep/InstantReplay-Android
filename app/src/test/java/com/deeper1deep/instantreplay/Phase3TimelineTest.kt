package com.deeper1deep.instantreplay

import com.deeper1deep.instantreplay.capture.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class Phase3TimelineTest {
    private fun seg(s: Long, e: Long, w: Int = 1080, h: Int = 2340) = Segment(File("seg_${s}_${e}_${w}x$h.mp4"), s, e, w, h)
    private val run = listOf(seg(0, 5000), seg(5000, 10000), seg(10000, 15000), seg(15000, 20000))

    // ---- preview == save
    @Test fun previewUsesTheSameSegmentsAndTrimPointsAsTheExporter() {
        val pp = TimelineMath.previewPlan(run, 7000, 17000)!!
        val rp = ReplayPlanner.planRange(run, 7000, 17000)!!
        assertEquals(rp.plan.segments, pp.items.map { it.segment })
        assertEquals(rp.plan.trimStartMs, pp.items.first().clipStartMs)
        assertEquals(rp.plan.trimEndMs, pp.items.last().clipEndMs)
        assertEquals(rp.actualStartMs, pp.startMs); assertEquals(rp.actualEndMs, pp.endMs)
        assertEquals(10_000L, pp.items.sumOf { it.lengthMs })
    }

    @Test fun expiredPartIsClampedAwayAndReported() {
        val pp = TimelineMath.previewPlan(run.drop(2), 2000, 18000)!!
        assertTrue(pp.clamped); assertEquals(10_000L, pp.startMs)
    }

    @Test fun orientationChangeCutsThePreviewLikeTheSave() {
        val mixed = listOf(seg(0, 5000, 2340, 1080), seg(5000, 10000), seg(10000, 15000))
        val pp = TimelineMath.previewPlan(mixed, 0, 15000)!!
        assertTrue(pp.cutByGeometry)
        assertEquals(setOf(1080 to 2340), pp.items.map { it.segment.width to it.segment.height }.toSet())
        assertEquals(5000L, pp.startMs)
    }

    @Test fun nothingLeftMeansNoPlan() {
        assertNull(TimelineMath.previewPlan(run, 50_000, 60_000))
        assertNull(TimelineMath.previewPlan(emptyList(), 0, 1000))
    }

    // ---- playhead <-> player position
    @Test fun locateAndWallOfRoundTripAcrossSegmentBoundaries() {
        val pp = TimelineMath.previewPlan(run, 7000, 17000)!!
        for (wall in listOf(7000L, 7001L, 9999L, 10000L, 12500L, 14999L, 15000L, 16999L, 17000L)) {
            val (i, pos) = pp.locate(wall)!!
            assertEquals("wall $wall", wall, pp.wallOf(i, pos))
        }
        assertNull(pp.locate(6999)); assertNull(pp.locate(17001))
    }

    // ---- coverage / live-buffer states
    @Test fun coverageNamesAvailableGapAndExpiredZones() {
        val segs = listOf(seg(10_000, 15_000), seg(15_000, 20_000), seg(24_000, 29_000))
        val z = TimelineMath.coverage(segs, 0, 30_000)
        assertEquals(listOf(ZoneKind.EXPIRED, ZoneKind.AVAILABLE, ZoneKind.GAP, ZoneKind.AVAILABLE), z.map { it.kind })
        assertEquals(Zone(ZoneKind.GAP, 20_000, 24_000), z[2])
        assertEquals(ZoneKind.EXPIRED, TimelineMath.zoneAt(z, 3000)); assertEquals(ZoneKind.GAP, TimelineMath.zoneAt(z, 22_000))
        assertEquals(ZoneKind.AVAILABLE, TimelineMath.zoneAt(z, 12_000))
    }

    @Test fun aNormalHandOverIsNotAGap() {
        val z = TimelineMath.coverage(listOf(seg(0, 5000), seg(5100, 10_000)), 0, 10_000)
        assertEquals(listOf(ZoneKind.AVAILABLE), z.map { it.kind })
    }

    @Test fun emptyBufferIsAllExpired() = assertEquals(listOf(ZoneKind.EXPIRED), TimelineMath.coverage(emptyList(), 0, 5000).map { it.kind })

    @Test fun scrubbingFindsTheRightSegmentOrNone() {
        assertEquals(run[1], TimelineMath.segmentAt(run, 5000)); assertEquals(run[1], TimelineMath.segmentAt(run, 9999))
        assertEquals(run[3], TimelineMath.segmentAt(run, 20_000)); assertNull(TimelineMath.segmentAt(run, 20_001))
        assertNull(TimelineMath.segmentAt(run, -5))
    }

    // ---- zoom / navigation
    @Test fun zoomKeepsTheAnchorWhereItWas() {
        val (s, e) = TimelineMath.zoomAround(100_000, 160_000, 130_000, 0.5, 5_000, 0, 180_000)
        assertEquals(30_000L, e - s)
        assertEquals(0.5, (130_000 - s).toDouble() / (e - s), 0.001)
        val (s2, e2) = TimelineMath.zoomAround(100_000, 160_000, 110_000, 0.5, 5_000, 0, 180_000)
        assertEquals((110_000 - 100_000).toDouble() / 60_000, (110_000 - s2).toDouble() / (e2 - s2), 0.001)
    }

    @Test fun zoomIsBoundedByTheMinimumAndTheBuffer() {
        val a = TimelineMath.zoomAround(0, 10_000, 5000, 0.001, 5_000, 0, 180_000); assertEquals(5_000L, a.second - a.first)
        val b = TimelineMath.zoomAround(50_000, 60_000, 55_000, 1000.0, 5_000, 0, 180_000); assertEquals(0L to 180_000L, b)
    }

    @Test fun zoomOutNearTheEdgeNeverLeavesTheBuffer() {
        val (s, e) = TimelineMath.zoomAround(150_000, 180_000, 179_000, 4.0, 5_000, 0, 180_000)
        assertTrue(s >= 0 && e <= 180_000 && e - s == 120_000L)
    }

    @Test fun fitToSelectionAndToBuffer() {
        val (s, e) = TimelineMath.fitSelection(60_000, 80_000, 5_000, 0, 180_000)
        assertTrue(s < 60_000 && e > 80_000 && s >= 0 && e <= 180_000)
        assertEquals(0L to 180_000L, TimelineMath.fitSelection(0, 180_000, 5_000, 0, 180_000))
        val c = TimelineMath.fitSelection(1_000, 2_000, 5_000, 0, 180_000); assertTrue(c.second - c.first >= 5_000)
    }

    // ---- selection
    @Test fun movingTheSelectionKeepsItsLengthAndStopsAtTheEdges() {
        assertEquals(50_000L to 80_000L, TimelineMath.moveSelection(40_000, 70_000, 10_000, 0, 180_000))
        assertEquals(150_000L to 180_000L, TimelineMath.moveSelection(140_000, 170_000, 99_000, 0, 180_000))
        assertEquals(0L to 30_000L, TimelineMath.moveSelection(10_000, 40_000, -99_000, 0, 180_000))
    }

    @Test fun handlesCannotCrossOrGoBelowTheMinimumLength() {
        assertEquals(59_000L, TimelineMath.clampStart(99_000, 60_000, 1_000, 0))
        assertEquals(41_000L, TimelineMath.clampEnd(0, 40_000, 1_000, 180_000))
        assertEquals(0L, TimelineMath.clampStart(-5, 60_000, 1_000, 0)); assertEquals(180_000L, TimelineMath.clampEnd(999_999, 40_000, 1_000, 180_000))
    }

    @Test fun windowIsAlwaysInsideTheDomain() {
        assertEquals(0L to 10_000L, TimelineMath.clampWindow(-5_000, 5_000, 5_000, 0, 180_000))
        assertEquals(170_000L to 180_000L, TimelineMath.clampWindow(175_000, 185_000, 5_000, 0, 180_000))
    }

    // ---- filmstrip
    @Test fun thumbnailTimesAreOrderedAndSnappedToWholeSeconds() {
        val t = TimelineMath.thumbTimes(0, 60_000, 12)
        assertEquals(12, t.size); assertEquals(t, t.sorted()); assertTrue(t.all { it % 1000 == 0L })
        assertEquals(12, t.distinct().size)
    }

    @Test fun smallPansReuseTheSameThumbnailKeys() {
        val s = seg(0, 5000)
        assertEquals(TimelineMath.thumbKey(s, 2100), TimelineMath.thumbKey(s, 2900))
        assertNotEquals(TimelineMath.thumbKey(s, 2100), TimelineMath.thumbKey(s, 3100))
        assertNotEquals(TimelineMath.thumbKey(s, 2100), TimelineMath.thumbKey(seg(5000, 10000), 7100))
    }
}
