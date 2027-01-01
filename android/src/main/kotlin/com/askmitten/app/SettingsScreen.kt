package com.askmitten.app

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.Toast

fun MittenActivity.lead(icon: Int, fill: Int, tint: Int) = FrameLayout(this).apply {
    background = box(fill, Radius.pill(Size.round))
    addView(glyph(icon, tint), FrameLayout.LayoutParams(dp(Size.icon), dp(Size.icon), Gravity.CENTER))
}

private fun MittenActivity.lead(k: Checks.Check) = when (k.state) {
    Checks.State.ON -> lead(R.drawable.ic_check, Look.well, Look.good)
    Checks.State.OFF -> if (k.required) lead(k.icon, Look.peach, Look.ember) else lead(k.icon, Look.well, Look.ink)
    Checks.State.UNKNOWN -> lead(k.icon, Look.well, Look.soft)
}

// A choice inside a three-part pill: the pill is one touch target tall, the choice sits inside its padding.
private const val SEGMENT = Size.touch - 2 * Space.s4

private fun MittenActivity.chevron() = glyph(R.drawable.ic_chev, Look.soft)

private fun MittenActivity.facts(rows: List<Pair<String, String>>) = card().apply {
    setPadding(dp(Space.s16), dp(Space.s4), dp(Space.s16), dp(Space.s4))
    rows.forEachIndexed { i, (k, v) ->
        if (i > 0) addView(View(context).apply { setBackgroundColor(Look.line) }, lp(MATCH_PARENT, dp(Border.hair)))
        addView(row {
            minimumHeight = dp(Size.touch)
            addView(text(texts.row, k, Look.ink, Weight.strong), lp(WRAP_CONTENT))
            addView(text(texts.line, v, Look.soft).apply { gravity = Gravity.END }, lp(0, WRAP_CONTENT, 1f) { marginStart = dp(Space.s16) })
        })
    }
}

