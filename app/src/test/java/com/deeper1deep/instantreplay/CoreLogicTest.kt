package com.deeper1deep.instantreplay

import com.deeper1deep.instantreplay.capture.EncoderConfig
import com.deeper1deep.instantreplay.capture.ReplayPlanner
import com.deeper1deep.instantreplay.capture.Segment
import com.deeper1deep.instantreplay.capture.SegmentStore
import com.deeper1deep.instantreplay.data.Compression
import com.deeper1deep.instantreplay.data.Quality
import com.deeper1deep.instantreplay.update.UpdateLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CoreLogicTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun seg(start: Long, end: Long) = Segment(File("seg_${start}_$end.mp4"), start, end)

    @Test fun planner_picksLastThirtySeconds() {
        val segs = (0 until 12).map { seg(it * 5_000L, (it + 1) * 5_000L) } // 60s total
        val plan = ReplayPlanner.plan(segs, 30)!!
        assertEquals(6, plan.segments.size)
        assertEquals(30_000L, plan.segments.first().startMs)
        assertEquals(0L, plan.trimStartMs)
    }

    @Test fun planner_trimsInsideFirstSegment() {
        val segs = listOf(seg(0, 5_000), seg(5_000, 10_000), seg(10_000, 15_000))
        val plan = ReplayPlanner.plan(segs, 12)!! // cutoff = 3000
        assertEquals(3, plan.segments.size)
        assertEquals(3_000L, plan.trimStartMs)
    }

    @Test fun planner_requestLongerThanBufferUsesEverything() {
        val segs = listOf(seg(0, 5_000), seg(5_000, 10_000))
        val plan = ReplayPlanner.plan(segs, 300)!!
        assertEquals(2, plan.segments.size)
        assertEquals(0L, plan.trimStartMs)
    }

    @Test fun planner_emptyReturnsNull() = assertNull(ReplayPlanner.plan(emptyList(), 30))

    @Test fun store_prunesOldSegmentsButKeepsLocked() {
        val dir = tmp.newFolder("buf")
        val store = SegmentStore(dir)
        fun make(s: Long, e: Long) = File(dir, "seg_${s}_$e.mp4").also { it.writeBytes(ByteArray(100)) }
        make(0, 5_000); make(5_000, 10_000); make(100_000, 105_000)
        val locked = store.completed().first { it.startMs == 0L }
        store.lock(listOf(locked))
        store.prune(nowMs = 105_000, retainMs = 60_000, maxBytes = Long.MAX_VALUE)
        val left = store.completed().map { it.startMs }
        assertTrue(0L in left)            // locked, kept
        assertFalse(5_000L in left)       // expired, deleted
        assertTrue(100_000L in left)      // recent, kept
        store.unlock(listOf(locked))      // locks are process-wide and counted: release so other tests start clean
    }

    @Test fun store_enforcesMaxBytes() {
        val dir = tmp.newFolder("buf2")
        val store = SegmentStore(dir)
        repeat(5) { File(dir, "seg_${it * 1000L}_${it * 1000L + 999}.mp4").writeBytes(ByteArray(1000)) }
        store.prune(nowMs = 5_000, retainMs = 10_000_000, maxBytes = 2_500)
        assertTrue(store.totalBytes() <= 2_500)
    }

    @Test fun store_ignoresPartFiles() {
        val dir = tmp.newFolder("buf3")
        File(dir, "seg_123.part").writeBytes(ByteArray(10))
        assertTrue(SegmentStore(dir).completed().isEmpty())
    }

    @Test fun encoder_evenDimensionsAndCaps() {
        val o = EncoderConfig.compute(1080, 2340, Quality.P720, 30, Compression.BALANCED, false)
        assertEquals(0, o.width % 2); assertEquals(0, o.height % 2)
        assertEquals(720, o.width)
        assertTrue(o.bitrate in 1_000_000..20_000_000)
    }

    @Test fun encoder_lightModeCapsResolutionAndFps() {
        val o = EncoderConfig.compute(1080, 2340, Quality.P1080, 60, Compression.HIGH, true)
        assertEquals(30, o.fps); assertEquals(720, o.width)
    }

    @Test fun update_versionCompare() {
        assertTrue(UpdateLogic.isNewer(2, 1))
        assertFalse(UpdateLogic.isNewer(1, 1))
        assertFalse(UpdateLogic.isNewer(1, 2))
    }

    @Test fun update_parsesReleaseJson() {
        val j = """{"versionName":"1.0.1","versionCode":2,"releaseNotes":"x","downloadUrl":"https://github.com/Deeper1deep/InstantReplay-Updates/releases/download/v1.0.1/a.apk","apkSize":123,"releaseDate":"2026-11-08","sha256":"ABC"}"""
        val i = UpdateLogic.parseReleaseJson(j)
        assertEquals(2, i.versionCode); assertEquals("abc", i.sha256)
        assertTrue(UpdateLogic.isTrustedUrl(i.downloadUrl))
    }

    @Test fun update_rejectsUntrustedUrl() = assertFalse(UpdateLogic.isTrustedUrl("https://evil.example/a.apk"))

    @Test fun update_sha256Matches() {
        val f = tmp.newFile("a.bin"); f.writeText("hello")
        assertEquals("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824", UpdateLogic.sha256(f))
    }

    @Test fun update_signerComparison() {
        assertTrue(UpdateLogic.signersEqual(setOf("a"), setOf("a")))
        assertFalse(UpdateLogic.signersEqual(setOf("a"), setOf("b")))
        assertFalse(UpdateLogic.signersEqual(emptySet(), emptySet()))
    }
}

class CropRatioTest {
    @org.junit.Test fun ratio() {
        org.junit.Assert.assertEquals(0.0, com.deeper1deep.instantreplay.capture.StatusBarCropper.cropRatio(0, 2340), 1e-9)
        org.junit.Assert.assertEquals(0.0235, com.deeper1deep.instantreplay.capture.StatusBarCropper.cropRatio(55, 2340), 1e-3)
    }
}
