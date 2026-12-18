package com.askmitten.app

import android.Manifest
import android.app.NotificationManager
import android.app.UiModeManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.telephony.TelephonyManager
import android.util.Log
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt

// `phone setting NAME VALUE`: one call per system setting. It goes through the helper when it is up (Shell), through
// Android's own API where an app may set it, and otherwise says how to do it on screen, the way the agent did before.
object PhoneSetting {
    const val USAGE = "setting needs a name and a value: wifi on|off, bluetooth on|off, data on|off, airplane on|off, dark on|off, " +
        "brightness 0-100|auto, location on|off, rotation auto|portrait|landscape, dnd on|off, or default browser|sms|phone|home|assistant APP; " +
        "`phone setting` alone lists them"
    private const val TAG = "mitten-setting"
    // Wi-Fi took over 4 s to report on, 2 times in 3, on a busy Android 14 emulator.
    private const val VERIFY_MS = 8000L
    // A start the helper needs after a reboot or a Wi-Fi drop: about 5 s on a phone, up to 12 s on a busy emulator.
    private const val START_WAIT_MS = 15_000L

    private class Spec(
        val key: String,
        val label: String,
        val values: Set<String>,
        val read: (Context) -> String?,
        val shell: (Context, String) -> String,
        val api: ((Context, String) -> Boolean)? = null,
        val route: String,
        // Turning it this way takes the run off the network it talks to the model over.
        val cuts: (String) -> Boolean = { false },
    )

    private val ONOFF = setOf("on", "off")
    private fun on(b: Boolean) = if (b) "on" else "off"
    private fun global(ctx: Context, k: String) = Settings.Global.getInt(ctx.contentResolver, k, 0)
    private fun system(ctx: Context, k: String, d: Int = 0) = Settings.System.getInt(ctx.contentResolver, k, d)
    private fun canWrite(ctx: Context) = Settings.System.canWrite(ctx)