// Android 13+ greys out the screen-access switch for an app installed from a file; these steps lift that. Settings and setup both show them.
// The order matters: App info has no ⋮ until the grey row was tapped once, and Android tells apps neither that nor whether ⋮ was used,
// so each step follows from opening the one before it, with a way back to the first.
fun MittenActivity.unlockSteps(inSetup: Boolean, redraw: () -> Unit) = column {
    val c = this@unlockSteps
    val at = Setup.unlockAt(c)
    val app = Wording.APP
    val again = "go back to step 1"
    fun openList() {
        Setup.leaving(Checks.Id.SCREEN)
        Checks.one(c, Checks.Id.SCREEN)?.fix?.invoke(c)
    }
    // Said over Android's own page, where the steps can't be seen.
    fun say(s: String) = Toast.makeText(c, s, Toast.LENGTH_LONG).show()
    class Step(val title: String, val line: String, val button: String, val back: String? = null, val go: () -> Unit)
    val steps = listOf(
        Step("tap the grey $app.", "${Setup.where()} android will say no. close that and come back." + if (inSetup) "" else " not grey? just turn it on.", "open the list") {
            say("tap the grey $app, then close android's message.")
            openList()
        },
        Step("allow it in app info.", "tap ⋮ at the top right, then “Allow restricted settings”.", "open app info", "no ⋮? $again") {
            say("tap ⋮, then “Allow restricted settings”.")
            Checks.openAppInfo(c)
        },
        Step("turn me on.", "turn on $app, then tap “Allow”. android warns that i get full control: that's how i tap for you." + if (inSetup) " then i set up the rest myself." else "", "turn on", "still grey? $again", ::openList),
    )
    addView(text(texts.row, "android keeps this locked at first. three steps unlock it.", Look.ink, Weight.strong), lp { bottomMargin = dp(Space.s12) })
    steps.forEachIndexed { i, s ->
        addView(row {
            gravity = Gravity.TOP
            val circle = if (large()) Space.s32 else Space.s24
            addView(FrameLayout(context).apply {
                background = box(if (i == at) Look.ink else Look.well, Radius.pill(circle))
                // Earlier steps get no tick: Android doesn't say whether they were done.
                addView(text(texts.line, "${i + 1}", if (i == at) Look.paper else Look.soft, Weight.strong), FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
            }, lp(dp(circle), dp(circle)) { marginEnd = dp(Space.s12) })
            addView(column {
                addView(text(texts.row, s.title, if (i == at) Look.ink else Look.soft, if (i == at) Weight.strong else Weight.text))
                if (i != at) return@column
                addView(text(texts.line, s.line, Look.soft))
                addView(column {
                    addView(button(s.button, Btn.PRIMARY, small = true) {
                        Analytics.Funnel.unlock(i + 1)
                        // Saved before leaving: the app may not live through the trip to Android's settings.
                        Setup.unlock(c, minOf(i + 1, steps.lastIndex))
                        s.go()
                    }, lp(WRAP_CONTENT, WRAP_CONTENT))
                    if (s.back != null) addView(button(s.back, Btn.QUIET, small = true) {
                        Analytics.Funnel.unlock(0)
                        Setup.unlock(c, 0)
                        redraw()
                    }, lp(WRAP_CONTENT, WRAP_CONTENT))
                }, lp(WRAP_CONTENT, WRAP_CONTENT) { topMargin = dp(Space.s4) })
            }, lp(0, WRAP_CONTENT, 1f))
        }, lp { bottomMargin = dp(Space.s8) })
    }
}

class SettingsScreen(app: MittenActivity) : PageScreen(app) {
    private val summary = c.text(c.texts.row, "", Look.soft).apply { setPadding(c.dp(Space.s4), c.dp(Space.s4), c.dp(Space.s4), 0) }
    private val segments = c.row()
    private val fix = c.column()
    private val rows = c.column()
    private var drawn = ""
    // The Android 13+ guide under the first row: open from the start where the switch is surely locked, else by "show me how".
    private var guide = Checks.fromFile(c)
    // What "fix it for me" turned on and left, said while this page stays open.
    private var report: Pair<Int, Int>? = null
    // The switches as the run left them; the report goes once any of them changes.
    private var reportFor = ""

    init {
        title("settings")
        body.addView(summary)
        body.addView(segments, lp(h = c.dp(Space.s8)) { topMargin = c.dp(Space.s16); marginStart = c.dp(Space.s4); marginEnd = c.dp(Space.s4) })
        body.addView(fix)
        body.addView(rows)
    }

    override fun refresh() {
        Engine.refresh(c)
        val required = Checks.required(c)
        val engine = required.first { it.id == Checks.Id.ENGINE }
        // A ready engine is machinery, listed under advanced; the moment it isn't ready it is back with what i need.
        val ready = engine.state == Checks.State.ON
        // Off rows grow to the top; a stable sort keeps the rest in the design's order.
        val need = required.filter { it !== engine || !ready }.sortedBy { if (it.state == Checks.State.OFF) 0 else if (it.state == Checks.State.UNKNOWN) 1 else 2 }
        val nice = Checks.recommended(c)
        val restricted = Checks.mayBeRestricted(c)
        // The listen switch is left out on purpose, so flipping it doesn't rebuild the page under the user's finger.
        // Home's rule: only what breaks something counts, so exact timing with nothing scheduled is listed quietly below.
        val problems = Checks.problems(c)
        // Only what the summary calls a problem: a step the user said "not now" to stays off.
        val fixable = if (SelfSetup.available(c)) SelfSetup.todo(c).filter { id -> problems.any { it.id == id } } else emptyList()
        val states = (required + nice).joinToString("|") { "${it.id}:${it.state}" }
        SelfSetup.report?.let {
            report = it
            reportFor = states
            SelfSetup.report = null
        }
        if (states != reportFor) report = null
        val defaults = Defaults.summary(c)
        val apart = PrivateApps.count(c)
        val newer = NewVersion.available(c)
        val key = (required + nice).joinToString("|") { "${it.id}:${it.state}:${it.line}" } + "|$restricted|$guide|${Setup.unlockAt(c)}|" + problems.joinToString { it.id.name } + "|$fixable|$report" + "|$defaults|$apart|$newer"
        if (key == drawn) return
        drawn = key

        val on = need.count { n -> problems.none { it.id == n.id } }
        summary.text = report?.let { (did, left) -> done(did, left) } ?: problems.firstOrNull()?.let { "${it.tag}." } ?: "everything i need is on."
        fix.removeAllViews()
        // The tap is the user's ok for Mitten to turn these on in Android's settings itself.
        if (fixable.isNotEmpty()) fix.addView(c.button("fix it for me", Btn.PRIMARY) {
            SelfSetup.start(app, MittenActivity.Page.SETTINGS, fixable)
        }, lp { topMargin = c.dp(Space.s16) })
        segments.removeAllViews()
        repeat(need.size) { i ->
            segments.addView(View(c).apply { background = c.box(if (i < on) Look.ink else Look.line, Radius.pill(Space.s8)) }, lp(0, MATCH_PARENT, 1f) { if (i > 0) marginStart = c.dp(Space.s4) })
        }

        rows.removeAllViews()
        rows.addView(c.section("what i need"))
        rows.addView(c.group(need.map { needRow(it, restricted && it.id == Checks.Id.SCREEN) }))
        rows.addView(c.section("nice to have"))
        rows.addView(c.group(nice.map(::niceRow)))
        rows.addView(c.section("your apps"))
        rows.addView(c.group(listOf(
            // Android owns these choices, so the row opens its page rather than copying them.
            c.groupRow(null, "default apps", if (defaults.isEmpty()) "none set on this phone. tap to choose them." else "$defaults. tap to change them.", trailing = c.chevron()).apply {
                setOnClickListener { runCatching { c.startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) } }
                pressable()
            },
            c.groupRow(null, "music, rides and more", "tell me once, like “i use Spotify for music”, and i'll remember it.", trailing = c.chevron()).apply {
                setOnClickListener { app.push(MittenActivity.Page.MEMORY) }
                pressable()
            },
            c.groupRow(null, "apps i stay out of", if (apart == 0) "none. tap to choose." else if (apart == 1) "1 app." else "$apart apps.", trailing = c.chevron()).apply {
                setOnClickListener { app.push(MittenActivity.Page.PRIVATE_APPS) }
                pressable()
            },
        )))
        rows.addView(c.section("how i behave"))
        rows.addView(c.group(listOfNotNull(askFirstRow(), listenRow(), if (Features.SPEECH) speakRow() else null, tabRow(), lookRow())))
        rows.addView(c.section("about"))
        rows.addView(c.group(listOfNotNull(
            c.groupRow(null, "what leaves your phone", "", trailing = c.chevron()).apply {
                setOnClickListener { app.push(MittenActivity.Page.PRIVACY) }
                pressable()
            },
            usageRow(),
            linkRow("privacy policy", "https://askmitten.com/privacy/"),
            linkRow("terms", "https://askmitten.com/terms/"),
            installRow(),
            versionRow(newer),
        )))
        rows.addView(c.section("advanced"))
        rows.addView(c.group(listOfNotNull(
            c.groupRow(null, "skills", "notes that help me find my way around your apps.", trailing = c.chevron()).apply {
                setOnClickListener { app.push(MittenActivity.Page.SKILLS) }
                pressable()
            },
            stepsRow(),
            if (ready) c.groupRow(null, "my engine", engine.line, trailing = c.chevron()).apply {
                setOnClickListener { app.push(MittenActivity.Page.ENGINE) }
                pressable()
            } else null,
        )))
        // Debug builds only: walk through first-run setup again without wiping the app's data.
        if (c.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            rows.addView(c.section("debug"))
            rows.addView(c.group(listOf(
                c.groupRow(null, "show setup again", "first-run setup, from the start", trailing = c.chevron()).apply {
                    setOnClickListener {
                        Setup.reset(c)
                        app.push(MittenActivity.Page.SETUP)
                    }
                    pressable()
                },
            )))
        }
    }

    private fun done(did: Int, left: Int) = when {
        left == 0 -> "done. i turned on ${things(did)}."
        did == 0 -> "i couldn't turn ${if (left == 1) "that" else "those"} on. each one below has its own button."
        else -> "i turned on ${things(did)}. ${things(left)} still ${if (left == 1) "needs" else "need"} you, below."
    }

    private fun things(n: Int) = if (n == 1) "1 thing" else "$n things"

    // What the records of this install are filed under, so someone can quote it when they ask us to delete them.
    private fun installRow(): View? {
        val id = Analytics.installId(c).ifEmpty { return null }
        val shown = c.text(c.texts.line, id, Look.soft).apply { typeface = Typeface.MONOSPACE }
        return c.groupRow(null, "install id", "tap to copy it. send it to us to have your records deleted.", trailing = shown).apply {
            contentDescription = "install id ${id.toList().joinToString(" ")}, tap to copy"
            setOnClickListener {
                c.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Mitten install id", id))
                // Android 13 and later confirm a copy themselves.
                if (android.os.Build.VERSION.SDK_INT < 33) shown.setText(R.string.copied)
            }
            pressable()
        }
    }

    private fun linkRow(title: String, url: String): View = c.groupRow(null, title, "askmitten.com", trailing = c.chevron()).apply {
        setOnClickListener { runCatching { c.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) } }
        pressable()
    }

    private fun versionRow(newer: String?) = c.groupRow(null, "version", newer?.let { "$it is out. tap to open the download page." }.orEmpty(), trailing = c.text(c.texts.line, version(), Look.soft)).apply {
        if (newer == null) return@apply
        setOnClickListener { runCatching { c.startActivity(NewVersion.page()) } }
        pressable()
    }

    private fun version() = runCatching { c.packageManager.getPackageInfo(c.packageName, 0).versionName }.getOrNull().orEmpty()

    private fun needRow(k: Checks.Check, restricted: Boolean): View = c.row {
        gravity = Gravity.TOP
        setPadding(0, c.dp(c.texts.pad), 0, c.dp(c.texts.pad))
        addView(c.lead(k), lp(c.dp(Size.round), c.dp(Size.round)) { marginEnd = c.dp(Space.s16) })
        addView(c.column {
            addView(c.text(c.texts.row, k.title, Look.ink, Weight.strong))
            addView(c.text(c.texts.line, k.line, if (k.state == Checks.State.OFF) Look.ember else Look.soft))
            val label = k.button
            if (label != null && k.state != Checks.State.ON) {
                val kind = if (k.state == Checks.State.OFF) Btn.PRIMARY else Btn.QUIET
                // The guide has its own button for each step.
                if (!(restricted && guide)) addView(c.row {
                    addView(c.button(label, kind, small = true) { k.fix?.invoke(app) }, lp(WRAP_CONTENT, WRAP_CONTENT))
                    // Beside "turn on", not instead of it: the app can't always tell whether the restriction is already lifted.
                    if (restricted) addView(c.button("show me how", Btn.QUIET, small = true) {
                        guide = true
                        refresh()
                    }, lp(WRAP_CONTENT, WRAP_CONTENT) { marginStart = c.dp(Space.s8) })
                }, lp(WRAP_CONTENT, WRAP_CONTENT) { bottomMargin = -c.dp((Size.touch - Size.buttonSmall) / 2f) })
            }
            if (restricted && guide) addView(c.unlockSteps(inSetup = false, ::refresh), lp { topMargin = c.dp(Space.s16) })
        }, lp(0, WRAP_CONTENT, 1f))
        if (k.id == Checks.Id.ENGINE) {
            addView(c.chevron(), lp(c.dp(Size.icon), c.dp(Size.icon)) { marginStart = c.dp(Space.s8); topMargin = c.dp((Size.round - Size.icon) / 2f) })
            contentDescription = "my engine, ${k.line}"
            setOnClickListener { app.push(MittenActivity.Page.ENGINE) }
            pressable()
        }
    }

    private fun niceRow(k: Checks.Check): View {
        val button = k.button
        val trailing = if (k.state == Checks.State.ON || button == null) null else c.button(button, Btn.QUIET, small = true) { k.fix?.invoke(app) }
        return c.groupRow(c.lead(k), k.title, k.line, Look.soft, trailing)
    }

    // A three-part pill. Choosing recreates the activity, which rebuilds every view with the new tokens and comes back here.
    private fun lookRow(): View {
        val now = Look.mode(c)
        val pill = c.row {
            background = c.box(Look.well, Radius.pill(Size.touch))
            setPadding(c.dp(Space.s4), c.dp(Space.s4), c.dp(Space.s4), c.dp(Space.s4))
            if (c.large()) orientation = android.widget.LinearLayout.VERTICAL
            listOf(Look.SYSTEM to "same as phone", Look.LIGHT to "light", Look.DARK to "dark").forEach { (m, label) ->
                val on = m == now
                addView(c.text(c.texts.line, label, if (on) Look.ink else Look.soft, if (on) Weight.strong else Weight.text).apply {
                    gravity = Gravity.CENTER
                    maxLines = 1
                    minHeight = c.dp(SEGMENT)
                    if (on) background = c.box(Look.card, Radius.pill(SEGMENT))
                    isSelected = on
                    contentDescription = "look: $label" + if (on) ", selected" else ""
                    setOnClickListener {
                        if (m == Look.mode(c)) return@setOnClickListener
                        Look.setMode(c, m)
                        app.recreate()
                    }
                    pressable()
                }, if (c.large()) lp(h = c.dp(SEGMENT)) else lp(WRAP_CONTENT, c.dp(SEGMENT), 1f))
            }
        }
        return c.column {
            setPadding(0, c.dp(Space.s12), 0, c.dp(Space.s12))
            addView(c.text(c.texts.row, "look", Look.ink, Weight.strong))
            addView(pill, lp { topMargin = c.dp(Space.s8) })
        }
    }

    private fun askFirstRow(): View {
        val toggle = Toggle(c).apply {
            set(Prefs.askFirst(c))
            contentDescription = "ask before acting"
            onChange = { Prefs.setAskFirst(c, it) }
        }
        return c.groupRow(null, "ask before acting", "i check with you before i send, delete, order or start a rule", Look.soft, toggle)
    }

    private fun listenRow(): View {
        val toggle = Toggle(c).apply {
            set(Prefs.listenOnOpen(c))
            contentDescription = "start listening when i open"
            onChange = { Prefs.setListenOnOpen(c, it) }
        }
        return c.groupRow(null, "start listening when i open", "when you hold the power button", Look.soft, toggle)
    }

    private fun usageRow(): View? {
        // Shown only when it turns something off in this build: counts, task records or both.
        val records = Analytics.records(c)
        val line = when {
            Analytics.available && records -> "counts and masked task records that help us fix what breaks"
            Analytics.available -> "counts of what works and what breaks, never your words or screens"
            records -> "masked task records that help us fix what breaks"
            else -> return null
        }
        val toggle = Toggle(c).apply {
            set(Prefs.usageStats(c))
            contentDescription = "share usage stats"
            onChange = { Analytics.share(c.application, it) }
        }
        return c.groupRow(null, "share usage stats", line, Look.soft, toggle)
    }

    private fun stepsRow(): View {
        val toggle = Toggle(c).apply {
            set(Prefs.showSteps(c))
            contentDescription = "show my steps"
            onChange = { Prefs.setShowSteps(c, it) }
        }
        return c.groupRow(null, "show my steps", "each step while i work", Look.soft, toggle)
    }

    private fun speakRow(): View {
        val toggle = Toggle(c).apply {
            set(Prefs.speakAnswers(c))
            contentDescription = "talk out loud"
            onChange = { Prefs.setSpeakAnswers(c, it) }
        }
        return c.groupRow(null, "talk out loud", "i read my questions and answers out loud and listen for your reply, unless the phone is on silent", Look.soft, toggle)
    }

    private fun tabRow(): View {
        val toggle = Toggle(c).apply {
            set(Prefs.showTab(c))
            contentDescription = "show me while i work"
            onChange = {
                Prefs.setShowTab(c, it)
                WorkingTab.poke()
            }
        }
        return c.groupRow(null, "show me while i work", "a small face at the edge of the screen; tap it to open me", Look.soft, toggle)
    }
}

