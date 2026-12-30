package com.askmitten.app

import com.askmitten.app.Keys.Box
import com.askmitten.app.Stand.Part
import com.askmitten.app.Stand.Screen
import com.askmitten.app.Stand.Words
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StandTest {
    private val phone = Screen(720, 1600, 2f, Box(8, 64, 712, 1544))
    private val mirrored = phone.copy(rtl = true)

    // A line of words is 72 px high with its pill at the usual text size, and 104 at 1.6.
    private val small = 72
    private val big = 104

    private val left = PI.toFloat()
    private val right = 0f
    private val down = (PI / 2).toFloat()
    private val up = (-PI / 2).toFloat()

    // x, y, width and height of each, as the design's prototype writes them.
    private fun boxes(vararg n: Int) = n.toList().chunked(4) { (x, y, w, h) -> Box(x, y, x + w, y + h) }

    private class Mark(val name: String, val target: Box, val wide: Int, val high: Int, val busy: List<Box>, val x: Int, val y: Int, val aim: Float, val far: Int, val flat: Boolean = false)

    private val home = boxes(
        56, 190, 400, 130, 62, 326, 300, 40, 52, 764, 112, 154, 220, 764, 112, 154, 388, 764, 112, 154, 556, 764, 112, 154,
        52, 1004, 112, 154, 220, 1004, 112, 154, 388, 1004, 112, 154, 52, 1404, 112, 112, 220, 1404, 112, 112, 388, 1404, 112, 112, 556, 1404, 112, 112,
    )
    private val settings = boxes(
        48, 190, 170, 50, 48, 276, 624, 66, 48, 382, 360, 80, 600, 568, 72, 44, 58, 570, 40, 40, 140, 570, 207, 40, 58, 678, 40, 40, 140, 678, 331, 40,
        58, 786, 40, 40, 140, 786, 71, 40, 447, 788, 177, 36, 58, 894, 40, 40, 140, 894, 138, 40, 447, 896, 177, 36, 58, 1002, 40, 40, 140, 1002, 386, 40,
        58, 1166, 40, 40, 140, 1166, 361, 40, 58, 1274, 40, 40, 140, 1274, 290, 40, 58, 1382, 40, 40, 140, 1382, 403, 40, 58, 1490, 40, 40, 140, 1490, 250, 40,
    )
    private val display = boxes(
        116, 108, 300, 40, 48, 226, 624, 44, 48, 338, 228, 40, 48, 386, 500, 92, 600, 383, 72, 44, 48, 594, 156, 38, 48, 698, 174, 38, 600, 693, 72, 44,
        48, 858, 160, 38, 600, 853, 72, 44, 48, 956, 222, 38, 48, 1002, 330, 32,
    )
    private val shop = boxes(32, 84, 656, 80, 32, 188, 540, 56) +
        (0..4).flatMap { val y = 276 + it * 256; boxes(32, y, 196, 224, 252, y + 6, 290, 36, 252, y + 62, 90, 30, 252, y + 124, 160, 80) }
    private val chat = boxes(
        24, 96, 48, 56, 84, 86, 362, 76, 28, 300, 436, 172, 242, 496, 450, 106, 28, 626, 418, 172, 377, 822, 315, 106, 28, 952, 447, 172,
        24, 1452, 560, 96, 600, 1454, 92, 92,
    )
    private val call = boxes(48, 1052, 460, 70, 48, 1140, 440, 56)
    private val order = boxes(
        56, 230, 110, 40, 56, 288, 330, 124, 56, 454, 280, 36, 56, 586, 80, 36, 56, 650, 608, 136,
        56, 948, 300, 40, 56, 1065, 300, 40, 56, 1182, 300, 40, 56, 1299, 300, 40,
    )

    // The prototype's seven, with the places it chose. far: where its words' pill ends.
    private val marks = listOf(
        Mark("an app on Home", boxes(220, 764, 112, 154)[0], 201, small, home, 276, 675, down, 553),
        Mark("a settings row", boxes(60, 1274, 370, 40)[0], 124, small, settings, 519, 1294, left, 720, flat = true),
        Mark("a switch", boxes(600, 589, 72, 44)[0], 191, small, display, 511, 611, right, 244),
        Mark("a price", boxes(252, 659, 144, 72)[0], 151, small, shop, 485, 695, left, 720, flat = true),
        Mark("a chat's phone, big text", boxes(630, 98, 52, 52)[0], 367, big, chat, 656, 265, up, 197),
        Mark("a wide button, big text", boxes(32, 1428, 656, 116)[0], 351, big, call, 269, 1313, down, 712),
        Mark("an order's row", boxes(56, 1067, 308, 38)[0], 124, small, order, 453, 1086, left, 653),
    )

    private fun flip(b: Box) = Box(720 - b.right, b.top, 720 - b.left, b.bottom)

    private fun flip(aim: Float) = if (aim == left) right else if (aim == right) left else aim

    private fun apart(a: Box, b: Box) = a.right <= b.left || b.right <= a.left || a.bottom <= b.top || b.bottom <= a.top

    // Whatever the target, nothing of him or his words is on it or off the screen, and his tip rests 8 dp before the ring.
    private fun sound(name: String, target: Box, s: Stand.Spot, screen: Screen = phone) {
        assertTrue("$name: ${s.all} is on $target", apart(target, s.all))
        s.pill?.let { assertTrue("$name: $it is outside ${s.all}", it.at.left >= s.all.left && it.at.right <= s.all.right && it.at.top >= s.all.top && it.at.bottom <= s.all.bottom) }
        val room = screen.room
        val flat = s.pill?.flat == true
        assertTrue("$name: ${s.all} leaves the room", s.all.top >= room.top - 5 && s.all.bottom <= room.bottom + 5 &&
            (s.all.left >= room.left - 5 || flat && screen.rtl) && (s.all.right <= room.right + 5 || flat && !screen.rtl))
        s.pill?.let { assertTrue("$name: its words run off the screen", it.text >= room.left && it.text + it.words.wide <= room.right) }
        val g = Stand.ring(target, screen).at
        assertTrue("$name: ${s.all} is on the ring's line round $g", apart(Box(g.left - 6, g.top - 6, g.right + 6, g.bottom + 6), s.all))
        val reach = Outline.TIP * s.place.size + 16
        val x = s.place.x + reach * cos(s.place.aim)
        val y = s.place.y + reach * sin(s.place.aim)
        val edge = if (abs(cos(s.place.aim)) > 0.5f) (if (cos(s.place.aim) > 0) g.left else g.right) - x else (if (sin(s.place.aim) > 0) g.top else g.bottom) - y
        assertTrue("$name: his tip is $edge px off its place", abs(edge) <= 1f)
        assertTrue("$name: he points past the ring", if (abs(cos(s.place.aim)) > 0.5f) y > g.top && y < g.bottom else x > g.left && x < g.right)
    }

    private fun check(m: Mark, s: Stand.Spot?, aim: Float, x: Int, far: Int, end: Boolean) {
        assertNotNull(m.name, s)
        assertEquals("${m.name}: which way", aim, s!!.place.aim, 0.001f)
        assertEquals("${m.name}: across", x.toFloat(), s.place.x, 0f)
        assertEquals("${m.name}: down", m.y.toFloat(), s.place.y, 0f)
        assertEquals("${m.name}: size", m.high / 92f, s.place.size, 0.001f)
        assertEquals("${m.name}: words' end", far, if (end) s.pill!!.at.right else s.pill!!.at.left)
        assertEquals("${m.name}: runs off the edge", m.flat, s.pill!!.flat)
    }

    @Test
    fun standsWhereThePrototypeStood() {
        for (m in marks) {
            val s = Stand.spot(m.target, m.high, listOf(Words(m.wide, m.high)), m.busy, phone)
            check(m, s, m.aim, m.x, m.far, end = m.far > m.x)
            sound(m.name, m.target, s!!)
        }
    }

    @Test
    fun isTheSameInAMirrorForRightToLeft() {
        for (m in marks) {
            val s = Stand.spot(flip(m.target), m.high, listOf(Words(m.wide, m.high)), m.busy.map(::flip), mirrored)
            check(m, s, flip(m.aim), 720 - m.x, 720 - m.far, end = m.far < m.x)
            sound(m.name, flip(m.target), s!!, mirrored)
        }
    }

    @Test
    fun theRingClearsTheTargetsCornersAndStaysOnTheScreen() {
        assertEquals(Stand.Ring(Box(204, 748, 348, 934), 48f), Stand.ring(marks[0].target, phone))
        assertEquals(Stand.Ring(Box(44, 1258, 446, 1330), 36f), Stand.ring(marks[1].target, phone))
        assertEquals(Stand.Ring(Box(614, 82, 698, 166), 42f), Stand.ring(marks[4].target, phone))
        assertEquals(Stand.Ring(Box(6, 6, 714, 156), 48f), Stand.ring(Box(0, 0, 720, 140), phone))
    }

    @Test
    fun neverStandsOnTheTargetWhereverItIsAtEitherTextSize() {
        for (screen in listOf(phone, mirrored, Screen(1600, 720, 2f, Box(8, 56, 1592, 664)))) for ((high, wide) in listOf(small to 124, small to 420, big to 220, big to 367))
            for ((w, h) in listOf(52 to 52, 112 to 154, 308 to 38, 656 to 116, screen.wide to 96, 300 to 700)) for (l in 0..screen.wide - w step 23) for (t in 48..screen.high - 48 - h step 31) {
                val at = Box(l, t, l + w, t + h)
                for (words in listOf(Words(wide, high), Words(wide, 2 * high - 20)))
                    sound("$words by $high at $at", at, Stand.spot(at, high, listOf(words), emptyList(), screen) ?: continue, screen)
            }
    }

    @Test
    fun aTargetInACornerIsPointedAtFromInsideTheScreen() {
        // At the big size he is too tall to stand level with a target that touches the room's top or bottom.
        for ((at, besideIt, pastIt) in listOf(
            Triple(Box(8, 64, 108, 164), left, up), Triple(Box(612, 64, 712, 164), right, up),
            Triple(Box(8, 1444, 108, 1544), left, down), Triple(Box(612, 1444, 712, 1544), right, down),
        )) for ((high, aim) in listOf(small to besideIt, big to pastIt)) {
            val s = Stand.spot(at, high, listOf(Words(220, high)), emptyList(), phone)!!
            assertEquals("$at", aim, s.place.aim, 0.001f)
            assertNotNull("$at", s.pill)
            sound("$at", at, s)
        }
    }

    @Test
    fun withRoomAllRoundHeTakesTheRoomierSideAndAboveBeforeBelow() {
        fun aim(at: Box, screen: Screen = phone) = Stand.spot(at, small, listOf(Words(124, small)), emptyList(), screen)!!.place.aim
        assertEquals(left, aim(Box(300, 700, 352, 752)), 0.001f)
        assertEquals(right, aim(Box(368, 700, 420, 752)), 0.001f)
        assertEquals("as much on both", left, aim(Box(334, 700, 386, 752)), 0.001f)
        assertEquals("as much on both, right to left", right, aim(Box(334, 700, 386, 752), mirrored), 0.001f)
        assertEquals(down, aim(Box(20, 700, 700, 800)), 0.001f)
    }

    @Test
    fun aNeighbourThatSharesAnEdgeWithTheTargetIsKeptClearToo() {
        val cell = Box(180, 700, 360, 880)
        val around = listOf(Box(0, 700, 180, 880), Box(360, 700, 540, 880), Box(540, 700, 720, 880), Box(0, 520, 720, 700))
        val s = Stand.spot(cell, small, listOf(Words(124, small)), around, phone)!!
        assertEquals(up, s.place.aim, 0.001f)
        assertTrue(around.all { apart(it, s.all) })
    }

    @Test
    fun theRowsOwnSwitchIsNeverCoveredHoweverMuchElseIs() {
        val label = Box(48, 790, 272, 842)
        val switch = Box(600, 793, 672, 837)
        val busy = listOf(switch, Box(0, 640, 720, 780), Box(0, 860, 720, 1000))
        fun spot(keep: List<Box>) = Stand.spot(label, big, listOf(Words(190, big)), busy, phone, keep)!!
        assertEquals("the least covered is over the switch", left, spot(emptyList()).place.aim, 0.001f)
        assertTrue(apart(switch, spot(listOf(switch)).all))
        assertTrue(apart(flip(switch), Stand.spot(flip(label), big, listOf(Words(190, big)), busy.map(::flip), mirrored, listOf(flip(switch)))!!.all))
    }

    @Test
    fun wordsThatDoNotFitGoOnTwoLinesAndThenAreDropped() {
        val one = Words(640, big)
        val two = Words(340, 188)
        val row = Box(0, 700, 720, 820)
        val s = Stand.spot(row, big, listOf(one, two), emptyList(), phone)!!
        assertEquals(two, s.pill!!.words)
        assertEquals(188, s.pill!!.at.bottom - s.pill!!.at.top)
        assertEquals("he stays as tall as one line", big / 92f, s.place.size, 0.001f)
        assertEquals("and level with the line next to the ring", s.place.y + big / 2, s.pill!!.at.bottom.toFloat(), 0f)
        sound("two lines", row, s)
        val alone = Stand.spot(row, big, listOf(one), emptyList(), phone)!!
        assertNull(alone.pill)
        assertEquals(down, alone.place.aim, 0.001f)
        assertEquals(360f, alone.place.x, 0f)
        sound("alone", row, alone)
    }

    @Test
    fun aTargetNothingFitsBesideGetsTheRingAlone() {
        assertNull(Stand.spot(Box(20, 100, 700, 1500), small, listOf(Words(124, small)), emptyList(), phone))
        // Too tall for above and below, and just wide enough beside for him without his words.
        val s = Stand.spot(Box(0, 80, 560, 1520), small, listOf(Words(300, small)), emptyList(), phone)!!
        assertNull(s.pill)
        assertEquals(left, s.place.aim, 0.001f)
    }

    @Test
    fun aRowAsWideAsTheScreenIsRingedRoundItsIconAndLabel() {
        val row = Box(0, 1240, 720, 1348)
        fun part(l: Int, r: Int, words: Boolean = true, leaf: Boolean = true) = Part(Box(l, 1274, r, 1314), words, leaf)
        val icon = part(58, 98, words = false)
        val label = part(140, 430)
        val value = part(447, 624)
        val around = part(0, 720, words = false, leaf = false)
        assertEquals(Box(58, 1274, 430, 1314), Stand.ringed(row, listOf(around, icon, label, value), phone))
        assertEquals(Box(140, 1274, 430, 1314), Stand.ringed(row, listOf(label, value), phone))
        // A wrapper round the icon is no icon, and an empty view is nothing to ring.
        assertEquals(Box(58, 1274, 430, 1314), Stand.ringed(row, listOf(part(0, 120, words = false, leaf = false), part(0, 0, words = false), icon, label), phone))
        assertEquals(Box(290, 1274, 662, 1314), Stand.ringed(row, listOf(icon, label, value).map { it.copy(at = flip(it.at)) }, mirrored))
        assertEquals("a web page's row", row, Stand.ringed(row, emptyList(), phone))
        assertEquals("a button with its words in the middle", row, Stand.ringed(row, listOf(part(280, 440)), phone))
        assertEquals("a row its label sticks out of", Box(140, 1280, 430, 1300), Stand.ringed(Box(0, 1280, 720, 1300), listOf(label), phone))
        assertEquals("narrower than the screen", Box(0, 0, 500, 90), Stand.ringed(Box(0, 0, 500, 90), listOf(Part(Box(10, 10, 90, 40), true, true)), phone))
    }
}
