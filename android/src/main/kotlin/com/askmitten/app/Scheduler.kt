package com.askmitten.app

import android.app.Activity
import android.app.AlarmManager
import android.app.KeyguardManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.WindowManager
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneId

object Scheduler {
    const val ORIGIN = "schedule:"
    private const val ACTION_FIRE = "com.askmitten.app.SCHEDULE"
    private const val ACTION_SKIP = "com.askmitten.app.SCHEDULE_SKIP"
    private const val ACTION_RUN_NOW = "com.askmitten.app.SCHEDULE_RUN_NOW"
    private const val ACTION_ACCESS_SWIPED = "com.askmitten.app.ACCESS_SWIPED"
    const val LATE_MS = 10 * 60_000L
    private const val UNLOCK_WAIT_MS = 30 * 60_000L
    private const val WINDOW_MS = 10 * 60_000L
    private const val COUNTDOWN_MS = 10_000L
    // Longer than the 40 s halt after a stop (Agent.HALT_MS), so the retry finds it over.
    private const val HALT_RETRY_MS = 45_000L
    private const val WAKE_MS = 12_000L
    // For a phone that turns screen access off and on again in an update. On the emulator an update or a restart never turned it off, only
    // disconnected it, for 10.4 s at most in 35.
    private const val TELL_MS = 60_000L
    // When to tell of lost screen access; 0 once told, -1 once the user swiped that away. In prefs, so a restart of Mitten doesn't tell it twice.
    private const val TELL_AT = "tell_at"
    private const val ASKED_MS = 60_000L
    // An inexact alarm's window is 0.75 x its lead, capped at an hour; closer than this, the last window is at most 10 minutes.
    private const val STEP_MS = 13 * 60_000L
    private const val STEP_CAP_MS = 73 * 60_000L

    private val main = Handler(Looper.getMainLooper())

    // Schedules waiting for an unlock, or counting down on a phone in use, by id. Kept in prefs so a process restart can pick them up.
    private val waiting = LinkedHashMap<String, Long>()
    private val counting = LinkedHashSet<String>()
    private val waking = HashSet<String>()
    // Schedules waiting out a stop's grace before they start; a run now, skip or settle cancels the retry.
    private val retrying = HashSet<String>()
    // Schedules whose time came with no internet connection or no screen access, by when they give up: they start once it is back, while
    // still on time. Kept in prefs and covered by the alarm, so a process restart still runs or reports them.
    private val offline = HashMap<String, Long>()
    private var netWatch: ConnectivityManager.NetworkCallback? = null
    // Run now from the app or Start now on the notice: the user is there, so an offline run fails at once and says why instead of waiting.
    private val byUser = HashSet<String>()
    // When the user started a schedule by hand (run now, Start now): if it starts soon after, a delete in it asks them.
    private val byHandAt = HashMap<String, Long>()
    // When the user tapped Run now on the unlock notice; the unlock that follows skips the countdown.
    private var askedAt = 0L

    // When the user unlocked for a schedule: its lateness counts from then, not from its due time.
    private val cleared = HashMap<String, LocalDateTime>()
    private var restored = false

