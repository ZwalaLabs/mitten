package com.askmitten.app

import android.content.Context
import android.content.Intent
import android.provider.Settings

// The apps the user told Mitten to stay out of. Gate refuses them; only PrivateAppsScreen changes the list.
object PrivateApps {
    class App(val pkg: String, val label: String)

    private fun entries(ctx: Context, category: String) =
        ctx.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(category), 0)

    // Listed ones first, the rest by name. A listed app always shows, even as the keyboard, or it could never be taken off again.
    fun all(ctx: Context): List<App> {
        val listed = Gate.privateApps
        val home = entries(ctx, Intent.CATEGORY_HOME).map { it.activityInfo.packageName }
        val keyboard = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)?.substringBefore('/')
        return entries(ctx, Intent.CATEGORY_LAUNCHER).groupBy({ it.activityInfo.packageName }, { it.loadLabel(ctx.packageManager).toString().trim() })
            .filterKeys { it in listed || Gate.offLimits(it) == null && it !in home && it != keyboard }
            .map { (pkg, labels) -> App(pkg, labels.distinct().joinToString(" and ")) }
            .sortedWith(compareByDescending<App> { it.pkg in listed }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.label })
    }

    // An app that was removed keeps its place on the list, uncounted, for when it comes back.
    fun count(ctx: Context) = Gate.privateApps.count { ctx.packageManager.getLaunchIntentForPackage(it) != null }

    @Synchronized
    fun set(ctx: Context, pkg: String, on: Boolean) {
        val next = if (on) Gate.privateApps + pkg else Gate.privateApps - pkg
        Prefs.setPrivateApps(ctx, next)
        Gate.privateApps = next
        if (on) {
            NotifReader.forget(ctx, pkg)
            Rules.forget(ctx, pkg)
        } else NotifReader.recall(pkg)
    }
}
