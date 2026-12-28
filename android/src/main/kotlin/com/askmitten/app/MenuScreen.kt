package com.askmitten.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.view.View
import android.widget.Toast

class MenuScreen(app: MittenActivity) : PageScreen(app) {
    private val rows = c.column()
    private var drawn = ""

    init {
        title("menu")
        body.addView(rows, lp { topMargin = c.dp(Space.s24) })
    }

    override fun refresh() {
        val problem = Checks.problems(c).firstOrNull()
        val waiting = Agent.waiting || !Agent.running && (Agent.proposal() != null || Agent.memory() != null)
        val key = "${problem?.id}|${problem?.tag}|$waiting"
        if (key == drawn) return
        drawn = key
        rows.removeAllViews()
        problem?.let { k ->
            // A locked switch can't just be turned on; settings has the steps.
            val locked = k.id == Checks.Id.SCREEN && Checks.restrictable(c)
            val fix = k.button?.let { b -> c.button(if (locked) "show me how" else b, Btn.PRIMARY, small = true) {
                if (locked) app.push(MittenActivity.Page.SETTINGS) else k.fix?.invoke(app)
            } }
            rows.addView(c.banner("${k.tag}.", fix), lp { bottomMargin = c.dp(Space.s16) })
        }
        rows.addView(c.group(listOf(
            row(R.drawable.ic_person, "people", "what's pending, and what i know about them.") { app.push(MittenActivity.Page.PEOPLE) },
            row(R.drawable.ic_list, "activity", if (waiting) "waiting for your ok" else "what i've done lately.", waiting) { app.push(MittenActivity.Page.ACTIVITY) },
            row(R.drawable.ic_repeat, "on my own", "things i'll do without you asking.") { app.push(MittenActivity.Page.SAVED_TASKS) },
            row(R.drawable.ic_heart, "memory", "what you asked me to remember.") { app.push(MittenActivity.Page.MEMORY) },
            row(R.drawable.ic_gear, "settings", problem?.tag ?: "everything i need is on.", problem != null) { app.push(MittenActivity.Page.SETTINGS) },
            help(),
        )))
    }

    // The address is the row's line, so it can be read and typed elsewhere when no mail app answers; then it is copied too.
    private fun help() = row(R.drawable.ic_mail, "get help", "email $HELP") {
        if (runCatching { c.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:$HELP"))) }.isFailure) {
            c.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Mitten", HELP))
            // Android 13 and later confirm a copy themselves.
            if (Build.VERSION.SDK_INT < 33) Toast.makeText(c, "copied $HELP.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun row(icon: Int, title: String, line: String, warn: Boolean = false, go: () -> Unit): View =
        c.groupRow(c.lead(icon, Look.well, Look.ink), title, line, if (warn) Look.ember else Look.soft, c.glyph(R.drawable.ic_chev, Look.soft)).apply {
            setOnClickListener { go() }
            pressable()
        }
}

const val HELP = "hi@askmitten.com"
