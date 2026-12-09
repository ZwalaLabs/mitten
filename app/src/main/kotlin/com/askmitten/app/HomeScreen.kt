package com.askmitten.app

import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import java.time.LocalTime

class HomeScreen(app: MittenActivity) : Screen(app) {
    private val c = app

    private var night = Look.night()
    private val sky = View(c)
    private val stars = Stars(c)
    private val glow = View(c)
    private val brand = c.text(Type.text16, "mitten", Look.face, Weight.strong)
    private val greeting = c.text(Type.text30, "", Look.face, Weight.strong).apply { heading() }
    private val status = c.text(Type.text16, "", Look.face).apply {
        alpha = 0.72f
        maxWidth = c.dp(Space.s192)
        // Three lines, so at a large font size the status wraps instead of cutting off.
        maxLines = 3
        ellipsize = android.text.TextUtils.TruncateAt.END
    }
    private val hello = c.column {
        addView(greeting)
        addView(status, lp(WRAP_CONTENT, WRAP_CONTENT) { topMargin = c.dp(Space.s8) })
    }
    private val eye = PebbleView(c)

    private val needTitle = c.text(Type.text16, "", Look.ink, Weight.strong).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }
    private val needLine = c.ellipsized(Type.text14, Look.ember)
    private val need = c.row {
        setPadding(c.dp(Space.s16), c.dp(Space.s16), c.dp(Space.s16), c.dp(Space.s16))
        addView(c.column {
            addView(needTitle)
            addView(needLine)
        }, lp(0, WRAP_CONTENT, 1f) { marginEnd = c.dp(Space.s12) })
        val bleed = -c.dp((Size.touch - Size.buttonSmall) / 2f)
        addView(c.button("look", Btn.PRIMARY, small = true) { c.startActivity(AskActivity.look(c)) }, lp(WRAP_CONTENT, WRAP_CONTENT) { topMargin = bleed; bottomMargin = bleed })
    }

    private val wideTask = c.text(Type.text18, "", Look.ink, Weight.strong).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }
    private val wideLine = c.ellipsized(Type.text14, Look.soft)
    private val wideTime = c.text(Type.text48, "", Look.ink, Weight.strong).apply { fontFeatureSettings = "tnum" }
    private val wideHalf = c.text(Type.text14, "", Look.soft, Weight.strong)
    private val wideApp = ImageView(c).apply {
        background = c.box(Look.well, Radius.row)
        clipToOutline = true
        scaleType = ImageView.ScaleType.CENTER_CROP
    }
    private val wide = c.row {
        gravity = Gravity.NO_GRAVITY
        background = c.box(Look.card, Radius.card)
        setPadding(c.dp(Space.s16), c.dp(Space.s16), c.dp(Space.s16), c.dp(Space.s16))
        minimumHeight = c.dp(Space.s128)
        addView(c.column {
            addView(label(R.drawable.ic_repeat, "on my own", Look.soft))
            addView(c.space(), lp(MATCH_PARENT, 0, 1f))
            addView(wideTask, lp { topMargin = c.dp(Space.s8) })
            addView(wideLine)
        }, lp(0, MATCH_PARENT, 1f) { marginEnd = c.dp(Space.s12) })
        addView(c.column {
            gravity = Gravity.END or Gravity.BOTTOM
            addView(wideApp, lp(c.dp(Space.s48), c.dp(Space.s48)))
            addView(wideTime, lp(WRAP_CONTENT, WRAP_CONTENT))
            addView(wideHalf, lp(WRAP_CONTENT, WRAP_CONTENT) { topMargin = c.dp(Space.s4) })
        }, lp(WRAP_CONTENT, MATCH_PARENT))
        setOnClickListener { app.push(MittenActivity.Page.SAVED_TASKS) }
        pressable()
    }

    // Shown only for a problem that breaks tasks; an optional step left off is listed quietly in Settings instead.
    // The tile's own description names the problem, so TalkBack doesn't stop on the dot as well.
    private val settingsDot = View(c).apply {
        background = c.box(Look.ember, Radius.r8)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val settingsLabel = c.row {
        addView(label(R.drawable.ic_gear, "settings", Look.soft))
        addView(settingsDot, lp(c.dp(Space.s8), c.dp(Space.s8)) { marginStart = c.dp(Space.s8) })
    }
    private val settingsValue = c.text(Type.text30, "", Look.ink, Weight.strong)
    private val settingsLine = c.ellipsized(Type.text14, Look.soft)
    private val settings = tile(settingsLabel, settingsValue, null, settingsLine).apply {
        setOnClickListener { app.push(MittenActivity.Page.SETTINGS) }
        pressable()
    }

    private val skillsValue = c.text(Type.text30, "", Look.ink, Weight.strong)
    private val skillsLine = c.ellipsized(Type.text14, Look.soft)
    private val skills = tile(label(R.drawable.ic_spark, "skills", Look.soft), skillsValue, null, skillsLine).apply {
        setOnClickListener { app.push(MittenActivity.Page.SKILLS) }
        pressable()
    }

    private val activityValue = c.text(Type.text30, "0", Look.ink, Weight.strong)
    private val activityLine = c.ellipsized(Type.text14, Look.soft).apply { text = "nothing yet" }
    private val memoryValue = c.text(Type.text30, "0", Look.ink, Weight.strong)
    private val memoryUnit = c.text(Type.text16, "things", Look.soft, Weight.strong)
    private val memoryLine = c.ellipsized(Type.text14, Look.soft).apply { text = "i'll ask before i save" }
    private val memory = tile(label(R.drawable.ic_heart, "memory", Look.soft), memoryValue, memoryUnit, memoryLine).apply {
        setOnClickListener { app.push(MittenActivity.Page.MEMORY) }
        pressable()
    }

    private val activity = tile(label(R.drawable.ic_list, "activity", Look.soft), activityValue, c.text(Type.text16, "today", Look.soft, Weight.strong), activityLine).apply {
        setOnClickListener { app.push(MittenActivity.Page.ACTIVITY) }
        pressable()
    }

    private val tiles = c.column {
        addView(wide, lp { bottomMargin = c.dp(Space.s12) })
        addView(pair(
            activity,
            skills,
        ), lp { bottomMargin = c.dp(Space.s12) })
        addView(pair(memory, settings))
    }

    private val list = c.column {
        addView(need, lp { bottomMargin = c.dp(Space.s12) })
        addView(tiles)
    }
    private val scroll = ScrollView(c).apply {
        isVerticalScrollBarEnabled = false
        clipToPadding = false
        addView(list)
    }
    private val paper = FrameLayout(c).apply {
        background = topRounded(Look.paper, c.dp(Radius.sheet).toFloat())
        clipTop(c.dp(Radius.sheet).toFloat())
        addView(scroll)
    }
    private val fade = View(c).apply {
        val clear = Look.paper and 0x00FFFFFF
        background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(clear, Look.paper, Look.paper)).apply {
            if (Build.VERSION.SDK_INT >= 29) setColors(intArrayOf(clear, Look.paper, Look.paper), floatArrayOf(0f, 0.55f, 1f))
        }
    }
    private val dock = c.row {
        background = c.box(Look.card, Radius.pill(Size.dock))
        lift(Shadow.THREE)
        val gap = (Size.dock - Size.touch) / 2f
        setPadding(c.dp(Space.s24), 0, c.dp(gap), 0)
        addView(c.text(Type.text16, "ask mitten…", Look.soft), lp(0, WRAP_CONTENT, 1f))
        addView(FrameLayout(c).apply {
            background = c.box(Look.accent, Radius.pill(Size.touch))
            addView(c.glyph(R.drawable.ic_mic, Look.face), FrameLayout.LayoutParams(c.dp(Size.icon), c.dp(Size.icon), Gravity.CENTER))
            contentDescription = "talk to mitten"
            setOnClickListener { c.startActivity(AskActivity.open(c, AskActivity.OPEN_LISTEN)) }
            pressable()
        }, lp(c.dp(Size.touch), c.dp(Size.touch)))
        contentDescription = "ask mitten"
        setOnClickListener { c.startActivity(AskActivity.open(c, AskActivity.OPEN_TYPE)) }
    }

    override val view: View = FrameLayout(c).apply {
        setBackgroundColor(Look.paper)
        addView(sky)
        addView(stars)
        addView(glow)
        addView(brand)
        addView(hello)
        addView(eye)
        addView(paper)
        addView(fade)
        addView(dock)
    }

    init {
        inset(0, 0)
        if (!app.greeted) {
            app.greeted = true
            arrive()
        }
    }

    private fun label(icon: Int, text: String, color: Int) = c.row {
        addView(c.glyph(icon, color), lp(c.dp(Size.iconSmall), c.dp(Size.iconSmall)) { marginEnd = c.dp(Space.s8) })
        addView(c.text(Type.text14, text, color, Weight.strong))
    }

    private fun tile(labelRow: View, value: TextView, unit: TextView?, line: TextView) = c.column {
        background = c.box(Look.card, Radius.card)
        setPadding(c.dp(Space.s16), c.dp(Space.s16), c.dp(Space.s16), c.dp(Space.s16))
        addView(labelRow)
        addView(c.row {
            gravity = Gravity.TOP
            addView(value)
            unit?.let { addView(it, lp(WRAP_CONTENT, WRAP_CONTENT) { marginStart = c.dp(Space.s8) }) }
        }, lp { topMargin = c.dp(Space.s12) })
        addView(line.apply { maxLines = 2 }, lp { topMargin = c.dp(Space.s4) })
    }

    private fun quietTile(icon: Int, name: String, value: String, unit: String?, line: String) = tile(
        label(icon, name, Look.soft),
        c.text(Type.text30, value, Look.ink, Weight.strong),
        unit?.let { c.text(Type.text16, it, Look.soft, Weight.strong) },
        c.ellipsized(Type.text14, Look.soft).apply { text = line },
    )

    private fun pair(a: View, b: View) = c.row {
        gravity = Gravity.NO_GRAVITY
        addView(a, lp(0, MATCH_PARENT, 1f) { marginEnd = c.dp(Space.s12) })
        addView(b, lp(0, MATCH_PARENT, 1f))
    }

    private fun place(v: View, w: Int, h: Int, top: Int, start: Int? = null, end: Int? = null, gravity: Int = Gravity.TOP or Gravity.START) {
        v.layoutParams = FrameLayout.LayoutParams(w, h, gravity).apply {
            topMargin = top
            start?.let { leftMargin = it }
            end?.let { rightMargin = it }
        }
    }

    override fun inset(top: Int, bottom: Int) {
        // Mitten sits behind the paper's edge, which hides his lowest 24 dp; the glow is centred on him.
        val mitten = c.dp(Space.s128)
        val mittenTop = top + c.dp(Space.s96)
        val edge = mittenTop + mitten - c.dp(Space.s24)
        val glowSize = c.dp(Space.s256)
        place(sky, MATCH_PARENT, edge + c.dp(Space.s48), 0)
        place(stars, MATCH_PARENT, edge, 0)
        place(glow, glowSize, glowSize, mittenTop + (mitten - glowSize) / 2, end = c.dp(Space.s24) + (mitten - glowSize) / 2, gravity = Gravity.TOP or Gravity.END)
        place(brand, WRAP_CONTENT, WRAP_CONTENT, top + c.dp(Space.s16), start = c.dp(Space.s16))
        place(hello, MATCH_PARENT, WRAP_CONTENT, top + c.dp(Space.s64), start = c.dp(Space.s16), end = c.dp(Space.s16))
        place(eye, mitten, mitten, mittenTop, end = c.dp(Space.s24), gravity = Gravity.TOP or Gravity.END)
        place(paper, MATCH_PARENT, MATCH_PARENT, edge)
        fade.layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, c.dp(Space.s128) + bottom, Gravity.BOTTOM)
        dock.layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, c.dp(Size.dock), Gravity.BOTTOM).apply {
            leftMargin = c.dp(Space.s16)
            rightMargin = c.dp(Space.s16)
            bottomMargin = c.dp(Space.s24) + bottom
        }
        list.setPadding(c.dp(Space.s16), c.dp(Space.s24), c.dp(Space.s16), c.dp(Size.dock + Space.s24 + Space.s24) + bottom)
    }

    private fun arrive() {
        if (!android.animation.ValueAnimator.areAnimatorsEnabled()) return
        eye.translationY = c.dp(Motion.rise).toFloat()
        eye.animate().translationY(0f).setDuration(Motion.spring).setInterpolator(Motion.spring())
        hello.alpha = 0f
        hello.animate().alpha(1f).setStartDelay(Motion.stagger).setDuration(Motion.base).setInterpolator(Motion.ease())
        list.alpha = 0f
        list.animate().alpha(1f).setStartDelay(2 * Motion.stagger).setDuration(Motion.base).setInterpolator(Motion.ease())
    }

    override val lightTop get() = !night

    // Night sky in the dark theme, or from 20:00 to 04:59 in either; the words on it go light with it.
    private fun paintSky(n: Boolean) {
        night = n
        val stops = if (n) Look.skyNight else Look.skyDay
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
        val words = if (n) Look.moon else Look.face
        listOf(brand, greeting, status).forEach { it.setTextColor(words) }
        eye.orbit = if (n) Look.moon else null
        app.bars(this)
    }

    override fun refresh() {
        Look.night().let { if (it != night || sky.background == null) paintSky(it) }
        // An old answer is fine here; Settings probes afresh whenever it opens.
        Engine.refresh(c, 10 * 60_000L)
        val question = Agent.waiting
        val proposal = if (!Agent.running) Agent.proposal() else null
        val off = Checks.firstOff(c)
        val runs = Runs.list(c)
        val last = runs.filter { it.end != null && it.outcome != RunOutcome.MISSED }.maxByOrNull { it.end ?: 0 }
        val ended = last?.takeIf { it.result != RunLog.LOST && System.currentTimeMillis() - (it.end ?: 0) < 30 * 60_000L && !deleted(it) }
        when {
            off != null -> {
                eye.mood = PebbleView.Mood.ASKING
                greeting.text = "i need a hand."
                status.text = off.short
                need.visibility = View.GONE
            }
            question || proposal != null -> {
                eye.mood = PebbleView.Mood.ASKING
                greeting.text = "i need you."
                status.text = "something is waiting for your ok."
                needTitle.text = if (question) Agent.question else proposal?.second?.substringBefore("\n\n")
                needLine.text = "waiting for your ok"
                needLine.setTextColor(Look.ember)
                need.background = c.box(Look.peach, Radius.card)
                need.visibility = View.VISIBLE
            }
            Agent.running -> {
                eye.mood = PebbleView.Mood.WORKING
                greeting.text = "on it."
                status.text = "“${Agent.task}”"
                needTitle.text = Agent.step.ifBlank { "getting started" }
                needLine.text = "working on it now"
                needLine.setTextColor(Look.soft)
                need.background = c.box(Look.card, Radius.card)
                need.visibility = View.VISIBLE
            }
            ended != null -> {
                val ok = ended.outcome == RunOutcome.DONE
                eye.mood = if (ok) PebbleView.Mood.HAPPY else if (ended.outcome == RunOutcome.DIDNT_FINISH) PebbleView.Mood.SORRY else PebbleView.Mood.IDLE
                greeting.text = if (ended.outcome == RunOutcome.DIDNT_FINISH) "i couldn't do it." else timeGreeting()
                status.text = if (ended.outcome == RunOutcome.STOPPED) "you stopped me." else RunLog.firstSentence(ended.result, 60)
                need.visibility = View.GONE
            }
            else -> {
                eye.mood = PebbleView.Mood.IDLE
                greeting.text = timeGreeting()
                status.text = quiet()
                need.visibility = View.GONE
            }
        }
        savedTasksTile()
        skillsTile()
        settingsTile()
        activityTile(runs, last, question || proposal != null)
        memoryTile()
    }

    private fun memoryTile() {
        val n = Memory.load(c).size
        memoryValue.text = n.toString()
        memoryUnit.text = if (n == 1) "thing" else "things"
        memoryLine.text = if (n == 0) "i'll ask before i save" else "all approved by you"
        memory.contentDescription = "memory, $n ${memoryUnit.text}, ${memoryLine.text}"
    }

    private fun deleted(e: RunEntry) = RunLog.deleted(e, Prefs.deleted(c), Rules.load(c).map { it.task })

    private fun activityTile(runs: List<RunEntry>, last: RunEntry?, waiting: Boolean) {
        val today = java.time.LocalDate.now()
        val n = runs.count { it.end != null && RunRows.date(it.start) == today }
        activityValue.text = n.toString()
        activityLine.text = when {
            waiting -> "1 waiting for you"
            last != null -> "last: " + last.task.lowercase()
            else -> "nothing yet"
        }
        activityLine.setTextColor(if (waiting) Look.ember else Look.soft)
        activity.contentDescription = "activity, $n today, ${activityLine.text}"
    }

    private fun skillsTile() {
        val added = Skills.added(c).size
        val more = Skills.offered(c).size
        skillsValue.text = (1 + added).toString()
        skillsLine.text = when {
            more > 0 -> "$more more for your apps"
            added > 0 -> "all added"
            else -> "android basics"
        }
    }

    private fun timeGreeting() = when (LocalTime.now().hour) {
        in 5..11 -> "good morning."
        in 12..16 -> "good afternoon."
        in 17..21 -> "good evening."
        else -> "still up?"
    }

    private fun quiet(): String {
        val total = Schedules.load(c).size + Rules.load(c).size
        val on = SavedTasks.on(c)
        return when {
            total == 0 && Checks.one(c, Checks.Id.POWER)?.state == Checks.State.ON -> "all quiet. hold the power button and ask."
            total == 0 -> "all quiet. tap the bar below and ask."
            on == 0 -> "all quiet. everything i do on my own is paused."
            on == 1 -> "all quiet. 1 thing to do on my own."
            else -> "all quiet. $on things to do on my own."
        }
    }

    private fun savedTasksTile() {
        val next = Schedules.soonest(c)
        val rule = Rules.load(c).firstOrNull { !it.paused }
        wideApp.visibility = View.GONE
        wideTime.visibility = View.GONE
        wideHalf.visibility = View.GONE
        when {
            next != null -> {
                val (s, at) = next
                val (time, half) = Wording.clock(c, at.toLocalTime())
                wideTask.text = s.task
                wideTime.text = time
                wideHalf.text = half
                wideTime.visibility = View.VISIBLE
                wideHalf.visibility = if (half.isEmpty()) View.GONE else View.VISIBLE
                val lead = if (Agent.scheduled()) "running now" else "next, " + Wording.day(at.toLocalDate())
                wideLine.text = "$lead · ${Wording.label(s)}"
            }
            rule != null -> {
                wideTask.text = rule.task
                wideLine.text = "runs when it hears from ${Wording.appName(rule)}"
                runCatching { c.packageManager.getApplicationIcon(rule.pkg) }.getOrNull()?.let {
                    wideApp.setImageDrawable(it)
                    wideApp.visibility = View.VISIBLE
                }
            }
            else -> {
                wideTask.text = "nothing to do on my own yet"
                wideLine.text = "tell me what, and when."
            }
        }
    }

    private fun settingsTile() {
        val problem = Checks.problems(c).firstOrNull()
        settingsDot.visibility = if (problem == null) View.GONE else View.VISIBLE
        settingsValue.text = if (problem == null) "all set" else "needs you"
        settingsLine.text = problem?.tag ?: "nothing to fix"
        settingsLine.setTextColor(if (problem == null) Look.soft else Look.ember)
        settings.contentDescription = "settings, " + (problem?.tag ?: "all set")
    }
}

// Five small stars on the night sky, kept clear of the wordmark, the greeting and Mitten.
private class Stars(ctx: android.content.Context) : View(ctx) {
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Look.moon }
    private val at = listOf(0.36f to 0.10f, 0.62f to 0.07f, 0.86f to 0.15f, 0.52f to 0.26f, 0.93f to 0.40f)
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
