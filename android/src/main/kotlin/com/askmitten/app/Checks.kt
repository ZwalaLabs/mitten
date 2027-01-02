package com.askmitten.app

import android.Manifest
import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import android.service.voice.VoiceInteractionService

// What Mitten needs on this phone, each read the moment it is asked. Settings lists them; Home and the sheet name the first one off.
object Checks {
    enum class Id { SCREEN, POWER, MIC, ENGINE, READ_NOTIFS, BACKGROUND, EXACT, NOTIFS, SHORTCUT, CONTACTS, CALENDAR, CALLS, RECORDINGS }
    enum class State { ON, OFF, UNKNOWN }

    class Check(
        val id: Id,
        val required: Boolean,
        val state: State,
        val title: String,
        val line: String,
        val icon: Int,
        // Names the problem on Home and in the sheet.
        val short: String = "",
        val button: String? = null,
        val fix: ((MittenActivity) -> Unit)? = null,
        // Names it on the menu page and in Settings' summary.
        val tag: String = "",
    )

    // ColorOS spells both with three s's; the corrected spelling matches nothing.
    private const val COLOROS_GUIDE = "oppo.intent.action.ASSSIST_GUIDE"
    private const val COLOROS_KEY = "disable_google_asssist_power_wakeup"
    private const val PLAY = "com.android.vending"

    fun all(ctx: Context): List<Check> = listOfNotNull(
        screen(ctx), power(ctx), mic(ctx), engine(ctx),
        readNotifs(ctx), background(ctx), exact(ctx), notifs(ctx), shortcut(ctx), contacts(ctx), calendar(ctx), calls(ctx), recordings(ctx),
    )

    // The power button and the microphone are optional: Home's mic opens the sheet, and typing always works.
    // Exact timing is needed only for one-time tasks and routines, which can't be saved without it, so it is listed here.
    fun required(ctx: Context) = listOfNotNull(screen(ctx), engine(ctx), exact(ctx))

    fun recommended(ctx: Context) = listOfNotNull(power(ctx), mic(ctx), readNotifs(ctx), background(ctx), notifs(ctx), shortcut(ctx), contacts(ctx), calendar(ctx), calls(ctx), recordings(ctx))

    fun one(ctx: Context, id: Id): Check? = when (id) {
        Id.SCREEN -> screen(ctx)
        Id.POWER -> power(ctx)
        Id.MIC -> mic(ctx)
        Id.ENGINE -> engine(ctx)
        Id.READ_NOTIFS -> readNotifs(ctx)
        Id.BACKGROUND -> background(ctx)
        Id.EXACT -> exact(ctx)
        Id.NOTIFS -> notifs(ctx)
        Id.SHORTCUT -> shortcut(ctx)
        Id.CONTACTS -> contacts(ctx)
        Id.CALENDAR -> calendar(ctx)
        Id.CALLS -> calls(ctx)
        Id.RECORDINGS -> recordings(ctx)
    }

    // The first required check that is surely off; a check that can't tell doesn't count.
    // Exact timing only matters when saving a one-time task or routine, and Scheduler.blocker says so then.
    fun firstOff(ctx: Context) = required(ctx).firstOrNull { it.state == State.OFF && it.id != Id.EXACT }

