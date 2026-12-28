package com.askmitten.app

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.Log
import android.widget.Toast
import kotlin.concurrent.thread

// Where "Export chat" lands. It opens the files while it still may and closes: the agent can't work while a Mitten page is in front.
class ShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uris = streams().filter { it.scheme == "content" }
        if (BuildConfig.DEBUG) Log.d("mitten", "shared: ${intent.action} ${intent.type}, ${uris.size} streams, extras ${intent.extras?.keySet()?.joinToString()}")
        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)
        Toast.makeText(applicationContext, "on it. the latest messages go to an AI model to find what's pending.", Toast.LENGTH_LONG).show()
        // Off the main thread: 300 photos shared with a chat take seconds to open. Finishing ends the grant, so it waits for them.
        thread {
            Clients.receive(this, uris.mapNotNull { u ->
                runCatching { contentResolver.openInputStream(u) }.onFailure { Log.w("mitten", "a shared file didn't open: ${it.javaClass.simpleName}") }.getOrNull()?.let { listOfNotNull(name(u), subject) to it }
            })
            runOnUiThread { finish() }
        }
    }

    @Suppress("DEPRECATION")
    private fun streams(): List<Uri> = runCatching {
        if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
            if (Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java) else intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
        } else {
            listOfNotNull(if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else intent.getParcelableExtra(Intent.EXTRA_STREAM))
        }
    }.getOrNull().orEmpty()

    private fun name(u: Uri): String? = runCatching {
        contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()
}
