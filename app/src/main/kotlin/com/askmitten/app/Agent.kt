package com.askmitten.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

object Agent {
    const val RUN_PERMISSION = "com.termux.permission.RUN_COMMAND"
    private const val BIN = "/data/data/com.termux/files/usr/bin"
    private const val WORKDIR = "/data/data/com.termux/files/home/work"
    private const val CHANNEL_RUN = "run"
    private const val CHANNEL_ASK = "ask"
    private const val CHANNEL_ANSWER = "answer"
    private const val ID_RUN = 1
    private const val ID_ASK = 2
    private const val ID_RESULT = 3
    private const val ID_ANSWER_BASE = 8000
    private const val RISE_CHECK_MS = 1500L
    // Android drops an app's new notifications past about 50, which would hide Stop and the questions.
    private const val MAX_ANSWERS = 5
    private const val ACTION_STOP = "com.askmitten.app.STOP"
    private const val ACTION_ANSWER = "com.askmitten.app.ANSWER"
    private const val ACTION_RULE = "com.askmitten.app.RULE"
    private const val ACTION_MEMORY = "com.askmitten.app.MEMORY"
    private const val ACTION_HANG_UP = "com.askmitten.app.HANG_UP"
    private const val ID_MEMORY_BASE = 6000
    private const val ID_RULE_BASE = 100
    const val ID_UNLOCK = 4
    private const val ID_LOOK = 5
    // One notice per schedule: ids from here up are taken by missed-schedule notices.
    const val ID_MISSED = 1000
    private const val WATCHDOG_MS = 16 * 60_000L
    private const val MAX_QUEUE = 3
    private const val INJECT_COOLDOWN_MS = 1500L
    private const val CALL_OK_MS = 60_000L
    const val ID_CALL = 9
    private const val HALT_MS = 40_000L
    private val KILL_RETRIES_MS = longArrayOf(3_000L, 20_000L)

    class Sheet(val userOpened: Boolean, val close: () -> Unit)

    @Volatile
    var stopped = false
        private set

    @Volatile
    private var stoppedAt = 0L

    // A stopped run's agent can still be alive for a moment after the run ends; refuse its commands until it is surely dead.
    fun halted() = stopped || (stoppedAt > 0 && SystemClock.elapsedRealtime() - stoppedAt < HALT_MS)

    @Volatile
    var running = false
        private set

    @Volatile
    var task = ""
        private set

    @Volatile
    var step = ""
        private set

    @Volatile
    var result = ""
        private set

    @Volatile
    var resultOk = true
        private set

    @Volatile
    var question = ""
        private set

    @Volatile
    var waiting = false
        private set

    @Volatile
    var onChange: (() -> Unit)? = null

    @Volatile
    var sheet: Sheet? = null

    @Volatile
    var presentAt = 0L

    @Volatile
    private var injectedAt = 0L

    fun injected() {
        injectedAt = SystemClock.uptimeMillis()
    }

    // The agent's own tap or gesture can land on Approve or Run; only a tap well clear of one counts as the user's.
    private fun tooSoon(): Boolean {
        val since = SystemClock.uptimeMillis() - injectedAt
        if (since >= INJECT_COOLDOWN_MS) return false
        Log.i("mitten", "approval ignored ${since}ms after injected input")
        return true
    }

    fun mayApprove(ctx: Context) = !ctx.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked && !tooSoon()

    // Seeded from the clock so a run orphaned by a restart of this app cannot end a new run with a reused id.
    @Volatile
    private var runId = (System.currentTimeMillis() / 1000 % 1_000_000).toInt()

    private class Pending(val id: Int) {
        val slot = LinkedBlockingQueue<String>(1)
    }

    @Volatile
    private var pending: Pending? = null
    private val askIds = AtomicInteger()
    private val askLock = Any()
    // origin is the rule's identity ("rule:" + pkg, words and task), so two rules with the same task never take each other's place.
    private class Proposal(val prompt: String, val display: String, val why: String, val origin: String)

    private val proposals = LinkedHashMap<Int, Proposal>()
    private val proposalIds = AtomicInteger()
    private val memos = LinkedHashMap<Int, String>()
    private val memoErrors = HashMap<Int, String>()
    private val memoIds = AtomicInteger()
    private var channels = false

    var interactive = false
        private set

    // A call can't be taken back, so it has its own yes: the user approved `phone ask call "…"`, worded by the service,
    // and that yes lets one tap start one call within a minute.
    @Volatile
    private var callOkUntil = 0L

