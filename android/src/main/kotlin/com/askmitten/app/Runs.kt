package com.askmitten.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors

// Stored by name in runs.json, and Runs.parse drops an entry whose source it can't read: add names, never rename one.
// ROUTINE meant any schedule before ONCE existed, so an old one-time run still reads as a routine.
enum class RunSource { USER, ONCE, ROUTINE, RULE }

enum class RunOutcome { DONE, DIDNT_FINISH, STOPPED, MISSED }

data class RunStep(val text: String, val asked: Boolean = false, val at: Long = 0)

// One entry of the activity log. An open entry (no end) is a run still going in process `proc`.
data class RunEntry(
    val id: String,
    val task: String,
    val source: RunSource,
    // The schedule's id for a one-time task's or routine's run; null otherwise.
    val schedule: String?,
    val start: Long,
    val end: Long? = null,
    val outcome: RunOutcome? = null,
    val result: String = "",
    // Null when the steps were not kept, as for a missed one-time task or routine.
    val steps: List<RunStep>? = emptyList(),
    val proc: String = "",
    // The clients whose pages it read.
    val clients: List<String> = emptyList(),
)

// The log's rules, kept free of Android so they can be unit tested.
object RunLog {
    const val MAX = 50
    const val MAX_STEPS = 40
    const val MAX_TEXT = 200
    const val MAX_RESULT = 1500
    const val LOST = "i lost track of this task when the app restarted."

    fun add(list: List<RunEntry>, e: RunEntry): List<RunEntry> = (listOf(e) + list.filter { it.id != e.id }).sortedByDescending { it.start }.take(MAX)

    fun update(list: List<RunEntry>, id: String, f: (RunEntry) -> RunEntry) = list.map { if (it.id == id) f(it) else it }

    fun step(e: RunEntry, s: RunStep): RunEntry {
        val steps = e.steps ?: return e
        val t = s.copy(text = s.text.trim().take(MAX_TEXT))
        if (t.text.isEmpty() || (!t.asked && steps.lastOrNull()?.text == t.text)) return e
        return e.copy(steps = cap(steps + t))
    }

    // What you said yes or no to always stays; past that, the end of a run says the most, so the oldest plain steps go first.
    fun cap(steps: List<RunStep>): List<RunStep> {
        var drop = steps.size - MAX_STEPS
        if (drop <= 0) return steps
        val kept = steps.filter { s -> s.asked || drop-- <= 0 }
        return kept.takeLast(MAX_STEPS)
    }

    // A run reports once; only an entry still open, or one the repair closed for it, takes the real ending.
    fun finish(e: RunEntry, outcome: RunOutcome, result: String, end: Long) =
        if (e.end != null && e.result != LOST) e else e.copy(end = end, outcome = outcome, result = result.take(MAX_RESULT))

    // An entry left open by a process that died, or by a run that is no longer the live one, did not finish.
    // It ends at its last known step, so it neither looks fresh nor keeps growing.
    // `only` limits it to entries an earlier read already judged lost.
    fun repair(list: List<RunEntry>, proc: String, live: String?, only: Set<String>? = null): List<RunEntry> = list.map {
        if (it.end == null && (it.proc != proc || it.id != live) && (only == null || it.id in only)) {
            val end = it.steps?.lastOrNull()?.at?.takeIf { at -> at > 0 } ?: it.start
            it.copy(end = end, outcome = RunOutcome.DIDNT_FINISH, result = it.result.ifEmpty { LOST })
        } else it
    }

    // Only ** and *: underscores belong to file names, links and handles far more often than to emphasis.
    private val strong = Regex("""(?<![\w*@])\*\*(?=\S)([^\n]+?)(?<=\S)\*\*(?![\w*])""")
    private val em = Regex("""(?<![\w*@])\*(?=\S)([^*\n]+?)(?<=\S)\*(?![\w*])""")
    private val kept = Regex("""`([^`\n]+)`|(?:https?://|www\.)[^\s*]+""")
    private val bullet = Regex("""^([ \t]*)[-*+][ \t]+""", RegexOption.MULTILINE)
    private val heading = Regex("""^[ \t]*#{1,6}[ \t]+(?=\D)""", RegexOption.MULTILINE)

    // Models answer in Markdown even when asked not to, and every place an answer shows is plain text.
    fun plain(s: String): String {
        val text = s.replace(heading, "").replace(bullet, "$1• ")
        val out = StringBuilder()
        var at = 0
        fun loose(end: Int) = out.append(text.substring(at, end).replace(strong, "$1").replace(em, "$1"))
        for (m in kept.findAll(text)) {
            loose(m.range.first)
            out.append(m.groups[1]?.value ?: m.value)
            at = m.range.last + 1
        }
        loose(text.length)
        return out.toString().trim()
    }

    // A one-time task leaves its list once it has run, so only one the user deleted counts as gone.
    // Rule runs keep no id, so a rule is matched by its task, as the sheet does.
    fun deleted(e: RunEntry, gone: Collection<String>, rules: Collection<String>) = when (e.source) {
        RunSource.ONCE, RunSource.ROUTINE -> "schedule:${e.schedule}" in gone
        RunSource.RULE -> "rule:${e.task}" in gone && e.task !in rules
        RunSource.USER -> false
    }

    fun addGone(gone: List<String>, key: String, max: Int = 20) = (gone - key + key).takeLast(max)

    fun firstSentence(s: String, max: Int = 80): String {
        val line = s.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        val end = Regex("[.!?](\\s|$)").find(line)?.range?.first?.plus(1) ?: line.length
        val cut = line.substring(0, end).trim()
        return if (cut.length <= max) cut else cut.take(max - 1).trimEnd() + "…"
    }
}

