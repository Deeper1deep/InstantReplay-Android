package com.deeper1deep.instantreplay

import com.deeper1deep.instantreplay.capture.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class EditModelTest {
    private val W = 1080; private val H = 2340

    @Test fun fitRatiosGiveExactShapesInsideTheFrame() {
        listOf(AspectMode.R16_9, AspectMode.R9_16, AspectMode.R1_1).forEach { m ->
            listOf(1080 to 2340, 2340 to 1080).forEach { (w, h) ->
                val k = CropMath.ratio(m, w, h)!!
                val px = CropMath.toPixels(CropMath.fit(k, w, h), w, h)
                assertTrue(px.left >= 0 && px.top >= 0 && px.right <= w && px.bottom <= h)
                assertEquals("$m $w x $h", k.toDouble(), px.width.toDouble() / px.height, k * 0.01)
            }
        }
    }

    @Test fun originalAspectIsTheFullFrame() {
        val r = CropMath.fit(CropMath.ratio(AspectMode.ORIGINAL, W, H)!!, W, H)
        assertTrue(CropMath.isFull(CropMath.toPixels(r, W, H), W, H))
    }

    @Test fun freeDragNeverLeavesTheFrameOrCollapses() {
        var r = NRect(0.2f, 0.2f, 0.8f, 0.8f)
        CropHandle.values().forEach { h ->
            listOf(-5f to -5f, 5f to 5f, -0.3f to 0.4f, 9f to -9f).forEach { (dx, dy) ->
                val n = CropMath.drag(r, h, dx, dy, null, W, H)
                assertTrue("$h $dx,$dy -> $n", n.l >= 0f && n.t >= 0f && n.r <= 1f && n.b <= 1f)
                assertTrue(n.w >= CropMath.MIN_FRAC - 1e-4f && n.h >= CropMath.MIN_FRAC - 1e-4f)
            }
        }
    }

    @Test fun eachEdgeMovesIndependently() {
        val r = NRect(0.1f, 0.1f, 0.9f, 0.9f)
        assertEquals(0.2f, CropMath.drag(r, CropHandle.L, 0.1f, 0.5f, null, W, H).l, 1e-5f)
        assertEquals(0.1f, CropMath.drag(r, CropHandle.L, 0.1f, 0.5f, null, W, H).t, 1e-5f)
        assertEquals(0.3f, CropMath.drag(r, CropHandle.T, 0.5f, 0.2f, null, W, H).t, 1e-5f)
        assertEquals(0.7f, CropMath.drag(r, CropHandle.R, -0.2f, 0f, null, W, H).r, 1e-5f)
        assertEquals(0.6f, CropMath.drag(r, CropHandle.B, 0f, -0.3f, null, W, H).b, 1e-5f)
    }

    @Test fun lockedRatioIsKeptWhileDraggingAnyHandle() {
        val k = 16f / 9f
        val start = CropMath.fit(k, W, H)
        CropHandle.values().filter { it != CropHandle.MOVE }.forEach { h ->
            listOf(0.05f to 0.05f, -0.1f to -0.1f, 0.2f to -0.3f, -4f to 4f).forEach { (dx, dy) ->
                val n = CropMath.drag(start, h, dx, dy, k, W, H)
                assertTrue("$h $n", n.l >= -1e-5f && n.t >= -1e-5f && n.r <= 1f + 1e-5f && n.b <= 1f + 1e-5f)
                val got = (n.w * W) / (n.h * H)
                assertEquals("$h $dx,$dy", k, got, k * 0.002f)
            }
        }
    }

    @Test fun moveStaysInsideAndKeepsSize() {
        val r = NRect(0.2f, 0.2f, 0.6f, 0.5f)
        val m = CropMath.move(r, 5f, 5f)
        assertEquals(r.w, m.w, 1e-5f); assertEquals(r.h, m.h, 1e-5f)
        assertEquals(1f, m.r, 1e-5f); assertEquals(1f, m.b, 1e-5f)
        val m2 = CropMath.move(r, -5f, -5f); assertEquals(0f, m2.l, 1e-5f); assertEquals(0f, m2.t, 1e-5f)
    }

    @Test fun pixelRectIsEvenAndInsideForAnyInput() {
        val rnd = java.util.Random(7)
        repeat(500) {
            val a = rnd.nextFloat(); val b = rnd.nextFloat(); val c = rnd.nextFloat(); val d = rnd.nextFloat()
            val r = NRect(minOf(a, b), minOf(c, d), maxOf(a, b), maxOf(c, d))
            val p = CropMath.toPixels(r, W, H)
            assertTrue(p.left % 2 == 0 && p.top % 2 == 0 && p.right % 2 == 0 && p.bottom % 2 == 0)
            assertTrue(p.width >= 2 && p.height >= 2 && p.left >= 0 && p.top >= 0 && p.right <= W && p.bottom <= H)
        }
    }

    @Test fun previewRectEqualsExportedPixels() {
        // The rectangle shown after a drag ends is snapped, and snapping again changes nothing: preview == export.
        val r = CropMath.snap(NRect(0.1234f, 0.2345f, 0.7777f, 0.9012f), W, H)
        val p = CropMath.toPixels(r, W, H)
        assertEquals(p, CropMath.toPixels(CropMath.snap(r, W, H), W, H))
        assertEquals(r, CropMath.fromPixels(p, W, H))
    }

    @Test fun ndcMatchesThePixelRect() {
        val p = CropRect(100, 200, 900, 1400)
        val n = CropMath.toNdc(p, W, H)
        // (left,right,bottom,top); convert back to pixels
        assertEquals(p.left.toDouble(), ((n[0] + 1) / 2 * W).toDouble(), 1e-3)
        assertEquals(p.right.toDouble(), ((n[1] + 1) / 2 * W).toDouble(), 1e-3)
        assertEquals(p.bottom.toDouble(), ((1 - n[2]) / 2 * H).toDouble(), 1e-3)
        assertEquals(p.top.toDouble(), ((1 - n[3]) / 2 * H).toDouble(), 1e-3)
        val full = CropMath.toNdc(CropRect(0, 0, W, H), W, H)
        assertArrayEquals(floatArrayOf(-1f, 1f, -1f, 1f), full, 1e-6f)
    }

    @Test fun rotationSwapsDisplaySizeAndRotatesTheCrop() {
        assertEquals(H to W, CropMath.displaySize(W, H, 1))
        assertEquals(W to H, CropMath.displaySize(W, H, 2))
        val r = NRect(0.1f, 0.2f, 0.5f, 0.9f)
        var x = r; repeat(4) { x = CropMath.rotateCw(x) }
        assertEquals(r.l, x.l, 1e-5f); assertEquals(r.t, x.t, 1e-5f); assertEquals(r.r, x.r, 1e-5f); assertEquals(r.b, x.b, 1e-5f)
        val cw = CropMath.rotateCw(r); val back = CropMath.rotateCcw(cw)
        assertEquals(r.l, back.l, 1e-5f); assertEquals(r.b, back.b, 1e-5f)
        // a rectangle in the top-left corner of a portrait frame moves to the top-right after turning clockwise
        val tl = CropMath.rotateCw(NRect(0f, 0f, 0.5f, 0.25f))
        assertEquals(NRect(0.75f, 0f, 1f, 0.5f), tl)
    }

    @Test fun squareCropIsSquareForPortraitAndLandscapeSources() {
        listOf(1080 to 2340, 2340 to 1080).forEach { (w, h) ->
            val p = CropMath.toPixels(CropMath.fit(1f, w, h), w, h)
            assertTrue(abs(p.width - p.height) <= 2)
            assertTrue(abs(minOf(w, h) - maxOf(p.width, p.height)) <= 2)
        }
    }

    @Test fun edgeSlidersRespectMinimumAndBounds() {
        val r = NRect(0.1f, 0.1f, 0.9f, 0.9f)
        assertEquals(0.9f - CropMath.MIN_FRAC, CropMath.withEdge(r, CropHandle.L, 2f).l, 1e-5f)
        assertEquals(0f, CropMath.withEdge(r, CropHandle.T, -1f).t, 1e-5f)
        assertEquals(1f, CropMath.withEdge(r, CropHandle.R, 3f).r, 1e-5f)
    }

    @Test fun hitTestPrefersCornersThenEdgesThenInside() {
        val r = NRect(0.2f, 0.2f, 0.8f, 0.8f)
        assertEquals(CropHandle.TL, CropMath.hitTest(r, 0.21f, 0.19f, 0.05f, 0.05f))
        assertEquals(CropHandle.R, CropMath.hitTest(r, 0.79f, 0.5f, 0.05f, 0.05f))
        assertEquals(CropHandle.MOVE, CropMath.hitTest(r, 0.5f, 0.5f, 0.05f, 0.05f))
        assertNull(CropMath.hitTest(r, 0.05f, 0.05f, 0.05f, 0.05f))
    }

    @Test fun historyUndoRedoResetWork() {
        val s0 = EditState(0, 10_000)
        val h = EditHistory(s0)
        assertFalse(h.canUndo)
        val s1 = s0.copy(trimStart = 1000); val s2 = s1.copy(crop = NRect(0.1f, 0.1f, 0.9f, 0.9f)); val s3 = s2.copy(quarterTurns = 1)
        assertTrue(h.commit(s1)); assertTrue(h.commit(s2)); assertTrue(h.commit(s3))
        assertFalse(h.commit(s3))                                   // no-op is not recorded
        assertEquals(s2, h.undo()); assertEquals(s1, h.undo())
        assertTrue(h.canRedo); assertEquals(s2, h.redo())
        h.commit(s2.copy(mute = true)); assertFalse(h.canRedo)      // a new edit clears redo
        assertEquals(s0, h.reset()); assertTrue(h.canUndo)          // reset can be undone
        assertEquals(s2.copy(mute = true), h.undo())
    }

    @Test fun needsReencodeOnlyWhenCropOrRotateChangesThePicture() {
        val s = EditState(0, 5000)
        assertFalse(s.needsReencode(W, H))
        assertTrue(s.copy(quarterTurns = 1).needsReencode(W, H))
        assertTrue(s.copy(crop = NRect(0f, 0f, 0.5f, 1f)).needsReencode(W, H))
        assertFalse(s.copy(trimStart = 1000, mute = true).needsReencode(W, H))
    }
}