class EngineScreen(app: MittenActivity) : PageScreen(app) {
    private var drawn = ""

    override fun refresh() {
        Engine.refresh(c)
        val k = Checks.required(c).first { it.id == Checks.Id.ENGINE }
        val r = Engine.last
        val key = "${k.state}|${k.line}|${r?.at}|${Engine.checking}|${Prefs.engine(c)}"
        if (key == drawn) return
        drawn = key
        body.removeAllViews()
        title("my engine", k.line)
        if (c.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) body.addView(chooser(), lp { topMargin = c.dp(Space.s24) })
        if (Prefs.inApp(c)) {
            val ep = Endpoint.load(c)
            body.addView(c.facts(listOf(
                "runs in" to "this app",
                "model at" to (android.net.Uri.parse(ep.base).authority ?: "—"),
                "AI key" to when {
                    ep.proxy -> "mitten's"
                    ep.base != Endpoint.OPENROUTER -> "not sent to this host"
                    else -> "set"
                },
            )), lp { topMargin = c.dp(Space.s24) })
            if (ep.proxy) body.addView(c.note("the AI is on me, up to a free allowance each day."))
            return
        }
        val state = when {
            !Engine.installed(c) -> Engine.State.NOT_INSTALLED
            !Engine.granted(c) -> Engine.State.NOT_GRANTED
            else -> r?.state
        }
        // Versions are known only when the probe got as far as running its script.
        val ran = r != null && r.state !in setOf(Engine.State.FAILED, Engine.State.NO_ANSWER, Engine.State.EXTERNAL_OFF, Engine.State.NEVER_OPENED)
        fun yes(b: Boolean?, on: String, off: String) = if (!ran) "—" else when (b) { true -> on; false -> off; null -> "—" }
        body.addView(c.facts(listOf(
            "Termux" to Engine.termuxVersion(c).ifEmpty { if (Engine.installed(c)) "installed" else "not installed" },
            "node" to (r?.node?.ifEmpty { "missing" }?.takeIf { ran } ?: "—"),
            "pi" to (r?.pi?.ifEmpty { "missing" }?.takeIf { ran } ?: "—"),
            "AI key" to yes(r?.key, "set", "not set"),
            "paired" to yes(r?.paired, "yes", "no"),
            "checked" to (if (Engine.checking) "checking…" else r?.let { Wording.at(c, it.at) } ?: "not yet"),
        )), lp { topMargin = c.dp(Space.s24) })
        when (state) {
            Engine.State.EXTERNAL_OFF -> step("open Termux, paste this line and press enter. it lets me start tasks there.", Engine.ALLOW_LINE)
            Engine.State.NEVER_OPENED -> step("open Termux once and wait until it finishes setting up.", null)
            Engine.State.NO_KEY -> step("open Termux, paste this line, press enter, then paste your OpenRouter key when it asks. the key stays hidden and is saved only in Termux.", Engine.KEY_LINE)
            Engine.State.NO_TOOLS -> body.addView(c.note("missing in Termux: ${r?.missing?.joinToString(", ").orEmpty()}. for now they are installed from a computer: run scripts/install.sh again."))
            Engine.State.NOT_PAIRED -> body.addView(c.note("this app and Termux don't share the same pairing token. run scripts/install.sh again from the computer that set up this phone."))
            Engine.State.NO_ANSWER -> body.addView(c.note("Termux didn't answer. open it once, then check again."))
            else -> Unit
        }
        r?.detail?.takeIf { it.isNotBlank() && state != Engine.State.READY }?.let { body.addView(c.note(it)) }
        val fix = k.fix
        val button = k.button
        if (k.state == Checks.State.OFF && button != null && button != "show me" && fix != null) {
            body.addView(c.button(button, Btn.PRIMARY) { fix(app) }, lp { topMargin = c.dp(Space.s24) })
        }
        body.addView(c.button("check again", Btn.LINE) { Engine.probe(c) }, lp { topMargin = c.dp(Space.s12) })
    }

