package com.askmitten.app

import android.app.Activity
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.Log
import android.widget.Toast
import kotlin.concurrent.thread

// A recording shared from a dialer that keeps its own out of reach. It shows nothing: CallService's notifications do.
class ShareCallActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        val uri = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        // Another app could name one of Mitten's own files with a file: address.
        if (intent.action != Intent.ACTION_SEND || uri?.scheme != ContentResolver.SCHEME_CONTENT) return finish()
        val app = applicationContext
        thread(name = "mitten-shared-call") {
            val name = runCatching {
                contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
            }.getOrNull()
            // Started before this screen goes, as the right to read the recording is passed on from it.
            val on = runCatching {
                contentResolver.openInputStream(uri)!!.close()
                CallService.start(this, Recordings.named(uri, name ?: "recording", 0, null), auto = false)
            }.onFailure { Log.w("mitten", "couldn't open a shared recording: $it") }.isSuccess
            runOnUiThread {
                Toast.makeText(app, if (on) "on it. i'm sending this call to the AI model to write it out." else "i couldn't open that recording. try sharing it again.", Toast.LENGTH_LONG).show()
                finish()
            }
        }
    }
}
