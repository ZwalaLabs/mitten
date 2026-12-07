package com.askmitten.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotifReaderTest {
    @Test
    fun redactedTextSaysWhereToReadIt() {
        val line = NotifReader.line("10:52", "Shell", "Shell", "Sensitive notification content hidden", null)
        assertEquals("10:52 Shell | ${NotifReader.HIDDEN}", line)
    }

    @Test
    fun localisedPlaceholderIsRecognised() {
        assertTrue(NotifReader.redacted("", "Contenu masqué", "Messages", "Contenu masqué"))
    }

    @Test
    fun ordinaryTextPassesThrough() {
        assertEquals(
            "10:53 Shell | Front door | doorbell rang",
            NotifReader.line("10:53", "Shell", "Front door", "doorbell rang", "Sensitive notification content hidden"),
        )
    }

    @Test
    fun aRealTitleWithThePlaceholderWordsIsNotTreatedAsHidden() {
        assertFalse(NotifReader.redacted("Aisha", "Sensitive notification content hidden", "Messages", null))
    }

    @Test
    fun aNewHiddenNotificationUnderTheSameKeyCountsAsNew() {
        val a = NotifReader.signature("Bank", "Bank", "x", hidden = true, `when` = 1000)
        val b = NotifReader.signature("Bank", "Bank", "x", hidden = true, `when` = 2000)
        assertTrue(a != b)
        assertEquals(NotifReader.signature("Bank", "Kenji", "hi", false, 1), NotifReader.signature("Bank", "Kenji", "hi", false, 2))
    }

    @Test
    fun placeholderMatchesAfterSpacingIsNormalised() {
        assertTrue(NotifReader.redacted("", "Contenu  masqué", "Messages", " Contenu masqué\n"))
    }
}
