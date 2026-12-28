package com.askmitten.app

import android.content.Context
import java.io.File

// Debug only, until the people pages hold the real list: files/test-clients, one NAME|NUMBER a line, written by scripts/calls.sh clients.
object ClientList {
    fun all(ctx: Context): List<Pair<String, String>> = File(ctx.filesDir, "test-clients").takeIf { it.isFile }?.readLines().orEmpty()
        .filter { it.isNotBlank() }.map { it.substringBefore('|').trim() to it.substringAfter('|', "").trim() }
}
