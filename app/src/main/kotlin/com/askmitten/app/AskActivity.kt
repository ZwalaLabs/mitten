package com.askmitten.app

import android.Manifest
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityOptions
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.text.method.ScrollingMovementMethod
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.time.LocalTime

class AskActivity : Activity() {
    private enum class Trouble { SETUP, START, HEAR }

    private class Chip(val label: String, val icon: Int? = null, val go: () -> Unit)

    private lateinit var head: Head
    private lateinit var steps: Steps
    private lateinit var stopBtn: LinearLayout
    private lateinit var askCard: LinearLayout
    private lateinit var question: TextView
    private lateinit var questionScroll: ScrollView
    private lateinit var readHint: View
    private lateinit var sourceIcon: ImageView
    private lateinit var source: TextView
    private lateinit var slide: Slide
    private lateinit var deny: LinearLayout
    private lateinit var memoCard: LinearLayout
    private lateinit var memoText: TextView
    private lateinit var memoError: TextView
    private lateinit var memoButtons: LinearLayout
    private var memoFor = -1
    private var memoShown = 0L
    private var memoRunning = false
    private lateinit var result: TextView
    private lateinit var resultBox: FrameLayout
    private lateinit var chipRow: LinearLayout
    private lateinit var chips: View
    private lateinit var fix: LinearLayout
    private lateinit var field: EditText
    private lateinit var action: ImageButton
    private lateinit var inputRow: View
    private lateinit var home: View
    private lateinit var sheet: LinearLayout
    private lateinit var pane: FrameLayout
    private lateinit var block: LinearLayout
    private var shownState = ""
    private var swipeFrom = -1f

    private var recognizer: SpeechRecognizer? = null
    private var listening = false
    private var heard = ""
    private var oops = false
    private var showResult = false
    private var wasRunning = false
    // An intent that arrived while this sheet was about to be rebuilt for a new look; the rebuilt sheet handles it instead.
    private var replay = false
    private var pendingPrompt: String? = null
    private var askedNotify = false
    private var pendingListen = false
    private var approveShown = 0L
    private var stopShown = 0L
    private var stopFaded = 0L
    private var rendered = false
    private var approveFor = ""
    private var readAll = false
    private var assisted = false
    private var resumed = false
    private var trouble: Trouble? = null
    private var troubleLine = ""
    private var troubleFix: (() -> Unit)? = null
    private var troubleGone: () -> Boolean = { false }
    private var chipsWanted = false
    private var chipsFor = ""
    private var loud = false
    private var armed = ""
    private var roseAt = 0L

    private val closer = {
        runOnUiThread { finish() }
        MittenActivity.away()
    }

