package com.askmitten.app

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Toast
import java.lang.ref.WeakReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

// Mitten turns on its own setup by tapping through Android's pages for it, as the screen-access step tells the user: it taps only in the page it opened.
object SelfSetup {
    // The microphone's prompt shows over Mitten itself, so it goes first; running in the background usually turns on exact
    // timing too, so that comes after it. The pages where the user taps go last, so leaving one opens no more pages over
    // where they went, and after notifications, as Android drops a toast from an app whose notifications are off.
    private val STEPS = listOf(Checks.Id.MIC, Checks.Id.NOTIFS, Checks.Id.BACKGROUND, Checks.Id.EXACT, Checks.Id.POWER, Checks.Id.READ_NOTIFS)

    // First-run setup leaves out notification access: only rules need it, and it costs the user two taps and a warning.
    val FIRST_RUN = STEPS - Checks.Id.READ_NOTIFS
    private const val TAG = "mitten-setup"
    private const val PAGE_MS = 5000L
    private const val TURNED_ON_MS = 3000L
    private const val SETTLE_MS = 600L
    // Settings can draw the page's header a moment after the page itself.
    private const val NAME_MS = 3000L
    // A slow phone took 2.3 s to draw the prompt; Android answers at once when it won't show one.
    private const val PROMPT_MS = 6000L
    // How long a step that needs the user's own tap stays open before setup moves on.
    private const val USER_MS = 45_000L
    // Backstop for a prompt left up; the run ends rather than open anything over it.
    private const val MIC_MS = 60_000L
    private const val AWAY_MS = 1500L
    // A window has no content for a moment while it opens; one still empty after this is hidden from Mitten.
    private const val HIDDEN_MS = 1500L

    @Volatile
    var running = false
        private set

    // The step waiting for the user's own tap, said on Mitten's page while it waits.
    @Volatile
    var waiting: Checks.Id? = null
        private set

    @Volatile
    var onChange: (() -> Unit)? = null

    @Volatile
    private var answered = false

    // The user left Mitten with the microphone prompt up; the run ends rather than work on without them.
    @Volatile
    private var gone = false

    // What the last run turned on and what it left; read once by the page it returned to.
    @Volatile
    var report: Pair<Int, Int>? = null

    // Android hides the microphone prompt and the notification-access switch from apps like Mitten (14+), so the user taps those.
    fun yours(id: Checks.Id) = id == Checks.Id.MIC || id == Checks.Id.READ_NOTIFS

    fun todo(ctx: Context) = STEPS.filter { Checks.one(ctx, it)?.state == Checks.State.OFF }

    fun available(ctx: Context) = MittenService.running && !Agent.running && todo(ctx).isNotEmpty()

    fun answered() {
        answered = true
    }

    fun stopped() {
        if (running && waiting == Checks.Id.MIC) gone = true
    }

    // only: the steps this run may turn on; null for every step still off.
    fun start(a: MittenActivity, back: MittenActivity.Page, only: Collection<Checks.Id>? = null) {
        val svc = MittenService.service() ?: return
        // Agent.run holds this lock while it starts a run, so the two never start together.
        synchronized(Agent) {
            if (running || !available(a)) return
            running = true
        }
        val app = a.applicationContext
        val act = WeakReference(a)
        thread(name = "mitten-self-setup") {
            val t0 = SystemClock.elapsedRealtime()
            gone = false
            var todo = emptyList<Checks.Id>()
            val on = mutableListOf<Checks.Id>()
            try {
                todo = todo(app).filter { only == null || it in only }
                for (id in todo) {
                    if (gone) break
                    val s = SystemClock.elapsedRealtime()
                    // Running in the background turns on exact timing too.
                    val ok = Checks.one(app, id)?.state == Checks.State.ON || runCatching { step(svc, act, id) }.onFailure { Log.w(TAG, "$id failed", it) }.getOrDefault(false)
                    waiting = null
                    Log.i(TAG, "$id ${if (ok) "on" else "left"} in ${SystemClock.elapsedRealtime() - s} ms")
                    if (ok) on += id
                }
            } finally {
                // Setup lists what is on and what is left itself; Settings says what changed.
                report = if (back == MittenActivity.Page.SETTINGS) on.size to (todo.size - on.size) else null
                running = false
                waiting = null
                Log.i(TAG, "done in ${SystemClock.elapsedRealtime() - t0} ms: on=$on left=${todo - on.toSet()}")
                if (gone) Log.i(TAG, "stopped: the user left the microphone prompt")
                else runCatching { app.startActivity(MittenActivity.open(app, back)) }
                Handler(Looper.getMainLooper()).post {
                    Agent.next(app)
                    Rules.ended(app, null)
                }
            }
        }
    }

