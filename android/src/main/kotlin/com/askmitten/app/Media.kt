package com.askmitten.app

import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import android.view.KeyEvent

// Play, pause and skip through the player's own media session, so one command works in any app from any screen, where the
// app's buttons hide until the video is tapped. Reading other apps' sessions needs the notification access rules already use.
object Media {
    const val USAGE = "media takes pause, play, next or previous, such as `phone media pause`; `phone media` alone says what is playing"
    private const val SETTLE_MS = 4000L
    private const val POLL_MS = 200L
    private const val MAX_TITLE = 100

    private const val KEPT = "something is playing in an app on the user's own list of apps you stay out of, so you can't say what it is or control it; " +
        "tell them so, kindly, and that they can change that in Mitten's settings, under \u201capps i stay out of\u201d"

    private fun sessions(ctx: Context): List<MediaController>? = runCatching {
        ctx.getSystemService(MediaSessionManager::class.java).getActiveSessions(ComponentName(ctx, NotifReader::class.java))
    }.getOrNull()

    private fun playing(c: MediaController) = c.playbackState?.state in setOf(
        PlaybackState.STATE_PLAYING, PlaybackState.STATE_BUFFERING, PlaybackState.STATE_CONNECTING,
        PlaybackState.STATE_FAST_FORWARDING, PlaybackState.STATE_REWINDING,
        PlaybackState.STATE_SKIPPING_TO_NEXT, PlaybackState.STATE_SKIPPING_TO_PREVIOUS, PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM,
    )

    private fun state(c: MediaController) = when (c.playbackState?.state) {
        PlaybackState.STATE_PLAYING, PlaybackState.STATE_FAST_FORWARDING, PlaybackState.STATE_REWINDING -> "playing"
        PlaybackState.STATE_PAUSED -> "paused"
        PlaybackState.STATE_ERROR -> "stopped with an error"
        else -> if (playing(c)) "starting" else "stopped"
    }

