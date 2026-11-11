package com.deeper1deep.instantreplay

import com.deeper1deep.instantreplay.capture.AppTagger
import com.deeper1deep.instantreplay.capture.ShakeLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartSaveTest {
    private val rest = Triple(0f, 0f, 9.81f)

    @Test fun restingPhoneNeverTriggers() {
        val s = ShakeLogic(2.5f)
        assertFalse((0..2000).any { s.onSample(it * 10L, rest.first, rest.second, rest.third) })
    }

    @Test fun twoStrongJoltsTrigger() {
        val s = ShakeLogic(2.5f)
        assertFalse(s.onSample(1_000, 0f, 0f, 40f))
        assertFalse(s.onSample(1_050, 0f, 0f, 40f))   // same jolt ringing, ignored
        assertTrue(s.onSample(1_400, 30f, 0f, 20f))
    }

    @Test fun singleJoltOrSlowRepeatsDoNotTrigger() {
        val s = ShakeLogic(2.5f)
        assertFalse(s.onSample(1_000, 0f, 0f, 40f))
        assertFalse(s.onSample(2_500, 0f, 0f, 40f))   // too late to pair with the first
        assertTrue(s.onSample(2_900, 0f, 0f, 40f))
    }

    @Test fun cooldownBlocksImmediateRetrigger() {
        val s = ShakeLogic(2.5f)
        s.onSample(1_000, 0f, 0f, 40f); assertTrue(s.onSample(1_300, 0f, 0f, 40f))
        assertFalse(s.onSample(1_600, 0f, 0f, 40f)); assertFalse(s.onSample(1_900, 0f, 0f, 40f))
        s.onSample(5_000, 0f, 0f, 40f); assertTrue(s.onSample(5_300, 0f, 0f, 40f))
    }

    @Test fun lowSensitivityNeedsAHarderShake() {
        val gentle = 2.7f * 9.81f
        val low = ShakeLogic(ShakeLogic.thresholdFor(0)); low.onSample(0, 0f, 0f, gentle)
        assertFalse(low.onSample(300, 0f, 0f, gentle))
        val high = ShakeLogic(ShakeLogic.thresholdFor(2)); high.onSample(0, 0f, 0f, gentle)
        assertTrue(high.onSample(300, 0f, 0f, gentle))
    }

    private val own = setOf("com.me", "com.android.systemui", "home")

    @Test fun picksLongestAppsInsideTheClipAndSkipsSystemOnes() {
        val ev = listOf(0L to "game", 40_000L to "home", 50_000L to "chat", 58_000L to "game")
        // clip = 30s..60s : game 10s, home 10s (excluded), chat 8s, game 2s more
        assertEquals(listOf("game", "chat"), AppTagger.pickPackages(ev, 30_000, 60_000, own))
    }

    @Test fun appBeforeTheClipStartCountsAndShortUseIsIgnored() {
        val ev = listOf(0L to "game", 40_000L to "chat")      // game was already in front when the clip began
        assertEquals(listOf("chat", "game"), AppTagger.pickPackages(ev, 30_000, 60_000, own))
        assertEquals(listOf("chat"), AppTagger.pickPackages(ev, 30_000, 60_000, own, max = 1))
        assertEquals(listOf("game"), AppTagger.pickPackages(listOf(0L to "game", 59_000L to "chat"), 30_000, 60_000, own))
    }

    @Test fun noEventsMeansNoTags() = assertTrue(AppTagger.pickPackages(emptyList(), 0, 10_000, own).isEmpty())
}
