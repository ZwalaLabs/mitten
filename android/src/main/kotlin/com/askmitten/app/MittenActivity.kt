package com.askmitten.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout
import java.lang.ref.WeakReference
import java.util.UUID

abstract class Screen(val app: MittenActivity) {
    abstract val view: View
    open fun refresh() {}
    open fun inset(top: Int, bottom: Int) {}
    // Whether the status bar sits on something light, so its icons should be dark.
    open val lightTop: Boolean get() = !Look.dark
}

class MittenActivity : Activity() {
    enum class Page(val texts: Texts = Texts.SMALL) { HOME(Texts.MAIN), MENU, SAVED_TASKS, SAVED_TASK, SKILLS, SKILL, SETTINGS, ENGINE, PRIVACY, PRIVATE_APPS, ACTIVITY, RUN, MEMORY, SETUP(Texts.MAIN), PEOPLE(Texts.MAIN), CLIENT(Texts.MAIN), CALL(Texts.MAIN) }

    class Entry(val page: Page, val arg: Any? = null)

    private val stack = ArrayList<Entry>()
    private lateinit var host: FrameLayout
    lateinit var root: FrameLayout
        private set
    private var current: Screen? = null
    var texts = Texts.MAIN
        private set
    // Named apart from View.top/bottom: inside a view's apply block those would silently win, and Home got the root's
    // bottom edge (the screen height) as its inset after the sheet's keyboard made Android dispatch insets again.
    var barTop = 0
        private set
    var barBottom = 0
        private set
    private var keyboard = 0

