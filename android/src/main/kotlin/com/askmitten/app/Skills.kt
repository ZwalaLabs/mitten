package com.askmitten.app

import android.content.Context
import android.os.Build
import java.util.Locale

object Skills {
    const val BASICS = "android-basics"
    const val NOT_ON = "Mitten has no notes on that app; `phone apps` marks the ones it has with ★. Carry on without them."

    private const val MAX_UP_FRONT = 2
    private const val PREFS = "skills"
    private const val REMOVED = "skills.removed"
    private const val ADDED = "skills.added"

    class Skill(val name: String, val description: String, val meta: Map<String, String>, val body: String) {
        fun list(key: String) = meta[key].orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }

        fun card() = "# Skill: $name\n\n$description\n\n$body"

        val packages get() = list("packages")
        val covers get() = list("covers")
        val verifiedOn get() = meta["verified-on"].orEmpty()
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

    // The one installed edition of a card's app, such as WhatsApp Business for the whatsapp card when its label is "WA Business". Only a
    // package under the card's first one is an edition: YT Music, also on the youtube card, is a sibling app, never opened for "YouTube".
    fun appFor(ctx: Context, name: String): String? = catalogue(ctx).firstOrNull { it.name.equals(name.trim(), ignoreCase = true) && it.name != BASICS }
        ?.packages?.let { p -> p.filter { it == p.first() || it.startsWith(p.first() + ".") } }?.filter { installed(ctx, it) }?.singleOrNull()

    // A disabled app can't be opened, so its card isn't on (Chrome and Google Photos are disabled on the Oppo test phone).
    private fun installed(ctx: Context, pkg: String) = runCatching { ctx.packageManager.getApplicationInfo(pkg, 0).enabled }.getOrDefault(false)

    fun label(ctx: Context, pkg: String): String = runCatching {
        val pm = ctx.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    fun romFits(s: Skill) = romFits(s.meta["rom"], Build.MANUFACTURER, ::prop)

    // `stock` cards describe the Pixel UI, so phones whose maker ships its own Settings and Messages never get them.
    private val SKINNED = setOf(
        "oppo", "realme", "oneplus", "samsung", "xiaomi", "redmi", "poco", "vivo", "iqoo", "huawei", "honor", "meizu",
        "tecno", "infinix", "itel", "transsion", "zte", "nubia", "lge", "lg", "lenovo",
    )

    private val SKIN_PROPS = listOf(
        "ro.build.version.opporom", "ro.build.version.oplusrom", "ro.build.version.emui", "ro.build.version.magic",
        "ro.miui.ui.version.name", "ro.mi.os.version.name", "ro.vivo.os.version", "ro.build.version.oneui",
    )

    // Makers report names such as "INFINIX MOBILITY LIMITED", so only the first word counts.
    private fun makerWord(maker: String) = maker.lowercase(Locale.ROOT).split(Regex("[^a-z0-9]+")).firstOrNull { it.isNotEmpty() }.orEmpty()

    fun romFits(rom: String?, maker: String, prop: (String) -> String = { "" }): Boolean = when (rom) {
        "stock" -> makerWord(maker) !in SKINNED && SKIN_PROPS.none { prop(it).isNotEmpty() }
        else -> true
    }

    private fun prop(key: String): String = runCatching {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, key) as String
    }.getOrDefault("")

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // Only removals are stored, so a catalogue skill for an installed app is on from the start, new ones included.
    @Synchronized
    private fun removedIds(ctx: Context): MutableSet<String> {
        val p = prefs(ctx)
        if (!p.contains(REMOVED)) migrate(ctx)
        // getStringSet's set must not be changed in place, so every caller gets a copy.
        return HashSet(p.getStringSet(REMOVED, emptySet()).orEmpty())
    }

    // Older builds stored only additions, so a skill that was off then may have been removed: it stays off, and what was added stays on.
    private fun migrate(ctx: Context) {
        val p = prefs(ctx)
        val off = if (!p.contains(ADDED)) emptySet() else {
            val added = p.getStringSet(ADDED, emptySet()).orEmpty()
            catalogue(ctx).filter { it.name !in added && installedPackage(ctx, it) != null }.map { it.name }.toSet()
        }
        // The old keys stay, so an older build installed over this one still finds what was added.
        p.edit().putStringSet(REMOVED, HashSet(off)).apply()
    }

    fun add(ctx: Context, name: String) {
        prefs(ctx).edit().putStringSet(REMOVED, removedIds(ctx).apply { remove(name) }).apply()
        stars = null
    }

    fun remove(ctx: Context, name: String) {
        prefs(ctx).edit().putStringSet(REMOVED, removedIds(ctx).apply { add(name) }).apply()
        stars = null
    }

    // Package to the name of the card that is on for it, over every package a card lists (YT Music gets the youtube card). Kept
    // between screens, since the screen header asks on every one and on() reads every card; each run's start rebuilds it.
    @Volatile
    private var stars: Map<String, String>? = null

