package com.askmitten.app

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log

// Reads a finished run's answer aloud, and a word when a run is slow to show its first step. The engine starts only to speak and is released as soon as it ends.
object Speaker {
    private const val TAG = "mitten-speak"
    // About 12 to 15 seconds of speech: the answer is heard, and its details are read on screen.
    private const val SPOKEN = 220
    private const val LONGEST = 300
    // Asked to read something out, the whole of it is said, up to about a minute; a long thread's rest stays on screen.
    private const val WHOLE = 1000
    private const val WHOLE_LONGEST = 1100
    private const val REST = " The rest is on screen."
    private const val INIT_MS = 30_000L
    private val EARS = setOf(
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID,
    )
    private val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val main = Handler(Looper.getMainLooper())

    private var tts: TextToSpeech? = null
    private var focus: AudioFocusRequest? = null
    private var onEnd: (() -> Unit)? = null
    private var voiced: TextToSpeech? = null

    // A Stop that lands before the engine starts cancels the answer still on its way.
    private var gen = 0

    @Volatile
    var speaking = false
        private set

    // The word said while a run is slow to show its first step, which the sheet sliding away for that step must not cut off.
    @Volatile
    var acking = false
        private set

    const val WOKE = "it woke the phone"

    // Why this answer stays quiet, or null to speak it. asked: the run's own rules call for speech; alone: nobody watched
    // the run; woken: it started by waking a dark phone, which nobody may be near.
    fun quiet(ctx: Context, asked: Boolean, alone: Boolean, woken: Boolean): String? {
        if (!asked) return "not asked"
        muted(ctx)?.let { return it }
        return if (alone && woken && !ears(ctx)) WOKE else null
    }

    internal fun muted(ctx: Context): String? {
        val am = ctx.getSystemService(AudioManager::class.java)
        val ears = ears(ctx)
        return when {
            am.mode != AudioManager.MODE_NORMAL || NotifReader.inCall() -> "in a call"
            ctx.getSystemService(NotificationManager::class.java).currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL && !ears -> "do not disturb"
            am.ringerMode != AudioManager.RINGER_MODE_NORMAL && !ears -> "ringer is silent or vibrate"
            else -> null
        }
    }

    // Only something worn overrides the checks. Bluetooth audio (A2DP) never does: it may be a car or a speaker in the room,
    // though speech that is allowed anyway plays through it.
    private fun ears(ctx: Context): Boolean {
        val am = ctx.getSystemService(AudioManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return am.getAudioDevicesForAttributes(attrs).any { it.type in EARS }
        return am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in EARS }
    }

