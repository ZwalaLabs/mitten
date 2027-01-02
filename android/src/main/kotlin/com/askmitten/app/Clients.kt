package com.askmitten.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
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
    // When the chat's last message was sent, 0 without a chat, and their own last one.
    val upTo: Long,
    val theirs: Long? = null,
    // Null until they are first made.
    val notes: List<ClientNote>? = null,
    // When the last message they were made from was sent.
    val readTo: Long = 0,
    // Messages came in after the notes were made.
    val stale: Boolean = false,
    val settled: List<Settled> = emptyList(),
    // When the chat last came in, 0 on a page from before this was kept.
    val shared: Long = 0,
    // Invented, to show what a page looks like: never someone to write to, call, export or be reminded of.
    val sample: Boolean = false,
) {
    // An item nobody is sure whose it is stands with what the user has to do, where it is seen first.
    val pending get() = notes.orEmpty().filter { it.kind == NoteKind.OWE || it.kind == NoteKind.OPEN }
    val followUp get() = notes.orEmpty().filter { it.kind == NoteKind.WAIT }

    // What is on with them, soonest first, gone once its time has passed.
    fun agreed(now: LocalDateTime = LocalDateTime.now()) = rows(now).map { it.first() }

    // Each of those as the chat and the calls have it. Two things of one source never share a row, so a copy of one, found by its name first, doesn't hide the other.
    fun rows(now: LocalDateTime = LocalDateTime.now()): List<List<ClientNote>> {
        val on = notes.orEmpty().filter { n -> n.kind == NoteKind.AGREED && notes.orEmpty().none { it.ends(n) } }
        return on.sortedWith(compareBy({ it.time == null }, { n -> on.none { it.call != n.call && it.what == n.what && it.meets(n) } }))
            .fold(emptyList<List<ClientNote>>()) { all, n ->
                val i = all.indexOfFirst { it.all(n::twin) }
                if (i < 0) all + listOf(listOf(n)) else all.mapIndexed { j, row -> if (j == i) row + n else row }
            }.filter { it.first().ahead(now) }.sortedWith(compareBy({ it.first().day }, { it.first().time }))
    }

    // What was on until a call, or the chat after one, moved it or called it off.
    fun off(now: LocalDateTime = LocalDateTime.now()) = notes.orEmpty().filter { o -> o.ahead(now) && notes.orEmpty().any(o::ends) && agreed(now).none(o::hits) }

    // What the sources other than this one, the chat or a call, have as agreed.
    fun elsewhere(source: String?) = copy(notes = notes?.filter { it.call != source }).rows()

    val unread get() = upTo > 0 && (notes == null || stale)

    // Counted from when the chat came in, so one that has gone quiet isn't offered again right after an export.
    fun aged(now: Long) = !sample && upTo > 0 && now - maxOf(shared, upTo) > AGED_MS

    // The one thing the list shows for them.
    val top get() = (pending + followUp).firstOrNull()

    private companion object {
        const val AGED_MS = 3 * 86_400_000L
    }
}

// Each client once: with something not looked through or a call to answer for, else with something pending, else to follow up, else with nothing. Newest first.
class People(private val all: List<Client>, calls: List<Call> = emptyList()) {
    private val calls = calls.groupBy { it.client }
    // A call that waits comes before what is known already: what was promised on it shows nowhere else.
    private val split = all.partition { p -> p.top == null && p.unread || calls(p).any(CallNotes::waits) }
    val unread = split.first.sortedByDescending(::heard)
    private val by = split.second.sortedByDescending { it.top?.line?.at ?: heard(it) }.groupBy { p -> p.top?.let { it.kind == NoteKind.WAIT } }
    val pending = by[false].orEmpty()
    val followUp = by[true].orEmpty()
    val nothing = by[null].orEmpty()

    fun calls(p: Client) = calls[p.id].orEmpty()

    // The last there was from either side, in the chat or on a call.
    fun heard(p: Client) = maxOf(p.upTo, calls(p).maxOfOrNull { it.began } ?: 0)

