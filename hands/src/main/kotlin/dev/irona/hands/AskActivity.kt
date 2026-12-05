package dev.irona.hands

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.Editable
import android.text.TextWatcher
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
    private lateinit var eye: EyeView
    private lateinit var title: TextView
    private lateinit var subtitle: TextView
    private lateinit var stepRow: LinearLayout
    private lateinit var step: TextView
    private lateinit var stopBtn: TextView
    private lateinit var approveRow: LinearLayout
    private lateinit var chips: View
    private lateinit var field: EditText
    private lateinit var action: ImageButton

    private var recognizer: SpeechRecognizer? = null
    private var listening = false
    private var heard = ""
    private var oops = false
    private var showResult = false
    private var wasRunning = false
    private var pendingPrompt: String? = null
    private var pendingListen = false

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
        if (savedInstanceState == null && intent?.action == Intent.ACTION_ASSIST && !Agent.running) listen()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        showResult = intent?.getBooleanExtra(EXTRA_RESULT, false) == true
        if (intent?.action == Intent.ACTION_ASSIST && !Agent.running) listen()
        render()
    }

    override fun onResume() {
        super.onResume()
        Agent.onChange = { runOnUiThread { render() } }
        Agent.sheet = Agent.Sheet(userOpened = Agent.running, close = closer)
        render()
    }

    override fun onPause() {
        super.onPause()
        Agent.onChange = null
        Agent.sheet = null
        if (listening) {
            recognizer?.cancel()
            listening = false
        }
    }

    override fun onDestroy() {
        recognizer?.destroy()
        super.onDestroy()
    }

    private fun build(): View {
        eye = EyeView(this)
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
        val dot = View(this).apply { background = Look.pill(Look.tangerine, dp(4f).toFloat()) }
        stopBtn = button("stop", filled = false) { Agent.stop(this); render() }
        stepRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(dot, LinearLayout.LayoutParams(dp(8f), dp(8f)).apply { marginEnd = dp(10f) })
            addView(step, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(stopBtn)
        }

        approveRow = LinearLayout(this).apply {
            addView(button("yes, go ahead", filled = true) { Agent.answer("approved") }, LinearLayout.LayoutParams(0, dp(48f), 1f).apply { marginEnd = dp(10f) })
            addView(button("no", filled = false) { Agent.answer("denied") }, LinearLayout.LayoutParams(0, dp(48f), 1f))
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
        wasRunning = Agent.running
        val running = Agent.running
        var stepVisible = false
        var approveVisible = false
        var chipsVisible = false
        when {
            listening -> {
                eye.mood = EyeView.Mood.LISTENING
                title.text = "listening…"
                subtitle.text = heard.ifBlank { "go ahead, i'm all ears." }
            }
            running && Agent.waiting -> {
                eye.mood = EyeView.Mood.ASKING
                title.text = "can i go ahead?"
                subtitle.text = Agent.step
                approveVisible = true
            }
            running -> {
                eye.mood = EyeView.Mood.WORKING
                title.text = if (Agent.stopped) "stopping…" else "on it."
                subtitle.text = "“${Agent.task}”"
                step.text = Agent.step.ifBlank { "getting started" }
                stepVisible = !Agent.stopped
            }
            showResult && Agent.result.isNotEmpty() -> {
                eye.mood = EyeView.Mood.HAPPY
                title.text = "done."
                subtitle.text = Agent.result
            }
            oops -> {
                eye.mood = EyeView.Mood.IDLE
                title.text = "didn't catch that."
                subtitle.text = "tap the mic and try again, or type it."
                chipsVisible = true
            }
            else -> {
                eye.mood = EyeView.Mood.IDLE
                title.text = "what should i do?"
                subtitle.text = "say it or type it. i'll use your apps for you."
                chipsVisible = true
            }
        }
        stepRow.visibility = if (stepVisible) View.VISIBLE else View.GONE
        approveRow.visibility = if (approveVisible) View.VISIBLE else View.GONE
        chips.visibility = if (chipsVisible) View.VISIBLE else View.GONE
        renderAction()
    }

    private fun renderAction() {
        val typed = field.text.isNotBlank()
        action.setImageResource(if (typed) R.drawable.ic_send else R.drawable.ic_mic)
        action.background = Look.pill(if (typed || listening) Look.ink else Look.tangerine, dp(22f).toFloat())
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
                    send(said)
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
        if (listening) {
            recognizer?.cancel()
            listening = false
        }
        if (checkSelfPermission(Agent.RUN_PERMISSION) != PackageManager.PERMISSION_GRANTED) {
            pendingPrompt = prompt
            requestPermissions(arrayOf(Agent.RUN_PERMISSION), REQ_RUN)
            return
        }
        val error = Agent.run(this, prompt, prompt, interactive = true)
        if (error != null) {
            Toast.makeText(this, "Could not start the agent: $error", Toast.LENGTH_LONG).show()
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
            REQ_MIC -> {
                if (pendingListen && granted) listen()
                pendingListen = false
            }
        }
    }

    companion object {
        const val EXTRA_RESULT = "result"
        private const val REQ_RUN = 2
        private const val REQ_MIC = 3
    }
}