    // Debug builds only: which loop runs tasks, to compare the two on one phone.
    private fun chooser(): View = c.row {
        background = c.box(Look.well, Radius.pill(Size.touch))
        setPadding(c.dp(Space.s4), c.dp(Space.s4), c.dp(Space.s4), c.dp(Space.s4))
        val now = Prefs.engine(c)
        listOf(Prefs.AUTO to "auto", Prefs.APP to "built in", Prefs.TERMUX to "Termux").forEach { (e, label) ->
            val on = e == now
            addView(c.text(c.texts.line, label, if (on) Look.ink else Look.soft, if (on) Weight.strong else Weight.text).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                minHeight = c.dp(SEGMENT)
                if (on) background = c.box(Look.card, Radius.pill(SEGMENT))
                isSelected = on
                contentDescription = "engine: $label" + if (on) ", selected" else ""
                setOnClickListener {
                    Prefs.setEngine(c, e)
                    refresh()
                }
                pressable()
            }, lp(0, c.dp(SEGMENT), 1f))
        }
    }

    private fun step(line: String, code: String?) {
        body.addView(c.section("one more step"))
        body.addView(c.text(c.texts.row, line).apply { setPadding(c.dp(Space.s4), 0, c.dp(Space.s4), 0) })
        if (code != null) {
            body.addView(c.text(c.texts.line, code).apply {
                typeface = Typeface.MONOSPACE
                setTextIsSelectable(true)
                background = c.box(Look.well, Radius.code)
                setPadding(c.dp(Space.s16), c.dp(Space.s12), c.dp(Space.s16), c.dp(Space.s12))
            }, lp { topMargin = c.dp(Space.s12) })
        }
        body.addView(c.row {
            if (code != null) addView(c.button("copy", Btn.QUIET) {
                c.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Termux", code))
            }, lp(WRAP_CONTENT, WRAP_CONTENT) { marginEnd = c.dp(Space.s12) })
            addView(c.button("open Termux", Btn.PRIMARY) {
                c.packageManager.getLaunchIntentForPackage(Engine.TERMUX)?.let { runCatching { c.startActivity(it) } }
            }, lp(WRAP_CONTENT, WRAP_CONTENT))
        }, lp { topMargin = c.dp(Space.s16) })
    }
}

