package com.deeper1deep.instantreplay

import com.deeper1deep.instantreplay.capture.BorderAnalyzer
import com.deeper1deep.instantreplay.capture.BorderAnalyzer.Result
import com.deeper1deep.instantreplay.capture.CropRect
import com.deeper1deep.instantreplay.capture.LumaFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class BorderAnalyzerTest {
    /** A frame whose picture lives in [x0,x1)×[y0,y1); everything else is black (plus optional sensor/compression noise). */
    private fun frame(w: Int, h: Int, x0: Int, y0: Int, x1: Int, y1: Int, rnd: Random, lo: Int = 60, hi: Int = 230, noise: Int = 0): LumaFrame {
        val a = ByteArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val inside = x in x0 until x1 && y in y0 until y1
            a[y * w + x] = (if (inside) rnd.nextInt(lo, hi + 1) else if (noise > 0) rnd.nextInt(noise + 1) else 0).toByte()
        }
        return LumaFrame(w, h, a)
    }

    private fun frames(n: Int, w: Int, h: Int, x0: Int, y0: Int, x1: Int, y1: Int, seed: Int = 1, lo: Int = 60, hi: Int = 230, noise: Int = 0) =
        (0 until n).map { frame(w, h, x0, y0, x1, y1, Random(seed * 100 + it), lo, hi, noise) }

    private fun crop(r: Result) = (r as? Result.Crop)?.rect ?: error("expected a crop but got $r")

    private fun assertEvenAndInside(r: CropRect, w: Int, h: Int) {
        assertTrue(r.left >= 0 && r.top >= 0 && r.right <= w && r.bottom <= h)
        assertEquals(0, r.width % 2); assertEquals(0, r.height % 2)
    }

    @Test fun matchWithBlackBarsOnTheSides() {
        val r = crop(BorderAnalyzer.analyze(frames(12, 320, 180, 60, 0, 260, 180)))
        assertTrue("left ${r.left}", r.left in 56..60); assertTrue("right ${r.right}", r.right in 260..264)
        assertEquals(0, r.top); assertEquals(180, r.bottom)
        assertEvenAndInside(r, 320, 180)
    }

    @Test fun blackBarsTopAndBottom() {
        val r = crop(BorderAnalyzer.analyze(frames(12, 320, 240, 0, 30, 320, 210)))
        assertTrue(r.top in 26..30); assertTrue(r.bottom in 210..214)
        assertEquals(0, r.left); assertEquals(320, r.right)
    }

    @Test fun bordersOnAllFourSides() {
        val r = crop(BorderAnalyzer.analyze(frames(12, 320, 240, 40, 30, 280, 210)))
        assertTrue(r.left in 36..40 && r.right in 280..284 && r.top in 26..30 && r.bottom in 210..214)
    }

    @Test fun noBordersKeepsTheOriginal() {
        assertTrue(BorderAnalyzer.analyze(frames(12, 320, 180, 0, 0, 320, 180)) is Result.Keep)
    }

    @Test fun tinyBordersAreNotWorthCropping() {
        assertTrue(BorderAnalyzer.analyze(frames(12, 320, 180, 2, 0, 318, 180)) is Result.Keep)
    }

    @Test fun darkScenesDoNotShrinkTheResult() {
        // 4 bright frames show the whole picture; 8 frames are very dark and only light a small part of it
        val bright = frames(4, 320, 180, 60, 0, 260, 180)
        val dark = (0 until 8).map { frame(320, 180, 120, 60, 180, 120, Random(900 + it)) }
        val r = crop(BorderAnalyzer.analyze(bright + dark))
        assertTrue("left ${r.left}", r.left <= 60); assertTrue("right ${r.right}", r.right >= 260)
    }

    @Test fun allDarkVideoIsLeftAlone() {
        val dark = (0 until 12).map { frame(320, 180, 60, 0, 260, 180, Random(it), lo = 0, hi = 14) }
        assertTrue(BorderAnalyzer.analyze(dark) is Result.Keep)
    }

    @Test fun tooFewUsableFramesIsNotEnough() {
        val f = frames(2, 320, 180, 60, 0, 260, 180)
        assertTrue(BorderAnalyzer.analyze(f) is Result.Keep)
    }

    @Test fun portraitVideo() {
        val r = crop(BorderAnalyzer.analyze(frames(12, 180, 320, 0, 50, 180, 270)))
        assertTrue(r.top in 46..50 && r.bottom in 270..274); assertEquals(0, r.left); assertEquals(180, r.right)
        assertTrue(r.height > r.width)
    }

    @Test fun landscapeVideo() {
        val r = crop(BorderAnalyzer.analyze(frames(12, 640, 360, 100, 0, 540, 360)))
        assertTrue(r.width > r.height); assertEvenAndInside(r, 640, 360)
    }

    @Test fun constantlyChangingLightingStillGivesTheSameRectangle() {
        val varied = (0 until 14).map { frame(320, 180, 60, 0, 260, 180, Random(it), lo = (it * 15) % 120 + 30, hi = 255) }
        val r = crop(BorderAnalyzer.analyze(varied))
        assertTrue(r.left in 56..60 && r.right in 260..264)
    }

    @Test fun unusualOddDimensions() {
        val r = crop(BorderAnalyzer.analyze(frames(12, 321, 181, 61, 0, 259, 181)))
        assertEvenAndInside(r, 321, 181)
        assertTrue(r.left <= 61 && r.right >= 259 && r.top == 0 && r.bottom >= 181 - 1)
    }

    @Test fun darkNoiseInTheBarsIsIgnored() {
        val r = crop(BorderAnalyzer.analyze(frames(12, 320, 180, 60, 0, 260, 180, noise = 12)))
        assertTrue(r.left in 56..60 && r.right in 260..264)
    }

    @Test fun neverCutsPictureAcrossManyRandomLayouts() {
        for (seed in 1..40) {
            val rnd = Random(seed)
            val x0 = rnd.nextInt(0, 110); val x1 = rnd.nextInt(210, 321)
            val y0 = rnd.nextInt(0, 50); val y1 = rnd.nextInt(130, 181)
            val res = BorderAnalyzer.analyze(frames(10, 320, 180, x0, y0, x1, y1, seed = seed))
            if (res is Result.Crop) {
                assertTrue("seed $seed left", res.rect.left <= x0); assertTrue("seed $seed right", res.rect.right >= x1)
                assertTrue("seed $seed top", res.rect.top <= y0); assertTrue("seed $seed bottom", res.rect.bottom >= y1)
                assertEvenAndInside(res.rect, 320, 180)
            }
        }
    }

    @Test fun pictureAreaThatKeepsChangingIsNotCropped() {
        val a = frames(6, 320, 180, 20, 0, 300, 180, seed = 1)
        val b = frames(6, 320, 180, 110, 0, 210, 180, seed = 2)
        val mixed = a.zip(b).flatMap { listOf(it.first, it.second) }   // even/odd frames disagree
        assertTrue(BorderAnalyzer.analyze(mixed) is Result.Keep)
    }

    @Test fun suspiciouslySmallPictureIsNotCropped() {
        assertTrue(BorderAnalyzer.analyze(frames(12, 320, 180, 150, 80, 190, 110)) is Result.Keep)
    }

    @Test fun mismatchedFrameSizesAreRefused() {
        val f = frames(5, 320, 180, 60, 0, 260, 180) + frames(5, 160, 90, 30, 0, 130, 90)
        assertTrue(BorderAnalyzer.analyze(f) is Result.Keep)
    }

    @Test fun scalingBackToFullSizeRoundsOutwardAndStaysEven() {
        val small = CropRect(58, 0, 262, 180)       // found on a 320x180 analysis frame
        val full = BorderAnalyzer.scaleOutward(small, 320, 180, 2340, 1316)
        assertTrue(full.left <= 58 * 2340 / 320 && full.right >= 262 * 2340 / 320)
        assertEvenAndInside(full, 2340, 1316)
        assertEquals(0, full.top); assertEquals(1316, full.bottom)
    }
}
