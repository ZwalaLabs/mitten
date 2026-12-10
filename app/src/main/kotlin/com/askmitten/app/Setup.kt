package com.askmitten.app

import android.animation.ValueAnimator
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.app.KeyguardManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT

// First-run setup: only what this phone must allow, one step at a time. It remembers the step reached, so leaving and
// coming back resumes there. The engine is never a step: the built-in one needs nothing from the user.
object Setup {
    class Step(val id: Checks.Id, val optional: Boolean, val title: String, val line: String, val hint: String? = null, val skipWhenOn: Boolean = false, val notNow: Boolean = optional)

    // Play's disclosure for notification access, shown wherever setup offers to open Android's page; the consent screen covers the rest.
    const val READS_NOTIFS = "when a rule starts, or a task needs your notifications, i send their text to Mitten's server and the AI model. " +
        "a rule with a condition, like “if it's about rent”, first sends each notification that fits its app, person and words, for a yes or no. " +
        "we keep a masked text record of each task and each yes-or-no check for up to 90 days."

    val STEPS = listOfNotNull(
        Step(Checks.Id.SCREEN, false, "let me see and tap the screen.", "i read what's on screen and tap for you, so i can use your apps the way you do.",
            "open ${Wording.APP} in the list and turn it on. android will warn that i get full control: that's what lets me tap for you."),
        Step(Checks.Id.POWER, true, "open me with the power button.", "make me your assistant app, then hold the power button whenever you want to ask.",
            "tap the row for the assistant app, then pick ${Wording.APP}."),
        Step(Checks.Id.MIC, true, "let me hear you.", "turn on the microphone so you can talk to me instead of typing."),
        // Before Android 13 notifications are on unless turned off, so the step would only say "it's on."
        if (Build.VERSION.SDK_INT >= 33) Step(Checks.Id.NOTIFS, true, "let me send you notifications.", "then you see stop and my questions while i work, and hear from me when i'm done.") else null,
        Step(Checks.Id.READ_NOTIFS, true, "let me read notifications.", "then a rule like “when Kenji texts, read it to me” can start on its own.",
            "$READS_NOTIFS tapping “turn on” is your ok for that. then turn on notification access for ${Wording.APP}; android shows the warning it shows for every app like me."),
        Step(Checks.Id.BACKGROUND, true, "let me work in the background.", "then battery saver won't hold back things i do at a set time."),
        // Android 12+ only: before that, exact timing needs no permission. Running in the background allows it too, so after
        // the step before, it is usually on already and not shown.
        if (Build.VERSION.SDK_INT >= 31) Step(Checks.Id.EXACT, false, "let me start on the minute.", "one-time tasks and routines need it: without it i can't save them.",
            "turn on “Allow setting alarms and reminders”.", skipWhenOn = true, notNow = true) else null,
    )

    private const val DONE = "setup_done"
    // When the user agreed to what Mitten reads and sends to the model; asked before screen access, and no task runs without it.
    private const val CONSENT = "consent_at"
    private const val NAGGED = "consent_asked"
    private const val AT = "setup_at"
    // How the steps after screen access go: "self" once Mitten was asked to do them, "hand" once the user chose to.
    private const val WAY = "setup_way"
    const val SELF = "self"
    const val HAND = "hand"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("mitten", Context.MODE_PRIVATE)

    // Done-ness is read before consent, so an install set up before the consent screen only agrees, then goes back.
    fun unfinished(ctx: Context) = !wasDone(ctx) || !consented(ctx)

    // An install from before setup existed already has screen access on: it is treated as set up rather than walked through again.
    // Android's list of enabled services is read too, since the service can still be reconnecting just after a restart.
    fun wasDone(ctx: Context): Boolean {
        val p = prefs(ctx)
        if (p.contains(DONE)) return p.getBoolean(DONE, false)
        if (MittenService.running || screenEnabled(ctx)) {
            p.edit().putBoolean(DONE, true).apply()
            return true
        }
        return false
    }

    private fun screenEnabled(ctx: Context) =
        Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty().split(':')
            .any { ComponentName.unflattenFromString(it)?.packageName == ctx.packageName }

    fun consented(ctx: Context) = prefs(ctx).getLong(CONSENT, 0L) > 0L

    fun consent(ctx: Context) = prefs(ctx).edit().putLong(CONSENT, System.currentTimeMillis()).apply()

