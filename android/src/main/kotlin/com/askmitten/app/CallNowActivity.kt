package com.askmitten.app

import android.app.Activity
import android.app.NotificationManager
import android.os.Bundle
import android.util.Log

// The Call now button of a call offer. An activity, not a receiver: Android lets an activity a notification opened start the
// dialler, which the fallback needs.
class CallNowActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = intent.getStringExtra(EXTRA_APP)
        // An app offer's press only opens a chat, so the agent's own tap there opens nothing and the offer stays for the user.
        // A dialler offer fires once, so a press too soon after the agent's input still opens the dialler rather than nothing (callNow).
        if (app != null && !Agent.userTap()) {
            Log.i("mitten", "ignored a press on a call offer: the agent's own input")
            finish()
            return
        }
        getSystemService(NotificationManager::class.java).cancel(intent.getIntExtra(EXTRA_ID, -1))
        if (app != null) Agent.openChat(this, app, intent.data?.toString())
        else intent.data?.schemeSpecificPart?.takeIf { it.isNotBlank() }?.let { Agent.callNow(this, it) }
        finish()
    }

    companion object {
        const val EXTRA_ID = "com.askmitten.app.CALL_OFFER"
        const val EXTRA_APP = "com.askmitten.app.CALL_APP"
    }
}
