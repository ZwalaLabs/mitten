package com.askmitten.app

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.util.Log
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.concurrent.thread

// Writes out recorded calls, and does the other work on clients that a model answers, behind a visible notification: without one,
// Android freezes Mitten about 10 seconds after it leaves the screen. Android starts it again with the same call if Mitten is killed.
class CallService : Service() {
    companion object {
        private const val EXTRA_FILE = "file"
        private const val EXTRA_WHO = "who"
        private const val EXTRA_AT = "at"
        private const val EXTRA_AUTO = "auto"
        private const val EXTRA_HELD = "held"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_AGAIN = "again"

        // Work whose open files or question can't travel in an intent. It doesn't come back after Mitten is killed.
        private val held = ConcurrentHashMap<String, () -> Unit>()

        // Runs the work after what is already here, and keeps Mitten awake until it returns.
        fun hold(context: Context, title: String, work: () -> Unit) {
            val ctx = context.applicationContext
            val key = UUID.randomUUID().toString()
            held[key] = work
            runCatching { ctx.startForegroundService(Intent(ctx, CallService::class.java).putExtra(EXTRA_HELD, key).putExtra(EXTRA_TITLE, title)) }.onFailure {
                Log.w("mitten", "working without a notification: $it")
                held.remove(key)?.let { thread(name = "mitten-held") { it() } }
            }
        }

        // auto: picked up after a call, not handed over by the user.
        fun start(ctx: Context, r: Recording, auto: Boolean) {
            // A phone set to limit Mitten in the background refuses; then the work goes on for as long as Android lets it.
            runCatching { ctx.startForegroundService(intent(ctx, r, auto)) }.onFailure {
                Log.w("mitten", "writing out a call without its notification: $it")
                val app = ctx.applicationContext
                thread(name = "mitten-call") { write(app, r, auto) }
            }
        }

        private fun write(ctx: Context, r: Recording, auto: Boolean, again: Boolean = false) {
            // Picked up while the call that used up the allowance was still being sent; that one's notification has said so.
            if (auto && !again && Prefs.callsPaused(ctx)) return
            Agent.cancel(ctx, notice(r))
            val client = r.who?.let { Clients.of(ctx, it) }?.id
            // Only a client's call is picked up, and their page can be deleted while it waits here or behind a Try again.
            if (auto && client == null) return
            var call: Call? = null
            val trouble = Calls.add(ctx, r) { call = it }
            call?.let { CallNotes.read(ctx, it.id) }
            val kept = call?.let { Calls.find(ctx, it.id) }
            Clients.changed()
            // Deleted while it was read.
            if (trouble == null && kept == null || client != null && Clients.find(ctx, client) == null) return
            say(ctx, r, auto, kept, trouble, kept?.client ?: client)
        }

        // One per recording, so the next call's doesn't take away this one's Try again.
        private fun notice(r: Recording) = Agent.ID_CALL_ADDED_BASE + r.uri.hashCode().mod(100)

        // The grant lets the service read a shared recording after the screen it was shared to is gone, and again after a restart.
        private fun intent(ctx: Context, r: Recording, auto: Boolean) = Intent(ctx, CallService::class.java).setData(r.uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).putExtra(EXTRA_FILE, r.file).putExtra(EXTRA_WHO, r.who).putExtra(EXTRA_AUTO, auto)
            .apply { r.at?.let { putExtra(EXTRA_AT, it) } }

        private fun say(ctx: Context, r: Recording, auto: Boolean, call: Call?, trouble: String?, client: String?) {
            // Nobody asked about a call that holds nothing.
            if (auto && trouble == Calls.EMPTY) return
            call?.takeIf { it.client == null }?.let {
                return Agent.notifyUser(ctx, notice(r), "Whose call is this?", "I've written it out. Tap to pick the client.", emptyList(), tap = Agent.pageTap(ctx, notice(r), OpenActivity.intent(ctx, call = it.id)))
            }
            val with = r.who?.let { " with $it" }.orEmpty()
            val done = if (trouble == null) "Call written out" else "Couldn't write out the call"
            // A shared recording can't be read again later, so only the dialer's own gets the button.
            val again = if (trouble == null || trouble in Calls.FINAL || !auto) emptyList()
                else listOf("Try again" to PendingIntent.getForegroundService(ctx, 0, intent(ctx, r, true).putExtra(EXTRA_AGAIN, true), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            Agent.notifyUser(ctx, notice(r), if (trouble == null) "Call$with written out" else "Couldn't write out the call$with", sentences(trouble ?: found(call)), again, shown = done,
                tap = Agent.pageTap(ctx, notice(r), OpenActivity.intent(ctx, client)), client = client)
        }

        private fun found(call: Call?) = when {
            call?.answer == null -> "i've kept what was said, but couldn't look for what's pending."
            !CallNotes.found(call) -> "i've kept what was said, and found nothing pending."
            CallNotes.asks(call) -> "which one is you? tap to tell me, so i know what's pending."
            else -> "i've kept what was said and looked for what's pending."
        }

        // Notifications sit among other apps, so they use sentence case.
        private fun sentences(s: String) = Regex("""(^|[.!?] )[a-z]|\bi\b""").replace(s) { it.value.uppercase() }
    }

    private val work = Executors.newSingleThreadExecutor()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent, flags: Int, startId: Int): Int {
        // Android can refuse this to a service it restarted itself; the work still goes on for as long as it is let.
        runCatching { startForeground(Agent.ID_CALL_WRITING, Agent.workNotice(this, intent.getStringExtra(EXTRA_TITLE) ?: "Writing out a call")) }.onFailure { Log.w("mitten", "writing out a call without its notification: $it") }
        intent.getStringExtra(EXTRA_HELD)?.let { key ->
            work.execute {
                runCatching { held.remove(key)?.invoke() }.onFailure { Log.w("mitten", "work on a client stopped: ${it.javaClass.simpleName}", it.takeIf { BuildConfig.DEBUG }) }
                stopSelf(startId)
            }
            return START_REDELIVER_INTENT
        }
        val r = Recording(
            intent.data!!, intent.getStringExtra(EXTRA_FILE)!!, intent.getStringExtra(EXTRA_WHO),
            if (intent.hasExtra(EXTRA_AT)) intent.getLongExtra(EXTRA_AT, 0) else null, 0,
        )
        val auto = intent.getBooleanExtra(EXTRA_AUTO, false)
        val again = intent.getBooleanExtra(EXTRA_AGAIN, false)
        if (flags and START_FLAG_REDELIVERY != 0) Log.i("mitten", "going on with a call that was cut off")
        work.execute {
            write(this, r, auto, again)
            stopSelf(startId)
        }
        return START_REDELIVER_INTENT
    }

    override fun onDestroy() {
        work.shutdown()
        super.onDestroy()
    }
}
