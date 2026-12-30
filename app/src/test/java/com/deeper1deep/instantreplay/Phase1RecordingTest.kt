package com.deeper1deep.instantreplay

import com.deeper1deep.instantreplay.capture.SaveGate
import com.deeper1deep.instantreplay.capture.SegmentStore
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class Phase1RecordingTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun bufferFolderWipedMidSessionIsRecreatedForTheNextSegment() {
        val dir = File(tmp.root, "cache/buffer")
        val store = SegmentStore(dir)
        File(dir, "seg_1000_2000.mp4").writeText("x")
        dir.deleteRecursively()                       // Android / the user cleared the cache while recording
        assertFalse(dir.exists())
        val part = store.newPartFile(3000)
        assertTrue("folder must exist so the muxer can open the file", dir.isDirectory)
        assertTrue(part.createNewFile())              // what MediaMuxer's RandomAccessFile open needs
        assertTrue(store.completed().isEmpty())       // the lost segments are simply gone, nothing crashes
    }

    @Test fun inProgressSegmentIsDescribedButNeverListedAsCompleted() {
        val store = SegmentStore(File(tmp.root, "b"))
        File(store.dir, "seg_1000_2000.mp4").writeBytes(ByteArray(10))
        store.newPartFile(2000).writeBytes(ByteArray(5))
        assertEquals(1, store.completed().size)
        assertEquals(2000L to 5L, store.inProgress())
        assertNull(SegmentStore(File(tmp.root, "empty")).inProgress())
    }

    @Test fun newestPartWinsWhenSeveralLeftovers() {
        val store = SegmentStore(File(tmp.root, "c"))
        store.newPartFile(1000).writeBytes(ByteArray(1)); store.newPartFile(5000).writeBytes(ByteArray(2))
        assertEquals(5000L, store.inProgress()!!.first)
    }

    @Test fun lockedSegmentsSurviveClearAllAndPruneUntilReleased() {
        val store = SegmentStore(File(tmp.root, "d"))
        val f = File(store.dir, "seg_1000_2000.mp4").also { it.writeText("x") }
        val seg = store.completed().single()
        store.lock(listOf(seg)); store.lock(listOf(seg))      // two overlapping saves
        store.clearAll(); store.prune(10_000_000, 0, 0)
        assertTrue(f.exists())
        store.unlock(listOf(seg)); store.clearAll(); assertTrue("still held by the second save", f.exists())
        store.unlock(listOf(seg)); store.clearAll(); assertFalse(f.exists())
    }

    @Test fun lockOverlappingLocksOnlyThePressWindowAndSurvivesPrune() {
        val store = SegmentStore(File(tmp.root, "e"))
        File(store.dir, "seg_0_5000.mp4").writeText("x")
        File(store.dir, "seg_5000_10000.mp4").writeText("x")
        File(store.dir, "seg_10000_15000.mp4").writeText("x")
        // Press at 12s saving the last 5s: only the segments overlapping [7000, 12000] lock.
        val locked = store.lockOverlapping(7_000, 12_000)
        assertEquals(listOf(5_000L, 10_000L), locked.map { it.startMs })
        store.prune(10_000_000, 0, 0)
        assertFalse(File(store.dir, "seg_0_5000.mp4").exists())
        assertTrue(File(store.dir, "seg_5000_10000.mp4").exists())
        assertTrue(File(store.dir, "seg_10000_15000.mp4").exists())
        store.unlock(locked)
        store.prune(10_000_000, 0, 0)
        assertTrue(store.completed().isEmpty())
    }

    @Test fun replayFileNamesDifferWithinTheSameSecond() {
        val a = com.deeper1deep.instantreplay.capture.ReplaySaver.fileName(1_700_000_000_100)
        val b = com.deeper1deep.instantreplay.capture.ReplaySaver.fileName(1_700_000_000_900)
        assertNotEquals(a, b)
        assertTrue(a.startsWith("Replay_") && a.endsWith(".mp4"))
    }

    @Test fun duplicateSaveRequestsInsideTheWindowAreIgnored() {
        val g = SaveGate(1000)
        assertTrue(g.allow(15_005, 0)); assertFalse(g.allow(15_005, 500))
        assertTrue("different request is independent", g.allow(30_000, 500))
        assertTrue(g.allow(15_005, 1500))                     // later press is a new request
    }
}