    // What breaks something the user relies on, worst first: the dot on Home's menu button, the menu's banner and Settings' summary. A step
    // skipped in setup isn't one, except the power button. A power button that can't be read counts as not set.
    fun problems(ctx: Context): List<Check> {
        val power = power(ctx).state == State.ON
        val rules = Rules.load(ctx).any { !it.paused }
        val saved = Schedules.load(ctx).filter { !it.paused }
        val timed = saved.isNotEmpty()
        return all(ctx).filter { ch ->
            ch.state == State.OFF && when (ch.id) {
                Id.SCREEN, Id.ENGINE -> true
                // Holding power is how most people open Mitten, so another assistant there is worth fixing.
                Id.POWER -> true
                // Holding power opens the sheet already listening, which fails without the microphone.
                Id.MIC -> power && Prefs.listenOnOpen(ctx)
                Id.READ_NOTIFS -> rules
                // Without it saved tasks can start late, which the note about what is pending can bear.
                Id.EXACT -> saved.any { !it.note }
                // A one-time task or routine shows its Stop button and the unlock notice as notifications.
                Id.NOTIFS -> timed
                // Only "Restricted": the usual battery optimisation still lets them start.
                Id.BACKGROUND -> timed && restricted(ctx)
                // On ColorOS holding power reaches another assistant even with Mitten chosen.
                Id.SHORTCUT -> power
                else -> false
            }
        }.sortedBy { if (it.id == Id.SCREEN || it.id == Id.ENGINE) 0 else 1 }
    }

    // What stops a task from starting at all, read without waiting on Termux: the sheet's "i need a hand first." names it.
    fun blocking(ctx: Context): String? = when {
        !MittenService.running -> "i can't see your screen yet. it takes a minute to fix."
        !Prefs.inApp(ctx) && !Engine.installed(ctx) -> "my engine isn't installed yet. it takes a minute to fix."
        else -> null
    }

    // AOSP Settings scrolls to and flashes the row with this key; other Settings apps ignore it.
    private const val HIGHLIGHT = ":settings:fragment_args_key"

    // The switch itself is off. Android leaves it on through an update, a restart or a crash, which only disconnect Mitten for a while.
    fun accessOff(ctx: Context) = MittenService.service() == null && !Setup.screenEnabled(ctx)

    fun screenSwitch(ctx: Context): Intent {
        val page = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        val by = page.resolveActivity(ctx.packageManager)
        return page.setPackage(if (by != null) by.packageName else "com.android.settings").putExtra(HIGHLIGHT, ComponentName(ctx, MittenService::class.java).flattenToString())
    }

    private fun open(a: MittenActivity, vararg intents: Intent) {
        val i = intents.firstOrNull { it.resolveActivity(a.packageManager) != null } ?: intents.last()
        runCatching { a.startActivity(i) }
    }

