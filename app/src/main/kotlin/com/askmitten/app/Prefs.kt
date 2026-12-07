package com.askmitten.app

import android.content.Context

// Choices from "how i behave" in Settings.
object Prefs {
    private const val LISTEN = "listen_on_open"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("mitten", Context.MODE_PRIVATE)

    // Whether holding power opens the sheet already listening; off, it opens ready to type or tap the mic.
    fun listenOnOpen(ctx: Context) = prefs(ctx).getBoolean(LISTEN, true)

    fun setListenOnOpen(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(LISTEN, on).apply()
}