    private val changed: () -> Unit = { runOnUiThread { current?.refresh() } }
    private val leave: () -> Unit = { runOnUiThread { moveTaskToBack(true) } }
    private var sheet: Agent.Sheet? = null

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        Look.override(base)?.let(::applyOverrideConfiguration)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Look.use(this)
        super.onCreate(savedInstanceState)
        Runs.warm(this)
        // A force stop drops the alarm, and with screen access off nothing else sets it again.
        Scheduler.fire(this)
        // Before screen access can be turned on from anywhere else: without this mark, an install that has it counts as set up long ago.
        Setup.begin(this)
        edgeToEdge()
        host = FrameLayout(this)
        root = FrameLayout(this).apply {
            setBackgroundColor(Look.paper)
            addView(host)
            setOnApplyWindowInsetsListener { _, insets ->
                bars(insets)
                current?.let { it.inset(barTop, below(it)) }
                insets
            }
        }
        setContentView(root)
        stack.add(Entry(Page.HOME))
        val kept = savedInstanceState?.let(::restore).orEmpty()
        // A recreate restores what was open, even just Home; only a fresh start honours the intent's page.
        if (savedInstanceState != null) {
            stack.addAll(kept)
        } else {
            val asked = trusted(intent)?.takeIf { it.page != Page.HOME }
            // Once screen access is on, each fresh start opens on setup until it is finished, at the step left off. Before that, home offers it.
            if (asked != null) stack.add(asked) else if (Setup.unfinished(this) && Setup.screenOn(this)) stack.add(Entry(Page.SETUP))
        }
        show(0)
    }

    // A theme change recreates the activity; keep the pages that can be rebuilt from a name and a string, so changing `look` stays on Settings.
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val kept = stack.drop(1).takeWhile { it.arg == null || it.arg is String }
        outState.putStringArrayList(STATE_PAGES, ArrayList(kept.map { it.page.name }))
        outState.putStringArrayList(STATE_ARGS, ArrayList(kept.map { (it.arg as String?).orEmpty() }))
    }

    private fun restore(b: Bundle): List<Entry> {
        val pages = b.getStringArrayList(STATE_PAGES).orEmpty()
        val args = b.getStringArrayList(STATE_ARGS).orEmpty()
        return pages.mapIndexedNotNull { i, p ->
            val page = runCatching { Page.valueOf(p) }.getOrNull() ?: return@mapIndexedNotNull null
            Entry(page, args.getOrNull(i)?.ifEmpty { null })
        }.takeWhile { it.page != Page.HOME && (it.page != Page.RUN && it.page != Page.SKILL && it.page != Page.CLIENT && it.page != Page.CALL || it.arg != null) }
    }

    // Status bar icons follow what sits under them: the sky on Home, paper elsewhere. The navigation bar always sits on paper.
    @Suppress("DEPRECATION")
    fun bars(screen: Screen) {
        val lightTop = screen.lightTop
        val lightBottom = !Look.dark
        if (Build.VERSION.SDK_INT >= 30) {
            val c = window.insetsController ?: return
            val status = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
            val nav = android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            c.setSystemBarsAppearance((if (lightTop) status else 0) or (if (lightBottom) nav else 0), status or nav)
            return
        }
        var f = window.decorView.systemUiVisibility
        f = if (lightTop) f or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR else f and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
        if (Build.VERSION.SDK_INT >= 27) f = if (lightBottom) f or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else f and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
        window.decorView.systemUiVisibility = f
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        val entry = trusted(intent) ?: return
        stack.clear()
        stack.add(Entry(Page.HOME))
        if (entry.page != Page.HOME) stack.add(entry)
        show(0)
    }

    override fun onStart() {
        super.onStart()
        shown = WeakReference(this)
        Analytics.checks(this)
        NewVersion.check(this)
    }

    override fun onResume() {
        super.onResume()
        if (Look.stale(this)) return recreate()
        // Insets that changed while another window was on top are only sent again on request.
        root.requestApplyInsets()
        Agent.onChange = changed
        SelfSetup.onChange = changed
        // The guard refuses the agent on these pages; stepping aside first saves it a wasted turn on a run started from here.
        // Opened mid-run to press stop, Mitten gets the sheet's grace before the agent's next tap sends it away.
        sheet = Agent.Sheet(userOpened = Agent.running, close = leave).also { Agent.sheet = it }
        current?.refresh()
        (current as? HomeScreen)?.covered(false)
    }

    override fun onPause() {
        super.onPause()
        if (Agent.onChange === changed) Agent.onChange = null
        if (SelfSetup.onChange === changed) SelfSetup.onChange = null
        if (Agent.sheet === sheet) Agent.sheet = null
    }

    override fun onStop() {
        super.onStop()
        // Self setup has Android's pages open on top of setup; that isn't leaving it.
        if (current is SetupScreen && !isChangingConfigurations && !SelfSetup.running) Analytics.Funnel.left("background")
        if (shown?.get() === this) shown = null
        if (!isChangingConfigurations) SelfSetup.stopped()
    }

    // under: the page back leads to, when the way here skips it.
    fun push(page: Page, arg: Any? = null, under: Page? = null) {
        if (stack.last().let { it.page == page && it.arg == arg }) return
        under?.let { stack.add(Entry(it)) }
        stack.add(Entry(page, arg))
        show(1)
    }

    fun back() {
        val o = overlay
        when {
            o != null -> o.dismiss()
            stack.size <= 1 -> moveTaskToBack(true)
            else -> {
                if (current is SetupScreen) Analytics.Funnel.left("back")
                stack.removeAt(stack.lastIndex)
                show(-1)
            }
        }
    }

    // Android's prompt when it will still show one; otherwise (it answers "no" without showing anything) App info, the only
    // place left to allow it. Watched rather than guessed: a dismissed prompt, an expired one-time grant or an auto-revoke
    // all look like a refusal from the outside but still prompt.
    fun ask(permission: String, otherwise: () -> Unit = { Checks.openAppInfo(this) }) {
        if (checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) return current?.refresh() ?: Unit
        request(permission, otherwise)
    }

    // Something took the screen since the last request: the prompt, or Android's prompt screen passing through on its way
    // to answering by itself.
    @Volatile
    var promptUp = false
        private set
    @Volatile
    private var lostAt = 0L
    @Volatile
    private var awayMs = 0L
    private var unshown: (() -> Unit)? = null
    private var requesting = false
    private var doubled = false
    // The last answer was a "no" without a rationale; a second one in a row means Android has stopped asking.
    private var refused: String? = null

    fun request(permission: String, otherwise: (() -> Unit)? = null) {
        doubled = false
        requesting = true
        requestPermissions(arrayOf(permission), REQ_PERMISSION)
        requesting = false
        // A prompt is already up: Android answered this request at once, empty, and the prompt keeps its own state.
        if (doubled) return
        promptUp = false
        lostAt = 0L
        awayMs = 0L
        unshown = otherwise
    }

    // Android's prompt screen takes focus even when it answers without showing anything, but only for a moment; a prompt
    // the user answered held it far longer.
    fun promptShown() = maxOf(awayMs, if (lostAt > 0) SystemClock.elapsedRealtime() - lostAt else 0L) >= SHOWN_MS

    fun unfocused() = lostAt > 0

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) {
            promptUp = true
            lostAt = SystemClock.elapsedRealtime()
        } else if (lostAt > 0) {
            awayMs = maxOf(awayMs, SystemClock.elapsedRealtime() - lostAt)
            lostAt = 0L
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (requestCode != REQ_PERMISSION) return
        if (requesting) {
            doubled = true
            return
        }
        val otherwise = unshown
        unshown = null
        // Empty when the prompt was closed without an answer, as when another screen opened over it.
        val denied = grantResults.isNotEmpty() && grantResults.all { it != PackageManager.PERMISSION_GRANTED }
        val permission = permissions.firstOrNull()
        val again = denied && permission != null && refused == permission && !shouldShowRequestPermissionRationale(permission)
        refused = permission?.takeIf { denied && !shouldShowRequestPermissionRationale(it) }
        if (denied && (!promptShown() || again)) otherwise?.invoke()
        SelfSetup.answered()
        if (permissions.firstOrNull() == Agent.RUN_PERMISSION) Engine.probe(this)
        current?.refresh()
    }

    var overlay: Dismissable? = null

    // While the confirm sheet is up, TalkBack sees only the sheet, as a sighted user sees only it above the scrim.
    fun shade(on: Boolean) {
        host.importantForAccessibility = if (on) View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    }
    var greeted = false
    val confirm by lazy { Confirm(this).also { root.addView(it.view) } }

    interface Dismissable {
        fun dismiss()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() = back()

    private fun build(e: Entry): Screen = when (e.page) {
        Page.HOME -> HomeScreen(this)
        Page.MENU -> MenuScreen(this)
        Page.SETTINGS -> SettingsScreen(this)
        Page.ENGINE -> EngineScreen(this)
        Page.PRIVACY -> PrivacyScreen(this)
        Page.PRIVATE_APPS -> PrivateAppsScreen(this)
        Page.SAVED_TASKS -> SavedTasksScreen(this)
        Page.SAVED_TASK -> SavedTaskScreen(this, e.arg as SavedTaskRef)
        Page.SKILLS -> SkillsScreen(this)
        Page.SKILL -> SkillScreen(this, e.arg as String)
        Page.ACTIVITY -> ActivityScreen(this)
        Page.MEMORY -> MemoryScreen(this)
        Page.RUN -> RunScreen(this, e.arg as String)
        Page.SETUP -> SetupScreen(this)
        Page.PEOPLE -> PeopleScreen(this)
        Page.CLIENT -> ClientScreen(this, e.arg as String)
        Page.CALL -> CallScreen(this, e.arg as String)
    }

    private fun show(direction: Int) {
        val old = current?.view
        // Set before the page is built: PageScreen's action button is made before its constructor runs.
        texts = stack.last().page.texts
        val next = build(stack.last())
        current = next
        Analytics.screen(stack.last().page.name.lowercase())
        bars(next)
        next.inset(barTop, below(next))
        host.addView(next.view)
        next.refresh()
        // TalkBack must not wander into the page that is leaving while it fades.
        old?.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        if (old == null || direction == 0 || !animate()) {
            old?.let(host::removeView)
            return
        }
        val shift = dp(Motion.rise) * direction.toFloat()
        next.view.alpha = 0f
        next.view.translationX = shift
        next.view.animate().alpha(1f).translationX(0f).setDuration(Motion.slow).setInterpolator(Motion.ease())
        old.animate().alpha(0f).translationX(-shift / 2).setDuration(Motion.leave(Motion.slow)).setInterpolator(Motion.ease())
            .withEndAction { host.removeView(old) }
    }

    private fun animate() = android.animation.ValueAnimator.areAnimatorsEnabled()

    // Deprecated only for apps that target Android 15, which draws edge to edge by itself.
    @Suppress("DEPRECATION")
    private fun edgeToEdge() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            return
        }
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
    }

    // A system bar is never a third of the screen; anything bigger is a bad value, and would push Home's mic off screen.
    private fun sane(v: Int): Int {
        val h = root.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        return v.coerceIn(0, h / 3)
    }

    // Only pages hold text fields; Home keeps its mic above the nav bar even if another window's keyboard reaches it.
    private fun below(s: Screen) = if (s is PageScreen) maxOf(barBottom, keyboard) else barBottom

    private fun typing(v: Int): Int {
        val h = root.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        return v.coerceIn(0, h * 2 / 3)
    }

    private fun bars(insets: WindowInsets) {
        if (Build.VERSION.SDK_INT >= 30) {
            val i = insets.getInsets(WindowInsets.Type.systemBars())
            barTop = sane(i.top)
            barBottom = sane(i.bottom)
            keyboard = typing(insets.getInsets(WindowInsets.Type.ime()).bottom)
        } else {
            legacyBars(insets)
        }
    }

    @Suppress("DEPRECATION")
    private fun legacyBars(insets: WindowInsets) {
        barTop = sane(insets.systemWindowInsetTop)
        barBottom = sane(insets.stableInsetBottom)
        // adjustResize under the LAYOUT flags reports the keyboard in the window inset instead of shrinking the root.
        keyboard = typing(insets.systemWindowInsetBottom)
    }

    // Only our own code knows the key, so another app's intent can open Mitten but never choose its page.
    private fun trusted(i: Intent?): Entry? {
        if (i?.getStringExtra(EXTRA_KEY) != KEY) return null
        return runCatching { Page.valueOf(i.getStringExtra(EXTRA_PAGE).orEmpty()) }.getOrNull()
            ?.takeIf { it == Page.HOME || it == Page.MENU || it == Page.SAVED_TASKS || it == Page.SETTINGS || it == Page.ACTIVITY || it == Page.RUN || it == Page.SETUP || it == Page.PEOPLE || it == Page.CLIENT || it == Page.CALL }
            ?.let { p -> if (p == Page.RUN || p == Page.CLIENT || p == Page.CALL) i.getStringExtra(EXTRA_ID)?.let { Entry(p, it) } else Entry(p) }
    }

    companion object {
        val KEY: String = UUID.randomUUID().toString()
        private const val EXTRA_KEY = "key"
        private const val EXTRA_PAGE = "page"
        private const val EXTRA_ID = "id"
        private const val REQ_PERMISSION = 1
        private const val SHOWN_MS = 700L
        private const val STATE_PAGES = "pages"
        private const val STATE_ARGS = "args"

        @Volatile
        private var shown: WeakReference<MittenActivity>? = null

        fun open(ctx: Context, page: Page = Page.HOME): Intent = Intent(ctx, MittenActivity::class.java)
            .putExtra(EXTRA_KEY, KEY).putExtra(EXTRA_PAGE, page.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        fun openRun(ctx: Context, id: String): Intent = open(ctx, Page.RUN).putExtra(EXTRA_ID, id)

        // The people list when nobody's page fits.
        fun openClient(ctx: Context, id: String?): Intent = if (id == null) open(ctx, Page.PEOPLE) else open(ctx, Page.CLIENT).putExtra(EXTRA_ID, id)

        fun openCall(ctx: Context, id: String): Intent = open(ctx, Page.CALL).putExtra(EXTRA_ID, id)

        fun visible() = shown?.get() != null

        // Told by the sheet rather than read from window focus, which a ColorOS system window can hold while the sheet is up.
        fun covered() {
            shown?.get()?.let { a -> a.runOnUiThread { (a.current as? HomeScreen)?.covered(true) } }
        }

        fun uncovered() {
            shown?.get()?.let { a -> a.runOnUiThread { (a.current as? HomeScreen)?.covered(false) } }
        }

        // Closing the sheet would otherwise uncover these pages, which the guard refuses, and cost the agent a step to get past.
        fun away() {
            shown?.get()?.let { a -> a.runOnUiThread { a.moveTaskToBack(true) } }
        }
    }
}
