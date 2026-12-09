package com.askmitten.app

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.TextView

private fun Context.basicsIcon(radius: Float) = FrameLayout(this).apply {
    background = box(Look.well, radius)
    addView(glyph(R.drawable.ic_spark, Look.ink), FrameLayout.LayoutParams(dp(Size.icon), dp(Size.icon), Gravity.CENTER))
}

// The other apps' labels follow the phone's language, not a language picked for Mitten alone.
private fun english() = android.content.res.Resources.getSystem().configuration.locales[0].language == "en"

private fun Skills.Skill.title(ctx: Context, pkg: String?) = if (name == Skills.BASICS) "android basics" else pkg?.let { Skills.label(ctx, it) } ?: name

class SkillsScreen(app: MittenActivity) : PageScreen(app) {
    private val list = c.column()
    private var drawn = ""
    private var popped: String? = null

    init {
        title("skills", "notes that help me find my way around your apps faster.")
        body.addView(list)
    }

    override fun refresh() {
        val on = Skills.on(c)
        val off = Skills.removed(c)
        val key = listOf(on.map { it.first.name }, off.map { it.first.name }, english()).toString()
        if (key == drawn) return
        drawn = key
        list.removeAllViews()
        if (!english()) list.addView(c.banner("skills are written for phones set to English. some steps may not match."), lp { topMargin = c.dp(Space.s24) })

        list.addView(c.section("i know these"))
        val basics = c.groupRow(c.basicsIcon(Radius.row), "android basics", "alarms, settings, messages and more", trailing = c.tag("built in")).apply {
            setOnClickListener { app.push(MittenActivity.Page.SKILL, Skills.BASICS) }
            pressable()
        }
        val known = listOf(basics) + on.map { (s, pkg) ->
            c.groupRow(c.appIcon(pkg, Size.round, Radius.row), s.title(c, pkg), s.covers.joinToString(", "), trailing = c.glyph(R.drawable.ic_chev, Look.soft)).apply {
                tag = s.name
                setOnClickListener { app.push(MittenActivity.Page.SKILL, s.name) }
                pressable()
            }
        }
        list.addView(c.group(known))

        // Removed skills stay listed, quietly, so one can be added back.
        if (off.isNotEmpty()) {
            list.addView(c.note("removed"), lp { topMargin = c.dp(Space.s8) })
            list.addView(c.column {
                off.forEach { (s, pkg) ->
                    val back = c.button("add back", Btn.QUIET, small = true) {
                        Skills.add(c, s.name)
                        popped = s.name
                        refresh()
                    }.apply { contentDescription = "add back ${s.title(c, pkg)}" }
                    addView(c.row {
                        gravity = Gravity.CENTER_VERTICAL
                        minimumHeight = c.dp(Size.touch)
                        setPadding(c.dp(Space.s4), 0, c.dp(Space.s4), 0)
                        addView(c.appIcon(pkg, Size.iconFeature, Radius.r8), lp(c.dp(Size.iconFeature), c.dp(Size.iconFeature)) { marginEnd = c.dp(Space.s12) })
                        addView(c.text(Type.text16, s.title(c, pkg), Look.soft), lp(0, WRAP_CONTENT, 1f))
                        addView(back, lp(WRAP_CONTENT, WRAP_CONTENT) { marginStart = c.dp(Space.s12) })
                        setOnClickListener { app.push(MittenActivity.Page.SKILL, s.name) }
                        pressable()
                    })
                }
            })
        }
        list.addView(c.note("skills are written and checked by the mitten team. without one i still work, just slower."))

        popped?.let { name ->
            popped = null
            list.findViewWithTag<View>(name)?.apply {
                alpha = 0f
                scaleX = Motion.scaleFrom
                scaleY = Motion.scaleFrom
                animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(Motion.spring).setInterpolator(Motion.spring())
            }
        }
    }
}

class SkillScreen(app: MittenActivity, private val name: String) : PageScreen(app) {
    private var drawn = ""

    override fun refresh() {
        val skill = Skills.catalogue(c).firstOrNull { it.name == name } ?: return gone()
        val basics = name == Skills.BASICS
        val pkg = if (basics) null else Skills.installedPackage(c, skill) ?: return gone()
        val added = basics || Skills.on(c).any { it.first.name == name }
        val key = listOf(added, pkg).toString()
        if (key == drawn) return
        drawn = key
        body.removeAllViews()
        val title = skill.title(c, pkg)

        body.addView(c.row {
            addView(if (pkg == null) c.basicsIcon(Radius.inner) else c.appIcon(pkg, Space.s64, Radius.inner), lp(c.dp(Space.s64), c.dp(Space.s64)) { marginEnd = c.dp(Space.s16) })
            addView(c.column {
                addView(c.text(Type.text24, title, Look.ink, Weight.strong))
                val line = when {
                    basics -> "built in · always on"
                    added -> "on · i read this when a task uses $title"
                    else -> "removed · i still use $title, just slower"
                }
                addView(c.text(Type.text14, line, Look.soft), lp { topMargin = c.dp(Space.s4) })
            }, lp(0, WRAP_CONTENT, 1f))
        }, lp { topMargin = c.dp(Space.s8) })

        body.addView(c.row {
            skill.covers.forEach { addView(c.tag(it), lp(WRAP_CONTENT, WRAP_CONTENT) { marginEnd = c.dp(Space.s8) }) }
        }.let { tags -> android.widget.HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; addView(tags) } }, lp { topMargin = c.dp(Space.s16) })

        val mine = Skills.colorOsVersion()
        val checked = Skills.checkedVersion(skill)
        if (skill.meta["rom"] == "coloros" && mine != null && checked != null && mine != checked) {
            body.addView(c.banner("checked on ColorOS $checked. yours is $mine, so some steps may not match."), lp { topMargin = c.dp(Space.s16) })
        } else if (skill.verifiedOn.isNotEmpty()) {
            body.addView(c.text(Type.text14, "checked on ${skill.verifiedOn}", Look.soft).apply { setPadding(c.dp(Space.s4), c.dp(Space.s12), c.dp(Space.s4), 0) })
        }

        body.addView(c.section("the notes i read"))
        body.addView(notes(skill.card()))

        when {
            basics -> Unit
            added -> body.addView(c.textButton("remove skill", R.drawable.ic_trash) {
                app.confirm.show("remove this skill?", "i'll still use $title, just slower. you can add it back any time.", "yes, remove it") {
                    Skills.remove(c, name)
                    refresh()
                }
            }, lp(WRAP_CONTENT, WRAP_CONTENT) { topMargin = c.dp(Space.s12) })
            else -> body.addView(c.button("add back", Btn.PRIMARY) {
                Skills.add(c, name)
                refresh()
            }, lp { topMargin = c.dp(Space.s16) })
        }
    }

    private fun notes(s: String) = TextView(c).apply {
        background = c.box(Look.well, Radius.code)
        setPadding(c.dp(Space.s16), c.dp(Space.s16), c.dp(Space.s16), c.dp(Space.s16))
        Look.type(this, Type.text12)
        typeface = Typeface.MONOSPACE
        setTextColor(Look.ink)
        setTextIsSelectable(true)
        text = s
    }

    private fun gone() {
        body.removeAllViews()
        view.post { app.back() }
    }
}