    fun fresh() {
        stars = null
    }

    fun star(ctx: Context, pkg: String): String? = (stars ?: LinkedHashMap<String, String>().also { m ->
        for ((s, _) in on(ctx)) for (p in s.packages) m.putIfAbsent(p, s.name)
        stars = m
    })[pkg]

    private fun installedSkills(ctx: Context) = catalogue(ctx).mapNotNull { s -> installedPackage(ctx, s)?.let { s to it } }

    fun on(ctx: Context): List<Pair<Skill, String>> {
        val off = removedIds(ctx)
        return installedSkills(ctx).filter { it.first.name !in off }
    }

    fun removed(ctx: Context): List<Pair<Skill, String>> {
        val off = removedIds(ctx)
        return installedSkills(ctx).filter { it.first.name in off }
    }

    // The agent never learns which skills exist but are off.
    fun card(ctx: Context, key: String): String {
        val k = key.trim()
        if (k.equals(BASICS, ignoreCase = true)) return basics(ctx).card()
        return find(ctx, k)?.first?.card() ?: NOT_ON
    }

    fun appOf(ctx: Context, key: String): String? = find(ctx, key.trim())?.second

    private fun find(ctx: Context, k: String) = on(ctx).firstOrNull { (s, _) -> s.name.equals(k, ignoreCase = true) || s.packages.any { it.equals(k, ignoreCase = true) } }

    // The cards a run starts with, which saves it a turn: those for the apps the user's words name, in the order named.
    fun upFront(ctx: Context, task: String, on: List<Pair<Skill, String>> = on(ctx)): List<Skill> =
        on.mapNotNull { (s, pkg) -> named(task, label(ctx, pkg), s.name)?.let { it to s } }.sortedBy { it.first }.map { it.second }.take(MAX_UP_FRONT)

    // Labels match in case ("my photos", "7 o'clock" aren't apps) except at a sentence start, which keyboards capitalise; card names in any case.
    private fun named(task: String, label: String, card: String): Int? {
        val edge = "[\\p{L}\\p{N}@]"
        val byCard = Regex("(?<!$edge)(?i:${Regex.escape(card)})(?!$edge)").find(task)?.range?.first
        val capOnly = label.drop(1) == label.drop(1).lowercase()
        val byLabel = Regex("(?<!$edge)${Regex.escape(label)}(?!$edge)").findAll(task).map { it.range.first }
            .firstOrNull { at -> !capOnly || task.substring(0, at).trimEnd().lastOrNull()?.let { it !in ".!?" } == true }
        return listOfNotNull(byCard, byLabel).minOrNull()
    }

    // AGENTS.md holds what is true for both engines; the short note after it says how this one runs commands.
    fun brief(ctx: Context, inApp: Boolean = false): String {
        val askFirst = Prefs.askFirst(ctx)
        // Swapped rather than appended: a model given both sets of rules follows the first.
        val both = read(ctx, "agent/AGENTS.md").trim() + "\n\n" + read(ctx, if (inApp) "agent/app.md" else "agent/termux.md").trim()
        val agents = ACT.replace(both) {
            if (!askFirst) it.groupValues[1] else it.groups[2]?.value ?: read(ctx, "agent/ask-first.md").trim()
        }
        val rules = speech(agents, Features.SPEECH).trim()
        return compose(rules, basics(ctx), Memory.load(ctx))
    }

    // AGENTS.md's (and the engine note's) wording for acting without asking, `<!-- act -->A<!-- ask -->B<!-- /act -->`. With "ask before acting" on, B is
    // used, or agent/ask-first.md for a block with no B. The newline after a closing marker stays, or the next bullet would join
    // the line. scripts/check-prompt.js applies the same swap.
    private val ACT = Regex("<!-- act -->\n?(.*?)(?:<!-- ask -->\n?(.*?))?<!-- /act -->", RegexOption.DOT_MATCHES_ALL)

    // Whole lines about spoken answers, `<!-- speech -->…<!-- /speech -->`: kept without the markers while Features.SPEECH is
    // on, gone with their newline while it is off. scripts/check-prompt.js applies the same.
    private val SPEECH = Regex("<!-- speech -->(.*?)<!-- /speech -->(\n?)", RegexOption.DOT_MATCHES_ALL)

    fun speech(text: String, on: Boolean) = SPEECH.replace(text) { if (on) it.groupValues[1] + it.groupValues[2] else "" }

    // No list of apps or cards: the brief is the same size on every phone. The agent finds apps with `phone apps` and a card by the
    // ★ there or on a screen's first line; an index here was trimmed to fit and dropped apps silently (issue #345).
    fun compose(agents: String, basics: Skill, memories: List<Memory.Item> = emptyList()): String =
        (listOf(agents.trim(), basics.card()) + listOfNotNull(Memory.block(memories).takeIf { it.isNotEmpty() })).joinToString("\n\n")

    private fun read(ctx: Context, path: String) = ctx.assets.open(path).bufferedReader().use { it.readText() }
}
