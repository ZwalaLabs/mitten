package com.askmitten.app

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.media.AudioManager
import android.provider.Settings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock

// The torch, Do Not Disturb, dark theme, brightness and ringer as one command each, through the system's own APIs instead of taps through
// the shade. Each result is the confirmation, read back from the system after the change.
object Switches {
    const val TORCH_USAGE = "torch takes on or off, such as `phone torch on`; `phone torch` alone says whether it is on"
    const val DND_USAGE = "dnd takes on or off, such as `phone dnd on`; `phone dnd` alone says whether Do Not Disturb is on"
    const val DARK_USAGE = "dark takes on or off, such as `phone dark on`; `phone dark` alone says whether the dark theme is on"
    const val BRIGHT_USAGE = "bright takes a percent, up, down or auto, such as `phone bright 40`; `phone bright` alone says how bright the screen is"
    const val RING_USAGE = "ring takes normal, vibrate or silent, such as `phone ring vibrate`; `phone ring` alone says which it is"
    private const val SETTLE_MS = 1500L
    private const val BRIGHT_STEP = 20
    private const val POLL_MS = 100L

    private fun word(to: String, usage: String): Boolean? = when (to.trim().lowercase()) {
        "on" -> true
        "off" -> false
        else -> throw IllegalArgumentException(usage)
    }

    private fun onOff(b: Boolean) = if (b) "on" else "off"

    private fun settle(want: Boolean, now: () -> Boolean?): Boolean? {
        val end = SystemClock.elapsedRealtime() + SETTLE_MS
        while (now() != want && SystemClock.elapsedRealtime() < end) SystemClock.sleep(POLL_MS)
        return now()
    }

    // Torch state only arrives through a callback, so one stays registered from the first use.
    private val torchOn = HashMap<String, Boolean>()
    private var torchWatched = false

