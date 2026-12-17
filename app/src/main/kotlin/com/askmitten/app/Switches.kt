package com.askmitten.app

import android.app.NotificationManager
import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock

// The torch, Do Not Disturb and dark theme as one command each, through the system's own APIs instead of taps through
// the shade. Each result is the confirmation, read back from the system after the change.
object Switches {
    const val TORCH_USAGE = "torch takes on or off, such as `phone torch on`; `phone torch` alone says whether it is on"
    const val DND_USAGE = "dnd takes on or off, such as `phone dnd on`; `phone dnd` alone says whether Do Not Disturb is on"
    const val DARK_USAGE = "dark takes on or off, such as `phone dark on`; `phone dark` alone says whether the dark theme is on"
    private const val SETTLE_MS = 1500L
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
}
