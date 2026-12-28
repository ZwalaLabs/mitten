package com.askmitten.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle

// What a notification or the launcher's shortcut opens: a client's page, or people. MittenActivity's key changes with every
// process and it is exported; this one isn't, so its intents outlive a restart and no other app can send one.
class OpenActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startActivity(intent.getStringExtra(CLIENT)?.let { MittenActivity.openClient(this, it) } ?: MittenActivity.open(this, MittenActivity.Page.PEOPLE))
        finish()
    }

    companion object {
        private const val CLIENT = "client"

        fun intent(ctx: Context, client: String? = null): Intent = Intent(ctx, OpenActivity::class.java).putExtra(CLIENT, client).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
