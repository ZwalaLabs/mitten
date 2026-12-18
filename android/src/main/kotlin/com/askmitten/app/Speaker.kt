package com.askmitten.app

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.icu.lang.UScript
import android.icu.util.ULocale
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.LocaleList
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import android.view.textclassifier.TextClassificationManager
import android.view.textclassifier.TextLanguage
import java.util.Locale

// Reads a finished run's answer or a question aloud, and a word when a run is slow to show its first step. The engine starts only to speak and is released as soon as it ends.
object Speaker {
    private const val TAG = "mitten-speak"
    // About 12 to 15 seconds of speech: the answer is heard, and its details are read on screen.
    private const val SPOKEN = 220
    private const val LONGEST = 300
    private const val QUESTION = 600
    // Asked to read something out, the whole of it is said, up to about a minute; a long thread's rest stays on screen.
    private const val WHOLE = 1000
    private const val WHOLE_LONGEST = 1100
    private const val REST = " The rest is on screen."
    private const val INIT_MS = 30_000L
    // An engine takes 1.5 to 2.2 s to start (emulator); a question's next line within this reuses the last one.
    private const val WARM_MS = 60_000L
    private const val SURE = 0.6f
    private const val ROMAN_SURE = 0.25f
    // Detectors guess wrong on a few words ("done.", "Alarm set for 7."), and the phone's own voice reads those anyway.
    private const val FEW_LETTERS = 20
    // How long a started engine waits for the language before it reads the answer in the phone's own voice.
    private const val LANG_WAIT_MS = 1_500L
    // Scripts written without spaces pack about three times the speech into a character.
    private val DENSE = setOf(UScript.HAN, UScript.HIRAGANA, UScript.KATAKANA, UScript.THAI, UScript.LAO, UScript.KHMER, UScript.MYANMAR)
    private val EARS = setOf(
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID,
    )
    private val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val main = Handler(Looper.getMainLooper())

    private var tts: TextToSpeech? = null
    private var focus: AudioFocusRequest? = null
    private var onEnd: ((Boolean) -> Unit)? = null
    private var voiced: TextToSpeech? = null
    // A question's engine, kept after it spoke for the question's next line ("say yes again"); keep: the current line's is kept.
    private var warm: TextToSpeech? = null
    private var keep = false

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
            // Speech plays at the phone's own volume for its stream; at 0 nobody would hear it, so the answer stays on screen.
            am.getStreamVolume(attrs.volumeControlStream) == 0 -> "volume is off"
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

    // onEnd runs on the main thread once speech is over, however it ends; true when it was all said. whole: the user asked to
    // hear it, so it isn't cut to its first sentences. question: said in full up to QUESTION, since its options are the answer.
    // keep: more lines of the same question follow, so the engine stays. lead: a sound playing first, which the speech waits out.
    @Synchronized
    // after: said after the cut answer, as REST is, so a line a short answer would cut ("i'll remember that.") is still heard.
    fun say(context: Context, text: String, whole: Boolean = false, question: Boolean = false, keep: Boolean = false, lead: Long = 0L, after: String? = null, onEnd: (Boolean) -> Unit = {}) {
        speak(context, text, "answer", whole, question, keep, lead, null, after, onEnd)
    }

    // A word that Mitten heard and is working, said only while still() holds once the engine is ready.
    @Synchronized
    fun ack(context: Context, text: String, still: () -> Boolean, onEnd: () -> Unit) {
        Log.i(TAG, "acknowledging")
        speak(context, text, "ack", false, false, false, 0L, still) { onEnd() }
    }

    private fun speak(context: Context, text: String, kind: String, whole: Boolean, question: Boolean, keep: Boolean, lead: Long, still: (() -> Boolean)?, after: String? = null, onEnd: (Boolean) -> Unit) {
        val ctx = context.applicationContext
        speaking = true
        acking = kind == "ack"
        val g = ++gen
        // The engine starts while the language is found: the detector reads a model from disk, which the main thread must not wait on.
        val lang = Lang()
        Thread { lang.set(runCatching { voiceFor(ctx, text) }.onFailure { Log.w(TAG, "no language for the answer: $it") }.getOrNull()) }.start()
        main.postDelayed({ start(ctx, text, lang, g, Said(kind, whole, question, still, after), keep, onEnd) }, lead)
    }

