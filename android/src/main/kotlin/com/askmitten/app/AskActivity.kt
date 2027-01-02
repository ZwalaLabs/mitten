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
import android.graphics.BitmapFactory
import android.graphics.Rect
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
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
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

class AskActivity : Activity() {
    private enum class Trouble { SETUP, START, HEAR }

    private class Chip(val label: String, val go: () -> Unit)

    private lateinit var head: Head
    private lateinit var steps: Steps
    private lateinit var stopBtn: LinearLayout
    private lateinit var goOn: LinearLayout
    private var turnShown = 0L
    private lateinit var askCard: LinearLayout
    private lateinit var question: TextView
    private lateinit var questionScroll: ScrollView
    private lateinit var memoScroll: ScrollView
    private lateinit var choiceScroll: ScrollView
    private lateinit var answers: LinearLayout
    private lateinit var controls: LinearLayout
    private lateinit var readHint: View
    private lateinit var sourceIcon: ImageView
    private lateinit var source: TextView
    private lateinit var slide: Slide
    private lateinit var yes: LinearLayout
    private lateinit var deny: LinearLayout
    private lateinit var choiceRow: LinearLayout
    private var choicesShown: List<Pair<String, String>> = emptyList()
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
    private lateinit var quote: LinearLayout
    private lateinit var quoteText: TextView
    private lateinit var quoteCut: TextView
    private lateinit var quotePhoto: ImageView
    private lateinit var fix: LinearLayout
    private lateinit var field: EditText
    private lateinit var action: ImageButton
    private lateinit var inputRow: View
    private lateinit var talkRow: View
    private lateinit var talkMic: View
    // What another app shared: it goes along with the next task sent from here, and is gone once the sheet is.
    private var shared: Shared.Given? = null
    // At rest the sheet offers the mic, as home does; the field shows once the user picks the keyboard.
    private var typed = false
    // Android refuses the keyboard to a window without focus, as this one is while the shade it was opened from closes.
    private var keysDue = false
    // The keyboard leaves too little room above it for the whole head.
    private var cramped = false
    // A phone held sideways: stacked buttons would leave a question no room.
    private var low = false
    private lateinit var menu: View
    private lateinit var sheet: LinearLayout
    private lateinit var pane: FrameLayout
    private lateinit var block: LinearLayout
    private lateinit var voice: LinearLayout
    private lateinit var voiceEye: PebbleView
    private lateinit var ripples: Ripples
    private lateinit var voiceText: TextView
    private var shownState = ""
    private var swipeFrom = -1f

    private var recognizer: SpeechRecognizer? = null
    private var listening = false
    private var heard = ""
    // Sentences already finished this turn; the mic reopens after each, so a pause to think doesn't send half a request.
    private var spoken = ""
    private var settleAt = 0L
    private val settle = Runnable { settleAt = 0L; doneListening() }
    private var quietAt = 0L
    private var startedAt = 0L
    private var wordsAt = 0L
    // Typing was asked for during a run, so its field shows even without "show my steps".
    private var typingInRun = false
    private var oops = false
    private var showResult = false

    // A "done." sheet that rose as its run ended goes away on its own once read; one opened later to read stays.
    private var justEnded = false
    private var hideArmed = false
    private var touched = false
    private val autoHide = object : Runnable {
        override fun run() {
            if (isFinishing || touched || typed || field.text.isNotEmpty() || !showResult || Agent.running || Agent.waiting || listening) return
            if (Agent.proposal() != null || Agent.memory() != null) return
            if (Speaker.speaking) sheet.postDelayed(this, HIDE_POLL_MS) else finish()
        }
    }
    private var wasRunning = false
    // An intent that arrived while this sheet was about to be rebuilt for a new look; the rebuilt sheet handles it instead.
    private var replay = false
    private var pendingPrompt: Agent.Retry? = null
    private var askedNotify = false
    private var pendingListen = false
    private var approveShown = 0L
    private var stopShown = 0L
    private var stopFaded = 0L
    private var rendered = false
    private var approveFor = ""
    private var readAll = false
    private var assisted = false
    // For analytics: what opened the sheet, when it came up, and whether the user sent anything before it went away.
    private var openedFrom = "other"
    private var openedAt = 0L
    private var abandonable = false
    private var submitted = false
    @Volatile
    private var resumed = false
    @Volatile
    private var left = false
    private var trouble: Trouble? = null
    private var troubleLine = ""
    private var troubleFix: (() -> Unit)? = null
    // What the primary button under the state does: the trouble's fix, or Try again after a task that couldn't be done.
    private var fixGo: (() -> Unit)? = null

