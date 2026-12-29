package com.askmitten.app

import com.askmitten.app.Keys.Box
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

// What is ringed and where Mitten stands to point at it. It knows only bounds, in px, never an app or a word.
object Stand {
    // room: where he and his words may be. end: right, or left in a right-to-left layout.
    data class Screen(val wide: Int, val high: Int, val dp: Float, val room: Box, val rtl: Boolean = false) {
        // Whole px, as Look.dp gives what is drawn.
        fun px(v: Float) = (v * dp).toInt()
    }

    // Something inside a target. leaf: it has no children.
    data class Part(val at: Box, val words: Boolean, val leaf: Boolean)

    // The middle of the ring's line.
    data class Ring(val at: Box, val corner: Float)

    // One way to set the words: how wide they are, and how high their pill is.
    data class Words(val wide: Int, val high: Int)

    // text: the left of the words. flat: it runs off the screen's end, as the tab does, so it has no corners there.
    data class Pill(val at: Box, val text: Int, val words: Words, val flat: Boolean)

    // all: him with his white edge, and the words.
    data class Spot(val place: Place, val pill: Pill?, val all: Box)

    // The target, or in a row about as wide as the screen only its label and the icon before that, so he can stand in the row's
    // own empty half. Without a label in its first half, as on a wide button, it is the whole row.
    fun ringed(at: Box, parts: List<Part>, screen: Screen): Box {
        if (4 * (at.right - at.left) < 3 * screen.wide) return at
        if (screen.rtl) return flip(ringed(flip(at, screen), parts.map { it.copy(at = flip(it.at, screen)) }, screen.copy(rtl = false)), screen)
        val seen = parts.filter { it.at.left < it.at.right && it.at.top < it.at.bottom }
        val label = seen.filter { it.words && it.at.left + it.at.right < at.left + at.right }
        val from = label.minOfOrNull { it.at.left } ?: return at
        val all = label + seen.filter { it.leaf && it.at.left + it.at.right < 2 * from }
        return Box(
            maxOf(at.left, all.minOf { it.at.left }), maxOf(at.top, all.minOf { it.at.top }),
            minOf(at.right, all.maxOf { it.at.right }), minOf(at.bottom, all.maxOf { it.at.bottom }),
        )
    }

    fun ring(r: Box, screen: Screen): Ring {
        val out = screen.px(Space.s8)
        val edge = screen.px(3f)
        val g = Box(maxOf(r.left - out, edge), maxOf(r.top - out, edge), minOf(r.right + out, screen.wide - edge), minOf(r.bottom + out, screen.high - edge))
        return Ring(g, minOf(Radius.card * screen.dp, (g.right - g.left) / 2f, (g.bottom - g.top) / 2f))
    }

    // r: what is ringed. high: his own height. words: the ways to set them, best first. busy: the bounds of everything else worth
    // reading. The first place that fits and covers none of it, else the one that covers least, else the same without the words;
    // null when he fits nowhere and the ring has to do.
    fun spot(r: Box, high: Int, words: List<Words>, busy: List<Box>, screen: Screen): Spot? {
        if (screen.rtl) {
            val ltr = screen.copy(rtl = false, room = flip(screen.room, screen))
            return spot(flip(r, screen), high, words, busy.map { flip(it, screen) }, ltr)?.let { flip(it, screen) }
        }
        val g = ring(r, screen)
        for (w in words + null) tries(g, high, w, screen).minByOrNull { t -> busy.sumOf { t.covers(it) } }?.let { return it.spot() }
        return null
    }

    // One place that fits; left to bottom are the bounds of all of him and the words.
    private class Try(val place: Place, val pill: Pill?, val left: Float, val top: Float, val right: Float, val bottom: Float) {
        fun covers(b: Box): Double {
            val wide = minOf(b.right.toFloat(), right) - maxOf(b.left.toFloat(), left)
            val high = minOf(b.bottom.toFloat(), bottom) - maxOf(b.top.toFloat(), top)
            return if (wide > 0 && high > 0) wide.toDouble() * high else 0.0
        }

