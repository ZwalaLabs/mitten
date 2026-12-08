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

    @Test
    fun aRuleRepeatsAnotherThatFiresOnTheSameMessages() {
        val kenji = Rules.Rule("Telegram", "org.telegram.messenger", "", "read it to me", from = "Kenji")
        assertTrue(Alike.rules(kenji, kenji.copy(app = "telegram", from = "kenji.", task = "tell me Kenji messaged")))
        assertTrue(Alike.rules(kenji.copy(match = "Running late"), kenji.copy(match = "running  late!")))
        assertFalse(Alike.rules(kenji, kenji.copy(from = "Mei")))
        assertFalse(Alike.rules(kenji, kenji.copy(match = "rent")))
        assertFalse(Alike.rules(kenji, kenji.copy(cond = "it's about rent")))
        assertFalse(Alike.rules(kenji, kenji.copy(pkg = "com.whatsapp")))
    }

    @Test
    fun symbolOnlyWordsNeverEqualAnEmptyOrShorterOne() {
        val any = Rules.Rule("Telegram", "org.telegram.messenger", "", "read it to me")
        listOf("❤️", "?", "$", ":)").forEach {
            assertFalse(it, Alike.rules(any, any.copy(match = it)))
            assertTrue(it, Alike.rules(any.copy(match = it), any.copy(match = " $it ")))
        }
        assertFalse(Alike.rules(any.copy(match = "c++"), any.copy(match = "c")))
    }

    @Test
    fun theLookAlikeWithTheSameTaskIsTheOneOffered() {
        val tell = Rules.Rule("Telegram", "org.telegram.messenger", "", "tell me", from = "Kenji")
        val aloud = tell.copy(task = "read it aloud")
        assertEquals(aloud, Alike.pick(listOf(tell, aloud), tell.copy(task = "read it aloud")))
        assertEquals(aloud, Alike.pick(listOf(tell, aloud), tell.copy(task = "Read it aloud.")))
        assertEquals(tell, Alike.pick(listOf(tell, aloud), tell.copy(task = "read it to me")))
        assertEquals(null, Alike.pick(listOf(tell, aloud), tell.copy(from = "Mei")))
    }

    @Test
    fun anExactCopyIsNeverAddedAndAPausedOneIsOfferedBack() {
        val kenji = Rules.Rule("Telegram", "org.telegram.messenger", "", "read it aloud", from = "Kenji")
        val loose = kenji.copy(from = "kenji.")
        assertEquals(kenji, Alike.pick(listOf(loose, kenji), kenji))
        assertEquals(Alike.Offer.ALREADY_ON, Alike.offer(kenji, kenji.copy(app = "telegram")))
        assertEquals(Alike.Offer.RESUME, Alike.offer(kenji.copy(paused = true), kenji))
        assertEquals(Alike.Offer.ADD_AGAIN, Alike.offer(loose, kenji))
        assertEquals(Alike.Offer.UPDATE, Alike.offer(kenji.copy(paused = true), kenji.copy(task = "tell me")))
    }
}