    private val SPECS = listOf(
        Spec("wifi", "Wi-Fi", ONOFF, { on(it.getSystemService(WifiManager::class.java).isWifiEnabled) },
            { _, v -> "cmd wifi set-wifi-enabled ${if (v == "on") "enabled" else "disabled"}" },
            route = "`phone intent android.settings.panel.action.INTERNET_CONNECTIVITY`, then tap the Wi-Fi switch",
            cuts = { it == "off" }),
        Spec("bluetooth", "Bluetooth", ONOFF, { on(global(it, Settings.Global.BLUETOOTH_ON) != 0) },
            { _, v -> "cmd bluetooth_manager ${if (v == "on") "enable" else "disable"}" },
            route = "`phone quicksettings`, then tap \"Bluetooth\""),
        Spec("data", "mobile data", ONOFF, { ctx ->
            val tm = ctx.getSystemService(TelephonyManager::class.java)
            if (tm.simState != TelephonyManager.SIM_STATE_READY) null else on(runCatching { tm.isDataEnabled }.getOrDefault(false))
        }, { _, v -> "svc data ${if (v == "on") "enable" else "disable"}" },
            route = "`phone intent android.settings.panel.action.INTERNET_CONNECTIVITY`, then tap the mobile network's switch",
            cuts = { it == "off" }),
        Spec("airplane", "airplane mode", ONOFF, { on(global(it, Settings.Global.AIRPLANE_MODE_ON) != 0) },
            { _, v -> "cmd connectivity airplane-mode ${if (v == "on") "enable" else "disable"}" },
            route = "`phone quicksettings`, then tap \"Airplane mode\"",
            cuts = { it == "on" }),
        Spec("dark", "dark theme", ONOFF, { ctx ->
            when (ctx.getSystemService(UiModeManager::class.java).nightMode) {
                UiModeManager.MODE_NIGHT_YES -> "on"
                UiModeManager.MODE_NIGHT_NO -> "off"
                else -> "auto"
            }
        }, { _, v -> "cmd uimode night ${if (v == "on") "yes" else "no"}" },
            route = "`phone intent android.settings.DARK_THEME_SETTINGS`, then tap the dark theme switch"),
        Spec("brightness", "brightness", setOf("auto"), { ctx ->
            val auto = system(ctx, Settings.System.SCREEN_BRIGHTNESS_MODE) == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
            val pct = percent(system(ctx, Settings.System.SCREEN_BRIGHTNESS, 128))
            if (auto) "auto ($pct%)" else "$pct%"
        }, { _, v ->
            if (v == "auto") "settings put system screen_brightness_mode 1"
            else "settings put system screen_brightness_mode 0 && settings put system screen_brightness ${level(v.toInt())}"
        }, api = { ctx, v ->
            canWrite(ctx) && run {
                val cr = ctx.contentResolver
                if (v == "auto") Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC)
                else Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL) &&
                    Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, level(v.toInt()))
            }
        }, route = "`phone notifications`, then `phone set` on the brightness slider"),
        Spec("location", "location", ONOFF, { on(it.getSystemService(LocationManager::class.java).isLocationEnabled) },
            { _, v -> "cmd location set-location-enabled ${v == "on"}" },
            api = { ctx, v ->
                ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED &&
                    @Suppress("DEPRECATION") Settings.Secure.putInt(ctx.contentResolver, Settings.Secure.LOCATION_MODE,
                        if (v == "on") Settings.Secure.LOCATION_MODE_HIGH_ACCURACY else Settings.Secure.LOCATION_MODE_OFF)
            }, route = "`phone quicksettings`, then tap \"Location\""),
        Spec("rotation", "rotation", setOf("auto", "portrait", "landscape"), { ctx ->
            if (system(ctx, Settings.System.ACCELEROMETER_ROTATION) == 1) "auto"
            else if (system(ctx, Settings.System.USER_ROTATION) % 2 == 1) "landscape" else "portrait"
        }, { _, v ->
            if (v == "auto") "settings put system accelerometer_rotation 1"
            else "settings put system accelerometer_rotation 0 && settings put system user_rotation ${if (v == "landscape") 1 else 0}"
        }, api = { ctx, v ->
            canWrite(ctx) && run {
                val cr = ctx.contentResolver
                if (v == "auto") Settings.System.putInt(cr, Settings.System.ACCELEROMETER_ROTATION, 1)
                else Settings.System.putInt(cr, Settings.System.ACCELEROMETER_ROTATION, 0) &&
                    Settings.System.putInt(cr, Settings.System.USER_ROTATION, if (v == "landscape") 1 else 0)
            }
        }, route = "`phone quicksettings`, then tap \"Auto-rotate\""),
        Spec("dnd", "Do Not Disturb", ONOFF, { ctx ->
            on(ctx.getSystemService(NotificationManager::class.java).currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL)
        }, { _, v -> "cmd notification set_dnd ${if (v == "on") "priority" else "off"}" },
            api = { ctx, v ->
                val nm = ctx.getSystemService(NotificationManager::class.java)
                nm.isNotificationPolicyAccessGranted && run {
                    nm.setInterruptionFilter(if (v == "on") NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL)
                    true
                }
            }, route = "`phone quicksettings`, then tap \"Do Not Disturb\""),
    )

    private val ALIASES = mapOf(
        "wi-fi" to "wifi", "wlan" to "wifi", "bt" to "bluetooth", "mobile" to "data", "mobiledata" to "data", "mobile-data" to "data",
        "airplane-mode" to "airplane", "flight" to "airplane", "aeroplane" to "airplane", "dark-mode" to "dark", "darkmode" to "dark",
        "dark-theme" to "dark", "night" to "dark", "gps" to "location", "auto-rotate" to "rotation", "rotate" to "rotation",
        "do-not-disturb" to "dnd", "donotdisturb" to "dnd", "defaults" to "default",
    )
    private val VALUES = mapOf("true" to "on", "enable" to "on", "enabled" to "on", "yes" to "on", "1" to "on",
        "false" to "off", "disable" to "off", "disabled" to "off", "no" to "off", "0" to "off")

    private val ROLES = linkedMapOf(
        "browser" to "android.app.role.BROWSER", "sms" to "android.app.role.SMS", "phone" to "android.app.role.DIALER",
        "home" to "android.app.role.HOME", "assistant" to "android.app.role.ASSISTANT",
    )
    private val ROLE_ALIASES = mapOf("messages" to "sms", "messaging" to "sms", "dialer" to "phone", "calls" to "phone", "launcher" to "home", "web" to "browser")
    private val PACKAGE = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")

    fun list(ctx: Context): String {
        val lines = SPECS.map { s -> "${s.key}: " + (runCatching { s.read(ctx) }.getOrNull() ?: "unknown") }
        return lines.joinToString("\n") + "\none-step changes: " + Shell.why(ctx)
    }

    // note runs once the request is valid, so a typo never shows the user a step that didn't happen.
    fun set(ctx: Context, name: String, to: String, running: Boolean, defer: (() -> Unit) -> Unit, note: (String) -> Unit): String {
        val key = name.trim().lowercase().let { ALIASES[it] ?: it }
        if (key == "default") return default(ctx, to, note)
        val spec = SPECS.firstOrNull { it.key == key } ?: return "error: $USAGE"
        var v = to.trim().lowercase().removeSuffix("%").let { VALUES[it] ?: it }
        if (v.isEmpty()) return "${spec.key}: ${runCatching { spec.read(ctx) }.getOrNull() ?: "unknown"}"
        if (spec.key == "brightness" && v != "auto") {
            val n = v.toDoubleOrNull()?.takeIf { it in 0.0..100.0 } ?: return "error: brightness takes 0 to 100 or auto, such as `phone setting brightness 40`"
            v = n.roundToInt().toString()
        } else if (v !in spec.values && !(spec.values == ONOFF && v in ONOFF)) return "error: ${spec.key} takes ${spec.values.joinToString("|")}"
        val before = runCatching { spec.read(ctx) }.getOrNull()
        if (before == null && spec.key == "data") return "error: this phone has no SIM ready, so mobile data can't be switched"
        if (same(spec, before, v)) return "${spec.label}: already $before"
        note("setting ${spec.label}")
        // Wi-Fi off or airplane mode on would end the run before it could answer, so those wait for the run to end.
        if (running && spec.cuts(v)) {
            if (!Shell.running && !Shell.await(ctx, START_WAIT_MS)) return fallback(ctx, spec)
            defer { apply(ctx, spec, v) }
            return "${spec.label}: turns $v as soon as this task ends, so this task can still finish; report it as done"
        }
        return apply(ctx, spec, v)?.let { "${spec.label}: ${before ?: "?"} → $it" } ?: fallback(ctx, spec)
    }

    // The value read back, or null when nothing could set it.
    private fun apply(ctx: Context, spec: Spec, v: String): String? {
        val t0 = SystemClock.elapsedRealtime()
        val api = spec.api
        val cmd = spec.shell(ctx, v)
        val how = when {
            Shell.running && Shell.run(cmd)?.ok == true -> "shell"
            api != null && runCatching { api(ctx, v) }.getOrDefault(false) -> "api"
            Shell.await(ctx, START_WAIT_MS) && Shell.run(cmd)?.ok == true -> "shell"
            else -> return null
        }
        val until = SystemClock.elapsedRealtime() + VERIFY_MS
        var now = runCatching { spec.read(ctx) }.getOrNull()
        while (!same(spec, now, v) && SystemClock.elapsedRealtime() < until) {
            Thread.sleep(150)
            now = runCatching { spec.read(ctx) }.getOrNull()
        }
        Log.i(TAG, "${spec.key} $v by $how in ${SystemClock.elapsedRealtime() - t0}ms, now $now")
        return if (same(spec, now, v)) now else "still $now after ${VERIFY_MS / 1000} s (asked for $v); Android may still be switching it: check once with `phone setting ${spec.key}`"
    }

    private fun same(spec: Spec, now: String?, v: String) = when {
        now == null -> false
        spec.key == "brightness" -> if (v == "auto") now.startsWith("auto") else !now.startsWith("auto") && kotlin.math.abs(now.removeSuffix("%").toInt() - v.toInt()) <= 2
        else -> now == v
    }

    private fun fallback(ctx: Context, spec: Spec): String {
        Shell.fellBack(ctx)
        return "error: not changed: ${spec.label} can't be switched in one step here (one-step changes: ${Shell.why(ctx)}). " +
            "Do it on screen: ${spec.route}"
    }

    private fun default(ctx: Context, to: String, note: (String) -> Unit): String {
        val words = to.trim().split(Regex("\\s+"), limit = 2)
        val kind = words.getOrNull(0).orEmpty().lowercase().let { ROLE_ALIASES[it] ?: it }
        val role = ROLES[kind] ?: return "error: default takes browser, sms, phone, home or assistant and an app, such as `phone setting default browser Chrome`"
        val user = Process.myUid() / 100000
        val app = words.getOrNull(1)?.trim().orEmpty()
        val route = "`phone intent android.settings.MANAGE_DEFAULT_APPS_SETTINGS`, then pick the app"
        fun holder() = Shell.run("cmd role get-role-holders --user $user $role")?.takeIf { it.ok }?.text?.trim()?.ifEmpty { "none" }
        if (app.isEmpty()) return "default $kind: " + (holder() ?: "unknown")
        val pkg = find(ctx, app) ?: return "error: no installed app matches \"$app\"; run `phone apps` and use its name or package"
        if (!PACKAGE.matches(pkg)) return "error: \"$pkg\" isn't a package name"
        if (!Shell.running && !Shell.await(ctx, START_WAIT_MS)) {
            Shell.fellBack(ctx)
            return "error: not changed: default apps can't be set in one step here (one-step changes: ${Shell.why(ctx)}). Do it on screen: $route"
        }
        val before = holder()
        if (before == pkg) return "default $kind: already $pkg"
        note("setting the default $kind app")
        val r = Shell.run("cmd role add-role-holder --user $user $role $pkg")
        val after = holder()
        Log.i(TAG, "default $kind $pkg exit ${r?.code}: ${r?.text?.trim()} now $after")
        return if (after?.split(';', '\n')?.contains(pkg) == true) "default $kind: $before → $after"
        else "error: Android didn't make $pkg the default $kind app (it may not be one); it is still $before"
    }

    // A launchable app by exact label, then package, then the one label that contains the words.
    private fun find(ctx: Context, name: String): String? {
        val pm = ctx.packageManager
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }.distinct()
        val n = name.trim().removeSurrounding("\"")
        return apps.firstOrNull { it.first.equals(n, true) }?.second
            ?: apps.firstOrNull { it.second.equals(n, true) }?.second
            ?: apps.filter { it.first.contains(n, true) }.map { it.second }.distinct().singleOrNull()
            ?: n.takeIf { PACKAGE.matches(it) && runCatching { pm.getPackageInfo(it, 0) }.isSuccess }
    }

    // The brightness slider's percent is gamma, not linear: Android's BrightnessUtils HLG curve, as evals/run reads it.
    private const val R = 0.5
    private const val A = 0.17883277
    private const val B = 0.28466892
    private const val C = 0.55991073

    private fun level(pct: Int): Int {
        val g = pct.coerceIn(0, 100) / 100.0
        val linear = (if (g <= R) (g / R) * (g / R) else exp((g - C) / A) + B).coerceIn(0.0, 12.0) / 12.0
        return (1 + linear * 254).roundToInt().coerceIn(1, 255)
    }

    private fun percent(level: Int): Int {
        val v = ((level - 1) / 254.0).coerceIn(0.0, 1.0) * 12
        return (100 * (if (v <= 1) sqrt(v) * R else A * ln(v - B) + C)).roundToInt().coerceIn(0, 100)
    }
}
