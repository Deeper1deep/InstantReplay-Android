package com.deeper1deep.instantreplay.capture

import kotlin.math.max
import kotlin.math.min

/** One file of a preview playlist: play [clipStartMs, clipEndMs) of the segment (null end = to the end of the file). */
data class PlayItem(val segment: Segment, val clipStartMs: Long, val clipEndMs: Long?) {
    val lengthMs: Long get() = (clipEndMs ?: segment.durationMs) - clipStartMs
}

/**
 * The in-screen preview: exactly the segments and trim points [ReplayPlanner.planRange] gives the exporter, so what the
 * player shows is what a save will contain (same footage, same orientation run, same start and end).
 */
data class PreviewPlan(val items: List<PlayItem>, val startMs: Long, val endMs: Long, val clamped: Boolean, val cutByGeometry: Boolean) {
    /** Playlist position (item index and offset inside that item's clip) of a wall-clock moment, or null outside the plan. */
    fun locate(wallMs: Long): Pair<Int, Long>? {
        if (wallMs < startMs || wallMs > endMs) return null
        var acc = 0L
        items.forEachIndexed { i, it ->
            val from = it.segment.startMs + it.clipStartMs
            val to = from + it.lengthMs
            if (wallMs < to || i == items.lastIndex) return i to (wallMs - from).coerceIn(0L, it.lengthMs)
            acc += it.lengthMs
        }
        return null
    }

    /** Wall-clock time of [posMs] inside item [index]'s clip. */
    fun wallOf(index: Int, posMs: Long): Long {
        val it = items.getOrNull(index) ?: return endMs
        return (it.segment.startMs + it.clipStartMs + posMs).coerceIn(startMs, endMs)
    }
}

/** What the timeline bar shows for a stretch of time. Each kind is drawn with its own pattern, not only its own colour. */
enum class ZoneKind { AVAILABLE, GAP, EXPIRED }
data class Zone(val kind: ZoneKind, val startMs: Long, val endMs: Long)

object TimelineMath {
    /** Spans between two segments longer than this are "no data" rather than a normal hand-over. */
    const val GAP_MS = 1_500L

    fun previewPlan(all: List<Segment>, startMs: Long, endMs: Long): PreviewPlan? {
        val rp = ReplayPlanner.planRange(all, startMs, endMs) ?: return null
        val p = rp.plan
        val items = p.segments.mapIndexed { i, s ->
            PlayItem(s, if (i == 0) p.trimStartMs else 0L, if (i == p.segments.lastIndex) p.trimEndMs else null)
        }
        return PreviewPlan(items, rp.actualStartMs, rp.actualEndMs, rp.clamped, rp.cutByGeometry)
    }

    /** Splits [domainStart, domainEnd] into available footage, internal gaps and the part that already left the buffer. */
    fun coverage(all: List<Segment>, domainStart: Long, domainEnd: Long): List<Zone> {
        val segs = all.sortedBy { it.startMs }.filter { it.endMs > domainStart && it.startMs < domainEnd }
        if (segs.isEmpty()) return listOf(Zone(ZoneKind.EXPIRED, domainStart, domainEnd))
        val out = ArrayList<Zone>()
        if (segs.first().startMs > domainStart) out += Zone(ZoneKind.EXPIRED, domainStart, segs.first().startMs)
        var runStart = max(segs.first().startMs, domainStart); var runEnd = min(segs.first().endMs, domainEnd)
        for (s in segs.drop(1)) {
            if (s.startMs - runEnd > GAP_MS) {
                out += Zone(ZoneKind.AVAILABLE, runStart, runEnd); out += Zone(ZoneKind.GAP, runEnd, s.startMs)
                runStart = s.startMs
            }
            runEnd = min(s.endMs, domainEnd)
        }
        out += Zone(ZoneKind.AVAILABLE, runStart, runEnd)
        return out
    }

    /** Which kind of time [wallMs] is (null = beyond the newest footage). */
    fun zoneAt(zones: List<Zone>, wallMs: Long): ZoneKind? = zones.firstOrNull { wallMs >= it.startMs && wallMs < it.endMs }?.kind
        ?: zones.lastOrNull()?.takeIf { wallMs == it.endMs }?.kind

    /** The completed segment holding [wallMs], or null. */
    fun segmentAt(all: List<Segment>, wallMs: Long): Segment? = all.firstOrNull { wallMs >= it.startMs && wallMs < it.endMs }
        ?: all.lastOrNull { it.endMs == wallMs }

    /** Zoom keeping [anchor] at the same place on screen. Returns the new (start, end) of the visible window. */
    fun zoomAround(vs: Long, ve: Long, anchor: Long, factor: Double, minLen: Long, domStart: Long, domEnd: Long): Pair<Long, Long> {
        val maxLen = domEnd - domStart
        val len = ((ve - vs) * factor).toLong().coerceIn(min(minLen, maxLen), maxLen)
        val frac = ((anchor - vs).toDouble() / (ve - vs)).coerceIn(0.0, 1.0)
        val ns = (anchor - (len * frac).toLong()).coerceIn(domStart, domEnd - len)
        return ns to ns + len
    }

    /** Window that frames the selection with some margin. */
    fun fitSelection(selStart: Long, selEnd: Long, minLen: Long, domStart: Long, domEnd: Long): Pair<Long, Long> {
        val pad = ((selEnd - selStart) * 0.25).toLong().coerceAtLeast(2_000L)
        val len = (selEnd - selStart + 2 * pad).coerceIn(min(minLen, domEnd - domStart), domEnd - domStart)
        val ns = ((selStart + selEnd) / 2 - len / 2).coerceIn(domStart, domEnd - len)
        return ns to ns + len
    }

    /** Moves the whole selection by [d] ms without changing its length; it stops at the edges of the domain. */
    fun moveSelection(selStart: Long, selEnd: Long, d: Long, domStart: Long, domEnd: Long): Pair<Long, Long> {
        val len = selEnd - selStart
        val ns = (selStart + d).coerceIn(domStart, domEnd - len)
        return ns to ns + len
    }

    fun clampStart(v: Long, selEnd: Long, minSel: Long, domStart: Long) = v.coerceIn(domStart, selEnd - minSel)
    fun clampEnd(v: Long, selStart: Long, minSel: Long, domEnd: Long) = v.coerceIn(selStart + minSel, domEnd)

    /** Keeps the visible window inside the domain after any change. */
    fun clampWindow(vs: Long, ve: Long, minLen: Long, domStart: Long, domEnd: Long): Pair<Long, Long> {
        val len = (ve - vs).coerceIn(min(minLen, domEnd - domStart), domEnd - domStart)
        val ns = vs.coerceIn(domStart, domEnd - len)
        return ns to ns + len
    }

    /**
     * Times (wall clock, snapped to whole seconds) of the thumbnails for a window split into [slots] equal slots.
     * Snapping means panning a little re-uses cached frames instead of extracting new ones.
     */
    fun thumbTimes(vs: Long, ve: Long, slots: Int): List<Long> =
        (0 until slots).map { i -> val mid = vs + ((i + 0.5) * (ve - vs) / slots).toLong(); (mid / 1000L) * 1000L }

    fun thumbKey(seg: Segment, wallMs: Long) = "${seg.file.name}@${((wallMs - seg.startMs) / 1000L).coerceAtLeast(0L)}"
}
