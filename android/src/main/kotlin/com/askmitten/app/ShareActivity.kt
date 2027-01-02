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

// Where "Export chat", shared text, words selected in another app and a shared photo land. Files are opened while they still may be, and it closes: the agent can't work while a Mitten page is in front.
class ShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val files = if (intent.action == Intent.ACTION_PROCESS_TEXT) emptyList() else streams()
        val uris = files.filter { it.scheme == "content" }
        if (BuildConfig.DEBUG) Log.d("mitten", "shared: ${intent.action} ${intent.type}, ${uris.size} streams, extras ${intent.extras?.keySet()?.joinToString()}")
        val subject = runCatching { intent.getStringExtra(Intent.EXTRA_SUBJECT) }.getOrNull()
        if (files.isEmpty()) {
            val text = text(subject)
            // Any app can start this, so a share only fills the sheet: nothing runs, listens or leaves the phone before the user asks.
            if (text.isEmpty()) Toast.makeText(applicationContext, "there was no text in that.", Toast.LENGTH_LONG).show()
            else startActivity(AskActivity.open(this, AskActivity.OPEN_SHARED, text))
            return finish()
        }
        if (intent.action == Intent.ACTION_SEND && intent.type?.startsWith("image/") == true) {
            // With the user's own key or the Termux engine, nothing of theirs goes to the proxy, and only it reads photos.
            if (!Prefs.inApp(this) || !Endpoint.load(this).proxy) {
                Toast.makeText(applicationContext, "i can't read photos in this setup.", Toast.LENGTH_LONG).show()
                return finish()
            }
            thread {
                val photo = uris.firstOrNull()?.let { Shared.photo(contentResolver, it) }
                runOnUiThread {
                    if (photo == null) Toast.makeText(applicationContext, "that photo didn't open. share a screenshot of it instead.", Toast.LENGTH_LONG).show()
                    else startActivity(AskActivity.open(this, photo))
                    finish()
                }
            }
            return
        }
        Toast.makeText(applicationContext, "on it. the latest messages go to an AI model to find what's pending.", Toast.LENGTH_LONG).show()
        // Off the main thread: 300 photos shared with a chat take seconds to open. Finishing ends the grant, so it waits for them.
        thread {
            Clients.receive(this, uris.mapNotNull { u ->
                runCatching { contentResolver.openInputStream(u) }.onFailure { Log.w("mitten", "a shared file didn't open: ${it.javaClass.simpleName}") }.getOrNull()?.let { listOfNotNull(name(u), subject) to it }
            })
            runOnUiThread {
                if (Clients.arrival?.here == true) startActivity(MittenActivity.open(this, MittenActivity.Page.PEOPLE))
                finish()
            }
        }
    }

    // A browser shares the address as the text and the page's title as the subject. One character past the limit tells that it was cut.
    private fun text(subject: String?): String {
        val text = runCatching { intent.getCharSequenceExtra(if (intent.action == Intent.ACTION_PROCESS_TEXT) Intent.EXTRA_PROCESS_TEXT else Intent.EXTRA_TEXT) }.getOrNull()?.toString().orEmpty().trim()
        return listOfNotNull(subject?.trim()?.takeIf { it.isNotEmpty() && it !in text }, text.ifEmpty { null }).joinToString("\n").take(Shared.MAX + 1)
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