    private fun title(c: MediaController): String? = c.metadata?.let { m ->
        (m.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) ?: m.getString(MediaMetadata.METADATA_KEY_TITLE))?.trim()?.takeIf { it.isNotEmpty() }
    }

    // As NotifReader.open, for a player in the shade: one that outlives its app's session can't be told, so it isn't sure.
    fun open(ctx: Context, card: Set<String>): Boolean {
        val (kept, rest) = (sessions(ctx) ?: return false).partition { Gate.isPrivate(it.packageName) }
        fun shows(c: MediaController) = title(c)?.replace(Regex("\\s+"), " ") in card
        return rest.any(::shows) && kept.none(::shows)
    }

    private fun line(ctx: Context, c: MediaController): String {
        val m = c.metadata
        val by = (m?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: m?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE))?.trim()?.takeIf { it.isNotEmpty() }
        val t = title(c)?.let { if (it.length > MAX_TITLE) it.take(MAX_TITLE - 1) + "…" else it }
        return "${Skills.label(ctx, c.packageName)}: ${state(c)}" + (t?.let { " “$it”" } ?: "") + (by?.let { " by $it" } ?: "")
    }

    // read runs only when a title or artist comes back: until then no one else's words reached the run, so its links stay unchecked.
    fun now(ctx: Context, read: () -> Unit): String {
        val (kept, all) = (sessions(ctx) ?: return blind(ctx)).partition { Gate.isPrivate(it.packageName) }
        val active = all.filter { it.playbackState != null || it.metadata != null }
        val unnamed = if (kept.any(::playing)) KEPT else null
        if (active.isEmpty()) return unnamed ?: if (music(ctx)) "something is playing, but no app says what" else "nothing is playing"
        read()
        return (active.map { line(ctx, it) } + listOfNotNull(unnamed)).joinToString("\n")
    }

    // note runs once the request is valid, so a typo never shows the user a step that didn't happen.
    fun press(ctx: Context, what: String, note: (String) -> Unit): String {
        val w = what.trim().lowercase()
        if (w !in setOf("pause", "play", "next", "previous")) return "error: $USAGE"
        val (kept, all) = (sessions(ctx) ?: return key(ctx, w, note)).partition { Gate.isPrivate(it.packageName) }
        val live = all.firstOrNull(::playing)
        if (live == null && w != "play" && kept.any(::playing)) return "error: not done: $KEPT"
        val c = when (w) {
            "play" -> live ?: all.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PAUSED } ?: all.firstOrNull()
            else -> live ?: all.firstOrNull()
        } ?: return when (w) {
            "play" -> "error: no app has anything to play; open the app and start it there"
            "pause" -> "nothing is playing, so nothing was paused. That is the answer: tell the user, with nothing to check"
            else -> "error: nothing is playing, so there is nothing to skip"
        }
        val app = Skills.label(ctx, c.packageName)
        if (w == "pause" && !playing(c)) return "already ${state(c)}: ${line(ctx, c)}"
        if (w == "play" && playing(c)) return "already playing: ${line(ctx, c)}"
        val skip = if (w == "next") PlaybackState.ACTION_SKIP_TO_NEXT else PlaybackState.ACTION_SKIP_TO_PREVIOUS
        // Some players leave actions at 0 and skip anyway, so only a list that leaves the skip out counts as no.
        val actions = c.playbackState?.actions ?: 0L
        if ((w == "next" || w == "previous") && actions != 0L && (actions and skip) == 0L) return "error: $app can't skip from here; use its own $w button"
        val before = title(c)
        note(when (w) { "pause" -> "pausing $app"; "play" -> "playing $app"; "next" -> "skipping to the next one in $app"; else -> "going to the one before in $app" })
        val t = c.transportControls
        when (w) {
            "pause" -> t.pause()
            "play" -> t.play()
            "next" -> t.skipToNext()
            else -> t.skipToPrevious()
        }
        val end = SystemClock.elapsedRealtime() + SETTLE_MS
        fun moved() = title(c) != before
        // A skip loads the next one stopped for a moment, so it waits for that to play too.
        fun took() = when (w) {
            "pause" -> !playing(c)
            "play" -> playing(c)
            else -> moved() && c.playbackState?.state == PlaybackState.STATE_PLAYING
        }
        while (!took() && SystemClock.elapsedRealtime() < end) SystemClock.sleep(POLL_MS)
        if (took() || (w == "next" || w == "previous") && moved()) return line(ctx, c)
        return when (w) {
            "next", "previous" -> "error: $app didn't change what it plays (${line(ctx, c)}); use its own $w button"
            else -> "error: $app didn't $w (${line(ctx, c)}); use its own ${if (w == "pause") "Pause" else "Play"} button"
        }
    }

    private fun music(ctx: Context) = ctx.getSystemService(AudioManager::class.java).isMusicActive

    private fun blind(ctx: Context) =
        (if (music(ctx)) "something is playing" else "nothing seems to be playing") + "; without notification access Mitten can't tell which app, so check with `phone screen`"

    // Without notification access the key goes to whichever app last played, as a headset button would.
    private fun key(ctx: Context, w: String, note: (String) -> Unit): String {
        val code = when (w) {
            "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            else -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
        }
        if (w == "pause" && !music(ctx)) return "nothing seems to be playing"
        note(if (w == "pause") "pausing" else if (w == "play") "playing" else "skipping")
        val am = ctx.getSystemService(AudioManager::class.java)
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        SystemClock.sleep(1000)
        val on = music(ctx)
        return when (w) {
            "pause" -> if (!on) "paused" else "error: something still plays after the pause key; use the app's own Pause button"
            "play" -> if (on) "playing again" else "error: nothing plays after the play key; use the app's own Play button"
            else -> "pressed $w; " + if (on) "something is playing" else "nothing is playing now"
        }
    }
}