    private fun broadcast(ctx: Context, action: String, code: Int) = PendingIntent.getBroadcast(
        ctx, code, Intent(ctx, ScheduleReceiver::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun exact(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S || ctx.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    // What stops a schedule from working on this phone, checked before the user is asked to save one.
    fun blocker(ctx: Context, task: String): String? {
        if (!ctx.getSystemService(NotificationManager::class.java).areNotificationsEnabled()) {
            return "error: notifications for Mitten are off, so a one-time task or routine couldn't show its Stop button; ask the user to allow them, then try again"
        }
        // The note about what is pending can bear being some minutes late.
        if (!exact(ctx) && !Schedules.isNote(task)) {
            runCatching {
                ctx.startActivity(
                    Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
            return "error: exact timing is off for Mitten, and a one-time task or routine can't be saved without it. Android's \"Alarms & reminders\" page for Mitten is open now: " +
                "tell the user to turn on \"Allow setting alarms and reminders\" (also under Mitten's settings, \"start on the minute\"), then try again"
        }
        return null
    }

    @Synchronized
    fun plan(context: Context) {
        val ctx = context.applicationContext
        val am = ctx.getSystemService(AlarmManager::class.java)
        val due = Schedules.load(ctx).mapNotNull { Schedules.nextOf(it, Schedules.now()) }.minOrNull()
            ?.atZone(ZoneId.systemDefault())?.toInstant()?.toEpochMilli()
        // The alarm also ends an unlock wait on time: a main-thread timer stalls while the phone sleeps (the emulator never does, so test on a phone).
        val expiry = waiting.values.minOrNull()?.let { it + UNLOCK_WAIT_MS + 1000 }
        val pi = broadcast(ctx, ACTION_FIRE, 0)
        val target = listOfNotNull(due, expiry, offline.values.minOrNull(), tellAccess(ctx)).minOrNull()
        if (target == null) {
            am.cancel(pi)
            return
        }
        val exact = exact(ctx)
        // Without exact alarms the alarm is inexact but still allowed in Doze (a plain window waits for Doze's next break). Its
        // window grows with its lead, so a far target gets checkpoints first, each landing by the target at the latest; a
        // checkpoint finds nothing due and plans again.
        val at = if (exact) target else checkpoint(System.currentTimeMillis(), target)
        if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi) else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        fun time(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDateTime()
        Log.i("mitten", "next schedule check at ${time(at)} for ${time(target)} (exact=$exact)")
    }

    private fun checkpoint(now: Long, target: Long): Long {
        val left = target - now
        if (left <= STEP_MS) return target
        return maxOf(now + left * 4 / 7, target - STEP_CAP_MS)
    }

    // Runs everything that came due since it was last handled; anything too late is reported instead.
    @Synchronized
    fun fire(context: Context) {
        val ctx = context.applicationContext
        restore(ctx)
        expire(ctx)
        // The unlock that started this process, such as the first one after a reboot, came before its receiver was registered.
        if (waiting.isNotEmpty() && !ctx.getSystemService(KeyguardManager::class.java).isDeviceLocked) unlocked(ctx)
        offlineCheck(ctx)
        val now = Schedules.now()
        for (s in Schedules.load(ctx)) {
            if (s.id in waiting || s.id in counting || s.id in waking || s.id in offline.keys) continue
            val due = Schedules.dueOf(s, now)
            if (due != null) {
                Schedules.touch(ctx, s.id, due)
                start(ctx, s.id)
            } else if (unobserved(s, now) && !Agent.holds(ORIGIN + s.id)) {
                settle(ctx, s.id, "Missed", "The phone was off or asleep past its time, so it didn't run.")
            }
        }
        plan(ctx)
    }

    // A one-time schedule whose moment passed more than a day ago without ever being handled would otherwise sit there forever.
    private fun unobserved(s: Schedules.Schedule, now: LocalDateTime): Boolean {
        val w = Schedules.parse(s.spec) as? Schedules.When.Once ?: return false
        if (s.paused) return false
        val from = s.handled?.let { runCatching { LocalDateTime.parse(it) }.getOrNull() } ?: return false
        val at = Schedules.next(w, s.anchor?.let(java.time.LocalDate::parse), from) ?: return false
        return at.isBefore(now)
    }

    private fun lateBy(ctx: Context, id: String): Long? {
        val s = Schedules.load(ctx).firstOrNull { it.id == id } ?: return null
        val due = s.handled?.let { runCatching { LocalDateTime.parse(it) }.getOrNull() } ?: return null
        val from = cleared[id]?.takeIf { it.isAfter(due) } ?: due
        return Duration.between(from, Schedules.now()).toMillis()
    }

    // The one place that decides how a due schedule starts: at its alarm, after a queue, after a stop, after a countdown.
    @Synchronized
    fun start(context: Context, id: String, confirmed: Boolean = false) {
        val ctx = context.applicationContext
        if (Schedules.load(ctx).any { it.id == id && it.note }) return tellPending(ctx, id)
        // Paused while it waited.
        if (id !in byUser && Schedules.load(ctx).any { it.id == id && it.paused }) return drain(ctx)
        // Deleted while it waited: let whatever queued behind it go.
        val late = lateBy(ctx, id) ?: return drain(ctx)
        // A 7:00 order must not land at noon after the phone was off or busy, so a late schedule is reported, not run.
        if (late > LATE_MS + (if (exact(ctx)) 0 else WINDOW_MS)) {
            return settle(ctx, id, "Missed", "It was due ${late / 60_000} minutes ago, so it didn't run.")
        }
        // Starting a run clears the stop latch, which would let a just-stopped agent act again.
        if (Agent.halted()) {
            retrying += id
            main.postDelayed({ synchronized(this) { if (retrying.remove(id)) start(ctx, id) } }, HALT_RETRY_MS)
            return drain(ctx)
        }
        if (MittenService.service() == null && id !in byUser) return await(ctx, id)
        when (Agent.queue(ctx, ORIGIN + id, confirmed, byHand = id in byUser)) {
            Agent.Queued.YES -> return
            Agent.Queued.FULL -> return settle(ctx, id, "Missed", "Other tasks were running and waiting, so it was skipped.")
            Agent.Queued.IDLE -> Unit
        }
        val km = ctx.getSystemService(KeyguardManager::class.java)
        val pm = ctx.getSystemService(PowerManager::class.java)
        Log.i("mitten", "schedule $id due; locked=${km.isDeviceLocked} keyguard=${km.isKeyguardLocked} interactive=${pm.isInteractive}")
        when {
            km.isDeviceLocked -> {
                waiting[id] = System.currentTimeMillis()
                save(ctx)
                main.postDelayed({ expire(ctx) }, UNLOCK_WAIT_MS + 1000)
                notifyWaiting(ctx)
                plan(ctx)
            }
            km.isKeyguardLocked || !pm.isInteractive -> {
                waking += id
                main.postDelayed({ woke(ctx, id, "The screen didn't wake in time, so it didn't run.") }, WAKE_MS)
                Agent.waking()
                // A distinct data URI per schedule, or Android reuses the first wake screen and the second schedule never starts.
                ctx.startActivity(
                    Intent(ctx, WakeActivity::class.java).setData(Uri.parse("mitten-schedule:$id")).putExtra("id", id)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
                )
            }
            confirmed -> return run(ctx, id)
            // Someone is using the phone: say what is about to take over the screen and give them a moment to skip it.
            else -> countdown(ctx, id)
        }
        // This one waits (unlock, wake, countdown); the next in the queue gets its own decision now rather than after it.
        drain(ctx)
    }

    // Needs no screen, unlock or network, and is still worth reading late.
    private fun tellPending(ctx: Context, id: String) {
        val note = People(Clients.real(ctx)).note()
        Agent.pendingNotice(ctx, note)
        Schedules.finished(ctx, id, if (note == null) Wording.NOTHING else "Done", "")
    }

    private fun drain(ctx: Context) {
        main.post { Agent.next(ctx) }
    }

    private fun countdown(ctx: Context, id: String) {
        counting += id
        save(ctx)
        notifyWaiting(ctx)
        main.postDelayed({
            synchronized(this) {
                if (counting.remove(id)) {
                    save(ctx)
                    if (counting.isEmpty() && waiting.isEmpty()) Agent.cancel(ctx, Agent.ID_UNLOCK)
                    start(ctx, id, confirmed = true)
                }
            }
        }, COUNTDOWN_MS)
    }

    @Synchronized
    fun run(context: Context, id: String) {
        val ctx = context.applicationContext
        waking -= id
        val s = Schedules.load(ctx).firstOrNull { it.id == id } ?: return drain(ctx)
        val byHand = byUser.remove(id)
        if (!byHand && Endpoint.offline(ctx)) return await(ctx, id)
        val handAt = byHandAt.remove(id)
        val watched = handAt != null && SystemClock.elapsedRealtime() - handAt < Agent.WATCHED_MS
        val error = Agent.run(ctx, prompt(s, Prefs.askFirst(ctx), orderedIn(ctx, s), watched), s.task, interactive = false, origin = ORIGIN + id, watched = watched)
        if (error == null && s.once) Rules.dropPaired(ctx, id)
        if (error != null) {
            if (byHand) byUser += id
            if (handAt != null) byHandAt[id] = handAt
            if (Agent.running || SelfSetup.running) start(ctx, id) else settle(ctx, id, "Missed", "Couldn't start: $error")
        }
    }

    // A run with no connection or screen would fail at its first step; it waits for them instead, as long as it is still on time.
    private fun await(ctx: Context, id: String) {
        if (id in offline) return
        val left = (LATE_MS - (lateBy(ctx, id) ?: 0L)).coerceAtLeast(0L)
        Log.i("mitten", "schedule $id waits up to ${left / 1000} s for a connection and screen access")
        offline[id] = System.currentTimeMillis() + left
        save(ctx)
        watchNetwork(ctx)
        plan(ctx)
        // The alarm covers a sleeping phone; this is for one that stays awake. It acts only on waits whose time is up.
        main.postDelayed({ offlineCheck(ctx) }, left + 1000)
        drain(ctx)
    }

    private fun watchNetwork(ctx: Context) {
        if (netWatch != null || offline.isEmpty()) return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                main.post { offlineCheck(ctx) }
            }
        }
        if (runCatching { ctx.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(cb) }.isSuccess) netWatch = cb
    }

    // With a connection and screen access, everything that waited starts; without, whatever waited past its limit is recorded as missed.
    @Synchronized
    private fun offlineCheck(ctx: Context) {
        val off = when {
            MittenService.service() == null -> "There was no screen access, so it didn't run."
            Endpoint.offline(ctx) -> "There was no internet connection, so it didn't run."
            else -> null
        }
        val now = System.currentTimeMillis()
        val ids = offline.filterValues { off == null || it <= now }.keys.toList()
        ids.forEach { offline.remove(it) }
        if (offline.isEmpty()) {
            netWatch?.let { cb -> runCatching { ctx.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(cb) } }
            netWatch = null
        }
        if (ids.isEmpty()) return
        save(ctx)
        // Paused while it waited, it is kept as it is.
        val paused = Schedules.load(ctx).filter { it.paused }.map { it.id }
        ids.forEach { if (off == null) start(ctx, it) else if (it !in paused) settle(ctx, it, "Missed", off) }
        plan(ctx)
    }

    // One notice each time screen access is turned off while saved tasks need it, up until it is back or the user swipes it away. Returns when to look again.
    private fun tellAccess(ctx: Context): Long? {
        val p = prefs(ctx)
        if (!Checks.accessOff(ctx)) {
            if (p.contains(TELL_AT)) {
                p.edit().remove(TELL_AT).apply()
                Agent.cancel(ctx, Agent.ID_ACCESS)
            }
            return null
        }
        val timed = Schedules.load(ctx).filter { !it.paused && !it.note }
        val rules = Rules.load(ctx).filter { !it.paused }
        val tasks = timed.map { it.task } + rules.map { it.task }
        if (tasks.isEmpty()) {
            Agent.cancel(ctx, Agent.ID_ACCESS)
            return null
        }
        val now = System.currentTimeMillis()
        val at = minOf(p.getLong(TELL_AT, Long.MAX_VALUE), now + TELL_MS)
        if (at < 0) return null
        p.edit().putLong(TELL_AT, if (at > now) at else 0).apply()
        if (at > now) return at
        val what = if (tasks.size > 1) "${tasks.size} tasks" else timed.firstOrNull()?.let(Wording::noun) ?: "rule"
        val switch = Agent.pageTap(ctx, Agent.ID_ACCESS, Checks.screenSwitch(ctx))
        // Posted again on each plan, silently while it is up, since a phone restart or a force stop takes it down.
        Agent.notifyUser(
            ctx, Agent.ID_ACCESS, "Screen access is off", "I can't run your $what until you turn it on.\n" + tasks.joinToString("\n"),
            listOf("Turn on" to switch), tap = switch, onSwipe = broadcast(ctx, ACTION_ACCESS_SWIPED, 3), quiet = true,
        )
        if (at > 0) Log.i("mitten", "told the user that screen access is off")
        return null
    }

    // The site, or the app's name, where this routine's order was approved.
    private fun orderedIn(ctx: Context, s: Schedules.Schedule): String? {
        val at = Schedules.orderedAt(s) ?: return null
        if ('/' in at) return at.substringAfter('/')
        return runCatching { ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(at, 0)).toString() }.getOrDefault(at)
    }

    private fun callLine(watched: Boolean) = if (watched) "A call goes only through phone call \"NAME\" (with --app APP for WhatsApp and other apps), with no phone ask before it. "
    else "A call goes only through phone call \"NAME\" (with --app APP for WhatsApp and other apps), with no phone ask before it: since nobody is watching, it sends the user a notification to start the call and calls no one itself, and you finish saying so. "

    fun prompt(s: Schedules.Schedule, askFirst: Boolean, orderedIn: String? = null, watched: Boolean = false): String = callLine(watched).let { call -> Shared.saved(s.task, s.said) +
        "\n\nThe user's ${Wording.noun(s)} \"${Schedules.describe(s)}\" started this task; the user saved it and may not be watching. " +
        (if (askFirst) (if (s.sends == false) "" else "Sending the exact message this task spells out, to the person it names, is already approved: do not ask. ") +
            "Anything else needs an approved phone ask first: placing any order (cash on delivery too), paying, " +
            "sending anything whose words the task does not give, or deleting (phone ask delete). " + call +
            "Card, UPI or wallet payment is the user's to finish: stop and tell them. "
        else "Do what it asks without phone ask, and nothing beyond it. Delete one item at a time, tapping its delete without asking first; " +
            "if it needs the user's yes, Mitten says so. " + call +
            (if (orderedIn != null) "The user said yes to this routine's order before, in $orderedIn, so it may place an order there with cash " +
                "on delivery selected on the page without asking; any other order or payment needs an approved phone ask"
            else "Placing an order (cash on delivery too) or paying needs an approved phone ask first" +
                if (s.once) "" else ": the user has not said yes to this routine's order yet") +
            "; if an order or payment needs card, UPI or wallet, stop and tell the user. ") +
        (if (s.sends == false) Sends.DRAFT_ONLY + " " else "") + "Do not save or cancel one-time tasks, routines or rules." }

    @Synchronized
    fun unlocked(context: Context) {
        val ctx = context.applicationContext
        expire(ctx)
        if (waiting.isEmpty()) return
        val ids = waiting.keys.toList()
        waiting.clear()
        Agent.cancel(ctx, Agent.ID_UNLOCK)
        val now = Schedules.now()
        ids.forEach {
            cleared[it] = now
            countdown(ctx, it)
        }
        plan(ctx)
        if (System.currentTimeMillis() - askedAt < ASKED_MS) {
            askedAt = 0L
            runNow(ctx)
        }
    }

    // Run now on the unlock notice, once Android's own unlock screen has been passed: what waited starts without the countdown.
    @Synchronized
    fun runWaiting(context: Context) {
        val ctx = context.applicationContext
        askedAt = System.currentTimeMillis()
        // USER_PRESENT may come before or after this; whichever finds the phone unlocked starts the runs.
        if (ctx.getSystemService(KeyguardManager::class.java).isDeviceLocked) return
        unlocked(ctx)
        askedAt = 0L
        runNow(ctx)
    }

    @Synchronized
    private fun expire(ctx: Context) {
        val now = System.currentTimeMillis()
        val old = waiting.filterValues { now - it > UNLOCK_WAIT_MS }.keys.toList()
        if (old.isEmpty()) return
        old.forEach {
            waiting.remove(it)
            settle(ctx, it, "Missed", "The phone stayed locked for 30 minutes, so it didn't run.")
        }
        save(ctx)
        if (waiting.isEmpty() && counting.isEmpty()) Agent.cancel(ctx, Agent.ID_UNLOCK)
    }

    @Synchronized
    fun skip(context: Context) {
        val ctx = context.applicationContext
        val ids = waiting.keys + counting
        waiting.clear()
        counting.clear()
        retrying.removeAll(ids)
        plan(ctx)
        save(ctx)
        Agent.cancel(ctx, Agent.ID_UNLOCK)
        ids.forEach { settle(ctx, it, "Skipped", "You skipped it.") }
    }

    // The user pressed run now: whatever this schedule was waiting for (unlock, wake, countdown) is over, so it can't start twice.
    @Synchronized
    fun cancelPending(context: Context, id: String) {
        val ctx = context.applicationContext
        val was = id in waiting || id in counting
        waiting.remove(id)
        counting.remove(id)
        waking -= id
        retrying -= id
        offline.remove(id)
        byUser += id
        byHandAt[id] = SystemClock.elapsedRealtime()
        // A run asked for now is not late, however long ago the schedule was last due.
        cleared[id] = Schedules.now()
        save(ctx)
        if (!was) return
        if (waiting.isEmpty() && counting.isEmpty()) Agent.cancel(ctx, Agent.ID_UNLOCK) else notifyWaiting(ctx)
    }

    @Synchronized
    fun runNow(context: Context) {
        val ctx = context.applicationContext
        if (counting.isEmpty()) return
        val ids = counting.toList()
        counting.clear()
        save(ctx)
        Agent.cancel(ctx, Agent.ID_UNLOCK)
        byUser += ids
        ids.forEach { byHandAt[it] = SystemClock.elapsedRealtime() }
        ids.forEach { start(ctx, it, confirmed = true) }
    }

    @Synchronized
    fun woke(context: Context, id: String, error: String?) {
        val ctx = context.applicationContext
        // The activity and the scheduler's own timer both report; only the first counts.
        if (!waking.remove(id)) return
        if (error == null) {
            Agent.woke(ORIGIN + id)
            run(ctx, id)
        } else settle(ctx, id, "Missed", error)
    }

    // Locked phone or countdown: one notice for everything waiting, named by kind when it is just one.
    private fun notifyWaiting(ctx: Context) {
        val ids = waiting.keys + counting
        val due = Schedules.load(ctx).filter { it.id in ids }
        val what = due.singleOrNull()?.let { "your ${Wording.noun(it)}" } ?: "${due.size} tasks"
        val title = if (waiting.isNotEmpty()) "Unlock to run $what" else "Starting $what in 10 s"
        val tasks = due.joinToString("\n") { it.task }
        val actions = mutableListOf("Skip" to broadcast(ctx, ACTION_SKIP, 1))
        if (counting.isNotEmpty() && waiting.isEmpty()) actions += "Start now" to broadcast(ctx, ACTION_RUN_NOW, 2)
        if (waiting.isNotEmpty()) actions.add(0, "Run now" to WakeActivity.unlock(ctx))
        Agent.notifyUser(ctx, Agent.ID_UNLOCK, title, tasks, actions)
    }

    // A schedule settled without a run: record it, then let whatever queued behind it go.
    private fun settle(ctx: Context, id: String, title: String, text: String) {
        cleared.remove(id)
        retrying -= id
        byUser -= id
        byHandAt -= id
        Schedules.finished(ctx, id, title, text)
        drain(ctx)
    }

    fun finished(ctx: Context, origin: String?, title: String, text: String, keep: Boolean = false) {
        if (origin == null || !origin.startsWith(ORIGIN)) return
        val id = origin.removePrefix(ORIGIN)
        synchronized(this) { cleared.remove(id) }
        if (keep) Rules.keepPaired(ctx, id)
        Schedules.finished(ctx, id, title, text, keep)
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("scheduler", Context.MODE_PRIVATE)

    private fun save(ctx: Context) {
        prefs(ctx).edit()
            .putStringSet("waiting", waiting.map { "${it.key}|${it.value}" }.toSet())
            .putStringSet("counting", counting.toSet())
            .putStringSet("offline", offline.map { "${it.key}|${it.value}" }.toSet())
            .apply()
    }

    // After a process restart, schedules that were waiting for an unlock or counting down carry on instead of vanishing.
    private fun restore(ctx: Context) {
        if (restored) return
        restored = true
        val p = prefs(ctx)
        val known = Schedules.load(ctx).map { it.id }.toSet()
        p.getStringSet("waiting", emptySet())!!.forEach {
            val (id, at) = it.split('|').let { parts -> parts[0] to (parts.getOrNull(1)?.toLongOrNull() ?: 0L) }
            if (id in known) waiting[id] = at
        }
        val counted = p.getStringSet("counting", emptySet())!!.filter { it in known }
        p.getStringSet("offline", emptySet())!!.forEach {
            val (id, until) = it.split('|').let { parts -> parts[0] to (parts.getOrNull(1)?.toLongOrNull() ?: 0L) }
            if (id in known) offline[id] = until
        }
        watchNetwork(ctx)
        save(ctx)
        if (waiting.isEmpty() && counted.isEmpty()) return Agent.cancel(ctx, Agent.ID_UNLOCK)
        expire(ctx)
        if (waiting.isNotEmpty()) {
            main.postDelayed({ expire(ctx) }, UNLOCK_WAIT_MS + 1000)
            notifyWaiting(ctx)
        }
        counted.forEach { start(ctx, it) }
    }

    class ScheduleReceiver : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                ACTION_FIRE -> {
                    ctx.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mitten:schedule").acquire(60_000L)
                    fire(ctx)
                }
                ACTION_SKIP -> skip(ctx)
                ACTION_RUN_NOW -> runNow(ctx)
                // It can come late: after a plan put the notice back, or once access is on again.
                ACTION_ACCESS_SWIPED -> if (prefs(ctx).getLong(TELL_AT, -1) == 0L) {
                    prefs(ctx).edit().putLong(TELL_AT, -1).apply()
                    Agent.cancel(ctx, Agent.ID_ACCESS)
                }
                // Boot, a clock or time-zone change, an update or a new exact-alarm grant: report what was missed and plan again.
                else -> {
                    fire(ctx)
                    if (intent.action == AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED) Setup.handBack(ctx, Checks.Id.EXACT)
                }
            }
        }
    }
}