    // Whether a question is said in full: one cut to fit leaves its tail to the screen.
    fun saysAll(text: String) = !clip(text, REST, mainScript(text) in DENSE, Said("answer", whole = false, question = true, still = null)).endsWith(REST)

    @Synchronized
    fun cool() {
        warm?.let { runCatching { it.shutdown() } }
        warm = null
    }

    // How a line is said: kind names its utterance; whole and question lengthen the cut; still, checked once the engine is ready, can drop it.
    private class Said(val kind: String, val whole: Boolean, val question: Boolean, val still: (() -> Boolean)?, val after: String? = null)

    // The answer's voice, found off the main thread; whichever comes first, the voice or the wait's end, counts.
    private class Lang {
        private var done = false
        private var voice: Locale? = null
        private var then: ((Locale?) -> Unit)? = null

        @Synchronized
        fun set(v: Locale?): Boolean {
            if (done) return false
            done = true
            voice = v
            then?.let { f -> main.post { f(v) } }
            return true
        }

        @Synchronized
        fun get(f: (Locale?) -> Unit) {
            if (done) main.post { f(voice) } else then = f
        }
    }

    // Only masks are put into words, so nothing the written answer masks is ever said.
    private fun clip(written: String, tail: String, dense: Boolean, how: Said): String {
        val spoken = if (how.question) QUESTION else if (how.whole) WHOLE else SPOKEN
        val longest = if (how.question) QUESTION else if (how.whole) WHOLE_LONGEST else LONGEST
        return firstSentences(
            written.replace(Memory.NUMBER, "a hidden number").replace(Memory.CODE_VALUE, "a hidden code"),
            if (dense) spoken / 3 else spoken, if (dense) longest / 3 else longest, tail,
        )
    }

    // The voice for the answer's language, or null for the phone's own voice. A script other than Latin names its language;
    // Latin letters are left to the phone's language detector, and only a sure guess counts.
    private fun voiceFor(ctx: Context, text: String): Locale? {
        val script = mainScript(text) ?: return null
        if (script == UScript.LATIN && text.count { it.isLetter() } < FEW_LETTERS) return null
        if (script != UScript.LATIN) {
            val code = UScript.getShortName(script)
            // A phone set to Marathi or Nepali reads Devanagari in its own language, not Hindi.
            return mine().firstOrNull { ULocale.addLikelySubtags(ULocale.forLocale(it)).script == code }?.let { Locale(it.language, it.country) }
                ?: near(ULocale.addLikelySubtags(ULocale("und-$code")))
        }
        val found = ctx.getSystemService(TextClassificationManager::class.java)?.textClassifier
            ?.detectLanguage(TextLanguage.Request.Builder(text).build()) ?: return null
        if (found.localeHypothesisCount == 0) return null
        val lang = found.getLocale(0)
        val sure = found.getConfidenceScore(lang)
        Log.i(TAG, "answer reads as ${lang.toLanguageTag()} (${"%.2f".format(sure)})")
        // By the language alone: the detector tags Hinglish hi-Latn, and only Hindi's usual script tells it is typed in Latin letters.
        val likely = ULocale.addLikelySubtags(ULocale(lang.language))
        // A language usually written in another script, typed in Latin letters (Hinglish, Arabizi), reads best in the English voice
        // of where it is spoken, which knows its names and words. That is still English, so a weaker guess will do: the detector
        // gives Hinglish 0.3 to 0.55, since half its words are English.
        if (likely.script != "Latn") return if (sure >= ROMAN_SURE && likely.country.isNotEmpty()) Locale("en", likely.country) else null
        return if (sure >= SURE) near(likely) else null
    }

