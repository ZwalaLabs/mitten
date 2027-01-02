package com.askmitten.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import org.json.JSONObject
import kotlin.concurrent.thread

// Mitten is installed from a file, so no store tells its users that a newer version is out.
object NewVersion {
    private const val LATEST = "https://askmitten.com/api/release"
    private const val DAY_MS = 86_400_000L
    private const val TIMEOUT_MS = 5_000
    private val VERSION = Regex("(\\d{1,6})\\.(\\d{1,6})\\.(\\d{1,6})")

    fun newer(latest: String, mine: String): Boolean {
        val (a, b) = listOf(latest, mine).map { v -> VERSION.matchEntire(v)?.groupValues?.drop(1)?.map(String::toInt) ?: return false }
        return a.zip(b).firstOrNull { (x, y) -> x != y }?.let { (x, y) -> x > y } ?: false
    }

    fun available(ctx: Context) = Prefs.latestVersion(ctx).takeIf { newer(it, BuildConfig.VERSION_NAME) }

    const val OPEN = "open the download page"

    fun page() = Intent(Intent.ACTION_VIEW, Uri.parse("https://askmitten.com/download/"))

    fun check(context: Context) {
        val ctx = context.applicationContext
        val now = System.currentTimeMillis()
        if (now - Prefs.versionCheckedAt(ctx) in 0 until DAY_MS || Endpoint.offline(ctx)) return
        Prefs.setVersionCheckedAt(ctx, now)
        thread(name = "new-version", isDaemon = true) {
            runCatching {
                Prefs.setLatestVersion(ctx, latest(ctx))
                val v = available(ctx) ?: return@runCatching
                Agent.onChange?.invoke()
                if (!BuildConfig.DEBUG && Prefs.toldVersion(ctx) != v && Agent.versionNotice(ctx, "Mitten $v is out")) Prefs.setToldVersion(ctx, v)
            }.onFailure { Log.i("mitten", "couldn't check for a new version: ${it.javaClass.simpleName}") }
        }
    }

    @Volatile
    private var saidTooOld = false

    // A rule's check that was turned away ends in no answer that could say so.
    fun tooOld(ctx: Context) {
        if (saidTooOld) return
        saidTooOld = Agent.versionNotice(ctx, "Mitten needs its newest version", "This one is too old, so your rules can't run. ")
        Log.i("mitten", "told that this version is too old: $saidTooOld")
    }

    private fun latest(ctx: Context): String {
        val c = Endpoint.open(ctx, LATEST)
        c.connectTimeout = TIMEOUT_MS
        c.readTimeout = TIMEOUT_MS
        // Android's own user agent names the phone's model and Android version.
        c.setRequestProperty("User-Agent", "Mitten")
        try {
            return JSONObject(c.inputStream.bufferedReader().use { it.readText() }).optString("version")
        } finally {
            c.disconnect()
        }
    }
}