    // A Try again tapped while another task runs: the sheet shows that task and says the retry has to wait.
    private var busy = false
    private var troubleGone: () -> Boolean = { false }
    private var chipsWanted = false
    private var chipsFor = ""
    private var loud = false
    private var armed = ""
    private var roseAt = 0L
    private var sentAt = 0L
    // An addition that couldn't join the run stays in the field, and the line under the title says so.
    private var missed = false
    // Text put in the field by the sheet itself (a draft coming back, words heard) is not the user typing.
    private var restoring = false
    // Listening that began mid-run; if the run ends first, the words wait in the field rather than start a new task.
    private var heardInRun = false
    // A question read aloud and answered by voice: the question it is for, whether its words are being read out, whether the mic
    // is open for its answer rather than for a task, whether heard words are being judged, how many answers were unclear or
    // silent, an answer heard once and waiting for its spoken yes, whether the question itself was read out whole, and the
    // audio focus that keeps the phone's media paused meanwhile.
    private var voiceKey = ""
    private var asking = false
    private var answering = false
    private var judging = false
    private var unclear = 0
    private var held: String? = null
    private var heardAll = false
    private var media: android.media.AudioFocusRequest? = null
    private var ears: android.content.BroadcastReceiver? = null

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
        if (savedInstanceState == null) MittenService.readUnder()
        Look.use(this)
        super.onCreate(savedInstanceState)
        window.setLayout(MATCH_PARENT, WRAP_CONTENT)
        window.setGravity(Gravity.BOTTOM)
        setFinishOnTouchOutside(true)
        setContentView(build())
        // The keyboard shrinks this window rather than covering it, so its inset reads 0; the visible frame has the room left.
        window.decorView.viewTreeObserver.addOnGlobalLayoutListener {
            val v = window.decorView
            val now = Build.VERSION.SDK_INT >= 30 && v.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true &&
                Rect().also(v::getWindowVisibleDisplayFrame).height() < dp(if (shared == null) HEAD_ROOM else HEAD_ROOM + Space.s96)
            val flat = low()
            if (now != cramped || flat != low) {
                cramped = now
                low = flat
                render()
            }
        }
        sheets += this
        showResult = savedInstanceState?.getBoolean(STATE_RESULT) ?: (intent?.getBooleanExtra(EXTRA_RESULT, false) == true)
        wasRunning = savedInstanceState?.getBoolean(STATE_RUNNING) ?: Agent.running
        assisted = fromAssistant(intent)
        if (savedInstanceState == null) openedFrom = from(intent)
        if (savedInstanceState == null && assisted && !Agent.running && fresh(intent) && Prefs.listenOnOpen(this)) autoListen()
        if (savedInstanceState == null) fromApp(intent)
        if (savedInstanceState == null) rose(intent)
        @Suppress("DEPRECATION")
        shared = lastNonConfigurationInstance as? Shared.Given ?: savedInstanceState?.getString(STATE_SHARED)?.let { Shared.Given(it) } ?: shared
        savedInstanceState?.getString(STATE_FIELD)?.takeIf { shared != null }?.let(::put)
        if (savedInstanceState?.getBoolean(STATE_REPLAY) == true) handle(intent, draw = false)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_RESULT, showResult)
        outState.putBoolean(STATE_RUNNING, wasRunning)
        outState.putBoolean(STATE_REPLAY, replay)
        shared?.let {
            if (it.photo == null) outState.putString(STATE_SHARED, it.text)
            outState.putString(STATE_FIELD, field.text.toString())
        }
    }

    // A photo is too big for the saved state, which also outlives the app; this only carries it to the rebuilt sheet.
    @Deprecated("Deprecated in Java")
    override fun onRetainNonConfigurationInstance(): Any? = shared

    override fun onNewIntent(intent: Intent?) {
        if (!resumed) MittenService.readUnder()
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
        // Only a plain look at the sheet, which carries nothing, keeps shared text; anything else is a new request.
        if (intent?.extras != null) letGo()
        if (intent?.hasExtra(EXTRA_RESULT) == true) {
            showResult = intent.getBooleanExtra(EXTRA_RESULT, false)
            typed = false
        }
        // A sheet reused for an answer must not stay on an old "i couldn't start." that outranks it.
        if (intent?.getBooleanExtra(EXTRA_RESULT, false) == true) trouble = null
        rose(intent)
        assisted = fromAssistant(intent)
        openedFrom = from(intent)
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
        MittenActivity.covered()
        // What the user was writing survives a sheet that closed or was replaced, and the end of the run it was meant for.
        if (shared == null && field.text.isEmpty() && draft.isNotEmpty()) put(draft)
        // The power button opens the sheet in the assistant's own task, so a question or an answer started from the app opens a
        // second one over it; the one underneath would keep showing what it last drew, such as a question already answered.
        sheets.filter { it !== this }.forEach { it.finish() }
        resumedAt = SystemClock.elapsedRealtime()
        if (openedAt == 0L) {
            openedAt = resumedAt
            submitted = false
            abandonable = !Agent.running && !Agent.waiting && !showResult
            Analytics.capture("sheet_opened", "from" to openedFrom, "running" to Agent.running)
        }
        Agent.onChange = { runOnUiThread { render() } }
        Agent.sheet = Agent.Sheet(userOpened = Agent.running, close = closer)
        listenForTests()
        if (!Agent.running) Endpoint.warm(this)
        // Not when the sheet rises by itself with an answer or a question: the user hasn't opened Mitten then.
        if (atRest()) NewVersion.check(this)
        recover()
        // Opened during the user's step, it says the step again for someone who can't read it.
        if (Agent.running && Agent.turn != null) Agent.sayTurn(this)
        // A sheet opened with nothing to do yet still says first what stops any task from starting.
        if (trouble == null && !listening && atRest() && Checks.blocking(this) != null) setupFailed()
        render()
        if (Agent.waiting) sheet.post { askAloud(approvalKey()) }
    }

    private fun atRest() = !showResult && !Agent.running && !Agent.waiting && Agent.proposal() == null && Agent.memory() == null

    // A sheet that rose by itself can land under a finger already on its way to something else, so for a moment
    // it ignores taps outside it, on the mic, the chips and the menu button.
    private fun rose(i: Intent?) {
        justEnded = i?.getBooleanExtra(EXTRA_ENDED, false) == true
        if (!justEnded && ::sheet.isInitialized) {
            sheet.removeCallbacks(autoHide)
            hideArmed = false
        }
        if (i?.getBooleanExtra(EXTRA_ROSE, false) == true) roseAt = SystemClock.uptimeMillis()
    }

    private fun settling() = SystemClock.uptimeMillis() - roseAt < ROSE_GUARD_MS

    // A sheet that came back taller than it left kept its old height in 2 of 15 tries (Android 15), with the field squashed under the quote.
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        sheet.requestLayout()
        if (keysDue && typed) keys()
        keysDue = false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean = settling() || super.onTouchEvent(event)

    // Back from Settings with the problem fixed, the sheet should not keep saying it is broken.
    private fun recover() {
        if (trouble != null && troubleGone()) trouble = null
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && !touched) {
            touched = true
            sheet.removeCallbacks(autoHide)
        }
        return super.dispatchTouchEvent(ev)
    }

    // TalkBack reads a sheet slowly, a swipe at a time, so it never goes away on its own there.
    private fun talkBack() = getSystemService(android.view.accessibility.AccessibilityManager::class.java)?.isTouchExplorationEnabled == true

    override fun onPause() {
        super.onPause()
        Agent.onChange = null
        Agent.sheet = null
        ears?.let { unregisterReceiver(it) }
        ears = null
        // Back in front, the question is read again from the start.
        quietQuestion()
        Agent.typing(false)
        if (shared == null) draft = field.text.toString()
        resumed = false
        showing = false
        MittenService.sheetLeft()
        rendered = false
        stopMic()
    }

    override fun onStop() {
        super.onStop()
        // Home may still be resumed beside the sheet in split screen, so it would never hear its own onResume to come back.
        if (!isChangingConfigurations) MittenActivity.uncovered()
        // Closing the sheet closes its answer too, but not "on it.", which the sheet sliding away for the first step would cut off;
        // the user's step isn't the sheet's, so it is still said as the sheet makes way.
        if (!isChangingConfigurations && Agent.turn == null && !Speaker.acking) Speaker.stop(this)
        if (!isChangingConfigurations && openedAt > 0) {
            if (!submitted && abandonable) Analytics.capture("sheet_abandoned", "from" to openedFrom, "ms_open" to SystemClock.elapsedRealtime() - openedAt, "had_text" to field.text.isNotBlank())
            openedAt = 0L
        }
        if (assisted && !awake() && !Agent.running && !Agent.waiting && Agent.proposal() == null && Agent.memory() == null) finish()
    }

    override fun onDestroy() {
        sheets -= this
        sheet.removeCallbacks(autoHide)
        stopMic()
        super.onDestroy()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun build(): View {
        head = Head(this, lead = true)
        head.line.maxLines = 6

        steps = Steps(this)
        stopBtn = button("stop", Btn.LINE, R.drawable.ic_stop) {
            // Stop appears as a spoken task starts, so a tap meant for something else must not end the run.
            if (!Agent.running) { Speaker.stop(this); Agent.forget(this, null); render() }
            else if (SystemClock.uptimeMillis() - stopShown >= 1500) { Agent.stop(this); render() }
        }

        goOn = button("continue", Btn.PRIMARY, R.drawable.ic_check) { carryOn() }.apply { filterTouchesWhenObscured = true }

        question = text(Type.text18, "", Look.ink, Weight.strong)
        // About six lines tall, so a long question scrolls inside its card and never pushes the slide or "no" off screen.
        questionScroll = object : ScrollView(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
                super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(minOf(question.lineHeight * (if (low && Agent.picking) 2 else 6), View.MeasureSpec.getSize(heightMeasureSpec)), View.MeasureSpec.AT_MOST))
        }.holding(question).apply {
            setOnScrollChangeListener { _, _, _, _, _ -> checkRead() }
        }
        question.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> checkRead() }
        readHint = row {
            addView(glyph(R.drawable.ic_chev, Look.ember).apply { rotation = 90f }, lp(dp(Size.iconSmall), dp(Size.iconSmall)) { marginEnd = dp(Space.s4) })
            addView(text(Type.text16, "scroll to read it all", Look.ember, Weight.strong))
        }
        sourceIcon = glyph(R.drawable.ic_clock, Look.soft)
        source = text(Type.text16, "", Look.soft).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        askCard = column {
            background = box(Look.peach, Radius.card)
            setPadding(dp(Space.s16), dp(Space.s16), dp(Space.s16), dp(Space.s16))
            // A focused scroller would carry its own ring along as it scrolls, so the card wears it.
            setAddStatesFromChildren(true)
            ring(Radius.card)
            addView(questionScroll, lp(weight = 1f))
            addView(readHint, lp { topMargin = dp(Space.s8) })
            addView(row {
                addView(sourceIcon, lp(dp(Size.iconSmall), dp(Size.iconSmall)) { marginEnd = dp(Space.s8) })
                addView(source, lp(0, WRAP_CONTENT, 1f))
            }, lp { topMargin = dp(Space.s8) })
        }
        // A tap on the question, or on me, reads it out again for someone who can't read it.
        askCard.setOnClickListener { hearAgain() }
        head.eye.setOnClickListener { hearAgain() }
        slide = Slide(this).apply { onYes = { decide(true) } }
        // Only an order or a payment takes the slide; any other yes is a tap.
        yes = button("yes", Btn.PRIMARY) { decide(true) }.apply { filterTouchesWhenObscured = true }
        deny = button("no, don't", Btn.LINE) { decide(false) }
        choiceRow = row()
        choiceScroll = ScrollView(this).holding(choiceRow)
        answers = LinearLayout(this).apply { isBaselineAligned = false }
        controls = LinearLayout(this).apply { isBaselineAligned = false }
        memoText = text(Type.text18, "", Look.ink, Weight.strong)
        memoCard = column {
            background = box(Look.card, Radius.card)
            setPadding(dp(Space.s16), dp(Space.s16), dp(Space.s16), dp(Space.s16))
            memoError = text(Type.text16, "", Look.ember).apply { visibility = View.GONE }
            memoScroll = ScrollView(this@AskActivity).holding(column {
                addView(memoText)
                addView(memoError, lp { topMargin = dp(Space.s8) })
            })
            addView(memoScroll, lp(weight = 1f))
        }
        memoButtons = row {
            addView(button("don't save", Btn.LINE) { keepMemo(false) }.apply { filterTouchesWhenObscured = true }, lp(0, WRAP_CONTENT, 1f) { marginEnd = dp(Space.s12) })
            addView(button("save", Btn.PRIMARY) { keepMemo(true) }.apply { filterTouchesWhenObscured = true }, lp(0, WRAP_CONTENT, 1f))
        }

        result = text(Type.text18).apply {
            maxLines = 8
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(Space.s24))
            // Focusable through its movement method, so keys can scroll a long answer.
            movementMethod = ScrollingMovementMethod()
            defaultFocusHighlightEnabled = false
        }
        // Wears the answer's focus ring, which would scroll with the text, a little clear of it.
        resultBox = FrameLayout(this).apply {
            setAddStatesFromChildren(true)
            setPadding(dp(Space.s12), dp(Space.s8), dp(Space.s12), dp(Space.s8))
            ring(Radius.inner)
            addView(result)
        }

        chipRow = LinearLayout(this)
        chips = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isFocusable = false
            clipToPadding = false
            addView(chipRow)
        }
        quoteText = text(Type.text18).apply {
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
        }
        quoteCut = text(Type.text16, "it's long, so i'll read only the first part.", Look.soft)
        quotePhoto = ImageView(this).apply {
            adjustViewBounds = true
            background = box(Look.well, Radius.r8)
            clipToOutline = true
            contentDescription = "the photo you shared"
        }
        quote = column {
            background = box(Look.card, Radius.card)
            setPadding(dp(Space.s16), dp(Space.s16), dp(Space.s16), dp(Space.s16))
            addView(quotePhoto, lp(WRAP_CONTENT, dp(Space.s96)))
            addView(quoteText)
            addView(quoteCut, lp { topMargin = dp(Space.s8) })
        }
        fix = button("set me up", Btn.PRIMARY) { if (!settling()) fixGo?.invoke() }

        field = EditText(this).apply {
            hint = "ask me anything…"
            Look.type(this, Type.text18)
            setTextColor(Look.ink)
            setHintTextColor(Look.soft)
            background = null
            // The caret already shows focus here.
            defaultFocusHighlightEnabled = false
            imeOptions = EditorInfo.IME_ACTION_SEND
            inputType = EditorInfo.TYPE_CLASS_TEXT or EditorInfo.TYPE_TEXT_FLAG_CAP_SENTENCES or EditorInfo.TYPE_TEXT_FLAG_AUTO_CORRECT
            setPadding(dp(Space.s24), 0, dp(Space.s8), 0)
            // A tap on the field mid-run holds the agent's next tap too, so the sheet stays while the keyboard comes up.
            setOnTouchListener { _, e ->
                if (e.actionMasked == MotionEvent.ACTION_DOWN && Agent.running) Agent.typing(true)
                false
            }
            setOnEditorActionListener { _, id, e ->
                val enter = id == EditorInfo.IME_ACTION_SEND || (e?.keyCode == KeyEvent.KEYCODE_ENTER && e.action == KeyEvent.ACTION_DOWN)
                enter.also { if (it) send(text.toString()) }
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                // Typing ends listening, or the recogniser's result would replace the typed words and send them.
                override fun afterTextChanged(s: Editable?) {
                    if (restoring) return renderAction()
                    missed = false
                    if (listening && !s.isNullOrEmpty()) {
                        stopMic()
                        head.eye.hear(-2f)
                        render()
                    } else renderAction()
                    Agent.typing(Agent.running && !s.isNullOrBlank())
                }
            })
        }
        action = ImageButton(this).apply {
            defaultFocusHighlightEnabled = false
            scaleType = ImageView.ScaleType.FIT_CENTER
            val pad = dp((Size.round - Size.icon) / 2f)
            setPadding(pad, pad, pad, pad)
            setOnClickListener {
                // A second tap on send lands on the mic that replaces it; it mustn't start listening.
                if (settling() || SystemClock.uptimeMillis() - sentAt < 800) return@setOnClickListener
                val t = field.text.toString()
                when {
                    t.isNotBlank() -> send(t)
                    listening -> doneListening()
                    else -> listen()
                }
            }
        }
        val input = LinearLayout(this).apply {
            inputRow = this
            gravity = Gravity.CENTER_VERTICAL
            // A 64 pill holding a 48 round button, as Memory's field is.
            background = Look.pill(Look.well, dp(Radius.pill(Size.input)).toFloat())
            // A Tangerine ring on the Tangerine button would not show, so it circles the button with a gap, at the bar's edge.
            addView(field, LinearLayout.LayoutParams(0, dp(Size.input), 1f))
            addView(FrameLayout(this@AskActivity).apply {
                setAddStatesFromChildren(true)
                ring(Radius.pill(Size.input))
                addView(action, FrameLayout.LayoutParams(dp(Size.round), dp(Size.round), Gravity.CENTER))
            }, LinearLayout.LayoutParams(dp(Size.input), dp(Size.input)))
        }

        val grabber = View(this).apply { background = Look.pill(Look.line, dp(Radius.pill(Space.s4)).toFloat()) }
        val handle = FrameLayout(this).apply {
            addView(grabber, FrameLayout.LayoutParams(dp(Space.s32), dp(Space.s4), Gravity.CENTER_HORIZONTAL or Gravity.TOP).apply { topMargin = dp(Space.s12) })
            setOnTouchListener { _, e -> swipe(e) }
        }
        menu = round(R.drawable.ic_menu, "menu") { if (!settling()) openHome(MittenActivity.Page.MENU) }
        voiceEye = PebbleView(this).apply { mood = PebbleView.Mood.LISTENING }
        ripples = Ripples(this).apply { inner = dp(Space.s48).toFloat() }
        voiceText = Headline(this, lead = true).apply {
            gravity = Gravity.CENTER
            maxLines = 5
            ellipsize = TextUtils.TruncateAt.START
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE
        }
        voice = column {
            gravity = Gravity.CENTER_HORIZONTAL
            addView(FrameLayout(this@AskActivity).apply {
                addView(ripples, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                addView(voiceEye, FrameLayout.LayoutParams(dp(Space.s96), dp(Space.s96), Gravity.CENTER))
                contentDescription = "done talking"
                // Tapping Mitten sends what was said without waiting out the pause.
                setOnClickListener { if (!settling() && listening) doneListening() }
            }, lp(dp(Space.s256), dp(Space.s192)))
            addView(voiceText, lp { topMargin = dp(Space.s8) })
            addView(round(R.drawable.ic_keyboard, "type instead") { if (!settling()) typeInstead() }, lp(dp(Size.round), dp(Size.round)) { topMargin = dp(Space.s24) })
        }
        // Everything under the Head, so a change of state can move it as one piece while the Head stays put.
        block = column {
            // The answer's box and the chips' touch targets reach past what they draw, so their margins take that back.
            val chipBleed = dp((Size.touch - Size.chip) / 2f)
            addView(voice, lp { topMargin = dp(Space.s8) })
            addView(steps, lp { topMargin = dp(Space.s24) })
            // On a small screen or with large text these three give up height and scroll, so the buttons under them stay on screen.
            addView(askCard, lp(weight = 1f) { topMargin = dp(Space.s24) })
            addView(memoCard, lp(weight = 1f) { topMargin = dp(Space.s24) })
            addView(resultBox, lp(weight = 1f) { topMargin = dp(Space.s8); bottomMargin = -dp(Space.s8); marginStart = -dp(Space.s12); marginEnd = -dp(Space.s12) })
            addView(chips, lp { topMargin = dp(Space.s16) - chipBleed; bottomMargin = -chipBleed })
            addView(answers, lp { topMargin = dp(Space.s16) })
            addView(memoButtons, lp { topMargin = dp(Space.s16) })
            addView(controls, lp())
            addView(quote, lp { topMargin = dp(Space.s24) })
            addView(fix, lp { topMargin = dp(Space.s24) })
            addView(input, lp { topMargin = dp(Space.s16) })
            addView(FrameLayout(this@AskActivity).apply {
                talkRow = this
                clipChildren = false
                talkMic = round(R.drawable.ic_mic, "talk", Look.accent, Look.face, Size.input) { if (!settling()) listen() }
                addView(talkMic,
                    FrameLayout.LayoutParams(dp(Size.input), dp(Size.input), Gravity.CENTER))
                addView(round(R.drawable.ic_keyboard, "type instead") { if (!settling()) { type(null, reply = true); render() } },
                    FrameLayout.LayoutParams(dp(Size.round), dp(Size.round), Gravity.END or Gravity.CENTER_VERTICAL))
            }, lp(MATCH_PARENT, dp(Size.input)) { topMargin = dp(Space.s16) })
        }
        sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Look.sheet(this@AskActivity)
            setPadding(dp(Space.s24), 0, dp(Space.s24), dp(Space.s24))
            addView(handle, LinearLayout.LayoutParams(MATCH_PARENT, dp(Space.s32)))
            addView(head.view)
            addView(block, lp(weight = 1f))
            // The answer's focus ring reaches into this padding.
            clipChildren = false
            clipToPadding = false
        }
        head.title.id = View.generateViewId()
        menu.accessibilityTraversalAfter = head.title.id
        head.title.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        head.title.heading()
        question.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        // The sheet and its menu button move as one layer, so a growing sheet never leaves the button behind.
        pane = FrameLayout(this).apply {
            addView(sheet)
            addView(menu, FrameLayout.LayoutParams(dp(Size.round), dp(Size.round), Gravity.TOP or Gravity.END).apply { topMargin = dp(Space.s16); rightMargin = dp(Space.s16) })
        }
        return pane
    }

    private fun swipe(e: MotionEvent): Boolean {
        if (menu.visibility != View.VISIBLE) return false
        if (settling()) return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> swipeFrom = e.rawY
            MotionEvent.ACTION_MOVE -> if (swipeFrom >= 0 && swipeFrom - e.rawY >= dp(Space.s48)) {
                swipeFrom = -1f
                openHome()
            }
            else -> swipeFrom = -1f
        }
        return true
    }

    private fun openHome(page: MittenActivity.Page = MittenActivity.Page.HOME) {
        startActivity(MittenActivity.open(this, page), ActivityOptions.makeCustomAnimation(this, R.anim.mitten_rise, R.anim.mitten_fade).toBundle())
        finish()
    }

    // Only Mitten's own pages know the key, and only Try again's notification or page holds a nonce, so no other app can
    // open the sheet listening, with words in it, or starting a task.
    private fun fromApp(i: Intent?) {
        val nonce = i?.getStringExtra(EXTRA_RETRY)
        if (nonce != null) {
            // The agent's own tap in the shade must not start work; nothing is spent, so the user's own tap still works.
            if (!Agent.userTap()) {
                Log.i(TAG, "try again ignored right after injected input")
                return
            }
            val nid = i.getIntExtra(EXTRA_NOTIFICATION, -1)
            val prompt = i.getStringExtra(EXTRA_PROMPT).orEmpty()
            val source = RunSource.entries.firstOrNull { it.name == i.getStringExtra(EXTRA_SOURCE) }
            val r = Agent.Retry(prompt, i.getStringExtra(EXTRA_TEXT) ?: prompt, i.getStringExtra(EXTRA_ORIGIN), i.getBooleanExtra(EXTRA_TRUSTED, false), source, i.getStringExtra(EXTRA_DRAFT_ONLY)?.toBoolean(), i.getStringExtra(EXTRA_CLIENT))
            // Posted so it starts after onResume, as a task sent from an open sheet does. Each nonce starts one run; one that
            // couldn't start (busy, setup) keeps its nonce and its notification.
            if (prompt.isNotBlank()) sheet.post {
                if (!Prefs.takeRetry(this, nonce)) Log.i(TAG, "try again already used")
                else if (start(r)) Agent.cancel(this, nid)
                else Prefs.keepRetry(this, nonce)
            }
            return
        }
        if (i?.getStringExtra(EXTRA_APP) != MittenActivity.KEY) return
        when (i.getStringExtra(EXTRA_OPEN)) {
            OPEN_LISTEN -> if (!Agent.running && awake()) autoListen()
            OPEN_TYPE -> type(null, reply = i.getBooleanExtra(EXTRA_RESULT, false))
            OPEN_FILL -> type(i.getStringExtra(EXTRA_TEXT))
            OPEN_SHARED -> attach(Shared.Given(i.getStringExtra(EXTRA_TEXT).orEmpty()))
            OPEN_PHOTO -> handed?.let { handed = null; attach(Shared.Given(photo = it)) }
            OPEN_FAILED -> if (!Agent.running) {
                if (Checks.blocking(this) != null) setupFailed()
                else fail(Trouble.START, i.getStringExtra(EXTRA_TEXT) ?: ENGINE_LINE) { openHome(MittenActivity.Page.SETTINGS) }
            }
        }
    }

    private fun type(fill: String?, reply: Boolean = false) {
        if (Agent.running) return
        typed = true
        showResult = reply && showResult && Agent.repliable
        oops = false
        trouble = null
        fill?.let {
            field.setText(it)
            field.setSelection(field.text.length)
        }
        field.requestFocus()
        window.setSoftInputMode((window.attributes.softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_STATE.inv()) or WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        keysDue = !hasWindowFocus()
        keys()
    }

    private fun keys() = field.post { getSystemService(InputMethodManager::class.java).showSoftInput(field, 0) }

    // It never joins a task under way, nor words typed before it came: those wait in `draft`.
    private fun attach(given: Shared.Given) {
        if (Agent.running) {
            busy = true
            return
        }
        shared = given
        showResult = false
        oops = false
        trouble = null
        put("")
    }

    private fun letGo() {
        if (shared == null) return
        shared = null
        put(draft)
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
        if (on) Look.type(head.line, Type.text24, color = Look.ink) else Look.type(head.line, Type.text18, color = Look.soft)
    }

    // What the open question is about; an answer meant for one question must never land on the next.
    private fun approvalKey(): String = when {
        Agent.waiting -> "ask:" + Agent.question
        !Agent.running -> Agent.proposal()?.let { "rule:" + it.first }.orEmpty()
        else -> ""
    }

    private fun render() {
        if (isFinishing || left) return
        if (wasRunning && !Agent.running) {
            showResult = true
            justEnded = true
        }
        if (Agent.running) {
            hideArmed = false
            touched = false
            sheet.removeCallbacks(autoHide)
        }
        // Only a run that starts under an open sheet arms the stop guard; a sheet opened mid-run is opened to press stop.
        val justStarted = rendered && Agent.running && !wasRunning
        rendered = true
        wasRunning = Agent.running
        val running = Agent.running
        val dev = Prefs.showSteps(this)
        if (!running) {
            busy = false
            typingInRun = false
        } else if (shared != null) {
            letGo()
            busy = true
        }
        val proposal = if (!running) Agent.proposal() else null
        val memo = Agent.memory()
        var memoVisible = false
        var stepsVisible = false
        var stopVisible = false
        var approveVisible = false
        var resultVisible = false
        var fixVisible = false
        var goOnVisible = false
        var resting = false
        var chipList: List<Chip>? = null
        var slideLabel = ""
        var state: String
        loudLine(false)
        // TalkBack reading the title aloud while the mic is open would be heard as the task.
        head.title.accessibilityLiveRegion = if (listening) View.ACCESSIBILITY_LIVE_REGION_NONE else View.ACCESSIBILITY_LIVE_REGION_POLITE
        // A question outranks the mic for a task: words heard so far wait in the field, and the question has its own mic.
        if (Agent.waiting && listening && !answering) {
            val kept = heard
            stopMic()
            if (kept.isNotBlank() && field.text.isEmpty()) put(kept)
        }
        // A question answered or gone takes its voice and its mic with it.
        if (voiceKey.isNotEmpty() && approvalKey() != voiceKey) quietQuestion()
        val taskMic = listening && !answering
        when {
            taskMic -> {
                state = "listening"
                head.eye.mood = PebbleView.Mood.LISTENING
                voiceText.text = heard.ifBlank { "listening…" }
                voiceText.setTextColor(if (heard.isBlank()) Look.soft else Look.ink)
                // Listening for an addition mid-run, stop stays in reach.
                if (running) {
                    stopBtn.relabel("stop")
                    if (dev) {
                        steps.show(Agent.steps)
                        stepsVisible = true
                    }
                    stopVisible = true
                }
            }
            Agent.waiting -> {
                state = "waiting"
                head.eye.mood = PebbleView.Mood.ASKING
                head.title.say(Agent.title ?: "can i go ahead?")
                head.line.text = when {
                    judging -> "one moment…"
                    held == APPROVED -> "you said yes. say it again, or slide."
                    held != null -> Agent.choices.firstOrNull { it.first == held }?.let { "you said ${it.second}. say yes, or tap it." } ?: "i've stopped until you say."
                    answering -> "listening…"
                    else -> "i've stopped until you say."
                }
                if (answering) head.eye.mood = PebbleView.Mood.LISTENING
                question.answer(Agent.question, Weight.strong)
                val (icon, from) = origin()
                sourceIcon.setImageResource(icon)
                source.text = from
                slideLabel = "slide to say yes"
                yes.relabel("yes")
                deny.relabel(if (Agent.picking) "none of these" else if (Agent.choices.isEmpty()) "no, don't" else "cancel")
                approveVisible = true
            }
            memo != null && !running -> {
                state = "memo"
                head.eye.mood = PebbleView.Mood.ASKING
                head.title.say("remember this?")
                head.line.text = "i'll keep it for next time."
                memoVisible = true
            }
            running && Agent.turn != null -> {
                state = "turn"
                head.eye.mood = PebbleView.Mood.ASKING
                head.title.say("your turn.")
                loudLine(true)
                // Continue sits right under it, so the line is the step alone, in the agent's words.
                head.line.text = "${Agent.turn}."
                goOnVisible = true
                stopVisible = true
            }
            proposal != null -> {
                state = "proposal"
                head.eye.mood = PebbleView.Mood.ASKING
                head.title.say("run your rule?")
                head.line.text = "this just came in."
                val at = proposal.second.lastIndexOf("\n\n")
                question.answer(if (at < 0) proposal.second else proposal.second.substring(0, at), Weight.strong)
                sourceIcon.setImageResource(R.drawable.ic_bell)
                source.text = if (at < 0) "" else proposal.second.substring(at + 2)
                slideLabel = "slide to run it"
                yes.relabel("run it")
                deny.relabel("skip")
                approveVisible = true
            }
            running -> {
                state = "running"
                trouble = null
                head.eye.mood = PebbleView.Mood.WORKING
                val sending = Agent.sending?.takeIf { !Agent.stopped }
                head.title.say(if (Agent.stopped) "stopping…" else if (sending != null) "sending to ${sending.first} in ${NotifReply.CANCEL_MS / 1000} seconds." else if (busy) "still on this one." else "on it.")
                stopBtn.relabel(if (sending != null) "don't send" else "stop")
                head.line.text = when {
                    sending != null -> "“${sending.second}”"
                    busy -> "try again once “${Agent.task}” is done."
                    missed && Agent.inApp -> "i couldn't add that to the task. it's still below."
                    else -> "“${Agent.task}”"
                }
                if (dev) {
                    steps.show(Agent.steps)
                    stepsVisible = true
                }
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
                fixGo = troubleFix
            }
            showResult && Agent.result.isNotEmpty() -> {
                state = "result"
                answerShown()
                Agent.answerSeen(this)
                val stopped = Agent.outcome == RunOutcome.STOPPED
                val failed = Agent.outcome == RunOutcome.DIDNT_FINISH
                head.eye.mood = when {
                    Agent.resultOk -> PebbleView.Mood.HAPPY
                    failed -> PebbleView.Mood.SORRY
                    else -> PebbleView.Mood.IDLE
                }
                val back = Agent.handedBack
                head.title.say(when {
                    back != null -> "your turn."
                    Agent.end == Agent.End.GLANCE -> Agent.result
                    Agent.resultOk -> "done."
                    stopped -> "stopped."
                    else -> "i couldn't do it."
                })
                head.line.text = "“${Agent.task}”"
                val fresh = shownState != "result" || result.text.toString() != Agent.result
                result.answer(Agent.result)
                // With a movement method a TextView keeps its scroll across new text, so an answer would open where the
                // last one was scrolled to: blank when it's shorter.
                if (fresh) result.scrollTo(0, 0)
                resultVisible = Agent.end != Agent.End.GLANCE
                if (justEnded && Agent.resultOk && back == null && !hideArmed && !touched && !talkBack()) {
                    hideArmed = true
                    sheet.postDelayed(autoHide, HIDE_MS)
                }
                // Only recovery is offered under an answer. A stopped task starts over only if the user started it here; one that
                // couldn't be done can always be tried again. A Try again of a routine or rule is still that routine's or rule's run, so it isn't "mine".
                val mine = Agent.task == asked?.display && Agent.userTask
                chipList = if (stopped && mine) listOf(Chip("start over") { asked?.let { if (start(it)) submittedNow(it.display, voice = false, added = false) } }) else emptyList()
                val again = if (failed) Agent.logId?.let { Agent.retryFor(it) } else null
                if (again != null) {
                    fix.relabel(again.label)
                    fixGo = { if (again.tooOld) runCatching { startActivity(NewVersion.page()) }.onSuccess { finish() } else start(again) }
                    fixVisible = true
                }
                // The screen handed back is under the sheet, or in an app the user has since left.
                val open = back?.takeIf { it.isNotEmpty() }?.let { packageManager.getLaunchIntentForPackage(it) }
                if (open != null) {
                    fix.relabel("open ${Skills.label(this, back)}")
                    // Under the sheet the screen may sit in another app's task (a UPI app's PIN inside a shop's), which a
                    // launcher intent would cover with the app's home.
                    fixGo = {
                        if (MittenService.appBehind() != back) runCatching { startActivity(open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        finish()
                    }
                    fixVisible = true
                }
                resting = true
            }
            oops -> {
                state = "oops"
                head.eye.mood = PebbleView.Mood.IDLE
                head.title.say("didn't catch that.")
                head.line.text = "tap the mic and try again, or type it."
                resting = true
            }
            else -> {
                state = "idle"
                head.eye.mood = PebbleView.Mood.IDLE
                head.title.say(if (shared == null) "what\u00A0should i do?" else "what should i do with this?")
                head.line.text = "say it or type it. i'll use your apps for you."
                resting = true
            }
        }
        // A reading can run a minute, past the screen's timeout, and the screen going dark would close the sheet and stop it.
        if (Speaker.speaking) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // An answer being read out can be stopped from whatever the sheet shows next.
        if (Speaker.speaking && !running) {
            stopVisible = true
            stopBtn.relabel("stop reading")
        }
        head.eye.isClickable = Agent.waiting
        val replying = typed && state == "result"
        // The question in large text, the field over a small phone's keyboard, and the answer being replied to need his room more than he does.
        val brief = (cramped || replying) && !approveVisible
        val asking = approveVisible || memoVisible
        // Over a small phone's keyboard the quote and the field are all that fit, and all the user needs while typing.
        val bare = brief && shared != null && state == "idle"
        menu.visibility = if (resting && !bare) View.VISIBLE else View.GONE
        arrange()
        source.visibility = if (low && (large() || Agent.picking)) View.GONE else View.VISIBLE
        sourceIcon.visibility = source.visibility
        head.eye.visibility = if (brief || large() && (asking || low) || low && (asking || goOnVisible || shared != null)) View.GONE else View.VISIBLE
        head.line.visibility = if ((brief || shared != null) && state == "idle" || replying || low && asking && !judging && !answering && held == null) View.GONE else View.VISIBLE
        // On a phone held sideways it would push the question itself off the sheet.
        head.title.visibility = if (low && approveVisible) View.GONE else View.VISIBLE
        head.title.lead = !brief
        // Without him the title starts beside the menu button, which reaches this far past the sheet's padding.
        head.title.setPadding(0, 0, if (brief && resting) dp(Space.s16 + Size.round - Space.s24) + dp(Space.s8) else 0, 0)
        head.view.visibility = if (taskMic || bare) View.GONE else View.VISIBLE
        voice.visibility = if (taskMic) View.VISIBLE else View.GONE
        ripples.active = taskMic
        if (justStarted) stopShown = SystemClock.uptimeMillis()
        steps.visibility = if (stepsVisible) View.VISIBLE else View.GONE
        // The next run starts from an empty list, not from where the last one left off.
        if (!stepsVisible) steps.reset()
        steps.alpha = if (Agent.stopped) 0.45f else 1f
        stopBtn.visibility = if (stopVisible) View.VISIBLE else View.GONE
        renderStop()
        if (goOnVisible && goOn.visibility != View.VISIBLE) turnShown = SystemClock.uptimeMillis()
        goOn.visibility = if (goOnVisible) View.VISIBLE else View.GONE
        val key = approvalKey()
        if (approveVisible && (askCard.visibility != View.VISIBLE || approveFor != key)) {
            approveShown = System.currentTimeMillis()
            approveFor = key
            armed = slideLabel
            // Yes stays locked until the whole question has been on screen; the layout listener unlocks one that fits.
            readAll = false
            slide.locked = true
            slide.arm(slideLabel)
            readHint.visibility = View.GONE
            questionScroll.scrollTo(0, 0)
            question.requestLayout()
            if (Agent.waiting) sheet.post { askAloud(key) }
        }
        if (memo != null) {
            memoText.answer("“${memo.second}”" + (Agent.memoryReplaces(memo.first)?.let { "\ninstead of “$it”" } ?: ""), Weight.strong)
            val err = Agent.memoryError(memo.first)
            memoError.text = err.orEmpty()
            memoError.visibility = if (err == null) View.GONE else View.VISIBLE
        }
        // Every time the card comes back, even for the same offer, its buttons wait out the 700 ms again.
        // Also when a run ends under it: its buttons then drop into the spot stop just left.
        if (!memoVisible) memoFor = -1
        else if (memo?.first != memoFor || running != memoRunning) {
            memoFor = memo?.first ?: -1
            memoScroll.scrollTo(0, 0)
            memoRunning = running
            memoShown = SystemClock.uptimeMillis()
        }
        memoCard.visibility = if (memoVisible) View.VISIBLE else View.GONE
        memoButtons.visibility = memoCard.visibility
        askCard.visibility = if (approveVisible) View.VISIBLE else View.GONE
        val picks = if (approveVisible && Agent.waiting) Agent.choices else emptyList()
        if (picks != choicesShown) {
            choicesShown = picks
            choiceRow.removeAllViews()
            // Saving is a button, not a slide; the last choice is the primary one. A pick stacks one full-width button per option,
            // all alike, over "none of these".
            val stack = Agent.picking
            choiceRow.orientation = if (stack) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            picks.forEachIndexed { i, (answer, label) ->
                val b = button(label, if (stack || i == picks.lastIndex) Btn.PRIMARY else Btn.LINE) { choose(answer) }.apply { filterTouchesWhenObscured = true }
                choiceRow.addView(b, if (stack) lp { if (i > 0) topMargin = dp(Space.s12) } else lp(0, WRAP_CONTENT, 1f) { if (i > 0) marginStart = dp(Space.s12) })
            }
        }
        choiceScroll.visibility = if (picks.isEmpty()) View.GONE else View.VISIBLE
        // Four options in large text need more than the screen; the question gives up less than they do.
        val picking = picks.isNotEmpty() && Agent.picking
        (answers.layoutParams as LinearLayout.LayoutParams).weight = if (picking) 3f else 0f
        (askCard.layoutParams as LinearLayout.LayoutParams).weight = if (picking && low) 0f else 1f
        val slid = Agent.waiting && Agent.money
        slide.visibility = if (approveVisible && picks.isEmpty() && slid) View.VISIBLE else View.GONE
        yes.visibility = if (approveVisible && picks.isEmpty() && !slid) View.VISIBLE else View.GONE
        deny.visibility = askCard.visibility
        // Empty, its margin would still push everything under it down.
        answers.visibility = askCard.visibility
        resultBox.visibility = if (resultVisible) View.VISIBLE else View.GONE
        fix.visibility = if (fixVisible && !replying) View.VISIBLE else View.GONE
        // Mid-question the only useful controls are yes and no. Mid-run only stop shows, unless steps are shown: then the field
        // stays under stop, so more words can go to the built-in engine's run; Termux's can't take them.
        val inputOk = !(listening || approveVisible || memoVisible || running && (!Agent.inApp || !dev && !typingInRun))
        val talk = inputOk && resting && !typed && field.text.isEmpty() && shared == null
        inputRow.visibility = if (inputOk && !talk) View.VISIBLE else View.GONE
        talkRow.visibility = if (talk) View.VISIBLE else View.GONE
        quote.visibility = if (inputOk && shared != null) View.VISIBLE else View.GONE
        shared?.let {
            quoteText.say(it.text.take(QUOTED).replace(Regex("\\s+"), " ") + if (it.text.length > QUOTED) "…" else "")
            quoteCut.visibility = if (it.text.length > Shared.MAX) View.VISIBLE else View.GONE
            quoteText.visibility = if (it.photo == null) View.VISIBLE else View.GONE
            quotePhoto.visibility = if (it.photo == null) View.GONE else View.VISIBLE
        }
        shared?.photo.let {
            if (quotePhoto.tag !== it) {
                quotePhoto.tag = it
                quotePhoto.setImageBitmap(it?.let { p -> BitmapFactory.decodeByteArray(p, 0, p.size, BitmapFactory.Options().apply { inSampleSize = 4 }) })
            }
        }
        setChips(chipList)
        renderAction()
        if (state != shownState) {
            changed(shownState.isNotEmpty())
            // Out of touch mode the window would hand focus to the first focusable, the answer; it goes where the user acts next.
            if (!sheet.isInTouchMode) when (state) {
                "result", "oops", "idle" -> if (talk) talkMic.requestFocus() else field.requestFocus()
                "waiting", "proposal" -> if (slide.visibility == View.VISIBLE) slide.requestFocus() else yes.requestFocus()
            }
        }
        shownState = state
    }

    // A new state's block rises into place as it fades in, and a sheet that grows rises to its new height.
    // A sheet that shrinks drops at once: its window is only as tall as what it shows.
    private fun changed(animate: Boolean) {
        if (!animate || !ValueAnimator.areAnimatorsEnabled() || !sheet.isLaidOut) return
        val was = sheet.height
        block.animate().cancel()
        block.alpha = 0f
        block.translationY = dp(Motion.rise).toFloat()
        block.animate().alpha(1f).translationY(0f).setDuration(Motion.spring).setInterpolator(Motion.spring())
        sheet.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                sheet.viewTreeObserver.removeOnPreDrawListener(this)
                val grew = sheet.height - was
                if (grew <= 0) return true
                pane.animate().cancel()
                pane.translationY = grew.toFloat()
                // The sheet sits on the bottom edge; a spring's overshoot would show a gap under it.
                pane.animate().translationY(0f).setDuration(Motion.slow).setInterpolator(Motion.ease())
                return true
            }
        })
    }

    private fun arrange() {
        val way = if (low) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        if (answers.childCount > 0 && answers.orientation == way) return
        fun fill(into: LinearLayout, all: List<View>, top: (View) -> Float) {
            into.removeAllViews()
            into.orientation = way
            // Side by side the yes is on the right, as on every pair of buttons here.
            (if (low) all.reversed() else all).forEach { v ->
                into.addView(v, if (low) lp(0, WRAP_CONTENT, 1f) { topMargin = dp(top(all[0])); if (v !== all.last()) marginStart = dp(Space.s12) }
                    else lp(weight = if (v === choiceScroll) 1f else 0f) { topMargin = dp(top(v)) })
            }
        }
        fill(answers, listOf(slide, yes, choiceScroll, deny)) { if (it === deny) Space.s12 else 0f }
        fill(controls, listOf(goOn, stopBtn)) { if (it === goOn) Space.s24 else Space.s16 }
    }

    private fun checkRead() {
        val more = questionScroll.canScrollVertically(1)
        if (!more) readAll = true
        slide.locked = !readAll
        // Posted, because a change made during layout can leave the card at its old height.
        readHint.post { readHint.visibility = if (more && !low) View.VISIBLE else View.GONE }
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
        stopBtn.animate().alpha(1f).setStartDelay(left).setDuration(Motion.fast).setInterpolator(Motion.ease()).start()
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

    private fun setChips(list: List<Chip>?) {
        chipsWanted = !list.isNullOrEmpty()
        val key = list.orEmpty().joinToString("|") { it.label }
        if (key != chipsFor) {
            chipsFor = key
            chipRow.removeAllViews()
            list.orEmpty().forEach { c ->
                chipRow.addView(chip(c.label) { if (!settling()) c.go() }, LinearLayout.LayoutParams(WRAP_CONTENT, dp(Size.touch)).apply { marginEnd = dp(Space.s8) })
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
        // Both windows are unmeasured guesses; the log line below is there to tune them on a PIN-locked phone.
        val ok = awake && age < 2000 && sincePresent > 1500
        Log.i(TAG, "assist age=${age}ms sincePresent=${sincePresent}ms awake=$awake listen=$ok")
        return ok
    }

    private fun put(text: String) {
        restoring = true
        field.setText(text)
        field.setSelection(field.text.length)
        restoring = false
    }

    // cancel() leaves Google's recogniser recording for seconds; destroy() closes the mic.
    private fun stopMic() {
        sheet.removeCallbacks(opening)
        sheet.removeCallbacks(settle)
        settleAt = 0L
        sheet.removeCallbacks(quiet)
        recognizer?.destroy()
        recognizer = null
        if (listening && !answering) Agent.typing(false)
        listening = false
        answering = false
        spoken = ""
        part = ""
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

    private fun choose(answer: String) {
        if (System.currentTimeMillis() - approveShown < 700) return
        if (approvalKey() != approveFor) return render()
        if (!readAll) return
        Agent.sheet = Agent.Sheet(userOpened = false, close = closer)
        if (Agent.waiting) Agent.answer(this, answer)
        render()
    }

    // The user did their step: the run goes on from the screen under the sheet, so the sheet makes way for it.
    private fun carryOn() {
        // Like the slide, continue ignores a tap that lands while it is still arriving.
        if (settling() || SystemClock.uptimeMillis() - turnShown < 700) return
        if (Agent.turn == null) return render()
        Agent.carryOn()
        finish()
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

    private fun voiceOk(key: String) = Agent.waiting && approvalKey() == key && resumed && awake()

    private fun logVoice(line: String) {
        Log.i("mitten", line)
    }

    // Every question is read aloud, under the same rules as an answer (the speech switch, a silent ringer, a call, a run that
    // woke the phone), and then the mic opens for its answer; the buttons stay either way.
    private fun askAloud(key: String) {
        if (!voiceOk(key) || voiceKey == key) return
        voiceKey = key
        unclear = 0
        held = null
        heardAll = false
        sayThenHear(key, spokenQuestion(), question = true)
    }

    // A tap on the question or on me reads it again and listens again.
    private fun hearAgain() {
        if (!Agent.waiting || settling()) return
        Log.i("mitten", "the question again, on a tap")
        quietQuestion()
        askAloud(approvalKey())
        render()
    }

    private fun sayThenHear(key: String, text: String, question: Boolean = false, listen: Boolean = true) {
        if (!voiceOk(key) || !Features.SPEECH || !Prefs.speakAnswers(this)) return
        // TalkBack reads the sheet itself, and its words would be heard as the answer.
        if (getSystemService(AccessibilityManager::class.java).isTouchExplorationEnabled) return logVoice("question not read aloud, TalkBack reads it")
        Agent.questionQuiet(this)?.let { return logVoice("question not read aloud, $it") }
        Log.i("mitten", if (question) "reading the question aloud" else "saying a line about the question")
        holdMedia()
        asking = true
        Speaker.say(this, text, question = true, keep = listen) { said ->
            if (voiceKey != key) return@say
            asking = false
            if (!said) return@say logVoice("the question wasn't said to the end")
            if (question && Speaker.saysAll(text)) heardAll = true
            if (listen) hearAnswer(key) else letMediaGo()
        }
    }

    // Music or a video paused from the question until its answer, so nothing on the phone talks over it or answers it.
    private fun holdMedia() {
        if (media != null) return
        val req = android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(
            android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_ASSISTANT).setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build(),
        ).setOnAudioFocusChangeListener {}.build()
        media = req
        getSystemService(android.media.AudioManager::class.java).requestAudioFocus(req)
    }

    private fun letMediaGo() {
        media?.let { getSystemService(android.media.AudioManager::class.java).abandonAudioFocusRequest(it) }
        media = null
    }

    // What the question says, and its options or choices: the user hears what the buttons say.
    private fun spokenQuestion(): String {
        val q = Agent.question.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && it != "Allow?" }.joinToString(" ")
        val options = Agent.choices.map { it.second }
        return when {
            Agent.picking -> "$q ${spokenList(options)}?"
            // A call's heading says it short ("call Hiro Protagonist?"); its number and where it came from are on the sheet.
            options.isEmpty() -> "${Agent.title ?: q} $SAY_YES_NO"
            else -> "$q say ${spokenList(options + "cancel")}."
        }
    }

    private fun spokenList(items: List<String>) = if (items.size < 2) items.joinToString() else items.dropLast(1).joinToString(", ") + ", or " + items.last()

    // The line that asks for the answer now: the question, or the check on an answer heard once.
    private fun prompt(): String = held?.let { confirmLine(it) } ?: spokenQuestion()

    private fun confirmLine(answer: String) = if (answer == APPROVED) CONFIRM
        else Agent.choices.firstOrNull { it.first == answer }?.let { "${it.second}. is that the one? say yes or no." } ?: CONFIRM

    private fun hearAnswer(key: String) {
        if (!voiceOk(key) || listening) return
        // No permission dialog over a question; the buttons answer it.
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return logVoice("no mic for the answer: no permission")
        voiceService = googleRecognizer() ?: return logVoice("no mic for the answer: no recogniser")
        heard = ""
        spoken = ""
        part = ""
        answering = true
        listening = true
        startedAt = SystemClock.uptimeMillis()
        wordsAt = 0L
        postQuiet(QUIET_MS)
        Log.i("mitten", "listening for the answer")
        render()
        recognizer = session()
    }

    // The words and the question go to a model call, which says which option, yes, no or unclear; code never reads the words.
    private fun answerHeard(words: String) {
        val key = approvalKey()
        val why = when {
            !Agent.waiting -> "no question"
            judging -> "an answer is being judged"
            asking -> "the question is still being read"
            !voiceOk(key) -> "the sheet isn't in front"
            else -> null
        }
        if (why != null) return logVoice("heard words dropped: $why")
        voiceKey = key
        judging = true
        render()
        val checking = held
        val q = checking?.let { confirmLine(it) } ?: Agent.question
        val options = if (checking != null) emptyList() else Agent.choices.map { it.second }
        val ctx = applicationContext
        val from = SystemClock.uptimeMillis()
        Thread {
            val a = Heard.judge(ctx, q, options, words)
            runOnUiThread {
                judging = false
                Log.i("mitten", "voice answer judged in ${SystemClock.uptimeMillis() - from} ms")
                judged(key, a, checking)
            }
        }.start()
    }

    // A yes by voice to an order or a payment takes a second yes, said or slid: one heard yes from a TV or someone nearby never
    // spends money. A pick is said back and takes a yes too, since a send or call to that person follows it. A no or none of these
    // is answered at once; an unclear answer asks once more. In a run the user neither started nor watches, a yes or a pick is
    // only ever a tap, and so is a yes to a question too long to read out whole.
    private fun judged(key: String, a: Heard.Answer, checking: String?) {
        if (!voiceOk(key)) {
            Log.i("mitten", "voice answer dropped: the question or the sheet went away")
            return render()
        }
        Log.i("mitten", "voice answer: " + when (a) {
            Heard.Answer.Yes -> if (checking != null) "yes again" else "yes"
            Heard.Answer.No -> "no"
            Heard.Answer.Unclear -> "unclear"
            is Heard.Answer.Pick -> "option ${a.n}"
        })
        when {
            checking != null -> when (a) {
                Heard.Answer.Yes -> answerByVoice(checking)
                Heard.Answer.No -> if (checking == APPROVED) answerByVoice("denied") else {
                    held = null
                    tryAgain(key, "")
                }
                else -> tryAgain(key, ASK_AGAIN)
            }
            a == Heard.Answer.No -> answerByVoice("denied")
            a == Heard.Answer.Unclear -> tryAgain(key, ASK_AGAIN)
            a is Heard.Answer.Pick -> Agent.choices.getOrNull(a.n - 1)?.let { (answer, label) ->
                when {
                    !Agent.picking -> answerByVoice(answer)
                    Agent.alone() -> byHand(key, "$label is the ${ORDINALS.getOrElse(a.n - 1) { "" }} button. tap it to choose.", "a pick in a run nobody watches")
                    else -> {
                        held = answer
                        sayThenHear(key, confirmLine(answer))
                    }
                }
            } ?: tryAgain(key, ASK_AGAIN)
            Agent.alone() -> byHand(key, if (Agent.money) SLIDE_YES else TAP_YES, "a yes in a run nobody watches")
            !heardAll -> byHand(key, if (Agent.money) SLIDE_YES else TAP_YES, "a yes to a question too long to read out whole")
            !Agent.money -> answerByVoice(APPROVED)
            else -> {
                held = APPROVED
                sayThenHear(key, CONFIRM)
            }
        }
        render()
    }

    // Says how to answer by hand, then listens on, since a no still counts.
    private fun byHand(key: String, line: String, what: String) {
        Log.i("mitten", "left to the buttons: $what")
        sayThenHear(key, line)
    }

    // An unclear answer or a silence is asked once more; after that the buttons are left, and a tap on me asks again.
    private fun tryAgain(key: String, lead: String) {
        if (++unclear < 2) return sayThenHear(key, lead + prompt(), question = held == null)
        Log.i("mitten", "voice gives way to the buttons")
        held = null
        sayThenHear(key, GIVE_UP, listen = false)
    }

    private fun answerByVoice(answer: String) {
        if (wordsAt > 0) Log.i("mitten", "voice answer given ${SystemClock.uptimeMillis() - wordsAt} ms after the last words")
        letMediaGo()
        Agent.sheet = Agent.Sheet(userOpened = false, close = closer)
        Agent.answer(this, answer)
    }

    private fun quietQuestion() {
        if (answering) stopMic()
        if (asking) Speaker.stop(this)
        Speaker.cool()
        letMediaGo()
        asking = false
        voiceKey = ""
        judging = false
        unclear = 0
        held = null
        heardAll = false
    }

    // Debug builds only: the eval runner, with the shell's DUMP permission, says an answer the emulator's mic can't hear. It is
    // taken only while the mic is open for an answer, as a real one would be.
    private fun listenForTests() {
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE == 0 || ears != null) return
        val r = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val words = i.getStringExtra("words").orEmpty()
                Log.i("mitten", "heard ${words.length} chars from the eval runner")
                if (!answering) return logVoice("heard words dropped: the mic isn't open for an answer")
                stopMic()
                wordsAt = SystemClock.uptimeMillis()
                if (words.isNotBlank()) answerHeard(words)
            }
        }
        val f = android.content.IntentFilter("$packageName.HEARD")
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(r, f, Manifest.permission.DUMP, null, Context.RECEIVER_EXPORTED)
        else registerReceiver(r, f, Manifest.permission.DUMP, null)
        ears = r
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
        action.background = Look.pill(if (accent) Look.accent else Look.ink, dp(Radius.pill(Size.round)).toFloat())
        action.imageTintList = ColorStateList.valueOf(if (accent) Look.face else Look.paper)
        action.contentDescription = when {
            typed -> "send"
            listening -> "stop listening"
            else -> "talk"
        }
        field.hint = when {
            listening -> "or type it…"
            Agent.running -> "add to this task…"
            large() -> "ask me…"
            else -> "ask me anything…"
        }
        chips.visibility = if (chipsWanted && !typed) View.VISIBLE else View.GONE
    }

    private fun googleRecognizer(): ComponentName? =
        packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
            .map { it.serviceInfo }
            .filter { !Gate.mitten(it.packageName) }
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
        // The mic would hear the answer being read out as the next task.
        Speaker.stop(this)
        stopMic()
        voiceService = service
        heard = ""
        oops = false
        if (!Agent.running) showResult = false
        trouble = null
        listening = true
        heardInRun = Agent.running
        Agent.typing(Agent.running)
        startedAt = SystemClock.uptimeMillis()
        wordsAt = 0L
        postQuiet(QUIET_MS)
        render()
        // The mic opens once the chime is over, so it never hears it.
        val chime = Chimes.play(this, Chimes.Chime.LISTEN)
        if (chime == 0L) recognizer = session() else sheet.postDelayed(opening, chime)
    }

    private val opening = Runnable { if (listening && recognizer == null) recognizer = session() }

    private var voiceService: ComponentName? = null
    // The words of the sentence being said now, not yet final.
    private var part = ""
    private val quiet = Runnable { if (listening && join(spoken, part).isBlank()) nothingHeard(SpeechRecognizer.ERROR_SPEECH_TIMEOUT) }

    private fun session(): SpeechRecognizer? {
        val service = voiceService ?: return null
        val r = SpeechRecognizer.createSpeechRecognizer(this, service)
        r.setRecognitionListener(Hearing(r))
        r.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName),
        )
        return r
    }

    // Google's recogniser takes one sentence and refuses a second session alongside it, so each sentence gets a fresh one.
    private fun next() {
        recognizer?.destroy()
        recognizer = session()
    }

    private fun postQuiet(ms: Long) {
        quietAt = SystemClock.uptimeMillis() + ms
        sheet.removeCallbacks(quiet)
        sheet.postDelayed(quiet, ms)
    }

    // A voice starting holds off sending, or turning to typing, until its words show up. Noise is loud too, so holds stop
    // MAX_HOLD_MS after the last words (or the typing deadline), and steady music or traffic can't keep the mic open.
    private fun hold() {
        val now = SystemClock.uptimeMillis()
        if (join(spoken, part).isBlank()) {
            if (quietAt - now in 0..HOLD_MS && now - startedAt < QUIET_MS + MAX_HOLD_MS) postQuiet(HOLD_MS)
        } else if (settleAt - now in 0..HOLD_MS && now - wordsAt < MAX_HOLD_MS) waitOut(HOLD_MS)
    }

    private fun waitOut(ms: Long) {
        settleAt = SystemClock.uptimeMillis() + ms
        sheet.removeCallbacks(settle)
        sheet.postDelayed(settle, ms)
    }

    private inner class Hearing(val me: SpeechRecognizer) : RecognitionListener {
        private fun mine() = listening && me === recognizer
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {
            if (mine()) hold()
        }
        override fun onRmsChanged(rmsdB: Float) {
            if (!mine()) return
            hear(rmsdB)
            // Google's level jumps within a fifth of a second of a voice, a second before it reports speech or words.
            if (rmsdB >= LOUD) hold()
        }
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
        override fun onPartialResults(partial: Bundle?) {
            if (!mine()) return
            val w = words(partial)?.takeIf { it.isNotBlank() } ?: return
            sheet.removeCallbacks(settle)
            settleAt = 0L
            sheet.removeCallbacks(quiet)
            wordsAt = SystemClock.uptimeMillis()
            if (Agent.running && !answering) Agent.typing(true)
            part = w
            heard = join(spoken, part)
            render()
        }
        override fun onResults(results: Bundle?) {
            if (!mine()) return
            spoken = join(spoken, words(results)?.takeIf { it.isNotBlank() } ?: part)
            part = ""
            heard = spoken
            wordsAt = SystemClock.uptimeMillis()
            Log.i(TAG, "sentence ended, ${spoken.length} chars so far")
            // An answer is a word or two, so it needs no pause for a next sentence.
            if (answering && spoken.isNotBlank()) return doneListening()
            next()
            if (spoken.isNotBlank()) {
                hear(-2f)
                waitOut(PAUSE_MS)
                if (!heardInRun && !Agent.running && shared == null) early(spoken)
            }
            render()
        }
        override fun onError(error: Int) {
            if (!mine()) return
            Log.i(TAG, "mic error $error, heard ${join(spoken, part).length} chars")
            if (part.isNotBlank()) {
                spoken = join(spoken, part)
                part = ""
            }
            if (error !in AGAIN) {
                recognizer?.destroy()
                recognizer = null
                if (spoken.isBlank()) return nothingHeard(error)
                return waitOut((settleAt - SystemClock.uptimeMillis()).coerceAtLeast(0))
            }
            // Silence or noise: keep listening until the pause after the last sentence, or the quiet before the first, runs out.
            if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) {
                recognizer?.destroy()
                recognizer = null
                sheet.postDelayed({ if (listening && recognizer == null) next() }, 150)
            } else next()
            if (spoken.isNotBlank() && settleAt == 0L) waitOut(PAUSE_MS)
        }
    }

    // A one-step request needs no pause for a next sentence: once its instant pick is back and nothing more was said, it goes.
    private fun early(said: String) = Instant.prefetch(applicationContext, said) { pick ->
        if (pick != null) sheet.post {
            if (listening && !answering && spoken == said && part.isBlank()) {
                Log.i(TAG, "instant pick back before the pause ended; sending now")
                sheet.removeCallbacks(settle)
                settleAt = 0L
                doneListening()
            }
        }
    }

    private fun join(a: String, b: String) = listOf(a, b).filter { it.isNotBlank() }.joinToString(" ") { it.trim() }

    private fun hear(rmsDb: Float) {
        head.eye.hear(rmsDb)
        voiceEye.hear(rmsDb)
        ripples.hear(rmsDb)
    }

    private fun doneListening() {
        if (!listening) return
        if (answering) {
            val words = join(spoken, part)
            stopMic()
            return if (words.isBlank()) render() else answerHeard(words)
        }
        val said = join(spoken, part)
        val inRun = heardInRun
        Log.i(TAG, "done listening, ${said.length} chars")
        stopMic()
        if (said.isBlank()) return nothingHeard(SpeechRecognizer.ERROR_NO_MATCH)
        if (inRun && !Agent.running) {
            put(said)
            return render()
        }
        field.setText(said)
        // A mic left open in a pocket must not start a run on its own.
        if (awake() && resumed) send(said, voice = true) else render()
    }

    // Silence turns the sheet to typing; a mic that failed says so.
    private fun nothingHeard(error: Int) {
        // Silence to a question isn't an answer: it is asked once more, and its buttons stay.
        if (answering) {
            Log.i("mitten", "no answer heard by voice (mic $error)")
            stopMic()
            tryAgain(voiceKey, STILL_HERE)
            return render()
        }
        stopMic()
        if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
            if (awake() && resumed) return typeInstead()
        } else oops = true
        render()
    }

    private fun typeInstead() {
        val said = join(spoken, part)
        stopMic()
        if (said.isNotBlank() && field.text.isEmpty()) put(said)
        render()
        if (!Agent.running) return type(null)
        typingInRun = true
        render()
        field.requestFocus()
        keys()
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

    private fun send(text: String, voice: Boolean = false) {
        val prompt = text.trim()
        if (prompt.isEmpty()) return
        typed = false
        if (listening) stopMic()
        // Mid-run, the words join the task under way; the model reads them before its next step.
        if (Agent.running && shared == null) {
            if (!Agent.follow(this, prompt)) {
                missed = true
                return render()
            }
            Agent.typing(false)
            submittedNow(prompt, voice, added = true)
            sentAt = SystemClock.uptimeMillis()
            draft = ""
            field.setText("")
            hideKeyboard()
            render()
            return
        }
        // Only words sent from the field clear it; a Try again leaves the user's draft alone.
        val r = Agent.Retry(shared?.let { Shared.prompt(prompt, it.text, it.photo != null) } ?: prompt, prompt, null, interactive = true)
        if (start(r)) {
            submittedNow(prompt, voice, added = false)
            clearSent(r)
        }
    }

    // Only the length of what was sent: the words themselves never go to analytics.
    private fun submittedNow(prompt: String, voice: Boolean, added: Boolean) {
        submitted = true
        Analytics.capture("sheet_submitted", "from" to openedFrom, "mode" to if (voice) "voice" else "typed", "chars" to prompt.length,
            "added_to_run" to added, "ms_to_submit" to openedAt.takeIf { it > 0 }?.let { SystemClock.elapsedRealtime() - it })
    }

    private fun from(i: Intent?) = when {
        fromAssistant(i) -> "assistant"
        i?.getStringExtra(EXTRA_RETRY) != null -> "retry"
        i?.getBooleanExtra(EXTRA_ROSE, false) == true -> "answer_rose"
        i?.getBooleanExtra(EXTRA_RESULT, false) == true -> "answer"
        i?.getStringExtra(EXTRA_APP) == MittenActivity.KEY -> if (i.getStringExtra(EXTRA_OPEN) in setOf(OPEN_SHARED, OPEN_PHOTO)) "share" else "app"
        else -> "other"
    }

    private fun clearSent(r: Agent.Retry) {
        if (field.text.toString().trim() != r.display.trim()) return
        if (Shared.attached(r.prompt)) return put(draft)
        draft = ""
        field.setText("")
    }

    // After a permission dialog, a task that was typed is still in the field; a Try again's never is.
    private fun startPending(p: Agent.Retry) {
        if (start(p) && p.origin == null && p.interactive) clearSent(p)
    }

    // A task typed here, or a Try again: a rule's or routine's run comes back with its own words, origin and trust,
    // and only "watched" changes, since the user is here to see it.
    private fun start(r: Agent.Retry): Boolean {
        val prompt = r.prompt
        val task = r.display.trim().ifEmpty { prompt }
        // A Try again while another task runs must not join it as added words: the sheet says it has to wait.
        if (Agent.running) {
            hideKeyboard()
            busy = true
            render()
            return false
        }
        val at = SystemClock.elapsedRealtime()
        if (listening) stopMic()
        if (Checks.blocking(this) != null) {
            hideKeyboard()
            setupFailed()
            render()
            return false
        }
        if (!Prefs.inApp(this) && checkSelfPermission(Agent.RUN_PERMISSION) != PackageManager.PERMISSION_GRANTED) {
            pendingPrompt = r
            requestPermissions(arrayOf(Agent.RUN_PERMISSION), REQ_RUN)
            return false
        }
        // Android 13+ hides the Stop button and every question until notifications are allowed.
        // The run waits for the answer, so the permission dialog never sits over a screen the agent is driving.
        if (!askedNotify && Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            askedNotify = true
            pendingPrompt = r
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFY)
            return false
        }
        AgentLoop.submitAt = at
        val kept = shared
        shared = null
        val error = Agent.run(this, prompt, task, interactive = r.interactive, origin = r.origin, watched = true, from = r.source, draftOnly = r.draftOnly, client = r.client, photo = kept?.photo)
        if (error != null) {
            shared = kept
            Log.w(TAG, "could not start: $error")
            hideKeyboard()
            if (Checks.blocking(this) != null) setupFailed()
            else if (SelfSetup.running) fail(Trouble.START, "i'm still setting myself up. try again in a moment.", { !SelfSetup.running })
            else fail(Trouble.START, ENGINE_LINE) { openHome(MittenActivity.Page.SETTINGS) }
            render()
            return false
        }
        // A photo is gone once its run is over, so there is nothing to start over with.
        asked = r.takeIf { kept?.photo == null }
        trouble = null
        submitted = true
        Agent.sheet = Agent.Sheet(userOpened = false, close = closer)
        sentAt = SystemClock.uptimeMillis()
        hideKeyboard()
        oops = false
        render()
        return true
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
        when (requestCode) {
            REQ_RUN -> {
                val p = pendingPrompt ?: return
                pendingPrompt = null
                if (granted) {
                    startPending(p)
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
                startPending(p)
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
        const val EXTRA_ENDED = "ended"
        private const val ROSE_GUARD_MS = 700L
        private const val EXTRA_APP = "app"
        private const val EXTRA_OPEN = "open"
        private const val EXTRA_TEXT = "text"
        private const val EXTRA_RETRY = "retry"
        private const val EXTRA_PROMPT = "prompt"
        private const val EXTRA_ORIGIN = "origin"
        private const val EXTRA_TRUSTED = "trusted"
        private const val EXTRA_SOURCE = "source"
        private const val EXTRA_DRAFT_ONLY = "draft_only"
        private const val EXTRA_CLIENT = "client"
        private const val EXTRA_NOTIFICATION = "notification"
        const val OPEN_LISTEN = "listen"
        const val OPEN_TYPE = "type"
        const val OPEN_FILL = "fill"
        const val OPEN_FAILED = "failed"
        const val OPEN_SHARED = "shared"
        private const val OPEN_PHOTO = "photo"
        // More than its three lines hold on any phone, so TalkBack never reads out a whole article.
        private const val QUOTED = 300
        private const val SETUP_LINE = "i can't see your screen yet. it takes a minute to fix."
        private const val ENGINE_LINE = "my engine isn't answering."
        private const val SAY_YES_NO = "say yes or no."
        private const val CONFIRM = "you said yes. to be sure, say yes again."
        private const val ASK_AGAIN = "i didn't catch that. "
        private const val STILL_HERE = "i'm listening. "
        private const val SLIDE_YES = "to say yes, slide the big button."
        private const val TAP_YES = "to say yes, tap yes."
        private const val GIVE_UP = "use the buttons, or tap me to hear it again."
        private const val APPROVED = "approved"
        private val ORDINALS = listOf("first", "second", "third", "fourth")
        private const val TAG = "AskActivity"
        // Quiet after a sentence before it is sent; Google's recogniser has already waited about 1.2 s (measured on the Oppo) to end it.
        private const val PAUSE_MS = 2000L
        // A voice starting again holds the send this long, until its first words show up (about 2 s later on the Oppo).
        private const val HOLD_MS = 2500L
        // Google's level for a voice at arm's length is 8 to 10; room noise stays under 6.
        private const val LOUD = 7.5f
        // Silence before the first word, after which the sheet turns to typing.
        private const val QUIET_MS = 8000L
        private const val MAX_HOLD_MS = 6000L
        private val AGAIN = setOf(SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT, SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
        private const val REQ_RUN = 2
        private const val REQ_MIC = 3
        private const val REQ_NOTIFY = 4

        // The last task typed or said here, so "start over" is offered only for a run the user started.
        @Volatile
        private var asked: Agent.Retry? = null

        // Agent.show() reads this from service threads.
        private val sheets = java.util.concurrent.CopyOnWriteArrayList<AskActivity>()

        // A shared photo on its way to the sheet; an intent can't carry one.
        private var handed: ByteArray? = null

        // The field's text while no sheet shows it.
        private var draft = ""

        // Whether the sheet is on screen, which Agent.sheet can't tell: Mitten's own pages set that too.
        @Volatile
        var showing = false
            private set

        // On screen and staying: a sheet finishing or being rebuilt can't show what comes next, so a new one must open.
        fun open() = showing && sheets.any { it.resumed && !it.isFinishing && !it.left && !it.isChangingConfigurations }

        // Whether the user is saying or typing something in the open sheet.
        fun writing() = open() && (sheets.any { it.listening || it.field.text.isNotEmpty() } || MittenService.keyboardShown())

        fun leave() = sheets.forEach {
            it.left = true
            it.runOnUiThread { it.finish() }
        }

        @Volatile
        var resumedAt = 0L
            private set
        private const val STATE_RESULT = "result"
        // The whole head over the field, with Android's text at its largest.
        private const val HEAD_ROOM = 410f
        private const val HIDE_MS = 5_000L
        private const val HIDE_POLL_MS = 1_000L
        private const val STATE_RUNNING = "running"
        private const val STATE_REPLAY = "replay"
        private const val STATE_SHARED = "shared"
        private const val STATE_FIELD = "field"

        fun open(ctx: Context, how: String, text: String? = null): Intent = Intent(ctx, AskActivity::class.java)
            .putExtra(EXTRA_APP, MittenActivity.KEY).putExtra(EXTRA_OPEN, how).putExtra(EXTRA_TEXT, text)

        fun open(ctx: Context, photo: ByteArray): Intent = open(ctx, OPEN_PHOTO).also { handed = photo }

        fun look(ctx: Context): Intent = Intent(ctx, AskActivity::class.java)

        // The task goes in the intent, so Try again works even after this app was restarted; the nonce keeps other apps from starting a task this way.
        fun retry(ctx: Context, r: Agent.Retry, notification: Int = -1): Intent = if (r.tooOld) NewVersion.page() else Intent(ctx, AskActivity::class.java)
            .putExtra(EXTRA_RETRY, Prefs.retryNonce(ctx)).putExtra(EXTRA_PROMPT, r.prompt).putExtra(EXTRA_TEXT, r.display)
            .putExtra(EXTRA_ORIGIN, r.origin).putExtra(EXTRA_TRUSTED, r.interactive).putExtra(EXTRA_SOURCE, r.source?.name).putExtra(EXTRA_DRAFT_ONLY, r.draftOnly?.toString()).putExtra(EXTRA_CLIENT, r.client).putExtra(EXTRA_NOTIFICATION, notification)
    }
}
