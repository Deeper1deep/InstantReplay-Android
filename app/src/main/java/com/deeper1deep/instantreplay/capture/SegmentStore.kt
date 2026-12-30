package com.deeper1deep.instantreplay.capture

import java.io.File

/** A finished, independently playable buffer segment covering [startMs, endMs] in wall-clock time. */
data class Segment(val file: File, val startMs: Long, val endMs: Long, val width: Int = 0, val height: Int = 0) {
    val durationMs: Long get() = endMs - startMs
    fun sameGeometry(o: Segment) = width == o.width && height == o.height
}

/** Keeps only the newest unbroken run of segments that share the same video size (an orientation change splits runs). */
internal fun trailingSameGeometry(sorted: List<Segment>): List<Segment> {
    if (sorted.isEmpty()) return sorted
    val last = sorted.last()
    var i = sorted.size - 1
    while (i > 0 && sorted[i - 1].sameGeometry(last)) i--
    return sorted.subList(i, sorted.size)
}

/** Result of choosing which segments make up a replay of the last N seconds. */
data class ReplayPlan(
    val segments: List<Segment>,
    val trimStartMs: Long,
    /** True when older footage was left out because the screen orientation/size changed. */
    val cutByGeometry: Boolean = false,
    /** Offset inside the LAST segment (from its start) where the clip ends; null = keep it whole. */
    val trimEndMs: Long? = null,
)

/** A range request resolved against what is still on disk. */
data class RangePlan(val plan: ReplayPlan, val actualStartMs: Long, val actualEndMs: Long, val clamped: Boolean, val cutByGeometry: Boolean = false)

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
        val inWindow = sorted.filter { it.endMs > cutoff }
        if (inWindow.isEmpty()) return null
        // Never join clips of different sizes (rotation): use the newest run of identical geometry.
        val chosen = trailingSameGeometry(inWindow)
        val trim = (cutoff - chosen.first().startMs).coerceAtLeast(0L)
        return ReplayPlan(chosen, trim, cutByGeometry = chosen.size < inWindow.size)
    }

    /**
     * Resolves an absolute wall-clock range [startMs, endMs] against the segments still available.
     * Parts that have already been pruned are clamped away ([RangePlan.clamped] reports it).
     * Returns null when nothing of the range is left.
     */
    fun planRange(all: List<Segment>, startMs: Long, endMs: Long): RangePlan? {
        if (all.isEmpty() || endMs <= startMs) return null
        val sorted = all.sortedBy { it.startMs }
        val overlapping = sorted.filter { it.endMs > startMs && it.startMs < endMs }
        if (overlapping.isEmpty()) return null
        val chosen = trailingSameGeometry(overlapping)
        val cut = chosen.size < overlapping.size
        val first = chosen.first(); val last = chosen.last()
        val effStart = maxOf(startMs, first.startMs)
        val effEnd = minOf(endMs, last.endMs)
        if (effEnd <= effStart) return null
        val trimEnd = (effEnd - last.startMs).takeIf { it < last.durationMs }
        return RangePlan(
            ReplayPlan(chosen, effStart - first.startMs, cut, trimEnd),
            effStart, effEnd, clamped = effStart > startMs || effEnd < endMs, cutByGeometry = cut,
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

    /** The buffer folder lives in the cache, which Android or the user can wipe mid-session, so it is re-created every time. */
    fun newPartFile(startMs: Long): File { dir.mkdirs(); return File(dir, "seg_$startMs.part") }

    /** The segment currently being written (start time and size so far), or null. Never opened, only described. */
    fun inProgress(): Pair<Long, Long>? =
        (dir.listFiles() ?: emptyArray()).mapNotNull { f -> PART.matchEntire(f.name)?.let { it.groupValues[1].toLong() to f.length() } }.maxByOrNull { it.first }

    /** Renames a finished part file to its final name. */
    fun finish(part: File, startMs: Long, endMs: Long, width: Int = 0, height: Int = 0): Segment? {
        val geo = if (width > 0 && height > 0) "_${width}x$height" else ""
        val target = File(dir, "seg_${startMs}_$endMs$geo.mp4")
        return if (part.renameTo(target)) Segment(target, startMs, endMs, width, height) else null
    }

    @Synchronized
    fun completed(): List<Segment> =
        (dir.listFiles() ?: emptyArray()).mapNotNull { parse(it) }.sortedBy { it.startMs }

    fun lock(segments: List<Segment>) = synchronized(inUse) { segments.forEach { inUse[it.file.name] = (inUse[it.file.name] ?: 0) + 1 } }

    /**
     * Locks every completed segment overlapping [startMs, endMs] in one step, so the pruner
     * (which takes the same monitor) cannot delete footage a queued save is about to read.
     * Returns the locked segments; the caller must [unlock] them when done.
     */
    fun lockOverlapping(startMs: Long, endMs: Long): List<Segment> = synchronized(inUse) {
        val segs = completed().filter { it.endMs > startMs && it.startMs < endMs }
        lock(segs)
        segs
    }

    fun unlock(segments: List<Segment>) = synchronized(inUse) { segments.forEach { val n = (inUse[it.file.name] ?: 0) - 1; if (n <= 0) inUse.remove(it.file.name) else inUse[it.file.name] = n } }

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
        /** Reference-counted: overlapping saves may hold the same segment; it is released only when the last holder is done. */
        private val inUse = HashMap<String, Int>()
        private val NAME = Regex("""seg_(\d+)_(\d+)(?:_(\d+)x(\d+))?\.mp4""")
        private val PART = Regex("""seg_(\d+)\.part""")

        fun parse(file: File): Segment? {
            val m = NAME.matchEntire(file.name) ?: return null
            return Segment(file, m.groupValues[1].toLong(), m.groupValues[2].toLong(),
                m.groupValues[3].toIntOrNull() ?: 0, m.groupValues[4].toIntOrNull() ?: 0)
        }
    }
}