    // The morning notification's title and text, or null when there is nothing to say.
    fun note(now: LocalDateTime = LocalDateTime.now(), clock: (LocalTime) -> String): Pair<String, String>? {
        val today = all.flatMap { p -> p.agreed(now).filter { it.day == now.toLocalDate() }.map { p to it } }.sortedBy { it.second.time }
        val first = pending.ifEmpty { followUp }
        if (first.isEmpty() && today.isEmpty()) return null
        fun each(some: List<String>) = some.joinToString(" ") { s -> s.trimEnd('.').let { if (it.last() in "?!؟") it else "$it." } }
        // The mark keeps "Layla: send the plan" in that order when the name is in Arabic.
        val lines = listOf(
            if (today.isEmpty()) "" else "Today: " + each(today.map { (p, n) -> short(p) + n.time?.let { " at ${clock(it)}" }.orEmpty() + ", " + n.what }),
            if (first.isEmpty()) "" else "\u200e" + each(first.take(2).map { "${short(it)}: ${it.top?.what.orEmpty()}" }),
            if (pending.isEmpty() || followUp.isEmpty()) "" else "Follow up with ${names(followUp)}.",
        ).filter { it.isNotEmpty() }.joinToString("\n")
        return (if (first.isEmpty()) "Today with " + names(today.map { it.first }.distinct()) else (if (pending.isEmpty()) "Follow up with " else "Pending with ") + names(first)) to lines
    }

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
    private const val COPY = "share"
    private const val SAMPLE = "WhatsApp Chat with Murph Cooper.txt"
    // Around 200,000 messages; the biggest chat WhatsApp exports is far smaller.
    private const val MAX_BYTES = 20_000_000
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var cache: List<Client>? = null
    // Pages deleted since Mitten started, and when: a chat that came in before that can still be waiting to be read.
    private val gone = ArrayList<Gone>()

    private class Gone(val name: String, val contact: Long?, val at: Long)

    // How the last shared chat went, and the run it came in during: that run can't see Mitten's own pages, so it asks here.
    // said: null until the chat is read, which waits for a call that is being written out.
    class Arrival(val run: String?, val client: String? = null, val said: String? = null)

    @Volatile
    var arrival: Arrival? = null
        private set

    // Told once, so a second client in the same run waits for its own chat. By identity: that one may have come in meanwhile.
    fun told(a: Arrival) = synchronized(this) { if (arrival === a) arrival = null }

    fun list(ctx: Context): List<Client> = synchronized(this) { load(ctx) }

    // Everyone but the sample.
    fun real(ctx: Context) = list(ctx).filter { !it.sample }

    fun find(ctx: Context, id: String) = list(ctx).firstOrNull { it.id == id }

    // Whose call it is; who: a contact's name or a number, as the dialer wrote it. Null when it fits no page, or more than one.
    fun of(ctx: Context, who: String): Client? {
        val iso = Contacts.country(ctx)
        val given = plain(who)
        val named = if (Contacts.isNumber(given)) null else Contacts.one(ctx, given).ifEmpty { return null }
        val theirs = (named?.map { it.number } ?: listOf(given)).map { Contacts.e164(it, iso) }
        val all = real(ctx)
        return all.filter { it.contact != null && it.contact == named?.first()?.id }.ifEmpty {
            all.filter { p ->
                // Families and offices share a number, so for a named caller it counts only on a page that isn't someone else's: one titled with
                // that number, or with the caller's own name, whose contact was saved again since.
                (named == null || p.contact == null || plain(p.name).trim().equals(given.trim(), ignoreCase = true)) &&
                    (p.contact?.let { Contacts.numbers(ctx, it) }.orEmpty() + p.number + plain(p.name)).any { Contacts.isNumber(it) && Contacts.e164(it, iso) in theirs }
            }
        }.singleOrNull()
    }

    // The sample too: someone trying it asks about it by name.
    fun named(ctx: Context, who: String): List<Client> {
        val given = plain(who).trim()
        val all = list(ctx).map { it to plain(it.name).trim() }
        val found = all.filter { it.second.equals(given, ignoreCase = true) }.ifEmpty { all.filter { Contacts.fits(given, it.second) || Contacts.fits(Contacts.roman(given), Contacts.roman(it.second)) } }
        return (found.map { it.first } + listOfNotNull(of(ctx, given))).distinctBy { it.id }
    }