    // When the approved tap was made, so the call it starts may connect a little later.
    @Volatile
    private var callTapAt = 0L

    fun approveCall() {
        callOkUntil = SystemClock.elapsedRealtime() + CALL_OK_MS
    }

    fun callApproved() = running && SystemClock.elapsedRealtime() < callOkUntil

    fun useCall() {
        callOkUntil = 0L
        callTapAt = SystemClock.elapsedRealtime()
    }

    // A call coming up now was the approved one: the yes is still open or its tap was just made.
    fun callExpected() = callApproved() || (callTapAt > 0 && SystemClock.elapsedRealtime() - callTapAt < CALL_OK_MS)

    fun callConnected() {
        callOkUntil = 0L
        callTapAt = 0L
    }

    fun injectedWithin(ms: Long) = SystemClock.uptimeMillis() - injectedAt < ms

    fun injectedAgo() = SystemClock.uptimeMillis() - injectedAt

    @Volatile
    var origin: String? = null
        private set

    fun scheduled() = running && origin?.startsWith(Scheduler.ORIGIN) == true

    // A schedule's or a rule's run: nobody asked for it just now, so the screen is kept on and pressing power ends it.
    fun unattended() = running && (origin?.startsWith(Scheduler.ORIGIN) == true || origin?.startsWith(Rules.ORIGIN) == true)

    // Whether the current or last run was one nobody started just now, for a call its last tap starts after it ends.
    @Volatile
    var lastUnattended = false
        private set

    enum class Queued { YES, FULL, IDLE }

    @Synchronized
    fun holds(origin: String) = (running && this.origin == origin) || queue.any { it.third == origin }

    // A schedule waits in the queue by id; the scheduler decides afresh, when its turn comes, whether it may still run.
    @Synchronized
    fun queue(ctx: Context, origin: String): Queued {
        if (!running) return Queued.IDLE
        if (this.origin == origin || queue.any { it.third == origin }) return Queued.YES
        if (queue.size >= MAX_QUEUE) return Queued.FULL
        queue.addLast(Triple("", origin, origin))
        return Queued.YES
    }

    // Starts the next waiting task once nothing runs. Called when a run ends and whenever a waiting schedule is settled without a run.
    @Synchronized
    fun next(ctx: Context) {
        while (!running) {
            val (prompt, display, from) = queue.removeFirstOrNull() ?: return
            if (from != null && from.startsWith(Scheduler.ORIGIN)) {
                main.post { Scheduler.start(ctx, from.removePrefix(Scheduler.ORIGIN)) }
                return
            }
            run(ctx, prompt, display, interactive = false, origin = from)?.let {
                Log.w("mitten", "could not start a queued task: $it")
                main.post { Scheduler.finished(ctx, from, "Missed", "Couldn't start: $it") }
            }
        }
    }
    private val main = Handler(Looper.getMainLooper())
    private val queue = ArrayDeque<Triple<String, String, String?>>()

    @Volatile
    var steps: List<String> = emptyList()
        private set

    // The activity log's id for the current or last run, so the sheet's "what did you do?" can open it.
    @Volatile
    var logId: String? = null
        private set

    @Volatile
    var askedAt = 0L
        private set

    @Volatile
    private var app: Context? = null

    fun note(s: String, log: Boolean = true) {
        step = s
        if (steps.lastOrNull() != s) steps = (steps + s).takeLast(3)
        val id = logId
        val ctx = app
        if (log && running && id != null && ctx != null) Runs.step(ctx, id, s)
        onChange?.invoke()
    }

    // With "ask before acting" on, a rule run waits for a slide on Run before the agent starts.
    @Synchronized
    fun propose(context: Context, prompt: String, display: String, why: String, origin: String) {
        val ctx = context.applicationContext
        // A newer match for the same rule replaces the waiting one, so a dismissed prompt never silences a rule.
        proposals.entries.firstOrNull { it.value.origin == origin }?.let { decide(ctx, it.key, false) }
        if (proposals.size >= MAX_QUEUE) decide(ctx, proposals.keys.first(), false)
        val id = proposalIds.incrementAndGet()
        proposals[id] = Proposal(prompt, display, why, origin)
        post(
            ctx, ID_RULE_BASE + id, CHANNEL_ASK, "Run your rule?", "$display\n\n$why", ongoing = false,
            actions = listOf(
                "Look" to look(ctx),
                "Skip" to ruleIntent(ctx, id, false),
            ),
            onSwipe = ruleIntent(ctx, id, false),
        )
        onChange?.invoke()
        show(ctx)
    }

