package com.askmitten.app

import android.content.Context
import android.content.pm.ApplicationInfo
import org.json.JSONArray

// Choices from "how i behave" in Settings, and small notes the app keeps for itself.
object Prefs {
    private const val LISTEN = "listen_on_open"
    private const val DELETED = "deleted_routines"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("mitten", Context.MODE_PRIVATE)

    // Whether holding power opens the sheet already listening; off, it opens ready to type or tap the mic.
    fun listenOnOpen(ctx: Context) = prefs(ctx).getBoolean(LISTEN, true)

    fun setListenOnOpen(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(LISTEN, on).apply()

    private const val ASK_FIRST = "ask_first"

    // Off by default: Mitten sends, deletes, changes and runs rules without asking. On, it asks first as it used to.
    fun askFirst(ctx: Context) = prefs(ctx).getBoolean(ASK_FIRST, false)

    fun setAskFirst(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(ASK_FIRST, on).apply()

    private const val ENGINE = "engine"
    const val AUTO = "auto"
    const val APP = "app"
    const val TERMUX = "termux"

    // Which loop runs tasks: the one inside this app, or pi in Termux. Auto is the app's own: every install reaches a model through the proxy.
    // Termux is a developer path: a release build always uses its own loop and never asks anyone to install Termux.
    fun engine(ctx: Context): String {
        if (ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return APP
        return prefs(ctx).getString(ENGINE, AUTO) ?: AUTO
    }

    fun setEngine(ctx: Context, e: String) = prefs(ctx).edit().putString(ENGINE, e).apply()

    fun inApp(ctx: Context) = engine(ctx) != TERMUX

    // The last few one-time tasks, routines and rules the user deleted, as "schedule:ID" or "rule:TASK", so Home stops quoting their runs.
    fun deleted(ctx: Context): List<String> = runCatching {
        JSONArray(prefs(ctx).getString(DELETED, "[]")).let { a -> (0 until a.length()).map { a.getString(it) } }
    }.getOrElse { emptyList() }

    @Synchronized
    fun markDeleted(ctx: Context, key: String) =
        prefs(ctx).edit().putString(DELETED, JSONArray(RunLog.addGone(deleted(ctx), key)).toString()).apply()
}
