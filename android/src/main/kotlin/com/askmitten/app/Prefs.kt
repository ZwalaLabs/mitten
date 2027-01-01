package com.askmitten.app

import android.content.Context
import android.content.pm.ApplicationInfo
import org.json.JSONArray

// Choices from "how i behave" in Settings, and small notes the app keeps for itself.
object Prefs {
    private const val LISTEN = "listen_on_open"
    // Named before "routine" became one kind of three; renaming it would forget what users already deleted.
    private const val DELETED = "deleted_routines"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("mitten", Context.MODE_PRIVATE)

    // Whether holding power opens the sheet already listening; off, it opens ready to type or tap the mic.
    fun listenOnOpen(ctx: Context) = prefs(ctx).getBoolean(LISTEN, true)

    fun setListenOnOpen(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(LISTEN, on).apply()

    private const val STEPS = "show_steps"

    // Off by default: the sheet shows only what the user needs; on, it shows each step and lets words be added mid-task.
    fun showSteps(ctx: Context) = prefs(ctx).getBoolean(STEPS, false)

    fun setShowSteps(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(STEPS, on).apply()

    private const val SPEAK = "speak_answers"

    // Off, an answer is spoken only when the task asks for it or a saved task was set to read aloud.
    fun speakAnswers(ctx: Context) = prefs(ctx).getBoolean(SPEAK, true)

    fun setSpeakAnswers(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(SPEAK, on).apply()

    private const val TWO_SIDED = "two_sided_apps"

    // Chat apps seen to put the user's messages on their own side, so a screen of only the other person's reads as theirs.
    fun twoSided(ctx: Context, pkg: String) = pkg in prefs(ctx).getStringSet(TWO_SIDED, null).orEmpty()

    fun setTwoSided(ctx: Context, pkg: String) {
        if (!twoSided(ctx, pkg)) prefs(ctx).edit().putStringSet(TWO_SIDED, prefs(ctx).getStringSet(TWO_SIDED, null).orEmpty() + pkg).apply()
    }

    private const val PRIVATE_APPS = "private_apps"

    fun privateApps(ctx: Context): Set<String> = prefs(ctx).getStringSet(PRIVATE_APPS, null).orEmpty().toSet()

    fun setPrivateApps(ctx: Context, pkgs: Set<String>) = prefs(ctx).edit().putStringSet(PRIVATE_APPS, pkgs).apply()

    private const val TAB = "show_tab"

    fun showTab(ctx: Context) = prefs(ctx).getBoolean(TAB, true)

    fun setShowTab(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(TAB, on).apply()

    private const val ASK_FIRST = "ask_first"
    private const val LAST_RULE_ID = "last_rule_id"

    fun lastRuleId(ctx: Context) = prefs(ctx).getInt(LAST_RULE_ID, 0)

    fun setLastRuleId(ctx: Context, id: Int) = prefs(ctx).edit().putInt(LAST_RULE_ID, id).apply()

    // Off by default: Mitten sends, deletes, changes and runs rules without asking. On, it asks first as it used to.
    fun askFirst(ctx: Context) = prefs(ctx).getBoolean(ASK_FIRST, false)

    fun setAskFirst(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(ASK_FIRST, on).apply()

    private const val TOLD_PENDING = "tell_pending_saved"

    fun tellPendingSaved(ctx: Context) = prefs(ctx).getBoolean(TOLD_PENDING, false)

    fun setTellPendingSaved(ctx: Context) = prefs(ctx).edit().putBoolean(TOLD_PENDING, true).apply()

    private const val EXPORT_NAME = "export_name"

    // What WhatsApp calls the user in a shared chat, so a chat only they have written in isn't taken for the client's.
    fun exportName(ctx: Context) = prefs(ctx).getString(EXPORT_NAME, null)

    fun setExportName(ctx: Context, name: String) = prefs(ctx).edit().putString(EXPORT_NAME, name).apply()

    private const val USAGE = "usage_stats"

    fun usageStats(ctx: Context) = prefs(ctx).getBoolean(USAGE, true)

    fun setUsageStats(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(USAGE, on).apply()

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

    private const val RETRIES = "retry_nonces"

    // Each Try again gets its own nonce, kept here so it still works after a restart and starts one run.
    @Synchronized
    fun retryNonce(ctx: Context): String {
        val n = java.util.UUID.randomUUID().toString()
        val all = (prefs(ctx).getString(RETRIES, "").orEmpty().split(',').filter { it.isNotEmpty() } + n).takeLast(50)
        prefs(ctx).edit().putString(RETRIES, all.joinToString(",")).apply()
        return n
    }

    @Synchronized
    fun takeRetry(ctx: Context, n: String): Boolean {
        val all = prefs(ctx).getString(RETRIES, "").orEmpty().split(',').filter { it.isNotEmpty() }
        if (n.isEmpty() || n !in all) return false
        prefs(ctx).edit().putString(RETRIES, (all - n).joinToString(",")).apply()
        return true
    }

    // A Try again that couldn't start keeps its nonce, so its button still works.
    @Synchronized
    fun keepRetry(ctx: Context, n: String) {
        val all = prefs(ctx).getString(RETRIES, "").orEmpty().split(',').filter { it.isNotEmpty() }
        if (n !in all) prefs(ctx).edit().putString(RETRIES, (all + n).takeLast(50).joinToString(",")).apply()
    }

    // The last few one-time tasks, routines and rules the user deleted, as "schedule:ID" or "rule:TASK", so Home stops quoting their runs.
    fun deleted(ctx: Context): List<String> = runCatching {
        JSONArray(prefs(ctx).getString(DELETED, "[]")).let { a -> (0 until a.length()).map { a.getString(it) } }
    }.getOrElse { emptyList() }

    @Synchronized
    fun markDeleted(ctx: Context, key: String) =
        prefs(ctx).edit().putString(DELETED, JSONArray(RunLog.addGone(deleted(ctx), key)).toString()).apply()

    private const val CALLS_BACK = "calls_back_at"
    private const val DAY_MS = 86_400_000L

    // Whether the allowance ran out while writing out a call and isn't back yet. It is back within a day, so a longer wait means the phone's clock was changed.
    fun callsPaused(ctx: Context) = prefs(ctx).getLong(CALLS_BACK, 0) - System.currentTimeMillis() in 1..DAY_MS

    fun setCallsBackAt(ctx: Context, at: Long) = prefs(ctx).edit().putLong(CALLS_BACK, at).apply()

    private const val VERSION_CHECKED = "version_checked_at"
    private const val LATEST_VERSION = "latest_version"
    private const val TOLD_VERSION = "told_version"

    fun versionCheckedAt(ctx: Context) = prefs(ctx).getLong(VERSION_CHECKED, 0)

    fun setVersionCheckedAt(ctx: Context, at: Long) = prefs(ctx).edit().putLong(VERSION_CHECKED, at).apply()

    fun latestVersion(ctx: Context) = prefs(ctx).getString(LATEST_VERSION, "").orEmpty()

    fun setLatestVersion(ctx: Context, v: String) = prefs(ctx).edit().putString(LATEST_VERSION, v).apply()

    fun toldVersion(ctx: Context) = prefs(ctx).getString(TOLD_VERSION, "").orEmpty()

    fun setToldVersion(ctx: Context, v: String) = prefs(ctx).edit().putString(TOLD_VERSION, v).apply()
}