    // True the first time only, so a held task tells the user once rather than at every alarm.
    fun nagOnce(ctx: Context): Boolean {
        val p = prefs(ctx)
        if (p.getBoolean(NAGGED, false)) return false
        p.edit().putBoolean(NAGGED, true).apply()
        return true
    }

    fun begin(ctx: Context) {
        if (!wasDone(ctx) && !prefs(ctx).contains(DONE)) prefs(ctx).edit().putBoolean(DONE, false).apply()
    }

    fun at(ctx: Context) = resumeAt(prefs(ctx).getInt(AT, 0), MittenService.running)

    // Nothing past the first step works without screen access, so with it off setup shows the first step. The step reached stays
    // saved, and setup picks up there once screen access is back, since the steps before it are done.
    fun resumeAt(saved: Int, screenOn: Boolean) = if (screenOn) saved.coerceIn(0, STEPS.size) else 0

    fun moveTo(ctx: Context, i: Int) = prefs(ctx).edit().putInt(AT, i).apply()

    fun finish(ctx: Context) = prefs(ctx).edit().putBoolean(DONE, true).remove(AT).apply()

    fun reset(ctx: Context) = prefs(ctx).edit().putBoolean(DONE, false).remove(AT).remove(WAY).apply()

    fun way(ctx: Context): String? = prefs(ctx).getString(WAY, null)

    fun choose(ctx: Context, way: String) = prefs(ctx).edit().putString(WAY, way).apply()

    fun state(ctx: Context, s: Step) = Checks.one(ctx, s.id)?.state ?: Checks.State.UNKNOWN

    // Where each maker lists Mitten on the screen-access page.
    fun where(): String = when (Build.MANUFACTURER.lowercase()) {
        "samsung" -> "i'm under “Installed apps”."
        "oppo", "oneplus", "realme" -> "i'm near the bottom, under “Downloaded services” or “Downloaded apps”."
        else -> "i'm under “Downloaded apps”."
    }

    // The step whose system screen setup opened, and when. Android leaves the user there once the switch is on, so Mitten
    // comes back by itself; a grant made long after, or while something else is going on, is left alone.
    @Volatile
    private var away: Checks.Id? = null
    @Volatile
    private var awayAt = 0L
    private const val AWAY_MS = 10 * 60_000L

    fun leaving(id: Checks.Id) {
        away = id
        awayAt = SystemClock.elapsedRealtime()
    }

    // The step the user just came back from by hand, its switch still off: most often Android refused it.
    fun returned(): Checks.Id? = away.also { away = null }?.takeIf { SystemClock.elapsedRealtime() - awayAt < AWAY_MS }

