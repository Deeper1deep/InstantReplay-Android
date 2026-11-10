package com.deeper1deep.instantreplay.data

/**
 * Display-only clock for the recording screen. It loops inside the chosen buffer length
 * (0:00 → just under the buffer length → 0:00 …). It never influences which footage is kept or saved:
 * the rolling buffer and the save planner use the real timestamps of the segments on disk.
 */
object BufferClock {
    fun cycleSeconds(elapsedMs: Long, bufferMinutes: Int): Int {
        val cycle = (bufferMinutes.coerceAtLeast(1) * 60L)
        val s = (elapsedMs.coerceAtLeast(0L) / 1000L)
        return (s % cycle).toInt()
    }
}
