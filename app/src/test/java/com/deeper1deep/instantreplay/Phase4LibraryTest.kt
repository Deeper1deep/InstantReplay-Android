package com.deeper1deep.instantreplay

import com.deeper1deep.instantreplay.data.ClipMeta
import com.deeper1deep.instantreplay.data.ClipMetaStore
import com.deeper1deep.instantreplay.data.FileGuard
import com.deeper1deep.instantreplay.data.TempCleaner
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class Phase4LibraryTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun store(name: String = "clip_meta.json") = ClipMetaStore.forFile(File(tmp.root, name))

    @Test fun sameFileSharesOneInstance() {
        val a = store(); val b = store()
        assertSame(a, b)
        a.set("x.mp4", ClipMeta(listOf("Goals"), "n"))
        assertEquals(listOf("Goals"), b.get("x.mp4").tags)
    }

    @Test fun renameKeepsMetaAndRemoveCleansIt() {
        val s = store("m1.json")
        s.set("a.mp4", ClipMeta(listOf("T"), "note"))
        s.rename("a.mp4", "b.mp4")
        assertEquals("note", s.get("b.mp4").note); assertTrue(s.get("a.mp4").tags.isEmpty())
        s.remove("b.mp4")
        assertTrue(s.snapshot().isEmpty())
        assertFalse(File(tmp.root, "m1.json").readText().contains("b.mp4"))
    }

    @Test fun orphansAreDropped() {
        val s = store("m2.json")
        s.set("keep.mp4", ClipMeta(listOf("A"))); s.set("gone.mp4", ClipMeta(listOf("B")))
        assertEquals(1, s.pruneOrphans(setOf("keep.mp4")))
        assertEquals(setOf("keep.mp4"), s.snapshot().keys)
    }

    @Test fun corruptJsonIsKeptNotOverwritten() {
        val f = File(tmp.root, "m3.json"); f.writeText("{ this is not json")
        val s = ClipMetaStore.forFile(f)
        assertTrue(s.snapshot().isEmpty()); assertTrue(s.recoveredFromCorruption)
        assertEquals("{ this is not json", File(tmp.root, "m3.json.corrupt").readText())
        s.set("a.mp4", ClipMeta(listOf("x")))
        assertEquals("{ this is not json", File(tmp.root, "m3.json.corrupt").readText())   // still there after a new save
        assertTrue(f.readText().contains("a.mp4"))
    }

    @Test fun persistIsAtomicNoTmpLeft() {
        val s = store("m4.json"); s.set("a.mp4", ClipMeta(listOf("x")))
        assertFalse(File(tmp.root, "m4.json.tmp").exists())
        assertTrue(File(tmp.root, "m4.json").exists())
    }

    @Test fun cleanerRemovesOldTempsOnly() {
        val dir = tmp.newFolder("replays"); val now = 200_000_000L
        fun mk(n: String, age: Long) = File(dir, n).also { it.writeText("x"); it.setLastModified(now - age) }
        val clip = mk("clip.mp4", 99_999_999); val oldTmp = mk("a.mp4.tmp", 7_200_000); val fresh = mk("b.mp4.tmp", 1000)
        val editing = mk("c.mp4.editing", 7_200_000); val used = mk("d.mp4.tmp", 7_200_000)
        FileGuard.acquire(used)
        try {
            val r = TempCleaner.clean(dir, emptyList(), now, 3_600_000)
            assertEquals(2, r.deleted)
        } finally { FileGuard.release(used) }
        assertTrue(clip.exists()); assertTrue(fresh.exists()); assertTrue(used.exists())
        assertFalse(oldTmp.exists()); assertFalse(editing.exists())
    }

    @Test fun cleanerRestoresOriginalFromInterruptedSwap() {
        val dir = tmp.newFolder("r2"); val now = 10_000_000L
        val bak = File(dir, "v.mp4.bak").also { it.writeText("orig"); it.setLastModified(0) }
        val r = TempCleaner.clean(dir, emptyList(), now, 1000)
        assertEquals(1, r.restored); assertEquals("orig", File(dir, "v.mp4").readText()); assertFalse(bak.exists())
    }

    @Test fun staleBackupIsDroppedWhenOriginalExists() {
        val dir = tmp.newFolder("r3")
        File(dir, "v.mp4").writeText("new"); val bak = File(dir, "v.mp4.bak").also { it.writeText("old"); it.setLastModified(0) }
        TempCleaner.clean(dir, emptyList(), 10_000_000L, 1000)
        assertFalse(bak.exists()); assertEquals("new", File(dir, "v.mp4").readText())
    }

    @Test fun cacheDirsCleanedButGuardedFilesStay() {
        val c = tmp.newFolder("cache"); val a = File(c, "p.mp4").also { it.writeText("1"); it.setLastModified(0) }
        val b = File(c, "q.mp4").also { it.writeText("2"); it.setLastModified(0) }
        FileGuard.hold(b) { TempCleaner.clean(tmp.newFolder("r4"), listOf(c), 10_000_000L, 1000) }
        assertFalse(a.exists()); assertTrue(b.exists())
    }

    @Test fun userClipNamedTmpSurvivesCleaner() {
        val dir = tmp.newFolder("r5"); val now = 200_000_000L
        val clip = File(dir, "foo.tmp.mp4").also { it.writeText("x"); it.setLastModified(0) }
        val internal = File(dir, "bar.crop.tmp.mp4").also { it.writeText("x"); it.setLastModified(0) }
        TempCleaner.clean(dir, emptyList(), now, 1000)
        assertTrue("a user-named clip is not a temp file", clip.exists())
        assertFalse(internal.exists())
    }

    @Test fun freshBackupRestoredImmediatelyNotAfterAnHour() {
        val dir = tmp.newFolder("r6"); val now = 200_000_000L
        File(dir, "v.mp4.bak").also { it.writeText("orig"); it.setLastModified(now) }
        val r = TempCleaner.clean(dir, emptyList(), now, 3_600_000)
        assertEquals(1, r.restored); assertEquals("orig", File(dir, "v.mp4").readText())
    }

    @Test fun legacyCacheBackupRestoredIntoLibrary() {
        val dir = tmp.newFolder("r7"); val cache = tmp.newFolder("borders"); val now = 200_000_000L
        File(cache, "v.mp4.bak").also { it.writeText("orig"); it.setLastModified(0) }
        val r = TempCleaner.clean(dir, listOf(cache), now, 1000)
        assertEquals(1, r.restored); assertEquals("orig", File(dir, "v.mp4").readText())
    }

    @Test fun oneMalformedMetaEntryDoesNotLoseTheRest() {
        val f = File(tmp.root, "m9.json")
        f.writeText("""{"good.mp4":{"tags":["Goals"],"note":"n"},"bad.mp4":"oops","also.mp4":{"tags":["Funny"],"note":""}}""")
        val s = ClipMetaStore.forFile(f)
        assertEquals(listOf("Goals"), s.get("good.mp4").tags)
        assertEquals(listOf("Funny"), s.get("also.mp4").tags)
        assertFalse(s.recoveredFromCorruption)
    }

    @Test fun guardIsRefCounted() {
        val f = File(tmp.root, "g.mp4")
        FileGuard.acquire(f); FileGuard.acquire(f); FileGuard.release(f)
        assertTrue(FileGuard.inUse(f)); FileGuard.release(f); assertFalse(FileGuard.inUse(f))
    }
}