    // A newer match for a rule whose question is still open goes into that question instead of being lost to the cooldown.
    // Same id and notification, and the sheet isn't raised again; false when nothing for that rule is waiting.
    @Synchronized
    fun amend(context: Context, origin: String, prompt: String, why: String): Boolean {
        val ctx = context.applicationContext
        val (id, old) = proposals.entries.firstOrNull { it.value.origin == origin }?.toPair() ?: return false
        val display = old.display
        proposals[id] = Proposal(prompt, display, why, origin)
        post(
            ctx, ID_RULE_BASE + id, CHANNEL_ASK, "Run your rule?", "$display\n\n$why", ongoing = false,
            actions = listOf(
                "Look" to look(ctx),
                "Skip" to ruleIntent(ctx, id, false),
            ),
            onSwipe = ruleIntent(ctx, id, false),
            quiet = true,
        )
        onChange?.invoke()
        return true
    }

    // The agent asks to remember something and carries on; only the user's save on the sheet keeps it.
    @Synchronized
    fun offerMemory(context: Context, text: String): String {
        val ctx = context.applicationContext
        if (memos.values.any { it.equals(text, ignoreCase = true) }) return "already asked the user; it is saved only if they tap save"
        if (memos.size >= MAX_QUEUE) keepMemory(ctx, memos.keys.first(), false)
        val id = memoIds.incrementAndGet() % 1000
        memos[id] = text
        post(
            ctx, ID_MEMORY_BASE + id, CHANNEL_ASK, "Remember this?", text, ongoing = false,
            actions = listOf("Look" to look(ctx), "Don't save" to memoIntent(ctx, id)),
            onSwipe = memoIntent(ctx, id),
        )
        onChange?.invoke()
        show(ctx)
        return "asked the user; it is saved only if they tap save"
    }

    @Synchronized
    fun memory(): Pair<Int, String>? = memos.entries.firstOrNull()?.let { it.key to it.value }

    @Synchronized
    fun memoryOffers() = memos.size

    @Synchronized
    fun memoryError(id: Int): String? = memoErrors[id]

    // Save goes through the same checks as a yes: never from the lock screen, never right after the agent's own input.
    @Synchronized
    fun keepMemory(ctx: Context, id: Int, save: Boolean) {
        if (save && ctx.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked) return
        if (save && tooSoon()) return
        val text = memos[id] ?: return manager(ctx).cancel(ID_MEMORY_BASE + id)
        val said = if (save) Memory.add(ctx, text) else "not saved"
        // A save that fails keeps the offer open with the reason, so the tap isn't silently lost.
        if (said.startsWith("error")) {
            memoErrors[id] = if (said.contains("full")) "i can hold ${Memory.MAX} things. forget one on the memory page, then save." else "i couldn't save that."
            onChange?.invoke()
            return
        }
        memos.remove(id)
        memoErrors.remove(id)
        manager(ctx).cancel(ID_MEMORY_BASE + id)
        val log = logId
        if (running && log != null) Runs.step(ctx, log, "asked to remember: $text · " + if (said == "saved" || said == "already remembered") "you said save" else "not saved", asked = true)
        onChange?.invoke()
    }

