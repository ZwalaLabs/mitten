package com.askmitten.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NamesTest {
    @Test
    fun latinNamesMatchByFirstNameAsFarAsBothGo() {
        assertTrue(Names.same("Dave", "Dave Bowman"))
        assertTrue(Names.same("Dave", "Dave B."))
        assertTrue(Names.same("Dave Bowman", "Dave"))
        assertTrue(Names.same("dave bowman", "DAVE BOWMAN"))
        // A lone first name says nothing about the surname, so any Dave counts.
        assertTrue(Names.same("Dave", "Dave Smith"))
        assertFalse(Names.same("Dave Bowman", "Dave Smith"))
        assertFalse(Names.same("Dave", "Davey"))
        assertFalse(Names.same("Dave", "Kenji Watanabe"))
    }

    @Test
    fun devanagariVowelSignsStayInTheirWord() {
        assertEquals(listOf("मां"), Names.tokens("मां"))
        assertFalse(Names.same("मां", "मोहन"))
        assertTrue(Names.same("मां", "मां"))
        assertTrue(Names.same("राहुल", "राहुल शर्मा"))
        assertFalse(Names.same("राहुल", "रोहित"))
    }

    @Test
    fun cjkNamesCompareAsWholeWords() {
        assertTrue(Names.same("王伟", "王伟"))
        assertFalse(Names.same("王伟", "王芳"))
        assertTrue(Names.same("健二", "健二 渡辺"))
    }

    @Test
    fun emojiAndPunctuationDropOut() {
        assertEquals(listOf("dave"), Names.tokens("Dave 🎸"))
        assertTrue(Names.same("Dave", "🎸 Dave B. 🎸"))
        assertTrue(Names.tokens("🎸🎸").isEmpty())
        assertFalse(Names.same("🎸", "Dave"))
    }

    @Test
    fun emojiVariationSelectorIsNeverAWord() {
        assertEquals(listOf("mum"), Names.tokens("❤️ Mum"))
        assertTrue(Names.same("Mum", "❤️ Mum"))
        assertTrue(Names.same("Dave Bowman", "Dave ❤️ Bowman"))
        // Rules.add refuses a --from whose tokens are empty.
        assertTrue(Names.tokens("❤️").isEmpty())
    }

    @Test
    fun devanagariConjunctsAndSurnames() {
        assertTrue(Names.same("प्रिया", "प्रिया शर्मा"))
        assertFalse(Names.same("मां", "मोहन"))
    }
}
