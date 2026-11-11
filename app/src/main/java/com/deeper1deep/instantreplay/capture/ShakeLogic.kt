package com.deeper1deep.instantreplay.capture

import kotlin.math.sqrt

/**
 * Detects a deliberate shake: two strong jolts within [windowMs], then ignores further shakes for [cooldownMs].
 * Pure logic (no Android classes) so it can be unit-tested. [thresholdG] is the acceleration in g (resting ≈ 1 g).
 */
class ShakeLogic(private val thresholdG: Float, private val windowMs: Long = 900L, private val cooldownMs: Long = 3_000L) {
    private var firstJoltAt = -1L
    private var lastJoltAt = -1_000_000L
    private var lastTriggerAt = -1_000_000L

    /** Feed one accelerometer sample (m/s²). Returns true when a shake just completed. */
    fun onSample(tMs: Long, x: Float, y: Float, z: Float): Boolean {
        val g = sqrt(x * x + y * y + z * z) / 9.81f
        if (g < thresholdG) return false
        if (tMs - lastJoltAt < 150L) return false           // same jolt, still ringing
        lastJoltAt = tMs
        if (tMs - lastTriggerAt < cooldownMs) return false
        if (firstJoltAt < 0 || tMs - firstJoltAt > windowMs) { firstJoltAt = tMs; return false }
        firstJoltAt = -1L
        lastTriggerAt = tMs
        return true
    }

    companion object {
        /** 0 = low sensitivity (hard shake), 1 = medium, 2 = high. */
        fun thresholdFor(level: Int) = when (level) { 0 -> 3.0f; 2 -> 2.0f; else -> 2.5f }
    }
}
