package com.deeper1deep.instantreplay.capture

/** Ignores an identical save request that arrives again within [windowMs] (double tap, tile + overlay, shake bounce). */
class SaveGate(private val windowMs: Long = 1_200L) {
    private val last = HashMap<Int, Long>()

    @Synchronized fun allow(key: Int, nowMs: Long): Boolean {
        val prev = last[key]
        if (prev != null && nowMs - prev in 0 until windowMs) return false
        last[key] = nowMs
        return true
    }
}
