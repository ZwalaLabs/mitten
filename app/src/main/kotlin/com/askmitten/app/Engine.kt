package com.askmitten.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File
import java.security.MessageDigest

// Asks Termux, through RUN_COMMAND, whether it can run a task: the engine row in Settings and Home's first row read the answer.
object Engine {
    const val TERMUX = "com.termux"
    const val GET_TERMUX = "https://f-droid.org/packages/com.termux/"
    const val ALLOW_LINE = "mkdir -p ~/.termux && echo 'allow-external-apps = true' >> ~/.termux/termux.properties && termux-reload-settings"
    // read -s keeps the key off the screen and out of shell history.
    const val KEY_LINE = "mkdir -p ~/.mitten && chmod 700 ~/.mitten && read -rsp 'OpenRouter key: ' k; echo; [ -n \"\${k//[[:space:]]/}\" ] || { echo 'no key entered'; false; } && (umask 077; printf '%s\\n' \"\$k\" > ~/.mitten/key) && echo saved"
    private const val BASH = "/data/data/com.termux/files/usr/bin/bash"
    private const val ACTION_RESULT = "com.askmitten.app.ENGINE_RESULT"
    private const val EXTRA_NONCE = "nonce"
    private const val TIMEOUT_MS = 15_000L

    enum class State { READY, NOT_INSTALLED, NOT_GRANTED, NEVER_OPENED, EXTERNAL_OFF, NO_TOOLS, NO_KEY, NOT_PAIRED, NO_ANSWER, FAILED }

    class Report(
        val state: State,
        val pi: String = "",
        val node: String = "",
        val missing: List<String> = emptyList(),
        val key: Boolean? = null,
        val paired: Boolean? = null,
        val detail: String = "",
        val at: Long = System.currentTimeMillis(),
    )

    @Volatile
    var last: Report? = null
        private set

    // A probe is out; pages keep showing the last answer meanwhile.
    @Volatile
    var checking = false
        private set

    @Volatile
    private var nonce = 0
    private val main = Handler(Looper.getMainLooper())

    fun installed(ctx: Context) = runCatching { ctx.packageManager.getPackageInfo(TERMUX, 0) }.isSuccess

    fun termuxVersion(ctx: Context): String = runCatching { ctx.packageManager.getPackageInfo(TERMUX, 0).versionName.orEmpty() }.getOrDefault("")

    fun granted(ctx: Context) = ctx.checkSelfPermission(Agent.RUN_PERMISSION) == PackageManager.PERMISSION_GRANTED

    // Answers at once when the app itself can tell; otherwise asks Termux and reports when it answers.
    fun probe(context: Context) {
        val ctx = context.applicationContext
        when {
            !installed(ctx) -> return set(Report(State.NOT_INSTALLED))
            !granted(ctx) -> return set(Report(State.NOT_GRANTED))
        }
        // One probe at a time; the timeout below always ends the one in flight.
        if (checking) return
        val n = ++nonce
        val script = runCatching { ctx.assets.open("termux/probe.sh").bufferedReader().use { it.readText() } }.getOrElse { return set(Report(State.FAILED, detail = it.toString())) }
        // Termux writes its result into this PendingIntent, so it must be mutable; the explicit component keeps it ours.
        // Its own request code per probe, so a late answer still carries the nonce of the probe it answers.
        val reply = PendingIntent.getBroadcast(
            ctx, n, Intent(ctx, Result::class.java).setAction(ACTION_RESULT).putExtra(EXTRA_NONCE, n),
            PendingIntent.FLAG_ONE_SHOT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0),
        )
        val run = Intent("com.termux.RUN_COMMAND")
            .setClassName(TERMUX, "com.termux.app.RunCommandService")
            .putExtra("com.termux.RUN_COMMAND_PATH", BASH)
            .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-c", script, "mitten-probe"))
            .putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
            .putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", reply)
        val error = try {
            if (ctx.startForegroundService(run) == null) "Termux did not take the request" else null
        } catch (e: RuntimeException) {
            e.message ?: e.toString()
        }
        if (error != null) return set(Report(State.FAILED, detail = error))
        checking = true
        main.post { Agent.onChange?.invoke() }
        main.postDelayed({ if (nonce == n && checking) set(Report(State.NO_ANSWER)) }, TIMEOUT_MS)
    }

    // Probes again only when the last answer is old, so pages can call this on every resume.
    fun refresh(ctx: Context, maxAgeMs: Long = 5_000L) {
        val r = last
        val known = when {
            !installed(ctx) -> State.NOT_INSTALLED
            !granted(ctx) -> State.NOT_GRANTED
            else -> null
        }
        // Reported only when it changes: every report refreshes the pages, which call this again.
        if (known != null) return if (r?.state != known) set(Report(known)) else Unit
        if (checking) return
        if (r == null || r.state == State.NOT_INSTALLED || r.state == State.NOT_GRANTED || System.currentTimeMillis() - r.at > maxAgeMs) probe(ctx)
    }

    private fun set(r: Report) {
        last = r
        checking = false
        Log.i("mitten", "engine ${r.state}${if (r.pi.isNotEmpty()) " pi ${r.pi}" else ""}")
        main.post { Agent.onChange?.invoke() }
    }

    fun read(ctx: Context, result: Bundle?): Report {
        if (result == null) return Report(State.FAILED, detail = "Termux sent no result")
        val errmsg = result.getString("errmsg").orEmpty()
        val stdout = result.getString("stdout").orEmpty()
        val stderr = result.getString("stderr").orEmpty()
        if (errmsg.isNotBlank()) {
            return when {
                errmsg.contains("allow-external-apps") -> Report(State.EXTERNAL_OFF, detail = errmsg)
                // Termux makes its files, bash included, the first time it is opened.
                listOf("does not exist", "not found", "No such file").any { errmsg.contains(it, ignoreCase = true) } -> Report(State.NEVER_OPENED, detail = errmsg)
                else -> Report(State.FAILED, detail = errmsg)
            }
        }
        val facts = stdout.lineSequence().mapNotNull { l -> l.indexOf('=').takeIf { it > 0 }?.let { l.substring(0, it) to l.substring(it + 1).trim() } }.toList()
        fun one(k: String) = facts.firstOrNull { it.first == k }?.second
        if (one("bash") != "1") return Report(State.FAILED, detail = (stderr.ifBlank { stdout }).take(300))
        val pi = one("pi").orEmpty()
        val node = one("node").orEmpty()
        val missing = facts.filter { it.first == "missing" }.map { it.second } +
            listOfNotNull("node".takeIf { node.isEmpty() }, "pi".takeIf { pi.isEmpty() })
        val key = one("key") == "1"
        val ours = token(ctx)
        val paired = ours != null && one("token") == ours
        val state = when {
            missing.isNotEmpty() -> State.NO_TOOLS
            !key -> State.NO_KEY
            !paired -> State.NOT_PAIRED
            else -> State.READY
        }
        return Report(state, pi, node, missing, key, paired)
    }

    // The same short fingerprint the probe prints for Termux's copy; the token itself never leaves either side.
    private fun token(ctx: Context): String? {
        val t = runCatching { File(ctx.filesDir, "token").readLines().firstOrNull()?.trim() }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return null
        return MessageDigest.getInstance("SHA-256").digest(t.toByteArray()).joinToString("") { "%02x".format(it) }.take(16)
    }

    class Result : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            if (intent.action != ACTION_RESULT) return
            // An answer to an older probe could overwrite a newer one.
            if (intent.getIntExtra(EXTRA_NONCE, -1) != nonce) return
            set(read(ctx, intent.getBundleExtra("result")))
        }
    }
}