    fun note(context: Context, id: String) {
        val ctx = context.applicationContext
        io.execute { ClientNotes.make(ctx, id, lines(ctx, id)) }
    }

    // current: false when a newer reading of the chat has started, whose notes these would overwrite.
    fun keep(ctx: Context, id: String, notes: List<ClientNote>?, current: () -> Boolean) = io.execute {
        if (!current()) return@execute
        if (notes != null) change(ctx, id) { it.copy(notes = ClientNotes.merged(it.notes.orEmpty(), ClientNotes.left(notes, it.settled), null), readTo = it.upTo, stale = false) }
        changed()
    }

    // Puts a call's items on its client's page, in place of those it gave before. off: the times it takes off, null when it isn't the reading that changed.
    fun hear(ctx: Context, call: Call, off: List<ClientNote>? = null) = edit(ctx, call.client) {
        val gone = if (call.answer == null) emptyList() else off ?: it.notes.orEmpty().filter { n -> n.call == call.id && n.kind == NoteKind.OFF }
        // A page whose chat hasn't been read yet stays marked as such.
        it.copy(notes = ClientNotes.merged(it.notes.orEmpty(), ClientNotes.left(CallNotes.notes(call) + gone, it.settled), call.id), stale = it.stale || it.notes == null)
    }

    // What was settled or taken off holds the words of its call.
    fun forget(ctx: Context, call: String) = list(ctx).forEach { p -> if (ClientNotes.forget(p, call) != p) edit(ctx, p.id) { ClientNotes.forget(it, call) } }

    fun settle(context: Context, id: String, note: ClientNote, done: Boolean) = edit(context, id) { ClientNotes.settle(it, note, done) }

    fun putBack(context: Context, id: String, note: ClientNote) = edit(context, id) { p -> p.settled.lastOrNull { it.note == note }?.let { ClientNotes.putBack(p, it) } ?: p }

    // The page goes first: a chat, a call or an answer that comes in while the rest goes looks for it, and finds nowhere to be kept.
    fun delete(context: Context, id: String) {
        val ctx = context.applicationContext
        val at = SystemClock.elapsedRealtime()
        io.execute {
            val p = find(ctx, id) ?: return@execute
            runCatching {
                save(ctx, list(ctx) - p)
                if (!p.sample) gone += Gone(p.name, p.contact, at)
                listOf("client-$id.json", "client-$id.json.tmp").forEach { File(ctx.filesDir, it).delete() }
                // A copy stays here when Mitten is killed while reading a chat.
                ctx.cacheDir.listFiles { f -> f.name.startsWith(COPY) }.orEmpty().forEach { it.delete() }
                Calls.list(ctx).filter { it.client == id }.forEach { Calls.forget(ctx, it.id) }
                ClientNotes.forget(id)
                if (arrival?.client == id) arrival = null
                Runs.forget(ctx, id)
                Agent.dropClient(ctx, id, People(real(ctx)).note { Wording.clockText(ctx, it) })
            }.onFailure { Log.w("mitten", "client not deleted: ${it.javaClass.simpleName}") }
            changed()
        }
    }

    private fun edit(context: Context, id: String?, how: (Client) -> Client) {
        val ctx = context.applicationContext
        io.execute {
            change(ctx, id, how)
            changed()
        }
    }

    private fun change(ctx: Context, id: String?, how: (Client) -> Client) {
        runCatching { save(ctx, list(ctx).map { if (it.id == id) how(it) else it }) }.onFailure { Log.w("mitten", "client not kept: ${it.javaClass.simpleName}") }
    }

    fun changed() = main.post { Agent.onChange?.invoke() }

