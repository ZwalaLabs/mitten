package com.askmitten.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.zip.ZipInputStream

data class Client(
    val id: String,
    // As the chat names them, which is what tells a later share of the same chat apart from a new one.
    val name: String,
    // The phone's contact, only when exactly one has this name.
    val contact: Long? = null,
    val number: String = "",
    // When the chat's last message was sent, and their own last one.
    val upTo: Long,
    val theirs: Long? = null,
    // Null until they are made from the messages kept now.
    val notes: List<ClientNote>? = null,
    val settled: List<Settled> = emptyList(),
) {
    fun pending(kind: NoteKind) = notes.orEmpty().filter { it.kind == kind }

    // The one thing the list shows for them.
    val top get() = (pending(NoteKind.OWE) + pending(NoteKind.WAIT)).firstOrNull()
}

// Each client once: with something pending, else with something to follow up, else with nothing. Newest first.
class People(private val all: List<Client>) {
    private val by = all.sortedByDescending { it.top?.line?.at ?: it.upTo }.groupBy { it.top?.kind }
    val pending = by[NoteKind.OWE].orEmpty()
    val followUp = by[NoteKind.WAIT].orEmpty()
    // Nothing is known to be pending until a chat has been looked through, which is not the same as nothing pending.
    val nothing = by[null].orEmpty().filter { it.notes != null }
    val unread = by[null].orEmpty().filter { it.notes == null }

    fun names(some: List<Client>) = if (some.size > 2) "${some.size} people" else some.joinToString(" and ", transform = ::short)

    // "Mei", unless that is part of a number, a title like "Dr." or the first name of two clients.
    fun short(p: Client): String {
        val first = first(p)
        return if (first.any(Char::isDigit) || first.endsWith('.') || all.count { first(it).equals(first, ignoreCase = true) } > 1) p.name else first
    }

    private fun first(p: Client) = p.name.trim().substringBefore(' ')
}

// The people whose chats were shared with Mitten: clients.json lists them, client-ID.json holds each one's messages.
object Clients {
    private const val FILE = "clients.json"
    // Around 200,000 messages; the biggest chat WhatsApp exports is far smaller.
    private const val MAX_BYTES = 20_000_000
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var cache: List<Client>? = null

    fun list(ctx: Context): List<Client> = synchronized(this) { load(ctx) }

    fun find(ctx: Context, id: String) = list(ctx).firstOrNull { it.id == id }

    fun note(context: Context, id: String) {
        val ctx = context.applicationContext
        io.execute { ClientNotes.make(ctx, id, lines(ctx, id)) }
    }

    // current: false when a newer reading of the chat has started, whose notes these would overwrite.
    fun keep(ctx: Context, id: String, notes: List<ClientNote>?, current: () -> Boolean) = io.execute {
        if (!current()) return@execute
        if (notes != null) change(ctx, id) { p -> p.copy(notes = ClientNotes.left(notes, p.settled)) }
        main.post { Agent.onChange?.invoke() }
    }

    fun settle(context: Context, id: String, note: ClientNote, done: Boolean) = edit(context, id) { ClientNotes.settle(it, note, done) }

    fun putBack(context: Context, id: String, note: ClientNote) = edit(context, id) { p -> p.settled.lastOrNull { it.note == note }?.let { ClientNotes.putBack(p, it) } ?: p }

    private fun edit(context: Context, id: String, how: (Client) -> Client) {
        val ctx = context.applicationContext
        io.execute {
            change(ctx, id, how)
            main.post { Agent.onChange?.invoke() }
        }
    }

    private fun change(ctx: Context, id: String, how: (Client) -> Client) {
        runCatching { save(ctx, list(ctx).map { if (it.id == id) how(it) else it }) }.onFailure { Log.w("mitten", "client not kept: ${it.javaClass.simpleName}") }
    }

