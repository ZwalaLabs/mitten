package com.askmitten.app

import com.askmitten.app.Sides.Row
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SidesTest {
    private val width = 720

    private fun mirror(r: Row) = Row(width - r.right, width - r.left, width - r.wordsRight, width - r.wordsLeft)

    private fun marks(rows: List<Row>, rtl: Boolean? = false, box: Boolean = true, known: Boolean = false) =
        Sides.of(rows, 0, width, rtl, box, known).joinToString(" ") { it ?: "-" }

    // Measured in WhatsApp Business 2.26 on a 720 px screen: four long messages whose left edges happen to line up,
    // which used to read as the other person's side.
    private val gifs = listOf(Row(20, 284, 202, 260), Row(20, 364, 202, 260), Row(20, 491, 329, 387))
    private val theirs = listOf(Row(58, 201), Row(58, 470))
    private val mine = listOf(Row(150, 670), Row(140, 670), Row(124, 670), Row(157, 670))

    @Test
    fun longMessagesOfTheUsersStayTheUsers() {
        val rows = gifs + theirs + mine
        assertEquals("them them them them them you you you you", marks(rows))
        assertEquals("them them them them them you you you you", marks(rows.map(::mirror), rtl = true))
    }

    @Test
    fun aPictureIsJudgedByWhatItDrawsNotItsTime() {
        assertEquals("them you", marks(listOf(Row(20, 540, 460, 516), Row(180, 700, 620, 676)), known = true))
    }

    @Test
    fun oneSideAloneNeedsTheAppToBeKnown() {
        assertEquals("who? who?", marks(theirs))
        assertEquals("them them", marks(theirs, known = true))
        assertEquals("you you", marks(mine.take(2), known = true))
        assertEquals("you you", marks(listOf(Row(124, 670), Row(560, 670))))
        assertFalse(Sides.twoSided(listOf(Row(560, 670)), 0, width, false))
        assertTrue(Sides.twoSided(theirs + mine, 0, width, false))
        assertFalse(Sides.twoSided(theirs + mine.take(1), 0, width, false))
    }

    @Test
    fun aFirstShortReplyIsEnoughForItsScreen() {
        assertEquals("them you", marks(listOf(Row(58, 300), Row(500, 670))))
        assertFalse(Sides.twoSided(listOf(Row(58, 300), Row(500, 670)), 0, width, false))
    }

    @Test
    fun longLinesThatAllWrapEarlyShowTheRoomKeptForTheOtherSide() {
        val long = Row(48, 584, 78, 554, wraps = true)
        assertEquals("them them them", marks(listOf(long, long, Row(48, 300))))
        assertFalse(Sides.twoSided(listOf(long, long), 0, width, false))
        assertEquals("who? who?", marks(listOf(long, Row(48, 300))))
        assertEquals("who? who?", marks(listOf(Row(32, 640, 144, 640, wraps = true), Row(144, 300))))
    }

    // Slack and Discord start everyone's messages at one edge, and a long one reaches the other.
    @Test
    fun everyoneAtOneEdgeIsNotTwoSides() {
        val rows = listOf(Row(32, 400, 144, 400), Row(144, 690), Row(144, 300), Row(144, 688))
        assertEquals("who? who? who? who?", marks(rows))
        assertFalse(Sides.twoSided(rows, 0, width, false))
    }

    // One odd row among them must not turn everyone into the other person, least of all for good.
    @Test
    fun anOddRowInAnAppWithOneEdgeProvesNothing() {
        val head = Row(32, 400, 144, 400)
        val long = Row(32, 690, 144, 690, wraps = true)
        val short = Row(32, 300, 144, 300)
        val odd = mapOf(
            "a New label" to Row(640, 700, pressable = false), "a quote" to Row(168, 690, wraps = true),
            "a card" to Row(32, 600, 160, 570, wraps = true), "a label among long messages" to Row(600, 700),
        )
        for ((what, row) in odd) for (rows in listOf(listOf(head, short, short, row), listOf(head, long, short, row), listOf(head, long, row, long))) {
            if (what == "a label among long messages" && long !in rows) continue
            assertFalse(what, Sides.twoSided(rows, 0, width, false))
            assertFalse(what, "you" in marks(rows) || "them" in marks(rows))
        }
        // A tablet's column, capped well short of the edge.
        val wide = List(3) { Row(32, 900, 144, 900, wraps = true) }
        assertEquals(List(3) { "who?" }, Sides.of(wide, 0, 1600, false, box = true, known = false))
    }

    @Test
    fun aMessageThatFillsTheRowIsUnsure() {
        assertEquals("them who? you", marks(listOf(Row(112, 400), Row(112, 596), Row(300, 670))))
    }

    @Test
    fun whatIsNoOnesGetsNoMark() {
        assertEquals("- - them you", marks(listOf(Row(284, 435), Row(140, 582), Row(58, 300), Row(500, 670))))
    }

    @Test
    fun withoutADirectionOrAnEdgeItSaysSo() {
        assertEquals("who? who?", marks(listOf(Row(58, 300), Row(500, 670)), rtl = null, known = true))
        assertEquals("who? them you", marks(listOf(Row(200, 440), Row(58, 300), Row(500, 670))))
    }

    @Test
    fun aScreenWithoutAMessageBoxIsMarkedOnlyWhenBothSidesShow() {
        assertEquals("- -", marks(listOf(Row(58, 300), Row(500, 670)), box = false, known = true))
        assertEquals("- - -", marks(listOf(Row(24, 300), Row(24, 500), Row(24, 260)), box = false, known = true))
        assertEquals("them them you you", marks(theirs + mine.take(2), box = false))
    }
}
