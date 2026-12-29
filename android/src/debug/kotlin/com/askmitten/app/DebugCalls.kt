package com.askmitten.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.io.File
import kotlin.concurrent.thread

// Debug only. scripts/calls.sh starts this and reads files/debug-calls.txt, whose last line is the id of its own start. A file, not
// the log, since a real phone's recordings are named after people.
class DebugCalls : BroadcastReceiver() {
    override fun onReceive(context: Context, i: Intent) {
        val ctx = context.applicationContext
        val file = i.getStringExtra("file")
        thread {
            val out = runCatching {
                val found = Recordings.list(ctx)
                val one = found.firstOrNull { it.file == file }
                when {
                    i.getStringExtra("do") == "list" -> (if (Recordings.allowed(ctx)) "" else "no access to recordings\n") + found.joinToString("\n") { "${it.ms}\t${it.at?.let { t -> Wording.at(ctx, t) }}\t${it.who}\t${it.file}" }
                    one == null -> "no such recording"
                    i.getStringExtra("do") == "convert" -> convert(ctx, one)
                    else -> Calls.add(ctx, one) { CallNotes.read(ctx, it.id) } ?: "added"
                }
            }.getOrElse { "failed: $it" }
            File(ctx.filesDir, "debug-calls.txt").writeText("$out\n${i.getStringExtra("id")}\n")
        }
    }

    private fun convert(ctx: Context, r: Recording): String {
        val dir = File(ctx.filesDir, "debug-calls").apply { deleteRecursively(); mkdirs() }
        val source = File(dir, "source")
        ctx.contentResolver.openInputStream(r.uri)!!.use { i -> source.outputStream().use { i.copyTo(it) } }
        val t0 = System.nanoTime()
        val sound = File(dir, "sound.ogg")
        val fits = CallAudio.convert(source, sound, Calls.MAX_MS)
        return "in ${CallAudio.length(source)} ms, ${source.length()} bytes, took ${(System.nanoTime() - t0) / 1_000_000} ms\n" +
            if (fits) "out ${CallAudio.length(sound)} ms, ${sound.length()} bytes" else "too long"
    }
}