    // Each stream comes with the names it was shared under, and is already open, so the sender's short-lived grant no longer matters. Closes them.
    fun receive(context: Context, shared: List<Pair<List<String>, InputStream>>) {
        val ctx = context.applicationContext
        io.execute {
            runCatching {
                val reads = ArrayList<ChatExport.Read>()
                var broken: Throwable? = null
                for ((titles, s) in shared) {
                    runCatching { read(ctx, titles, s) }.onSuccess { reads += it }.onFailure { broken = it }
                    if (reads.lastOrNull() is ChatExport.Read.Chat) break
                }
                val r = reads.firstOrNull { it is ChatExport.Read.Chat } ?: reads.firstOrNull { it != ChatExport.Read.NotAChat } ?: broken?.let { throw it }
                if (r !is ChatExport.Read.Chat) Log.i("mitten", "shared chat turned down: ${r?.javaClass?.simpleName ?: "no chat in it"}")
                when (r) {
                    is ChatExport.Read.Chat -> put(ctx, r)
                    ChatExport.Read.Group -> Agent.pageNotice(ctx, null, "That's a group chat", "I only make pages for one person at a time. Export your chat with that person instead.")
                    ChatExport.Read.Unsure -> Agent.pageNotice(ctx, null, "I couldn't tell who wrote what", "It may be a group, a renamed file, or a chat only one of you has written in. Export a chat with one person where you've both written.")
                    else -> Agent.pageNotice(ctx, null, "I found no chat in that", "In WhatsApp, open the person's chat, tap Export chat and pick me.")
                }
            }.onFailure {
                Log.w("mitten", "shared chat not kept: ${it.javaClass.simpleName}", it.takeIf { BuildConfig.DEBUG })
                Agent.pageNotice(ctx, null, "I couldn't keep that chat", "The file may be too big, or your phone may be out of space. Export it again without media.")
            }
            shared.forEach { (_, s) -> runCatching { s.close() } }
            main.post { Agent.onChange?.invoke() }
        }
    }

    private fun read(ctx: Context, titles: List<String>, stream: InputStream): ChatExport.Read {
        val s = BufferedInputStream(stream)
        s.mark(2)
        val zip = s.read() == 'P'.code && s.read() == 'K'.code
        s.reset()
        if (!zip) return parse(ctx, titles, s)
        val z = ZipInputStream(s)
        var found: ChatExport.Read = ChatExport.Read.NotAChat
        while (found == ChatExport.Read.NotAChat) {
            val e = z.nextEntry ?: break
            val name = e.name.substringAfterLast('/')
            if (BuildConfig.DEBUG) Log.d("mitten", "shared zip holds: $name")
            if (name.endsWith(".txt", ignoreCase = true)) found = parse(ctx, listOf(name) + titles, z)
        }
        return found
    }