private const val CONTACT = "hi@askmitten.com"
// Some of what PostHog's SDK adds to every event; it also sends the device codename, screen density and a user agent, so the list stays open.
private const val DEVICE = ", along with details about your phone, like its model, Android version, language, time zone, screen size and mobile carrier"

class PrivacyScreen(app: MittenActivity) : PageScreen(app) {
    init {
        title("what leaves your phone")
        val inApp = Prefs.inApp(c)
        val ep = Endpoint.load(c)
        val host = android.net.Uri.parse(ep.base).authority ?: ep.base
        // With their own key a user's words skip Mitten's server, so no record of their tasks is kept.
        val ownKey = !inApp || !ep.proxy && ep.base == Endpoint.OPENROUTER
        val route = when {
            ownKey -> "your words go to the AI model through OpenRouter, with your own key."
            ep.proxy && ep.base == Endpoint.PROXY -> "your words go to Mitten's server, which passes them to the AI model through OpenRouter."
            ep.proxy -> "your words go to the Mitten server at $host, which passes them to the AI model through OpenRouter."
            else -> "your words go to the AI model at $host."
        }
        val records = Analytics.records(c)
        val counts = if (!Analytics.available) null else "we count things like setup steps, tasks run, approvals and crashes, with PostHog in the EU$DEVICE, so we can see what " +
            "breaks and fix it. the counts never include the words of your tasks, messages or screen"
        val stopped = listOfNotNull("task records".takeIf { records }, "counts".takeIf { counts != null }).joinToString(" or ")
        val state = if (Analytics.shared) "“share usage stats” is on, so this is what we keep." else "“share usage stats” is off, so from when you " +
            "turned it off we keep no $stopped." + (if (!records) "" else " task records from before then are deleted within 90 days. Mitten's " +
            "server still passes your words to the AI model and counts how much you use.") + " with it on, we keep what's below."
        val kept = if (!records && counts == null) "nothing: no task records, and no counts of how you use me." else listOfNotNull(
            state,
            if (!records) null else "during the alpha, when you use Mitten's built-in AI, we keep a task record of each task or rule check: what you " +
                "asked, any text you shared with me for it, what was written in a photo you shared, the screen and notification text i read, the things you asked me to remember, and what i did. it's stored with Langfuse " +
                "in the EU and deleted within 90 days. before storing it we hide one-time codes, passwords, card numbers and any number of 4 or " +
                "more digits. that catches the usual forms, not every one, and everything else stays as i saw it. the AI model still sees the " +
                "real text, so it can do the task.",
            if (!records) null else "to share the free AI fairly, Mitten's server also counts how much each internet connection uses, under a scrambled form of the IP " +
                "address that changes every day, and deletes that count within two days. it never stores the address itself.",
            counts?.let { if (records) "$it, and they're filed under the same random id as your task records." else "during the alpha $it." },
            if (!records || !Analytics.shared) null else "turn off “share usage stats” in settings and from then on we keep no task records: Mitten's server still " +
                "passes your words to the AI model and counts how much you use, but stores none of what you asked or what i read. task records " +
                "already kept stay until they're deleted.",
            "email $CONTACT with your install id and we'll delete yours. we never sell it or use it for ads.",
        ).joinToString(" ")
        val whenever = (if (Prefs.askFirst(c)) "a matching one goes to the model to act on only after you say yes."
        else "a matching one is sent to the model right away, and i act on it without asking. turn on “ask before acting” to check each one first.") +
            (if (inApp) " a rule with a condition, like “if it's about rent”, first sends each one that matches its app, person and words to the model, masked, for a quick yes or no."
            else " rules with a condition, like “if it's about rent”, don't run with my engine: checking one needs the built-in engine.")
        listOf(
            "when you ask" to "$route text ${if (inApp && ep.proxy) "or a photo " else ""}you share with me from another app goes along with what you ask about it, and not before. " +
                (if (inApp && ep.proxy) "the photo is made smaller and goes to an AI model that reads pictures, on a host that doesn't keep it, and i keep no copy. " else "a photo isn't sent: i can't read one in this setup. ") +
                "while i work i read the screens of the apps i open for you, and your recent notifications when a task needs them, and send that text too, so the model can choose the next step. the things you asked me to remember go along with every task.",
            "what we keep during the alpha" to kept,
            "apps i stay out of" to "you can pick apps in settings that i don't open, look at or read notifications from, even in the middle of a task. the list stays on this phone. the model is told how many apps are on it and when a task runs into one, never a name you didn't say yourself. " +
                "i may still read what those apps show in other places, like the home screen, the notification shade or a widget. if your phone app is on the list, i still notice that a call is on, so i don't talk over it, and " +
                "if you let me find your recorded calls, i still pick up the ones with a client's name on the file.",
            "your contacts" to "if you let me, i look up the person you name, like “text Kenji”, in the contacts on this phone. only the names and numbers that match go to the model with that task. i never send your whole list, and i don't change it.",
            "your calendar" to "if you let me, i read the calendars on this phone when a task needs them, like “am i free Friday?”. the names, times and places of the events on the days i look at, and your calendars' names (often your email address), go to the model with that task. i don't read who else is invited or an event's notes, and reading changes nothing.",
            "chats you give me" to "you can share a chat with me, or ask me to set someone up as a client; then i export their WhatsApp chat for you. i keep the whole chat on this phone, without its photos and files, even if you later clear it in WhatsApp. it isn't backed up or copied to a new phone. to find what's pending, its latest messages, up to ${ClientNotes.RECENT}, go " +
                (if (ep.ours) "through Mitten's server to an AI model" else "to an AI model through OpenRouter, with your own key") + " each time the chat comes in, and again when you ask me to look again." +
                (if (ep.ours) " i ask the server to keep no record of them, whether “share usage stats” is on or off." else "") +
                (if (records && Analytics.shared) " when i do the export, the messages on the screen are part of that task's record." else "") +
                " when you ask me about a client, what their page says goes to the AI model too, so it can answer." +
                (if (ep.ours) " from the moment i read a page, i ask the server to keep nothing more of that task." else "") +
                (if (records && Analytics.shared) " what came before that, like your question, can be in its record." else "") +
                " the last button on a client's page, like “delete Mei's page”, deletes from this phone the page, the chat, what's pending, the words of your calls with them and my answers from their page.",
            "when you talk" to "your phone's voice typing turns your voice into words. on most phones that is Google's.",
            "recorded calls" to "if you let me find your recorded calls, i pick up the recording by myself when a call with one of your clients ends. i never open calls with anyone else, unless you share one with me. its sound goes through Mitten's server to an AI model that writes out what was said. " +
                "if the recording is named after a person, that name goes too, so it's spelled right. once i know which client it was, the words and that client's name go to an AI model again, to find what's pending" +
                (if (ep.ours) ", and i ask the server to keep no record of them" else "") + ". i keep the words on this phone, not the sound.",
            "“whenever…” rules" to "i read notifications from the app you chose, or from every app if you said any app. $whenever",
            "new versions" to "when you open me, at most once a day, i ask askmitten.com which version is the newest. i send no id and nothing from your phone. like any request, it comes from your IP address, and our host's logs can keep that for up to 7 days.",
            "what stays here" to (if (inApp) "your one-time tasks, routines and rules, and your settings stay on this phone." else "your one-time tasks, routines and rules, your settings and the pairing with my engine stay on this phone.") +
                " so do the things you asked me to remember, and activity: what you asked, what i did and how it ended, for your last ${RunLog.MAX} tasks. clear it from the activity page." +
                (if (inApp) "" else " my engine keeps short notes of the same tasks.") + " none of it is backed up or copied to a new phone.",
            "turning it off" to "turn off “see and tap the screen” and i can't read or touch anything. stop any task with stop. delete a one-time task, routine or rule from its page." +
                when {
                    counts != null && records -> " turn off “share usage stats” and from then on we stop counting and keep no task records."
                    counts != null -> " turn off “share usage stats” and from then on we stop counting."
                    records -> " turn off “share usage stats” and from then on we keep no task records."
                    else -> ""
                },
        ).forEach { (head, text) ->
            body.addView(c.section(head))
            body.addView(c.text(c.texts.row, text).apply { setPadding(c.dp(Space.s4), 0, c.dp(Space.s4), 0) })
        }
    }
}