    private fun step(svc: MittenService, act: WeakReference<MittenActivity>, id: Checks.Id): Boolean = when (id) {
        Checks.Id.MIC -> mic(svc, act)
        Checks.Id.POWER -> power(svc)
        Checks.Id.NOTIFS -> page(svc, id, Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, svc.packageName)) { _, root -> switchOn(svc, root) }
        Checks.Id.READ_NOTIFS -> readNotifs(svc)
        Checks.Id.BACKGROUND -> page(svc, id, background(svc)) { pkg, _ -> confirm(svc, pkg) }
        Checks.Id.EXACT -> Build.VERSION.SDK_INT >= 31 &&
            page(svc, id, Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${svc.packageName}"))) { _, root -> switchOn(svc, root) }
        else -> false
    }

    // Android won't let an app ask to be the assistant; the first non-switch row opens the picker on every version seen.
    private fun power(svc: MittenService): Boolean {
        val intent = Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)
        val pkg = intent.resolveActivity(svc.packageManager)?.packageName ?: return false
        val picker = promptPackage(svc) ?: return false.also { Log.i(TAG, "no permission controller") }
        fun root(p: String) = top(svc)?.root?.takeIf { it.packageName?.toString() == p }
        val before = svc.windows.map { it.id }.toSet()
        svc.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NO_HISTORY))
        waitFor(PAGE_MS) { top(svc)?.takeIf { it.id !in before && it.root?.packageName?.toString() == pkg } } ?: return false.also { Log.i(TAG, "assistant page didn't come up") }
        Thread.sleep(SETTLE_MS)
        val page = root(pkg) ?: return false
        val row = find(page) { n -> n.isClickable && n.isVisibleToUser && !n.isCheckable && find(n) { it.isCheckable } == null && find(n) { !it.text.isNullOrBlank() } != null }
            ?: return false.also { Log.i(TAG, "no assistant row") }
        if (!click(row)) return false
        val label = label(svc)
        var emptySince = 0L
        var hidden = false
        val mine = waitFor(PAGE_MS) {
            val now = SystemClock.elapsedRealtime()
            emptySince = if (top(svc)?.let { it.root == null } != true) 0L else if (emptySince == 0L) now else emptySince
            hidden = emptySince > 0L && now - emptySince > HIDDEN_MS
            if (hidden) page else root(picker)?.let { r -> all(r) { n -> n.isVisibleToUser && n.text?.toString()?.trim() == label }.singleOrNull() }
        } ?: return false.also { Log.i(TAG, "picker doesn't list Mitten once") }
        // Android (14 and 16 seen) gives accessibility services nothing of the picker, so the user taps there.
        if (hidden) return yourTurn(svc, Checks.Id.POWER, picker, "tap ${Wording.APP}, then “OK”.")
        if (root(picker) == null || !click(mine)) return false
        waitFor(2500) { root(picker)?.let { r -> find(r) { it.viewIdResourceName == "android:id/button1" && it.isEnabled && it.isVisibleToUser } } }?.let {
            Log.i(TAG, "confirming assistant")
            click(it)
        }
        return turnedOn(svc, Checks.Id.POWER)
    }

    private fun all(n: AccessibilityNodeInfo, test: (AccessibilityNodeInfo) -> Boolean): List<AccessibilityNodeInfo> {
        val out = mutableListOf<AccessibilityNodeInfo>()
        find(n) { if (test(it)) out += it; false }
        return out
    }

    @android.annotation.SuppressLint("BatteryLife")
    private fun background(ctx: Context) = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))

    private fun turnedOn(ctx: Context, id: Checks.Id, ms: Long = TURNED_ON_MS) = waitFor(ms) { Checks.one(ctx, id)?.state == Checks.State.ON } == true

    private fun readNotifs(svc: MittenService): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
            .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, ComponentName(svc, NotifReader::class.java).flattenToString())
        val pkg = open(svc, intent) ?: return false
        return yourTurn(svc, Checks.Id.READ_NOTIFS, pkg, "turn on the switch for ${Wording.APP}, then tap “Allow”.")
    }

    private fun yourTurn(svc: MittenService, id: Checks.Id, pkg: String, say: String): Boolean {
        waiting = id
        Log.i(TAG, "$id page up, waiting for the user")
        Handler(Looper.getMainLooper()).post { Toast.makeText(svc, say, Toast.LENGTH_LONG).show() }
        // Done once it's on, or once the user has left the page. Settings hands the page between its own windows as it
        // opens, so another app counts only once it stays on top.
        var awaySince = 0L
        waitFor(USER_MS) {
            val other = top(svc)?.root?.packageName?.toString()?.let { it != pkg } == true
            awaySince = if (!other) 0L else if (awaySince == 0L) SystemClock.elapsedRealtime() else awaySince
            Checks.one(svc, id)?.state == Checks.State.ON || awaySince > 0L && SystemClock.elapsedRealtime() - awaySince > AWAY_MS
        }
        return turnedOn(svc, id, 0)
    }

    // Opens Android's page for Mitten and returns the package it belongs to once that page is on top and names Mitten.
    private fun open(svc: MittenService, intent: Intent): String? {
        val pkg = intent.resolveActivity(svc.packageManager)?.packageName ?: return null
        val before = svc.windows.map { it.id }.toSet()
        // Clear task: the extra naming Mitten doesn't count when Android matches a task, so a Settings task left on another
        // app's page would otherwise come back as it was. No history: the next page, or Mitten coming back, closes it.
        svc.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NO_HISTORY))
        waitFor(PAGE_MS) { top(svc)?.takeIf { it.id !in before && it.root?.packageName?.toString() == pkg } } ?: return null.also { Log.i(TAG, "$pkg page didn't come up") }
        waitFor(NAME_MS) { mine(svc, pkg) } ?: return null.also { Log.i(TAG, "$pkg page on top doesn't name Mitten") }
        // Settings slides the page in and lays its rows out after the header; a tap before that misses.
        Thread.sleep(SETTLE_MS)
        return pkg
    }

    private fun page(svc: MittenService, id: Checks.Id, intent: Intent, act: (String, AccessibilityNodeInfo) -> Boolean): Boolean {
        val pkg = open(svc, intent) ?: return false
        // The window has its title before its rows, so a switch not found yet is looked for again.
        waitFor(NAME_MS) { mine(svc, pkg)?.let { act(pkg, it) } } ?: return false
        return turnedOn(svc, id)
    }

    // Settings' pages for one app head with the app's name on its own; Android's dialogs name it in their title or message.
    private fun names(svc: MittenService, root: AccessibilityNodeInfo): Boolean {
        val label = label(svc)
        val word = word(label)
        return find(root) { n ->
            val t = n.text?.toString()?.trim() ?: return@find false
            n.isVisibleToUser && (t == label || n.viewIdResourceName in DIALOG_TEXT && word.containsMatchIn(t))
        }?.also { Log.d(TAG, "names Mitten in ${it.viewIdResourceName ?: it.className}") } != null
    }

    private fun label(svc: MittenService) = svc.applicationInfo.loadLabel(svc.packageManager).toString()

    // The release label "Mitten" must not match the debug build's "Mitten Dev" on a page listing both.
    private fun word(label: String) = Regex("(^|\\W)${Regex.escape(label)}(?!\\s+Dev\\b)(\\W|$)")

    private val DIALOG_TEXT = setOf("android:id/message", "android:id/alertTitle")

    // Android stops Mitten seconds after the user goes Home; another app on top, or the screen off, says so at once.
    // With no known permission controller, the prompt itself would look like another app, so only the screen counts.
    private fun left(svc: MittenService, prompt: String?) = svc.getSystemService(PowerManager::class.java)?.isInteractive == false ||
        prompt != null && top(svc)?.root?.packageName?.toString()?.let { it != svc.packageName && it != prompt } == true

    private fun promptPackage(ctx: Context) =
        ctx.packageManager.resolveActivity(Intent("android.content.pm.action.REQUEST_PERMISSIONS"), 0)?.activityInfo?.packageName

    // The topmost app window, when it is the active one: what a tap lands on. ColorOS 7 can leave every window inactive
    // under a Settings page opened from the background; the topmost app window is then the one on screen.
    private fun top(svc: MittenService): AccessibilityWindowInfo? {
        val all = svc.windows
        return all.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.maxByOrNull { it.layer }?.takeIf { it.isActive || all.none { w -> w.isActive } }
    }

    // The page Mitten opened, fetched afresh: only while it is still the active window on top and names Mitten.
    // Android 16 reports the name in the page's own heading as not visible, but still titles the window with it.
    private fun mine(svc: MittenService, pkg: String): AccessibilityNodeInfo? = top(svc)?.let { w ->
        w.root?.takeIf { it.packageName?.toString() == pkg && pkg != svc.packageName && (w.title?.toString() == label(svc) || names(svc, it)) }
    }

    private fun find(n: AccessibilityNodeInfo, depth: Int = 0, test: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (depth > 40) return null
        if (test(n)) return n
        for (i in 0 until n.childCount) n.getChild(i)?.let { c -> find(c, depth + 1, test)?.let { return it } }
        return null
    }

    private fun click(n: AccessibilityNodeInfo): Boolean {
        var t: AccessibilityNodeInfo? = n
        while (t != null) {
            if (t.isClickable) return t.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            t = t.parent
        }
        return false
    }

    // Only a switch whose own row names Mitten ("All Mitten notifications"), or the page's only switch on a page headed
    // "Mitten". A page listing several apps' switches has neither, so the step is left to the user.
    private fun switchOn(svc: MittenService, root: AccessibilityNodeInfo): Boolean {
        val switches = mutableListOf<AccessibilityNodeInfo>()
        find(root) { n ->
            val cls = n.className?.toString().orEmpty()
            if (n.isCheckable && n.isVisibleToUser && (cls.contains("Switch") || cls.contains("Toggle"))) switches += n
            false
        }
        val word = word(label(svc))
        val sw = switches.firstOrNull { row(it)?.let { r -> find(r) { n -> listOfNotNull(n.text, n.contentDescription).any { t -> word.containsMatchIn(t) } } } != null }
            ?: switches.singleOrNull()
            ?: return false.also { Log.i(TAG, "${switches.size} switches, none of them Mitten's") }
        if (sw.isChecked || !sw.isEnabled) return false
        return click(sw)
    }

    // The switch's own row: up from the switch until a list or scrolling container, at most three levels.
    private fun row(sw: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var r = sw
        repeat(3) {
            val p = r.parent ?: return r
            if (p.collectionInfo != null || p.isScrollable) return r
            r = p
        }
        return r
    }

    // Android's "allow?" message from the same page, on top: only its positive button, by id.
    private fun confirm(svc: MittenService, pkg: String): Boolean {
        val ids = setOf("android:id/button1", "$pkg:id/allow_button")
        val yes = waitFor(PAGE_MS) {
            mine(svc, pkg)?.let { root -> find(root) { it.viewIdResourceName in ids && it.isEnabled && it.isVisibleToUser } }
        } ?: return false.also { Log.i(TAG, "no allow button on top") }
        Log.i(TAG, "confirming with ${yes.viewIdResourceName}")
        return click(yes)
    }

    // Android's prompt, over Mitten itself; the user answers it.
    private fun mic(svc: MittenService, act: WeakReference<MittenActivity>): Boolean {
        val a = act.get() ?: return false
        waiting = Checks.Id.MIC
        onChange?.invoke()
        answered = false
        val asked = CountDownLatch(1)
        a.runOnUiThread {
            a.request(Manifest.permission.RECORD_AUDIO)
            asked.countDown()
        }
        asked.await(2, TimeUnit.SECONDS)
        // Android answers at once, without a prompt, when it won't ask any more; then the item's button leads to App info.
        // Once the prompt is up, nothing opens over it until the user answers, however long they take.
        waitFor(PROMPT_MS) { answered || a.promptUp } ?: return false.also { Log.i(TAG, "no microphone prompt came up") }
        val prompt = promptPackage(svc)
        Log.i(TAG, "microphone prompt up ($prompt), waiting for the user")
        waitFor(MIC_MS) {
            if (left(svc, prompt)) gone = true
            answered || gone || !a.unfocused() || a.isDestroyed
        } ?: run { gone = true }
        if (gone) return false
        Log.i(TAG, "microphone prompt ${if (a.promptShown()) "answered" else "not shown"}")
        return turnedOn(svc, Checks.Id.MIC, 1000)
    }

    private fun <T> waitFor(ms: Long, get: () -> T?): T? {
        val end = SystemClock.elapsedRealtime() + ms
        while (true) {
            runCatching(get).getOrNull()?.takeIf { it != false }?.let { return it }
            if (SystemClock.elapsedRealtime() > end) return null
            Thread.sleep(200)
        }
    }
}
