package com.askmitten.app

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService

// Being the phone's voice assistant (not only its assist activity) is what routes press-and-hold to us.
class VoiceService : VoiceInteractionService() {
    // Registered here, not in the sheet, because a deferred assist can create the sheet only after the unlock it must know about.
    private val present = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            Agent.presentAt = SystemClock.elapsedRealtime()
        }
    }
    private var registered = false

    override fun onReady() {
        super.onReady()
        if (!registered) registerReceiver(present, IntentFilter(Intent.ACTION_USER_PRESENT))
        registered = true
        Setup.handBack(this, Checks.Id.POWER)
    }

    override fun onShutdown() {
        if (registered) unregisterReceiver(present)
        registered = false
        super.onShutdown()
    }
}

class VoiceSessionService : VoiceInteractionSessionService() {
    companion object {
        val KEY: String = java.util.UUID.randomUUID().toString()
    }

    override fun onNewSession(args: Bundle?): VoiceInteractionSession = object : VoiceInteractionSession(this) {
        override fun onShow(args: Bundle?, showFlags: Int) {
            super.onShow(args, showFlags)
            // ColorOS can fire its hold timer just as a short press puts the phone to sleep; a sheet then would listen in the dark.
            if (context.getSystemService(PowerManager::class.java).isInteractive) {
                startAssistantActivity(
                    Intent(context, AskActivity::class.java).setAction(Intent.ACTION_ASSIST)
                        .putExtra(AskActivity.EXTRA_KEY, KEY)
                        .putExtra(AskActivity.EXTRA_AT, SystemClock.elapsedRealtime()),
                )
            } else {
                Log.i("VoiceSession", "assist skipped: screen off")
            }
            hide()
        }
    }
}

// Android makes a voice assistant's own recogniser the phone-wide default, so this one hands every request to Google's.
class VoiceRecognizer : RecognitionService() {
    private var inner: SpeechRecognizer? = null

    override fun onStartListening(intent: Intent, listener: Callback) {
        inner?.destroy()
        val google = ComponentName(GOOGLE, "com.google.android.voicesearch.serviceapi.GoogleRecognitionService")
        inner = SpeechRecognizer.createSpeechRecognizer(this, google).apply {
            setRecognitionListener(object : RecognitionListener {
                // The calling app can die mid-sentence; a failed callback must not take this process down.
                fun send(f: () -> Unit) {
                    runCatching(f)
                }
                override fun onReadyForSpeech(params: Bundle?) = send { listener.readyForSpeech(params ?: Bundle()) }
                override fun onBeginningOfSpeech() = send { listener.beginningOfSpeech() }
                override fun onRmsChanged(rmsdB: Float) = send { listener.rmsChanged(rmsdB) }
                override fun onBufferReceived(buffer: ByteArray?) = send { listener.bufferReceived(buffer ?: ByteArray(0)) }
                override fun onEndOfSpeech() = send { listener.endOfSpeech() }
                override fun onError(error: Int) = send { listener.error(error) }
                override fun onResults(results: Bundle?) = send { listener.results(results ?: Bundle()) }
                override fun onPartialResults(partialResults: Bundle?) = send { listener.partialResults(partialResults ?: Bundle()) }
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            startListening(intent)
        }
    }

    override fun onStopListening(listener: Callback?) {
        inner?.stopListening()
    }

    // cancel() leaves Google's recogniser recording for seconds; destroy() closes the mic.
    override fun onCancel(listener: Callback?) {
        inner?.destroy()
        inner = null
    }

    override fun onDestroy() {
        inner?.destroy()
        super.onDestroy()
    }

    companion object {
        const val GOOGLE = "com.google.android.googlequicksearchbox"
    }
}