    // Each stream comes with the names it was shared under, and is already open, so the sender's short-lived grant no longer matters. Closes them.
    fun receive(context: Context, shared: List<Pair<List<String>, InputStream>>) {
        val ctx = context.applicationContext
        val run = Agent.logId.takeIf { Agent.running }
        val came = SystemClock.elapsedRealtime()
        arrival = Arrival(run)
        fun tell(client: String?, title: String, text: String) {
            arrival = Arrival(run, client, "$title. $text")
            if (client != null && run != null && run == Agent.logId) Agent.about(listOf(client))
            Agent.pageNotice(ctx, client, title, text)
        }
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
                    is ChatExport.Read.Chat -> put(ctx, r, came, ::tell)
                    ChatExport.Read.Group -> tell(null, "That's a group chat", "I only make pages for one person at a time. Export your chat with that person instead.")
                    ChatExport.Read.Unsure -> tell(null, "I couldn't tell who wrote what", "It may be a group, a renamed file, or a chat only one of you has written in. Export a chat with one person where you've both written. If they have the same name as you, save them under a fuller one first.")
                    else -> tell(null, "I found no chat in that", "In WhatsApp, open the person's chat, tap Export chat and pick me.")
                }
            }.onFailure {
                Log.w("mitten", "shared chat not kept: ${it.javaClass.simpleName}", it.takeIf { BuildConfig.DEBUG })
                tell(null, "I couldn't keep that chat", "The file may be too big, or your phone may be out of space. Export it again without media.")
            }
            shared.forEach { (_, s) -> runCatching { s.close() } }
            changed()
        }
    }

    // An invented chat goes the way of a shared one, for a user with none on this phone. Its days move so that it ends yesterday, so it names no date or weekday.
    fun trySample(context: Context, then: (String) -> Unit) {
        val ctx = context.applicationContext
        io.execute {
            if (list(ctx).isNotEmpty()) return@execute
            runCatching {
                val chat = ChatExport.read(ctx.assets.open("sample/$SAMPLE").use { it.reader().readText() }, listOf(SAMPLE), null, Locale.ROOT) as ChatExport.Read.Chat
                fun day(at: Long) = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault())
                val by = ChronoUnit.DAYS.between(day(chat.lines.last().at).toLocalDate(), LocalDate.now()) - 1
                val lines = chat.lines.map { it.copy(at = day(it.at).plusDays(by).toInstant().toEpochMilli()) }
                val p = Client(newId(), chat.name, upTo = lines.last().at, theirs = lines.last { !it.mine }.at, shared = System.currentTimeMillis(), sample = true)
                write(ctx, "client-${p.id}.json", JSONArray(lines.map(::json)))
                save(ctx, listOf(p))
                ClientNotes.make(ctx, p.id, lines)
                main.post { then(p.id) }
            }.onFailure { Log.w("mitten", "no sample: ${it.javaClass.simpleName}") }
        }
    }

    private fun newId() = UUID.randomUUID().toString().take(8)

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
        val f = File.createTempFile(COPY, ".txt", ctx.cacheDir)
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

    private fun put(ctx: Context, chat: ChatExport.Read.Chat, came: Long, tell: (String?, String, String) -> Unit) {
        val called = plain(chat.name)
        val saved = if (Contacts.isNumber(called)) emptyList() else Contacts.exactly(ctx, called)
        val ids = saved.map { it.id }.distinct()
        val who = (Contacts.pick(ctx, called) as? Contacts.Pick.One)?.n?.takeIf { ids.size < 2 && it.id > 0 && (Contacts.isNumber(called) || it.name.trim().equals(called, ignoreCase = true)) }
        val contact = who?.id ?: ids.singleOrNull()
        if (gone.any { it.at > came && (it.name == chat.name || contact != null && it.contact == contact) })
            return tell(null, "I made no page from that chat", "You deleted that person's page while the chat was waiting to be read.")
        val old = page(ctx, chat, contact, saved)
        chat.me?.let { Prefs.setExportName(ctx, it) }
        val id = old?.id ?: newId()
        val kept = if (old == null) emptyList() else lines(ctx, id)
        val lines = ChatExport.merge(kept, chat.lines)
        val timed = ChatExport.timed(kept, chat.lines)
        fun now(n: ClientNote) = ClientNotes.moved(n, kept, timed)
        val last = lines.last()
        // An older export may still go by the number the client had no name for.
        val name = if (old != null && chat.lines.last().at < old.upTo) old.name else chat.name
        val client = Client(id, name, contact, who?.number.orEmpty(), last.at, lines.lastOrNull { !it.mine }?.at,
            old?.notes?.map(::now), ClientNotes.moved(old?.readTo ?: 0, kept, timed), old != null && (old.stale || old.notes != null && lines != kept), old?.settled.orEmpty().map { ClientNotes.moved(it, kept, timed) }, System.currentTimeMillis())
        write(ctx, "client-$id.json", JSONArray(lines.map(::json)))
        save(ctx, (list(ctx).filter { it.id != id } + client).sortedByDescending { it.upTo })
        // It has shown what a page is, and would stand among real clients.
        list(ctx).firstOrNull { it.sample }?.let { delete(ctx, it.id) }
        Schedules.tellPending(ctx)
        if (client.notes == null || client.stale) ClientNotes.make(ctx, id, lines)
        val new = lines.size - kept.size
        Log.i("mitten", "client page kept: ${lines.size} messages, $new new, contact ${if (contact != null) "linked" else "not linked"}")
        val upTo = "From your chat up to ${Wording.at(ctx, last.at)}."
        if (old == null) tell(id, "$name's page is ready", upTo)
        else tell(id, "$name's page is up to date", (if (new == 1) "1 new message. " else if (new > 0) "$new new messages. " else if (lines == kept) "Nothing new. " else "") + upTo)
    }

    private fun save(ctx: Context, all: List<Client>) {
        write(ctx, FILE, JSONArray(all.map(::json)))
        synchronized(this) { cache = all }
    }

    // The page this chat belongs on, or null for a new one: two people can have one name, and one person can be renamed.
    private fun page(ctx: Context, chat: ChatExport.Read.Chat, contact: Long?, saved: List<Contacts.Number>): Client? {
        val all = real(ctx)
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
        c.notes?.let { l -> put("notes", JSONArray(l.map(::json))) }
        put("readTo", c.readTo)
        put("stale", c.stale)
        put("shared", c.shared)
        if (c.sample) put("sample", true)
        put("settled", JSONArray(c.settled.map(::json)))
    }

    private fun client(o: JSONObject) = Client(
        o.getString("id"), o.getString("name"), if (o.has("contact")) o.getLong("contact") else null, o.optString("number"), o.getLong("upTo"),
        if (o.has("theirs")) o.getLong("theirs") else null,
        o.optJSONArray("notes")?.let { a -> (0 until a.length()).map { note(a.getJSONObject(it)) } },
        o.optLong("readTo", o.getLong("upTo")), o.optBoolean("stale"),
        settled(o.optJSONArray("settled")),
        o.optLong("shared"), o.optBoolean("sample"),
    )

    private fun json(n: ClientNote): JSONObject = JSONObject().put("kind", n.kind.name).put("what", n.what).put("quote", n.quote).put("line", json(n.line)).put("call", n.call).put("day", n.day?.toString()).put("time", n.time?.toString())
        .apply { if (n.over.isNotEmpty()) put("over", JSONArray(n.over.map(::json))) }

    private fun note(o: JSONObject): ClientNote = ClientNote(NoteKind.valueOf(o.getString("kind")), o.getString("what"), o.getString("quote"), line(o.getJSONObject("line")), o.optString("call").ifEmpty { null },
        o.optString("day").ifEmpty { null }?.let(LocalDate::parse), o.optString("time").ifEmpty { null }?.let(LocalTime::parse), settled(o.optJSONArray("over")))

    private fun json(s: Settled): JSONObject = json(s.note).put("done", s.done).put("beside", JSONArray(s.beside)).put("till", s.till)

    private fun settled(a: JSONArray?): List<Settled> = (0 until (a?.length() ?: 0)).map { a!!.getJSONObject(it) }.map { s -> Settled(note(s), s.getBoolean("done"), s.getJSONArray("beside").let { b -> (0 until b.length()).map(b::getString) }, s.optLong("till", Long.MAX_VALUE)) }

    private fun json(l: ChatLine) = JSONObject().apply {
        put("at", l.at)
        put("mine", l.mine)
        put("text", l.text)
        l.mark?.let { put("mark", it.name) }
    }

    private fun line(o: JSONObject) =
        ChatLine(o.getLong("at"), o.getBoolean("mine"), o.getString("text"), o.optString("mark").ifEmpty { null }?.let { ChatMark.valueOf(it) })
}
