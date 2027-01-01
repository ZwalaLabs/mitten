package com.askmitten.app

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.telecom.TelecomManager

// The apps the user told Mitten to stay out of. Gate refuses them; only PrivateAppsScreen changes the list.
object PrivateApps {
    class App(val pkg: String, val label: String, val on: Boolean)

    // Listed ones first, the rest by name. A listed app always shows, even as the keyboard, or it could never be taken off again.
    fun all(ctx: Context): List<App> {
        val pm = ctx.packageManager
        val listed = Prefs.privateApps(ctx)
        val main = Intent(Intent.ACTION_MAIN)
        val home = pm.resolveActivity(Intent(main).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        val keyboard = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)?.substringBefore('/')
        return pm.queryIntentActivities(Intent(main).addCategory(Intent.CATEGORY_LAUNCHER), 0).groupBy { it.activityInfo.packageName }
            .filterKeys { it in listed || Gate.offLimits(it) == null && it != home && it != keyboard }
            .map { (pkg, icons) ->
                // One package can have several icons, such as Phone and Contacts; the app's own name leads.
                val own = icons.first().activityInfo.applicationInfo.loadLabel(pm).toString().trim()
                App(pkg, icons.map { it.loadLabel(pm).toString().trim() }.distinct().sortedBy { it != own }.joinToString(" and "), pkg in listed)
            }
            .sortedWith(compareByDescending<App> { it.on }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.label })
    }

    // An app that was removed keeps its place on the list, uncounted, for when it comes back.
    fun count(ctx: Context) = Prefs.privateApps(ctx).count { ctx.packageManager.getLaunchIntentForPackage(it) != null }

    // On some phones the call screen and missed calls are packages of their own, with no icon to switch off, so they go with the phone app.
    fun fill(ctx: Context) {
        val listed = Prefs.privateApps(ctx)
        val phone = listed.isNotEmpty() && runCatching { ctx.getSystemService(TelecomManager::class.java).defaultDialerPackage }.getOrNull() in listed
        Gate.privateApps = if (phone) listed + MittenService.IN_CALL_UI else listed
    }

    @Synchronized
    fun set(ctx: Context, pkg: String, on: Boolean) {
        val was = Gate.privateApps
        val listed = Prefs.privateApps(ctx)
        Prefs.setPrivateApps(ctx, if (on) listed + pkg else listed - pkg)
        fill(ctx)
        // What the last task said about the list, or quoted from an app now on it, no longer holds.
        if (Gate.privateApps != was) Agent.forgetLast()
        (Gate.privateApps - was).forEach {
            NotifReader.forget(ctx, it)
            Agent.forgetDraft(it)
            Rules.forget(ctx, it)
        }
        (was - Gate.privateApps).forEach(NotifReader::recall)
    }
}
