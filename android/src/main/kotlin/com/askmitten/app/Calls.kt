package com.askmitten.app

import android.content.Context
import android.os.PowerManager
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

// One turn of speech, its times in milliseconds from the start of the call.
data class Said(val start: Long, val end: Long, val speaker: Int, val text: String)

// said is null until the part is written out. Each part numbers its speakers from 0 on its own, so speaker 0 here may be speaker 1 in the next.
data class CallPart(val start: Long, val said: List<Said>?)

// client: whose page it is on, null while it is nobody's. me: the speakers who are the user, null until that is known. answer: what
// the model found in it, kept as it came so that another me needs no second call. both: the user says one voice here is two people. at: when the call began, null when nothing says; added: when it came in.
data class Call(val id: String, val file: String, val who: String?, val client: String?, val at: Long?, val added: Long, val ms: Long, val parts: List<CallPart>, val me: Set<Int>? = null, val answer: String? = null, val both: Boolean = false) {
    val whole get() = parts.all { it.said != null }
    val said get() = parts.flatMap { it.said.orEmpty() }
    val speakers get() = said.map { it.speaker }.distinct()
    val began get() = at ?: added
}

// Recorded calls written out, one call-ID.json each in filesDir. The sound itself is never kept.
object Calls {
    const val MAX_MS = 10 * 60_000L
    private const val TOO_LONG = "this call is over 10 minutes. i can only take shorter ones for now."
    const val EMPTY = "there's nothing on this recording."
    private const val UNREADABLE = "i can't open this recording. it may be damaged, or in a format i don't know."
    // Trying again can't help these.
    val FINAL = setOf(TOO_LONG, EMPTY, UNREADABLE)
    // Two parts, each sent twice at worst.
    private const val LOCK_MS = 8 * 60_000L
    // Some phones have no data during a call, and it takes a while to come back.
    private const val OFFLINE_WAIT_MS = 20_000L
    private val adding = Any()

    private var cache: List<Call>? = null

    fun list(ctx: Context): List<Call> = synchronized(this) {
        cache ?: ctx.filesDir.listFiles { f -> f.name.startsWith("call-") && f.name.endsWith(".json") }.orEmpty().mapNotNull(::load).sortedByDescending { it.began }.also { cache = it }
    }

    fun find(ctx: Context, id: String) = list(ctx).firstOrNull { it.id == id }

    // Those whose client nobody has named yet.
    fun unclaimed(ctx: Context) = list(ctx).filter { it.client == null && it.whole }

    // Null when it is gone or couldn't be kept.
    fun change(ctx: Context, id: String, how: (Call) -> Call): Call? = synchronized(this) {
        runCatching { find(ctx, id)?.let(how)?.also { save(ctx, it) } }.onFailure { Log.w("mitten", "a call wasn't kept: ${it.javaClass.simpleName}") }.getOrNull()
    }

    fun forget(ctx: Context, id: String) = synchronized(this) {
        file(ctx, id).delete()
        cache = list(ctx).filter { it.id != id }
    }

    private fun file(ctx: Context, id: String) = File(ctx.filesDir, "call-$id.json")