    private fun mainScript(text: String): Int? {
        val counts = HashMap<Int, Int>()
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            // Vowel signs count with their letters: डेव has two letters and a sign, and an answer with a contact's Latin name in it is still Hindi.
            val t = Character.getType(cp)
            if (!Character.isLetter(cp) && t != Character.NON_SPACING_MARK.toInt() && t != Character.COMBINING_SPACING_MARK.toInt()) continue
            val s = UScript.getScript(cp)
            if (s != UScript.COMMON && s != UScript.INHERITED && s != UScript.UNKNOWN) counts.merge(s, 1, Int::plus)
        }
        val top = counts.maxByOrNull { it.value }?.key ?: return null
        // Japanese mixes kanji with kana, and only the kana tell it from Chinese.
        return if (top == UScript.HAN && (UScript.HIRAGANA in counts || UScript.KATAKANA in counts)) UScript.HIRAGANA else top
    }

    // The phone's own form of the language when it has one (es-MX over es-ES), else where it is mostly spoken.
    private fun near(lang: ULocale): Locale {
        val own = mine().firstOrNull { it.language == lang.language }
        return own?.let { Locale(it.language, it.country) } ?: Locale(lang.language, lang.country)
    }

    private fun mine() = LocaleList.getDefault().let { l -> (0 until l.size()).map { l[it] } }

    @Synchronized
    private fun start(ctx: Context, text: String, lang: Lang, g: Int, how: Said, keep: Boolean, end: (Boolean) -> Unit) {
        if (g != gen) return end(false)
        tts?.let {
            runCatching { it.stop() }
            release(ctx, it)
        }
        speaking = true
        acking = how.kind == "ack"
        onEnd = end
        this.keep = keep
        val id = "${how.kind}-${System.currentTimeMillis()}"
        warm?.let { e ->
            warm = null
            tts = e
            main.post { ready(ctx, e, TextToSpeech.SUCCESS, text, lang, how, id) }
            changed()
            return
        }
        // With no engine installed onInit runs inside the constructor, before tts is set, so it is handled on the next turn.
        lateinit var engine: TextToSpeech
        engine = TextToSpeech(ctx) { status -> main.post { ready(ctx, engine, status, text, lang, how, id) } }
        tts = engine
        // A stuck engine must not hold audio focus or keep Stop on screen. A busy phone can take many seconds to start one.
        expire(ctx, engine, INIT_MS)
        changed()
    }

    @Synchronized
    private fun ready(ctx: Context, e: TextToSpeech, status: Int, text: String, lang: Lang, how: Said, id: String) {
        if (e !== tts) return
        if (status != TextToSpeech.SUCCESS) {
            Log.w(TAG, "engine failed to start ($status)")
            return release(ctx, e)
        }
        main.postDelayed({ if (lang.set(null)) Log.w(TAG, "no language within $LANG_WAIT_MS ms") }, LANG_WAIT_MS)
        lang.get { voice -> talk(ctx, e, text, voice, how, id) }
    }

    @Synchronized
    private fun talk(ctx: Context, e: TextToSpeech, written: String, voice: Locale?, how: Said, id: String) {
        if (e !== tts) return
        // The engine can take seconds to start; a call or Do Not Disturb that began meanwhile wins.
        muted(ctx)?.let {
            Log.i(TAG, "not spoken, $it")
            return release(ctx, e)
        }
        if (how.still?.invoke() == false) {
            Log.i(TAG, "not spoken, no longer needed")
            return release(ctx, e)
        }
        e.setAudioAttributes(attrs)
        val switched = voice?.let { use(e, it) } == true
        val dense = mainScript(written) in DENSE
        // The tail is English, which a voice for another language would only garble.
        val english = voice == null || voice.language == "en"
        val text = clip(written, if (english) REST else "", dense, how) + (how.after?.takeIf { english }?.let { " $it" } ?: "")
        Log.i(TAG, "speaking ${text.length} of ${written.length} chars${if (how.question) " of a question" else if (how.whole) ", all of it asked for" else ""} in ${if (switched) voice?.toLanguageTag() else "the phone's own voice"}")
        e.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(u: String?) {
                Log.i(TAG, "start $u")
            }
            override fun onDone(u: String?) {
                Log.i(TAG, "done $u")
                release(ctx, e, said = true)
            }
            @Deprecated("Deprecated in Java")
            override fun onError(u: String?) = onError(u, TextToSpeech.ERROR)
            // A voice the engine lists as there can still fail to speak (not downloaded yet, or the network is gone): the answer is
            // read again in the phone's own voice, since silence is the one failure nobody can see.
            override fun onError(u: String?, code: Int) {
                Log.w(TAG, "error $u ($code) in ${runCatching { e.voice?.name }.getOrNull()}")
                if (!switched || u != id) return release(ctx, e)
                main.post {
                    synchronized(this@Speaker) {
                        if (e !== tts) return@post
                        Log.i(TAG, "reading it again in the phone's own voice")
                        val again = runCatching { e.defaultVoice?.let { e.voice = it } }.isSuccess &&
                            e.speak((clip(written, REST, dense, how) + (how.after?.let { " $it" } ?: "")).take(TextToSpeech.getMaxSpeechInputLength() - 1), TextToSpeech.QUEUE_FLUSH, Bundle(), "$id-again") == TextToSpeech.SUCCESS
                        if (!again) release(ctx, e)
                    }
                }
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
        expire(ctx, e, 10_000L + text.length * (if (dense) 300L else 100L))
        if (e.speak(text.take(TextToSpeech.getMaxSpeechInputLength() - 1), TextToSpeech.QUEUE_FLUSH, Bundle(), id) != TextToSpeech.SUCCESS) {
            Log.w(TAG, "engine refused the answer")
            release(ctx, e)
        }
    }

    // Whether the answer gets a voice other than the phone's own. That stays when it already speaks the language, and when the
    // engine has no voice for it on the phone: one that still needs downloading or the network may never speak.
    private fun use(e: TextToSpeech, want: Locale): Boolean {
        val now = runCatching { e.voice?.locale ?: e.defaultVoice?.locale }.getOrNull()
        if (now != null && now.language == want.language && (want.country.isEmpty() || now.country == want.country)) return false
        val here = runCatching { e.voices }.getOrNull().orEmpty().filter {
            it.locale.language == want.language && (want.country.isEmpty() || it.locale.country == want.country) &&
                !it.isNetworkConnectionRequired && it.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) != true
        }
        val v = here.maxWithOrNull(compareBy({ it.quality }, { -it.latency }))
        if (v != null && runCatching { e.setVoice(v) }.getOrDefault(TextToSpeech.ERROR) == TextToSpeech.SUCCESS) {
            Log.i(TAG, "voice ${want.toLanguageTag()}: ${v.name}")
            return true
        }
        Log.w(TAG, "no voice for ${want.toLanguageTag()} on the phone, using the phone's own")
        return false
    }

    @Synchronized
    fun stop(ctx: Context) {
        gen++
        cool()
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

    // Ends the engine if it is still the current one, and still starting (or speaking, once it speaks), after ms. A kept engine
    // speaks again under a later gen, which this line's timer must leave alone.
    private fun expire(ctx: Context, e: TextToSpeech, ms: Long) {
        val began = voiced === e
        val g = gen
        main.postDelayed({
            synchronized(this) {
                if (gen == g && tts === e && (voiced === e) == began) {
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
    private fun release(ctx: Context, e: TextToSpeech, said: Boolean = false) {
        if (e !== tts) return
        tts = null
        voiced = null
        speaking = false
        acking = false
        if (listening) runCatching { ctx.unregisterReceiver(noisy) }
        listening = false
        focus?.let { ctx.getSystemService(AudioManager::class.java).abandonAudioFocusRequest(it) }
        focus = null
        if (said && keep) {
            warm = e
            main.postDelayed({ synchronized(this) { if (warm === e) cool() } }, WARM_MS)
        } else runCatching { e.shutdown() }
        keep = false
        val end = onEnd
        onEnd = null
        main.post { end?.invoke(said) }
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
// The danda ends a sentence in Hindi and other Indian languages; Chinese and Japanese stops need no space after them.
private val SENTENCE = Regex("""(?<=[.!?।])\s+|(?<=[。！？])""")