        fun spot() = Spot(place, pill, Box(floor(left).toInt(), floor(top).toInt(), ceil(right).toInt(), ceil(bottom).toInt()))
    }

    // Beside the ring on the side with more room, then on the other, then above it, then below.
    private fun tries(ring: Ring, high: Int, w: Words?, screen: Screen): List<Try> {
        val g = ring.at
        val room = screen.room
        val gap = screen.px(Space.s8)
        val edge = screen.px(Border.strong)
        val body = high / 2f
        val tip = body * Outline.TIP / Outline.BODY
        val long = if (w == null) 0f else body + gap + w.wide + screen.px(Space.s12)
        val cx = (g.left + g.right) / 2f
        val cy = (g.top + g.bottom) / 2f
        val fit = ArrayList<Try>()
        // way: 1 when the words are to his right, -1 to his left.
        fun add(aim: Double, x: Float, y: Float, way: Int) {
            val end = x + way * long
            val text = if (way > 0) x + body + gap else x - body - gap - (w?.wide ?: 0)
            val flat = w != null && way > 0 && end > room.right && text + w.wide <= room.right
            val tipX = x + tip * cos(aim).toFloat()
            val tipY = y + tip * sin(aim).toFloat()
            val half = (w?.high ?: high) / 2f
            // Above and below the ring a second line goes on the far side of the first, or it would lie on the ring.
            val lift = (half - body) * sin(aim).toFloat()
            val left = minOf(x - body, end, tipX)
            val right = if (flat) screen.wide.toFloat() else maxOf(x + body, end, tipX)
            val top = minOf(y - body, y - lift - half, tipY)
            val bottom = maxOf(y + body, y - lift + half, tipY)
            if (left < room.left || right > room.right && !flat || top < room.top || bottom > room.bottom) return
            val px = x.roundToInt()
            val py = y.roundToInt()
            val pill = w?.let {
                val far = if (flat) screen.wide else end.roundToInt()
                val from = (py - lift - half).roundToInt()
                Pill(Box(minOf(px, far), from, maxOf(px, far), from + it.high), text.roundToInt(), it, flat)
            }
            fit += Try(Place(px.toFloat(), py.toFloat(), high / (2 * Outline.BODY), aim.toFloat()), pill, left - edge, top - edge, right + edge, bottom + edge)
        }
        val ways = listOf(1, -1)
        for (way in if (room.right - g.right >= g.left - room.left) ways else ways.reversed())
            add(if (way > 0) PI else 0.0, if (way > 0) g.right + gap + tip else g.left - gap - tip, cy, way)
        // Along the ring's flat side, as near its middle as lets the words fit.
        val from = g.left + ring.corner
        val to = g.right - ring.corner
        for (above in listOf(true, false)) for (way in if (room.right - cx >= cx - room.left) ways else ways.reversed()) {
            val x = if (way > 0) minOf(cx, maxOf(from, minOf(to, room.right - long))) else maxOf(cx, minOf(to, maxOf(from, room.left + long)))
            add(if (above) PI / 2 else -PI / 2, x, if (above) g.top - gap - tip else g.bottom + gap + tip, way)
        }
        return fit
    }

    private fun flip(b: Box, s: Screen) = Box(s.wide - b.right, b.top, s.wide - b.left, b.bottom)

    private fun flip(p: Spot, s: Screen) = Spot(
        // Mirrored, right is left, and up and down stay.
        p.place.copy(x = s.wide - p.place.x, aim = if (cos(p.place.aim) > 0.5f) PI.toFloat() else if (cos(p.place.aim) < -0.5f) 0f else p.place.aim),
        p.pill?.let { it.copy(at = flip(it.at, s), text = s.wide - it.text - it.words.wide) },
        flip(p.all, s),
    )
}