// Shows over the lock screen just long enough to wake the phone and drop a swipe lock, then hands over to the run.
class WakeActivity : Activity() {
    companion object {
        private const val EXTRA_UNLOCK = "unlock"

        fun unlock(ctx: Context): PendingIntent = PendingIntent.getActivity(
            ctx, 4, Intent(ctx, WakeActivity::class.java).setData(Uri.parse("mitten-unlock:")).putExtra(EXTRA_UNLOCK, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private var settled = false
    private var id: String? = null
    private var rule: String? = null
    private var token = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        if (intent.getBooleanExtra(EXTRA_UNLOCK, false)) return unlock()
        rule = intent.getStringExtra("rule")
        token = intent.getIntExtra("token", 0)
        val id = intent.getStringExtra("id") ?: rule ?: return finish()
        this.id = id
        window.decorView.postDelayed({ settle("The screen didn't wake in time, so it didn't run.") }, 10_000L)
        val km = getSystemService(KeyguardManager::class.java)
        if (!km.isKeyguardLocked) return
        km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() = settle(null)
            override fun onDismissCancelled() = settle("The lock screen stayed up, so it didn't run.")
            override fun onDismissError() = settle("The lock screen couldn't be opened, so it didn't run.")
        })
    }

    // With no keyguard the run waits until this window is shown, which is when the screen has actually turned on.
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        val km = getSystemService(KeyguardManager::class.java)
        if (!km.isKeyguardLocked && getSystemService(PowerManager::class.java).isInteractive) settle(null)
    }

    // Run now on an unlock notice: Android's own unlock screen asks for the PIN, then whatever waited starts.
    private fun unlock() {
        val km = getSystemService(KeyguardManager::class.java)
        if (!km.isKeyguardLocked) return unlocked()
        km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() = unlocked()
            override fun onDismissCancelled() = finish()
            override fun onDismissError() = finish()
        })
    }

    private fun unlocked() {
        Scheduler.runWaiting(this)
        Rules.unlocked(this)
        finish()
    }

    private fun settle(error: String?) {
        val id = id ?: return
        if (settled) return
        settled = true
        rule?.let { Rules.woke(this, it, error, token) } ?: Scheduler.woke(this, id, error)
        finish()
    }
}
