package com.deeper1deep.instantreplay.capture

/**
 * Decides which size the encoder must follow: what MediaProjection reports as the captured content
 * (API 34+, covers single-app windows and rotation) or what the display reports. The two can
 * disagree for a while after a rotation (e.g. the app is in the background and its Configuration is
 * stale), so the most recent change wins instead of trusting one source blindly.
 */
class SourceTracker {
    private var content: Pair<Int, Int>? = null
    private var contentAt = Long.MIN_VALUE
    private var lastReal: Pair<Int, Int>? = null
    private var realAt = Long.MIN_VALUE

    @Synchronized fun onContent(w: Int, h: Int, nowMs: Long) {
        if (w <= 0 || h <= 0) return
        content = w to h; contentAt = nowMs
    }

    @Synchronized fun current(realW: Int, realH: Int, nowMs: Long): Pair<Int, Int> {
        val real = realW to realH
        if (lastReal != real) { lastReal = real; realAt = nowMs }
        val c = content
        return if (c != null && contentAt >= realAt) c else real
    }
}
