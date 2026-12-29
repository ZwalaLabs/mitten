package com.askmitten.app

import android.content.Context
import android.os.SystemClock
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.FutureTask

// A short model call that maps a request onto a few harmless one-step actions (media, torch, Do Not Disturb, volume, brightness, the ringer, an
// alarm, a timer) or says none. The model decides what the user meant; code only refuses anything outside the set.
object Instant {
    // glance: false for an alarm: nothing on the phone shows it, and a wrong hour or day is found only when it doesn't ring.
    class Pick(val command: String, val reply: String, val glance: Boolean)

    private const val MAX_TOKENS = 60
    private const val DEADLINE_MS = 4000
    private const val MAX_TIMER_S = 24 * 60 * 60
    private val DAYS = listOf("sun", "mon", "tue", "wed", "thu", "fri", "sat")
    private val STREAMS = setOf("media", "ring", "alarm", "notification", "call")
    private val LABEL = Regex("^\"([^\"]{1,40})\"$")

    // A pick started when a spoken sentence ended, before the sheet sends it; the run takes it if it asks with the same words soon.
    private class Early(val key: String, val at: Long, val f: FutureTask<Pick?>)
    private const val EARLY_MS = 30_000L

    @Volatile
    private var early: Early? = null

    private fun key(text: String) = text.trim().lowercase().replace(Regex("\\s+"), " ").trimEnd('.', '!', '?', '।')

    fun prefetch(ctx: Context, text: String, then: (Pick?) -> Unit) {
        val k = key(text)
        early?.takeIf { it.key == k }?.let { return }
        val f = FutureTask { runCatching { pick(ctx, text, RunSource.USER, owned = false) }.getOrNull().also(then) }
        early = Early(k, SystemClock.elapsedRealtime(), f)
        Thread(f, "mitten-instant-early").start()
    }

    fun take(text: String): FutureTask<Pick?>? {
        val e = early ?: return null
        early = null
        return e.f.takeIf { e.key == key(text) && SystemClock.elapsedRealtime() - e.at < EARLY_MS }
    }

    fun pick(ctx: Context, task: String, source: RunSource, owned: Boolean = true): Pick? {
        val t0 = SystemClock.elapsedRealtime()
        val system = ctx.assets.open("agent/instant.md").bufferedReader().use { it.readText() }
        val now = SimpleDateFormat("EEEE d MMMM yyyy, HH:mm", Locale.ENGLISH).format(Date())
        val said = Endpoint.said(ctx, listOf(system, "It is now $now.\nRequest: $task"), MAX_TOKENS, source, whole = true, what = "instant", deadlineMs = DEADLINE_MS, owned = owned)
        val p = parse(said)
        // An alarm or timer label is the user's own words, so only the action's kind is logged.
        Log.i(AgentLoop.TAG, "instant: ${p?.command?.split(" ")?.getOrNull(1) ?: "none"} in ${SystemClock.elapsedRealtime() - t0} ms")
        return p
    }

    // The model's two lines as a phone command and the reply, or null for none or anything outside the set.
    fun parse(said: String): Pick? {
        val lines = said.trim().lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.size != 2) return null
        val reply = lines[1].takeIf { it.length in 1..200 } ?: return null
        return command(lines[0])?.let { Pick(it, reply, glance = "SET_ALARM" !in it) }
    }

    private fun command(line: String): String? {
        val w = line.removePrefix("phone ").split(Regex("\\s+(?=(?:[^\"]*\"[^\"]*\")*[^\"]*$)"))
        val label = { s: String? -> s?.let { LABEL.matchEntire(it)?.groupValues?.get(1)?.replace("'", "’") } }
        return when (w[0]) {
            "media" -> w.getOrNull(1)?.takeIf { w.size == 2 && it in setOf("pause", "play", "next", "previous") }?.let { "phone media $it" }
            "torch", "dnd" -> w.getOrNull(1)?.takeIf { w.size == 2 && it in setOf("on", "off") }?.let { "phone ${w[0]} $it" }
            "bright" -> w.getOrNull(1)?.takeIf { w.size == 2 && (it in setOf("up", "down", "auto") || it.toIntOrNull() in 0..100) }?.let { "phone bright $it" }
            "ring" -> w.getOrNull(1)?.takeIf { w.size == 2 && it in setOf("normal", "vibrate", "silent") }?.let { "phone ring $it" }
            "volume" -> if (w.size == 3 && w[1] in STREAMS && (w[2] in setOf("up", "down") || w[2].toIntOrNull() in 0..100)) "phone volume ${w[1]} ${w[2]}" else null
            "alarm" -> alarm(w.drop(1), label)
            "timer" -> {
                val s = w.getOrNull(1)?.toIntOrNull()?.takeIf { it in 1..MAX_TIMER_S } ?: return null
                if (w.size > 3) return null
                val l = if (w.size == 3) label(w[2]) ?: return null else null
                "phone intent android.intent.action.SET_TIMER android.intent.extra.alarm.LENGTH:int=$s" +
                    (l?.let { " 'android.intent.extra.alarm.MESSAGE=$it'" } ?: "") + " android.intent.extra.alarm.SKIP_UI:bool=true"
            }
            else -> null
        }
    }

    private fun alarm(w: List<String>, label: (String?) -> String?): String? {
        val (h, m) = w.getOrNull(0)?.split(":")?.takeIf { it.size == 2 }?.let { it[0].toIntOrNull() to it[1].toIntOrNull() } ?: return null
        if (h !in 0..23 || m !in 0..59 || w.size > 3) return null
        var days: List<Int>? = null
        var l: String? = null
        for (x in w.drop(1)) {
            if (x.startsWith("\"")) l = label(x) ?: return null
            else days = x.lowercase().split(",").map { d -> DAYS.indexOf(d).takeIf { it >= 0 }?.plus(1) ?: return null }.distinct().sorted()
        }
        return "phone intent android.intent.action.SET_ALARM android.intent.extra.alarm.HOUR:int=$h android.intent.extra.alarm.MINUTES:int=$m" +
            (days?.let { " android.intent.extra.alarm.DAYS:ints=${it.joinToString(",")}" } ?: "") +
            (l?.let { " 'android.intent.extra.alarm.MESSAGE=$it'" } ?: "") + " android.intent.extra.alarm.SKIP_UI:bool=true"
    }
}
