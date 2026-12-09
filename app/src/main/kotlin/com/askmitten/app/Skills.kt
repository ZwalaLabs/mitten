package com.askmitten.app

import android.content.Context
import android.os.Build
import java.util.Locale

object Skills {
    const val BASICS = "android-basics"
    const val NOT_ADDED = "no such skill is added; the user can add skills in Mitten > skills"

    // AGENTS.md, the engine note and android-basics are never dropped: ~12.2k chars, ~12.8k at most (2026-12-09). The ~6.9k left
    // holds one task-matched card (up to CARD_MAX) and an index line (~110 chars) for every other added skill, all 6 others with
    // the largest card (~15.6k at worst, in ask-first mode), with ~4.2k to spare. Grow the base and added skills fall out of the index unseen, oldest added first.
    // Memories have their own budget outside CAP, so the whole brief stays under CAP + Memory.BUDGET.
    const val CAP = 19_700
    const val CARD_MAX = 2_000

    private const val PREFS = "skills"
    private const val ADDED = "skills.added"
    private const val AT = "skills.at."

    class Skill(val name: String, val description: String, val meta: Map<String, String>, val body: String) {
        fun list(key: String) = meta[key].orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }

        fun card() = "# Skill: $name\n\n$description\n\n$body"

        val packages get() = list("packages")
        val covers get() = list("covers")
        val verifiedOn get() = meta["verified-on"].orEmpty()
    }

    class Entry(val skill: Skill, val label: String, val pkg: String, val score: Int) {
        constructor(skill: Skill, label: String, pkg: String, matched: Boolean) : this(skill, label, pkg, if (matched) 1 else 0)

        val matched get() = score > 0
    }

    // Only top-level `key: value` lines and one indented `metadata:` block; cards are ours, so no YAML library.
    fun parse(text: String): Skill {
        val lines = text.replace("\r\n", "\n").lines()
        require(lines.firstOrNull()?.trim() == "---") { "no frontmatter" }
        val end = lines.drop(1).indexOfFirst { it.trim() == "---" } + 1
        require(end > 0) { "frontmatter is not closed" }
        val top = LinkedHashMap<String, String>()
        val meta = LinkedHashMap<String, String>()
        var inMeta = false
        for (line in lines.subList(1, end)) {
            if (line.isBlank()) continue
            val i = line.indexOf(':')
            require(i > 0) { "\"$line\" is not key: value" }
            val key = line.substring(0, i).trim()
            val value = line.substring(i + 1).trim()
            if (line.startsWith("  ")) {
                require(inMeta) { "\"$line\" is indented outside metadata" }
                meta[key] = value
            } else {
                inMeta = key == "metadata" && value.isEmpty()
                if (!inMeta) top[key] = value
            }
        }
        val name = top["name"].orEmpty()
        require(name.isNotEmpty()) { "no name" }
        return Skill(name, top["description"].orEmpty(), meta, lines.drop(end + 1).joinToString("\n").trim())
    }

    fun catalogue(ctx: Context): List<Skill> = ctx.assets.list("skills").orEmpty().sorted().mapNotNull { id ->
        runCatching { parse(read(ctx, "skills/$id/SKILL.md")) }.getOrNull()?.takeIf { it.name == id }
    }

    fun basics(ctx: Context) = catalogue(ctx).firstOrNull { it.name == BASICS } ?: error("$BASICS is missing from the app")

    fun installedPackage(ctx: Context, s: Skill): String? {
        if (s.name == BASICS || !romFits(s)) return null
        if (s.list("unless-installed").any { installed(ctx, it) }) return null
        return s.packages.firstOrNull { installed(ctx, it) }
    }

    private fun installed(ctx: Context, pkg: String) = runCatching { ctx.packageManager.getApplicationInfo(pkg, 0) }.isSuccess

    fun label(ctx: Context, pkg: String): String = runCatching {
        val pm = ctx.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    fun romFits(s: Skill) = romFits(s.meta["rom"], Build.MANUFACTURER, ::prop)

    private val COLOROS = setOf("oppo", "realme", "oneplus")

    // `stock` cards describe the Pixel UI, so phones whose maker ships its own Settings and Messages never get them.
    private val SKINNED = COLOROS + setOf(
        "samsung", "xiaomi", "redmi", "poco", "vivo", "iqoo", "huawei", "honor", "meizu",
        "tecno", "infinix", "itel", "transsion", "zte", "nubia", "lge", "lg", "lenovo",
    )

    private val SKIN_PROPS = listOf(
        "ro.build.version.opporom", "ro.build.version.oplusrom", "ro.build.version.emui", "ro.build.version.magic",
        "ro.miui.ui.version.name", "ro.mi.os.version.name", "ro.vivo.os.version", "ro.build.version.oneui",
    )

    // Makers report names such as "INFINIX MOBILITY LIMITED", so only the first word counts.
    private fun makerWord(maker: String) = maker.lowercase(Locale.ROOT).split(Regex("[^a-z0-9]+")).firstOrNull { it.isNotEmpty() }.orEmpty()

    fun isColorOs(maker: String, prop: (String) -> String) =
        makerWord(maker) in COLOROS || prop("ro.build.version.opporom").isNotEmpty() || prop("ro.build.version.oplusrom").isNotEmpty()

    fun romFits(rom: String?, maker: String, prop: (String) -> String = { "" }): Boolean = when (rom) {
        "coloros" -> isColorOs(maker, prop)
        "stock" -> makerWord(maker) !in SKINNED && SKIN_PROPS.none { prop(it).isNotEmpty() }
        else -> true
    }

    fun isColorOs() = isColorOs(Build.MANUFACTURER, ::prop)

    private fun prop(key: String): String = runCatching {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, key) as String
    }.getOrDefault("")

    fun colorOsVersion(): String? = if (!isColorOs()) null else prop("ro.build.version.opporom").removePrefix("V").ifEmpty { null }

    fun checkedVersion(s: Skill): String? = Regex("ColorOS ([0-9.]+)").find(s.verifiedOn)?.groupValues?.get(1)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // getStringSet's set must not be changed in place, so every caller gets a copy.
    private fun ids(ctx: Context): MutableSet<String> = HashSet(prefs(ctx).getStringSet(ADDED, emptySet()).orEmpty())

    fun isAdded(ctx: Context, name: String) = name in ids(ctx)

    fun add(ctx: Context, name: String) {
        prefs(ctx).edit().putStringSet(ADDED, ids(ctx).apply { add(name) }).putLong(AT + name, System.currentTimeMillis()).apply()
    }

    fun remove(ctx: Context, name: String) {
        prefs(ctx).edit().putStringSet(ADDED, ids(ctx).apply { remove(name) }).remove(AT + name).apply()
    }

    fun added(ctx: Context): List<Pair<Skill, String>> {
        val ids = ids(ctx)
        if (ids.isEmpty()) return emptyList()
        val byName = catalogue(ctx).associateBy { it.name }
        val p = prefs(ctx)
        val live = ids.mapNotNull { id -> byName[id]?.let { s -> installedPackage(ctx, s)?.let { s to it } } }
        val gone = ids - live.map { it.first.name }.toSet()
        if (gone.isNotEmpty()) p.edit().putStringSet(ADDED, HashSet(ids - gone)).apply { gone.forEach { remove(AT + it) } }.apply()
        return live.sortedWith(compareBy({ p.getLong(AT + it.first.name, 0L) }, { it.first.name }))
    }

    fun offered(ctx: Context): List<Pair<Skill, String>> {
        val ids = ids(ctx)
        return catalogue(ctx).filter { it.name !in ids }.mapNotNull { s -> installedPackage(ctx, s)?.let { s to it } }
    }

    // The agent never learns which skills exist but are not added.
    fun card(ctx: Context, key: String): String {
        val k = key.trim()
        if (k == BASICS) return basics(ctx).card()
        return added(ctx).firstOrNull { (s, _) -> s.name == k || k in s.packages }?.first?.card() ?: NOT_ADDED
    }

    // AGENTS.md holds what is true for both engines; the short note after it says how this one runs commands.
    fun brief(ctx: Context, inApp: Boolean = false): String {
        val task = Agent.task.lowercase(Locale.ROOT)
        val entries = added(ctx).map { (s, pkg) ->
            val label = label(ctx, pkg)
            Entry(s, label, pkg, score(task, s, label))
        }
        val askFirst = Prefs.askFirst(ctx)
        // Swapped rather than appended: a model given both sets of rules follows the first.
        val agents = ACT.replace(read(ctx, "agent/AGENTS.md")) {
            if (!askFirst) it.groupValues[1] else it.groups[2]?.value ?: read(ctx, "agent/ask-first.md").trim()
        }
        val rules = speech(agents.trim() + "\n\n" + read(ctx, if (inApp) "agent/app.md" else "agent/termux.md").trim(), Features.SPEECH).trim()
        return compose(rules, basics(ctx), entries, Memory.load(ctx))
    }

    // AGENTS.md's wording for acting without asking, `<!-- act -->A<!-- ask -->B<!-- /act -->`. With "ask before acting" on, B is
    // used, or agent/ask-first.md for a block with no B. The newline after a closing marker stays, or the next bullet would join
    // the line. scripts/check-prompt.js applies the same swap.
    private val ACT = Regex("<!-- act -->\n?(.*?)(?:<!-- ask -->\n?(.*?))?<!-- /act -->", RegexOption.DOT_MATCHES_ALL)

    // Whole lines about spoken answers, `<!-- speech -->…<!-- /speech -->`: kept without the markers while Features.SPEECH is
    // on, gone with their newline while it is off. scripts/check-prompt.js applies the same.
    private val SPEECH = Regex("<!-- speech -->(.*?)<!-- /speech -->(\n?)", RegexOption.DOT_MATCHES_ALL)

    fun speech(text: String, on: Boolean) = SPEECH.replace(text) { if (on) it.groupValues[1] + it.groupValues[2] else "" }

    // Labels that name the device rather than an app ("Phone") never count as a match.
    private val GENERIC_LABELS = setOf("phone", "mobile", "device")

    // An alias or name hit beats a label hit, and a longer hit beats a shorter one; 0 means no match.
    fun score(task: String, s: Skill, label: String): Int {
        if (task.isBlank()) return 0
        val t = task.lowercase(Locale.ROOT)
        fun hit(w: String) = w.isNotBlank() && Regex("\\b" + Regex.escape(w.lowercase(Locale.ROOT))).containsMatchIn(t)
        val named = (s.list("aliases") + s.name).filter(::hit).maxOfOrNull { 1000 + it.length }
        if (named != null) return named
        return if (label.lowercase(Locale.ROOT) !in GENERIC_LABELS && hit(label)) label.length else 0
    }

    fun matches(task: String, s: Skill, label: String) = score(task, s, label) > 0

    fun indexLine(e: Entry) = "- ${e.label} (${e.pkg}): ${e.skill.covers.joinToString(", ")}. Run `phone skill ${e.skill.name}` for details."

    // Entries come oldest added first. The best task-matched card always goes in whole. Every other added skill starts as an
    // index line and becomes a full card (best matched first) only while the index lines left still fit; index lines are dropped
    // oldest added first only when even they do not fit. Memories come last, in their own block, and are never dropped.
    fun compose(agents: String, basics: Skill, entries: List<Entry> = emptyList(), memories: List<Memory.Item> = emptyList(), cap: Int = CAP): String {
        val base = listOf(agents.trim(), basics.card()).joinToString("\n\n")
        val head = "# More skills\n\nAdded by the user but not shown in full:"
        val first = entries.filter { it.matched }.maxByOrNull { it.score }
        val full = listOfNotNull(first).toMutableList()
        val index = entries.filter { it !== first }.toMutableList()
        fun size() = base.length + full.sumOf { 2 + it.skill.card().length } +
            (if (index.isEmpty()) 0 else 2 + head.length + index.sumOf { 1 + indexLine(it).length })
        for (e in index.sortedByDescending { it.score }) {
            if (e.skill.card().length > CARD_MAX) continue
            index.remove(e)
            full += e
            if (size() > cap) {
                full.remove(e)
                index.add(e)
            }
        }
        index.sortBy { e -> entries.indexOf(e) }
        while (index.isNotEmpty() && size() > cap) index.removeAt(0)
        val parts = mutableListOf(base)
        full.forEach { parts += it.skill.card() }
        if (index.isNotEmpty()) parts += (listOf(head) + index.map(::indexLine)).joinToString("\n")
        Memory.block(memories).takeIf { it.isNotEmpty() }?.let { parts += it }
        return parts.joinToString("\n\n")
    }

    private fun read(ctx: Context, path: String) = ctx.assets.open(path).bufferedReader().use { it.readText() }
}
