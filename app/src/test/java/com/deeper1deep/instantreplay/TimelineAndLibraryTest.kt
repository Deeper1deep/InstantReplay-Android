package com.deeper1deep.instantreplay

import com.deeper1deep.instantreplay.capture.ReplayPlanner
import com.deeper1deep.instantreplay.capture.Segment
import com.deeper1deep.instantreplay.capture.SegmentStore
import com.deeper1deep.instantreplay.data.ClipMeta
import com.deeper1deep.instantreplay.data.ClipMetaStore
import com.deeper1deep.instantreplay.data.ClipQuery
import com.deeper1deep.instantreplay.data.ClipSearch
import com.deeper1deep.instantreplay.data.LibSort
import com.deeper1deep.instantreplay.data.ReplayItem
import com.deeper1deep.instantreplay.ui.coveredMs
import com.deeper1deep.instantreplay.ui.uniqueEditName
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TimelineAndLibraryTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun seg(s: Long, e: Long) = Segment(File("seg_${s}_$e.mp4"), s, e)
    // six 5-second segments: 0-5, 5-10 ... 25-30 (seconds)
    private val six = (0 until 6).map { seg(it * 5000L, (it + 1) * 5000L) }

    @Test fun rangeInMiddleSelectsOnlyOverlappingSegments() {
        val r = ReplayPlanner.planRange(six, 7_000, 18_000)!!
        assertEquals(listOf(5000L, 10000L, 15000L), r.plan.segments.map { it.startMs })
        assertEquals(2_000L, r.plan.trimStartMs)          // 7 s inside the segment starting at 5 s
        assertEquals(3_000L, r.plan.trimEndMs)            // 18 s inside the segment starting at 15 s
        assertFalse(r.clamped)
        assertEquals(7_000L, r.actualStartMs); assertEquals(18_000L, r.actualEndMs)
    }

    @Test fun rangeEndingOnSegmentBoundaryKeepsWholeLastSegment() {
        val r = ReplayPlanner.planRange(six, 0, 30_000)!!
        assertEquals(6, r.plan.segments.size); assertEquals(0L, r.plan.trimStartMs); assertNull(r.plan.trimEndMs)
    }

    @Test fun expiredStartIsClampedAndReported() {
        val remaining = six.drop(2)                        // 0-10 s already pruned
        val r = ReplayPlanner.planRange(remaining, 3_000, 16_000)!!
        assertTrue(r.clamped)
        assertEquals(10_000L, r.actualStartMs); assertEquals(0L, r.plan.trimStartMs)
    }

    @Test fun fullyExpiredOrInvalidRangeReturnsNull() {
        assertNull(ReplayPlanner.planRange(six.drop(3), 0, 9_000))
        assertNull(ReplayPlanner.planRange(six, 10_000, 10_000))
        assertNull(ReplayPlanner.planRange(emptyList(), 0, 5_000))
    }

    @Test fun coverageCountsOnlyAvailableTime() {
        assertEquals(10_000L, coveredMs(six.drop(2).take(2), 0, 30_000))
        assertEquals(3_000L, coveredMs(six, 1_000, 4_000))
    }

    @Test fun lockedSegmentsSurvivePruneFromAnotherStoreInstance() {
        val dir = tmp.newFolder("buf")
        val a = SegmentStore(dir); val b = SegmentStore(dir)
        val f = File(dir, "seg_0_5000.mp4").apply { writeText("x") }
        val s = SegmentStore.parse(f)!!
        a.lock(listOf(s))                                   // e.g. the timeline exporting
        b.prune(nowMs = 10_000_000L, retainMs = 1000L, maxBytes = 0L)   // e.g. the recorder pruning
        assertTrue(f.exists())
        a.unlock(listOf(s))
        b.prune(10_000_000L, 1000L, 0L)
        assertFalse(f.exists())
    }

    private fun item(name: String, saved: Long, dur: Long, size: Long) = ReplayItem(File("$name.mp4"), dur, size, saved)
    private val now = 1_800_000_000_000L
    private val day = 86_400_000L
    private val clips = listOf(
        item("Replay_a", now - 1 * 3_600_000L, 90_000, 5_000),
        item("Replay_b", now - 10 * day, 20_000, 9_000),
        item("Replay_c", now - 40 * day, 300_000, 1_000),
    )
    private val metas = mapOf(
        "Replay_a.mp4" to ClipMeta(listOf("Goals"), "winning goal minute 75"),
        "Replay_b.mp4" to ClipMeta(listOf("Funny", "Skills"), ""),
    )
    private fun run(q: ClipQuery) = ClipSearch.apply(clips, { metas[it.file.name] ?: ClipMeta() }, q, now).map { it.file.nameWithoutExtension }

    @Test fun searchByNameTagNoteDurationAndDate() {
        assertEquals(listOf("Replay_b"), run(ClipQuery(text = "replay_b")))
        assertEquals(listOf("Replay_b"), run(ClipQuery(text = "funny")))
        assertEquals(listOf("Replay_a"), run(ClipQuery(text = "minute 75")))
        assertEquals(listOf("Replay_c"), run(ClipQuery(text = "5:00")))       // 300 s
        assertEquals(3, run(ClipQuery(text = "")).size)
        assertTrue(run(ClipQuery(text = "nothing-here")).isEmpty())
    }

    @Test fun filterByTagAndDate() {
        assertEquals(listOf("Replay_a"), run(ClipQuery(tag = "goals")))        // case-insensitive
        assertEquals(listOf("Replay_a"), run(ClipQuery(days = 7)))
        assertEquals(listOf("Replay_a", "Replay_b"), run(ClipQuery(days = 30)))
        assertTrue(run(ClipQuery(tag = "Goals", days = 1, text = "funny")).isEmpty())
    }

    @Test fun allSixSortOrders() {
        assertEquals(listOf("Replay_a", "Replay_b", "Replay_c"), run(ClipQuery(sort = LibSort.Newest)))
        assertEquals(listOf("Replay_c", "Replay_b", "Replay_a"), run(ClipQuery(sort = LibSort.Oldest)))
        assertEquals(listOf("Replay_c", "Replay_a", "Replay_b"), run(ClipQuery(sort = LibSort.Longest)))
        assertEquals(listOf("Replay_b", "Replay_a", "Replay_c"), run(ClipQuery(sort = LibSort.Shortest)))
        assertEquals(listOf("Replay_b", "Replay_a", "Replay_c"), run(ClipQuery(sort = LibSort.Largest)))
        assertEquals(listOf("Replay_c", "Replay_a", "Replay_b"), run(ClipQuery(sort = LibSort.Smallest)))
    }

    @Test fun metadataSurvivesRestartRenameAndBatchTagging() {
        val f = File(tmp.newFolder("data"), "clip_meta.json")
        val s1 = ClipMetaStore(f)
        s1.set("a.mp4", ClipMeta(listOf("Goals", "goals", " Skills "), "  great  "))
        s1.addTag(listOf("a.mp4", "b.mp4"), "Important")
        val s2 = ClipMetaStore(f)                                            // "app restart"
        assertEquals(listOf("Goals", "Skills", "Important"), s2.get("a.mp4").tags)
        assertEquals("great", s2.get("a.mp4").note)
        assertEquals(listOf("Important"), s2.get("b.mp4").tags)
        s2.rename("a.mp4", "c.mp4")
        assertEquals(ClipMeta(), s2.get("a.mp4")); assertEquals("great", ClipMetaStore(f).get("c.mp4").note)
        s2.remove("c.mp4"); assertTrue(ClipMetaStore(f).get("c.mp4").tags.isEmpty())
        assertEquals("Important", s2.allTags().first().first)
    }

    @Test fun editNamesNeverClobberAnExistingFile() {
        val d = tmp.newFolder("lib")
        assertEquals("clip_edit.mp4", uniqueEditName(d, "clip").name)
        File(d, "clip_edit.mp4").writeText("x")
        assertEquals("clip_edit2.mp4", uniqueEditName(d, "clip").name)
    }
}
