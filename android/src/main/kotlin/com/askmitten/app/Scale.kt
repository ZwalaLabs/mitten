package com.askmitten.app

import android.animation.TimeInterpolator
import android.os.Build
import android.view.View
import android.view.animation.PathInterpolator
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

// The scale askmitten.com shares (:root in site/src/styles/global.css), in dp and sp. Every size, gap, radius and shadow in the
// app comes from here; change a step in both. docs/design/scale.md has the rules for choosing one.

object Space {
    const val s4 = 4f
    const val s8 = 8f
    const val s12 = 12f
    const val s16 = 16f
    const val s24 = 24f
    const val s32 = 32f
    const val s48 = 48f
    const val s64 = 64f
    const val s96 = 96f
    const val s128 = 128f
    const val s192 = 192f
    const val s256 = 256f
    const val s384 = 384f
    const val s512 = 512f
}

object Size {
    const val touch = Space.s48
    const val button = Space.s48
    const val buttonSmall = Space.s32
    // The input pill everywhere, the sheet's and Memory's, is one 64 pill around a 48 round button; Home's mic is as tall.
    const val input = Space.s64
    const val chip = Space.s32
    const val tag = Space.s24
    const val round = Space.s48
    const val icon = Space.s24
    const val iconSmall = Space.s16
    const val iconFeature = Space.s32
}

object Border {
    const val hair = 1f
    const val strong = 2f
}

object Radius {
    const val r8 = 8f
    const val r12 = 12f
    const val r16 = 16f
    const val r24 = 24f
    const val r32 = 32f

    const val code = r8
    const val row = r12
    const val inner = r16
    const val card = r24
    const val sheet = r32

    fun pill(height: Float) = height / 2f
}

class Text(val size: Float, val line: Float, val tracking: Float)

object Type {
    val text12 = Text(12f, 1.45f, 0f)
    val text14 = Text(14f, 1.45f, 0f)
    val text16 = Text(16f, 1.45f, 0f)
    val text18 = Text(18f, 1.45f, 0f)
    val text20 = Text(20f, 1.3f, 0f)
    val text24 = Text(24f, 1.3f, -0.02f)
    val text30 = Text(30f, 1.15f, -0.02f)
    val text36 = Text(36f, 1.15f, -0.02f)
    // At 1.0 Hindi vowel signs on two lines touch.
    val text48 = Text(48f, 1.1f, -0.04f)

    fun headline(chars: Int, lead: Boolean) = when {
        lead && chars <= 20 -> text48
        // The sheet needs its height for the question under the title; a page can give its title three lines.
        chars <= (if (lead) 40 else 50) -> text36
        else -> text24
    }

    fun answer(chars: Int) = if (chars <= 60) text24 else text18
}

// The two sets of steps. A page names one in MittenActivity.Page, and the parts in Parts.kt follow.
enum class Texts(val section: Text, val row: Text, val line: Text, val pad: Float) {
    MAIN(Type.text24, Type.text18, Type.text16, Space.s12),
    SMALL(Type.text16, Type.text14, Type.text14, Space.s8),
}

object Weight {
    const val text = 500
    const val strong = 600
}

// The site's shadows are two CSS layers; Android draws one key and one ambient shadow from an elevation, so each step is
// the elevation that reads closest, tinted with ink at the shadow's strength.
enum class Shadow(val elevation: Float, val alpha: Float) {
    ONE(Border.hair, 0.08f),
    TWO(Space.s4, 0.35f),
    THREE(Space.s12, 0.5f),
}

fun View.lift(s: Shadow) {
    elevation = context.dp(s.elevation).toFloat()
    if (Build.VERSION.SDK_INT >= 28) {
        // A shadow stays dark in the dark theme; ink there is light and would glow.
        val tint = (Look.face and 0x00FFFFFF) or ((s.alpha * 255).toInt() shl 24)
        outlineSpotShadowColor = tint
        outlineAmbientShadowColor = tint
    }
}

// Three durations, an ease, a spring and the curve Mitten flies on. Enter with the spring or the ease, leave with the ease at
// the next shorter duration. With Android's "Remove animations" (animator duration scale 0) every animator ends at once, so
// nothing moves. The window animations in res/anim use the same values from res/values/motion.xml.
object Motion {
    const val fast = 150L
    const val base = 250L
    const val slow = 400L
    const val spring = 600L
    const val stagger = 80L
    const val staggerMax = 5
    const val rise = Space.s32
    const val scaleFrom = 0.94f
    const val pressScale = 0.97f
    // One full cycle of a breathing or listening loop, and one turn of a spinner. They run only while Mitten listens or
    // works; Mitten's idle bob, blink and glances are the mascot's exception.
    const val loop = 1200L
    const val spin = 900L

    fun leave(enter: Long) = if (enter >= slow) base else fast

    // Interpolators keep no state, so one instance serves every animation.
    private val EASE = PathInterpolator(0.16f, 1f, 0.3f, 1f)

    fun ease(): TimeInterpolator = EASE

    // Gentle at both ends: the ease covers a fifth of the way in its first frame, which over a whole screen is a jump.
    private val FLY = PathInterpolator(0.3f, 0.05f, 0.4f, 0.93f)

    fun fly(): TimeInterpolator = FLY

    fun spring(): TimeInterpolator = Spring
}

// A damped spring (damping ratio 0.8) run over Motion.spring: one small overshoot, about 2%, then it settles.
private object Spring : TimeInterpolator {
    private const val DAMPING = 0.8f
    // Natural frequency in units of the whole run, so the envelope has fallen below 0.2% by the end.
    private const val OMEGA = 7.8f
    private val damped = OMEGA * sqrt(1 - DAMPING * DAMPING)
    private val ratio = DAMPING / sqrt(1 - DAMPING * DAMPING)

    override fun getInterpolation(t: Float): Float {
        if (t >= 1f) return 1f
        return 1f - exp(-DAMPING * OMEGA * t) * (cos(damped * t) + ratio * sin(damped * t))
    }
}