    // Allowed from the background while screen access is bound: Android exempts apps whose accessibility service it binds.
    fun handBack(ctx: Context, id: Checks.Id) {
        if (away != id) return
        away = null
        if (SystemClock.elapsedRealtime() - awayAt > AWAY_MS || Agent.running || !unfinished(ctx)) return
        if (ctx.getSystemService(KeyguardManager::class.java).isKeyguardLocked) return
        // MittenActivity is singleTask, so this also closes the system screens setup opened on top of it.
        runCatching { ctx.startActivity(Intent(ctx, MittenActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}

class SetupScreen(app: MittenActivity) : PageScreen(app) {
    private var at = Setup.at(c)
    // The step on screen was off when shown, so turning it on in system settings moves on by itself.
    private var wasOff = false
    private var drawn = ""
    // Steps drawn on this screen: a step that skips itself when on still counts on "all set." once it was shown.
    private val seen = mutableSetOf<Int>()
    private val count = c.text(Type.text14, "", Look.soft, Weight.strong)
    private val segments = c.row { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
    private val holder = c.column()
    private var block: View? = null
    // The old block is fading out; a second quick tap on it must not skip another step.
    private var swapping = false
    private var counted = false
    // The step the user came back from with its switch still off.
    private var blocked: Checks.Id? = null
    private var stuck = false

    init {
        Setup.begin(c)
        body.addView(segments, lp(h = c.dp(Space.s8)) { topMargin = c.dp(Space.s4); marginStart = c.dp(Space.s4); marginEnd = c.dp(Space.s4) })
        body.addView(count.apply { setPadding(c.dp(Space.s4), c.dp(Space.s12), c.dp(Space.s4), 0) })
        body.addView(holder)
    }

    override fun refresh() {
        val back = Setup.returned()
        // Opened just after the process restarted, before screen access reconnected: the step reached is still saved.
        if (at == 0 && MittenService.running && Setup.at(c) > 0) {
            at = Setup.at(c)
            wasOff = false
        }
        // Shown, not saved: the step reached is kept for when screen access is back.
        if (at > 0 && !MittenService.running) {
            at = 0
            wasOff = false
        }
        val step = Setup.STEPS.getOrNull(at)
        val state = step?.let { Setup.state(c, it) }
        if (!Setup.consented(c)) return consentView()
        // After the step reached is restored above, so resumed_at is the step really shown.
        if (!counted) Analytics.Funnel.started(at).also { counted = true }
        Analytics.Funnel.seen(c, at, step, state)
        if (step != null && state == Checks.State.ON && (wasOff || step.skipWhenOn)) return go(at + 1)
        if (self(step)) return
        if (back != null && back == step?.id && state == Checks.State.OFF) blocked = back
        if (state == Checks.State.ON) blocked = null
        val lockable = step?.id == Checks.Id.SCREEN || step?.id == Checks.Id.READ_NOTIFS
        val restricted = lockable && blocked == step?.id && Checks.restrictable(c)
        val key = "$at|$state|$restricted|$stuck"
        if (key == drawn) return
        val first = drawn.isEmpty()
        drawn = key
        wasOff = state == Checks.State.OFF
        if (step != null) seen += at
        paintProgress(step)
        val next = if (step == null) done() else stepView(step, state ?: Checks.State.UNKNOWN, restricted)
        swap(next, animate = !first && block?.tag != next.tag)
    }

    // Once screen access is on, Mitten offers to do the rest itself, works through it, then lists what is on and what is left.
    private fun self(step: Setup.Step?): Boolean {
        val way = Setup.way(c)
        val offer = way == null && at >= 1 && step != null && MittenService.running && SelfSetup.todo(c).isNotEmpty()
        if (!SelfSetup.running && !offer && way != Setup.SELF) return false
        val stage = when {
            SelfSetup.running -> "working"
            offer -> "offer"
            else -> "summary"
        }
        val left = Checks.all(c).filter { it.id != Checks.Id.ENGINE && it.state != Checks.State.ON }
        val waiting = SelfSetup.waiting
        val key = "self|$stage|$waiting|" + left.joinToString { "${it.id}:${it.state}" }
        if (key == drawn) return true
        val first = drawn.isEmpty()
        drawn = key
        paintProgress(null)
        segments.visibility = View.GONE
        val (title, next) = when (stage) {
            "working" -> working(waiting)
            "offer" -> offerView()
            else -> summary(left)
        }
        swap(next, animate = !first && block?.tag != next.tag, title)
        return true
    }

    private fun working(waiting: Checks.Id?): Pair<String, View> {
        val (title, line) = when (waiting) {
            Checks.Id.MIC -> "let me hear you." to "tap “While using the app” on android's prompt."
            Checks.Id.READ_NOTIFS -> "let me read notifications." to "turn on the switch on android's page, then tap “Allow”. i'll come back here after."
            else -> "setting things up." to "i'm turning things on in android's settings. i'll come back here when i'm done."
        }
        return title to c.column {
            tag = "working"
            addView(head(if (waiting != null) PebbleView.Mood.ASKING else PebbleView.Mood.WORKING, title, line))
        }
    }

    private fun offerView(): Pair<String, View> {
        val todo = SelfSetup.todo(c)
        val names = todo.mapNotNull { Checks.one(c, it)?.title }
        val yours = todo.count(SelfSetup::yours)
        val title = "i can do the rest."
        return title to c.column {
            tag = "offer"
            addView(head(PebbleView.Mood.HAPPY, title, "now that i can tap, i'll go through android's settings for you and come back here." +
                when (yours) {
                    0 -> ""
                    1 -> " android wants your own tap for one of these; i'll show you where."
                    else -> " android wants your own tap for $yours of these; i'll show you where."
                }))
            addView(c.card().apply {
                setPadding(c.dp(Space.s16), c.dp(Space.s12), c.dp(Space.s16), c.dp(Space.s12))
                names.forEach { addView(c.row {
                    minimumHeight = c.dp(Size.touch)
                    addView(c.glyph(R.drawable.ic_check, Look.soft), lp(c.dp(Size.iconSmall), c.dp(Size.iconSmall)) { marginEnd = c.dp(Space.s12) })
                    addView(c.text(Type.text16, it, Look.ink))
                }) }
            }, lp { topMargin = c.dp(Space.s24) })
            addView(c.note((if (Checks.Id.READ_NOTIFS in todo) "${Setup.READS_NOTIFS} " else "") + "tapping the button is your ok for these. i only change my own settings."))
            addView(c.column {
                addView(c.button("let mitten set up the rest", Btn.PRIMARY) {
                    Setup.choose(c, Setup.SELF)
                    SelfSetup.start(app, MittenActivity.Page.SETUP)
                    drawn = ""
                    refresh()
                })
                addView(c.button("i'll do it myself", Btn.LINE) {
                    Setup.choose(c, Setup.HAND)
                    drawn = ""
                    refresh()
                }, lp { topMargin = c.dp(Space.s12) })
            }, lp { topMargin = c.dp(Space.s32) })
        }
    }

    private fun summary(left: List<Checks.Check>): Pair<String, View> {
        val on = Checks.all(c).filter { it.id != Checks.Id.ENGINE && it.state == Checks.State.ON }
        val ask = if (Checks.one(c, Checks.Id.POWER)?.state == Checks.State.ON) "hold the power button and ask me anything." else "tap the bar at the bottom of home and ask me anything."
        val title = if (left.isEmpty()) "all set." else "nearly there."
        return title to c.column {
            tag = "summary"
            addView(head(if (left.isEmpty()) PebbleView.Mood.HAPPY else PebbleView.Mood.ASKING, title,
                if (left.isEmpty()) ask else "these still need you. each has its own button below, or you can do them later in settings."))
            if (left.isNotEmpty()) addView(c.group(left.map { k ->
                c.groupRow(null, k.title, k.line, Look.soft, k.button?.let { b -> c.button(b, Btn.QUIET, small = true) {
                    if (k.state != Checks.State.UNKNOWN) Setup.leaving(k.id)
                    k.fix?.invoke(app)
                } })
            }), lp { topMargin = c.dp(Space.s24) })
            if (left.isNotEmpty()) addView(c.note(ask))
            val again = SelfSetup.available(c)
            if (again) addView(c.button("let mitten try again", Btn.PRIMARY) {
                SelfSetup.start(app, MittenActivity.Page.SETUP)
                drawn = ""
                refresh()
            }, lp { topMargin = c.dp(Space.s32) })
            addView(c.button("done", if (again) Btn.LINE else Btn.PRIMARY) {
                Analytics.Funnel.done(c)
                Setup.finish(c)
                app.back()
            }, lp { topMargin = c.dp(if (again) Space.s12 else Space.s32) })
            if (on.isNotEmpty()) {
                addView(c.section("on"), lp { topMargin = c.dp(Space.s16) })
                addView(c.group(on.map { k -> c.groupRow(null, k.title, "", Look.soft, c.glyph(R.drawable.ic_check, Look.good)) }))
            }
        }
    }

    private fun go(i: Int) {
        if (swapping) return
        at = i.coerceIn(0, Setup.STEPS.size)
        Setup.moveTo(c, at)
        wasOff = false
        stuck = false
        blocked = null
        refresh()
    }

    private fun paintProgress(step: Setup.Step?) {
        segments.visibility = View.VISIBLE
        segments.removeAllViews()
        // A step that skips itself when on counts only once the steps before it are done (the battery step usually turns it
        // on), so the total never promises a step and then drops it.
        val shown = Setup.STEPS.indices.filter { i -> !Setup.STEPS[i].skipWhenOn || i in seen || i <= at && Setup.state(c, Setup.STEPS[i]) != Checks.State.ON || i == at }
        val n = if (step == null) shown.size else shown.indexOf(at) + 1
        // Filled up to the step on screen, so the bar reads as how far along setup is.
        repeat(shown.size) { i ->
            segments.addView(View(c).apply { background = c.box(if (i < n) Look.ink else Look.line, Radius.pill(Space.s8)) }, lp(0, MATCH_PARENT, 1f) { if (i > 0) marginStart = c.dp(Space.s4) })
        }
        count.visibility = if (step == null) View.GONE else View.VISIBLE
        count.text = when {
            step == null -> ""
            step.optional -> "step $n of ${shown.size} · optional"
            else -> "step $n of ${shown.size}"
        }
    }

    private fun head(mood: PebbleView.Mood, title: String, line: String) = c.column {
        addView(PebbleView(c).apply { this.mood = mood }, lp(c.dp(Space.s96), c.dp(Space.s96)) { topMargin = c.dp(Space.s24); bottomMargin = c.dp(Space.s16); marginStart = -c.dp(Space.s8) })
        addView(c.text(Type.text30, title, Look.ink, Weight.strong).apply {
            setPadding(c.dp(Space.s4), 0, c.dp(Space.s4), 0)
            heading()
        })
        addView(c.text(Type.text18, line, Look.soft).apply { setPadding(c.dp(Space.s4), c.dp(Space.s12), c.dp(Space.s4), 0) })
    }

    private fun stepView(step: Setup.Step, state: Checks.State, restricted: Boolean): View {
        val check = Checks.one(c, step.id)
        val on = state == Checks.State.ON
        return c.column {
            tag = "${step.id}:$on"
            addView(head(if (on) PebbleView.Mood.HAPPY else PebbleView.Mood.ASKING, step.title, step.line))
            if (on) {
                addView(c.row {
                    addView(c.glyph(R.drawable.ic_check, Look.good), lp(c.dp(Size.iconSmall), c.dp(Size.iconSmall)) { marginEnd = c.dp(Space.s8) })
                    addView(c.text(Type.text16, "it's on.", Look.ink, Weight.strong))
                }, lp { topMargin = c.dp(Space.s24); marginStart = c.dp(Space.s4) })
            } else {
                step.hint?.let { addView(c.note(it)) }
                if (restricted) addView(guide(), lp { topMargin = c.dp(Space.s24) })
            }
            addView(c.column {
                if (on) addView(c.button("next", Btn.PRIMARY) { go(at + 1) })
                else check?.button?.let { label -> addView(c.button(label, Btn.PRIMARY) {
                    Analytics.Funnel.tried()
                    // A power button that can't be read may already be set, so no grant is waited for.
                    if (state != Checks.State.UNKNOWN) Setup.leaving(step.id)
                    check.fix?.invoke(app)
                }) }
                if (!on && step.notNow) addView(c.button("not now", Btn.LINE) { Analytics.Funnel.skipped(); go(at + 1) }, lp { topMargin = c.dp(Space.s12) })
            }, lp { topMargin = c.dp(Space.s32) })
            if (!on && (step.id == Checks.Id.SCREEN || step.id == Checks.Id.READ_NOTIFS)) {
                addView(c.button("stuck?", Btn.QUIET, small = true) {
                    stuck = !stuck
                    drawn = ""
                    refresh()
                }, lp(WRAP_CONTENT, WRAP_CONTENT) { topMargin = c.dp(Space.s16) })
                if (stuck) addView(help(step.id, restricted), lp { topMargin = c.dp(Space.s12) })
            }
        }
    }

    // Before any step, so neither a step's button nor "let mitten set up the rest" reaches Android's screen-access page first.
    private fun consentView() {
        if (drawn == "consent") return
        val first = drawn.isEmpty()
        drawn = "consent"
        paintProgress(null)
        segments.visibility = View.GONE
        val next = disclosure()
        swap(next, animate = !first && block?.tag != next.tag, "before i see your screen.")
    }

    // Play's prominent disclosure for Accessibility: its own screen, before Android's, with the user's yes on its own button.
    private fun disclosure() = c.column {
        tag = "consent"
        addView(head(PebbleView.Mood.ASKING, "before i see your screen.", "i work through android's Accessibility setting. here's what that lets me do."))
        addView(c.card().apply {
            setPadding(c.dp(Space.s16), c.dp(Space.s12), c.dp(Space.s16), c.dp(Space.s12))
            listOf(
                "once you turn me on under Accessibility, i read whatever is on screen during a task, including the app you were in, and i tap, swipe and type for you.",
                "what i read goes to Mitten's server, which passes it to the AI model through OpenRouter, so it can choose my next step.",
                "during the closed alpha we keep a text record of each task and rule check for up to 90 days, to fix what breaks. we try to hide codes, passwords and card numbers first.",
                "through Accessibility i also see notifications as they arrive, even words android hides from other apps.",
                "i won't type into password fields, and i leave card, UPI and wallet payments to you.",
            ).forEachIndexed { i, s ->
                addView(c.text(Type.text16, s, Look.ink), lp { if (i > 0) topMargin = c.dp(Space.s12) })
            }
        }, lp { topMargin = c.dp(Space.s24) })
        addView(c.note("more about what leaves your phone is in settings."))
        addView(c.column {
            addView(c.button("agree and continue", Btn.PRIMARY) {
                Setup.consent(c)
                Analytics.capture("setup_consent", "action" to "agreed")
                // Runs or reports any task held for consent now, not at the next alarm.
                Scheduler.fire(c)
                if (Setup.wasDone(c)) app.back() else { drawn = ""; refresh() }
            })
            addView(c.button("read the privacy policy", Btn.LINE) {
                runCatching { c.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://askmitten.com/privacy/"))) }
            }, lp { topMargin = c.dp(Space.s12) })
        }, lp { topMargin = c.dp(Space.s32) })
    }

    // Shown once the user came back with the switch still off: by then Android has shown its "restricted setting"
    // message, which is what makes "allow restricted settings" appear in App info.
    private fun guide() = c.card().apply {
        setPadding(c.dp(Space.s16), c.dp(Space.s16), c.dp(Space.s16), c.dp(Space.s16))
        addView(c.text(Type.text14, "did android say it's a restricted setting? it does that for apps from outside the Play Store.", Look.ink, Weight.strong), lp { bottomMargin = c.dp(Space.s12) })
        addView(c.restrictedSteps(seen = true))
    }

    // The likeliest fixes on this phone, most likely first.
    private fun help(id: Checks.Id, guideShown: Boolean) = c.column {
        val tips = listOfNotNull(
            if (!guideShown && Checks.restrictable(c)) "is the switch grey? tap it once so android explains, then open app info, tap ⋮ at the top right and “allow restricted settings”." else null,
            if (id == Checks.Id.SCREEN) Setup.where() else null,
            "if it already says on, turn ${Wording.APP} off and on again.",
        )
        tips.forEach { addView(c.text(Type.text14, it, Look.soft), lp { bottomMargin = c.dp(Space.s8); marginStart = c.dp(Space.s4) }) }
        if (!guideShown && Checks.restrictable(c)) addView(c.button("open app info", Btn.QUIET, small = true) { Checks.openAppInfo(app) }, lp(WRAP_CONTENT, WRAP_CONTENT))
    }

    private fun done(): View {
        Setup.finish(c)
        Analytics.Funnel.done(c)
        val power = Checks.one(c, Checks.Id.POWER)?.state == Checks.State.ON
        return c.column {
            tag = "done"
            addView(head(PebbleView.Mood.HAPPY, "all set.",
                if (power) "hold the power button and ask me anything." else "tap the bar at the bottom of home and ask me anything."))
            addView(c.note("you can change any of this later in settings."))
            addView(c.button("start", Btn.PRIMARY) { app.back() }, lp { topMargin = c.dp(Space.s32) })
        }
    }

    // The block below the progress cross-fades: the old one out quickly, the new one in rising 12 dp.
    private fun swap(next: View, animate: Boolean, title: String? = null) {
        val old = block
        block = next
        // TalkBack reads the new step's title as it arrives.
        if (Build.VERSION.SDK_INT >= 28) view.accessibilityPaneTitle = title ?: Setup.STEPS.getOrNull(at)?.title ?: "all set."
        // A block that was never attached (replaced while the one before it faded) has nothing to fade: swap at once.
        if (old == null || old.parent == null || !animate || !ValueAnimator.areAnimatorsEnabled()) {
            holder.getChildAt(0)?.animate()?.cancel()
            holder.removeAllViews()
            next.alpha = 1f
            next.translationY = 0f
            holder.addView(next)
            swapping = false
            return
        }
        swapping = true
        old.animate().cancel()
        old.animate().alpha(0f).setDuration(Motion.fast).setInterpolator(Motion.ease()).withEndAction {
            if (block !== next) return@withEndAction
            holder.removeAllViews()
            next.alpha = 0f
            next.translationY = c.dp(Motion.rise).toFloat()
            holder.addView(next)
            swapping = false
            next.animate().alpha(1f).translationY(0f).setDuration(Motion.base).setInterpolator(Motion.ease())
            // A refresh dropped during the fade (back from a system screen with the step on) still moves on.
            refresh()
        }
    }
}
