package com.askmitten.app

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore.Audio.Media
import android.util.Log
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Collections
import java.util.Locale
import kotlin.concurrent.thread

// Which files are recorded calls and what their names say, kept free of Android so it can be unit tested.
object CallFile {
    const val MIN_MS = 3_000L
    private const val MIN_BYTES = 2_048L

    data class Named(val who: String, val at: LocalDateTime)

    // Oppo: Music/Recordings/Call Recordings, seen on a phone. Samsung: Recordings/Call and Xiaomi: MIUI/sound_recorder/call_rec, from their help pages.
    private val folder = Regex("""(^|/)call([ _]?rec(ord(ing|er)?s?)?)?/""", RegexOption.IGNORE_CASE)

    // Only the Oppo's has been seen on a phone; a name none of these fit still counts as a call, from nobody in particular.
    private val names = listOf(
        // Oppo: NAME-yyMMddHHmm, then -1 and so on for another call in the same minute.
        Regex("""^(.+)-(\d{10})(?:-\d{1,2})?$""") to "uuMMddHHmm",
        // Samsung: Call recording NAME_yyMMdd_HHmmss.
        Regex("""^(?:Call recording )?(.+)_(\d{6}_\d{6})$""") to "uuMMdd_HHmmss",
        // Xiaomi: NAME(NUMBER)_yyyyMMddHHmmss.
        Regex("""^(.+?)(?:\([^()]*\))?_(\d{14})$""") to "uuuuMMddHHmmss",
    ).map { (r, f) -> r to DateTimeFormatter.ofPattern(f, Locale.ROOT).withResolverStyle(ResolverStyle.STRICT) }

    fun inFolder(path: String) = folder.containsMatchIn(path)

    // Whether a file last written at `written` is of the call that ran from start to end. A dialer writes the file until the call is over,
    // and some names give only the minute, or the moment of dialling or of saving, so a call may seem to begin up to a minute early or late.
    fun ofCall(file: String, written: Long, start: Long, end: Long, zone: ZoneId): Boolean {
        val at = read(file)?.let { millis(it.at, zone) }
        return written >= start / 1000 * 1000 && (at == null || at > start - 60_000 && at < end + 60_000)
    }

    fun millis(at: LocalDateTime, zone: ZoneId) = at.atZone(zone).toInstant().toEpochMilli()

    // Dialers leave a file behind for a call nobody answered.
    fun empty(bytes: Long, ms: Long) = bytes < MIN_BYTES || ms < MIN_MS

    fun read(file: String): Named? {
        val name = file.replace(Regex("""\.\w{2,4}$"""), "")
        return names.firstNotNullOfOrNull { (r, f) ->
            r.matchEntire(name)?.let { m -> runCatching { Named(m.groupValues[1].trim(), LocalDateTime.parse(m.groupValues[2], f)) }.getOrNull() }
        }?.takeIf { it.who.isNotEmpty() }
    }
}

// who: the contact's name or number as the dialer wrote it, null when the file name doesn't say. at: when the call began, null when nothing says.
data class Recording(val uri: Uri, val file: String, val who: String?, val at: Long?, val ms: Long)

// The calls the phone's own dialer recorded. Google's Phone app keeps its recordings where no other app can read them; those come in through ShareCallActivity.
object Recordings {
    val PERMISSION = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE

    fun allowed(ctx: Context) = ctx.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

    // Newest first, without the empty ones.
    fun list(ctx: Context): List<Recording> = rows(ctx).filter { !CallFile.empty(it.bytes, it.r.ms) }.map { it.r }.sortedByDescending { it.at }

    private class Row(val r: Recording, val bytes: Long, val written: Long)

