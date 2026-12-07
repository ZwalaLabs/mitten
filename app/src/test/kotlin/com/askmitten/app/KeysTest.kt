package com.askmitten.app

import com.askmitten.app.Keys.Box
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeysTest {
    @Test
    fun theActionKeyIsTheLowestMatchNotASuggestionChip() {
        val keys = listOf(
            "send" to Box(0, 100, 300, 180),
            "Search" to Box(900, 0, 1080, 90),
            "a" to Box(0, 500, 100, 600),
            "Done" to Box(900, 800, 1080, 900),
        )
        assertEquals(3, Keys.actionKey(keys))
    }

    @Test
    fun onTheBottomRowTheRightmostActionKeyWins() {
        val keys = listOf("Go" to Box(0, 800, 150, 900), "Enter" to Box(900, 800, 1080, 900))
        assertEquals(1, Keys.actionKey(keys))
    }

    @Test
    fun anyActionWordFindsTheKey() {
        assertEquals(0, Keys.actionKey(listOf("Go" to Box(900, 800, 1080, 900), "space" to Box(300, 800, 800, 900))))
        assertNull(Keys.actionKey(listOf("space" to Box(300, 800, 800, 900), "nextdoor" to Box(0, 0, 10, 10))))
    }

    @Test
    fun aKeyLabelMayAddWordsAfterTheActionWord() {
        assertTrue(Keys.isAction("Send message"))
        assertTrue(Keys.isAction(" search "))
        assertFalse(Keys.isAction("searching"))
        assertFalse(Keys.isAction("resend"))
    }

    @Test
    fun nextFieldFollowsReadingOrder() {
        val fields = listOf(Box(0, 400, 500, 450), Box(0, 100, 500, 150), Box(520, 100, 1000, 150))
        assertEquals(2, Keys.nextInOrder(fields, 1, fields[1]))
        assertEquals(0, Keys.nextInOrder(fields, 2, fields[2]))
        assertNull(Keys.nextInOrder(fields, 0, fields[0]))
    }

    @Test
    fun aFocusedFieldOutsideTheListFindsTheOneAfterIt() {
        val fields = listOf(Box(0, 400, 500, 450), Box(0, 100, 500, 150))
        assertEquals(0, Keys.nextInOrder(fields, -1, Box(0, 200, 500, 250)))
    }

    @Test
    fun aFieldToTheRightInTheSameRowComesBeforeTheRowBelow() {
        val fields = listOf(Box(0, 300, 500, 350), Box(600, 100, 1000, 150))
        assertEquals(1, Keys.nextInOrder(fields, -1, Box(0, 103, 500, 150), rowTol = 8))
    }

    @Test
    fun topsFurtherApartThanTheToleranceAreSeparateRows() {
        val fields = listOf(Box(0, 120, 500, 170), Box(600, 100, 1000, 150))
        assertEquals(listOf(1, 0), Keys.order(fields, 8))
        assertEquals(listOf(0, 1), Keys.order(listOf(Box(0, 105, 500, 150), Box(600, 100, 1000, 150)), 8))
    }
}
