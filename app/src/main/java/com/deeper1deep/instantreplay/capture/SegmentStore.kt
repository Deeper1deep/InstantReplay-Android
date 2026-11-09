package com.deeper1deep.instantreplay.capture

import java.io.File

/** A finished, independently playable buffer segment covering [startMs, endMs] in wall-clock time. */
data class Segment(val file: File, val startMs: Long, val endMs: Long) {
    val durationMs: Long get() = endMs - startMs
}

/** Result of choosing which segments make up a replay of the last N seconds. */
data class ReplayPlan(
    val segments: List<Segment>,
    val trimStartMs: Long,
    /** Offset inside the LAST segment (from its start) where the clip ends; null = keep it whole. */
    val trimEndMs: Long? = null,
)

/** A range request resolved against what is still on disk. */
data class RangePlan(val plan: ReplayPlan, val actualStartMs: Long, val actualEndMs: Long, val clamped: Boolean)

object ReplayPlanner {
    /**
     * Picks the segments covering the last [seconds] before the end of the newest segment.
     * [trimStartMs] is the offset inside the first chosen segment where the replay should begin.
     */
    fun plan(all: List<Segment>, seconds: Int): ReplayPlan? {
        if (all.isEmpty()) return null
        val sorted = all.sortedBy { it.startMs }
        val end = sorted.last().endMs
        val cutoff = end - seconds * 1000L
        val chosen = sorted.filter { it.endMs > cutoff }
        if (chosen.isEmpty()) return null
        val trim = (cutoff - chosen.first().startMs).coerceAtLeast(0L)
        return ReplayPlan(chosen, trim)
    }

    /**
     * Resolves an absolute wall-clock range [startMs, endMs] against the segments still available.
     * Parts that have already been pruned are clamped away ([RangePlan.clamped] reports it).
     * Returns null when nothing of the range is left.
     */
    fun planRange(all: List<Segment>, startMs: Long, endMs: Long): RangePlan? {
        if (all.isEmpty() || endMs <= startMs) return null
        val sorted = all.sortedBy { it.startMs }
        val chosen = sorted.filter { it.endMs > startMs && it.startMs < endMs }
        if (chosen.isEmpty()) return null
        val first = chosen.first(); val last = chosen.last()
        val effStart = maxOf(startMs, first.startMs)
        val effEnd = minOf(endMs, last.endMs)
        if (effEnd <= effStart) return null
        val trimEnd = (effEnd - last.startMs).takeIf { it < last.durationMs }
        return RangePlan(
            ReplayPlan(chosen, effStart - first.startMs, trimEnd),
            effStart, effEnd, clamped = effStart > startMs || effEnd < endMs,
        )
    }
}

/**
 * Owns the temporary rolling-buffer directory. Completed segments are named
 * `seg_<startMs>_<endMs>.mp4`; the one being written is `seg_<startMs>.part`.
 * Saved replays live elsewhere, so pruning here can never delete a saved clip.
 */
class SegmentStore(val dir: File) {
    init {
        dir.mkdirs()
    }

    fun newPartFile(startMs: Long) = File(dir, "seg_$startMs.part")

    /** Renames a finished part file to its final name. */
    fun finish(part: File, startMs: Long, endMs: Long): Segment? {
        val target = File(dir, "seg_${startMs}_$endMs.mp4")
        return if (part.renameTo(target)) Segment(target, startMs, endMs) else null
    }

    @Synchronized
    fun completed(): List<Segment> =
        (dir.listFiles() ?: emptyArray()).mapNotNull { parse(it) }.sortedBy { it.startMs }

    fun lock(segments: List<Segment>) = synchronized(inUse) { segments.forEach { inUse.add(it.file.name) } }

    fun unlock(segments: List<Segment>) = synchronized(inUse) { segments.forEach { inUse.remove(it.file.name) } }

    /** Deletes segments older than [retainMs] (relative to [nowMs]) and trims to [maxBytes]. */
    fun prune(nowMs: Long, retainMs: Long, maxBytes: Long) = synchronized(inUse) {
        val all = completed()
        all.filter { it.endMs < nowMs - retainMs && it.file.name !in inUse }.forEach { it.file.delete() }
        val remaining = completed()
        var total = remaining.sumOf { it.file.length() }
        for (seg in remaining) {
            if (total <= maxBytes) break
            if (seg.file.name in inUse) continue
            total -= seg.file.length()
            seg.file.delete()
        }
    }

    /** Removes every leftover buffer file (called when a new recording session starts or stops). */
    fun clearAll() = synchronized(inUse) {
        dir.listFiles()?.forEach { if (it.name !in inUse) it.delete() }
    }

    fun totalBytes(): Long = dir.listFiles()?.sumOf { it.length() } ?: 0L

    companion object {
        /** Process-wide: the UI (timeline) and the recorder service both lock segments they read. */
        private val inUse = HashSet<String>()
        private val NAME = Regex("""seg_(\d+)_(\d+)\.mp4""")

        fun parse(file: File): Segment? {
            val m = NAME.matchEntire(file.name) ?: return null
            return Segment(file, m.groupValues[1].toLong(), m.groupValues[2].toLong())
        }
    }
}