    private fun parse(ctx: Context, titles: List<String>, s: InputStream): ChatExport.Read {
        val f = File.createTempFile("share", ".txt", ctx.cacheDir)
        try {
            f.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                var size = 0
                while (true) {
                    val n = s.read(buf)
                    if (n < 0) break
                    size += n
                    if (size > MAX_BYTES) error("too big")
                    out.write(buf, 0, n)
                }
            }
            return ChatExport.read(f.readText(), titles, Prefs.exportName(ctx), Locale.getDefault())
        } finally {
            f.delete()
        }
    }

    // An export is the whole chat, so it replaces what was kept.
    private fun put(ctx: Context, chat: ChatExport.Read.Chat) {
        // Until a client has written, a file named in another language names their page after the whole title.
        val old = list(ctx).let { all -> all.firstOrNull { it.name == chat.name } ?: all.firstOrNull { it.theirs == null && it.name == chat.titled } }
        chat.me?.let { Prefs.setExportName(ctx, it) }
        val id = old?.id ?: UUID.randomUUID().toString().take(8)
        val seen = if (old == null) emptySet() else lines(ctx, id).toSet()
        val last = chat.lines.last()
        val who = (Contacts.pick(ctx, chat.name) as? Contacts.Pick.One)?.n?.takeIf { it.id > 0 && (Contacts.isNumber(chat.name) || it.name.trim().equals(chat.name, ignoreCase = true)) }
        val client = Client(id, chat.name, who?.id, who?.number.orEmpty(), last.at, chat.lines.lastOrNull { !it.mine }?.at, settled = old?.settled.orEmpty())
        write(ctx, "client-$id.json", JSONArray(chat.lines.map(::json)))
        save(ctx, (list(ctx).filter { it.id != id } + client).sortedByDescending { it.upTo })
        ClientNotes.make(ctx, id, chat.lines)
        val new = chat.lines.count { it !in seen }
        Log.i("mitten", "client page kept: ${chat.lines.size} messages, $new new, contact ${if (who != null) "linked" else "not linked"}")
        val upTo = "From your chat up to ${Wording.at(ctx, last.at)}."
        if (old == null) Agent.pageNotice(ctx, id, "${chat.name}'s page is ready", upTo)
        else Agent.pageNotice(ctx, id, "${chat.name}'s page is up to date", (if (new == 1) "1 new message. " else if (new > 0) "$new new messages. " else "Nothing new. ") + upTo)
    }

    private fun save(ctx: Context, all: List<Client>) {
        write(ctx, FILE, JSONArray(all.map(::json)))
        synchronized(this) { cache = all }
    }

    private fun load(ctx: Context): List<Client> = cache ?: read(ctx, FILE, ::client).also { cache = it }

    private fun lines(ctx: Context, id: String) = read(ctx, "client-$id.json", ::line)

    private fun <T> read(ctx: Context, name: String, one: (JSONObject) -> T): List<T> = runCatching {
        val f = File(ctx.filesDir, name)
        if (!f.isFile) return emptyList()
        val a = JSONArray(f.readText())
        (0 until a.length()).map { one(a.getJSONObject(it)) }
    }.getOrElse {
        Log.w("mitten", "clients unreadable: ${it.javaClass.simpleName}")
        emptyList()
    }

    private fun write(ctx: Context, name: String, a: JSONArray) {
        val tmp = File(ctx.filesDir, "$name.tmp")
        tmp.writeText(a.toString())
        if (!tmp.renameTo(File(ctx.filesDir, name))) error("rename failed")
    }

    private fun json(c: Client) = JSONObject().apply {
        put("id", c.id)
        put("name", c.name)
        c.contact?.let { put("contact", it) }
        put("number", c.number)
        put("upTo", c.upTo)
        c.theirs?.let { put("theirs", it) }
        c.notes?.let { l -> put("notes", JSONArray(l.map(::json))) }
        put("settled", JSONArray(c.settled.map { json(it.note).put("done", it.done).put("beside", JSONArray(it.beside)) }))
    }

    private fun client(o: JSONObject) = Client(
        o.getString("id"), o.getString("name"), if (o.has("contact")) o.getLong("contact") else null, o.optString("number"), o.getLong("upTo"),
        if (o.has("theirs")) o.getLong("theirs") else null,
        o.optJSONArray("notes")?.let { a -> (0 until a.length()).map { note(a.getJSONObject(it)) } },
        o.optJSONArray("settled")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) }.map { s -> Settled(note(s), s.getBoolean("done"), s.getJSONArray("beside").let { b -> (0 until b.length()).map(b::getString) }) } }.orEmpty(),
    )

    private fun json(n: ClientNote) = JSONObject().put("kind", n.kind.name).put("what", n.what).put("quote", n.quote).put("line", json(n.line))

    private fun note(o: JSONObject) = ClientNote(NoteKind.valueOf(o.getString("kind")), o.getString("what"), o.getString("quote"), line(o.getJSONObject("line")))

    private fun json(l: ChatLine) = JSONObject().apply {
        put("at", l.at)
        put("mine", l.mine)
        put("text", l.text)
        l.mark?.let { put("mark", it.name) }
    }

    private fun line(o: JSONObject) =
        ChatLine(o.getLong("at"), o.getBoolean("mine"), o.getString("text"), o.optString("mark").ifEmpty { null }?.let { ChatMark.valueOf(it) })
}
