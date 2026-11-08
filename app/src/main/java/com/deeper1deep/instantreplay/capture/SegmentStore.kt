package com.deeper1deep.instantreplay.capture

import java.io.File

/** A finished, independently playable buffer segment covering [startMs, endMs] in wall-clock time. */
data class Segment(val file: File, val startMs: Long, val endMs: Long) {
    val durationMs: Long get() = endMs - startMs
}

/** Result of choosing which segments make up a replay of the last N seconds. */
data class ReplayPlan(val segments: List<Segment>, val trimStartMs: Long)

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
}

/**
 * Owns the temporary rolling-buffer directory. Completed segments are named
 * `seg_<startMs>_<endMs>.mp4`; the one being written is `seg_<startMs>.part`.
 * Saved replays live elsewhere, so pruning here can never delete a saved clip.
 */
class SegmentStore(val dir: File) {
    private val inUse = HashSet<String>()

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

    @Synchronized
    fun lock(segments: List<Segment>) {
        segments.forEach { inUse.add(it.file.name) }
    }

    @Synchronized
    fun unlock(segments: List<Segment>) {
        segments.forEach { inUse.remove(it.file.name) }
    }

    /** Deletes segments older than [retainMs] (relative to [nowMs]) and trims to [maxBytes]. */
    @Synchronized
    fun prune(nowMs: Long, retainMs: Long, maxBytes: Long) {
        val all = completed()
        all.filter { it.endMs < nowMs - retainMs && it.file.name !in inUse }.forEach { it.file.delete() }
        var remaining = completed()
        var total = remaining.sumOf { it.file.length() }
        for (seg in remaining) {
            if (total <= maxBytes) break
            if (seg.file.name in inUse) continue
            total -= seg.file.length()
            seg.file.delete()
        }
    }

    /** Removes every leftover buffer file (called when a new recording session starts or stops). */
    @Synchronized
    fun clearAll() {
        dir.listFiles()?.forEach { if (it.name !in inUse) it.delete() }
    }

    fun totalBytes(): Long = dir.listFiles()?.sumOf { it.length() } ?: 0L

    companion object {
        private val NAME = Regex("""seg_(\d+)_(\d+)\.mp4""")

        fun parse(file: File): Segment? {
            val m = NAME.matchEntire(file.name) ?: return null
            return Segment(file, m.groupValues[1].toLong(), m.groupValues[2].toLong())
        }
    }
}
