package com.askmitten.app

import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.time.LocalTime

class HomeScreen(app: MittenActivity) : Screen(app) {
    private val c = app

    private var night = Look.night()
    private val sky = View(c)
    private val stars = Stars(c)
    private val glow = View(c)
    private val brand = c.text(Look.Type.BODY, "mitten", Look.face, 800).apply { letterSpacing = -0.01f }
    private val greeting = c.text(Look.Type.PAGE, "", Look.face).apply { heading() }
    private val status = c.text(Look.Type.BODY, "", Look.face, 500).apply {
        alpha = 0.72f
        maxWidth = c.dp(176f)
        maxLines = 2
        ellipsize = android.text.TextUtils.TruncateAt.END
    }
    private val hello = c.column {
        addView(greeting)
        addView(status, lp(WRAP_CONTENT, WRAP_CONTENT) { topMargin = c.dp(8f) })
    }
    private val eye = PebbleView(c)

    private val needTitle = c.text(Look.Type.LABEL, "", Look.ink, 700).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }
    private val needLine = c.ellipsized(Look.Type.CAPTION, Look.ember)
    private val need = c.row {
        setPadding(c.dp(18f), c.dp(14f), c.dp(14f), c.dp(14f))
        addView(c.column {
            addView(needTitle)
            addView(needLine)
        }, lp(0, WRAP_CONTENT, 1f) { marginEnd = c.dp(12f) })
        addView(c.button("look", Btn.PRIMARY, small = true) { c.startActivity(AskActivity.look(c)) }, lp(WRAP_CONTENT, WRAP_CONTENT) { topMargin = -c.dp(6f); bottomMargin = -c.dp(6f) })
    }

    private val wideTask = c.text(Look.Type.LEAD, "", Look.ink, 600).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }
    private val wideLine = c.ellipsized(Look.Type.CAPTION, Look.soft)
    private val wideTime = c.text(Look.Type.DISPLAY).apply { fontFeatureSettings = "tnum" }
    private val wideHalf = c.text(Look.Type.CAPTION, "", Look.soft, 600)
    private val wideApp = ImageView(c).apply {
        background = c.box(Look.well, 13f)
        clipToOutline = true
        scaleType = ImageView.ScaleType.CENTER_CROP
    }
    private val wide = c.row {
        gravity = Gravity.NO_GRAVITY
        background = c.box(Look.card, 24f)
        setPadding(c.dp(16f), c.dp(16f), c.dp(16f), c.dp(16f))
        minimumHeight = c.dp(128f)
        addView(c.column {
            addView(label(R.drawable.ic_repeat, "routines", Look.soft))
            addView(c.space(), lp(MATCH_PARENT, 0, 1f))
            addView(wideTask, lp { topMargin = c.dp(8f) })
            addView(wideLine)
        }, lp(0, MATCH_PARENT, 1f) { marginEnd = c.dp(12f) })
        addView(c.column {
            gravity = Gravity.END or Gravity.BOTTOM
            addView(wideApp, lp(c.dp(40f), c.dp(40f)))
            addView(wideTime, lp(WRAP_CONTENT, WRAP_CONTENT))
            addView(wideHalf, lp(WRAP_CONTENT, WRAP_CONTENT) { topMargin = c.dp(2f) })
        }, lp(WRAP_CONTENT, MATCH_PARENT))
        setOnClickListener { app.push(MittenActivity.Page.ROUTINES) }
        pressable()
    }

    private val settingsLabel = c.row()
    private val settingsValue = c.text(Look.Type.QUOTE)
    private val settingsLine = c.ellipsized(Look.Type.CAPTION, Look.soft)
    private val settings = tile(settingsLabel, settingsValue, null, settingsLine).apply {
        setOnClickListener { app.push(MittenActivity.Page.SETTINGS) }
        pressable()
    }

    private val skillsValue = c.text(Look.Type.QUOTE)
    private val skillsLine = c.ellipsized(Look.Type.CAPTION, Look.soft)
    private val skills = tile(label(R.drawable.ic_spark, "skills", Look.soft), skillsValue, null, skillsLine).apply {
        setOnClickListener { app.push(MittenActivity.Page.SKILLS) }
        pressable()
    }

    private val activityValue = c.text(Look.Type.QUOTE, "0")
    private val activityLine = c.ellipsized(Look.Type.CAPTION, Look.soft).apply { text = "nothing yet" }
    private val memoryValue = c.text(Look.Type.QUOTE, "0")
    private val memoryUnit = c.text(Look.Type.BODY, "things", Look.soft, 600)
    private val memoryLine = c.ellipsized(Look.Type.CAPTION, Look.soft).apply { text = "i'll ask before i save" }
    private val memory = tile(label(R.drawable.ic_heart, "memory", Look.soft), memoryValue, memoryUnit, memoryLine).apply {
        setOnClickListener { app.push(MittenActivity.Page.MEMORY) }
        pressable()
    }

    private val activity = tile(label(R.drawable.ic_list, "activity", Look.soft), activityValue, c.text(Look.Type.BODY, "today", Look.soft, 600), activityLine).apply {
        setOnClickListener { app.push(MittenActivity.Page.ACTIVITY) }
        pressable()
    }

    private val tiles = c.column {
        addView(wide, lp { bottomMargin = c.dp(12f) })
        addView(pair(
            activity,
            skills,
        ), lp { bottomMargin = c.dp(12f) })
        addView(pair(memory, settings))
    }

    private val list = c.column {
        addView(need, lp { bottomMargin = c.dp(12f) })
        addView(tiles)
    }
    private val scroll = ScrollView(c).apply {
        isVerticalScrollBarEnabled = false
        clipToPadding = false
        addView(list)
    }
    private val paper = FrameLayout(c).apply {
        background = topRounded(Look.paper, c.dp(28f).toFloat())
        clipTop(c.dp(28f).toFloat())
        addView(scroll)
    }
    private val fade = View(c).apply {
        val clear = Look.paper and 0x00FFFFFF
        background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(clear, Look.paper, Look.paper)).apply {
            if (Build.VERSION.SDK_INT >= 29) setColors(intArrayOf(clear, Look.paper, Look.paper), floatArrayOf(0f, 0.55f, 1f))
        }
    }
    private val dock = c.row {
        background = c.box(Look.card, 30f)
        elevation = c.dp(6f).toFloat()
        if (Build.VERSION.SDK_INT >= 28) {
            // A shadow stays dark in the dark theme; ink there is light and would glow.
            outlineSpotShadowColor = Look.face
            outlineAmbientShadowColor = Look.face
        }
        setPadding(c.dp(22f), 0, c.dp(6f), 0)
        addView(c.text(Look.Type.LABEL, "ask mitten…", Look.soft, 400), lp(0, WRAP_CONTENT, 1f))
        addView(FrameLayout(c).apply {
            background = c.box(Look.accent, 24f)
            addView(c.glyph(R.drawable.ic_mic, Look.face), FrameLayout.LayoutParams(c.dp(24f), c.dp(24f), Gravity.CENTER))
            contentDescription = "talk to mitten"
            setOnClickListener { c.startActivity(AskActivity.open(c, AskActivity.OPEN_LISTEN)) }
            pressable()
        }, lp(c.dp(48f), c.dp(48f)))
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
        addView(c.glyph(icon, color), lp(c.dp(16f), c.dp(16f)) { marginEnd = c.dp(6f) })
        addView(c.text(Look.Type.CAPTION, text, color, 600))
    }

    private fun setLabel(row: LinearLayout, icon: Int, text: String, color: Int) {
        row.removeAllViews()
        row.addView(c.glyph(icon, color), lp(c.dp(16f), c.dp(16f)) { marginEnd = c.dp(6f) })
        row.addView(c.text(Look.Type.CAPTION, text, color, 600))
    }

    private fun tile(labelRow: View, value: TextView, unit: TextView?, line: TextView) = c.column {
        background = c.box(Look.card, 24f)
        setPadding(c.dp(16f), c.dp(16f), c.dp(16f), c.dp(16f))
        minimumHeight = c.dp(108f)
        addView(labelRow)
        addView(c.space(), lp(MATCH_PARENT, 0, 1f))
        addView(c.row {
            gravity = Gravity.TOP
            addView(value)
            unit?.let { addView(it, lp(WRAP_CONTENT, WRAP_CONTENT) { marginStart = c.dp(6f) }) }
        }, lp { topMargin = c.dp(8f) })
        addView(line)
    }

    private fun quietTile(icon: Int, name: String, value: String, unit: String?, line: String) = tile(
        label(icon, name, Look.soft),
        c.text(Look.Type.QUOTE, value),
        unit?.let { c.text(Look.Type.BODY, it, Look.soft, 600) },
        c.ellipsized(Look.Type.CAPTION, Look.soft).apply { text = line },
    )

    private fun pair(a: View, b: View) = c.row {
        gravity = Gravity.NO_GRAVITY
        addView(a, lp(0, MATCH_PARENT, 1f) { marginEnd = c.dp(6f) })
        addView(b, lp(0, MATCH_PARENT, 1f) { marginStart = c.dp(6f) })
    }

    private fun place(v: View, w: Int, h: Int, top: Int, start: Int? = null, end: Int? = null, gravity: Int = Gravity.TOP or Gravity.START) {
        v.layoutParams = FrameLayout.LayoutParams(w, h, gravity).apply {
            topMargin = top
            start?.let { leftMargin = it }
            end?.let { rightMargin = it }
        }
    }

    override fun inset(top: Int, bottom: Int) {
        val off = maxOf(0, top - c.dp(28f))
        place(sky, MATCH_PARENT, c.dp(276f) + off, 0)
        place(stars, MATCH_PARENT, c.dp(232f) + off, 0)
        place(glow, c.dp(280f), c.dp(280f), c.dp(72f) + off, end = -c.dp(52f), gravity = Gravity.TOP or Gravity.END)
        place(brand, WRAP_CONTENT, WRAP_CONTENT, c.dp(44f) + off, start = c.dp(20f))
        place(hello, MATCH_PARENT, WRAP_CONTENT, c.dp(90f) + off, start = c.dp(20f), end = c.dp(20f))
        place(eye, c.dp(132f), c.dp(132f), c.dp(126f) + off, end = c.dp(22f), gravity = Gravity.TOP or Gravity.END)
        place(paper, MATCH_PARENT, MATCH_PARENT, c.dp(232f) + off)
        fade.layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, c.dp(120f) + bottom, Gravity.BOTTOM)
        dock.layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, c.dp(60f), Gravity.BOTTOM).apply {
            leftMargin = c.dp(16f)
            rightMargin = c.dp(16f)
            bottomMargin = c.dp(26f) + bottom
        }
        list.setPadding(c.dp(16f), c.dp(20f), c.dp(16f), c.dp(60f + 26f + 24f) + bottom)
    }

    private fun arrive() {
        if (!android.animation.ValueAnimator.areAnimatorsEnabled()) return
        eye.translationY = c.dp(24f).toFloat()
        eye.animate().translationY(0f).setDuration(Look.POP).setInterpolator(Look.pop())
        hello.alpha = 0f
        hello.animate().alpha(1f).setStartDelay(60).setDuration(Look.MOVE).setInterpolator(Look.move())
        list.alpha = 0f
        list.animate().alpha(1f).setStartDelay(120).setDuration(Look.MOVE).setInterpolator(Look.move())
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
            gradientRadius = c.dp(140f).toFloat()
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
                need.background = c.box(Look.peach, 24f)
                need.visibility = View.VISIBLE
            }
            Agent.running -> {
                eye.mood = PebbleView.Mood.WORKING
                greeting.text = "on it."
                status.text = "“${Agent.task}”"
                needTitle.text = Agent.step.ifBlank { "getting started" }
                needLine.text = "working on it now"
                needLine.setTextColor(Look.soft)
                need.background = c.box(Look.card, 24f)
                need.visibility = View.VISIBLE
            }
            ended != null -> {
                val ok = ended.outcome == RunOutcome.DONE
                eye.mood = if (ok) PebbleView.Mood.HAPPY else PebbleView.Mood.IDLE
                greeting.text = if (ended.outcome == RunOutcome.DIDNT_FINISH) "that didn't finish." else timeGreeting()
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
        routinesTile()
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

    private fun deleted(e: RunEntry) = RunLog.deleted(e, Prefs.deleted(c), Triggers.load(c).map { it.task })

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
        val total = Schedules.load(c).size + Triggers.load(c).size
        val on = Routines.on(c)
        return when {
            total == 0 -> "all quiet. hold the power button and ask."
            on == 0 -> "all quiet. your routines are paused."
            on == 1 -> "all quiet. 1 routine is on."
            else -> "all quiet. $on routines are on."
        }
    }

    private fun routinesTile() {
        val on = Routines.on(c)
        val next = Routines.soonest(c)
        val rule = Triggers.load(c).firstOrNull { !it.paused }
        wideApp.visibility = View.GONE
        wideTime.visibility = View.GONE
        wideHalf.visibility = View.GONE
        when {
            next != null -> {
                val (s, at) = next
                val (time, half) = Routines.clock(c, at.toLocalTime())
                wideTask.text = s.task
                wideTime.text = time
                wideHalf.text = half
                wideTime.visibility = View.VISIBLE
                wideHalf.visibility = if (half.isEmpty()) View.GONE else View.VISIBLE
                val lead = if (Agent.scheduled()) "running now" else "next, " + Routines.day(at.toLocalDate())
                wideLine.text = "$lead · $on on repeat"
            }
            rule != null -> {
                wideTask.text = rule.task
                wideLine.text = "runs when it hears from ${Routines.appName(rule)}"
                runCatching { c.packageManager.getApplicationIcon(rule.pkg) }.getOrNull()?.let {
                    wideApp.setImageDrawable(it)
                    wideApp.visibility = View.VISIBLE
                }
            }
            else -> {
                wideTask.text = "nothing on repeat yet"
                wideLine.text = "tell me one and i'll remember it"
            }
        }
    }

    private fun settingsTile() {
        val fix = Checks.toFix(c)
        val ok = fix.isEmpty()
        val tone = if (ok) Look.soft else Look.ember
        setLabel(settingsLabel, if (ok) R.drawable.ic_gear else R.drawable.ic_alert, "settings", tone)
        settingsValue.text = if (ok) "all set" else "${fix.size} to fix"
        settingsLine.text = if (ok) "nothing to fix" else fix.first().tag
        settingsLine.setTextColor(tone)
        settings.background = c.box(if (ok) Look.card else Look.peach, 24f)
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