    // Writes a recording out and keeps it; blocks, so never on the main thread. Null once the whole call is kept, else what to tell the user.
    // Adding the same recording again sends only the parts still missing.
    // then: gets the whole call.
    fun add(ctx: Context, r: Recording, then: (Call) -> Unit = {}): String? = synchronized(adding) {
        if (r.ms > MAX_MS) return TOO_LONG
        val dir = File(ctx.cacheDir, "call")
        val lock = ctx.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mitten:call").apply { acquire(LOCK_MS) }
        try {
            dir.deleteRecursively()
            dir.mkdirs()
            val source = File(dir, "source")
            // The sound names the call, so a recording shared twice, or found and shared, is one call.
            val id = copy(ctx.contentResolver.openInputStream(r.uri) ?: return UNREADABLE, source)
            val old = find(ctx, id)
            if (old?.whole == true) return null.also { then(old) }
            val ms = CallAudio.length(source) ?: return UNREADABLE
            if (ms > MAX_MS) return TOO_LONG
            if (CallFile.empty(source.length(), ms)) return EMPTY
            val parts = CallAudio.parts(source, dir)
            var call = old?.takeIf { it.parts.size == parts.size } ?: Call(id, r.file, r.who, r.who?.let { Clients.of(ctx, it) }?.id, r.at, System.currentTimeMillis(), ms, parts.map { CallPart(it.start, null) })
            parts.forEachIndexed { i, p ->
                if (call.parts[i].said != null) return@forEachIndexed
                fun send() = Endpoint.transcribe(ctx, p.file.readBytes(), p.format, listOfNotNull(r.who?.takeUnless(Contacts::isNumber)))
                var sent = send()
                if (sent.second == Endpoint.OFFLINE) {
                    Thread.sleep(OFFLINE_WAIT_MS)
                    sent = send()
                }
                val (answer, trouble) = sent
                if (answer == null) return trouble
                call = call.copy(parts = call.parts.toMutableList().also { it[i] = CallPart(p.start, said(answer, p.start)) })
                // Ringing nobody answered, or a muted line.
                if (call.whole && call.said.isEmpty()) return EMPTY.also { forget(ctx, id) }
                save(ctx, call)
            }
            then(call)
            return null
        } catch (e: Exception) {
            Log.w("mitten", "couldn't add a recorded call", e)
            return UNREADABLE
        } finally {
            dir.deleteRecursively()
            if (lock.isHeld) lock.release()
        }
    }

    private fun copy(from: InputStream, to: File): String {
        val hash = MessageDigest.getInstance("SHA-256")
        from.use { i -> java.security.DigestOutputStream(to.outputStream(), hash).use { i.copyTo(it) } }
        return hash.digest().take(8).joinToString("") { "%02x".format(it) }
    }

    private fun said(o: JSONObject, start: Long) = o.getJSONArray("segments").let { a ->
        (0 until a.length()).map { i ->
            a.getJSONObject(i).let { Said(start + (it.getDouble("start") * 1000).toLong(), start + (it.getDouble("end") * 1000).toLong(), it.getInt("speaker"), it.getString("text")) }
        }
    }

    private fun save(ctx: Context, c: Call) = synchronized(this) {
        val file = file(ctx, c.id)
        val tmp = File(file.path + ".tmp")
        tmp.writeText(json(c).toString())
        // A rename is atomic, so a process killed mid-write leaves the old call, not half a file.
        if (!tmp.renameTo(file)) error("rename failed")
        cache = (list(ctx).filter { it.id != c.id } + c).sortedByDescending { it.began }
    }

    private fun json(c: Call) = JSONObject().apply {
        put("id", c.id)
        put("file", c.file)
        c.who?.let { put("who", it) }
        c.client?.let { put("client", it) }
        c.at?.let { put("at", it) }
        c.me?.let { put("me", JSONArray(it)) }
        c.answer?.let { put("answer", it) }
        if (c.both) put("both", true)
        put("added", c.added)
        put("ms", c.ms)
        put("parts", JSONArray(c.parts.map { p ->
            JSONObject().put("start", p.start).apply {
                p.said?.let { l -> put("said", JSONArray(l.map { JSONObject().put("start", it.start).put("end", it.end).put("speaker", it.speaker).put("text", it.text) })) }
            }
        }))
    }

    private fun load(file: File): Call? = runCatching {
        val o = JSONObject(file.readText())
        val parts = o.getJSONArray("parts")
        Call(
            o.getString("id"), o.getString("file"), o.optString("who").ifEmpty { null }, o.optString("client").ifEmpty { null }, if (o.has("at")) o.getLong("at") else null, o.getLong("added"), o.getLong("ms"),
            (0 until parts.length()).map { i ->
                val p = parts.getJSONObject(i)
                CallPart(p.getLong("start"), p.optJSONArray("said")?.let { a ->
                    (0 until a.length()).map { j -> a.getJSONObject(j).let { Said(it.getLong("start"), it.getLong("end"), it.getInt("speaker"), it.getString("text")) } }
                })
            },
            o.optJSONArray("me")?.let { a -> (0 until a.length()).map(a::getInt).toSet() }, o.optString("answer").ifEmpty { null }, o.optBoolean("both"),
        )
    }.onFailure { Log.w("mitten", "a written-out call is unreadable: $it") }.getOrNull()
}
