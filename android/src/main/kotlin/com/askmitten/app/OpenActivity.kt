package com.askmitten.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle

// What a notification or the launcher's shortcut opens: a client's page, a call nobody is picked for, or people. MittenActivity's key changes with every
// process and it is exported; this one isn't, so its intents outlive a restart and no other app can send one.
class OpenActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startActivity(intent.getStringExtra(CALL)?.let { MittenActivity.openCall(this, it) } ?: MittenActivity.openClient(this, intent.getStringExtra(CLIENT)))
        finish()
    }

    companion object {
        private const val CLIENT = "client"
        private const val CALL = "call"

        fun intent(ctx: Context, client: String? = null, call: String? = null): Intent = Intent(ctx, OpenActivity::class.java).putExtra(CLIENT, client).putExtra(CALL, call).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