    private fun rows(ctx: Context): List<Row> {
        if (!allowed(ctx)) return emptyList()
        val columns = arrayOf(Media._ID, Media.DISPLAY_NAME, Media.RELATIVE_PATH, Media.SIZE, Media.DURATION, Media.DATE_MODIFIED)
        val out = mutableListOf<Row>()
        runCatching {
            ctx.contentResolver.query(Media.EXTERNAL_CONTENT_URI, columns, "${Media.RELATIVE_PATH} LIKE '%call%'", null, null)?.use { c ->
                while (c.moveToNext()) {
                    if (!CallFile.inFolder(c.getString(2))) continue
                    val written = c.getLong(5) * 1000
                    out += Row(named(ContentUris.withAppendedId(Media.EXTERNAL_CONTENT_URI, c.getLong(0)), c.getString(1), c.getLong(4), written), c.getLong(3), written)
                }
            }
        }.onFailure { Log.w("mitten", "couldn't list recorded calls: $it") }
        return out
    }

    private const val LOOK_MS = 60_000L
    private const val GROW_MS = 5 * 60_000L
    private const val GAP_MS = 2_000L
    // Looks in a row that must find the same size.
    private const val STILL = 3
    private val taken = Collections.synchronizedSet(HashSet<Uri>())

    // Picks up a client's recording once it is whole; anyone else's is never opened. who: the one person the call was with, as its
    // notification named them, for a file whose name doesn't say.
    fun callEnded(ctx: Context, start: Long, end: Long, who: String?) {
        if (!allowed(ctx) || ClientList.all(ctx).isEmpty() || Prefs.callsPaused(ctx)) return
        thread(name = "mitten-call-ended") {
            val lock = ctx.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mitten:call-ended").apply { acquire(LOOK_MS + GROW_MS) }
            try {
                val sizes = HashMap<Uri, List<Long>>()
                val since = SystemClock.elapsedRealtime()
                fun past() = SystemClock.elapsedRealtime() - since
                while (past() < LOOK_MS || past() < GROW_MS && sizes.any { (uri, s) -> uri !in taken && s.takeLast(2).distinct().size > 1 }) {
                    Thread.sleep(GAP_MS)
                    for (row in rows(ctx)) {
                        val r = row.r
                        if (r.uri in taken || !CallFile.ofCall(r.file, row.written, start, end, ZoneId.systemDefault())) continue
                        // A new file while another call is on may be of that one and not whole yet, and after it one that names nobody may still be.
                        if (r.uri !in sizes && (NotifReader.inCall() || r.who == null && NotifReader.callAt > end)) continue
                        val with = r.who ?: who ?: continue
                        if (!client(ctx, with)) continue
                        val s = sizes[r.uri].orEmpty() + size(ctx, r.uri)
                        sizes[r.uri] = s
                        if (s.size < STILL || s.takeLast(STILL).distinct().size > 1 || CallFile.empty(s.last(), CallFile.MIN_MS) || !taken.add(r.uri)) continue
                        Log.i("mitten", "a client's recorded call is whole, ${past() / 1000} s after it ended")
                        CallService.start(ctx, r.copy(who = with, at = if (r.who == null) start else r.at), auto = true)
                    }
                }
            } catch (e: Exception) {
                Log.w("mitten", "couldn't look for a recorded call", e)
            } finally {
                if (lock.isHeld) lock.release()
            }
        }
    }

    // MediaStore's own size is only as fresh as its last scan.
    private fun size(ctx: Context, uri: Uri): Long = runCatching { ctx.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } }.getOrNull() ?: 0

    // who: a contact's name or a number, as the dialer wrote it. A name alone could be someone else's, so its contact must hold the client's number.
    fun client(ctx: Context, who: String): Boolean {
        val iso = Contacts.country(ctx)
        val number = Contacts.isNumber(who)
        val named = ClientList.all(ctx).filter { (name, n) -> n.isNotEmpty() && (number || name.trim().equals(who.trim(), ignoreCase = true)) }
        if (named.isEmpty()) return false
        val theirs = (if (number) listOf(who) else Contacts.numbers(ctx, who)).map { Contacts.e164(it, iso) }
        return named.any { (_, n) -> Contacts.e164(n, iso) in theirs }
    }

    // ended: when the file was last written, which is when the call ended; null for a copy, whose date is its own.
    fun named(uri: Uri, file: String, ms: Long, ended: Long?): Recording {
        val n = CallFile.read(file)
        return Recording(uri, file, n?.who, n?.at?.let { CallFile.millis(it, ZoneId.systemDefault()) } ?: ended?.minus(ms), ms)
    }
}
