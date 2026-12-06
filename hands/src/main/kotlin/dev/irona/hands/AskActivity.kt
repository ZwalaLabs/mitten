package dev.irona.hands

import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class AskActivity : Activity() {
    private lateinit var eye: PebbleView
    private lateinit var title: TextView
    private lateinit var subtitle: TextView
    private lateinit var stepRow: LinearLayout
    private lateinit var step: TextView
    private lateinit var stopBtn: TextView
    private lateinit var approveRow: LinearLayout
    private lateinit var chips: View
    private lateinit var field: EditText
    private lateinit var action: ImageButton
    private lateinit var inputRow: View

    private var recognizer: SpeechRecognizer? = null
    private var listening = false
    private var heard = ""
    private var oops = false
    private var showResult = false
    private var wasRunning = false
    private var pendingPrompt: String? = null
    private var askedNotify = false
    private var pendingListen = false
    private var approveShown = 0L
    private var stopShown = 0L
    private var rendered = false
    private var approveFor: CharSequence = ""
    private var assisted = false
    private var resumed = false

    private val closer = { runOnUiThread { finish() } }

    private fun dp(v: Float) = Look.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setLayout(MATCH_PARENT, WRAP_CONTENT)
        window.setGravity(Gravity.BOTTOM)
        setFinishOnTouchOutside(true)
        setContentView(build())
        showResult = intent?.getBooleanExtra(EXTRA_RESULT, false) == true
        wasRunning = Agent.running
        assisted = fromAssistant(intent)
        if (savedInstanceState == null && assisted && !Agent.running && fresh(intent)) listen()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent?.hasExtra(EXTRA_RESULT) == true) showResult = intent.getBooleanExtra(EXTRA_RESULT, false)
        assisted = fromAssistant(intent)
        if (assisted && !Agent.running && fresh(intent)) listen()
        render()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        Agent.onChange = { runOnUiThread { render() } }
        Agent.sheet = Agent.Sheet(userOpened = Agent.running, close = closer)
        render()
    }

    override fun onPause() {
        super.onPause()
        Agent.onChange = null
        Agent.sheet = null
        resumed = false
        rendered = false
        stopMic()
    }

    override fun onStop() {
        super.onStop()
        if (assisted && !awake() && !Agent.running && !Agent.waiting && Agent.proposal() == null) finish()
    }

    override fun onDestroy() {
        stopMic()
        super.onDestroy()
    }

    private fun build(): View {
        eye = PebbleView(this)
        title = TextView(this).apply {
            textSize = 24f
            setTextColor(Look.ink)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            letterSpacing = -0.01f
        }
        subtitle = TextView(this).apply {
            textSize = 15f
            setTextColor(Look.soft)
            setLineSpacing(0f, 1.18f)
            maxLines = 8
            movementMethod = android.text.method.ScrollingMovementMethod()
            setPadding(0, dp(4f), 0, 0)
        }
        val words = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(title)
            addView(subtitle)
        }
        val head = LinearLayout(this).apply {
            gravity = Gravity.TOP
            addView(eye, LinearLayout.LayoutParams(dp(76f), dp(76f)).apply { marginEnd = dp(14f) })
            addView(words, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { topMargin = dp(10f) })
        }

        step = TextView(this).apply {
            textSize = 13f
            setTextColor(Look.soft)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val dot = View(this).apply { background = Look.pill(Look.accent, dp(4f).toFloat()) }
        stopBtn = button("stop", filled = false) {
            // Stop takes the mic's place when a spoken task starts, so a tap meant for the mic must not end the run.
            if (SystemClock.uptimeMillis() - stopShown >= 1500) { Agent.stop(this); render() }
        }
        stepRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(dot, LinearLayout.LayoutParams(dp(8f), dp(8f)).apply { marginEnd = dp(10f) })
            addView(step, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(stopBtn)
        }

        approveRow = LinearLayout(this).apply {
            addView(button("yes, go ahead", filled = true) { decide(true) }, LinearLayout.LayoutParams(0, dp(48f), 1f).apply { marginEnd = dp(10f) })
            addView(button("no", filled = false) { decide(false) }, LinearLayout.LayoutParams(0, dp(48f), 1f))
        }

        val chipRow = LinearLayout(this)
        listOf("turn on wi-fi", "read my notifications", "set an alarm for 7 am", "what's my battery at?").forEach { s ->
            chipRow.addView(chip(s) { send(s) }, LinearLayout.LayoutParams(WRAP_CONTENT, dp(38f)).apply { marginEnd = dp(8f) })
        }
        chips = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            addView(chipRow)
        }

        field = EditText(this).apply {
            hint = "ask me anything…"
            textSize = 16f
            setTextColor(Look.ink)
            setHintTextColor(Look.soft)
            background = null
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
                override fun afterTextChanged(s: Editable?) = renderAction()
            })
        }
        action = ImageButton(this).apply {
            scaleType = android.widget.ImageView.ScaleType.CENTER
            setOnClickListener {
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
            addView(field, LinearLayout.LayoutParams(0, dp(44f), 1f))
            addView(action, LinearLayout.LayoutParams(dp(44f), dp(44f)))
        }

        val grabber = View(this).apply { background = Look.pill(Look.line, dp(2f).toFloat()) }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Look.sheet(this@AskActivity)
            setPadding(dp(22f), dp(10f), dp(22f), dp(22f))
            addView(grabber, LinearLayout.LayoutParams(dp(36f), dp(4f)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(14f) })
            addView(head)
            addView(stepRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(18f) })
            addView(approveRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(18f) })
            addView(chips, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(20f) })
            addView(input, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(16f) })
        }
    }

    private fun button(label: String, filled: Boolean, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 15f
        gravity = Gravity.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(if (filled) Look.white else Look.ink)
        background = if (filled) Look.pill(Look.ink, dp(24f).toFloat()) else Look.pill(0, dp(24f).toFloat(), dp(1.5f), Look.ink)
        setPadding(dp(18f), dp(8f), dp(18f), dp(8f))
        // A hardware Enter that sends a task would otherwise land on stop or yes once focus moves off the hidden text box.
        isFocusable = false
        setOnClickListener { onClick() }
    }

    private fun chip(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 14f
        gravity = Gravity.CENTER
        setTextColor(Look.ink)
        background = Look.pill(0, dp(19f).toFloat(), dp(1f), Look.line)
        setPadding(dp(16f), 0, dp(16f), 0)
        setOnClickListener { onClick() }
    }

    private fun render() {
        if (wasRunning && !Agent.running) showResult = true
        // Only a run that starts under an open sheet arms the stop guard; a sheet opened mid-run is opened to press stop.
        val justStarted = rendered && Agent.running && !wasRunning
        rendered = true
        wasRunning = Agent.running
        val running = Agent.running
        var stepVisible = false
        var approveVisible = false
        var chipsVisible = false
        when {
            listening -> {
                eye.mood = PebbleView.Mood.LISTENING
                title.text = "listening…"
                subtitle.text = heard.ifBlank { "go ahead, i'm all ears." }
            }
            Agent.waiting -> {
                eye.mood = PebbleView.Mood.ASKING
                title.text = "can i go ahead?"
                subtitle.text = Agent.question
                approveVisible = true
            }
            !running && Agent.proposal() != null -> {
                eye.mood = PebbleView.Mood.ASKING
                title.text = "run your rule?"
                subtitle.text = Agent.proposal()?.second.orEmpty()
                approveVisible = true
            }
            running -> {
                eye.mood = PebbleView.Mood.WORKING
                title.text = if (Agent.stopped) "stopping…" else "on it."
                subtitle.text = "“${Agent.task}”"
                step.text = Agent.step.ifBlank { "getting started" }
                stepVisible = !Agent.stopped
            }
            showResult && Agent.result.isNotEmpty() -> {
                eye.mood = if (Agent.resultOk) PebbleView.Mood.HAPPY else PebbleView.Mood.IDLE
                title.text = when {
                    Agent.resultOk -> "done."
                    Agent.result.startsWith("Stopped") -> "stopped."
                    else -> "that didn't finish."
                }
                subtitle.text = Agent.result
            }
            oops -> {
                eye.mood = PebbleView.Mood.IDLE
                title.text = "didn't catch that."
                subtitle.text = "tap the mic and try again, or type it."
                chipsVisible = true
            }
            else -> {
                eye.mood = PebbleView.Mood.IDLE
                title.text = "what should i do?"
                subtitle.text = "say it or type it. i'll use your apps for you."
                chipsVisible = true
            }
        }
        if (justStarted) stopShown = SystemClock.uptimeMillis()
        stepRow.visibility = if (stepVisible) View.VISIBLE else View.GONE
        if (approveVisible && (approveRow.visibility != View.VISIBLE || approveFor != subtitle.text)) {
            approveShown = System.currentTimeMillis()
            approveFor = subtitle.text
        }
        approveRow.visibility = if (approveVisible) View.VISIBLE else View.GONE
        // Mid-run or mid-question the only useful controls are stop and yes/no; a new task here would just be refused.
        inputRow.visibility = if ((running || approveVisible) && !listening) View.GONE else View.VISIBLE
        chips.visibility = if (chipsVisible) View.VISIBLE else View.GONE
        renderAction()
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
        // The user has just seen the sheet, so the agent's next tap need not wait for them to read it.
        Agent.sheet = Agent.Sheet(userOpened = false, close = closer)
        if (Agent.waiting) Agent.answer(if (yes) "approved" else "denied")
        else Agent.proposal()?.let { Agent.decide(this, it.first, yes) }
        render()
    }

    private fun renderAction() {
        val typed = field.text.isNotBlank()
        action.setImageResource(if (typed) R.drawable.ic_send else R.drawable.ic_mic)
        val accent = !typed && !listening
        action.background = Look.pill(if (accent) Look.accent else Look.ink, dp(22f).toFloat())
        action.imageTintList = android.content.res.ColorStateList.valueOf(if (accent) Look.ink else Look.white)
    }

    private fun googleRecognizer(): ComponentName? =
        packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
            .map { it.serviceInfo }
            .filter { it.packageName != packageName }
            .sortedByDescending { it.packageName == VoiceRecognizer.GOOGLE }
            .firstOrNull()
            ?.let { ComponentName(it.packageName, it.name) }

    private fun listen() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingListen = true
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            return
        }
        val service = googleRecognizer()
        if (service == null) {
            Toast.makeText(this, "No speech recogniser on this phone", Toast.LENGTH_SHORT).show()
            return
        }
        hideKeyboard()
        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this, service).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) = eye.hear(rmsdB)
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
                override fun onPartialResults(partial: Bundle?) {
                    words(partial)?.let { heard = it; render() }
                }
                override fun onResults(results: Bundle?) {
                    listening = false
                    val said = words(results).orEmpty().ifBlank { heard }
                    eye.hear(-2f)
                    if (said.isBlank()) { oops = true; render(); return }
                    field.setText(said)
                    // A mic left open in a pocket must not start a run on its own.
                    if (awake() && resumed) send(said) else render()
                }
                override fun onError(error: Int) {
                    listening = false
                    eye.hear(-2f)
                    oops = true
                    render()
                }
            })
        }
        heard = ""
        oops = false
        showResult = false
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

    private fun hideKeyboard() {
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(field.windowToken, 0)
    }

    private fun send(text: String) {
        val prompt = text.trim()
        if (prompt.isEmpty()) return
        if (listening) stopMic()
        if (checkSelfPermission(Agent.RUN_PERMISSION) != PackageManager.PERMISSION_GRANTED) {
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
        val error = Agent.run(this, prompt, prompt, interactive = true)
        if (error != null) {
            Toast.makeText(this, "Could not start the agent: $error", Toast.LENGTH_LONG).show()
            render()
            return
        }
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
                if (granted) send(p) else Toast.makeText(this, "Termux permission is needed to run the agent", Toast.LENGTH_LONG).show()
            }
            REQ_NOTIFY -> {
                val p = pendingPrompt ?: return
                pendingPrompt = null
                send(p)
            }
            REQ_MIC -> {
                if (pendingListen && granted) listen()
                pendingListen = false
            }
        }
    }

    companion object {
        const val EXTRA_RESULT = "result"
        const val EXTRA_KEY = "key"
        const val EXTRA_AT = "at"
        private const val TAG = "AskActivity"
        private const val REQ_RUN = 2
        private const val REQ_MIC = 3
        private const val REQ_NOTIFY = 4
    }
}