    private fun memoIntent(ctx: Context, id: Int): PendingIntent =
        PendingIntent.getBroadcast(
            ctx, 50_000 + id,
            Intent(ctx, ActionReceiver::class.java).setAction(ACTION_MEMORY).putExtra("memo", id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    // Do Not Disturb hides notifications, so questions also open the sheet; being the assistant lets us start it from the background.
    private fun show(ctx: Context) {
        runCatching { ctx.startActivity(Intent(ctx, AskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    @Synchronized
    fun proposal(): Pair<Int, String>? = proposals.entries.firstOrNull()?.let { it.key to "${it.value.display}\n\n${it.value.why}" }

    @Synchronized
    fun decide(ctx: Context, id: Int, run: Boolean) {
        // Run tapped on the lock screen waits: the sheet that opened behind the lock shows the question again once unlocked.
        if (run && ctx.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked) return
        if (run && tooSoon()) return
        manager(ctx).cancel(ID_RULE_BASE + id)
        val p = proposals.remove(id) ?: return
        onChange?.invoke()
        if (run) runOrQueue(ctx, p.prompt, p.display, p.origin)
    }

    private fun ruleIntent(ctx: Context, id: Int, run: Boolean): PendingIntent =
        PendingIntent.getBroadcast(
            ctx, 1000 + id * 2 + (if (run) 0 else 1),
            Intent(ctx, ActionReceiver::class.java).setAction(ACTION_RULE).putExtra("rule", id).putExtra("run", run),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    @Synchronized
    fun runOrQueue(ctx: Context, prompt: String, display: String, origin: String? = null): Boolean {
        if (running) {
            if (queue.size >= MAX_QUEUE || queue.any { if (origin != null) it.third == origin else it.second == display }) return false
            queue.addLast(Triple(prompt, display, origin))
            return true
        }
        run(ctx, prompt, display, interactive = false, origin = origin)?.let {
            post(ctx, ID_RESULT, CHANNEL_RUN, "Couldn't start your rule", it, ongoing = false, actions = emptyList())
            return false
        }
        return true
    }

    @Synchronized
    fun run(context: Context, prompt: String, display: String, interactive: Boolean, origin: String? = null): String? {
        val ctx = context.applicationContext
        if (running) return "the agent is still working on the last task"
        if (!MittenService.running) return "Mitten is off in Accessibility settings"
        if (origin != null) queue.removeAll { it.third == origin }
        val id = runId + 1
        val key = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val loop = Prefs.inApp(ctx)
        val started = if (loop) "the in-app loop" else try {
            ctx.startForegroundService(termux("bash", arrayOf("-c", runner(ctx), "mitten-run", prompt, id.toString(), key) + listOfNotNull(testModels(ctx))))?.className
        } catch (e: Exception) {
            return e.message ?: e.toString()
        } ?: return "Termux is not installed"
        inApp = loop
        // The sheet's result is this run's from now on, so showing it must not clear the answer of an earlier run nobody watched.
        lastAnswer = null
        runId = id
        runKey = key
        stopped = false
        stoppedAt = 0L
        running = true
        task = display
        step = "getting started"
        steps = listOf(step)
        this.interactive = interactive
        lastUnattended = !interactive
        callOkUntil = 0L
        callTapAt = 0L
        this.origin = origin
        app = ctx
        val now = System.currentTimeMillis()
        logId = "$id-$now"
        val source = when {
            interactive -> RunSource.USER
            origin?.startsWith(Scheduler.ORIGIN) == true ->
                if (Schedules.load(ctx).firstOrNull { it.id == origin.removePrefix(Scheduler.ORIGIN) }?.once == true) RunSource.ONCE else RunSource.ROUTINE
            else -> RunSource.RULE
        }
        // Runs only queues the write, so this takes no lock the scheduler could be holding.
        Runs.open(ctx, "$id-$now", display, source, origin?.takeIf { it.startsWith(Scheduler.ORIGIN) }?.removePrefix(Scheduler.ORIGIN), now)
        if (source == RunSource.RULE) Rules.firedBy(origin)?.let { Runs.step(ctx, "$id-$now", it) }
        MittenService.keepAwake(unattended())
        MittenService.watchCalls()
        onChange?.invoke()
        post(ctx, ID_RUN, CHANNEL_RUN, "Mitten is on it", display, ongoing = true, actions = listOf("Stop" to broadcast(ctx, ACTION_STOP, null, 0)))
        main.postDelayed({
            if (running && runId == id) {
                kill(ctx, id)
                done(ctx, "The agent stopped responding, so I ended the task.", id, failed = true)
            }
        }, WATCHDOG_MS)
        Log.i("mitten", "run $id started by $started")
        // Started last, so its first phone command finds the run, its key and its log entry in place.
        if (loop) AgentLoop.start(ctx, prompt, id, key)
        return null
    }

    @Synchronized
    fun done(ctx: Context, text: String, id: Int?, failed: Boolean = false) {
        if (!running || id != runId) return
        val answered = !stopped && unattended()
        running = false
        resultOk = !stopped && !failed && !text.startsWith("Timed out")
        val title = if (stopped) "Stopped" else if (resultOk) "Done" else "Didn't finish"
        val outcome = if (stopped) RunOutcome.STOPPED else if (resultOk) RunOutcome.DONE else RunOutcome.DIDNT_FINISH
        stopped = false
        pending?.slot?.offer("the task has ended")
        // A question can outlive its asker (a rebind of the service ends the wait), and must never outlive the run.
        settle(ctx, null)
        result = RunLog.plain(text).ifBlank { "(no answer)" }
        logId?.let { Runs.close(ctx, it, outcome, result) }
        step = ""
        onChange?.invoke()
        manager(ctx).cancel(ID_RUN)
        manager(ctx).cancel(ID_ASK)
        // An agent that ends its own run early must not keep acting after the stop button is gone.
        kill(ctx, id)
        // Nobody watched a one-time task, routine or rule run, so its answer comes to them: the sheet rises if they're using the phone, otherwise a heads-up.
        // Each answer has its own notification, which opens its run, so one that follows can't hide it.
        if (answered) answer(ctx, runId, title) else post(ctx, ID_RESULT, CHANNEL_RUN, title, result, ongoing = false, actions = emptyList())
        val from = origin
        // Posted, never called under this lock: the scheduler takes its own lock and then this one.
        main.post { Scheduler.finished(ctx, from, title, result) }
        main.post { Rules.ended(ctx, from) }
        origin = null
        MittenService.keepAwake(false)
        if (interactive) {
            interactive = false
            ctx.startActivity(
                Intent(ctx, AskActivity::class.java).putExtra(AskActivity.EXTRA_RESULT, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
        next(ctx)
    }

    private fun answer(ctx: Context, id: Int, title: String) {
        val nid = ID_ANSWER_BASE + id % 1000
        val tap = logId?.let {
            PendingIntent.getActivity(ctx, nid, MittenActivity.openRun(ctx, it), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val text = result
        // A run about to start, or another rule's question, would take the sheet over; an open sheet shows the answer itself
        // and keeps what the user is typing.
        val why = when {
            queue.isNotEmpty() || Rules.waiting > 0 || proposals.isNotEmpty() -> "heads-up: another run is about to start"
            AskActivity.showing -> "in the open sheet"
            else -> busy(ctx)
        }
        Log.i("mitten", "answer of run $id: " + (why ?: "sheet rises"))
        post(ctx, nid, if (why == null || why == "in the open sheet") CHANNEL_RUN else CHANNEL_ANSWER, title, text, ongoing = false, actions = emptyList(), tap = tap)
        answerIds.remove(nid)
        answerIds.addLast(nid)
        while (answerIds.size > MAX_ANSWERS) manager(ctx).cancel(answerIds.removeFirst())
        lastAnswer = nid
        if (why != null) return
        val at = SystemClock.elapsedRealtime()
        runCatching {
            ctx.startActivity(
                Intent(ctx, AskActivity::class.java).putExtra(AskActivity.EXTRA_RESULT, true).putExtra(AskActivity.EXTRA_ROSE, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
        // Some phones refuse a start from the background without a word; then the answer comes as a heads-up after all.
        main.postDelayed({
            if (AskActivity.resumedAt < at) {
                Log.i("mitten", "answer of run $id: the sheet didn't open, heads-up instead")
                post(ctx, nid, CHANNEL_ANSWER, title, text, ongoing = false, actions = emptyList(), tap = tap)
            }
        }, RISE_CHECK_MS)
    }

    private val answerIds = ArrayDeque<Int>()
    private var lastAnswer: Int? = null

    // The sheet has shown the last run's answer, so its notification has done its job.
    @Synchronized
    fun answerSeen(ctx: Context) {
        val nid = lastAnswer ?: return
        lastAnswer = null
        answerIds.remove(nid)
        manager(ctx).cancel(nid)
    }

    // Why the sheet must not come up now, or null when the phone is unlocked, on, not in a call and not being typed in.
    private fun busy(ctx: Context): String? {
        val pm = ctx.getSystemService(android.os.PowerManager::class.java)
        val km = ctx.getSystemService(android.app.KeyguardManager::class.java)
        val mode = ctx.getSystemService(android.media.AudioManager::class.java).mode
        return when {
            !pm.isInteractive -> "heads-up: the screen is off"
            km.isKeyguardLocked -> "heads-up: the phone is locked"
            mode != android.media.AudioManager.MODE_NORMAL || NotifReader.inCall() -> "heads-up: a call (audio mode $mode)"
            MittenService.keyboardShown() -> "heads-up: a keyboard is open"
            else -> null
        }
    }

    @Synchronized
    fun stop(ctx: Context, text: String = "Stopped. I won't do anything more.") {
        if (!running || stopped) return
        val dropped = queue.map { it.third }
        main.post { dropped.forEach { Scheduler.finished(ctx, it, "Missed", "Skipped because you stopped the task before it.") } }
        main.post { Rules.stopped(ctx) }
        queue.clear()
        stopped = true
        stoppedAt = SystemClock.elapsedRealtime()
        pending?.slot?.offer("stopped by the user")
        val app = ctx.applicationContext
        val id = runId
        // Waiting for the agent's next phone command could take a whole model turn; ending the run kills it now.
        done(app, text, id)
        // The first kill misses an agent whose pid file is not written yet; repeating it is harmless.
        KILL_RETRIES_MS.forEach { main.postDelayed({ kill(app, id) }, it) }
    }

    fun reset(ctx: Context) {
        if (running) return
        // A run that outlived a restart of this app has no stop button any more.
        kill(ctx)
        manager(ctx).cancel(ID_RUN)
        manager(ctx).cancel(ID_ASK)
    }

    // Whether the current or last run is the in-app loop rather than pi in Termux.
    @Volatile
    var inApp = false
        private set

    private fun kill(ctx: Context, id: Int? = null) {
        AgentLoop.cancel(id)
        if (id != null && inApp) return
        val args = id?.let { arrayOf(it.toString()) } ?: emptyArray()
        runCatching { ctx.startForegroundService(termux("mitten-stop", args)) }
    }

    // Sent with every run rather than installed in Termux, where the agent's own shell could rewrite it.
    private fun runner(ctx: Context) = ctx.assets.open("termux/mitten-run").bufferedReader().use { it.readText() }

    // The fake-provider harness puts this file in place with adb run-as, which only works on a debuggable build; the agent cannot write here.
    private fun testModels(ctx: Context): String? {
        if (ctx.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE == 0) return null
        return runCatching { java.io.File(ctx.filesDir, "test-models.json").takeIf { it.isFile }?.readText() }.getOrNull()
    }

    private fun termux(script: String, args: Array<String>) = Intent("com.termux.RUN_COMMAND")
        .setClassName("com.termux", "com.termux.app.RunCommandService")
        .putExtra("com.termux.RUN_COMMAND_PATH", "$BIN/$script")
        .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", args)
        .putExtra("com.termux.RUN_COMMAND_WORKDIR", WORKDIR)
        .putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)

    // Each run's agent gets its own random key, so a stopped agent that is still alive cannot act inside the next run.
    @Volatile
    private var runKey = ""

    fun live(key: String): Int = if (running && key.isNotEmpty() && java.security.MessageDigest.isEqual(key.toByteArray(), runKey.toByteArray())) runId else -1

    fun ask(ctx: Context, question: String, timeoutSeconds: Long, run: Int): String = synchronized(askLock) {
        var log: String? = null
        val p = synchronized(this) {
            if (halted()) return "stopped by the user"
            if (!running || runId != run) return "the task has ended"
            log = logId
            Pending(askIds.incrementAndGet()).also {
                pending = it
                waiting = true
                this.question = question
                askedAt = System.currentTimeMillis()
            }
        }
        onChange?.invoke()
        show(ctx)
        post(
            ctx, ID_ASK, CHANNEL_ASK, "Mitten needs your OK", question, ongoing = true,
            actions = listOf(
                "Look" to look(ctx),
                "No" to broadcast(ctx, ACTION_ANSWER, "denied", 2, p.id),
            ),
        )
        val answer = try {
            p.slot.poll(timeoutSeconds, TimeUnit.SECONDS) ?: "no answer within $timeoutSeconds seconds"
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            "the question was cancelled"
        } finally {
            settle(ctx, p)
        }
        val said = when (answer) {
            "approved" -> "you said yes"
            "denied" -> "you said no"
            else -> answer
        }
        val q = question.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && it != "Allow?" }.joinToString(" · ")
        // A run that ended while this waited may already have started the next one, which must not get this answer.
        if (synchronized(this) { running && runId == run }) {
            log?.let { Runs.step(ctx, it, "asked you: ${q.take(160)} · $said", asked = true) }
            note(said, log = false)
        }
        answer
    }

    fun answer(ctx: Context, a: String) {
        if (a == "approved" && tooSoon()) return
        val p = pending
        if (p != null) p.slot.offer(a) else if (waiting) {
            // Nothing waits for this answer any more, so the question only needs to go away.
            settle(ctx, null)
            onChange?.invoke()
        }
    }

    // Never clears a newer asker's question; with none pending it still clears a leftover one.
    private fun settle(ctx: Context, p: Pending?) = synchronized(this) {
        if (p != null && pending != null && pending !== p) return@synchronized
        pending = null
        waiting = false
        manager(ctx).cancel(ID_ASK)
    }

    // Yes is never one tap in the shade: "Look" opens the sheet, where it takes the slide.
    private fun look(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx, ID_LOOK, Intent(ctx, AskActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun broadcast(ctx: Context, action: String, answer: String?, code: Int, ask: Int = 0): PendingIntent =
        PendingIntent.getBroadcast(
            ctx, code,
            Intent(ctx, ActionReceiver::class.java).setAction(action).putExtra("answer", answer).putExtra("ask", ask),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun manager(ctx: Context): NotificationManager {
        val m = ctx.getSystemService(NotificationManager::class.java)
        if (!channels) {
            m.createNotificationChannel(NotificationChannel(CHANNEL_RUN, "Tasks and results", NotificationManager.IMPORTANCE_DEFAULT))
            m.createNotificationChannel(NotificationChannel(CHANNEL_ASK, "Questions for you", NotificationManager.IMPORTANCE_HIGH))
            m.createNotificationChannel(NotificationChannel(CHANNEL_ANSWER, "Answers from things I do on my own", NotificationManager.IMPORTANCE_HIGH))
            channels = true
        }
        return m
    }

    // shown is what a lock screen that hides sensitive content may show instead: the title, unless it quotes the task.
    fun notifyUser(ctx: Context, id: Int, title: String, text: String, actions: List<Pair<String, PendingIntent>>, shown: String = title) =
        post(ctx, id, CHANNEL_ASK, title, text, ongoing = false, actions = actions, shown = shown)

    fun cancel(ctx: Context, id: Int) = manager(ctx).cancel(id)

    fun hangUpIntent(ctx: Context): PendingIntent = broadcast(ctx, ACTION_HANG_UP, null, 60_000)

    private fun post(
        ctx: Context, id: Int, channel: String, title: String, text: String,
        ongoing: Boolean, actions: List<Pair<String, PendingIntent>>, onSwipe: PendingIntent? = null, quiet: Boolean = false,
        tap: PendingIntent? = null, shown: String = title,
    ) {
        // Tasks, answers and the notifications a rule read can be private; with "hide sensitive content" on, the lock screen shows only
        // this, with the same buttons a lock screen showing everything would show.
        val public = Notification.Builder(ctx, channel)
            .setSmallIcon(R.drawable.ic_pebble_small)
            .setColor(Look.accent)
            .setContentTitle(shown)
            .setContentText("Unlock to see more")
            .apply { for ((label, pi) in actions) addAction(Notification.Action.Builder(null, label, pi).build()) }
            .build()
        val b = Notification.Builder(ctx, channel)
            .setSmallIcon(R.drawable.ic_pebble_small)
            .setColor(Look.accent)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(public)
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing && actions.isEmpty())
            .setOnlyAlertOnce(id == ID_RUN || quiet)
            .setContentIntent(
                tap ?: PendingIntent.getActivity(
                    ctx, id, Intent(ctx, AskActivity::class.java).putExtra(AskActivity.EXTRA_RESULT, id == ID_RESULT),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
        onSwipe?.let { b.setDeleteIntent(it) }
        for ((label, pi) in actions) b.addAction(Notification.Action.Builder(null, label, pi).build())
        manager(ctx).notify(id, b.build())
    }

    class ActionReceiver : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                ACTION_STOP -> stop(ctx)
                ACTION_HANG_UP -> MittenService.hangUpCall(ctx)
                // Notifications can only say no; yes takes the slide in the sheet.
                ACTION_RULE -> decide(ctx, intent.getIntExtra("rule", -1), false)
                ACTION_MEMORY -> keepMemory(ctx, intent.getIntExtra("memo", -1), false)
                // A tap on an older question's notification carries that question's id and is ignored.
                ACTION_ANSWER -> {
                    val a = intent.getStringExtra("answer") ?: "denied"
                    if (a == "approved") return
                    pending?.takeIf { it.id == intent.getIntExtra("ask", -1) }?.slot?.offer(a)
                }
            }
        }
    }
}
