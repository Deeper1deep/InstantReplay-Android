package com.deeper1deep.instantreplay

import com.deeper1deep.instantreplay.data.SaveChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SaveChoiceTest {
    @Test fun exactlyOneChoiceIsSelectedForEveryValue() {
        SaveChoice.CHOICES.forEach { sel ->
            val lit = SaveChoice.CHOICES.filter { SaveChoice.isSelected(it, sel) }
            assertEquals("selecting $sel", listOf(sel), lit)
        }
    }

    @Test fun invalidStoredValueFallsBackToDefaultAndStillSingleSelection() {
        listOf(0, 7, -1, 999).forEach { bad ->
            assertEquals(SaveChoice.DEFAULT, SaveChoice.normalize(bad))
            assertEquals(1, SaveChoice.CHOICES.count { SaveChoice.isSelected(it, bad) })
        }
    }

    @Test fun postRollRulesAreUnchanged() {
        assertEquals(5, SaveChoice.postFor(15))               // 15 s = 15 before + 5 after
        listOf(30, 60, 120, 300).forEach { assertEquals(-1, SaveChoice.postFor(it)) }   // follow Settings, as before
    }

    @Test fun labelsMatchTheButtons() {
        assertEquals(listOf("15 s", "30 s", "1 min", "2 min", "5 min"), SaveChoice.CHOICES.map(SaveChoice::label))
        assertTrue(SaveChoice.DEFAULT in SaveChoice.CHOICES); assertFalse(0 in SaveChoice.CHOICES)
    }
}