    private fun dp(v: Float) = Look.dp(this, v)

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        Look.override(base)?.let(::applyOverrideConfiguration)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Look.use(this)
        super.onCreate(savedInstanceState)
        window.setLayout(MATCH_PARENT, WRAP_CONTENT)
        window.setGravity(Gravity.BOTTOM)
        setFinishOnTouchOutside(true)
        setContentView(build())
        showResult = savedInstanceState?.getBoolean(STATE_RESULT) ?: (intent?.getBooleanExtra(EXTRA_RESULT, false) == true)
        wasRunning = savedInstanceState?.getBoolean(STATE_RUNNING) ?: Agent.running
        assisted = fromAssistant(intent)
        if (savedInstanceState == null && assisted && !Agent.running && fresh(intent) && Prefs.listenOnOpen(this)) autoListen()
        if (savedInstanceState == null) fromApp(intent)
        if (savedInstanceState == null) rose(intent)
        if (savedInstanceState?.getBoolean(STATE_REPLAY) == true) handle(intent, draw = false)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_RESULT, showResult)
        outState.putBoolean(STATE_RUNNING, wasRunning)
        outState.putBoolean(STATE_REPLAY, replay)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        // onResume rebuilds a sheet that outlived a look change; listening or filling the field here would be lost with it.
        if (Look.wanted(this) != Look.isDark(resources.configuration)) {
            replay = true
            return
        }
        handle(intent, draw = true)
    }

    // An assist hold replayed after a rebuild still has to be fresh (EXTRA_AT) to start listening.
    private fun handle(intent: Intent?, draw: Boolean) {
        recover()
        if (intent?.hasExtra(EXTRA_RESULT) == true) showResult = intent.getBooleanExtra(EXTRA_RESULT, false)
        // A sheet reused for an answer must not stay on an old "i couldn't start." that outranks it.
        if (intent?.getBooleanExtra(EXTRA_RESULT, false) == true) trouble = null
        rose(intent)
        assisted = fromAssistant(intent)
        if (assisted && !Agent.running && fresh(intent) && Prefs.listenOnOpen(this)) autoListen()
        fromApp(intent)
        if (draw) render()
    }

    override fun onResume() {
        super.onResume()
        // Agent holds the question, the proposal and the steps, so a rebuilt sheet shows them again with the slide freshly armed.
        if (Look.stale(this)) return recreate()
        resumed = true
        showing = true
        resumedAt = SystemClock.elapsedRealtime()
        Agent.onChange = { runOnUiThread { render() } }
        Agent.sheet = Agent.Sheet(userOpened = Agent.running, close = closer)
        if (!Agent.running) Endpoint.warm(this)
        recover()
        // A sheet opened with nothing to do yet still says first what stops any task from starting.
        if (trouble == null && !listening && !showResult && !Agent.running && !Agent.waiting && Agent.proposal() == null && Agent.memory() == null && Checks.blocking(this) != null) setupFailed()
        render()
    }

    // A sheet that rose by itself can land under a finger already on its way to something else, so for a moment
    // it ignores taps outside it, on the mic, the chips and home.
    private fun rose(i: Intent?) {
        if (i?.getBooleanExtra(EXTRA_ROSE, false) == true) roseAt = SystemClock.uptimeMillis()
    }

    private fun settling() = SystemClock.uptimeMillis() - roseAt < ROSE_GUARD_MS

    override fun onTouchEvent(event: MotionEvent): Boolean = settling() || super.onTouchEvent(event)

    // Back from Settings with the problem fixed, the sheet should not keep saying it is broken.
    private fun recover() {
        if (trouble != null && troubleGone()) trouble = null
    }

    override fun onPause() {
        super.onPause()
        Agent.onChange = null
        Agent.sheet = null
        resumed = false
        showing = false
        rendered = false
        stopMic()
    }

    override fun onStop() {
        super.onStop()
        if (assisted && !awake() && !Agent.running && !Agent.waiting && Agent.proposal() == null && Agent.memory() == null) finish()
    }

    override fun onDestroy() {
        stopMic()
        super.onDestroy()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun build(): View {
        head = Head(this)
        head.line.maxLines = 6

        steps = Steps(this)
        stopBtn = button("stop", Btn.LINE, R.drawable.ic_stop) {
            // Stop takes the mic's place when a spoken task starts, so a tap meant for the mic must not end the run.
            if (SystemClock.uptimeMillis() - stopShown >= 1500) { Agent.stop(this); render() }
        }

        question = text(Look.Type.QUESTION)
        // About six lines tall, so a long question scrolls inside its card and never pushes the slide or "no" off screen.
        questionScroll = object : ScrollView(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
                super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(question.lineHeight * 6, View.MeasureSpec.AT_MOST))
        }.apply {
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(28f))
            isScrollbarFadingEnabled = false
            defaultFocusHighlightEnabled = false
            addView(question)
            setOnScrollChangeListener { _, _, _, _, _ -> checkRead() }
        }
        question.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> checkRead() }
        readHint = row {
            addView(glyph(R.drawable.ic_chev, Look.ember).apply { rotation = 90f }, lp(dp(16f), dp(16f)) { marginEnd = dp(4f) })
            addView(text(Look.Type.CAPTION, "scroll to read it all", Look.ember, 600))
        }
        sourceIcon = glyph(R.drawable.ic_clock, Look.soft)
        source = text(Look.Type.CAPTION, "", Look.soft).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        askCard = column {
            background = box(Look.peach, 22f)
            setPadding(dp(18f), dp(16f), dp(18f), dp(16f))
            // A focused scroller would carry its own ring along as it scrolls, so the card wears it.
            setAddStatesFromChildren(true)
            ring(22f)
            addView(questionScroll)
            addView(readHint, lp { topMargin = dp(6f) })
            addView(row {
                addView(sourceIcon, lp(dp(16f), dp(16f)) { marginEnd = dp(6f) })
                addView(source, lp(0, WRAP_CONTENT, 1f))
            }, lp { topMargin = dp(8f) })
        }
        slide = Slide(this).apply { onYes = { decide(true) } }
        deny = button("no, don't", Btn.LINE) { decide(false) }
        memoText = text(Look.Type.QUESTION)
        memoCard = column {
            background = box(Look.card, 22f)
            setPadding(dp(18f), dp(16f), dp(18f), dp(16f))
            addView(memoText)
            memoError = text(Look.Type.CAPTION, "", Look.ember).apply { visibility = View.GONE }
            addView(memoError, lp { topMargin = dp(8f) })
        }
        memoButtons = row {
            addView(button("don't save", Btn.LINE) { keepMemo(false) }.apply { filterTouchesWhenObscured = true }, lp(0, WRAP_CONTENT, 1f) { marginEnd = dp(5f) })
            addView(button("save", Btn.PRIMARY) { keepMemo(true) }.apply { filterTouchesWhenObscured = true }, lp(0, WRAP_CONTENT, 1f) { marginStart = dp(5f) })
        }

        result = text(Look.Type.LEAD).apply {
            maxLines = 8
            // Focusable through its movement method, so keys can scroll a long answer.
            movementMethod = ScrollingMovementMethod()
            defaultFocusHighlightEnabled = false
        }
        // Wears the answer's focus ring, which would scroll with the text, a little clear of it.
        resultBox = FrameLayout(this).apply {
            setAddStatesFromChildren(true)
            setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
            ring(20f)
            addView(result)
        }

        chipRow = LinearLayout(this)
        chips = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isFocusable = false
            clipToPadding = false
            addView(chipRow)
        }
        fix = button("set me up", Btn.PRIMARY) { troubleFix?.invoke() }

        field = EditText(this).apply {
            hint = "ask me anything…"
            Look.type(this, Look.Type.LABEL, 400)
            setTextColor(Look.ink)
            setHintTextColor(Look.soft)
            background = null
            // The caret already shows focus here.
            defaultFocusHighlightEnabled = false
            imeOptions = EditorInfo.IME_ACTION_SEND
            inputType = EditorInfo.TYPE_CLASS_TEXT or EditorInfo.TYPE_TEXT_FLAG_CAP_SENTENCES or EditorInfo.TYPE_TEXT_FLAG_AUTO_CORRECT
            setPadding(dp(20f), 0, dp(8f), 0)
            setOnEditorActionListener { _, id, e ->
                val enter = id == EditorInfo.IME_ACTION_SEND || (e?.keyCode == KeyEvent.KEYCODE_ENTER && e.action == KeyEvent.ACTION_DOWN)
                enter.also { if (it) send(text.toString()) }
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                // Typing ends listening, or the recogniser's result would replace the typed words and send them.
                override fun afterTextChanged(s: Editable?) {
                    if (listening && !s.isNullOrEmpty()) {
                        stopMic()
                        head.eye.hear(-2f)
                        render()
                    } else renderAction()
                }
            })
        }
        action = ImageButton(this).apply {
            defaultFocusHighlightEnabled = false
            scaleType = ImageView.ScaleType.CENTER
            setOnClickListener {
                if (settling()) return@setOnClickListener
                val t = field.text.toString()
                when {
                    t.isNotBlank() -> send(t)
                    listening -> recognizer?.stopListening()
                    else -> listen()
                }
            }
        }
        val input = LinearLayout(this).apply {
            inputRow = this
            gravity = Gravity.CENTER_VERTICAL
            background = Look.pill(Look.well, dp(28f).toFloat())
            setPadding(0, dp(6f), dp(6f), dp(6f))
            clipToPadding = false
            addView(field, LinearLayout.LayoutParams(0, dp(44f), 1f))
            // A Tangerine ring on the Tangerine button would not show, so it circles the button with a gap, in the bar's padding.
            addView(FrameLayout(this@AskActivity).apply {
                setAddStatesFromChildren(true)
                ring(28f)
                addView(action, FrameLayout.LayoutParams(dp(44f), dp(44f), Gravity.CENTER))
            }, LinearLayout.LayoutParams(dp(56f), dp(56f)).apply { setMargins(0, -dp(6f), -dp(6f), -dp(6f)) })
        }

        val grabber = View(this).apply { background = Look.pill(Look.line, dp(2f).toFloat()) }
        val handle = FrameLayout(this).apply {
            addView(grabber, FrameLayout.LayoutParams(dp(36f), dp(4f), Gravity.CENTER_HORIZONTAL or Gravity.TOP).apply { topMargin = dp(10f) })
            setOnTouchListener { _, e -> swipe(e) }
        }
        home = round(R.drawable.ic_home, "open mitten") { if (!settling()) openHome() }
        // Everything under the Head, so a change of state can move it as one piece while the Head stays put.
        block = column {
            addView(steps, lp { topMargin = dp(20f) })
            addView(askCard, lp { topMargin = dp(20f) })
            addView(memoCard, lp { topMargin = dp(20f) })
            addView(resultBox, lp { topMargin = dp(10f); bottomMargin = -dp(8f); marginStart = -dp(12f); marginEnd = -dp(12f) })
            addView(chips, lp { topMargin = dp(11f); bottomMargin = -dp(5f) })
            addView(slide, lp { topMargin = dp(14f) })
            addView(deny, lp { topMargin = dp(10f) })
            addView(memoButtons, lp { topMargin = dp(16f) })
            addView(stopBtn, lp { topMargin = dp(14f) })
            addView(fix, lp { topMargin = dp(20f) })
            addView(input, lp { topMargin = dp(16f) })
        }
        sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Look.sheet(this@AskActivity)
            setPadding(dp(24f), 0, dp(24f), dp(28f))
            addView(handle, LinearLayout.LayoutParams(MATCH_PARENT, dp(32f)))
            addView(head.view)
            addView(block)
            // The answer's focus ring reaches into this padding.
            clipChildren = false
            clipToPadding = false
        }
        head.title.id = View.generateViewId()
        home.accessibilityTraversalAfter = head.title.id
        head.title.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        head.title.heading()
        question.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        // The sheet and its home button move as one layer, so a growing sheet never leaves the button behind.
        pane = FrameLayout(this).apply {
            addView(sheet)
            addView(home, FrameLayout.LayoutParams(dp(48f), dp(48f), Gravity.TOP or Gravity.END).apply { topMargin = dp(8f); rightMargin = dp(10f) })
        }
        return pane
    }

    private fun swipe(e: MotionEvent): Boolean {
        if (home.visibility != View.VISIBLE) return false
        if (settling()) return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> swipeFrom = e.rawY
            MotionEvent.ACTION_MOVE -> if (swipeFrom >= 0 && swipeFrom - e.rawY >= dp(48f)) {
                swipeFrom = -1f
                openHome()
            }
            else -> swipeFrom = -1f
        }
        return true
    }

    private fun openHome(page: MittenActivity.Page = MittenActivity.Page.HOME, run: String? = null) {
        val i = if (run != null) MittenActivity.openRun(this, run) else MittenActivity.open(this, page)
        startActivity(i, ActivityOptions.makeCustomAnimation(this, R.anim.mitten_rise, R.anim.mitten_fade).toBundle())
        finish()
    }

    // Only Mitten's own pages know the key, so no other app can open the sheet listening or with words in it.
    private fun fromApp(i: Intent?) {
        if (i?.getStringExtra(EXTRA_APP) != MittenActivity.KEY) return
        when (i.getStringExtra(EXTRA_OPEN)) {
            OPEN_LISTEN -> if (!Agent.running && awake()) autoListen()
            OPEN_TYPE -> type(null)
            OPEN_FILL -> type(i.getStringExtra(EXTRA_TEXT))
            OPEN_FAILED -> if (!Agent.running) {
                if (Checks.blocking(this) != null) setupFailed()
                else fail(Trouble.START, i.getStringExtra(EXTRA_TEXT) ?: ENGINE_LINE) { openHome(MittenActivity.Page.SETTINGS) }
            }
        }
    }

    private fun type(fill: String?) {
        if (Agent.running) return
        showResult = false
        oops = false
        trouble = null
        fill?.let {
            field.setText(it)
            field.setSelection(field.text.length)
        }
        field.requestFocus()
        window.setSoftInputMode((window.attributes.softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_STATE.inv()) or WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        field.post { getSystemService(InputMethodManager::class.java).showSoftInput(field, 0) }
    }

    private fun fail(kind: Trouble, line: String, gone: () -> Boolean = { false }, fix: (() -> Unit)? = null) {
        trouble = kind
        troubleLine = line
        troubleFix = fix
        troubleGone = gone
        showResult = false
        oops = false
    }

    // "set me up" resumes first-run setup when screen access is what's missing and setup was never finished; anything
    // else (the debug Termux engine) and every later time, Settings holds the fix.
    private fun setupFailed() = fail(Trouble.SETUP, Checks.blocking(this) ?: SETUP_LINE, { Checks.blocking(this) == null }) {
        openHome(if (!MittenService.running && Setup.unfinished(this)) MittenActivity.Page.SETUP else MittenActivity.Page.SETTINGS)
    }

    private fun loudLine(on: Boolean) {
        if (on == loud) return
        loud = on
        if (on) Look.type(head.line, Look.Type.HEAD, 500, Look.ink) else Look.type(head.line, Look.Type.BODY, color = Look.soft)
    }

    // What the open question is about; an answer meant for one question must never land on the next.
    private fun approvalKey(): String = when {
        Agent.waiting -> "ask:" + Agent.question
        !Agent.running -> Agent.proposal()?.let { "rule:" + it.first }.orEmpty()
        else -> ""
    }

    private fun render() {
        if (wasRunning && !Agent.running) showResult = true
        // Only a run that starts under an open sheet arms the stop guard; a sheet opened mid-run is opened to press stop.
        val justStarted = rendered && Agent.running && !wasRunning
        rendered = true
        wasRunning = Agent.running
        val running = Agent.running
        val proposal = if (!running) Agent.proposal() else null
        val memo = Agent.memory()
        var memoVisible = false
        var stepsVisible = false
        var stopVisible = false
        var approveVisible = false
        var resultVisible = false
        var fixVisible = false
        var resting = false
        var chipList: List<Chip>? = null
        var slideLabel = ""
        var state: String
        loudLine(false)
        // TalkBack reading the title aloud while the mic is open would be heard as the task.
        head.title.accessibilityLiveRegion = if (listening) View.ACCESSIBILITY_LIVE_REGION_NONE else View.ACCESSIBILITY_LIVE_REGION_POLITE
        when {
            listening -> {
                state = "listening"
                head.eye.mood = PebbleView.Mood.LISTENING
                head.title.say("listening…")
                loudLine(heard.isNotBlank())
                head.line.text = heard.ifBlank { "go ahead, i'm all ears." }
            }
            Agent.waiting -> {
                state = "waiting"
                head.eye.mood = PebbleView.Mood.ASKING
                head.title.say("can i go ahead?")
                head.line.text = "i've stopped until you say."
                question.say(Agent.question)
                val (icon, from) = origin()
                sourceIcon.setImageResource(icon)
                source.text = from
                slideLabel = "slide to say yes"
                deny.relabel("no, don't")
                approveVisible = true
            }
            memo != null && !running -> {
                state = "memo"
                head.eye.mood = PebbleView.Mood.ASKING
                head.title.say("remember this?")
                head.line.text = "i'll keep it for next time."
                memoVisible = true
            }
            proposal != null -> {
                state = "proposal"
                head.eye.mood = PebbleView.Mood.ASKING
                head.title.say("run your rule?")
                head.line.text = "this just came in."
                val at = proposal.second.lastIndexOf("\n\n")
                question.say(if (at < 0) proposal.second else proposal.second.substring(0, at))
                sourceIcon.setImageResource(R.drawable.ic_bell)
                source.text = if (at < 0) "" else proposal.second.substring(at + 2)
                slideLabel = "slide to run it"
                deny.relabel("skip")
                approveVisible = true
            }
            running -> {
                state = "running"
                trouble = null
                head.eye.mood = PebbleView.Mood.WORKING
                head.title.say(if (Agent.stopped) "stopping…" else "on it.")
                head.line.text = "“${Agent.task}”"
                steps.show(Agent.steps)
                stepsVisible = true
                stopVisible = true
                // A remember offer doesn't stop the run, so it sits under the steps with stop still in reach.
                memoVisible = memo != null
            }
            trouble != null -> {
                state = "trouble"
                head.eye.mood = if (trouble == Trouble.SETUP) PebbleView.Mood.ASKING else PebbleView.Mood.IDLE
                head.title.say(when (trouble) {
                    Trouble.SETUP -> "i need a hand first."
                    Trouble.START -> "i couldn't start."
                    else -> "i can't hear you."
                })
                head.line.text = troubleLine
                fix.relabel(when (trouble) {
                    Trouble.SETUP -> "set me up"
                    Trouble.HEAR -> "turn on"
                    else -> "open settings"
                })
                fixVisible = troubleFix != null
            }
            showResult && Agent.result.isNotEmpty() -> {
                state = "result"
                answerShown()
                Agent.answerSeen(this)
                val stopped = Agent.result.startsWith("Stopped")
                head.eye.mood = if (Agent.resultOk) PebbleView.Mood.HAPPY else PebbleView.Mood.IDLE
                head.title.say(when {
                    Agent.resultOk -> "done."
                    stopped -> "stopped."
                    else -> "that didn't finish."
                })
                head.line.text = "“${Agent.task}”"
                result.text = Agent.result
                resultVisible = true
                // Only a task the user started here gets a retry; a one-time task, routine or rule decides its own runs.
                val mine = Agent.task == asked
                val run = Agent.logId
                val what = run?.let { id -> listOf(Chip("what did you do?", R.drawable.ic_list) { openHome(MittenActivity.Page.RUN, id) }) }.orEmpty()
                chipList = when {
                    Agent.resultOk && mine -> listOf(Chip("do this every day", R.drawable.ic_clock) { fill(everyDay(Agent.task)) })
                    Agent.resultOk || !mine -> emptyList()
                    stopped -> listOf(Chip("start over") { send(Agent.task) })
                    else -> listOf(Chip("try again") { send(Agent.task) })
                } + what
                resting = true
            }
            oops -> {
                state = "oops"
                head.eye.mood = PebbleView.Mood.IDLE
                head.title.say("didn't catch that.")
                head.line.text = "tap the mic and try again, or type it."
                chipList = suggestions()
                resting = true
            }
            else -> {
                state = "idle"
                head.eye.mood = PebbleView.Mood.IDLE
                head.title.say("what should i do?")
                head.line.text = "say it or type it. i'll use your apps for you."
                chipList = suggestions()
                resting = true
            }
        }
        home.visibility = if (resting) View.VISIBLE else View.GONE
        head.title.setPadding(0, 0, if (resting) dp(36f) else 0, 0)
        if (justStarted) stopShown = SystemClock.uptimeMillis()
        steps.visibility = if (stepsVisible) View.VISIBLE else View.GONE
        // The next run starts from an empty list, not from where the last one left off.
        if (!stepsVisible) steps.reset()
        steps.alpha = if (Agent.stopped) 0.45f else 1f
        stopBtn.visibility = if (stopVisible) View.VISIBLE else View.GONE
        renderStop()
        val key = approvalKey()
        if (approveVisible && (askCard.visibility != View.VISIBLE || approveFor != key)) {
            approveShown = System.currentTimeMillis()
            approveFor = key
            armed = slideLabel
            // Yes stays locked until the whole question has been on screen; the layout listener unlocks one that fits.
            readAll = false
            slide.locked = true
            slide.arm(slideLabel)
            questionScroll.scrollTo(0, 0)
            question.requestLayout()
        }
        if (memo != null) {
            memoText.text = "“${memo.second}”"
            val err = Agent.memoryError(memo.first)
            memoError.text = err.orEmpty()
            memoError.visibility = if (err == null) View.GONE else View.VISIBLE
        }
        // Every time the card comes back, even for the same offer, its buttons wait out the 700 ms again.
        // Also when a run ends under it: its buttons then drop into the spot stop just left.
        if (!memoVisible) memoFor = -1
        else if (memo?.first != memoFor || running != memoRunning) {
            memoFor = memo?.first ?: -1
            memoRunning = running
            memoShown = SystemClock.uptimeMillis()
        }
        memoCard.visibility = if (memoVisible) View.VISIBLE else View.GONE
        memoButtons.visibility = memoCard.visibility
        askCard.visibility = if (approveVisible) View.VISIBLE else View.GONE
        slide.visibility = askCard.visibility
        deny.visibility = askCard.visibility
        resultBox.visibility = if (resultVisible) View.VISIBLE else View.GONE
        fix.visibility = if (fixVisible) View.VISIBLE else View.GONE
        // Mid-run or mid-question the only useful controls are stop and yes/no; a new task here would just be refused.
        inputRow.visibility = if ((running || approveVisible || memoVisible) && !listening) View.GONE else View.VISIBLE
        setChips(chipList)
        renderAction()
        if (state != shownState) {
            changed(shownState.isNotEmpty())
            // Out of touch mode the window would hand focus to the first focusable, the answer; it goes where the user acts next.
            if (!sheet.isInTouchMode) when (state) {
                "result", "oops", "idle" -> field.requestFocus()
                "waiting", "proposal" -> slide.requestFocus()
            }
        }
        shownState = state
    }

    // A new state's block rises 12 dp into place as it fades in, and a sheet that grows rises to its new height.
    // A sheet that shrinks drops at once: its window is only as tall as what it shows.
    private fun changed(animate: Boolean) {
        if (!animate || !ValueAnimator.areAnimatorsEnabled() || !sheet.isLaidOut) return
        val was = sheet.height
        block.animate().cancel()
        block.alpha = 0f
        block.translationY = dp(12f).toFloat()
        block.animate().alpha(1f).translationY(0f).setDuration(Look.MOVE).setInterpolator(Look.move())
        sheet.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                sheet.viewTreeObserver.removeOnPreDrawListener(this)
                val grew = sheet.height - was
                if (grew <= 0) return true
                pane.animate().cancel()
                pane.translationY = grew.toFloat()
                pane.animate().translationY(0f).setDuration(Look.MOVE).setInterpolator(Look.move())
                return true
            }
        })
    }

    private fun checkRead() {
        val more = questionScroll.canScrollVertically(1)
        if (!more) readAll = true
        slide.locked = !readAll
        readHint.visibility = if (more) View.VISIBLE else View.GONE
    }

    private fun renderStop() {
        if (Agent.stopped) {
            stopBtn.alpha = 0.45f
            stopBtn.isEnabled = false
            return
        }
        stopBtn.isEnabled = true
        val left = 1500 - (SystemClock.uptimeMillis() - stopShown)
        if (left <= 0) {
            stopBtn.alpha = 1f
            return
        }
        // The guard is visible: stop sits at 45% until it can be pressed, then fades in.
        if (stopFaded == stopShown) return
        stopFaded = stopShown
        stopBtn.animate().cancel()
        stopBtn.alpha = 0.45f
        stopBtn.animate().alpha(1f).setStartDelay(left).setDuration(Look.QUICK).start()
    }

    private fun origin(): Pair<Int, String> = when {
        Agent.scheduled() -> R.drawable.ic_clock to (
            Agent.origin?.removePrefix(Scheduler.ORIGIN)?.let { id -> Schedules.load(this).firstOrNull { it.id == id } }
                ?.let { "from your ${Wording.noun(it)}: " + Wording.spoken(this, it) } ?: "from your one-time task or routine"
            )
        Agent.interactive -> R.drawable.ic_mic to "you asked: “${Agent.task}”"
        else -> R.drawable.ic_bell to (
            Rules.load(this).firstOrNull { it.task == Agent.task }?.let { "from your rule: " + Wording.spoken(it) }
                ?: "from your rule: “${Agent.task}”"
            )
    }

    private fun suggestions(): List<Chip> {
        val none = Schedules.load(this).isEmpty() && Rules.load(this).isEmpty()
        return listOf("turn on wi-fi", "read my notifications", "set an alarm for 7 am").map { s -> Chip(s) { send(s) } } +
            if (none) Chip("every day at 7, …") { fill("every day at 7, ") } else Chip("what's my battery at?") { send("what's my battery at?") }
    }

    private fun everyDay(task: String): String {
        val now = LocalTime.now().withSecond(0).withNano(0)
        val t = now.withMinute(0).plusMinutes(((now.minute + 2) / 5 * 5).toLong())
        return "every day at ${Wording.clockText(this, t)}, $task"
    }

    private fun fill(s: String) {
        field.setText(s)
        field.setSelection(field.text.length)
        field.requestFocus()
        getSystemService(InputMethodManager::class.java).showSoftInput(field, 0)
    }

    private fun setChips(list: List<Chip>?) {
        chipsWanted = !list.isNullOrEmpty()
        val key = list.orEmpty().joinToString("|") { it.label }
        if (key != chipsFor) {
            chipsFor = key
            chipRow.removeAllViews()
            list.orEmpty().forEach { c ->
                chipRow.addView(chip(c.label, c.icon) { if (!settling()) c.go() }, LinearLayout.LayoutParams(WRAP_CONTENT, dp(48f)).apply { marginEnd = dp(8f) })
            }
        }
    }

    // Only our own assistant session may open the sheet straight into listening; another app could otherwise play a command at it.
    private fun fromAssistant(i: Intent?) = i?.action == Intent.ACTION_ASSIST && i.getStringExtra(EXTRA_KEY) == VoiceSessionService.KEY

    private fun awake() = getSystemService(PowerManager::class.java).isInteractive && !getSystemService(KeyguardManager::class.java).isKeyguardLocked

    // A hold that ColorOS delivers late, or that also unlocked the phone, opens the sheet idle: the user never saw a mic start.
    private fun fresh(i: Intent?): Boolean {
        val now = SystemClock.elapsedRealtime()
        val age = now - (i?.getLongExtra(EXTRA_AT, 0L) ?: 0L)
        val sincePresent = now - Agent.presentAt
        val awake = awake()
        val ok = awake && age < 2000 && sincePresent > 1500
        Log.i(TAG, "assist age=${age}ms sincePresent=${sincePresent}ms awake=$awake listen=$ok")
        return ok
    }

    // cancel() leaves Google's recogniser recording for seconds; destroy() closes the mic.
    private fun stopMic() {
        recognizer?.destroy()
        recognizer = null
        listening = false
    }

    private fun decide(yes: Boolean) {
        // A sheet that pops up under a moving finger must not take that tap as an answer.
        if (System.currentTimeMillis() - approveShown < 700) return
        if (approvalKey() != approveFor) return render()
        if (yes && !readAll) return
        // The user has just seen the sheet, so the agent's next tap need not wait for them to read it.
        Agent.sheet = Agent.Sheet(userOpened = false, close = closer)
        if (Agent.waiting) Agent.answer(this, if (yes) "approved" else "denied")
        else Agent.proposal()?.let { Agent.decide(this, it.first, yes) }
        render()
        // A yes the agent refused (too soon after its own input, or behind the lock screen) leaves the question open: offer the slide again.
        if (yes) slide.postDelayed({ if (askCard.visibility == View.VISIBLE && approvalKey() == approveFor) slide.arm(armed) }, 1000)
    }

    private fun keepMemo(save: Boolean) {
        // Like the slide, the buttons ignore a tap that lands while the card is still arriving.
        if (SystemClock.uptimeMillis() - memoShown < 700) return
        val m = Agent.memory()
        if (m == null || m.first != memoFor) return render()
        Agent.sheet = Agent.Sheet(userOpened = false, close = closer)
        Agent.keepMemory(this, m.first, save)
        render()
    }

    private fun renderAction() {
        val typed = field.text.isNotBlank()
        val accent = !typed && !listening
        action.setImageResource(
            when {
                typed -> R.drawable.ic_send
                listening -> R.drawable.ic_stop
                else -> R.drawable.ic_mic
            },
        )
        action.background = Look.pill(if (accent) Look.accent else Look.ink, dp(22f).toFloat())
        action.imageTintList = ColorStateList.valueOf(if (accent) Look.face else Look.paper)
        action.contentDescription = when {
            typed -> "send"
            listening -> "stop listening"
            else -> "talk"
        }
        field.hint = if (listening) "or type it…" else "ask me anything…"
        chips.visibility = if (chipsWanted && !typed) View.VISIBLE else View.GONE
    }

    private fun googleRecognizer(): ComponentName? =
        packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
            .map { it.serviceInfo }
            .filter { it.packageName != packageName }
            .sortedByDescending { it.packageName == VoiceRecognizer.GOOGLE }
            .firstOrNull()
            ?.let { ComponentName(it.packageName, it.name) }

    // A task that can't start says so before the user speaks, not after; tapping the mic still listens.
    private fun autoListen() {
        if (Checks.blocking(this) != null) setupFailed() else listen()
    }

    private fun listen() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingListen = true
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            return
        }
        val service = googleRecognizer()
        if (service == null) {
            fail(Trouble.HEAR, "this phone has no voice typing.")
            render()
            return
        }
        hideKeyboard()
        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this, service).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) = head.eye.hear(rmsdB)
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
                override fun onPartialResults(partial: Bundle?) {
                    words(partial)?.let { heard = it; render() }
                }
                override fun onResults(results: Bundle?) {
                    listening = false
                    val said = words(results).orEmpty().ifBlank { heard }
                    head.eye.hear(-2f)
                    if (said.isBlank()) { oops = true; render(); return }
                    field.setText(said)
                    // A mic left open in a pocket must not start a run on its own.
                    if (awake() && resumed) send(said) else render()
                }
                override fun onError(error: Int) {
                    listening = false
                    head.eye.hear(-2f)
                    oops = true
                    render()
                }
            })
        }
        heard = ""
        oops = false
        showResult = false
        trouble = null
        listening = true
        render()
        recognizer?.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName),
        )
    }

    private fun words(b: Bundle?): String? = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()

    // Logs submit to answer visible: the frame callback runs as the next frame starts, and the post after it once that frame is drawn.
    private fun answerShown() {
        val at = AgentLoop.submitAt
        if (at == 0L) return
        AgentLoop.submitAt = 0L
        android.view.Choreographer.getInstance().postFrameCallback {
            window.decorView.post { Log.i(AgentLoop.TAG, "answer visible ${SystemClock.elapsedRealtime() - at} ms after submit") }
        }
    }

    private fun hideKeyboard() {
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(field.windowToken, 0)
    }

    private fun send(text: String) {
        val prompt = text.trim()
        if (prompt.isEmpty()) return
        val at = SystemClock.elapsedRealtime()
        if (listening) stopMic()
        if (Checks.blocking(this) != null) {
            hideKeyboard()
            setupFailed()
            render()
            return
        }
        if (!Prefs.inApp(this) && checkSelfPermission(Agent.RUN_PERMISSION) != PackageManager.PERMISSION_GRANTED) {
            pendingPrompt = prompt
            requestPermissions(arrayOf(Agent.RUN_PERMISSION), REQ_RUN)
            return
        }
        // Android 13+ hides the Stop button and every question until notifications are allowed.
        // The run waits for the answer, so the permission dialog never sits over a screen the agent is driving.
        if (!askedNotify && Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            askedNotify = true
            pendingPrompt = prompt
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFY)
            return
        }
        AgentLoop.submitAt = at
        val error = Agent.run(this, prompt, prompt, interactive = true)
        if (error != null) {
            Log.w(TAG, "could not start: $error")
            hideKeyboard()
            if (Checks.blocking(this) != null) setupFailed()
            else fail(Trouble.START, ENGINE_LINE) { openHome(MittenActivity.Page.SETTINGS) }
            render()
            return
        }
        asked = prompt
        trouble = null
        Agent.sheet = Agent.Sheet(userOpened = false, close = closer)
        field.setText("")
        hideKeyboard()
        oops = false
        render()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
        when (requestCode) {
            REQ_RUN -> {
                val p = pendingPrompt ?: return
                pendingPrompt = null
                if (granted) {
                    send(p)
                } else {
                    fail(Trouble.START, "i need your ok to use my engine.", { checkSelfPermission(Agent.RUN_PERMISSION) == PackageManager.PERMISSION_GRANTED }) {
                        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                    }
                    render()
                }
            }
            REQ_NOTIFY -> {
                val p = pendingPrompt ?: return
                pendingPrompt = null
                send(p)
            }
            REQ_MIC -> {
                if (pendingListen && granted) listen()
                if (!granted) {
                    // State 15: typing still works; "turn on" asks again, or opens App info once Android stops asking.
                    fail(Trouble.HEAR, "i need the microphone.", { checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED }) {
                        if (shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) listen()
                        else startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                    }
                    render()
                }
                pendingListen = false
            }
        }
    }

    companion object {
        const val EXTRA_RESULT = "result"
        const val EXTRA_KEY = "key"
        const val EXTRA_AT = "at"
        const val EXTRA_ROSE = "rose"
        private const val ROSE_GUARD_MS = 700L
        private const val EXTRA_APP = "app"
        private const val EXTRA_OPEN = "open"
        private const val EXTRA_TEXT = "text"
        const val OPEN_LISTEN = "listen"
        const val OPEN_TYPE = "type"
        const val OPEN_FILL = "fill"
        const val OPEN_FAILED = "failed"
        private const val SETUP_LINE = "i can't see your screen yet. it takes a minute to fix."
        private const val ENGINE_LINE = "my engine isn't answering."
        private const val TAG = "AskActivity"
        private const val REQ_RUN = 2
        private const val REQ_MIC = 3
        private const val REQ_NOTIFY = 4

        // The last task typed or said here, so "do this every day" is offered only for a run the user started.
        @Volatile
        private var asked: String? = null

        // Whether the sheet is on screen, which Agent.sheet can't tell: Mitten's own pages set that too.
        @Volatile
        var showing = false
            private set

        @Volatile
        var resumedAt = 0L
            private set
        private const val STATE_RESULT = "result"
        private const val STATE_RUNNING = "running"
        private const val STATE_REPLAY = "replay"

        fun open(ctx: Context, how: String, text: String? = null): Intent = Intent(ctx, AskActivity::class.java)
            .putExtra(EXTRA_APP, MittenActivity.KEY).putExtra(EXTRA_OPEN, how).putExtra(EXTRA_TEXT, text)

        fun look(ctx: Context): Intent = Intent(ctx, AskActivity::class.java)
    }
}
