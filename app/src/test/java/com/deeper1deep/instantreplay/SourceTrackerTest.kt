package com.deeper1deep.instantreplay

import com.deeper1deep.instantreplay.capture.EncoderConfig
import com.deeper1deep.instantreplay.capture.SourceTracker
import com.deeper1deep.instantreplay.data.Compression
import com.deeper1deep.instantreplay.data.Quality
import org.junit.Assert.assertEquals
import org.junit.Test

class SourceTrackerTest {
    private fun enc(s: Pair<Int, Int>) = EncoderConfig.compute(s.first, s.second, Quality.AUTO, 30, Compression.BALANCED, false)
        .let { it.width to it.height }

    @Test fun portraitThenContentLandscapeWithStaleDisplayFollowsContent() {
        val t = SourceTracker()
        assertEquals(1080 to 2340, t.current(1080, 2340, 0))
        t.onContent(2340, 1080, 1000)                     // display still reports portrait (the bug in the log)
        assertEquals(2340 to 1080, t.current(1080, 2340, 1500))
        assertEquals(2340 to 1080, enc(t.current(1080, 2340, 2000)))
    }

    @Test fun landscapeThenPortrait() {
        val t = SourceTracker()
        assertEquals(2340 to 1080, t.current(2340, 1080, 0))
        t.onContent(1080, 2340, 1000)
        assertEquals(1080 to 2340, t.current(2340, 1080, 1200))
    }

    @Test fun repeatedFlipsAlwaysEndOnTheLastOrientation() {
        val t = SourceTracker(); var now = 0L; t.current(1080, 2340, 0)
        var last = 1080 to 2340
        repeat(7) { i ->
            val c = if (i % 2 == 0) 2340 to 1080 else 1080 to 2340
            now += 1000; t.onContent(c.first, c.second, now); last = c
            now += 500
            assertEquals(c, t.current(1080, 2340, now))
        }
        assertEquals(last, t.current(1080, 2340, now + 1))
    }

    @Test fun displayRotationWithoutContentCallbackStillWins() {
        val t = SourceTracker()
        t.current(1080, 2340, 0)
        t.onContent(1080, 2340, 100)
        assertEquals(2340 to 1080, t.current(2340, 1080, 5000))   // display changed later than content
    }

    @Test fun singleAppWindowSizeIsUsedWhenDisplayUnchanged() {
        val t = SourceTracker()
        t.current(1080, 2340, 0)
        t.onContent(918, 1170, 500)
        assertEquals(918 to 1170, t.current(1080, 2340, 900))
    }

    @Test fun finalSizeIsNeverLetterboxed() {
        val o = enc(2340 to 1080)
        assertEquals(2340 to 1080, o)
    }
}
