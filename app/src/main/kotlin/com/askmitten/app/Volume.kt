package com.askmitten.app

import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager

// Volume through Android's own API: phone makers draw their own sliders in Settings (ColorOS shows bare numbers), which
// the screen can't move, and an app may set these streams without a permission.
object Volume {
    private val STREAMS = linkedMapOf(
        "media" to AudioManager.STREAM_MUSIC,
        "ring" to AudioManager.STREAM_RING,
        "alarm" to AudioManager.STREAM_ALARM,
        "notification" to AudioManager.STREAM_NOTIFICATION,
        "call" to AudioManager.STREAM_VOICE_CALL,
    )
    private const val STEP = 20
    private val DND = setOf(
        NotificationManager.INTERRUPTION_FILTER_PRIORITY, NotificationManager.INTERRUPTION_FILTER_ALARMS, NotificationManager.INTERRUPTION_FILTER_NONE,
    )
    const val USAGE = "volume needs a stream (media, ring, alarm, notification or call) and a percent from 0 to 100, up or down, " +
        "such as `phone volume media 30`; `phone volume` alone lists them"

    private fun pct(am: AudioManager, s: Int, index: Int = am.getStreamVolume(s)): Int =
        am.getStreamMaxVolume(s).let { max -> if (max <= 0) 0 else Math.round(index * 100f / max) }

    private fun ringer(am: AudioManager) = when (am.ringerMode) {
        AudioManager.RINGER_MODE_SILENT -> "silent"
        AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
        else -> "normal"
    }

    fun levels(ctx: Context): String {
        val am = ctx.getSystemService(AudioManager::class.java)
        return STREAMS.entries.joinToString("\n") { "${it.key}: ${pct(am, it.value)}%" } + "\nringer: ${ringer(am)}" +
            if (am.isMusicActive) "\nsomething is playing now (media)" else ""
    }

    // note runs once the request is valid, so a typo never shows the user a step that didn't happen.
    fun set(ctx: Context, stream: String, to: String, note: (String) -> Unit): String {
        val key = stream.trim().lowercase()
        val s = STREAMS[key] ?: return "error: $USAGE"
        val name = "$key volume"
        val am = ctx.getSystemService(AudioManager::class.java)
        val before = am.getStreamVolume(s)
        if (to.isBlank()) return "$name: ${pct(am, s, before)}%"
        val t = to.trim().lowercase().removeSuffix("%")
        val want = when {
            t == "up" -> pct(am, s, before) + STEP
            t == "down" -> pct(am, s, before) - STEP
            // "+10" would read as 10%, a big drop from wherever it is.
            t.startsWith("+") || t.startsWith("-") -> return "error: $USAGE"
            else -> t.toDoubleOrNull()?.takeIf { it in 0.0..100.0 }?.let { Math.round(it).toInt() } ?: return "error: $USAGE"
        }.coerceIn(0, 100)
        if (am.isVolumeFixed) return "error: this phone keeps its volume fixed, so it can't be changed; tell the user"
        // Changing the ring volume (notification follows ring on many phones) can end Do Not Disturb, which the user turns off themselves.
        val ringLike = s == AudioManager.STREAM_RING || s == AudioManager.STREAM_NOTIFICATION
        if (ringLike && ctx.getSystemService(NotificationManager::class.java).currentInterruptionFilter in DND)
            return "error: Do Not Disturb is on, and changing the $name could turn it off; tell the user instead"
        val max = am.getStreamMaxVolume(s)
        val min = if (android.os.Build.VERSION.SDK_INT >= 28) am.getStreamMinVolume(s) else 0
        val index = Math.round(want * max / 100f).coerceIn(min, max)
        val step = if (want < pct(am, s, min)) " (the lowest it goes)" else if (pct(am, s, index) != want) " (the nearest step to $want%)" else ""
        if (index == before) return "$name: already ${pct(am, s, before)}%$step"
        note("setting the $name")
        try {
            am.setStreamVolume(s, index, AudioManager.FLAG_SHOW_UI)
        } catch (e: SecurityException) {
            return "error: Android won't let Mitten change the $name here (it would change Do Not Disturb); for silent use a \"Silent mode\" switch, otherwise tell the user"
        }
        val after = am.getStreamVolume(s)
        if (after == before) return "error: $name stayed at ${pct(am, s, after)}%; the phone didn't take the change, so tell the user"
        return "$name: ${pct(am, s, before)}% → ${pct(am, s, after)}%$step" + if (ringLike) ", ringer ${ringer(am)}" else ""
    }
}