    private fun appInfo(ctx: Context) = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))

    private fun screen(ctx: Context): Check {
        val on = MittenService.running
        return Check(
            Id.SCREEN, true, if (on) State.ON else State.OFF, "see and tap the screen",
            if (on) "on" else "off. i can't do anything without it.", R.drawable.ic_eye,
            short = "i can't see your screen yet.",
            button = "turn on",
            fix = { open(it, screenSwitch(it)) },
            tag = "screen access is off",
        )
    }

    // Android 13+ greys out the accessibility switch for an app installed from a file until "allow restricted settings" is tapped in App info.
    // Only "may": where the app-op can't be read, nothing tells us the user has already allowed it.
    fun mayBeRestricted(ctx: Context) = !MittenService.running && restrictable(ctx)

    // The same lock covers notification access, which is asked for after screen access is already on.
    fun restrictable(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 33) return false
        val mode = try {
            ctx.getSystemService(AppOpsManager::class.java).unsafeCheckOpNoThrow("android:access_restricted_settings", Process.myUid(), ctx.packageName)
        } catch (e: SecurityException) {
            // Android 13 to 15 refuse this read without GET_APP_OPS_STATS, which an ordinary app can't hold.
            null
        } catch (e: IllegalArgumentException) {
            null
        }
        when (mode) {
            AppOpsManager.MODE_ALLOWED -> return false
            AppOpsManager.MODE_ERRORED, AppOpsManager.MODE_IGNORED -> return true
        }
        if (fromFile(ctx)) return true
        // Play and adb installs are never locked; another store is treated as "may be", a rare false alarm that setup only
        // shows after a switch came back still off.
        val installer = source(ctx)?.installingPackageName
        return installer != null && installer != PLAY && installer != "com.android.shell"
    }

    // Android marks installs from a file or a download, and locks the switch for these from the start.
    fun fromFile(ctx: Context) = Build.VERSION.SDK_INT >= 33 &&
        source(ctx)?.packageSource.let { it == PackageInstaller.PACKAGE_SOURCE_LOCAL_FILE || it == PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE }

    private fun source(ctx: Context) =
        if (Build.VERSION.SDK_INT >= 30) runCatching { ctx.packageManager.getInstallSourceInfo(ctx.packageName) }.getOrNull() else null

    fun openAppInfo(a: MittenActivity) = open(a, appInfo(a))

    private fun power(ctx: Context): Check {
        val on = runCatching { VoiceInteractionService.isActiveService(ctx, ComponentName(ctx, VoiceService::class.java)) }.getOrNull()
        return Check(
            Id.POWER, false, when (on) { true -> State.ON; false -> State.OFF; null -> State.UNKNOWN }, "open when you hold power",
            when (on) { true -> "on"; false -> "so holding the power button opens me"; null -> "can't tell" }, R.drawable.ic_home,
            button = if (on == null) "check" else "choose mitten",
            // Android's own role picker (MANAGE_DEFAULT_APP) refuses ordinary apps, so this is one tap short of it.
            fix = { open(it, Intent(Settings.ACTION_VOICE_INPUT_SETTINGS).putExtra(HIGHLIGHT, "default_assist"), Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS), Intent(Settings.ACTION_SETTINGS)) },
            tag = "power button isn't set",
        )
    }

    private fun mic(ctx: Context): Check {
        val on = ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        return Check(
            Id.MIC, false, if (on) State.ON else State.OFF, "hear you",
            if (on) "on" else "so you can talk instead of type", R.drawable.ic_mic,
            button = "turn on",
            fix = { it.ask(Manifest.permission.RECORD_AUDIO) },
            tag = "microphone is off",
        )
    }

    private fun engine(ctx: Context): Check {
        val details: (MittenActivity) -> Unit = { it.push(MittenActivity.Page.ENGINE) }
        if (Prefs.inApp(ctx)) {
            return Check(Id.ENGINE, true, State.ON, "my engine", "ready · built in", R.drawable.ic_spark, fix = details)
        }
        val r = Engine.last
        val state = when {
            !Engine.installed(ctx) -> Engine.State.NOT_INSTALLED
            !Engine.granted(ctx) -> Engine.State.NOT_GRANTED
            else -> r?.state
        }
        fun off(line: String, button: String, fix: (MittenActivity) -> Unit) =
            Check(Id.ENGINE, true, State.OFF, "my engine", line, R.drawable.ic_spark, "my engine isn't ready.", button, fix, "engine needs a step")
        fun unknown(line: String, button: String?) =
            Check(Id.ENGINE, true, State.UNKNOWN, "my engine", line, R.drawable.ic_spark, "", button, fix = { Engine.probe(it) })
        return when (state) {
            Engine.State.READY -> Check(Id.ENGINE, true, State.ON, "my engine", r?.pi?.takeIf { it.isNotEmpty() }?.let { "ready · pi $it" } ?: "ready", R.drawable.ic_spark, fix = details)
            Engine.State.NOT_INSTALLED -> off("not installed. i need Termux to think.", "get it") { open(it, Intent(Intent.ACTION_VIEW, Uri.parse(Engine.GET_TERMUX))) }
            Engine.State.NOT_GRANTED -> off("needs your ok to use Termux.", "allow") { it.ask(Agent.RUN_PERMISSION) }
            Engine.State.NEVER_OPENED -> off("open Termux once so it can finish setting up.", "open Termux") { a ->
                a.packageManager.getLaunchIntentForPackage(Engine.TERMUX)?.let { runCatching { a.startActivity(it) } }
            }
            Engine.State.EXTERNAL_OFF -> off("needs one more step.", "show me", details)
            Engine.State.NO_TOOLS -> off("my tools aren't set up in Termux.", "show me", details)
            Engine.State.NO_KEY -> off("needs your AI key in Termux.", "show me", details)
            Engine.State.NOT_PAIRED -> off("isn't paired with this app.", "show me", details)
            Engine.State.NO_ANSWER -> unknown("can't tell. Termux didn't answer.", "check")
            Engine.State.FAILED -> unknown("can't tell.", "check")
            null -> unknown("checking…", null)
        }
    }

    private fun readNotifs(ctx: Context): Check {
        val on = ctx.readsNotifications()
        return Check(
            Id.READ_NOTIFS, false, if (on) State.ON else State.OFF, "read notifications",
            if (on) "on" else "for “whenever…” rules", R.drawable.ic_bell,
            tag = "notification reading is off",
            button = "turn on",
            fix = { a ->
                val detail = if (Build.VERSION.SDK_INT >= 30) {
                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                        .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, ComponentName(a, NotifReader::class.java).flattenToString())
                } else null
                open(a, *listOfNotNull(detail, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)).toTypedArray())
            },
        )
    }

    // "Restricted" in Android's battery settings, which the user may have picked on purpose: name it, so "turn on" isn't a mystery.
    private fun restricted(ctx: Context) = Build.VERSION.SDK_INT >= 28 && ctx.getSystemService(ActivityManager::class.java).isBackgroundRestricted

    private fun background(ctx: Context): Check {
        val on = ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)
        val restricted = restricted(ctx)
        return Check(
            Id.BACKGROUND, false, if (on) State.ON else State.OFF, "keep running in the background",
            when {
                on -> "on"
                restricted -> "battery is set to restricted, so i can't start things on time"
                else -> "so i can start things on time"
            }, R.drawable.ic_repeat,
            tag = if (restricted) "battery is set to restricted" else "battery saver can pause me",
            button = "turn on",
            fix = { a ->
                @android.annotation.SuppressLint("BatteryLife")
                val ask = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${a.packageName}"))
                open(a, ask, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            },
        )
    }

    // Android 12+ asks for "alarms & reminders"; from Android 14 it is off for new installs until the user allows it, or until
    // Mitten may run in the background. Without it Scheduler.blocker refuses to save a one-time task or routine.
    private fun exact(ctx: Context): Check? {
        if (Build.VERSION.SDK_INT < 31) return null
        val on = Scheduler.exact(ctx)
        return Check(
            Id.EXACT, true, if (on) State.ON else State.OFF, "start on the minute",
            if (on) "on" else "off. i can't save one-time tasks or routines without it.", R.drawable.ic_clock,
            short = "i can't keep time for one-time tasks and routines yet.",
            button = "turn on",
            tag = "exact timing is off",
            fix = { a -> open(a, Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${a.packageName}")), appInfo(a)) },
        )
    }

    private fun notifs(ctx: Context): Check {
        val on = ctx.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
        return Check(
            Id.NOTIFS, false, if (on) State.ON else State.OFF, "show notifications",
            if (on) "on" else "so i can tell you when i'm done", R.drawable.ic_bell,
            tag = "notifications are off",
            button = "turn on",
            fix = { a ->
                val page = { open(a, Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, a.packageName), appInfo(a)) }
                // Android 13+ asks with its own prompt first; once that is used up, the app's notification page is the way.
                if (Build.VERSION.SDK_INT >= 33) a.ask(Manifest.permission.POST_NOTIFICATIONS, page) else page()
            },
        )
    }

    // Mitten's own words come first, then Android's prompt: what is read and where it goes, which Android's prompt doesn't say.
    private fun contacts(ctx: Context): Check {
        val on = Contacts.allowed(ctx)
        return Check(
            Id.CONTACTS, false, if (on) State.ON else State.OFF, "find people in your contacts",
            if (on) "on" else "so “text Kenji” finds Kenji's number", R.drawable.ic_person,
            tag = "contacts are off",
            button = "turn on",
            fix = { a ->
                a.confirm.show(
                    "let me look up your contacts?",
                    "when you name someone, like “text Kenji”, i look them up in the contacts on this phone. the names and numbers that match go " +
                        "to the AI model with your task. i don't change your contacts.",
                    "continue", "not now", forward = true,
                ) { a.ask(Manifest.permission.READ_CONTACTS) }
            },
        )
    }

    private fun calendar(ctx: Context): Check {
        val on = Permissions.granted(ctx, Agenda.PERMISSION)
        return Check(
            Id.CALENDAR, false, if (on) State.ON else State.OFF, "see your calendar",
            if (on) "on" else "so “am i free Friday?” gets an answer", R.drawable.ic_calendar,
            tag = "calendar is off",
            button = "turn on",
            fix = { a ->
                a.confirm.show(
                    "let me see your calendar?",
                    "when you ask what you have on, like “am i free Friday?”, i read the calendars on this phone. the names, times and places of the " +
                        "events on the days i look at, and your calendars' names (often your email address), go to the AI model with your task. this only lets me read them, not change them.",
                    "continue", "not now", forward = true,
                ) { a.ask(Agenda.PERMISSION) }
            },
        )
    }

    // A tablet or a phone without calling has nothing to turn on.
    private fun calls(ctx: Context): Check? {
        if (!ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)) return null
        val on = ctx.checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        return Check(
            Id.CALLS, false, if (on) State.ON else State.OFF, "place calls",
            if (on) "on" else "so “call Kenji” rings him straight away", R.drawable.ic_phone,
            tag = "calls are off",
            button = "turn on",
            fix = { a ->
                a.confirm.show(
                    "let me place calls?",
                    "when you ask for a call, i check it against what you asked and place it myself, without the dialler. i ask you first when it isn't " +
                        "clear, and every time with “ask before acting” on. routines, one-time tasks and rules call only when you press call now in my notification.",
                    "continue", "not now", forward = true,
                ) { a.ask(Manifest.permission.CALL_PHONE) }
            },
        )
    }

    private fun recordings(ctx: Context): Check? {
        if (!ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)) return null
        val on = Recordings.allowed(ctx)
        return Check(
            Id.RECORDINGS, false, if (on) State.ON else State.OFF, "find your recorded calls",
            if (!on) "so i can write out your calls with clients" else if (!NotifReader.connected) "turn on reading notifications too, so i know when a call ends"
            else if (!Contacts.allowed(ctx)) "turn on your contacts too, so i know whose call it is" else "on", R.drawable.ic_phone,
            tag = "recorded calls are off",
            button = "turn on",
            fix = { a ->
                a.confirm.show(
                    "let me find your recorded calls?",
                    "if your phone app records a call with a client, its sound and the person's name go to the AI model when it ends, to write it out and " +
                        "find what's pending. calls you share with me go there too. i keep the words on this phone, never open calls with anyone else and never " +
                        "change a recording. android asks about music, audio or files: i only look for calls.",
                    "continue", "not now", forward = true,
                ) { a.ask(Recordings.PERMISSION) }
            },
        )
    }

    // Only ColorOS needs this: its own switch decides whether holding power reaches the assistant at all.
    private fun shortcut(ctx: Context): Check? {
        val guide = Intent(COLOROS_GUIDE)
        if (guide.resolveActivity(ctx.packageManager) == null) return null
        val r = ctx.contentResolver
        val v = runCatching { Settings.Secure.getString(r, COLOROS_KEY) ?: Settings.System.getString(r, COLOROS_KEY) ?: Settings.Global.getString(r, COLOROS_KEY) }.getOrNull()
        val state = when (v?.trim()) { "0" -> State.ON; "1" -> State.OFF; else -> State.UNKNOWN }
        return Check(
            Id.SHORTCUT, false, state, "power button shortcut",
            when (state) { State.ON -> "on"; State.OFF -> "so a hold opens me, not another assistant"; State.UNKNOWN -> "can't tell" }, R.drawable.ic_home,
            tag = "power shortcut is off",
            button = if (state == State.UNKNOWN) "check" else "turn on",
            fix = { open(it, Intent(COLOROS_GUIDE)) },
        )
    }
}