    private fun backFlash(cm: CameraManager): String? = cm.cameraIdList.firstOrNull { id ->
        val c = cm.getCameraCharacteristics(id)
        c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true && c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
    } ?: cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }

    private fun watchTorch(cm: CameraManager) = synchronized(torchOn) {
        if (torchWatched) return
        torchWatched = true
        val t = HandlerThread("mitten-torch").apply { start() }
        cm.registerTorchCallback(object : CameraManager.TorchCallback() {
            override fun onTorchModeChanged(id: String, enabled: Boolean) {
                synchronized(torchOn) { torchOn[id] = enabled }
            }

            override fun onTorchModeUnavailable(id: String) {
                synchronized(torchOn) { torchOn.remove(id) }
            }
        }, Handler(t.looper))
    }

    fun torch(ctx: Context, to: String, note: (String) -> Unit): String {
        val want = if (to.isBlank()) null else runCatching { word(to, TORCH_USAGE) }.getOrElse { return "error: $TORCH_USAGE" }
        val cm = ctx.getSystemService(CameraManager::class.java)
        val id = runCatching { backFlash(cm) }.getOrNull() ?: return "error: this phone has no torch Mitten can reach; tell the user"
        watchTorch(cm)
        // The first callback reports the current state right after registering.
        val state = { synchronized(torchOn) { torchOn[id] } }
        val end = SystemClock.elapsedRealtime() + SETTLE_MS
        while (state() == null && SystemClock.elapsedRealtime() < end) SystemClock.sleep(POLL_MS)
        val before = state()
        if (want == null) return if (before == null) "the torch can't be used right now (the camera may be in use)" else "torch: ${onOff(before)}"
        if (before == want) return "torch: already ${onOff(want)}"
        note(if (want) "turning on the torch" else "turning off the torch")
        runCatching { cm.setTorchMode(id, want) }.onFailure {
            return "error: the torch can't be used right now (${it.message ?: it.javaClass.simpleName}); the camera may be in use, so tell the user"
        }
        val after = settle(want, state)
        return if (after == want) "torch: ${onOff(want)}" else "error: the torch didn't turn ${onOff(want)}; tell the user"
    }

    private fun dndOn(nm: NotificationManager) = nm.currentInterruptionFilter.let { it != NotificationManager.INTERRUPTION_FILTER_ALL && it != NotificationManager.INTERRUPTION_FILTER_UNKNOWN }

    // Android grants an app whose notification listener is on the right to change Do Not Disturb.
    fun dnd(ctx: Context, to: String, note: (String) -> Unit): String {
        val want = if (to.isBlank()) null else runCatching { word(to, DND_USAGE) }.getOrElse { return "error: $DND_USAGE" }
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val before = dndOn(nm)
        if (want == null) return "Do Not Disturb: ${onOff(before)}"
        if (before == want) return "Do Not Disturb: already ${onOff(want)}"
        if (!nm.isNotificationPolicyAccessGranted) {
            return "error: Mitten can't change Do Not Disturb without notification access; open it with `phone intent android.settings.ZEN_MODE_SETTINGS` and turn it ${onOff(want)} there"
        }
        note(if (want) "turning on Do Not Disturb" else "turning off Do Not Disturb")
        runCatching { nm.setInterruptionFilter(if (want) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL) }
            .onFailure { return "error: Android refused to change Do Not Disturb (${it.javaClass.simpleName}); open it with `phone intent android.settings.ZEN_MODE_SETTINGS`" }
        val after = settle(want) { dndOn(nm) }
        return if (after == want) "Do Not Disturb: ${onOff(want)}" else "error: Do Not Disturb didn't turn ${onOff(want)}; open it with `phone intent android.settings.ZEN_MODE_SETTINGS`"
    }

    private fun darkOn(ctx: Context): Boolean = when (ctx.getSystemService(UiModeManager::class.java).nightMode) {
        UiModeManager.MODE_NIGHT_YES -> true
        UiModeManager.MODE_NIGHT_NO -> false
        else -> ctx.applicationContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    }

    // Null when Android won't let an app switch the theme, which is most phones: the caller opens its settings page instead.
    fun dark(ctx: Context, to: String, note: (String) -> Unit): String? {
        val want = if (to.isBlank()) null else runCatching { word(to, DARK_USAGE) }.getOrElse { return "error: $DARK_USAGE" }
        val before = darkOn(ctx)
        if (want == null) return "dark theme: ${onOff(before)}"
        if (before == want) return "dark theme: already ${onOff(want)}"
        note(if (want) "turning on the dark theme" else "turning off the dark theme")
        // Locked to apps with MODIFY_DAY_NIGHT_MODE on most phones, where it does nothing.
        runCatching { ctx.getSystemService(UiModeManager::class.java).nightMode = if (want) UiModeManager.MODE_NIGHT_YES else UiModeManager.MODE_NIGHT_NO }
        return if (settle(want) { darkOn(ctx) } == want) "dark theme: ${onOff(want)}" else null
    }

    fun darkFallback(want: String, opened: String): String {
        val w = want.trim().lowercase()
        return if (opened.startsWith("error:")) "error: Android lets no app switch the dark theme by itself on this phone, and it has no direct page for it: " +
            "open Settings, search for dark, and turn it $w there"
        else "Android lets no app switch the dark theme by itself on this phone, so Mitten opened its settings page: turn the dark theme $w there " +
            "with one tap, then check it once.\n$opened"
    }

    // A percent here is the shade slider's, not the raw setting's; stock Android's slider is on a perceptual curve (BrightnessUtils in SystemUI).
    private const val GAMMA_R = 0.5
    private const val GAMMA_A = 0.17883277
    private const val GAMMA_B = 0.28466892
    private const val GAMMA_C = 0.55991073

    private fun range(ctx: Context): Pair<Int, Int> {
        val pm = ctx.getSystemService(android.os.PowerManager::class.java)
        fun power(name: String) = runCatching { pm.javaClass.getMethod(name).invoke(pm) as Int }.getOrNull()
        fun cfg(name: String) = Resources.getSystem().getIdentifier(name, "integer", "android").takeIf { it != 0 }
            ?.let { runCatching { Resources.getSystem().getInteger(it) }.getOrNull() }
        val lo = power("getMinimumScreenBrightnessSetting") ?: cfg("config_screenBrightnessSettingMinimum") ?: 1
        val hi = power("getMaximumScreenBrightnessSetting") ?: cfg("config_screenBrightnessSettingMaximum") ?: 255
        return if (hi > lo) lo to hi else 1 to 255
    }

    // ColorOS shows apps a 0..255 value, stores it times 8, and draws its slider linear in that; stock Android's slider follows
    // the curve (measured on the Oppo CPH1931 and the emulator, Dec 2026).
    private fun curved(hi: Int) = hi <= 255 && android.os.Build.MANUFACTURER.lowercase() !in setOf("oppo", "realme", "oneplus")

    private fun toPercent(raw: Int, lo: Int, hi: Int): Int {
        if (!curved(hi)) return Math.round((raw - lo) * 100.0 / (hi - lo)).toInt().coerceIn(0, 100)
        val n = ((raw - lo).toDouble() / (hi - lo)).coerceIn(0.0, 1.0) * 12
        val g = if (n <= 1) Math.sqrt(n) * GAMMA_R else GAMMA_A * Math.log(n - GAMMA_B) + GAMMA_C
        return Math.round(g.coerceIn(0.0, 1.0) * 100).toInt()
    }

    private fun toRaw(percent: Int, lo: Int, hi: Int): Int {
        if (!curved(hi)) return Math.round(lo + (hi - lo) * percent.coerceIn(0, 100) / 100.0).toInt()
        val g = percent.coerceIn(0, 100) / 100.0
        val r = if (g <= GAMMA_R) (g / GAMMA_R).let { it * it } else Math.exp((g - GAMMA_C) / GAMMA_A) + GAMMA_B
        return Math.round(lo + (hi - lo) * (r.coerceIn(0.0, 12.0) / 12)).toInt()
    }

    private fun brightNow(ctx: Context): Pair<Int, Boolean> {
        val (lo, hi) = range(ctx)
        val raw = Settings.System.getInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS, hi)
        val auto = Settings.System.getInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, 0) == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
        return toPercent(raw, lo, hi) to auto
    }

    private fun brightLine(p: Pair<Int, Boolean>) = "brightness: ${p.first}%" + if (p.second) ", adaptive brightness on" else ""

    fun bright(ctx: Context, to: String, note: (String) -> Unit): String {
        val before = brightNow(ctx)
        val w = to.trim().lowercase().removeSuffix("%")
        if (w.isEmpty()) return brightLine(before)
        val target: Int? = when (w) {
            "auto" -> null
            "up" -> (before.first + BRIGHT_STEP).coerceAtMost(100)
            "down" -> (before.first - BRIGHT_STEP).coerceAtLeast(0)
            else -> w.toIntOrNull()?.takeIf { it in 0..100 } ?: return "error: $BRIGHT_USAGE"
        }
        if (!Settings.System.canWrite(ctx)) return writeOff(ctx)
        val cr = ctx.contentResolver
        note(if (target == null) "turning on adaptive brightness" else "setting brightness to $target%")
        runCatching {
            if (target == null) Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC)
            else {
                val (lo, hi) = range(ctx)
                Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
                Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, toRaw(target, lo, hi))
            }
        }.onFailure { return "error: Android refused to change brightness (${it.javaClass.simpleName}); use the shade's slider (`phone notifications`)" }
        val after = brightNow(ctx)
        val ok = if (target == null) after.second else !after.second && Math.abs(after.first - target) <= 2
        return if (ok) brightLine(after) + if (before.second && target != null) " (it was adaptive; now it stays where it is set)" else ""
        else "error: brightness didn't change (${brightLine(after)}); use the shade's slider (`phone notifications`)"
    }

    // Mitten's own settings are off limits to the agent, so the app opens the page itself and the user flips the switch.
    private fun writeOff(ctx: Context): String {
        val opened = runCatching {
            ctx.startActivity(
                android.content.Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, android.net.Uri.parse("package:${ctx.packageName}"))
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.isSuccess
        return if (opened) "error: brightness needs the user to allow \"Modify system settings\" for Mitten once, and only they may turn it on. " +
            "Mitten opened that page: hand it over with phone wait \"turn on the switch on this page\", then set the brightness again"
        else "error: brightness needs the user to allow \"Modify system settings\" for Mitten once in Settings, and only they may turn it on; " +
            "until then use the shade's slider (`phone notifications`)"
    }

    private fun ringWord(m: Int) = when (m) {
        AudioManager.RINGER_MODE_SILENT -> "silent"
        AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
        else -> "normal"
    }

    fun ring(ctx: Context, to: String, note: (String) -> Unit): String {
        val am = ctx.getSystemService(AudioManager::class.java)
        val before = am.ringerMode
        if (to.isBlank()) return "ringer: ${ringWord(before)}"
        val want = when (to.trim().lowercase()) {
            "normal", "on", "sound" -> AudioManager.RINGER_MODE_NORMAL
            "vibrate" -> AudioManager.RINGER_MODE_VIBRATE
            "silent", "off" -> AudioManager.RINGER_MODE_SILENT
            else -> return "error: $RING_USAGE"
        }
        if (before == want) return "ringer: already ${ringWord(want)}"
        note("setting the ringer to ${ringWord(want)}")
        // Silent, and leaving it, count as a Do Not Disturb change on Android 7 and later.
        runCatching { am.ringerMode = want }.onFailure {
            return "error: Android won't let Mitten switch to or from silent without notification access (${it.javaClass.simpleName}); " +
                "use `phone ring vibrate`, or open `phone intent android.settings.SOUND_SETTINGS`"
        }
        val end = SystemClock.elapsedRealtime() + SETTLE_MS
        while (am.ringerMode != want && SystemClock.elapsedRealtime() < end) SystemClock.sleep(POLL_MS)
        return if (am.ringerMode == want) "ringer: ${ringWord(want)}" else "error: the ringer stayed ${ringWord(am.ringerMode)}; open `phone intent android.settings.SOUND_SETTINGS`"
    }

    fun nextAlarm(ctx: Context): String {
        val next = ctx.getSystemService(AlarmManager::class.java).nextAlarmClock ?: return "no alarm is set"
        val at = SimpleDateFormat("EEEE d MMMM, HH:mm", Locale.ENGLISH).format(Date(next.triggerTime))
        val app = next.showIntent?.creatorPackage?.takeUnless(Gate::isPrivate)?.let { Skills.label(ctx, it) }
        return "next alarm: $at" + (app?.let { " (set in $it)" } ?: "")
    }
}
