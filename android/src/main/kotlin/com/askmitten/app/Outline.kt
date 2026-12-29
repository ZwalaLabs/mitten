package com.askmitten.app

import android.graphics.Path
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

// Mitten's outline on his 120 grid: his body, and the point he grows to show something. Body and point are one convex path, so
// they have one edge and one fill, and it is changed in place, so a frame allocates nothing.
class Outline {
    val path = Path().also(::whole)

    // aim: which way the point goes, in radians clockwise from right. out: how far it is out, 0 to 1.
    fun point(aim: Float, out: Float) {
        path.rewind()
        val d = mix(SUNK, TIP, out)
        val ux = cos(aim)
        val uy = sin(aim)
        // Its straight sides leave the body where it is widest to either side as seen from the tip.
        var a = 0
        var b = 0
        var right = 0f
        var left = 0f
        for (i in 0 until RIM.size / 2) {
            val x = RIM[2 * i] - MIDDLE
            val y = RIM[2 * i + 1] - MIDDLE
            val ahead = d - x * ux - y * uy
            val wide = (y * ux - x * uy) / ahead
            // The tip is still inside the body, or so little out that its sides would lie along it.
            if (ahead <= 0f || wide > FLAT || wide < -FLAT) return whole(path)
            if (wide > right) { right = wide; a = i }
            if (wide < left) { left = wide; b = i }
        }
        path.moveTo(RIM[2 * a], RIM[2 * a + 1])
        var i = a
        while (i != b) {
            val n = i / STEPS
            val ends = b / STEPS == n && b > i
            piece(path, n, (i % STEPS) / STEPS.toFloat(), if (ends) (b % STEPS) / STEPS.toFloat() else 1f)
            i = if (ends) b else (n + 1) % 4 * STEPS
        }
        val tx = MIDDLE + d * ux
        val ty = MIDDLE + d * uy
        val ka = minOf(1f, ROUND / hypot(RIM[2 * a] - tx, RIM[2 * a + 1] - ty))
        val kb = minOf(1f, ROUND / hypot(RIM[2 * b] - tx, RIM[2 * b + 1] - ty))
        path.lineTo(mix(tx, RIM[2 * b], kb), mix(ty, RIM[2 * b + 1], kb))
        path.quadTo(tx, ty, mix(tx, RIM[2 * a], ka), mix(ty, RIM[2 * a + 1], ka))
        path.close()
    }

    companion object {
        const val GRID = 120f
        // From his middle: his body's side, the tip at rest, and where the tip starts, inside him.
        const val BODY = 46f
        const val TIP = 73f
        private const val SUNK = 40f
        private const val MIDDLE = GRID / 2
        // How far back along each side the tip starts to round.
        private const val ROUND = 5f
        private const val FLAT = 8.238f
        private const val STEPS = 24

        // Four cubics, each ending where the next starts.
        private val CUBICS = floatArrayOf(
            60f, 14f, 92f, 14f, 106f, 32f, 106f, 62f, 106f, 92f, 90f, 106f, 60f, 106f,
            30f, 106f, 14f, 92f, 14f, 62f, 14f, 32f, 28f, 14f, 60f, 14f,
        )

        private val RIM = FloatArray(4 * STEPS * 2) { val t = it / 2 % STEPS / STEPS.toFloat(); blend(it / 2 / STEPS * 6 + it % 2, t, t, t) }

        private fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t

        // de Casteljau with a step of its own at each level, which gives the control points of any piece of a cubic.
        private fun blend(n: Int, a: Float, b: Float, c: Float): Float {
            val p = mix(CUBICS[n], CUBICS[n + 2], a)
            val q = mix(CUBICS[n + 2], CUBICS[n + 4], a)
            val r = mix(CUBICS[n + 4], CUBICS[n + 6], a)
            return mix(mix(p, q, b), mix(q, r, b), c)
        }

        private fun piece(path: Path, n: Int, from: Float, to: Float) {
            val x = n * 6
            val y = x + 1
            path.cubicTo(blend(x, from, from, to), blend(y, from, from, to), blend(x, from, to, to), blend(y, from, to, to), blend(x, to, to, to), blend(y, to, to, to))
        }

        private fun whole(path: Path) {
            path.moveTo(CUBICS[0], CUBICS[1])
            for (n in 0..3) piece(path, n, 0f, 1f)
            path.close()
        }
    }
}
