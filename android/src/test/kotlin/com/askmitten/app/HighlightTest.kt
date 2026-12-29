package com.askmitten.app

import com.askmitten.app.Keys.Box
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HighlightTest {
    private val room = Box(20, 80, 1060, 2320)

    private fun place(t: Box, w: Int = 600, h: Int = 150, room: Box = this.room) = Highlight.place(t, w, h, room, 20, 100, 190, 50)

    private fun apart(a: Box, b: Box) = a.right <= b.left || b.right <= a.left || a.bottom <= b.top || b.bottom <= a.top

    @Test
    fun theWordsStayOnScreenAndOffTheTargetWhereverItIs() {
        for (r in listOf(room, Box(80, 80, 2320, 1000))) for (s in listOf(60 to 60, 140 to 140, 1080 to 160, 300 to 700)) for (w in listOf(120, 600, r.right - r.left)) for (h in listOf(90, 330)) {
            for (l in 0..r.right + 20 - s.first step 60) for (t in 0..r.bottom + 80 - s.second step 60) {
                val at = Box(l, t, l + s.first, t + s.second)
                val spot = place(at, w, h, r) ?: continue
                val b = spot.label
                assertTrue("$at $b", b.left >= r.left && b.top >= r.top && b.right <= r.right && b.bottom <= r.bottom && apart(at, b))
            }
        }
    }

    @Test
    fun aSmallOrEdgeTargetGetsAnArrowThatStartsAtTheWordsAndEndsAtTheTarget() {
        val corners = listOf(Box(960, 90, 1060, 190), Box(20, 90, 120, 190), Box(960, 2200, 1060, 2300), Box(20, 2200, 120, 2300), Box(500, 1200, 600, 1300))
        for (t in corners) {
            val s = place(t)!!
            val top = t.top > 2000
            assertEquals("$t", (t.left + t.right) / 2 to (if (top) t.top else t.bottom), s.to)
            assertEquals("$t", if (top) s.label.bottom else s.label.top, s.from!!.second)
            assertTrue("$t", s.from!!.first in s.label.left..s.label.right)
        }
        assertNotNull(place(Box(820, 1200, 1060, 1300))!!.from)
        assertNull(place(Box(0, 1200, 1080, 1360))!!.from)
        assertNull(place(Box(0, 2200, 1080, 2400))!!.from)
    }

    @Test
    fun aTallTargetGetsItsWordsBesideItAndAFullScreenNone() {
        assertEquals(Box(420, 1125, 1020, 1275), place(Box(100, 80, 400, 2320))!!.label)
        assertEquals(Box(80, 1125, 680, 1275), place(Box(700, 80, 1000, 2320))!!.label)
        assertNull(place(Box(0, 0, 1080, 2400)))
    }

    @Test
    fun inAMenuTheWordsStayOffItsOtherItems() {
        val item = Box(513, 179, 1028, 305)
        val menu = Box(513, 159, 1028, 455)
        for (w in listOf(300, 600)) {
            val s = Highlight.place(item, w, 150, room, 20, 100, 190, 50, menu)!!
            assertTrue("$s", apart(menu, s.label))
            assertNotNull(s.from)
        }
        assertNull(Highlight.place(item, 300, 150, room, 20, 100, 190, 50, Box(0, 0, 1080, 2400)))
    }
}
