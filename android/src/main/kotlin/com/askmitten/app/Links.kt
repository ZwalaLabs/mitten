package com.askmitten.app

import java.net.URL

// What a link is: a web page, or an app link (upi:, intent:, market:) that a tap in someone else's message must not open.
object Links {
    fun web(url: String?) = url != null && Regex("^https?://", RegexOption.IGNORE_CASE).containsMatchIn(url.trim())

    // Null when there is no host to name ("https:///evil.example", "http:evil.example"), which a browser may read differently.
    fun host(url: String?): String? = runCatching { URL(url!!.trim()).host.lowercase().trim('[', ']').trimEnd('.') }.getOrNull()
        ?.takeIf { it.isNotEmpty() && HOST_CHARS.matches(it) }

    private val HOST_CHARS = Regex("^[\\p{L}\\p{N}._-]+$|^[0-9a-f:.]+$")
}
