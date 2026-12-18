package com.askmitten.app

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

// Sends from saved tasks of the last half hour, in filesDir/repeats.json, so a rule or routine firing twice doesn't text someone twice. Only hashes (salted
// per install) and times are kept: never the text, the chat or the task. Read on every call, so deleting the file resets it.
object Repeats {
    private const val FILE = "repeats.json"
    private const val MAX = 500

    private class Store(val salt: String, val sent: List<Gate.PastSend>)

    // A malformed file reads as empty: this runs inside the accessibility service, where a throw would end the send check.
    private fun read(ctx: Context, now: Long): Store = runCatching {
        val o = File(ctx.filesDir, FILE).takeIf { it.isFile }?.let { JSONObject(it.readText()) }
        val a = o?.optJSONArray("sent") ?: JSONArray()
        val sent = (0 until a.length()).map { a.getJSONObject(it) }.map {
            Gate.PastSend(it.getString("k"), it.getLong("at"), it.optString("o").ifEmpty { null }, it.optString("f").ifEmpty { null })
        }.filter { it.at <= now && now - it.at < Gate.DOUBLE_FIRE_MS }
        Store(o?.optString("salt").orEmpty().ifEmpty { newSalt() }, sent)
    }.getOrElse {
        Log.w("mitten", "repeats unreadable: $it")
        Store(newSalt(), emptyList())
    }

    private fun newSalt() = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

    private fun hash(salt: String, s: String?): String? = s?.let {
        java.security.MessageDigest.getInstance("SHA-256").digest((salt + it).toByteArray()).take(16).joinToString("") { b -> "%02x".format(b) }
    }

    @Synchronized
    fun note(ctx: Context, key: String, origin: String?, prompt: String?) {
        val k = Gate.repeatKey(key) ?: return
        val now = System.currentTimeMillis()
        val st = read(ctx, now)
        val all = st.sent + Gate.PastSend(hash(st.salt, k)!!, now, hash(st.salt, origin), hash(st.salt, prompt))
        val a = JSONArray()
        all.takeLast(MAX).forEach { a.put(JSONObject().put("k", it.key).put("at", it.at).put("o", it.origin.orEmpty()).put("f", it.firing.orEmpty())) }
        runCatching {
            val tmp = File(ctx.filesDir, "$FILE.tmp")
            tmp.writeText(JSONObject().put("salt", st.salt).put("sent", a).toString())
            if (!tmp.renameTo(File(ctx.filesDir, FILE))) error("rename failed")
        }.onFailure { Log.w("mitten", "repeats not saved: $it") }
    }

    // When this send last went out in the last half hour, leaving out what Gate.repeatOf doesn't count.
    @Synchronized
    fun of(ctx: Context, key: String, origin: String?, prompt: String): Long? {
        val k = Gate.repeatKey(key) ?: return null
        val now = System.currentTimeMillis()
        val st = read(ctx, now)
        val rule = origin?.startsWith(Rules.ORIGIN) == true
        return Gate.repeatOf(st.sent, hash(st.salt, k)!!, now, hash(st.salt, origin), hash(st.salt, prompt), rule)?.at
    }
}
