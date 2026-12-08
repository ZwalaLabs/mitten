package com.askmitten.app

import android.animation.ValueAnimator
import android.content.Context
import android.os.Build
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT

// First-run setup: only what this phone must allow, one step at a time. It remembers the step reached, so leaving and
// coming back resumes there. The engine is never a step: the built-in one needs nothing from the user.
object Setup {
    class Step(val id: Checks.Id, val optional: Boolean, val title: String, val line: String, val hint: String? = null, val skipWhenOn: Boolean = false, val notNow: Boolean = optional)

    val STEPS = listOfNotNull(
        Step(Checks.Id.SCREEN, false, "let me see and tap the screen.", "i read what's on screen and tap for you, so i can use your apps the way you do.",
            "find Mitten in the list, open it and turn it on."),
        Step(Checks.Id.POWER, true, "open me with the power button.", "make me your assistant app, then hold the power button whenever you want to ask.",
            "pick Mitten as the default digital assistant app."),
        Step(Checks.Id.MIC, true, "let me hear you.", "turn on the microphone so you can talk to me instead of typing."),
        // Before Android 13 notifications are on unless turned off, so the step would only say "it's on."
        if (Build.VERSION.SDK_INT >= 33) Step(Checks.Id.NOTIFS, true, "let me send you notifications.", "then you see stop and my questions while i work, and hear from me when i'm done.") else null,
        Step(Checks.Id.READ_NOTIFS, true, "let me read notifications.", "then a rule like “when Kenji texts, read it to me” can start on its own.",
            "turn on Mitten, then come back."),
        Step(Checks.Id.BACKGROUND, true, "let me work in the background.", "then battery saver won't hold back things i do at a set time."),
        // Android 12+ only: before that, exact timing needs no permission. Running in the background allows it too, so after
        // the step before, it is usually on already and not shown.
        if (Build.VERSION.SDK_INT >= 31) Step(Checks.Id.EXACT, false, "let me start on the minute.", "one-time tasks and routines need it: without it i can't save them.",
            "turn on “allow setting alarms and reminders”, then come back.", skipWhenOn = true, notNow = true) else null,
    )

    private const val DONE = "setup_done"
    private const val AT = "setup_at"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("mitten", Context.MODE_PRIVATE)

    // An install from before setup existed already has screen access on: it is treated as set up rather than walked through again.
    fun unfinished(ctx: Context): Boolean {
        val p = prefs(ctx)
        if (p.contains(DONE)) return !p.getBoolean(DONE, false)
        if (MittenService.running) {
            p.edit().putBoolean(DONE, true).apply()
            return false
        }
        return true
    }

    fun begin(ctx: Context) {
        if (!prefs(ctx).contains(DONE)) prefs(ctx).edit().putBoolean(DONE, false).apply()
    }

    fun at(ctx: Context) = resumeAt(prefs(ctx).getInt(AT, 0), MittenService.running)

    // Nothing past the first step works without screen access, so with it off again setup starts over rather than resuming.
    fun resumeAt(saved: Int, screenOn: Boolean) = if (screenOn) saved.coerceIn(0, STEPS.size) else 0

    fun moveTo(ctx: Context, i: Int) = prefs(ctx).edit().putInt(AT, i).apply()

    fun finish(ctx: Context) = prefs(ctx).edit().putBoolean(DONE, true).remove(AT).apply()

    fun reset(ctx: Context) = prefs(ctx).edit().putBoolean(DONE, false).remove(AT).apply()

    fun state(ctx: Context, s: Step) = Checks.one(ctx, s.id)?.state ?: Checks.State.UNKNOWN
}

