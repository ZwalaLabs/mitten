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
    // When the chat's last message was sent, and each side's.
    val upTo: Long,
    val theirs: Long? = null,
    val mine: Long? = null,
    val last: ChatLine,
    // Null until they are first made.
    val notes: List<ClientNote>? = null,
    // Messages came in after the notes were made.
    val stale: Boolean = false,
)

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

    // Whose call it is; who: a contact's name or a number, as the dialer wrote it. Null when it fits no page, or more than one.
    fun of(ctx: Context, who: String): Client? {
        val iso = Contacts.country(ctx)
        val given = plain(who)
        val named = if (Contacts.isNumber(given)) null else Contacts.one(ctx, given).ifEmpty { return null }
        val theirs = (named?.map { it.number } ?: listOf(given)).map { Contacts.e164(it, iso) }
        val all = list(ctx)
        return all.filter { it.contact != null && it.contact == named?.first()?.id }.ifEmpty {
            all.filter { p ->
                // Families and offices share a number, so for a named caller it counts only on a page that isn't someone else's: one titled with
                // that number, or with the caller's own name, whose contact was saved again since.
                (named == null || p.contact == null || plain(p.name).trim().equals(given.trim(), ignoreCase = true)) &&
                    (p.contact?.let { Contacts.numbers(ctx, it) }.orEmpty() + p.number + plain(p.name)).any { Contacts.isNumber(it) && Contacts.e164(it, iso) in theirs }
            }
        }.singleOrNull()
    }

    fun messages(context: Context, id: String, then: (List<ChatLine>) -> Unit) {
        val ctx = context.applicationContext
        io.execute {
            val l = lines(ctx, id)
            main.post { then(l) }
        }
    }

    fun note(context: Context, id: String) {
        val ctx = context.applicationContext
        io.execute { ClientNotes.make(ctx, id, lines(ctx, id)) }
    }

    // current: false when a newer reading of the chat has started, whose notes these would overwrite.
    fun keep(ctx: Context, id: String, notes: List<ClientNote>?, current: () -> Boolean) = io.execute {
        if (!current()) return@execute
        if (notes != null) runCatching { save(ctx, list(ctx).map { if (it.id == id) it.copy(notes = ClientNotes.merged(it.notes.orEmpty(), notes, null), stale = false) else it }) }
            .onFailure { Log.w("mitten", "client notes not kept: ${it.javaClass.simpleName}") }
        changed()
    }

    // Puts a call's items on its client's page, in place of those it gave before.
    fun hear(ctx: Context, call: Call) = io.execute {
        // A page whose chat hasn't been read yet stays marked as such.
        runCatching { save(ctx, list(ctx).map { if (it.id == call.client) it.copy(notes = ClientNotes.merged(it.notes.orEmpty(), CallNotes.notes(call), call.id), stale = it.stale || it.notes == null) else it }) }
            .onFailure { Log.w("mitten", "call notes not kept: ${it.javaClass.simpleName}") }
        changed()
    }

    fun changed() = main.post { Agent.onChange?.invoke() }

    // Each stream comes with the names it was shared under, and is already open, so the sender's short-lived grant no longer matters. Closes them.
    fun receive(context: Context, shared: List<Pair<List<String>, InputStream>>) {
        val ctx = context.applicationContext
        held(ctx) {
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
                    ChatExport.Read.Unsure -> Agent.pageNotice(ctx, null, "I couldn't tell who wrote what", "It may be a group, a renamed file, or a chat only one of you has written in. Export a chat with one person where you've both written. If they have the same name as you, save them under a fuller one first.")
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

    private fun held(ctx: Context, work: () -> Unit) = CallService.hold(ctx, "Reading your chat") { io.submit(Runnable(work)).get() }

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

    private fun put(ctx: Context, chat: ChatExport.Read.Chat) {
        val called = plain(chat.name)
        val saved = if (Contacts.isNumber(called)) emptyList() else Contacts.exactly(ctx, called)
        val ids = saved.map { it.id }.distinct()
        val who = (Contacts.pick(ctx, called) as? Contacts.Pick.One)?.n?.takeIf { ids.size < 2 && it.id > 0 && (Contacts.isNumber(called) || it.name.trim().equals(called, ignoreCase = true)) }
        val contact = who?.id ?: ids.singleOrNull()
        val old = page(ctx, chat, contact, saved)
        chat.me?.let { Prefs.setExportName(ctx, it) }
        val id = old?.id ?: UUID.randomUUID().toString().take(8)
        val kept = if (old == null) emptyList() else lines(ctx, id)
        val lines = ChatExport.merge(kept, chat.lines)
        val last = lines.last()
        // An older export may still go by the number the client had no name for.
        val name = if (old != null && chat.lines.last().at < old.upTo) old.name else chat.name
        val client = Client(id, name, contact, who?.number.orEmpty(), last.at, lines.lastOrNull { !it.mine }?.at, lines.lastOrNull { it.mine }?.at, last,
            old?.notes, old != null && (old.stale || old.notes != null && lines != kept))
        write(ctx, "client-$id.json", JSONArray(lines.map(::json)))
        save(ctx, (list(ctx).filter { it.id != id } + client).sortedByDescending { it.upTo })
        if (client.notes == null || client.stale) ClientNotes.make(ctx, id, lines)
        val new = lines.size - kept.size
        Log.i("mitten", "client page kept: ${lines.size} messages, $new new, contact ${if (contact != null) "linked" else "not linked"}")
        val upTo = "From your chat up to ${Wording.at(ctx, last.at)}."
        if (old == null) Agent.pageNotice(ctx, id, "$name's page is ready", upTo)
        else Agent.pageNotice(ctx, id, "$name's page is up to date", (if (new == 1) "1 new message. " else if (new > 0) "$new new messages. " else if (lines == kept) "Nothing new. " else "") + upTo)
    }

    private fun save(ctx: Context, all: List<Client>) {
        write(ctx, FILE, JSONArray(all.map(::json)))
        synchronized(this) { cache = all }
    }

    // The page this chat belongs on, or null for a new one: two people can have one name, and one person can be renamed.
    private fun page(ctx: Context, chat: ChatExport.Read.Chat, contact: Long?, saved: List<Contacts.Number>): Client? {
        val all = list(ctx)
        // Until a client has written, a file named in another language names their page after the whole title.
        val named = all.filter { it.name == chat.name }.ifEmpty { all.filter { it.theirs == null && it.name == chat.titled } }
        named.firstOrNull { ChatExport.shares(lines(ctx, it.id), chat.lines) }?.let { return it }
        if (contact != null) {
            val iso = Contacts.country(ctx)
            val numbers = saved.map { Contacts.e164(it.number, iso) }
            (all.firstOrNull { it.contact == contact } ?: all.firstOrNull { p -> plain(p.name).let { Contacts.isNumber(it) && Contacts.e164(it, iso) in numbers } })?.let { return it }
        }
        val number = Contacts.isNumber(plain(chat.name))
        // Two numbers, or two contacts, are two people whatever their chats say.
        all.firstOrNull { p ->
            p.theirs != null && !(number && Contacts.isNumber(plain(p.name))) && (contact == null || p.contact == null) && ChatExport.renamed(lines(ctx, p.id), chat.lines)
        }?.let { return it }
        // Nothing in common: a number, or a name only one contact has, is still the same person after a cleared chat. Else a second page is safer than mixing two.
        return named.singleOrNull()?.takeIf { number || contact != null && it.contact == null && chat.lines.first().at >= it.upTo }
    }

    // WhatsApp writes an unsaved number with spaces and hyphens that don't break.
    fun plain(name: String) = name.replace(Regex("\\p{Z}"), " ").replace('\u2011', '-')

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
        c.mine?.let { put("mine", it) }
        put("last", json(c.last))
        put("stale", c.stale)
        c.notes?.let { l -> put("notes", JSONArray(l.map { JSONObject().put("kind", it.kind.name).put("what", it.what).put("quote", it.quote).put("line", json(it.line)).put("call", it.call) })) }
    }

    private fun client(o: JSONObject) = Client(
        o.getString("id"), o.getString("name"), if (o.has("contact")) o.getLong("contact") else null, o.optString("number"), o.getLong("upTo"),
        if (o.has("theirs")) o.getLong("theirs") else null, if (o.has("mine")) o.getLong("mine") else null, line(o.getJSONObject("last")),
        o.optJSONArray("notes")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) }.map { ClientNote(NoteKind.valueOf(it.getString("kind")), it.getString("what"), it.getString("quote"), line(it.getJSONObject("line")), it.optString("call").ifEmpty { null }) } },
        o.optBoolean("stale"),
    )

    private fun json(l: ChatLine) = JSONObject().apply {
        put("at", l.at)
        put("mine", l.mine)
        put("text", l.text)
        l.mark?.let { put("mark", it.name) }
    }

    private fun line(o: JSONObject) =
        ChatLine(o.getLong("at"), o.getBoolean("mine"), o.getString("text"), o.optString("mark").ifEmpty { null }?.let { ChatMark.valueOf(it) })
}
