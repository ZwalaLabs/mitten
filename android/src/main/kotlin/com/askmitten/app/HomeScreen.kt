package com.askmitten.app

import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ScrollView

class HomeScreen(app: MittenActivity) : Screen(app) {
    private val c = app

    private var night = Look.night()
    private val sky = View(c)
    private val stars = Stars(c)
    private val glow = View(c)
    private val eye = PebbleView(c).apply {
        setOnClickListener { tapped() }
        isFocusable = false
    }

    private val title = Headline(c, lead = true).apply {
        gravity = Gravity.CENTER
        heading()
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val line = c.text(Type.text18, "", Look.soft).apply {
        gravity = Gravity.CENTER
        balanced()
    }
    private val open = c.text(Type.text18, "", Look.ink, Weight.strong).apply {
        gravity = Gravity.CENTER
        balanced()
        minimumHeight = c.dp(Size.touch)
        setOnClickListener { people() }
        pressable()
    }
    private val later = c.button("set me up", Btn.LINE) { app.push(MittenActivity.Page.SETUP) }
    private val step = c.ellipsized(Type.text16, Look.soft).apply { gravity = Gravity.CENTER }

    private val needTitle = c.text(Type.text18, "", Look.ink, Weight.strong).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
    private val need = c.row {
        background = c.box(Look.peach, Radius.card)
        setPadding(c.dp(Space.s16), c.dp(Space.s16), c.dp(Space.s16), c.dp(Space.s16))
        addView(c.column {
            addView(needTitle)
            addView(c.ellipsized(Type.text16, Look.ember).apply { text = "waiting for your ok" })
        }, lp(0, WRAP_CONTENT, 1f) { marginEnd = c.dp(Space.s12) })
        val bleed = -c.dp((Size.touch - Size.buttonSmall) / 2f)
        // The row itself carries "look" for TalkBack, so the question and its button are one stop.
        addView(c.button("look", Btn.PRIMARY, small = true) { look() }.apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO },
            lp(WRAP_CONTENT, WRAP_CONTENT) { topMargin = bleed; bottomMargin = bleed })
        setOnClickListener { look() }
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, "look"))
            }
        }
    }

    private var fixGo: (() -> Unit)? = null
    private val fix = c.button("set me up", Btn.PRIMARY) { fixGo?.invoke() }
    private val stop = c.button("stop", Btn.LINE, R.drawable.ic_stop) {
        Agent.stop(c)
        refresh()
    }

    private val words = c.column {
        gravity = Gravity.CENTER_HORIZONTAL
        addView(title)
        addView(line, lp { topMargin = c.dp(Space.s8) })
        addView(open, lp(WRAP_CONTENT, WRAP_CONTENT) { topMargin = c.dp(Space.s4) })
        addView(step, lp { topMargin = c.dp(Space.s16) })
        addView(need, lp { topMargin = c.dp(Space.s24) })
        addView(fix, lp(WRAP_CONTENT, WRAP_CONTENT) { topMargin = c.dp(Space.s24) })
        addView(later, lp(WRAP_CONTENT, WRAP_CONTENT) { topMargin = c.dp(Space.s12) })
        addView(stop, lp(WRAP_CONTENT, WRAP_CONTENT) { topMargin = c.dp(Space.s24) })
    }
    private val scroll = ScrollView(c).apply {
        isVerticalScrollBarEnabled = false
        addView(words)
    }

    private val mic = c.round(R.drawable.ic_mic, "talk", Look.accent, Look.face, Size.input) { listen() }.apply {
        id = View.generateViewId()
        isFocusable = true
        // A Tangerine ring on the Tangerine mic would not show, so it circles the mic with a gap.
        val ring = Look.pill(0, c.dp(Radius.pill(Size.input + 2 * Space.s8)).toFloat(), c.dp(Border.strong), Look.accent)
        foreground = StateListDrawable().apply { addState(intArrayOf(android.R.attr.state_focused), InsetDrawable(ring, -c.dp(Space.s8))) }
    }
    private val keyboard = c.round(R.drawable.ic_keyboard, "type instead") { type() }.apply {
        id = View.generateViewId()
        isFocusable = true
    }
    private val controls = FrameLayout(c).apply {
        clipChildren = false
        addView(mic, FrameLayout.LayoutParams(c.dp(Size.input), c.dp(Size.input), Gravity.CENTER))
        addView(keyboard, FrameLayout.LayoutParams(c.dp(Size.round), c.dp(Size.round), Gravity.END or Gravity.CENTER_VERTICAL))
    }

    // As tall as its words, up to a cap; the words scroll and the controls stay pinned under them.
    private val panel = c.column {
        background = topRounded(Look.paper, c.dp(Radius.sheet).toFloat())
        clipChildren = false
        addView(scroll, lp(MATCH_PARENT, WRAP_CONTENT, 1f))
        addView(controls, lp(MATCH_PARENT, c.dp(Size.input)) { topMargin = c.dp(Space.s24) })
    }

    // The menu's own label names the problem, so TalkBack doesn't stop on the dot as well.
    private val dot = View(c).apply {
        background = c.box(Look.ember, Radius.r8)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val menu = c.round(R.drawable.ic_menu, "menu") { app.push(MittenActivity.Page.MENU) }.apply {
        isFocusable = true
        accessibilityTraversalAfter = keyboard.id
        addView(dot, FrameLayout.LayoutParams(c.dp(Space.s8), c.dp(Space.s8), Gravity.TOP or Gravity.END).apply {
            topMargin = c.dp(Space.s8)
            rightMargin = c.dp(Space.s8)
        })
    }

    override val view: View = object : FrameLayout(c) {
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            follow(r - l)
        }
    }.apply {
        addView(sky)
        addView(stars)
        addView(glow, FrameLayout.LayoutParams(c.dp(Space.s256), c.dp(Space.s256)))
        addView(eye, FrameLayout.LayoutParams(c.dp(MITTEN), c.dp(MITTEN)))
        addView(panel)
        addView(menu)
        accessibilityPaneTitle = "mitten"
    }

    private var shown = ""
    private var hidden = false
    private val visible = mutableSetOf<View>()
    private val expire = Runnable { refresh() }

    init {
        inset(0, 0)
        // Rebuilt under an open sheet, after a theme or font change, home starts covered so there is never a second Mitten.
        if (AskActivity.showing) covered(true)
        if (!app.greeted) {
            app.greeted = true
            arrive()
        }
    }

    // Mitten and the sky follow the panel's edge, which rises as the words grow; his lowest 24 dp sit behind it.
    private fun follow(w: Int) {
        val edge = panel.top
        val size = c.dp(MITTEN)
        val top = edge - size + c.dp(Space.s24)
        val left = (w - size) / 2
        eye.layout(left, top, left + size, top + size)
        val g = c.dp(Space.s256)
        glow.layout(left + (size - g) / 2, top + (size - g) / 2, left + (size + g) / 2, top + (size + g) / 2)
        sky.layout(0, 0, w, edge + c.dp(Space.s48))
        stars.layout(0, 0, w, edge)
    }

    override fun inset(top: Int, bottom: Int) {
        menu.layoutParams = FrameLayout.LayoutParams(c.dp(Size.round), c.dp(Size.round), Gravity.TOP or Gravity.END).apply {
            topMargin = top + c.dp(Space.s8)
            rightMargin = c.dp(Space.s16)
        }
        // The cap leaves room above the panel for Mitten under the status bar, so a large font never pushes him off screen.
        panel.layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM).apply { topMargin = top + c.dp(Space.s128) }
        panel.setPadding(c.dp(Space.s24), c.dp(Space.s32), c.dp(Space.s24), c.dp(Space.s24) + bottom)
    }

    private fun arrive() {
        if (!android.animation.ValueAnimator.areAnimatorsEnabled()) return
        eye.translationY = c.dp(Motion.rise).toFloat()
        eye.animate().translationY(0f).setDuration(Motion.spring).setInterpolator(Motion.spring())
        words.alpha = 0f
        words.animate().alpha(1f).setStartDelay(Motion.stagger).setDuration(Motion.base).setInterpolator(Motion.ease())
        controls.alpha = 0f
        controls.animate().alpha(1f).setStartDelay(2 * Motion.stagger).setDuration(Motion.base).setInterpolator(Motion.ease())
    }

    override val lightTop get() = !night

    // Night sky in the dark theme, or from 20:00 to 04:59 in either.
    private fun paintSky(n: Boolean) {
        night = n
        val stops = if (n) Look.skyNight else Look.skyDay
        // The sky's last colour runs on under the panel, so nothing changes there when the panel fades under the sheet.
        view.setBackgroundColor(stops.last())
        sky.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, stops).apply {
            if (Build.VERSION.SDK_INT >= 29) setColors(stops, if (n) Look.skyNightStops else Look.skyDayStops)
        }
        val g = if (n) Look.glowNight else Look.glowDay
        glow.background = GradientDrawable().apply {
            gradientType = GradientDrawable.RADIAL_GRADIENT
            gradientRadius = c.dp(Space.s128).toFloat()
            colors = intArrayOf(g, g and 0x00FFFFFF)
        }
        stars.visibility = if (n) View.VISIBLE else View.GONE
        eye.orbit = if (n) Look.moon else null
        app.bars(this)
    }

    override fun refresh() {
        Look.night().let { if (it != night || sky.background == null) paintSky(it) }
        // An old answer is fine here; Settings probes afresh whenever it opens.
        Engine.refresh(c, 10 * 60_000L)
        val off = Checks.firstOff(c)
        val setup = !MittenService.running && Setup.unfinished(c)
        val who = People(Clients.real(c))
        val running = Agent.running
        val proposal = if (!running) Agent.proposal() else null
        val memo = if (!running) Agent.memory() else null
        val runs = Runs.list(c)
        val last = runs.filter { it.end != null && it.outcome != RunOutcome.MISSED }.maxByOrNull { it.end ?: 0 }
        val ended = last?.takeIf { it.result != RunLog.LOST && System.currentTimeMillis() - (it.end ?: 0) < DONE_MS && !deleted(it) }
        var talk = true
        visible.clear()
        view.removeCallbacks(expire)
        val state = when {
            // A client's page needs nothing turned on, so someone new gets one before they are asked for anything.
            setup && Clients.real(c).isEmpty() -> {
                eye.mood = PebbleView.Mood.IDLE
                title.say("let's start with a client.")
                line.text = "share their WhatsApp chat with me and i'll show you what's pending."
                offer("show me how") { app.push(MittenActivity.Page.PEOPLE) }
                visible += later
                talk = false
                "start"
            }
            off != null -> {
                eye.mood = PebbleView.Mood.ASKING
                title.say("i need a hand first.")
                line.text = Checks.blocking(c) ?: off.short
                pending(who)
                offer(if (setup) "set me up" else "open settings") { app.push(if (setup) MittenActivity.Page.SETUP else MittenActivity.Page.SETTINGS) }
                talk = false
                "fix"
            }
            Agent.waiting || proposal != null || memo != null -> {
                eye.mood = PebbleView.Mood.ASKING
                title.say("i need you.")
                line.text = ""
                val q = when {
                    Agent.waiting -> Agent.question.substringBefore("\n")
                    proposal != null -> proposal.second.substringBefore("\n\n")
                    else -> "remember “${memo?.second}”?"
                }
                needTitle.text = q
                need.contentDescription = "$q, waiting for your ok"
                visible += need
                talk = false
                "waiting"
            }
            running -> {
                eye.mood = PebbleView.Mood.WORKING
                val sending = Agent.sending?.takeIf { !Agent.stopped }
                title.say(when {
                    Agent.stopped -> "stopping…"
                    sending != null -> "sending to ${sending.first} in ${NotifReply.CANCEL_MS / 1000} seconds."
                    else -> "on it."
                })
                line.text = "“${sending?.second ?: Agent.task}”"
                if (Prefs.showSteps(c) && Agent.step.isNotBlank()) {
                    step.text = Agent.step
                    visible += step
                }
                stop.relabel(if (sending != null) "don't send" else "stop")
                stop.isEnabled = !Agent.stopped
                stop.alpha = if (Agent.stopped) 0.45f else 1f
                visible += stop
                talk = false
                "working"
            }
            ended != null -> {
                val outcome = ended.outcome
                eye.mood = when (outcome) {
                    RunOutcome.DONE -> PebbleView.Mood.HAPPY
                    RunOutcome.DIDNT_FINISH -> PebbleView.Mood.SORRY
                    else -> PebbleView.Mood.IDLE
                }
                title.say(when (outcome) {
                    RunOutcome.DONE -> "done."
                    RunOutcome.DIDNT_FINISH -> "i couldn't do it."
                    else -> "stopped."
                })
                line.text = if (outcome == RunOutcome.STOPPED) "you stopped me." else RunLog.firstSentence(ended.result, 120)
                val again = if (outcome == RunOutcome.DIDNT_FINISH) Agent.retryFor(ended.id) else null
                if (again != null) offer(again.label) { runCatching { c.startActivity(AskActivity.retry(c, again)) } }
                view.postDelayed(expire, DONE_MS - (System.currentTimeMillis() - (ended.end ?: 0)) + 500)
                "ended:${ended.id}"
            }
            else -> {
                eye.mood = PebbleView.Mood.IDLE
                title.say("what\u00A0should i do?")
                pending(who)
                line.text = when {
                    open in visible -> ""
                    runs.isEmpty() -> "try “set an alarm for 7”, “text Kenji i'm running late” or “what's the weather in Lisbon?”"
                    Checks.one(c, Checks.Id.POWER)?.state == Checks.State.ON -> "tap the mic and say it, or hold the power button from anywhere."
                    else -> "tap the mic and say it. i'll use your apps for you."
                }
                if (runs.isEmpty()) "first" else "idle"
            }
        }
        line.visibility = if (line.text.isNullOrBlank()) View.GONE else View.VISIBLE
        val answer = ended != null && state.startsWith("ended")
        Look.type(line, if (answer) Type.answer(line.length()) else Type.text18, color = if (answer) Look.ink else Look.soft)
        // Past about three lines, centred words are hard to read.
        listOf(title, line).forEach { it.gravity = if (line.length() > LONG) Gravity.START else Gravity.CENTER }
        // Set once, never hidden and shown again, which would drop TalkBack's focus from stop on every step of a run.
        listOf(open, step, need, fix, later, stop).forEach { v -> (if (v in visible) View.VISIBLE else View.GONE).let { if (v.visibility != it) v.visibility = it } }
        // Hidden, never gone, so Mitten doesn't jump when a state takes the mic away.
        controls.visibility = if (talk) View.VISIBLE else View.INVISIBLE
        val problem = Checks.problems(c).firstOrNull()
        dot.visibility = if (problem == null) View.GONE else View.VISIBLE
        menu.contentDescription = if (problem == null) "menu" else "menu, ${problem.tag}"
        if (!hidden && shown.isNotEmpty() && state != shown && android.animation.ValueAnimator.areAnimatorsEnabled()) {
            words.animate().cancel()
            words.alpha = 0f
            words.animate().alpha(1f).setStartDelay(0).setDuration(Motion.base).setInterpolator(Motion.ease())
        }
        shown = state
    }


    // Under the sheet only the sky shows: a second Mitten, or a panel taller than a short sheet, would peek out behind it.
    fun covered(on: Boolean) {
        if (on == hidden) return
        hidden = on
        listOf(eye, panel, menu).forEach {
            it.animate().cancel()
            it.translationY = 0f
            it.animate().alpha(if (on) 0f else 1f).setStartDelay(0).setDuration(if (on) Motion.fast else Motion.base).setInterpolator(Motion.ease())
        }
    }

    private fun pending(who: People) {
        if (who.pending.isEmpty()) return
        val said = "pending with ${who.names(who.pending)}."
        open.text = "$said\u00a0›"
        open.contentDescription = said
        visible += open
    }

    private fun offer(label: String, go: () -> Unit) {
        fix.relabel(label)
        fixGo = go
        visible += fix
    }

    private fun people() {
        val one = People(Clients.real(c)).pending.singleOrNull() ?: return app.push(MittenActivity.Page.PEOPLE)
        app.push(MittenActivity.Page.CLIENT, one.id, under = MittenActivity.Page.PEOPLE)
    }

    private fun listen() = c.startActivity(AskActivity.open(c, AskActivity.OPEN_LISTEN))

    private fun type() = c.startActivity(AskActivity.open(c, AskActivity.OPEN_TYPE))

    private fun look() = c.startActivity(AskActivity.look(c))

    // Mid-run it opens the sheet, where stop is, rather than pressing stop: a tap on Mitten is too easy to make by accident.
    private fun tapped() = when {
        controls.visibility == View.VISIBLE -> listen()
        need in visible -> look()
        fix in visible -> fixGo?.invoke() ?: Unit
        Agent.running -> c.startActivity(AskActivity.open(c, AskActivity.OPEN_TYPE))
        else -> Unit
    }

    private fun deleted(e: RunEntry) = RunLog.deleted(e, Prefs.deleted(c), Rules.load(c).map { it.task })

    private companion object {
        const val MITTEN = Space.s128
        const val LONG = 100
        // Long enough to glance back at an answer; longer, and home looks stale.
        const val DONE_MS = 5 * 60_000L
    }
}

// Five small stars on the night sky, kept clear of the menu button and Mitten.
private class Stars(ctx: android.content.Context) : View(ctx) {
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Look.moon }
    private val at = listOf(0.12f to 0.30f, 0.36f to 0.10f, 0.62f to 0.07f, 0.52f to 0.26f, 0.90f to 0.40f)
    private val sizes = listOf(1.2f, 1.6f, 1.1f, 1.4f, 1.0f)

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(c: android.graphics.Canvas) {
        val d = resources.displayMetrics.density
        at.forEachIndexed { i, (x, y) ->
            paint.alpha = if (i % 2 == 0) 230 else 150
            c.drawCircle(x * width, y * height, sizes[i] * d, paint)
        }
    }
}