// The activity log in filesDir. Writes run one at a time on its own thread, so callers that hold Agent's or the scheduler's lock only queue them.
object Runs {
    private const val FILE = "runs.json"
    // Marks entries opened by this process; after a restart they can't still be running.
    private val proc = UUID.randomUUID().toString()
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var cache: List<RunEntry>? = null

    // The current run stays open even between its end and the write that closes it.
    fun list(ctx: Context): List<RunEntry> {
        val l = synchronized(this) { load(ctx) }
        // Read after the snapshot: a run's id is set before its entry is queued, so an entry in the snapshot is never newer than this.
        val fixed = RunLog.repair(l, proc, Agent.logId)
        val lost = fixed.indices.filter { l[it].end == null && fixed[it].end != null }.map { fixed[it].id }.toSet()
        if (lost.isNotEmpty()) write(ctx, notify = false) { RunLog.repair(it, proc, Agent.logId, lost) }
        return fixed
    }

    fun warm(context: Context) {
        val ctx = context.applicationContext
        io.execute { synchronized(this) { load(ctx) } }
    }

    fun find(ctx: Context, id: String) = list(ctx).firstOrNull { it.id == id }

    fun open(ctx: Context, id: String, task: String, source: RunSource, schedule: String?, start: Long) =
        write(ctx) { RunLog.add(it, RunEntry(id, task, source, schedule, start, proc = proc)) }

    fun step(ctx: Context, id: String, text: String, asked: Boolean = false) {
        val at = System.currentTimeMillis()
        write(ctx) { l -> RunLog.update(l, id) { RunLog.step(it, RunStep(text, asked, at)) } }
    }

    fun close(ctx: Context, id: String, outcome: RunOutcome, result: String) =
        write(ctx) { l -> RunLog.update(l, id) { RunLog.finish(it, outcome, result, System.currentTimeMillis()) } }

    fun missed(ctx: Context, source: RunSource, schedule: String, task: String, result: String) {
        val now = System.currentTimeMillis()
        write(ctx) { RunLog.add(it, RunEntry("m$now-$schedule", task, source, schedule, now, now, RunOutcome.MISSED, result.take(RunLog.MAX_RESULT), null, proc)) }
    }

    fun about(ctx: Context, id: String, clients: List<String>) = write(ctx) { l -> RunLog.update(l, id) { it.copy(clients = (it.clients + clients).distinct()) } }

    fun drop(ctx: Context, id: String) = write(ctx) { l -> l.filter { it.id != id } }

    // Their page was deleted, and these answers were read from it.
    fun forget(ctx: Context, client: String) = write(ctx) { l -> l.filter { client !in it.clients } }

    fun clear(ctx: Context) = write(ctx) { l -> l.filter { it.end == null } }

    private fun write(context: Context, notify: Boolean = true, f: (List<RunEntry>) -> List<RunEntry>) {
        val ctx = context.applicationContext
        // The one io thread keeps writes in order, so the file is written outside the lock the main thread reads under.
        io.execute {
            val l = synchronized(this) { f(load(ctx)).also { cache = it } }
            save(ctx, l)
            if (notify) main.post { Agent.onChange?.invoke() }
        }
    }

    private fun load(ctx: Context): List<RunEntry> {
        cache?.let { return it }
        val f = File(ctx.filesDir, FILE)
        val l = runCatching { if (f.isFile) parse(f.readText()) else emptyList() }.getOrElse {
            Log.w("mitten", "activity log unreadable: $it")
            emptyList()
        }
        cache = l
        return l
    }

    private fun save(ctx: Context, l: List<RunEntry>) {
        val tmp = File(ctx.filesDir, "$FILE.tmp")
        runCatching {
            tmp.writeText(JSONArray(l.map(::json)).toString())
            // A rename is atomic, so a process killed mid-write leaves the old log, not half a file.
            if (!tmp.renameTo(File(ctx.filesDir, FILE))) error("rename failed")
        }.onFailure { Log.w("mitten", "activity log not saved: $it") }
    }

    private fun json(e: RunEntry) = JSONObject().apply {
        put("id", e.id)
        put("task", e.task)
        put("source", e.source.name)
        e.schedule?.let { put("schedule", it) }
        put("start", e.start)
        e.end?.let { put("end", it) }
        e.outcome?.let { put("outcome", it.name) }
        put("result", e.result)
        e.steps?.let { s -> put("steps", JSONArray(s.map { JSONObject().put("t", it.text).put("a", it.asked).put("w", it.at) })) }
        put("proc", e.proc)
        if (e.clients.isNotEmpty()) put("clients", JSONArray(e.clients))
    }

    private fun parse(text: String): List<RunEntry> {
        val a = JSONArray(text)
        return (0 until a.length()).mapNotNull { i ->
            runCatching {
                val o = a.getJSONObject(i)
                RunEntry(
                    o.getString("id"), o.getString("task"), RunSource.valueOf(o.getString("source")),
                    // Entries written before the rename keep the schedule's id under "routine".
                    o.optString("schedule").ifEmpty { o.optString("routine") }.ifEmpty { null }, o.getLong("start"),
                    if (o.has("end")) o.getLong("end") else null,
                    o.optString("outcome").ifEmpty { null }?.let { RunOutcome.valueOf(it) },
                    o.optString("result"),
                    o.optJSONArray("steps")?.let { s -> (0 until s.length()).map { j -> s.getJSONObject(j).let { RunStep(it.getString("t"), it.optBoolean("a"), it.optLong("w")) } } },
                    o.optString("proc"),
                    o.optJSONArray("clients")?.let { c -> (0 until c.length()).map(c::getString) }.orEmpty(),
                )
            }.getOrNull()
        }
    }
}
