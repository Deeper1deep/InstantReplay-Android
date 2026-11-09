package com.deeper1deep.instantreplay

import com.deeper1deep.instantreplay.capture.ClipMerger
import com.deeper1deep.instantreplay.i18n.ArabicStrings
import com.deeper1deep.instantreplay.i18n.Lang
import com.deeper1deep.instantreplay.i18n.tr
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class I18nAndMergeTest {
    @After fun reset() { Lang.current = Lang.EN }

    private fun placeholders(s: String) = Regex("%[sd]").findAll(s).map { it.value }.toList()

    @Test fun everyArabicEntryIsNonEmptyAndKeepsPlaceholders() {
        ArabicStrings.map.forEach { (en, ar) ->
            assertTrue("empty translation for: $en", ar.isNotBlank())
            assertEquals("placeholder mismatch for: $en", placeholders(en), placeholders(ar))
        }
    }

    @Test fun englishIsIdentityAndArabicTranslates() {
        Lang.current = Lang.EN
        assertEquals("Settings", tr("Settings"))
        Lang.current = Lang.AR
        assertEquals("الإعدادات", tr("Settings"))
        assertEquals("Not in the dictionary", tr("Not in the dictionary"))
        assertEquals("الإصدار 1.2 متاح", tr("Version %s available", "1.2"))
    }

    @Test fun formatHandlesNullArgs() {
        Lang.current = Lang.EN
        assertEquals("Save failed: null", tr("Save failed: %s", null))
    }

    private fun info(w: Int, h: Int, audio: Boolean = true, csd: Byte = 1) = ClipMerger.Info(w, h, audio, listOf(byteArrayOf(csd)), 1000)

    @Test fun mergeRequiresSameFrameSize() {
        assertTrue(ClipMerger.sameSize(listOf(info(1080, 2340), info(1080, 2340))))
        assertFalse(ClipMerger.sameSize(listOf(info(1080, 2340), info(2340, 1080))))
    }

    @Test fun streamCopyOnlyWhenCodecSetupAndAudioMatch() {
        assertTrue(ClipMerger.canCopyStreams(listOf(info(1, 1), info(1, 1))))
        assertFalse(ClipMerger.canCopyStreams(listOf(info(1, 1, csd = 1), info(1, 1, csd = 2))))
        assertFalse(ClipMerger.canCopyStreams(listOf(info(1, 1, audio = true), info(1, 1, audio = false))))
    }
}
