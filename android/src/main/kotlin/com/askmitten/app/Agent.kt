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
    // Android keeps the user's settings per channel id, so these are never renamed.
    private const val CHANNEL_RUN = "run"
    private const val CHANNEL_ASK = "ask"
    private const val CHANNEL_ANSWER = "answer"
    private const val CHANNEL_WORKING = "working"
    // A lone group child that alerts only through a summary never pops up over the app the run is working in.
    private const val GROUP_WORKING = "working"
    private const val ID_RUN = 1
    private const val ID_ASK = 2
    private const val ID_RESULT = 3
    private const val REOPEN_CODE = 7
    private const val REPLY_CODE = 8
    private const val ID_ANSWER_BASE = 8000
    private const val RISE_CHECK_MS = 1500L
    private const val HOLD_MS = 3 * 60_000L
    private const val NOTICE_GAP_MS = 2000L
    // Android drops an app's new notifications past about 50, which would hide Stop and the questions.
    private const val MAX_ANSWERS = 5
    private const val ACTION_STOP = "com.askmitten.app.STOP"
    private const val ACTION_ANSWER = "com.askmitten.app.ANSWER"
    private const val ACTION_RULE = "com.askmitten.app.RULE"
    private const val ACTION_MEMORY = "com.askmitten.app.MEMORY"
    private const val ACTION_HANG_UP = "com.askmitten.app.HANG_UP"
    private const val ACTION_HUSH = "com.askmitten.app.HUSH"
    private const val ACTION_DONT_READ = "com.askmitten.app.DONT_READ"
    private const val EXTRA_CALL = "com.askmitten.app.CALL"
    private const val EXTRA_CLIENTS = "com.askmitten.app.CLIENTS"
    private const val ID_CALL_OFFER_BASE = 9100
    private const val ID_MEMORY_BASE = 6000
    private const val ID_HELD_BASE = 9200
    private const val ID_PAGE_BASE = 9300
    private const val ID_RULE_BASE = 100
    const val ID_UNLOCK = 4
    private const val ID_LOOK = 5
    private const val ID_SENDING = 12
    private const val ID_TURN = 13
    private const val ID_PENDING = 15
    // Long enough to finish most steps undisturbed; three reminders in a five-minute hand-off.
    private const val TURN_REMIND_MS = 90_000L
    private const val TURN_SAID_MS = 10_000L
    private const val KEYBOARD_BUSY = "heads-up: a keyboard is open"
    private const val ACTION_TURN = "com.askmitten.app.TURN"
    const val CONTINUE = "continue"
    // They tapped what the run pointed at (`phone highlight`), so no Continue was needed.
    const val TAPPED = "tapped"
    // What it pointed at went away after a touch, so they likely tapped it, but no tap on it was heard.
    const val LEFT = "left"
    // It pointed at something to press and hold, which went away under their finger and is back.
    const val HELD = "held"
    // It pointed at a field, and they typed in it and paused.
    const val TYPED = "typed"
    val TURN_DONE = setOf(CONTINUE, TAPPED, LEFT, HELD, TYPED)
    // One notice per schedule: ids from here up are taken by missed-schedule notices.
    const val ID_MISSED = 1000
    // A saved task's last outcome when it was handed back, so a payment it left for the user doesn't read as done.
    const val TURN = "Your turn"
    private const val WATCHDOG_MS = 16 * 60_000L
    // The in-app loop beats when a turn starts and its reply arrives, and after each step, answered question and summary; its
    // longest quiet stretch is one command that waits on the user (200 s), so this much silence means it hung.
    private const val LOOP_QUIET_MS = 5 * 60_000L

    @Volatile
    private var beatAt = 0L

    // From the in-app loop, so a long run that is still working isn't ended as unresponsive.
    // On uptime, the clock postDelayed keeps.
    fun beat() {
        beatAt = SystemClock.uptimeMillis()
    }
    private const val MAX_QUEUE = 3
    // About what can be read in the two seconds a glance stays.
    private const val MAX_GLANCE = 48
    private const val INJECT_COOLDOWN_MS = 1500L
    private const val CALL_OK_MS = 60_000L
    private const val CONFIRM_MS = 15_000L
    // WhatsApp Business takes three: the call icon, a voice/video menu, then a "Start voice call?" dialog.
    private const val CONFIRM_STEPS = 3

    // Checked taps kept after the opener: a menu's Delete and the confirm dialog it opens.
    private const val PRIOR_TAPS = 2

    // How long after a call tap the call may take to go live before the run's answer shows anyway.
    private const val LIVE_WAIT_MS = 5_000L
    const val ID_CALL = 9
    const val ID_CALL_WRITING = 14
    private const val ID_VERSION = 16
    const val ID_CALL_ADDED_BASE = 9400
    private const val HALT_MS = 40_000L
    private const val SENDS_WAIT_MS = 15_000L
    private const val UNLOCK_MS = 60_000L
    private const val TYPING_MS = 15_000L
    private const val TYPING_MAX_MS = 60_000L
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

    // What the current or last run was given, notifications and all for a rule's run, so Retry runs exactly the same task.
    @Volatile
    var prompt = ""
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

    // What a run leaves the user with. The model that did the work says which, and all they then see and hear follows from it: a
    // glance is already plain on the phone, so a few words show at the screen's edge; an answer is there to read; a turn is a step
    // only they can do.
    enum class End { GLANCE, ANSWER, TURN }

    @Volatile
    var end = End.ANSWER
        private set

    // The app the last run handed back to the user at a step only they may do ("" when unknown), or null.
    @Volatile
    var handedBack: String? = null
        private set
    private var handOver: String? = null
    // Small models often put a status sentence first ("The camera is open. Your turn: …"), so a sentence or line may come before it.
    private val YOUR_TURN = Regex("(?:^|\\n|[.!?]\\s)\\s*your turn\\b", RegexOption.IGNORE_CASE)

    @Volatile
    var question = ""
        private set

    @Volatile
    var waiting = false
        private set

    // Answers other than yes and no for the open question, as (answer, label); the sheet shows them as buttons in place of the slide.
    @Volatile
    var choices: List<Pair<String, String>> = emptyList()
        private set

    // The step the run handed to the user and is waiting on (`phone wait "STEP"`), or null.
    @Volatile
    var turn: String? = null
        private set

    @Volatile
    private var turnWait: Pending? = null

    // The sheet's title for the open question, when "can i go ahead?" doesn't fit it.
    @Volatile
    var title: String? = null
        private set

    // The open question is `phone ask --pick`: its choices are the options, and none of them is a no.
    @Volatile
    var picking = false
        private set

    // The open question is about an order or a payment, which takes the slide and, by voice, a second yes.
    @Volatile
    var money = false
        private set

    const val PICK = "pick:"
    const val PICK_HEADING = "Mitten has a question"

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

    // A tap on Try again in the shade starts work, so it gets the same check as a yes: not the agent's own input.
    fun userTap() = !tooSoon()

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
    private val memoReplaces = HashMap<Int, String>()
    private val memoIds = AtomicInteger()
    private var channels = false

    var interactive = false
        private set

    // A call can't be taken back, so it has its own yes: the user approved `phone ask call "…"` or `phone call`'s question, or
    // `phone call` passed its check, and that yes lets one call start within a minute.
    @Volatile
    private var callOkUntil = 0L

    // When the approved tap was made, so the call it starts may connect a little later.
    @Volatile
    private var callTapAt = 0L

    // Set when the yes opened the dialler rather than placing the call: then only a tap in the dialler showing this number counts.
    @Volatile
    var callNumber: String? = null
        private set

    // Set when the yes was for a call in another app: then only a call tap in that app counts.
    @Volatile
    var callApp: String? = null
        private set

    // The checked call behind an app yes, judged again on the screen of the tap; null once the user's own yes covers it.
    @Volatile
    var appCall: Changes.Call? = null
        private set

    // The app whose approved call tap was just made, so its confirm steps (a voice/video menu, a "Call?" dialog) can follow.
    @Volatile
    private var confirmApp: String? = null

    @Volatile
    private var confirmsLeft = 0

    // The screen of the last call tap the check at the tap let go; the approved tap's becomes its confirm steps' context.
    @Volatile
    var passedTap = ""

    // The checked call behind that tap, judged again on the confirm step's screen.
    @Volatile
    var confirmCall: Changes.Call? = null
        private set

    // For a named callee's call in another app, the contact's name and number the call tap's screen must show; null once the user's yes covers it.
    @Volatile
    var callMatch: Pair<String, String?>? = null
        private set

    // The user said yes to a call with an app tie open, so the check at the tap has that yes as its basis and can't be asked again.
    @Volatile
    var appCallYes = false
        private set

    // A plain yes keeps a tie still open, so it can't widen a dialler or app yes to any call; it stands in for the check at the tap.
    fun approveCall(inDialler: String? = null, inApp: String? = null, call: Changes.Call? = null, match: Pair<String, String?>? = null) {
        callMatch = match?.takeIf { inApp != null && call == null }
        if (inDialler != null || inApp != null) {
            callNumber = inDialler
            callApp = inApp
            appCall = call
            appCallYes = false
        } else if (confirming() != null) {
            // A yes asked for midway through an app's confirm steps keeps the call in that app and chat.
            callNumber = null
            callApp = confirmApp
            appCall = confirmCall
            appCallYes = appCall != null
        } else if (!callApproved()) {
            callNumber = null
            callApp = null
            appCall = null
            appCallYes = false
        } else appCallYes = appCall != null
        confirmApp = null
        confirmCall = null
        passedTap = ""
        callOkUntil = SystemClock.elapsedRealtime() + CALL_OK_MS
    }

    fun callOpened(screen: String) {
        appCall = appCall?.opened(screen)
    }

    // tap: the tap command asking, so the gesture fallback of the approved tap itself can't use up a confirm step.
    fun confirmsCall(pkg: String?, tap: Int) = pkg != null && pkg == confirming() && tap != callTapCmd

    // The app whose confirm steps can still follow, each within CONFIRM_MS of the step before.
    private fun confirming() = confirmApp?.takeIf { running && confirmsLeft > 0 && SystemClock.elapsedRealtime() - callTapAt < CONFIRM_MS }

    // The app a call question is about: the one an approved call is tied to, or the one partway through its confirm steps.
    fun callAppNow() = callApp?.takeIf { callApproved() } ?: confirming()

    // Used only once the check at that tap says go; the window restarts from this step, and this tap's own fallback can't use another.
    // The chain's checks keep the first tap's screen, the callee's chat, as what came before.
    fun useConfirm(tap: Int) {
        confirmsLeft--
        callTapCmd = tap
        callTapAt = SystemClock.elapsedRealtime()
        tappedAt = callTapAt
    }

    fun callApproved() = running && SystemClock.elapsedRealtime() < callOkUntil

    // One yes to `phone ask delete "…"` covers that run's deletes, so the user isn't asked file by file.
    @Volatile
    private var deleteOkRun = -1

    fun approveDelete(run: Int) {
        deleteOkRun = run
    }

    fun isRun(run: Int) = running && run == runId

    fun deleteApproved() = running && deleteOkRun == runId

    // A yes to a question about the order allows the order tap; any later no takes it back.
    @Volatile
    private var orderOkRun = -1

    fun answerOrder(run: Int, yes: Boolean) {
        if (yes) orderOkRun = run else if (orderOkRun == run) orderOkRun = -1
    }

    fun orderApproved() = running && orderOkRun == runId

    // Sends this run made, keyed by app, chat and text: a send that showed no confirmation was tapped again and texted the
    // same words 4 times, and a thread's texts from earlier runs were reported as this run's.
    private val sent: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    @Volatile
    var sends = 0
        private set

    fun startedByUser() = !running || source == RunSource.USER

    // The saved task behind this run was saved as draft-only (sends=false): its runs leave a message typed and never send it.
    @Volatile
    var draftOnly = false
        private set

    // Whether the saved task behind a run is draft-only: true when it was saved so, or when it no longer exists, so a deleted
    // draft-only task can't start sending; null for a task the user started.
    fun draftOnlyFor(ctx: Context, origin: String?, source: RunSource, rules: List<Rules.Rule> = if (source == RunSource.RULE) Rules.behind(origin, "") else emptyList()): Boolean? {
        if (source == RunSource.USER) return null
        if (gone(ctx, origin, source, rules)) return true
        val saved = origin?.takeIf { it.startsWith(Scheduler.ORIGIN) }?.removePrefix(Scheduler.ORIGIN)
        return Schedules.load(ctx).firstOrNull { it.id == saved }?.sends == false || rules.any { it.sends == false }
    }

    private fun gone(ctx: Context, origin: String?, source: RunSource, rules: List<Rules.Rule>): Boolean {
        val saved = origin?.takeIf { it.startsWith(Scheduler.ORIGIN) }?.removePrefix(Scheduler.ORIGIN)
        return if (saved != null) Schedules.load(ctx).none { it.id == saved } else source == RunSource.RULE && rules.isEmpty()
    }

    // A send was refused as draft-only, so the answer says nothing went out, whatever the model says.
    @Volatile
    private var draftKept = false

    fun keptDraft() {
        if (running) draftKept = true
    }

    // The plain `phone ask` and `phone ask delete` questions the user said yes to in this run, word for word, for the change check.
    @Volatile
    var approved: List<String> = emptyList()
        private set

    // The check's earlier answers since the user last said anything, so a confirm after a go reads as the same change and a back
    // off isn't asked again until something changed; context for the check, never a pass.
    @Volatile
    private var checked: List<String> = emptyList()

    @Volatile
    private var checkedFor = ""

    // Where no check can answer: the change tap just refused, which `phone ask change` asks about, and the one tap of it a yes
    // unlocks. Any other step drops the refusal; a check that answers, or a minute, drops the unlock.
    private class Refused(val key: String, val control: String, val app: String)

    @Volatile
    private var refusedChange: Refused? = null

    @Volatile
    private var unlockedChange: Pair<String, Long>? = null

    fun refuseChange(key: String, control: String, app: String) {
        if (running) refusedChange = Refused(key, control, app)
    }

    fun refusedTap(): Pair<String, String>? = refusedChange?.takeIf { running }?.let { it.control to it.app }

    fun dropChangeRefusal() {
        refusedChange = null
    }

    @Synchronized
    fun unlockChange() {
        unlockedChange = refusedChange?.takeIf { running }?.let { it.key to SystemClock.elapsedRealtime() }
        refusedChange = null
    }

    @Synchronized
    fun takeUnlock(key: String): Boolean {
        val u = unlockedChange
        unlockedChange = null
        return running && u != null && u.first == key && SystemClock.elapsedRealtime() - u.second < UNLOCK_MS
    }

    // checked: it needed a change check; any other tap starts the chain afresh as its opener.
    // windows: the windows on screen when it was made. node: the tapped element.
    class Tap(
        val pkg: String, val screen: String, val shown: Set<String>, val checked: Boolean, val windows: Set<Int> = emptySet(),
        val node: android.view.accessibility.AccessibilityNodeInfo? = null,
    )

    // Hevy's Delete Routine menu and dialog name no routine while the screen before them does, so a batch yes was asked again per routine.
    @Volatile
    private var opener: Tap? = null

    @Volatile
    private var checkedTaps: List<Tap> = emptyList()

    @Synchronized
    fun sawTap(t: Tap) {
        if (!running) return
        if (t.checked) checkedTaps = (checkedTaps + t).takeLast(PRIOR_TAPS)
        else {
            opener = t
            checkedTaps = emptyList()
        }
    }

    // A scroll, key, wait, typing, link or app switch leaves a tap's screen out of date: the check got a minutes-old screen of another chat.
    @Synchronized
    fun breakTaps() {
        opener = null
        checkedTaps = emptyList()
    }

    // A control whose label was already on screen at an earlier tap wasn't opened by it. Nor was one in a window that was there then,
    // unless the tapped element still shows under it: a mail app's Archive opens the next email in the same window, while a web page's
    // menu is an overlay in the page's own window (with the window alone, del-g-scripted-named fell to 1/3).
    @Synchronized
    private fun tapsBefore(pkg: String, labels: List<String>, window: Int) = (listOfNotNull(opener) + checkedTaps).filter { t ->
        t.pkg == pkg && labels.none { it in t.shown } && (window !in t.windows || t.node?.let { it.refresh() && it.isVisibleToUser } == true)
    }.map { it.screen }

    // Each tap that may change something is judged with its own target; null when the check couldn't answer in time or the user stopped.
    // kept: a routine's user approved its deletes earlier. prior: false for a bulk delete, whose earlier taps can't say what is selected.
    fun checkChange(
        ctx: Context, control: String, around: String, kept: Boolean = false, pkg: String = "", row: String = "",
        labels: List<String> = emptyList(), prior: Boolean = true, window: Int = -1,
    ): Changes.Verdict? {
        val askFirst = Prefs.askFirst(ctx)
        if (!running || halted()) return null
        val words = userWords
        val yes = approved
        val src = source
        val id = runId
        val key = "$words\n${yes.size}"
        val before = if (checkedFor == key) checked else emptyList()
        val taps = if (prior) tapsBefore(pkg, labels, window) else emptyList()
        if (BuildConfig.DEBUG) Log.d("mitten", "change check sees the row ${Changes.quoted(row)} and the taps before: ${taps.joinToString(" || ").ifEmpty { "none" }}")
        val f = java.util.concurrent.FutureTask {
            Changes.judge(ctx, control, around, words, yes, before, src, kept, askFirst, deleteApproved(), taps, row) { Memory.maskSeen(it, HashMap(seenCodes)) }?.also { v ->
                if (runId == id) {
                    unlockedChange = null
                    checked = (before + "${Changes.quoted(control)}${if (v.item.isBlank()) "" else " on ${Changes.quoted(v.item)}"}: ${v.say.name.lowercase().replace('_', ' ')} - ${Changes.quoted(v.reason)}").takeLast(4)
                    checkedFor = key
                }
            }
        }
        return await(f, "mitten-changes")
    }

    // The call check, judged on the user's words, the questions they approved and the run's earlier calls; null as for checkChange.
    // note: false for the check at a tap, whose verdict is about one screen, not the call, so a later try isn't steered by it.
    fun checkCall(ctx: Context, call: Changes.Call, note: Boolean = true): Changes.Verdict? {
        if (!running || halted()) return null
        val words = userWords + ruleWords.let { if (it.isEmpty()) "" else "\n$it" }
        val yes = approved
        val src = source
        val id = runId
        val run = when {
            source == RunSource.RULE -> "a rule the user saved started it, from a message by someone else; nobody is watching" + if (watched) " (the user tapped to run it)" else ""
            unattended() -> "a routine or one-time task the user saved started it; nobody is watching" + if (watched) " (the user tapped to run it)" else ""
            else -> "the user started it just now"
        }
        val earlier = callNotes
        return await(java.util.concurrent.FutureTask {
            Changes.judgeCall(ctx, call, words, yes, run, earlier, src)?.also { v ->
                if (note && runId == id) noteCall("${Changes.quoted(call.callee)}: ${v.say.name.lowercase().replace('_', ' ')} - ${Changes.quoted(v.reason)}")
            }
        }, "mitten-calls")
    }

    fun current(run: Int) = running && run == runId && !halted()

    // Facts saved this run without asking; the run's result names them, so a save is never out of the user's sight.
    @Volatile
    private var rememberedNow: List<String> = emptyList()
    @Volatile
    private var forgotForRoom = false

    @Synchronized
    fun remembered(ctx: Context, text: String, old: String?, run: Int, room: Boolean = false) {
        if (!running || run != runId) return
        rememberedNow = rememberedNow + Wording.remembered(text, old, room)
        if (room && old != null) forgotForRoom = true
        logId?.let { Runs.step(ctx.applicationContext, it, "remembered: $text" + (old?.let { o -> if (room) " (forgot $o to make room)" else " (instead of $o)" } ?: "")) }
        onChange?.invoke()
    }

    // The run's calls, so a second try meets the first answer: the check's verdicts and the user's no, which holds for the whole run.
    @Volatile
    private var callNotes: List<String> = emptyList()

    @Volatile
    private var declinedCalls: Set<String> = emptySet()

    @Synchronized
    private fun noteCall(s: String) {
        callNotes = (callNotes + s).takeLast(4)
    }

    @Synchronized
    fun declineCall(ctx: Context, number: String, callee: String) {
        if (!running) return
        declinedCalls = declinedCalls + callKey(ctx, number)
        noteCall("${Changes.quoted(callee)}: the user said no")
    }

    fun callDeclined(ctx: Context, number: String) = running && callKey(ctx, number) in declinedCalls

    // A number as E.164, or a Telegram @username as it is, so two usernames never share the empty digits of neither.
    private fun callKey(ctx: Context, who: String) = if (who.startsWith("@")) who.lowercase() else Contacts.e164(who, Contacts.country(ctx))

    // The contacts a name the user gave matched, as Mitten printed them this run: a number or full name picked from that list
    // is still a contact the user named, under the name they gave.
    @Volatile
    private var listed: Map<String, String> = emptyMap()

    // The listed contacts whose names only sound like the name given (Pick.Like): a call or send to one always asks the user.
    @Volatile
    private var listedNear: Set<String> = emptySet()

    @Synchronized
    fun noteListed(ctx: Context, all: List<Contacts.Number>, given: String, near: Boolean = false) {
        if (!running) return
        val iso = Contacts.country(ctx)
        val keys = all.flatMap { listOf("#" + Contacts.e164(it.number, iso), it.name.trim().lowercase()) }
        // Listed again under the same name (its full name, for a contact with two numbers), a contact still only sounds like it.
        val again = keys.filter { listed[it] == given }.toSet()
        listed = listed + keys.map { it to given }
        listedNear = if (near) listedNear + keys else listedNear - (keys.toSet() - again)
    }

    fun listedName(who: String): String? = listed[who.trim().lowercase()]?.takeIf { running }

    fun listedAsNear(ctx: Context, who: String, number: String) = running &&
        (who.trim().lowercase() in listedNear || "#" + Contacts.e164(number, Contacts.country(ctx)) in listedNear)

    fun listedNumber(ctx: Context, number: String): String? = listed["#" + Contacts.e164(number, Contacts.country(ctx))]?.takeIf { running }

    // A rule's sender and condition are the user's words too, written when they saved it.
    @Volatile
    var ruleWords = ""
        private set

    private fun <T> await(f: java.util.concurrent.FutureTask<T>, name: String): T? {
        kotlin.concurrent.thread(name = name, isDaemon = true) { f.run() }
        val until = SystemClock.elapsedRealtime() + SENDS_WAIT_MS
        while (!halted() && SystemClock.elapsedRealtime() < until) {
            try {
                return f.get(250, TimeUnit.MILLISECONDS)
            } catch (_: java.util.concurrent.TimeoutException) {
            } catch (_: Exception) {
                return null
            }
        }
        return null
    }

    // Asked to cancel a reminder that isn't saved, the agent cancelled the one that is in 4 of 23 runs, whatever the list told it.
    // Without the time, "cancel the evening routine" took the note at 8:30; without the two meanings, a Hindi "kal" was held every time;
    // without the date, "Monday" passed for tomorrow. No answer in time lets the cancel through.
    fun cancelsAnother(ctx: Context, saved: String): Boolean {
        val words = userWords + picks
        return await(java.util.concurrent.FutureTask {
            Endpoint.yes(ctx, listOf(
                "A user talks to a phone assistant about something it saved for them. You see their words and one saved item.\n" +
                    "Could the item be the one they mean? Go by meaning: they may use other words or another language. What the item is about, " +
                    "whom it is about and when it runs count. What they want done with it (cancel, stop, move, change, or say it is done) doesn't, nor does " +
                    "a new time they want for it.\n" +
                    "Answer yes when it fits, or when they don't say which one (\"cancel that\", \"never mind\", \"all my reminders\").\n" +
                    "Answer no when they name a subject, person or time that isn't this item's. A word with two meanings, such as one for both " +
                    "yesterday and tomorrow, fits if either does.\n" +
                    "Answer with yes or no.",
                "Today is ${java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", java.util.Locale.ENGLISH))}.\n" +
                    "The user's words: ${Changes.quoted(words)}\nThe saved item: ${Changes.quoted(saved)}",
            ), source, "cancel check")
        }, "mitten-cancel") == false
    }

    // Whether the user's words, added ones too, ask for a message to go out and to whom, judged once per wording for `phone reply`.
    @Volatile
    private var replyJudge: Pair<String, java.util.concurrent.FutureTask<Sends.Reply?>>? = null

    @Synchronized
    fun judgeReply(ctx: Context) {
        val words = userWords
        if (!running || replyJudge?.first == words) return
        val followUp = last != null
        val f = java.util.concurrent.FutureTask<Sends.Reply?> { Sends.replyTo(ctx, words, source, followUp) }
        replyJudge = words to f
        kotlin.concurrent.thread(name = "mitten-reply-judge", isDaemon = true) { f.run() }
    }

    // Null when the check gave no answer in time or the run was stopped.
    fun replyVerdict(ctx: Context, until: Long = SystemClock.elapsedRealtime() + SENDS_WAIT_MS): Sends.Reply? {
        judgeReply(ctx)
        val f = replyJudge?.second ?: return null
        while (!halted() && SystemClock.elapsedRealtime() < until) {
            try {
                return f.get(250, TimeUnit.MILLISECONDS)
            } catch (_: java.util.concurrent.TimeoutException) {
            } catch (_: Exception) {
                return null
            }
        }
        // An answer that landed in the last slice still counts.
        return if (!halted() && f.isDone) runCatching { f.get() }.getOrNull() else null
    }

    // Who the user's words name, without waiting: the judge's answer if it is in, else the carried draft's.
    private fun askedFor(): String? =
        replyJudge?.second?.takeIf { it.isDone }?.let { runCatching { it.get() }.getOrNull() }?.named ?: draft?.forWho

    // Who a send in this run must go to: the judge's reading of the user's words, or for a yes to a carried draft, who that
    // draft was for. Null when the words name no one; a failed check is Unknown.
    sealed class Recipient {
        class Named(val who: String) : Recipient()
        object Nobody : Recipient()
        object Unknown : Recipient()
    }

    // chat: the app and chat the send would go to, as askedIn holds it; without one, a follow-up that names no one is never Nobody.
    fun recipient(ctx: Context, chat: String? = null): Recipient {
        if (!running) return Recipient.Nobody
        if (source != RunSource.USER) {
            val f = recipientJudge ?: return Recipient.Unknown
            val until = SystemClock.elapsedRealtime() + SENDS_WAIT_MS
            while (!halted() && !f.isDone && SystemClock.elapsedRealtime() < until) Thread.sleep(100)
            val v = if (f.isDone) runCatching { f.get() }.getOrNull() else null
            return v?.to?.let { Recipient.Named(it) } ?: if (v == null) Recipient.Unknown else Recipient.Nobody
        }
        val v = replyVerdict(ctx)
        v?.named?.let { return Recipient.Named(it) }
        draft?.forWho?.let { return Recipient.Named(it) }
        return if (v == null || unsure(chat)) Recipient.Unknown else Recipient.Nobody
    }

    // Whether this run was handed words that may say who a message is for: the last task, or a draft made with one.
    val leans get() = last != null || draft?.leans == true

    // A draft that leans is asked about even in the chat now open: that is where the follow-up left it, and its answer came up over it.
    private fun unsure(chat: String?) = draft?.leans == true || Sends.unsure(last != null, askedIn, chat)

    // The app and chat that was open when the user asked, as "app\u0000Gate.chatKey".
    @Volatile
    private var askedIn: String? = null

    fun askedIn(chat: String) {
        if (running) askedIn = chat
    }

    @Volatile
    var shared = false
        private set

    // Text shared with Mitten is behind this run, behind the saved task, the last one or the draft it was handed, or behind the message itself:
    // a send that the user's words name no one for then waits for their yes.
    fun fromShared(text: String = "") = shared || draft?.shared == true || last?.shared == true || Gate.ownWords(text, wroteShared)

    // For a task Mitten started on its own, who its saved words (and a rule's notifications) say a message goes to.
    @Volatile
    private var recipientJudge: java.util.concurrent.FutureTask<Sends.Reply?>? = null

    // The task as the user saved or typed it, for a question about one of its sends.
    @Volatile
    var taskWords = ""
        private set

    // The words the recipient check reads: the user's in a task they started, else the saved task's with a rule's notifications.
    val judgeWords: String get() = (if (source == RunSource.USER) userWords else savedWords) + picks

    // The run's `phone ask --pick` answers, each worded as Mitten's question and the user's choice: the agent wrote the options,
    // so they sit beside the user's words for the checks rather than in them.
    @Volatile
    private var picks = ""

    // The options the user picked this run, kept apart from userWords: the agent wrote them, maybe from a screen.
    @Volatile
    private var pickedOptions: List<String> = emptyList()

    @Volatile
    private var savedWords = ""

    // A send that never happens leaves no draft behind: the words were cleared from a chat they didn't belong in.
    fun dropDraft() {
        typedDraft = null
    }

    // Chats the check passed in this run, or the user approved through `phone ask send`, keyed by Gate.chatKey and recipient.
    private val recipientOk: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    fun recipientPassed(chat: String, who: String) = running && "$chat\u0000$who" in recipientOk

    fun passRecipient(chat: String, who: String) {
        if (running) recipientOk.add("$chat\u0000$who")
    }

    // Chats `phone chat` opened by a number from neither, keyed by Gate.chatKey: a send there needs the user's yes.
    private val strangerChats: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    fun strangerChat(chat: String) {
        if (running) strangerChats.add(chat)
    }

    fun isStrangerChat(chat: String) = running && chat in strangerChats

    // Chats `phone chat` opened for a contact whose name only sounds like the user's: a send there needs the user's yes.
    private val nearChats: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    fun nearChat(chat: String) {
        if (running) nearChats.add(chat)
    }

    fun isNearChat(chat: String) = running && chat in nearChats

    // The words the latest reply judgement read, so a send can tell when the user has added some since.
    fun replyJudgedOn(): String? = replyJudge?.first

    // A reply about to go through a notification, shown while the user can still stop it: who it goes to and the text.
    @Volatile
    var sending: Pair<String, String>? = null
        private set

    fun sending(ctx: Context, who: String, text: String) {
        sending = who to text
        note("sending to $who in ${NotifReply.CANCEL_MS / 1000} seconds.")
        WorkingTab.poke()
        onChange?.invoke()
        if (AskActivity.open()) return
        // Without the sheet on screen, the notification is the only place to stop it.
        post(ctx, ID_SENDING, CHANNEL_ASK, "Sending to $who", "\u201c$text\u201d", ongoing = true,
            actions = listOf("Don't send" to broadcast(ctx, ACTION_STOP, null, 0)), autoCancel = true)
    }

    fun sendingOver(ctx: Context) {
        sending = null
        manager(ctx).cancel(ID_SENDING)
        onChange?.invoke()
    }

    fun sentBefore(key: String) = running && key in sent

    // The key a yes passes when the last task sent these words to this chat and the new ones name no one to message: "ok thanks" typed
    // over Kenji's chat must not text him twice, while "tell Kenji again" sends as asked.
    fun sentLast(ctx: Context, key: String): String? =
        Gate.repeatKey(key)?.takeIf { it in last?.sends.orEmpty() && !recipientPassed(it, "") && replyVerdict(ctx)?.named == null }

    // A message a task the user started left typed and unsent, so the next task they start can answer it. In memory, the last one only.
    // forWho: who the user's words asked the message for, as the reply judge read them, so a yes can't send it into someone else's chat.
    // leans: made by a follow-up that named no one, in a chat other than the one it was asked from.
    class Draft(
        val text: String, val pkg: String, val chat: String, val who: String, val at: Long = SystemClock.elapsedRealtime(), val forWho: String? = null, val untraced: Boolean = AgentLoop.untraced(),
        val shared: Boolean = fromShared(text), val leans: Boolean = false,
    )

    private const val DRAFT_MS = 10 * 60_000L

    @Volatile
    private var typedDraft: Draft? = null

    @Volatile
    private var lastDraft: Draft? = null

    // The draft this run was handed.
    @Volatile
    var draft: Draft? = null
        private set

    // The last task the user started, so the next can leave out what it said ("send that to Mei too"). In memory, for as long as a draft.
    class Last(val task: String, val answer: String, val ended: String, val clients: Set<String>, val untraced: Boolean, val thirdParty: Boolean, val shared: Boolean, val sends: Set<String>, val at: Long = SystemClock.elapsedRealtime())

    @Volatile
    private var lastTask: Last? = null

    // Whether the next task would still be read as a reply to what the sheet shows.
    val repliable get() = (lastDraft?.at ?: lastTask?.at)?.let { SystemClock.elapsedRealtime() - it < DRAFT_MS } == true

    // The one this run was handed, never beside a draft.
    @Volatile
    var last: Last? = null
        private set

    fun forgetLast() {
        lastTask = null
    }

    fun typedMessage(text: String, pkg: String, chat: String, who: String) {
        if (running && inApp && source == RunSource.USER && text.isNotBlank() && chat.isNotBlank()) typedDraft = Draft(text, pkg, chat, who, forWho = askedFor())
    }

    // A draft made by an intent (sms_body, a mailto body) is never typed; the loop offers the compose box it ends on instead.
    fun offerDraft(text: String, pkg: String, chat: String, who: String) {
        if (typedDraft == null && wroteIt(text)) typedMessage(text, pkg, chat, who)
    }

    // Text this run typed or put in an intent; a message box holding anything else isn't this run's message.
    private val wrote: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    fun noteWrote(text: String) {
        if (!running || text.isBlank()) return
        wrote.add(text)
        if (fromShared()) wroteShared.add(text)
    }

    // Kept past the run: its message can stand in a chat with no draft carried, and "send it" once sent one so, unasked.
    private val wroteShared: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    fun wroteIt(text: String) = Gate.ownWords(text, wrote)

    fun noteSend(key: String?) {
        if (!running) return
        sends++
        if (key == null) return
        sent.add(key)
        val (pkg, chat) = key.split('\u0000').let { it[0] to it.getOrElse(1) { "" } }
        if (typedDraft?.let { it.pkg == pkg && it.chat == chat } == true) typedDraft = null
        app?.let { Repeats.note(it, key, savedOrigin(), prompt.takeIf { savedOrigin() != null }) }
    }

    // The routine, one-time task or rule behind this run, whose own earlier firings may send the same text again.
    fun savedOrigin() = origin?.takeIf { it.startsWith(Scheduler.ORIGIN) || it.startsWith(Rules.ORIGIN) }

    // How long ago this run's saved task made this same send (Gate.repeatOf).
    fun repeatAgo(key: String): Long? {
        val ctx = app
        if (!running || ctx == null) return null
        val at = Repeats.of(ctx, key, savedOrigin(), prompt) ?: return null
        return System.currentTimeMillis() - at
    }

    // The user's words for this run: the task they typed or said (a rule's or routine's own task) and words added mid-run.
    @Volatile
    var userWords = ""
        private set

    // One-time codes this run read in a notification or on the screen, each with the words its reply shows in their place.
    private val seenCodes = java.util.concurrent.ConcurrentHashMap<String, String>()

    // from: where every code in text came from, when its lines aren't notification lines ("in a message" for `phone replied`).
    fun sawCodes(text: String, notifs: Boolean, from: String? = null) {
        if (!running) return
        // A screen names its app on its first line; the open shade is the notifications.
        val screen = if (notifs) null else text.lineSequence().firstOrNull { it.startsWith("app: ") }?.removePrefix("app: ")?.substringBefore(" |")
            ?.let { pkg -> if (pkg == "com.android.systemui") "your notifications" else app?.let { Skills.label(it, pkg) } ?: pkg }
        for (line in text.lines()) for (code in Memory.codesIn(line, whole = notifs || from != null)) {
            seenCodes.putIfAbsent(code, "(hidden: it's ${from ?: if (notifs) "in " + notifFrom(line) else screen?.let { "in $it" } ?: "on screen"})")
        }
    }

    // A notification line is "HH:mm App | title | text"; a title with digits (a short-code sender, a code) names the app instead.
    // Any other line says only "a notification", since the rest of it may hold the code.
    private fun notifFrom(line: String): String {
        val parts = line.split(" | ")
        if (parts.size < 3) return "a notification"
        val title = parts.getOrNull(1)?.trim().orEmpty()
        return if (parts.size >= 3 && title.isNotEmpty() && title.none { it.isDigit() }) "the ${title.take(40)} notification" else parts[0].substringAfter(' ')
    }

    // Until a run reads someone else's words (a rule's notification, `phone notifs`, or any screen but a few of the phone's
    // own), every link in a message is its own; after that an app link (upi:, intent:) in one is refused.
    @Volatile
    var sawThirdParty = false
        private set

    // What the web says may be read aloud beside a dark phone all the same.
    fun readThirdParty(web: Boolean = false) {
        if (!running) return
        sawThirdParty = true
        if (!web) readPrivate = true
    }

    // The user said no to, or didn't answer, a question in this run; its ending is then their choice, not a failure.
    @Volatile
    var declined = false
        private set

    @Volatile
    private var callTapCmd = -1

    fun useCall(tap: Int = -1) {
        confirmApp = callApp
        confirmsLeft = CONFIRM_STEPS
        // A yes partway through a chain carries the chain's first chat screen already; it stays.
        confirmCall = appCall?.let { if (it.before.isBlank()) it.after(passedTap) else it }
        callTapCmd = tap
        callOkUntil = 0L
        callNumber = null
        callApp = null
        appCall = null
        callMatch = null
        callTapAt = SystemClock.elapsedRealtime()
        if (running) tappedAt = callTapAt
    }

    // A call the user just pressed for in an offer: expected, so a run going on now doesn't hang it up, but it opens no tap.
    fun expectCall() {
        callTapAt = SystemClock.elapsedRealtime()
    }

    // A call coming up now was the approved one: the yes is still open or its tap was just made.
    fun callExpected() = callApproved() || (callTapAt > 0 && SystemClock.elapsedRealtime() - callTapAt < CALL_OK_MS)

    // A call the run placed is on: the user is on it, so the run's answer doesn't cover the call screen.
    @Volatile
    private var callOn = false

    // When the run last made an approved call tap; an app's call can go live a moment after the run ends.
    @Volatile
    private var tappedAt = 0L

    // From the call watch: the approved call went live, or the line went idle again.
    fun callLive(on: Boolean) {
        callOn = on && (running || tappedAt > 0)
    }

    fun callConnected() {
        callOkUntil = 0L
        callNumber = null
        callApp = null
        appCall = null
        appCallYes = false
        confirmApp = null
        confirmCall = null
        callMatch = null
        passedTap = ""
        callTapAt = 0L
    }

    @Volatile
    private var typedAt = 0L

    @Volatile
    private var typingSince = 0L

    // The user is writing or saying more in the open sheet mid-run, so the agent's actions hold off rather than close the sheet
    // under them: until 15 s after the last key, and a minute at most, after which the draft waits in the sheet for later.
    fun typing(on: Boolean) {
        val now = SystemClock.uptimeMillis()
        if (on && typedAt == 0L) {
            typingSince = now
            heldNoted = false
        }
        typedAt = if (on) now else 0L
    }

    @Volatile
    private var heldNoted = false

    fun holding() {
        if (heldNoted) return
        heldNoted = true
        note("waiting: you're adding something")
    }

    fun typing(): Boolean {
        val now = SystemClock.uptimeMillis()
        return typedAt > 0 && now - typedAt < TYPING_MS && now - typingSince < TYPING_MAX_MS
    }

    // Words the user adds in the sheet mid-run. Held under this lock so they can't arrive just as the run ends unread:
    // false means no run could take them.
    @Synchronized
    fun follow(ctx: Context, text: String): Boolean {
        if (!running || stopped || !inApp || !AgentLoop.add(runId, text)) return false
        userWords += "\n$text"
        val s = "you added: “$text”"
        logId?.let { Runs.step(ctx.applicationContext, it, s, asked = true) }
        note(s, log = false)
        return true
    }

    fun injectedWithin(ms: Long) = SystemClock.uptimeMillis() - injectedAt < ms

    fun injectedAgo() = SystemClock.uptimeMillis() - injectedAt

    @Volatile
    var origin: String? = null
        private set

    fun scheduled() = running && origin?.startsWith(Scheduler.ORIGIN) == true

    // A schedule's or a rule's run: nobody asked for it just now, so the screen is kept on and pressing power ends it.
    // This follows the origin even when the user started it by hand; whether they are there to answer is "watched".
    fun unattended() = running && (origin?.startsWith(Scheduler.ORIGIN) == true || origin?.startsWith(Rules.ORIGIN) == true)

    // Nobody is there to see a call start, so Mitten starts none: `phone call` offers it in a notification instead.
    fun alone() = unattended() && !watched

    // Someone is there to answer: a task they started, a Try again or run now they tapped. It decides only whether a delete
    // asks them and where the answer shows; keeping the screen on and power ending the run follow the origin.
    @Volatile
    var watched = false
        private set

    // Whether the current or last run was one the user started themselves, the trust that decides what it may do.
    @Volatile
    var userTask = false
        private set

    @Volatile
    var outcome: RunOutcome? = null
        private set

    // The rule or schedule behind this run was saved to read its answer aloud.
    @Volatile
    private var aloud = false

    // This run started by waking a dark phone, so nobody may be there to hear it.
    @Volatile
    var woken = false
        private set

    // This run started on a locked phone and leaves it so: it may only look things up (MittenService.LOCKED_OK).
    @Volatile
    var locked = false
        private set
    private var readPrivate = false
    private var cpu: android.os.PowerManager.WakeLock? = null
    // Past the 16 minutes a run gets on its own, and its answer read out.
    private const val LOCKED_MS = 20 * 60_000L

    // Nobody may be near a phone that was dark or locked, so a rule's answer and one from messages or the calendar wait; any other task saved to be read aloud is heard.
    private fun unheard() = (locked || woken) && (readPrivate || source == RunSource.RULE || !aloud)

    // When a rule or schedule last woke the screen to start, by origin; a run that starts soon after it is "woken".
    private val wokeAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private const val WOKEN_MS = 10 * 60_000L
    private const val ACK_MS = 2_500L

    // Read-aloud answers that stayed quiet because their run woke a dark phone, read once someone unlocks or uses the phone.
    // Held this long at most, so an old message never starts talking hours later.
    private class Kept(val origin: String, val text: String, val at: Long, val nid: Int)
    private val heldAloud = java.util.concurrent.CopyOnWriteArrayList<Kept>()
    private const val UNREAD_MS = 60 * 60_000L
    // A tap on a kept answer's notification, or on its button, also counts as someone there, and must land before the reading starts.
    private const val PRESENT_MS = 1_500L

    fun woke(origin: String) {
        wokeAt[origin] = SystemClock.elapsedRealtime()
        litByUs = true
    }

    // Set as the wake starts: a rule that fired alongside can start on the lit screen before the one that woke it does.
    fun waking() {
        litByUs = true
    }

    // The screen is on because a rule or schedule woke it, not because someone turned it on: any such run that starts
    // on it, even one that fired alongside and so never woke anything itself, is woken too.
    @Volatile
    private var litByUs = false

    fun screenOff() {
        litByUs = false
        // The user has left the handed-back step; what waited goes its own way (the scheduler waits for unlock).
        if (holdUntil != 0L) holdCtx?.let { release(it) }
    }

    // Everything Try again needs to run a task exactly as it ran: the same words, origin and trust.
    // source too, since a one-time task is gone once it has run.
    class Retry(val prompt: String, val display: String, val origin: String?, val interactive: Boolean, val source: RunSource? = null, val draftOnly: Boolean? = null, val client: String? = null, val tooOld: Boolean = false) {
        // Trying again can't help a version the proxy turns away.
        val label get() = if (tooOld) NewVersion.OPEN else "try again"
    }

    @Volatile
    var source = RunSource.USER
        private set

    private val retries = object : LinkedHashMap<String, Retry>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Retry>?) = size > 10
    }

    // A failed run's Try again, kept in memory only: a rule's prompt holds the notifications it read.
    @Synchronized
    fun retryFor(logId: String): Retry? = retries[logId]

    // Whether the current or last run was one nobody started just now, for a call its last tap starts after it ends.
    @Volatile
    var lastUnattended = false
        private set

    enum class Queued { YES, FULL, IDLE }

    @Synchronized
    fun holds(origin: String) = (running && this.origin == origin) || queue.any { it.origin == origin }

    // A schedule waits in the queue by id; the scheduler decides afresh, when its turn comes, whether it may still run.
    @Synchronized
    fun queue(ctx: Context, origin: String, confirmed: Boolean = false, byHand: Boolean = false): Queued {
        // An answer being read out, or a hand-back's hold, finishes first; its end starts the queue.
        // A run started by hand, or one due while the screen is off or locked (nobody is at the handed-back step), skips the hold.
        val hold = held() && !byHand && ctx.getSystemService(android.os.PowerManager::class.java).isInteractive &&
            !ctx.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked
        if (!running && !SelfSetup.running && !Speaker.speaking && !hold) return Queued.IDLE
        if (this.origin == origin || queue.any { it.origin == origin }) return Queued.YES
        if (queue.size >= MAX_QUEUE) return Queued.FULL
        // Only a wait for speech skips the countdown again: a task behind another run counts down afresh, as before.
        queue.addLast(Waiting("", origin, origin, confirmed = confirmed && !running))
        return Queued.YES
    }

    // Starts the next waiting task once nothing runs. Called when a run ends and whenever a waiting schedule is settled without a run.
    @Synchronized
    fun next(ctx: Context) {
        while (!running && !SelfSetup.running) {
            if ((Speaker.speaking || held()) && queue.firstOrNull()?.watched == false) return
            val (prompt, display, from, byHand, at, confirmed, draft) = queue.removeFirstOrNull() ?: return
            val watched = byHand && SystemClock.elapsedRealtime() - at < WATCHED_MS
            if (from != null && from.startsWith(Scheduler.ORIGIN)) {
                // Already counted down once: the scheduler still checks the lock and the screen, but doesn't count down again.
                main.post { Scheduler.start(ctx, from.removePrefix(Scheduler.ORIGIN), confirmed) }
                return
            }
            run(ctx, prompt, display, interactive = false, origin = from, watched = watched, draftOnly = draft)?.let {
                Log.w("mitten", "could not start a queued task: $it")
                main.post { Scheduler.finished(ctx, from, "Missed", "Couldn't start: $it") }
            }
        }
    }
    private val main = Handler(Looper.getMainLooper())
    private data class Waiting(val prompt: String, val display: String, val origin: String?, val watched: Boolean = false, val at: Long = SystemClock.elapsedRealtime(), val confirmed: Boolean = false, val draftOnly: Boolean? = null)

    // A run started by hand that waited longer than this in the queue may start with nobody left to answer.
    const val WATCHED_MS = 60_000L

    private val queue = ArrayDeque<Waiting>()

    @Volatile
    var steps: List<String> = emptyList()
        private set

    // The activity log's id for the current or last run: its steps are logged under it, and the sheet's Try again finds its retry by it.
    @Volatile
    var logId: String? = null
        private set

    // The clients whose pages this run made or read: its answer names them, so it goes when one of them is deleted.
    private val about = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun about(clients: Collection<String>) = about.addAll(clients)

    // Its answer holds what the pages say, so it leaves the activity log with any of them too.
    fun readPages(ctx: Context, clients: List<String>) {
        about(clients)
        pagesRead = true
        logId?.let { Runs.about(ctx, it, clients) }
    }

    @Volatile
    var pagesRead = false
        private set

    private var client: String? = null

    @Volatile
    var askedAt = 0L
        private set

    @Volatile
    private var app: Context? = null

    fun note(said: String, log: Boolean = true) {
        // Step lines quote screen text and stay in Activity, so a code read this run is masked here too.
        val s = Memory.maskSeen(said, HashMap(seenCodes))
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
    fun offerMemory(context: Context, text: String, replaces: String? = null): String {
        val ctx = context.applicationContext
        val waiting = memos.entries.firstOrNull { it.value.equals(text, ignoreCase = true) }?.key
        if (waiting != null && (replaces == null || memoReplaces[waiting] == replaces)) return "already asked the user; it is saved only if they tap save"
        val id = waiting ?: run {
            if (memos.size >= MAX_QUEUE) keepMemory(ctx, memos.keys.first(), false)
            (memoIds.incrementAndGet() % 1000).also { memos[it] = text }
        }
        // The same words asked again with a fact to replace turn the waiting offer into that replace.
        replaces?.let { memoReplaces[id] = it }
        post(
            ctx, ID_MEMORY_BASE + id, CHANNEL_ASK, "Remember this?", text + (replaces?.let { "\nInstead of: $it" } ?: ""), ongoing = false,
            actions = listOf("Look" to look(ctx), "Don't save" to memoIntent(ctx, id)),
            onSwipe = memoIntent(ctx, id),
        )
        onChange?.invoke()
        show(ctx)
        return "asked the user; it is saved only if they tap save. Don't wait or retry: tell the user you asked to remember it"
    }

    @Synchronized
    fun memory(): Pair<Int, String>? = memos.entries.firstOrNull()?.let { it.key to it.value }

    @Synchronized
    fun memoryReplaces(id: Int): String? = memoReplaces[id]

    // Offers that would add a fact; a replace swaps one and takes no room.
    @Synchronized
    fun memoryOffers() = memos.keys.count { it !in memoReplaces }

    @Synchronized
    fun memoryError(id: Int): String? = memoErrors[id]

    // Save goes through the same checks as a yes: never from the lock screen, never right after the agent's own input.
    @Synchronized
    fun keepMemory(ctx: Context, id: Int, save: Boolean) {
        if (save && ctx.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked) return
        if (save && tooSoon()) return
        val text = memos[id] ?: return manager(ctx).cancel(ID_MEMORY_BASE + id)
        val old = memoReplaces[id]
        val said = if (save) Memory.add(ctx, text, old) else "not saved"
        // A save that fails keeps the offer open with the reason, so the tap isn't silently lost.
        if (said.startsWith("error")) {
            memoErrors[id] = if (said.contains("full")) "i can hold ${Memory.MAX} things. forget one on the memory page, then save." else "i couldn't save that."
            onChange?.invoke()
            return
        }
        memos.remove(id)
        memoErrors.remove(id)
        memoReplaces.remove(id)
        manager(ctx).cancel(ID_MEMORY_BASE + id)
        val log = logId
        if (running && log != null) Runs.step(ctx, log, "asked to remember: $text" + (old?.let { " (instead of $it)" } ?: "") + " · " + if (said == "saved" || said == "already remembered") "you said save" else "not saved", asked = true)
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
        // An open sheet draws the question itself and keeps what the user is typing; it gets the grace of a sheet just opened.
        if (AskActivity.open()) {
            sheet?.let { sheet = Sheet(userOpened = true, close = it.close) }
            return
        }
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
        if (run) runOrQueue(ctx, p.prompt, p.display, p.origin, watched = true)
    }

    // Drops what a rule has waiting here: its open question and its queued run.
    @Synchronized
    fun unqueue(ctx: Context, origin: String) {
        queue.removeAll { it.origin == origin }
        proposals.entries.firstOrNull { it.value.origin == origin }?.let { decide(ctx, it.key, false) }
    }

    private fun ruleIntent(ctx: Context, id: Int, run: Boolean): PendingIntent =
        PendingIntent.getBroadcast(
            ctx, 1000 + id * 2 + (if (run) 0 else 1),
            Intent(ctx, ActionReceiver::class.java).setAction(ACTION_RULE).putExtra("rule", id).putExtra("run", run),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    @Synchronized
    // watched: the user started it by hand (run now, slide to run it), so a delete in it asks them rather than ending the run.
    fun runOrQueue(ctx: Context, prompt: String, display: String, origin: String? = null, watched: Boolean = false): Boolean {
        if (running || SelfSetup.running) {
            if (queue.size >= MAX_QUEUE || queue.any { if (origin != null) it.origin == origin else it.display == display }) return false
            queue.addLast(Waiting(prompt, display, origin, watched, draftOnly = draftOnlyFor(ctx, origin, RunSource.RULE, Rules.behind(origin, display))))
            return true
        }
        run(ctx, prompt, display, interactive = false, origin = origin, watched = watched)?.let {
            post(ctx, ID_RESULT, CHANNEL_RUN, "Couldn't start your rule", it, ongoing = false, actions = emptyList())
            return false
        }
        return true
    }

    @Synchronized
    // draftOnly: carried from the run this one retries or from when it was queued; null to read it from the saved task now.
    // client: whose page the prompt quotes, so this run goes when that page is deleted.
    fun run(context: Context, prompt: String, display: String, interactive: Boolean, origin: String? = null, watched: Boolean = interactive, from: RunSource? = null, draftOnly: Boolean? = null, client: String? = null, locked: Boolean = false): String? {
        val ctx = context.applicationContext
        if (running) return "the agent is still working on the last task"
        // Mitten is tapping through its own setup; its end starts what waited.
        if (SelfSetup.running) return "Mitten is still setting itself up"
        if (!MittenService.running) return "${Wording.APP} is off in Accessibility settings"
        if (origin != null) queue.removeAll { it.origin == origin }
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
        this.watched = watched
        this.locked = locked
        readPrivate = false
        if (locked) {
            val l = cpu ?: ctx.getSystemService(android.os.PowerManager::class.java).newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "mitten:locked")
                .apply { setReferenceCounted(false) }.also { cpu = it }
            l.acquire(LOCKED_MS)
        }
        aloud = readsAloud(ctx, origin)
        val alone = !interactive && !watched && (origin?.startsWith(Rules.ORIGIN) == true || origin?.startsWith(Scheduler.ORIGIN) == true)
        woken = (origin != null && wokeAt.remove(origin)?.let { SystemClock.elapsedRealtime() - it < WOKEN_MS } == true) || (alone && litByUs)
        if (interactive || watched) {
            litByUs = false
            drop(ctx, null)
            Speaker.stop(ctx)
        }
        userTask = interactive
        declined = false
        outcome = null
        callOkUntil = 0L
        confirmApp = null
        confirmCall = null
        callMatch = null
        passedTap = ""
        opener = null
        checkedTaps = emptyList()
        callTapAt = 0L
        callOn = false
        tappedAt = 0L
        seenCodes.clear()
        Gate.emergencyIn = emptySet()
        sent.clear()
        wrote.clear()
        sends = 0
        replyJudge = null
        sending = null
        // A rule's notifications sit in the prompt's fence, a retry's too, so the run has read them from the first step.
        sawThirdParty = prompt.contains("<notification")
        this.prompt = prompt
        this.origin = origin
        lastUnattended = unattended()
        app = ctx
        val now = System.currentTimeMillis()
        logId = "$id-$now"
        about.clear()
        pagesRead = false
        this.client = client
        val source = from ?: when {
            interactive -> RunSource.USER
            origin?.startsWith(Scheduler.ORIGIN) == true ->
                if (Schedules.load(ctx).firstOrNull { it.id == origin.removePrefix(Scheduler.ORIGIN) }?.once == true) RunSource.ONCE else RunSource.ROUTINE
            else -> RunSource.RULE
        }
        // Runs only queues the write, so this takes no lock the scheduler could be holding.
        this.source = source
        val said = if (source == RunSource.USER) null else Shared.said(prompt)
        shared = if (source == RunSource.USER) prompt != display && Shared.attached(prompt) else said != null
        if (shared) readThirdParty()
        val words = said ?: display
        userWords = words
        draftKept = false
        typedDraft = null
        // Only Try again says where it comes from, and it runs its task as it ran.
        val carries = { at: Long -> loop && source == RunSource.USER && from == null && !shared && SystemClock.elapsedRealtime() - at < DRAFT_MS }
        draft = lastDraft?.takeIf { carries(it.at) && !Gate.isPrivate(it.pkg) }
        draft?.let { Log.i("mitten", "carried a draft from the last task") }
        last = lastTask?.takeIf { draft == null && carries(it.at) }
        last?.let { Log.i("mitten", "carried the last task") }
        lastTask = null
        askedIn = null
        // Every send is checked against who the task names, so the judge starts with the run.
        recipientJudge = null
        savedWords = words
        taskWords = display
        if (source == RunSource.USER) judgeReply(ctx) else {
            val notes = if (origin?.startsWith(Rules.ORIGIN) == true) Shared.notes(prompt) else emptyList()
            if (notes.isNotEmpty()) savedWords = "$words (it runs on these notifications: ${notes.joinToString("; ") { Changes.quoted(it) }})"
            val judged = savedWords
            recipientJudge = java.util.concurrent.FutureTask<Sends.Reply?> { Sends.replyTo(ctx, judged, source) }.also { kotlin.concurrent.thread(name = "mitten-recipient-judge", isDaemon = true) { it.run() } }
        }
        approved = emptyList()
        picks = ""
        pickedOptions = emptyList()
        callNotes = emptyList()
        declinedCalls = emptySet()
        listed = emptyMap()
        listedNear = emptySet()
        heldSends = emptyList()
        rememberedNow = emptyList()
        recipientOk.clear()
        strangerChats.clear()
        nearChats.clear()
        checked = emptyList()
        checkedFor = ""
        refusedChange = null
        unlockedChange = null
        val rules = if (source == RunSource.RULE) Rules.behind(origin, display) else emptyList()
        // A carried answer still ORs with the stored flag; only a run with none counts a task that is gone as draft-only (a one-time
        // task is gone once it ran, so its Try again carries its answer instead).
        val stored = if (source == RunSource.USER || gone(ctx, origin, source, rules)) null else draftOnlyFor(ctx, origin, source, rules)
        this.draftOnly = draftOnly ?: draftOnlyFor(ctx, origin, source, rules) ?: false
        if (stored == true) this.draftOnly = true
        ruleWords = if (said != null) "" else rules.joinToString("\n") { r -> listOfNotNull(r.from.takeIf { it.isNotEmpty() }?.let { "sender: $it" }, r.cond.takeIf { it.isNotEmpty() }?.let { "condition: $it" }).joinToString(", ") }.trim()
        rules.filter { it.cancels.isNotEmpty() }.forEach { Rules.spend(ctx, it) }
        Runs.open(ctx, "$id-$now", display, source, origin?.takeIf { it.startsWith(Scheduler.ORIGIN) }?.removePrefix(Scheduler.ORIGIN), now)
        if (source == RunSource.RULE) Rules.firedBy(origin)?.let { Runs.step(ctx, "$id-$now", it) }
        last?.clients?.takeIf { it.isNotEmpty() }?.let { readPages(ctx, it.toList()) }
        client?.let { readPages(ctx, listOf(it)) }
        val session = java.util.UUID.randomUUID().toString()
        Analytics.runStarted(source, loop, session.takeIf { loop })
        MittenService.watchRun(true, lit = unattended() && !locked)
        MittenService.watchCalls()
        WorkingTab.poke()
        onChange?.invoke()
        runNotice(ctx)
        beatAt = SystemClock.uptimeMillis()
        // The Termux engine never beats, so it still ends WATCHDOG_MS after the start.
        val quiet = if (loop) LOOP_QUIET_MS else WATCHDOG_MS
        val watch = object : Runnable {
            override fun run() {
                if (!running || runId != id) return
                val left = quiet - (SystemClock.uptimeMillis() - beatAt)
                if (left > 0) {
                    main.postDelayed(this, left)
                    return
                }
                Analytics.reason("watchdog")
                AgentLoop.endingFor(id, "watchdog")
                done(ctx, "The agent stopped responding, so I ended the task.", id, failed = true)
            }
        }
        main.postDelayed(watch, quiet)
        // Silence while nothing shows yet feels broken, so a run slow to take its first step says it heard.
        if (interactive && watched && Features.SPEECH && Prefs.speakAnswers(ctx)) {
            val slow = { running && runId == id && steps.size == 1 && question.isEmpty() && !typing() }
            main.postDelayed({ if (slow()) Speaker.ack(ctx, Wording.ACK, slow) { next(ctx); Rules.ended(ctx, null) } }, ACK_MS)
        }
        Log.i("mitten", "run $id started by $started")
        // Started last, so its first phone command finds the run, its key and its log entry in place.
        if (loop) AgentLoop.start(ctx, prompt, id, key, session)
        return null
    }

    @Synchronized
    // say: the agent ended with `phone done --say`. It counts only in a task the user started, since a rule's run reads
    // other people's words; a rule or schedule speaks only if it was saved to.
    // glance: it ended with `phone done --glance`, or in one instant step.
    // seen: the screen already shows the user how it ended (an answer pointed at, their own last tap), so no sheet covers it.
    // tooOld: the proxy turned this version away, so only the newest one helps, and a one-time task is kept for it.
    fun done(ctx: Context, said: String, id: Int?, failed: Boolean = false, say: Boolean = false, glance: Boolean = false, seen: Boolean = false, tooOld: Boolean = false) {
        if (!running || id != runId) return
        // One that failed on the locked phone, such as with no connection while it slept, tries again once it is unlocked.
        if (locked && failed && !stopped && !tooOld) return needsUnlock(ctx, runId, said = said)
        // Replies stay in Activity and show as notifications, so a code read this run never comes back in one.
        val kept = heldSends.takeIf { it.isNotEmpty() }?.let { "\n" + Wording.heldBack(it) }.orEmpty()
        heldSends = emptyList()
        val noted = rememberedNow.joinToString("") { "\n$it" }
        val keptAloud = rememberedNow.takeIf { it.isNotEmpty() }?.let { Wording.rememberedAloud(it.size, forgotForRoom) }
        rememberedNow = emptyList()
        forgotForRoom = false
        val held = if (draftKept && sends == 0) "\n" + Wording.DRAFT_KEPT else ""
        val text = Memory.maskSeen(said, HashMap(seenCodes)) + held + kept + noted
        lastDraft = when {
            // Any other answer shown since the draft's question ends it: "send it" after a rule's "reply to Amara ready" isn't about it.
            source != RunSource.USER || !inApp -> null
            stopped -> null
            // A failed run keeps no half-made draft.
            failed -> null
            else -> typedDraft?.takeIf { !AgentLoop.saysSent(text) }?.let {
                val forWho = it.forWho ?: askedFor()
                Draft(it.text, it.pkg, it.chat, it.who, forWho = forWho, leans = forWho == null && unsure("${it.pkg}\u0000${it.chat}"))
            }
        }
        val onShared = fromShared()
        typedDraft = null
        draft = null
        last = null
        // It could read the phone app, which is off limits again now.
        val urgent = Gate.emergencyIn.isNotEmpty()
        Gate.emergencyIn = emptySet()
        val alone = unattended() && !watched
        val answered = !stopped && alone
        val asked = Features.SPEECH && (aloud || (watched && (Prefs.speakAnswers(ctx) || (say && interactive))))
        resultOk = !stopped && !failed && !text.startsWith("Timed out")
        // Saved tasks keep "Didn't finish" as the outcome's name; people read "Couldn't do it".
        val title = if (stopped) "Stopped" else if (resultOk) "Done" else "Didn't finish"
        // Handed back by Mitten at a pay, PIN or password step, or by the agent's own "Your turn: …".
        val turn = (handOver ?: if (resultOk && YOUR_TURN.containsMatchIn(text)) MittenService.turnApp().orEmpty() else null)?.takeIf { resultOk }
        handOver = null
        handedBack = turn
        lastTask = if (source != RunSource.USER || !inApp || lastDraft != null || urgent) null else Last(
            userWords, RunLog.plain(text), if (stopped) "the user stopped it" else if (turn != null) "it left a step to the user" else if (resultOk) "done" else "not done",
            about.toSet(), AgentLoop.untraced(), sawThirdParty, onShared, sent.mapNotNull(Gate::repeatKey).toSet(),
        )
        val lit = ctx.getSystemService(android.os.PowerManager::class.java).isInteractive
        val hold = turn != null || MittenService.answering()
        holdUntil = if (hold && lit) SystemClock.elapsedRealtime() + HOLD_MS else 0L
        val until = holdUntil
        if (hold) holdCtx = ctx.applicationContext
        if (hold) main.postDelayed({ if (holdUntil == until) release(ctx) }, HOLD_MS)
        // Only the model can say a result is plain to see. Code only takes that back: when something is left to read, when what was done
        // can't be undone, so the user needs its receipt, or when nobody would see the words. An answer up beside what it is about is one already.
        val there = seen && MittenService.answering()
        val plain = (there || glance && said.length <= MAX_GLANCE) && resultOk && !say && watched && source == RunSource.USER && text == said &&
            lastDraft == null && memos.isEmpty() && proposals.isEmpty() && sends == 0 && approved.isEmpty() && !callOn && tappedAt == 0L && WorkingTab.seen()
        end = if (turn != null) End.TURN else if (plain) End.GLANCE else End.ANSWER
        Log.i("mitten", "run $runId ends as ${end.name.lowercase()}" + if (glance && !plain) ", though the model called it a glance" else "")
        // The sheet shows the words itself when the user is writing their next task in it. Otherwise it goes before the run reads as over,
        // or a redraw already on its way would show them there first.
        val clear = end == End.GLANCE && !AskActivity.writing()
        if (clear) AskActivity.leave()
        running = false
        val heading = if (turn != null) TURN else if (title == "Didn't finish") "Couldn't do it" else title
        val retry = !stopped && !resultOk
        val outcome = if (stopped) RunOutcome.STOPPED else if (resultOk) RunOutcome.DONE else RunOutcome.DIDNT_FINISH
        this.outcome = outcome
        Analytics.runEnded(outcome, declined)
        AgentLoop.ended(id, outcome, handedBack = turn != null)
        val again = Retry(prompt, task, origin, interactive, source, draftOnly.takeIf { source != RunSource.USER }, client, tooOld)
        logId?.let { if (retry) retries[it] = again }
        stopped = false
        pending?.slot?.offer("the task has ended")
        turnWait?.slot?.offer("the task has ended")
        turnWait = null
        this.turn = null
        // A question can outlive its asker (a rebind of the service ends the wait), and must never outlive the run.
        settle(ctx, null)
        result = RunLog.plain(text).ifBlank { "(no answer)" }
        logId?.let { Runs.close(ctx, it, outcome, result) }
        step = ""
        if (clear && !there) WorkingTab.glance(logId, result)
        onChange?.invoke()
        manager(ctx).cancel(ID_RUN)
        manager(ctx).cancel(ID_ASK)
        manager(ctx).cancel(ID_TURN)
        // An agent that ends its own run early must not keep acting after the stop button is gone.
        kill(ctx, id)
        // Right after a call tap the call may still be starting: the answer waits to see, and shows only if it doesn't go live.
        val pending = !callOn && tappedAt > 0 && SystemClock.elapsedRealtime() - tappedAt < LIVE_WAIT_MS
        val quiet = if (outcome == RunOutcome.STOPPED) "stopped" else if (callOn) "a call it placed is on" else if (pending) "a call it placed may be starting" else if (end == End.GLANCE && !there) "a glance"
            else Speaker.quiet(ctx, asked, alone, unheard())
        // Asked to hear it, so read in full: a rule or schedule saved to read aloud, or the user's own `phone done --say`.
        val whole = aloud || (say && interactive)
        Log.i("mitten", "answer of run $runId (${source.name.lowercase()}): " + (quiet?.let { "not spoken, $it" } ?: if (whole) "spoken, all of it" else "spoken"))
        // The sheet rises with the answer; a chime tells someone who can't read it how the task ended.
        val chime = if (watched && outcome != RunOutcome.STOPPED && !callOn && !pending) Chimes.play(ctx, if (resultOk) Chimes.Chime.DONE else Chimes.Chime.FAILED) else 0L
        val keep = quiet == Speaker.WOKE && aloud
        val nid = if (answered) answerId(runId) else ID_RESULT
        val hush = if (quiet == null) listOf(HUSH to hushIntent(ctx))
            else if (keep) listOf(DONT_READ to broadcast(ctx, ACTION_DONT_READ, null, 80_000 + nid % 1000, ask = nid)) else emptyList()
        val back = turn?.let { reopen(ctx, it) }
        // Nobody watched a one-time task, routine or rule run, so its answer comes to them: the sheet rises if they're using the phone, otherwise a heads-up.
        // Each answer has its own notification, which opens its run, so one that follows can't hide it.
        // The answer before a glance is gone from the sheet, so its notification would open on the wrong one. An answer pointed at
        // keeps its own, since it leaves with its target. Someone who tapped a pointer away knows it is over, unless something had been sent.
        if (end == End.GLANCE && !there || seen && outcome == RunOutcome.STOPPED && sends == 0) manager(ctx).cancel(ID_RESULT)
        else if (answered) answer(ctx, runId, heading, if (retry) again else null, listOfNotNull(back) + hush, back?.second)
        else post(
            ctx, ID_RESULT, CHANNEL_RUN, heading, result, ongoing = false,
            actions = retryAction(ctx, if (retry) again else null, ID_RESULT) + listOfNotNull(back ?: if (repliable && outcome != RunOutcome.STOPPED) reply(ctx) else null) + hush, tap = back?.second, autoCancel = true,
            clients = about.toSet(),
        )
        if (keep) origin?.let { o ->
            val now = SystemClock.elapsedRealtime()
            heldAloud.removeIf { now - it.at >= UNREAD_MS || it.nid == nid }
            heldAloud += Kept(o, result, now, nid)
            Log.i("mitten", "answer of run $runId kept to read at the next unlock")
        }
        locked = false
        if (quiet == null) Speaker.say(ctx, result, whole, lead = chime, after = keptAloud) {
            unhush(ctx)
            next(ctx)
            Rules.ended(ctx, null)
            letSleep()
        }
        val from = origin
        // Posted, never called under this lock: the scheduler takes its own lock and then this one.
        // A saved task keeps its last answer apart from the activity log, where a deleted page couldn't take it along.
        val last = if (pagesRead) "" else result
        main.post { Scheduler.finished(ctx, from, if (turn != null) TURN else title, last, keep = tooOld) }
        main.post { Rules.ended(ctx, from) }
        origin = null
        MittenService.watchRun(false)
        interactive = false
        if (watched) {
            watched = false
            // An open sheet shows the answer itself and keeps what the user is typing.
            val run = runId
            val rise = {
                if (!AskActivity.open()) ctx.startActivity(
                    Intent(ctx, AskActivity::class.java).putExtra(AskActivity.EXTRA_RESULT, true).putExtra(AskActivity.EXTRA_ENDED, true)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
            when {
                end == End.GLANCE -> {}
                callOn -> Log.i("mitten", "answer of run $run: no sheet, a call it placed is on")
                // A call already on when this run began, such as one an earlier run placed.
                inCall(ctx) -> Log.i("mitten", "answer of run $run: no sheet, a call is on")
                pending -> main.postDelayed({
                    if (callOn) Log.i("mitten", "answer of run $run: no sheet, a call it placed went live")
                    else if (!running) {
                        Log.i("mitten", "answer of run $run: the call it tapped for didn't go live; the sheet rises")
                        rise()
                    }
                }, LIVE_WAIT_MS - (SystemClock.elapsedRealtime() - tappedAt))
                // Left with a step of their own, the user may be typing it; the answer waits in its notification.
                turn != null && MittenService.keyboardShown() -> Log.i("mitten", "answer of run $run: no sheet, a keyboard is open at the step left for the user")
                seen && turn == null && !failed -> Log.i("mitten", "answer of run $run: no sheet, the screen shows it")
                else -> {
                    Log.i("mitten", "answer of run $run: the sheet rises")
                    rise()
                }
            }
        }
        next(ctx)
        if (quiet != null) letSleep()
    }

    // Posted, so a task queued behind this run starts first, and keeps the phone awake if it runs locked too.
    private fun letSleep() {
        main.post { if (!locked) cpu?.takeIf { it.isHeld }?.release() }
    }

    // The run came to a command (path) it can't do on the locked phone, or failed there. It leaves nothing behind, and its task starts afresh after the unlock.
    @Synchronized
    fun needsUnlock(ctx: Context, run: Int, path: String? = null, said: String = "") {
        if (!running || !locked || run != runId) return
        // Without a why the words are the model's, which may quote a message.
        val failed = if (path == null && AgentLoop.why(run) != null) Memory.maskSeen(said, HashMap(seenCodes)) else null
        if (path != null) {
            Analytics.reason("needs_unlock")
            AgentLoop.endingFor(run, "needs_unlock")
        }
        Log.i("mitten", "run $run " + (if (path != null) "needs the phone unlocked: $path" else "failed on the locked phone (${AgentLoop.why(run) ?: "it gave up"}); it tries again after the unlock"))
        running = false
        locked = false
        outcome = RunOutcome.STOPPED
        result = ""
        Analytics.runEnded(RunOutcome.DIDNT_FINISH, declined)
        AgentLoop.ended(run, RunOutcome.DIDNT_FINISH, handedBack = false)
        kill(ctx, run)
        logId?.let { Runs.drop(ctx, it) }
        manager(ctx).cancel(ID_RUN)
        MittenService.watchRun(false)
        onChange?.invoke()
        val from = origin
        origin = null
        main.post { Scheduler.needsUnlock(ctx, from, failed) }
        main.post { Rules.ended(ctx, from) }
        next(ctx)
        letSleep()
    }

    // A step only the user may do: the run ends on it with what's left for them, its screen stays open, and the answer reopens pkg.
    @Synchronized
    fun handBack(ctx: Context, text: String, run: Int, pkg: String?) {
        if (!running || run != runId) return
        handOver = pkg.orEmpty()
        Analytics.reason("hand_back")
        done(ctx, text, runId)
    }

    // After a hand-back nothing waiting takes the screen over while the user may still be at their step: until they go home,
    // turn the screen off (they left the step; what waits then goes to the scheduler's unlock wait), or HOLD_MS. Paying moves through other apps (a chooser, the UPI app, a card's bank page), so leaving the app doesn't count.
    // Ends as an answer read out does, with next and Rules.ended.
    @Volatile
    private var holdUntil = 0L

    private var holdCtx: Context? = null

    // The release timer counts uptime and stalls in deep sleep, so an expired hold is also released the first time it is checked.
    fun held(): Boolean {
        val on = SystemClock.elapsedRealtime() < holdUntil
        if (!on && holdUntil != 0L) holdCtx?.let { release(it) }
        return on
    }

    // On unlock: ends a hold that ran out while the phone slept. dismissed: someone got past a lock screen to unlock it.
    fun unlocked(ctx: Context, dismissed: Boolean) {
        held()
        if (dismissed) present(ctx)
    }

    // Whether the rule or schedule behind origin is saved to read its answer aloud. A one-time task is gone once it has run,
    // so only the user deleting it counts.
    private fun readsAloud(ctx: Context, origin: String?): Boolean = Features.SPEECH && when {
        origin == null -> false
        origin.startsWith(Rules.ORIGIN) -> Rules.aloud(origin)
        origin.startsWith(Scheduler.ORIGIN) -> origin.removePrefix(Scheduler.ORIGIN).let { id ->
            Schedules.load(ctx).firstOrNull { it.id == id }?.say ?: ("schedule:$id" !in Prefs.deleted(ctx))
        }
        else -> false
    }

    private var presentCtx: Context? = null
    private val readKept = Runnable { presentCtx?.let { readKept(it) } }

    // Someone unlocked the phone or tapped something in it. A screen turning on proves nothing: a notification, an alarm or
    // Mitten's own wake lights it with nobody there.
    fun present(ctx: Context) {
        if (heldAloud.isEmpty()) return
        presentCtx = ctx.applicationContext
        main.removeCallbacks(readKept)
        main.postDelayed(readKept, PRESENT_MS)
    }

    // Reads what a read-aloud rule or routine kept while the phone slept, if it still reads aloud and speech is allowed now.
    @Synchronized
    private fun readKept(ctx: Context) {
        if (heldAloud.isEmpty() || running) return
        // With no lock screen Android also reports an unlock as the screen goes off.
        if (!ctx.getSystemService(android.os.PowerManager::class.java).isInteractive || ctx.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked) return
        val now = SystemClock.elapsedRealtime()
        val text = heldAloud.filter { now - it.at < UNREAD_MS && readsAloud(ctx, it.origin) }.joinToString("\n") { it.text }
        drop(ctx, null)
        val why = if (text.isEmpty()) "too old, or its rule changed" else Speaker.muted(ctx)
        if (why != null) {
            Log.i("mitten", "answer kept for the unlock not read, $why")
            return
        }
        Log.i("mitten", "reading the answer kept for the unlock")
        val chime = Chimes.play(ctx, Chimes.Chime.DONE)
        Speaker.say(ctx, text, whole = true, lead = chime) {
            next(ctx)
            Rules.ended(ctx, null)
        }
    }

    // The user opened or cleared a kept answer's notification (nid), tapped its button, or hushed or stopped Mitten: it is never read.
    @Synchronized
    fun forget(ctx: Context, nid: Int?) {
        if (heldAloud.none { nid == null || it.nid == nid }) return
        drop(ctx, nid)
        Log.i("mitten", "answer kept for the unlock dropped")
    }

    private fun drop(ctx: Context, nid: Int?) {
        val gone = heldAloud.filter { nid == null || it.nid == nid }
        heldAloud.removeAll(gone.toSet())
        gone.forEach { strip(ctx, DONT_READ, it.nid) }
    }

    fun wentHome(ctx: Context) {
        if (held()) release(ctx)
    }

    fun release(ctx: Context) {
        if (holdUntil == 0L) return
        holdUntil = 0L
        val app = ctx.applicationContext
        main.post {
            next(app)
            Rules.ended(app, null)
        }
    }

    // A launcher intent brings the app's task back as it was left, on the screen handed back.
    fun reopen(ctx: Context, pkg: String): Pair<String, PendingIntent>? {
        val i = pkg.takeIf { it.isNotEmpty() }?.let { ctx.packageManager.getLaunchIntentForPackage(it) } ?: return null
        return "Open ${Skills.label(ctx, pkg)}" to
            PendingIntent.getActivity(ctx, REOPEN_CODE, i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    // Ends the current run (or run, when given) as couldn't, from a check outside the agent's loop.
    @Synchronized
    fun endUnwatched(ctx: Context, text: String, run: Int?) {
        if (!running || run != null && run != runId) return
        Analytics.reason("needs_yes")
        AgentLoop.endingFor(runId, "needs_yes")
        done(ctx, text, runId, failed = true)
    }

    // Opens the sheet, which runs the same task again with its own origin and trust; the extras never leave this app.
    // A nonce only this notification holds starts one run, so it can't be replayed; the sheet ignores it right after the
    // agent's own input, and keeps the button working when it can't start.
    private fun retryAction(ctx: Context, r: Retry?, nid: Int): List<Pair<String, PendingIntent>> =
        if (r == null) emptyList()
        else listOf(r.label.replaceFirstChar(Char::uppercase) to PendingIntent.getActivity(ctx, 70_000 + nid, AskActivity.retry(ctx, r, nid), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT))

    private fun reply(ctx: Context) = "Reply" to PendingIntent.getActivity(
        ctx, REPLY_CODE, AskActivity.open(ctx, AskActivity.OPEN_TYPE).putExtra(AskActivity.EXTRA_RESULT, true), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun answerId(id: Int) = ID_ANSWER_BASE + id % 1000

    private fun answer(ctx: Context, id: Int, title: String, r: Retry?, hush: List<Pair<String, PendingIntent>>, open: PendingIntent? = null) {
        val nid = answerId(id)
        val actions = retryAction(ctx, r, nid) + hush
        val tap = open ?: logId?.let {
            PendingIntent.getActivity(ctx, nid, MittenActivity.openRun(ctx, it), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val text = result
        val clients = about.toSet()
        // A run about to start, or another rule's question, would take the sheet over; an open sheet shows the answer itself
        // and keeps what the user is typing.
        val why = when {
            queue.isNotEmpty() || Rules.waiting > 0 || proposals.isNotEmpty() -> "heads-up: another run is about to start"
            AskActivity.open() -> "in the open sheet"
            else -> busy(ctx)
        }
        Log.i("mitten", "answer of run $id: " + (why ?: "sheet rises"))
        post(ctx, nid, if (why == null || why == "in the open sheet") CHANNEL_RUN else CHANNEL_ANSWER, title, text, ongoing = false, actions = actions, tap = tap, autoCancel = true, clients = clients)
        answerIds.remove(nid)
        answerIds.addLast(nid)
        while (answerIds.size > MAX_ANSWERS) manager(ctx).cancel(answerIds.removeFirst())
        lastAnswer = nid
        if (why != null) return
        val at = SystemClock.elapsedRealtime()
        runCatching {
            ctx.startActivity(
                Intent(ctx, AskActivity::class.java).putExtra(AskActivity.EXTRA_RESULT, true).putExtra(AskActivity.EXTRA_ROSE, true)
                    .putExtra(AskActivity.EXTRA_ENDED, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
        // Some phones refuse a start from the background without a word; then the answer comes as a heads-up after all.
        main.postDelayed({
            if (AskActivity.resumedAt < at) {
                Log.i("mitten", "answer of run $id: the sheet didn't open, heads-up instead")
                // Speech that ended meanwhile took its Stop with it, and an answer no longer kept its "Don't read it aloud".
                val now = actions.filter { (it.first != HUSH || Speaker.speaking) && (it.first != DONT_READ || heldAloud.any { k -> k.nid == nid }) }
                post(ctx, nid, CHANNEL_ANSWER, title, text, ongoing = false, actions = now, tap = tap, autoCancel = true, clients = clients)
            }
        }, RISE_CHECK_MS)
    }

    private const val HUSH = "Stop"
    private const val DONT_READ = "Don't read it aloud"

    private fun hushIntent(ctx: Context) = broadcast(ctx, ACTION_HUSH, null, 3)

    // Speech is over, so an answer's notification loses its Stop button; one the user already cleared stays gone.
    fun unhush(ctx: Context) = strip(ctx, HUSH)

    // Takes the button labelled label off the answers' notifications, or only off nid's.
    private fun strip(ctx: Context, label: String, nid: Int? = null) {
        // A copy with its actions field set: a Builder keeps the old actions when given none.
        fun drop(n: Notification) = n.clone().apply {
            actions = n.actions.orEmpty().filter { it.title?.toString() != label }.toTypedArray().takeIf { it.isNotEmpty() }
            flags = flags or Notification.FLAG_ONLY_ALERT_ONCE
        }
        for (sbn in manager(ctx).activeNotifications) {
            val n = sbn.notification
            if (sbn.id != ID_RESULT && sbn.id !in ID_ANSWER_BASE until ID_ANSWER_BASE + 1000 || nid != null && sbn.id != nid) continue
            if (n.actions.orEmpty().none { it.title?.toString() == label }) continue
            manager(ctx).notify(sbn.tag, sbn.id, drop(n).apply { publicVersion = n.publicVersion?.let(::drop) })
        }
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

    private fun inCall(ctx: Context) = ctx.getSystemService(android.media.AudioManager::class.java).mode != android.media.AudioManager.MODE_NORMAL || NotifReader.inCall()

    // Why the sheet must not come up now, or null when the phone is unlocked, on, not in a call and not being typed in.
    private fun busy(ctx: Context): String? {
        val pm = ctx.getSystemService(android.os.PowerManager::class.java)
        val km = ctx.getSystemService(android.app.KeyguardManager::class.java)
        val mode = ctx.getSystemService(android.media.AudioManager::class.java).mode
        return when {
            !pm.isInteractive -> "heads-up: the screen is off"
            km.isKeyguardLocked -> "heads-up: the phone is locked"
            inCall(ctx) -> "heads-up: a call (audio mode $mode)"
            MittenService.keyboardShown() -> KEYBOARD_BUSY
            else -> null
        }
    }

    @Synchronized
    fun stop(ctx: Context, said: String? = null, seen: Boolean = false) {
        if (!running || stopped) return
        // A stop that lands just after a send must not read as if it stopped it.
        val gone = if (sends == 1) "1 message had already been sent" else "$sends messages had already been sent"
        val text = said ?: when {
            sending != null && sends > 0 -> "Not sent. You stopped it in time, but $gone before it."
            sending != null -> "Not sent. You stopped it in time."
            sends > 0 -> "Stopped, but $gone. I won't do anything more."
            else -> "Stopped. I won't do anything more."
        }
        // One tap on the tab only leaves what was being shown, so what waits still runs.
        if (!seen) {
            val dropped = queue.map { it.origin }
            main.post { dropped.forEach { Scheduler.finished(ctx, it, "Missed", "Skipped because you stopped the task before it.") } }
            main.post { Rules.stopped(ctx) }
            queue.clear()
        }
        stopped = true
        stoppedAt = SystemClock.elapsedRealtime()
        pending?.slot?.offer("stopped by the user")
        val app = ctx.applicationContext
        val id = runId
        // Waiting for the agent's next phone command could take a whole model turn; ending the run kills it now.
        done(app, text, id, seen = seen)
        forget(app, null)
        // The first kill misses an agent whose pid file is not written yet; repeating it is harmless.
        KILL_RETRIES_MS.forEach { main.postDelayed({ kill(app, id) }, it) }
    }

    fun reset(ctx: Context) {
        // The service can rebind mid-run (a uiautomator dump, or some phones on their own), which must not end the run.
        if (running) return
        // A run that outlived a restart of this app has no stop button any more.
        kill(ctx)
        manager(ctx).cancel(ID_RUN)
        manager(ctx).cancel(ID_ASK)
        manager(ctx).cancel(ID_TURN)
    }

    // Whether the current or last run is the in-app loop rather than pi in Termux.
    @Volatile
    var inApp = false
        private set

    private fun kill(ctx: Context, id: Int? = null) {
        AgentLoop.cancel(id)
        // A release build never runs pi in Termux, so it must not stop the runs of a debug build beside it.
        if (id != null && inApp || ctx.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE == 0) return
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

    // kind names the question for analytics only: ask, call, delete, link, send, intent, save, change or rule.
    // heading is the notification's title: a question that isn't asking for an OK says what it is.
    // When the user last answered a question of a run's, so a long run doesn't ask whether to go on right after they did.
    @Volatile
    var answeredAt = 0L

    fun ask(ctx: Context, asked: String, timeoutSeconds: Long, run: Int, choices: List<Pair<String, String>> = emptyList(), title: String? = null, kind: String = "ask", approves: Boolean = false, heading: String = "Mitten needs your OK", refuses: Boolean = true): String = synchronized(askLock) {
        val question = mask(asked)
        var log: String? = null
        val p = synchronized(this) {
            if (halted()) return "stopped by the user"
            if (!running || runId != run) return "the task has ended"
            log = logId
            Pending(askIds.incrementAndGet()).also {
                pending = it
                waiting = true
                this.question = question
                // A pick's options are the agent's words, so they are masked as its question is.
                this.choices = if (kind == "pick") choices.map { it.first to mask(it.second) } else choices
                this.title = title
                picking = kind == "pick"
                money = !picking && (Gate.orderQuestion(question) || Gate.payMethod(question))
                askedAt = System.currentTimeMillis()
            }
        }
        onChange?.invoke()
        show(ctx)
        val pick = kind == "pick"
        // A pick lists its options, so the shade says what the choice is before the sheet opens.
        post(
            ctx, ID_ASK, CHANNEL_ASK, heading, if (pick) question + this.choices.withIndex().joinToString("") { "\n${it.index + 1}. ${it.value.second}" } else question, ongoing = true,
            actions = listOf(
                "Look" to look(ctx),
                (if (pick) "None of these" else if (choices.isEmpty()) "No" else "Cancel") to broadcast(ctx, ACTION_ANSWER, "denied", 2, p.id),
            ),
        )
        val waitFrom = SystemClock.elapsedRealtime()
        val answer = try {
            p.slot.poll(timeoutSeconds, TimeUnit.SECONDS) ?: "no answer within $timeoutSeconds seconds"
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            "the question was cancelled"
        } finally {
            settle(ctx, p)
        }
        Analytics.approval(kind, answer, SystemClock.elapsedRealtime() - waitFrom)
        // A choice (add, update, resume) is an answer, not a no; only a no or no answer is.
        val no = answer == "denied" || answer.startsWith("no answer")
        if (no && refuses && synchronized(this) { running && runId == run }) declined = true
        if (answer != "the question was cancelled" && !answer.startsWith("no answer")) answeredAt = SystemClock.elapsedRealtime()
        val said = when (answer) {
            "approved" -> "you said yes"
            "denied" -> if (pick) "you picked none of these" else if (choices.isEmpty()) "you said no" else "you said cancel"
            else -> choices.firstOrNull { it.first == answer }?.let { if (pick) "you picked ${mask(it.second)}" else "you said ${it.second}" } ?: answer
        }
        val q = question.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && it != "Allow?" }.joinToString(" · ")
        // A run that ended while this waited may already have started the next one, which must not get this answer.
        if (synchronized(this) { running && runId == run }) {
            if (answer == "approved" && approves) approved = approved + q
            log?.let { Runs.step(ctx, it, "asked you: ${q.take(160)} · $said", asked = true) }
            note(said, log = false)
        }
        answer
    }

    fun answer(ctx: Context, a: String) {
        if (a != "denied" && tooSoon()) return
        val p = pending
        if (p != null) p.slot.offer(a) else if (waiting) {
            // Nothing waits for this answer any more, so the question only needs to go away.
            settle(ctx, null)
            onChange?.invoke()
        }
    }

    // Holds the run while the user does a step only they may do, with the screen left as it is. Returns CONTINUE once they
    // tap Continue, or why it ended: stopped, the run ended, or no answer within timeoutSeconds. pointed: a highlight shows the
    // step in place, so until the first reminder nothing else pops up over it, and any of TURN_DONE can come instead of CONTINUE.
    // done: the step shows by itself, so the run goes on without Continue.
    fun yourTurn(ctx: Context, raw: String, timeoutSeconds: Long, run: Int, pointed: Boolean = false, done: (() -> Boolean)? = null): String {
        val step = Memory.maskSeen(raw, HashMap(seenCodes))
        val log: String?
        val p = synchronized(this) {
            if (halted()) return "stopped by the user"
            if (!running || runId != run) return "the task has ended"
            log = logId
            Pending(askIds.incrementAndGet()).also {
                turnWait = it
                turn = step
            }
        }
        // The step is in the app under the sheet, so the sheet makes way and Continue waits in the notification and the sheet.
        // When the notification can't pop up (notifications off, Do Not Disturb), the sheet stays up instead, as for a question.
        val alerts = alerts(ctx)
        if (alerts || pointed) sheet?.close?.invoke() else show(ctx)
        onChange?.invoke()
        // One time for the whole hand-off, so a reminder updates its notification rather than reading as a new one.
        val posted = System.currentTimeMillis()
        postTurn(ctx, step, p, posted, done != null, quiet = pointed)
        log?.let { Runs.step(ctx, it, "your turn: ${step.take(160)}", asked = true) }
        note("waiting for you", log = false)
        lastTurnSaid = 0L
        sayTurn(ctx, pointed || done != null)
        val from = SystemClock.elapsedRealtime()
        val until = from + timeoutSeconds * 1000
        remindAt = from + TURN_REMIND_MS
        // A keyboard the agent left open isn't the user typing.
        val keysAtStart = MittenService.keyboardShown()
        var answer: String? = null
        try {
            while (answer == null) {
                val now = SystemClock.elapsedRealtime()
                val left = until - now
                answer = when {
                    halted() -> "stopped by the user"
                    !running || runId != run -> "the task has ended"
                    left <= 0 -> "no answer within $timeoutSeconds seconds"
                    done?.invoke() == true -> CONTINUE
                    else -> p.slot.poll(minOf(left, 1000L), TimeUnit.MILLISECONDS)
                }
                // A heads-up is gone in seconds and the prompt is said once, so someone slow, or who can't read, is shown and told
                // again where Continue is; never while they type, which is likely their step.
                if (answer == null && now >= remindAt && busy(ctx).let { it == null || keysAtStart && it == KEYBOARD_BUSY }) {
                    remindAt = now + TURN_REMIND_MS
                    if (alerts) postTurn(ctx, step, p, posted, done != null) else show(ctx)
                    sayTurn(ctx, done != null)
                }
                // The wait is the agent's, not a hang, so the watchdog leaves it alone.
                beat()
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            answer = "the task has ended"
        } finally {
            synchronized(this) {
                if (turnWait === p) {
                    turnWait = null
                    turn = null
                }
            }
            manager(ctx).cancel(ID_TURN)
            onChange?.invoke()
        }
        val a = answer ?: "the task has ended"
        Analytics.approval("turn", a, SystemClock.elapsedRealtime() - from)
        // Their own step is done or given up, so what was still being said about it would only talk over what comes next.
        val did = a in TURN_DONE
        if (did || a.startsWith("stopped")) Speaker.stop(ctx)
        if (did && synchronized(this) { running && runId == run }) {
            answeredAt = SystemClock.elapsedRealtime()
            if (done?.invoke() != true) log?.let { Runs.step(ctx, it, when (a) { CONTINUE -> "you tapped continue"; TYPED -> "you typed"; else -> "you tapped" }, asked = true) }
            note("carrying on", log = false)
        }
        return a
    }

    @Volatile
    private var remindAt = 0L

    // They touched the screen and the run can't tell whether the step is done, so Continue is shown and said now.
    fun remindNow() {
        lastTurnSaid = 0L
        remindAt = 0L
    }

    // Whether a notification on the question channel can pop up now.
    private fun alerts(ctx: Context): Boolean {
        val m = manager(ctx)
        return m.areNotificationsEnabled() && (m.getNotificationChannel(CHANNEL_ASK)?.importance ?: NotificationManager.IMPORTANCE_HIGH) >= NotificationManager.IMPORTANCE_HIGH &&
            m.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL
    }

    private fun postTurn(ctx: Context, step: String, p: Pending, posted: Long, alone: Boolean, quiet: Boolean = false) {
        val shown = step.replaceFirstChar { it.uppercase() } + if (alone) "." else ". Then tap Continue."
        val cont = Notification.Action.Builder(null, "Continue", broadcast(ctx, ACTION_TURN, CONTINUE, ID_TURN, p.id))
            .apply { if (android.os.Build.VERSION.SDK_INT >= 31) setAuthenticationRequired(true) }.build()
        val stop = Notification.Action.Builder(null, "Stop", broadcast(ctx, ACTION_STOP, null, 0)).build()
        val public = Notification.Builder(ctx, CHANNEL_ASK).setSmallIcon(R.drawable.ic_pebble_small).setColor(Look.accent)
            .setContentTitle(TURN).setContentText("Unlock to see more").setWhen(posted).addAction(cont).addAction(stop).build()
        val n = Notification.Builder(ctx, CHANNEL_ASK).setSmallIcon(R.drawable.ic_pebble_small).setColor(Look.accent)
            .setContentTitle(TURN).setContentText(shown).setStyle(Notification.BigTextStyle().bigText(shown))
            .setVisibility(Notification.VISIBILITY_PRIVATE).setPublicVersion(public).setOngoing(true).setWhen(posted)
            .setContentIntent(PendingIntent.getActivity(ctx, ID_TURN, Intent(ctx, AskActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .addAction(cont).addAction(stop)
            // Android has no "silent" flag for one notification; a group child that leaves alerting to a summary is the way.
            .apply { if (quiet) setGroup("turn").setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY) }.build()
        manager(ctx).notify(ID_TURN, n)
    }

    @Volatile
    private var lastTurnSaid = 0L

    // Someone who can't read hears the step; spoken only where the run's answer would be, and not twice in a row when the sheet
    // that opens for it says it too.
    fun sayTurn(ctx: Context, pointed: Boolean = false) {
        val step = turn ?: return
        val now = SystemClock.elapsedRealtime()
        if (now - lastTurnSaid < TURN_SAID_MS) return
        val voiced = Features.SPEECH && (aloud || (watched && Prefs.speakAnswers(ctx)))
        Speaker.quiet(ctx, voiced, alone(), unheard())?.let {
            Log.i("mitten", "your turn not said aloud, $it")
            return
        }
        lastTurnSaid = now
        Log.i("mitten", "your turn said aloud")
        Speaker.say(ctx, "your turn. $step." + if (pointed) "" else " then tap continue.")
    }

    // A line said beside a question Android asks, when answers are spoken.
    fun sayAside(ctx: Context, line: String) {
        val voiced = Features.SPEECH && (aloud || (watched && Prefs.speakAnswers(ctx)))
        if (Speaker.quiet(ctx, voiced, alone(), unheard()) != null) return
        Speaker.say(ctx, line)
    }

    // From the sheet's Continue and the notification's; only a tap well clear of the agent's own input counts. A step a highlight
    // heard counts at once: the agent touches nothing while it waits.
    fun carryOn(how: String = CONTINUE) {
        if (how == CONTINUE && tooSoon()) return
        turnWait?.slot?.offer(how)
    }

    // Never clears a newer asker's question; with none pending it still clears a leftover one.
    private fun settle(ctx: Context, p: Pending?) = synchronized(this) {
        if (p != null && pending != null && pending !== p) return@synchronized
        pending = null
        waiting = false
        choices = emptyList()
        title = null
        picking = false
        manager(ctx).cancel(ID_ASK)
    }

    // The checks at the steps after a pick (a send, a call, a change) read it among the questions the user answered.
    fun picked(run: Int, question: String, option: String) = synchronized(this) {
        if (!running || runId != run) return@synchronized
        val line = "Mitten asked ${Changes.quoted(mask(question))} and the user picked ${Changes.quoted(mask(option))}"
        picks += "\n$line"
        pickedOptions = pickedOptions + option
        approved = approved + line
    }

    fun mask(text: String) = Memory.maskSeen(text, HashMap(seenCodes))

    // Why a question isn't read aloud, or null to read it: the answer's rules, for this run's own audience.
    fun questionQuiet(ctx: Context) = Speaker.quiet(ctx, asked = true, alone = alone(), woken = unheard())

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
            m.createNotificationChannel(NotificationChannel(CHANNEL_WORKING, "Task in progress", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null)
                enableVibration(false)
            })
            channels = true
        }
        return m
    }

    // shown is what a lock screen that hides sensitive content may show instead: the title, unless it quotes the task.
    fun notifyUser(ctx: Context, id: Int, title: String, text: String, actions: List<Pair<String, PendingIntent>>, shown: String = title, tap: PendingIntent? = null, client: String? = null) =
        post(ctx, id, CHANNEL_ASK, title, text, ongoing = false, actions = actions, shown = shown, tap = tap, clients = setOfNotNull(client))

    // How a shared chat went: a tap opens the client's page, or the people list when there is none. The lock screen leaves the client's name out.
    fun pageNotice(ctx: Context, client: String?, title: String, text: String) {
        val nid = ID_PAGE_BASE + (client?.let { 1 + (it.hashCode() and 63) } ?: 0)
        post(ctx, nid, CHANNEL_RUN, title, text, ongoing = false, actions = emptyList(), tap = pageTap(ctx, nid, OpenActivity.intent(ctx, client)), shown = if (client == null) title else "A client's page is ready", clients = setOfNotNull(client))
    }

    // False while the user has notifications off, so the version is told once they are on.
    fun versionNotice(ctx: Context, title: String, why: String = ""): Boolean {
        if (!manager(ctx).areNotificationsEnabled()) return false
        post(ctx, ID_VERSION, CHANNEL_RUN, title, why + "Tap to open the download page.", ongoing = false, actions = emptyList(), tap = pageTap(ctx, ID_VERSION, NewVersion.page()))
        return true
    }

    fun pageTap(ctx: Context, nid: Int, page: Intent): PendingIntent =
        PendingIntent.getActivity(ctx, nid, page, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    // Held by CallService while it works. In the working group, so it never pops up over what the user is doing.
    fun workNotice(ctx: Context, title: String): Notification {
        manager(ctx)
        return Notification.Builder(ctx, CHANNEL_WORKING)
            .setSmallIcon(R.drawable.ic_pebble_small)
            .setColor(Look.accent)
            .setContentTitle(title)
            .setContentText("I'll tell you when it's done.")
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setGroup(GROUP_WORKING).setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY)
            // Android otherwise holds this back for its first 10 seconds.
            .apply { if (android.os.Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE) }
            .build()
    }

    // With nothing to say, an older note still in the shade goes too. The lock screen leaves the names out.
    fun pendingNotice(ctx: Context, note: Pair<String, String>?, quiet: Boolean = false) {
        val (title, text) = note ?: return cancel(ctx, ID_PENDING)
        post(ctx, ID_PENDING, CHANNEL_RUN, title, text, ongoing = false, actions = emptyList(), tap = pageTap(ctx, ID_PENDING, OpenActivity.intent(ctx)), shown = "Here's what's pending", quiet = quiet)
    }

    // Their page was deleted: what names them leaves the shade. note: the morning's, without them.
    fun dropClient(ctx: Context, client: String, note: Pair<String, String>?) {
        synchronized(this) {
            if (client in about && !running) {
                result = ""
                lastDraft = null
                forgetLast()
            }
        }
        val there = manager(ctx).activeNotifications
        there.filter { it.notification.extras.getStringArray(EXTRA_CLIENTS)?.contains(client) == true }.forEach { n ->
            cancel(ctx, n.id)
            heldAloud.removeIf { it.nid == n.id }
        }
        val old = there.firstOrNull { it.id == ID_PENDING }?.notification?.extras ?: return
        if (listOf(Notification.EXTRA_TITLE, Notification.EXTRA_TEXT).map { old.getCharSequence(it)?.toString() } != listOf(note?.first, note?.second)) pendingNotice(ctx, note, quiet = true)
    }

    fun cancel(ctx: Context, id: Int) = manager(ctx).cancel(id)

    // A call nobody watched the run ask for, waiting for the user's press. The number rides in the button's own one-shot intent,
    // so an offer outlives a restart of this app; one offer per number, the newest replacing the last.
    private val callOfferIds = AtomicInteger((SystemClock.uptimeMillis() / 1000 % 100).toInt())

    // In another app (app: package to label), the press opens the person's chat there, or the app, and the user's own tap calls.
    // number: a phone number, or for an app offer the callee's key, such as a Telegram @username; link: that app's chat link, if any.
    fun offerCall(ctx: Context, number: String, title: String, text: String, app: Pair<String, String>? = null, link: String? = null): Boolean {
        val m = manager(ctx)
        if (!m.areNotificationsEnabled() || m.getNotificationChannel(CHANNEL_ASK)?.importance == NotificationManager.IMPORTANCE_NONE) return false
        val key = callKey(ctx, number) + (app?.let { "@${it.first}" } ?: "")
        val active = m.activeNotifications.filter { it.id in ID_CALL_OFFER_BASE until ID_CALL_OFFER_BASE + 100 }
        // Ids rotate rather than take the first free one: a snoozed offer isn't active, and a new one posted under its id stays snoozed.
        val id = active.firstOrNull { it.notification.extras.getString(EXTRA_CALL) == key }?.id
            ?: generateSequence { ID_CALL_OFFER_BASE + callOfferIds.getAndIncrement().mod(100) }.take(100).firstOrNull { i -> active.none { it.id == i } } ?: ID_CALL_OFFER_BASE
        val direct = ctx.checkSelfPermission(android.Manifest.permission.CALL_PHONE) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val press = Intent(ctx, CallNowActivity::class.java).putExtra(CallNowActivity.EXTRA_ID, id)
            .apply {
                if (app == null) setData(android.net.Uri.fromParts("tel", number, null))
                else putExtra(CallNowActivity.EXTRA_APP, app.first).also { i -> link?.let { i.setData(android.net.Uri.parse(it)) } }
            }
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // An app offer's press only opens a chat, so it stays pressable after the agent's own tap is ignored; a dialler offer's press calls, so it fires once.
        val once = if (app == null) PendingIntent.FLAG_ONE_SHOT else 0
        val pi = PendingIntent.getActivity(ctx, id, press, PendingIntent.FLAG_IMMUTABLE or once or PendingIntent.FLAG_CANCEL_CURRENT)
        // Without the call permission the button opens the dialler with the number, and the user's own tap there places it.
        val label = when {
            app != null -> "Open ${app.second}"
            direct && !Contacts.emergency(ctx, number) -> "Call now"
            else -> "Open dialler"
        }
        val action = Notification.Action.Builder(null, label, pi).apply { if (android.os.Build.VERSION.SDK_INT >= 31) setAuthenticationRequired(true) }.build()
        // An app offer's body opens the chat through the same press, so the user's call there counts as expected.
        val body = if (app != null) Intent(press) else Intent(Intent.ACTION_DIAL, android.net.Uri.fromParts("tel", number, null))
        val public = Notification.Builder(ctx, CHANNEL_ASK).setSmallIcon(R.drawable.ic_pebble_small).setColor(Look.accent)
            .setContentTitle("A call is waiting for you").setContentText("Unlock to see more").build()
        val n = Notification.Builder(ctx, CHANNEL_ASK).setSmallIcon(R.drawable.ic_pebble_small).setColor(Look.accent)
            .setContentTitle(title).setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
            .setVisibility(Notification.VISIBILITY_PRIVATE).setPublicVersion(public).setAutoCancel(true).addAction(action)
            // Only the button places the call; tapping the offer itself opens the dialler with the number, or the chat.
            .setContentIntent(PendingIntent.getActivity(ctx, id + 100, body, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .addExtras(android.os.Bundle().apply { putString(EXTRA_CALL, key) })
            // Its own group, so Android doesn't fold it under Mitten's answers where its button is out of sight.
            .setGroup("call-$id").build()
        m.notify(id, n)
        Log.i("mitten", "offered a call in a notification")
        return true
    }

    // A press the agent's own input may have made, or one Android won't place, still leaves the user the dialler with the number.
    fun callNow(ctx: Context, number: String) {
        val tel = android.net.Uri.fromParts("tel", number, null)
        val direct = ctx.checkSelfPermission(android.Manifest.permission.CALL_PHONE) == android.content.pm.PackageManager.PERMISSION_GRANTED
        // Android places an emergency call only from its dialler, so that press opens it with the number for the user's own tap.
        // The press places the call itself and opens no tap approval, which a run going on now could use for another call.
        if (direct && !Contacts.emergency(ctx, number) && !tooSoon()) {
            expectCall()
            if (runCatching { ctx.getSystemService(android.telecom.TelecomManager::class.java).placeCall(tel, null) }.isSuccess) {
                Log.i("mitten", "placed the call the user pressed")
                return
            }
        }
        Log.i("mitten", "opened the dialler for a call offer")
        runCatching { ctx.startActivity(Intent(Intent.ACTION_DIAL, tel).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    // The person's chat in that app where its link opens there, else the app itself.
    fun chatIntent(ctx: Context, pkg: String, link: String?): Intent? {
        val view = link?.let {
            Intent(Intent.ACTION_VIEW, android.net.Uri.parse(it)).setPackage(pkg)
        }?.takeIf { ctx.packageManager.queryIntentActivities(it, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY).isNotEmpty() }
        return (view ?: ctx.packageManager.getLaunchIntentForPackage(pkg))?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    // A press for a call in another app only opens the chat: the call goes from the user's own tap there.
    fun openChat(ctx: Context, pkg: String, link: String?) {
        val i = chatIntent(ctx, pkg, link)
        if (i == null) {
            Log.i("mitten", "couldn't open $pkg for a call offer")
            return
        }
        Log.i("mitten", "opened $pkg for a call offer${if (i.data != null) " at the chat" else ""}")
        // The user's call there may start while a run goes on, which must not take it for one of its own and hang it up.
        expectCall()
        runCatching { ctx.startActivity(i) }
    }

    private val heldIds = AtomicInteger()

    // Sends a task nobody watched couldn't confirm, held back this run; the run's result names them, so its answer can't say they went.
    @Volatile
    private var heldSends: List<String> = emptyList()

    // Only a notice: the words may be someone else's, so nothing here sends them. Its tap opens the sheet with a task to send
    // them filled in, for the user to read and start themselves; with no words or no name to fill in, it opens the app (open).
    fun holdSend(ctx: Context, app: String, chat: String, who: String, text: String, open: String? = null) {
        heldSends = heldSends + chat
        val nid = ID_HELD_BASE + heldIds.incrementAndGet() % 100
        // Shown to the user and typed into their task as plain words; JSON escaping would put backslashes in both.
        val t = "\u201c$text\u201d"
        val to = if (open != null) chatIntent(ctx, open, null) ?: AskActivity.look(ctx) else AskActivity.open(ctx, AskActivity.OPEN_FILL, "send $t to \u201c$chat\u201d in $app")
        val tap = PendingIntent.getActivity(ctx, 70_000 + nid, to, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val why = if (who.isEmpty()) "I couldn't confirm that's who this task means" else "I couldn't confirm that's who you meant by \u201c$who\u201d"
        post(ctx, nid, CHANNEL_ANSWER, "Didn't send to $chat", "$why.\n${if (text.isEmpty()) "" else "$t\n"}For: $taskWords\nTap to send it yourself.", ongoing = false, actions = emptyList(), tap = tap, autoCancel = true,
            shown = "A message wasn't sent")
        Log.i("mitten", "held a send in a notification")
    }

    fun hangUpIntent(ctx: Context): PendingIntent = broadcast(ctx, ACTION_HANG_UP, null, 60_000)

    // On the Oppo a default-importance "Mitten is on it" sat under every app's high one, collapsed, with Stop hidden: on a high channel, and
    // posted again whenever another app's notification arrives, it stays first in the shade, where Android shows it open.
    private fun runNotice(ctx: Context) =
        post(ctx, ID_RUN, CHANNEL_WORKING, "Mitten is on it", task, ongoing = true, actions = listOf("Stop" to broadcast(ctx, ACTION_STOP, null, 0)))

    @Volatile
    private var noticeAt = 0L

    fun othersNotified(ctx: Context) {
        val now = SystemClock.uptimeMillis()
        if (!running || now - noticeAt < NOTICE_GAP_MS) return
        noticeAt = now
        runNotice(ctx)
    }

    private fun post(
        ctx: Context, id: Int, channel: String, title: String, text: String,
        ongoing: Boolean, actions: List<Pair<String, PendingIntent>>, onSwipe: PendingIntent? = null, quiet: Boolean = false,
        tap: PendingIntent? = null, shown: String = title, autoCancel: Boolean = false, clients: Set<String> = emptySet(),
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
            .setAutoCancel(!ongoing && (actions.isEmpty() || autoCancel))
            .setOnlyAlertOnce(id == ID_RUN || quiet)
            .apply { if (id == ID_RUN) setGroup(GROUP_WORKING).setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY).setWhen(System.currentTimeMillis()).setShowWhen(false) }
            .setContentIntent(
                tap ?: PendingIntent.getActivity(
                    ctx, id, Intent(ctx, AskActivity::class.java).putExtra(AskActivity.EXTRA_RESULT, id == ID_RESULT),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
        onSwipe?.let { b.setDeleteIntent(it) }
        if (clients.isNotEmpty()) b.addExtras(android.os.Bundle().apply { putStringArray(EXTRA_CLIENTS, clients.toTypedArray()) })
        for ((label, pi) in actions) b.addAction(Notification.Action.Builder(null, label, pi).build())
        manager(ctx).notify(id, b.build())
    }

    class ActionReceiver : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                ACTION_STOP -> stop(ctx)
                ACTION_HUSH -> {
                    Speaker.stop(ctx)
                    forget(ctx, null)
                }
                ACTION_DONT_READ -> forget(ctx, intent.getIntExtra("ask", -1))
                // A tap on an older hand-off's notification carries that hand-off's id and is ignored.
                // Before Android 12 the notification's Continue works on the lock screen, where the run can't go on.
                ACTION_TURN -> if (turnWait?.id == intent.getIntExtra("ask", -1) && !ctx.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked) carryOn()
                ACTION_HANG_UP -> MittenService.hangUpCall(ctx)
                // Notifications can only say no; yes takes the slide in the sheet.
                ACTION_RULE -> decide(ctx, intent.getIntExtra("rule", -1), false)
                ACTION_MEMORY -> keepMemory(ctx, intent.getIntExtra("memo", -1), false)
                // A tap on an older question's notification carries that question's id and is ignored.
                ACTION_ANSWER -> {
                    val a = intent.getStringExtra("answer") ?: "denied"
                    if (a != "denied") return
                    pending?.takeIf { it.id == intent.getIntExtra("ask", -1) }?.slot?.offer(a)
                }
            }
        }
    }
}