class SetupScreen(app: MittenActivity) : PageScreen(app) {
    private var at = Setup.at(c)
    // The step on screen was off when shown, so turning it on in system settings moves on by itself.
    private var wasOff = false
    private var drawn = ""
    private val count = c.text(Type.text14, "", Look.soft, Weight.strong)
    private val segments = c.row { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
    private val holder = c.column()
    private var block: View? = null
    // The old block is fading out; a second quick tap on it must not skip another step.
    private var swapping = false

    init {
        Setup.begin(c)
        body.addView(segments, lp(h = c.dp(Space.s8)) { topMargin = c.dp(Space.s4); marginStart = c.dp(Space.s4); marginEnd = c.dp(Space.s4) })
        body.addView(count.apply { setPadding(c.dp(Space.s4), c.dp(Space.s12), c.dp(Space.s4), 0) })
        body.addView(holder)
    }

    override fun refresh() {
        if (at > 0 && !MittenService.running) return go(0)
        val step = Setup.STEPS.getOrNull(at)
        val state = step?.let { Setup.state(c, it) }
        if (step != null && state == Checks.State.ON && (wasOff || step.skipWhenOn)) return go(at + 1)
        val restricted = step?.id == Checks.Id.SCREEN && Checks.mayBeRestricted(c)
        val key = "$at|$state|$restricted"
        if (key == drawn) return
        val first = drawn.isEmpty()
        drawn = key
        wasOff = state == Checks.State.OFF
        paintProgress(step)
        val next = if (step == null) done() else stepView(step, state ?: Checks.State.UNKNOWN, restricted)
        swap(next, animate = !first && block?.tag != next.tag)
    }

    private fun go(i: Int) {
        if (swapping) return
        at = i.coerceIn(0, Setup.STEPS.size)
        Setup.moveTo(c, at)
        wasOff = false
        refresh()
    }

    private fun paintProgress(step: Setup.Step?) {
        segments.removeAllViews()
        // A step that skips itself when on counts only once the steps before it are done (the battery step usually turns it
        // on), so the total never promises a step and then drops it.
        val shown = Setup.STEPS.indices.filter { i -> !Setup.STEPS[i].skipWhenOn || i <= at && Setup.state(c, Setup.STEPS[i]) != Checks.State.ON || i == at }
        val n = if (step == null) shown.size else shown.indexOf(at) + 1
        // Filled up to the step on screen, so the bar reads as how far along setup is.
        repeat(shown.size) { i ->
            segments.addView(View(c).apply { background = c.box(if (i < n) Look.ink else Look.line, Radius.pill(Space.s8)) }, lp(0, MATCH_PARENT, 1f) { if (i > 0) marginStart = c.dp(Space.s4) })
        }
        count.visibility = if (step == null) View.GONE else View.VISIBLE
        count.text = when {
            step == null -> ""
            step.optional -> "step $n of ${shown.size} · optional"
            else -> "step $n of ${shown.size}"
        }
    }

    private fun head(mood: PebbleView.Mood, title: String, line: String) = c.column {
        addView(PebbleView(c).apply { this.mood = mood }, lp(c.dp(Space.s96), c.dp(Space.s96)) { topMargin = c.dp(Space.s24); bottomMargin = c.dp(Space.s16); marginStart = -c.dp(Space.s8) })
        addView(c.text(Type.text30, title, Look.ink, Weight.strong).apply {
            setPadding(c.dp(Space.s4), 0, c.dp(Space.s4), 0)
            heading()
        })
        addView(c.text(Type.text18, line, Look.soft).apply { setPadding(c.dp(Space.s4), c.dp(Space.s12), c.dp(Space.s4), 0) })
    }

    private fun stepView(step: Setup.Step, state: Checks.State, restricted: Boolean): View {
        val check = Checks.one(c, step.id)
        val on = state == Checks.State.ON
        return c.column {
            tag = "${step.id}:$on"
            addView(head(if (on) PebbleView.Mood.HAPPY else PebbleView.Mood.ASKING, step.title, step.line))
            if (on) {
                addView(c.row {
                    addView(c.glyph(R.drawable.ic_check, Look.good), lp(c.dp(Size.iconSmall), c.dp(Size.iconSmall)) { marginEnd = c.dp(Space.s8) })
                    addView(c.text(Type.text16, "it's on.", Look.ink, Weight.strong))
                }, lp { topMargin = c.dp(Space.s24); marginStart = c.dp(Space.s4) })
            } else {
                step.hint?.let { addView(c.note(it)) }
                if (restricted) addView(guide(), lp { topMargin = c.dp(Space.s24) })
            }
            addView(c.column {
                if (on) addView(c.button("next", Btn.PRIMARY) { go(at + 1) })
                else check?.button?.let { label -> addView(c.button(label, Btn.PRIMARY) { check.fix?.invoke(app) }) }
                if (!on && step.notNow) addView(c.button("not now", Btn.LINE) { go(at + 1) }, lp { topMargin = c.dp(Space.s12) })
            }, lp { topMargin = c.dp(Space.s32) })
        }
    }

    // Shown beside the step rather than behind "show me how": an APK from the website is the normal way in, and on
    // Android 13+ its switch stays grey until this is done.
    private fun guide() = c.card().apply {
        setPadding(c.dp(Space.s16), c.dp(Space.s16), c.dp(Space.s16), c.dp(Space.s16))
        addView(c.text(Type.text14, "is the switch greyed out? android does that for apps from outside the Play Store.", Look.ink, Weight.strong), lp { bottomMargin = c.dp(Space.s12) })
        addView(c.restrictedSteps())
    }

    private fun done(): View {
        Setup.finish(c)
        val power = Checks.one(c, Checks.Id.POWER)?.state == Checks.State.ON
        return c.column {
            tag = "done"
            addView(head(PebbleView.Mood.HAPPY, "all set.",
                if (power) "hold the power button and ask me anything." else "tap the bar at the bottom of home and ask me anything."))
            addView(c.note("you can change any of this later in settings."))
            addView(c.button("start", Btn.PRIMARY) { app.back() }, lp { topMargin = c.dp(Space.s32) })
        }
    }

    // The block below the progress cross-fades: the old one out quickly, the new one in rising 12 dp.
    private fun swap(next: View, animate: Boolean) {
        val old = block
        block = next
        // TalkBack reads the new step's title as it arrives.
        if (Build.VERSION.SDK_INT >= 28) view.accessibilityPaneTitle = Setup.STEPS.getOrNull(at)?.title ?: "all set."
        // A block that was never attached (replaced while the one before it faded) has nothing to fade: swap at once.
        if (old == null || old.parent == null || !animate || !ValueAnimator.areAnimatorsEnabled()) {
            holder.getChildAt(0)?.animate()?.cancel()
            holder.removeAllViews()
            next.alpha = 1f
            next.translationY = 0f
            holder.addView(next)
            swapping = false
            return
        }
        swapping = true
        old.animate().cancel()
        old.animate().alpha(0f).setDuration(Motion.fast).setInterpolator(Motion.ease()).withEndAction {
            if (block !== next) return@withEndAction
            holder.removeAllViews()
            next.alpha = 0f
            next.translationY = c.dp(Motion.rise).toFloat()
            holder.addView(next)
            swapping = false
            next.animate().alpha(1f).translationY(0f).setDuration(Motion.base).setInterpolator(Motion.ease())
            // A refresh dropped during the fade (back from a system screen with the step on) still moves on.
            refresh()
        }
    }
}
