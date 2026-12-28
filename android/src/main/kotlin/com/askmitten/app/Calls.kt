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

// at: when the call began, null when nothing says; added: when it came in.
data class Call(val id: String, val file: String, val who: String?, val at: Long?, val added: Long, val ms: Long, val said: List<Said>)

// Recorded calls written out, one call-ID.json each in filesDir. The sound itself is never kept.
object Calls {
    // Known gap: in tests (December 2026) the speech service told two voices apart in calls up to 470 s, but mixed them up for minutes at a time in ones over 500 s.
    const val MAX_MS = 10 * 60_000L
    private const val TOO_LONG = "this call is over 10 minutes. i can only take shorter ones for now."
    const val EMPTY = "there's nothing on this recording."
    private const val UNREADABLE = "i can't open this recording. it may be damaged, or in a format i don't know."
    // Trying again can't help these.
    val FINAL = setOf(TOO_LONG, EMPTY, UNREADABLE)
    // Converting it, and sending it twice at worst.
    private const val LOCK_MS = 8 * 60_000L
    // Some phones have no data during a call, and it takes a while to come back.
    private const val OFFLINE_WAIT_MS = 20_000L
    private val adding = Any()

    fun list(ctx: Context): List<Call> =
        ctx.filesDir.listFiles { f -> f.name.startsWith("call-") && f.name.endsWith(".json") }.orEmpty().mapNotNull(::load).sortedByDescending { it.at ?: it.added }

    // Writes a recording out and keeps it; blocks, so never on the main thread. Null once the whole call is kept, else what to tell the user.
    // A recording already written out is not sent again.
    fun add(ctx: Context, r: Recording): String? = synchronized(adding) {
        if (r.ms > MAX_MS) return TOO_LONG
        val dir = File(ctx.cacheDir, "call")
        val lock = ctx.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mitten:call").apply { acquire(LOCK_MS) }
        try {
            dir.deleteRecursively()
            dir.mkdirs()
            val source = File(dir, "source")
            // The sound names the call, so a recording shared twice, or found and shared, is one call.
            val id = copy(runCatching { ctx.contentResolver.openInputStream(r.uri) }.getOrNull() ?: return UNREADABLE, source)
            val file = File(ctx.filesDir, "call-$id.json")
            if (load(file) != null) return null
            val ms = CallAudio.length(source) ?: return UNREADABLE
            if (ms > MAX_MS) return TOO_LONG
            if (CallFile.empty(source.length(), ms)) return EMPTY
            val sound = File(dir, "sound.ogg")
            if (!CallAudio.convert(source, sound, MAX_MS)) return TOO_LONG
            fun send() = Endpoint.transcribe(ctx, sound.readBytes(), listOfNotNull(r.who?.takeUnless(Contacts::isNumber)))
            var sent = send()
            if (sent.second == Endpoint.OFFLINE) {
                Thread.sleep(OFFLINE_WAIT_MS)
                sent = send()
            }
            val (answer, trouble) = sent
            if (answer == null) return trouble
            save(file, Call(id, r.file, r.who, r.at, System.currentTimeMillis(), ms, said(answer)))
            return null
        } catch (e: Exception) {
            Log.w("mitten", "couldn't add a recorded call", e)
            return if (e is CallAudio.Unreadable) UNREADABLE else Endpoint.CALL_FAILED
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

    private fun said(o: JSONObject) = o.getJSONArray("segments").let { a ->
        (0 until a.length()).map { i ->
            a.getJSONObject(i).let { Said((it.getDouble("start") * 1000).toLong(), (it.getDouble("end") * 1000).toLong(), it.getInt("speaker"), it.getString("text")) }
        }
    }

    private fun save(file: File, c: Call) {
        val tmp = File(file.path + ".tmp")
        tmp.writeText(json(c).toString())
        // A rename is atomic, so a process killed mid-write leaves the old call, not half a file.
        if (!tmp.renameTo(file)) error("rename failed")
    }

    private fun json(c: Call) = JSONObject().apply {
        put("id", c.id)
        put("file", c.file)
        c.who?.let { put("who", it) }
        c.at?.let { put("at", it) }
        put("added", c.added)
        put("ms", c.ms)
        put("said", JSONArray(c.said.map { JSONObject().put("start", it.start).put("end", it.end).put("speaker", it.speaker).put("text", it.text) }))
    }

    private fun load(file: File): Call? = if (!file.isFile) null else runCatching {
        val o = JSONObject(file.readText())
        val said = o.getJSONArray("said")
        Call(
            o.getString("id"), o.getString("file"), o.optString("who").ifEmpty { null }, if (o.has("at")) o.getLong("at") else null, o.getLong("added"), o.getLong("ms"),
            (0 until said.length()).map { i -> said.getJSONObject(i).let { Said(it.getLong("start"), it.getLong("end"), it.getInt("speaker"), it.getString("text")) } },
        )
    }.onFailure { Log.w("mitten", "a written-out call is unreadable: $it") }.getOrNull()
}