    // Headphones pulled out mid-answer would carry on out loud.
    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            Log.i(TAG, "audio becoming noisy")
            stop(c)
        }
    }
    private var listening = false

    // onEnd runs on the main thread once speech is over, however it ends. whole: the user asked to hear it, so it isn't cut
    // to its first sentences. lead: a sound playing first, which the speech waits out.
    @Synchronized
    fun say(context: Context, text: String, whole: Boolean = false, lead: Long = 0L, onEnd: () -> Unit = {}) {
        val spoken = clip(text, whole)
        Log.i(TAG, "speaking ${spoken.length} of ${text.length} chars" + if (whole) ", all of it asked for" else "")
        speak(context, spoken, "answer", lead, null, onEnd)
    }

    // A word that Mitten heard and is working, said only while still() holds once the engine is ready.
    @Synchronized
    fun ack(context: Context, text: String, still: () -> Boolean, onEnd: () -> Unit) {
        Log.i(TAG, "acknowledging")
        speak(context, text, "ack", 0L, still, onEnd)
    }

    private fun speak(context: Context, spoken: String, kind: String, lead: Long, still: (() -> Boolean)?, onEnd: () -> Unit) {
        val ctx = context.applicationContext
        speaking = true
        acking = kind == "ack"
        val g = ++gen
        main.postDelayed({ start(ctx, spoken, g, kind, still, onEnd) }, lead)
    }

    // Only masks are put into words, so nothing the written answer masks is ever said.
    private fun clip(written: String, whole: Boolean): String {
        val masked = written.replace(Memory.NUMBER, "a hidden number").replace(Memory.CODE_VALUE, "a hidden code")
        return if (whole) firstSentences(masked, WHOLE, WHOLE_LONGEST, REST) else firstSentences(masked, SPOKEN, LONGEST, REST)
    }

    @Synchronized
    private fun start(ctx: Context, text: String, g: Int, kind: String, still: (() -> Boolean)?, end: () -> Unit) {
        if (g != gen) return end()
        tts?.let {
            runCatching { it.stop() }
            release(ctx, it)
        }
        speaking = true
        acking = kind == "ack"
        onEnd = end
        val id = "$kind-${System.currentTimeMillis()}"
        // With no engine installed onInit runs inside the constructor, before tts is set, so it is handled on the next turn.
        lateinit var engine: TextToSpeech
        engine = TextToSpeech(ctx) { status -> main.post { ready(ctx, engine, status, text, id, still) } }
        tts = engine
        // A stuck engine must not hold audio focus or keep Stop on screen. A busy phone can take many seconds to start one.
        expire(ctx, engine, INIT_MS)
        changed()
    }

    @Synchronized
    private fun ready(ctx: Context, e: TextToSpeech, status: Int, text: String, id: String, still: (() -> Boolean)?) {
        if (e !== tts) return
        if (status != TextToSpeech.SUCCESS) {
            Log.w(TAG, "engine failed to start ($status)")
            return release(ctx, e)
        }
        // The engine can take seconds to start; a call or Do Not Disturb that began meanwhile wins.
        muted(ctx)?.let {
            Log.i(TAG, "not spoken, $it")
            return release(ctx, e)
        }
        if (still?.invoke() == false) {
            Log.i(TAG, "not spoken, no longer needed")
            return release(ctx, e)
        }
        e.setAudioAttributes(attrs)
        e.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(u: String?) {
                Log.i(TAG, "start $u")
            }
            override fun onDone(u: String?) {
                Log.i(TAG, "done $u")
                release(ctx, e)
            }
            @Deprecated("Deprecated in Java")
            override fun onError(u: String?) {
                Log.w(TAG, "error $u")
                release(ctx, e)
            }
            override fun onStop(u: String?, interrupted: Boolean) {
                Log.i(TAG, "stopped $u")
                release(ctx, e)
            }
        })
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener({ change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                    Log.i(TAG, "lost audio focus")
                    stop(ctx)
                }
            }, main).build()
        focus = req
        ctx.getSystemService(AudioManager::class.java).requestAudioFocus(req)
        if (!listening) ctx.registerReceiver(noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        listening = true
        voiced = e
        expire(ctx, e, 10_000L + text.length * 100L)
        if (e.speak(text.take(TextToSpeech.getMaxSpeechInputLength() - 1), TextToSpeech.QUEUE_FLUSH, Bundle(), id) != TextToSpeech.SUCCESS) {
            Log.w(TAG, "engine refused the answer")
            release(ctx, e)
        }
    }

    @Synchronized
    fun stop(ctx: Context) {
        gen++
        val e = tts
        if (e == null) {
            if (speaking) {
                speaking = false
                acking = false
                changed()
            }
            return
        }
        Log.i(TAG, "stop")
        runCatching { e.stop() }
        release(ctx.applicationContext, e)
    }

    // Ends the engine if it is still the current one, and still starting (or speaking, once it speaks), after ms.
    private fun expire(ctx: Context, e: TextToSpeech, ms: Long) {
        val began = voiced === e
        main.postDelayed({
            synchronized(this) {
                if (tts === e && (voiced === e) == began) {
                    Log.w(TAG, "timed out")
                    stop(ctx)
                }
            }
        }, ms)
    }

    // Posted, never run under this lock: the sheet's render takes Agent's lock, which a finishing run holds while it calls in here.
    private fun changed() {
        main.post { Agent.onChange?.invoke() }
    }

    @Synchronized
    private fun release(ctx: Context, e: TextToSpeech) {
        if (e !== tts) return
        tts = null
        voiced = null
        speaking = false
        acking = false
        if (listening) runCatching { ctx.unregisterReceiver(noisy) }
        listening = false
        focus?.let { ctx.getSystemService(AudioManager::class.java).abandonAudioFocusRequest(it) }
        focus = null
        runCatching { e.shutdown() }
        val end = onEnd
        onEnd = null
        main.post { end?.invoke() }
        changed()
    }
}

// The answer's first sentences, up to a length, and the tail when something was left out. A search's source list is for
// reading, never for hearing.
internal fun firstSentences(written: String, spoken: Int, longest: Int, tail: String): String {
    val text = written.replace(SOURCES, "").trim()
    val sentences = text.split(SENTENCE).filter { it.isNotBlank() }
    var said = sentences.firstOrNull().orEmpty()
    for (next in sentences.drop(1)) if (said.length + 1 + next.length <= spoken) said += " $next" else break
    if (said.length > longest) {
        val cut = said.take(longest)
        val at = cut.lastIndexOfAny(charArrayOf(',', ';')).takeIf { it > longest / 3 } ?: cut.lastIndexOf(' ')
        said = cut.take(if (at > 0) at else longest).trimEnd(',', ';', ':', ' ') + "."
    }
    return if (said.length < text.length - 1) said.trimEnd() + tail else text
}

private val SOURCES = Regex("""\s*\bSources?:[^\n]*\s*\z""")
private val SENTENCE = Regex("""(?<=[.!?])\s+""")
