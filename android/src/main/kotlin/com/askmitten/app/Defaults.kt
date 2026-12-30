package com.askmitten.app

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import android.provider.Telephony
import android.telecom.TelecomManager

// The phone's own default app for each kind Android has one for, else the only installed app of that kind. The user's choices
// for kinds Android has none for (rides, food) are memory facts, so they reach the agent in <about-the-user>.
object Defaults {
    private fun apps(ctx: Context, private: Boolean): List<Pair<String, String>> = listOf(
        "browser" to only(ctx, Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).addCategory(Intent.CATEGORY_BROWSABLE)),
        "calls" to runCatching { ctx.getSystemService(TelecomManager::class.java)?.defaultDialerPackage }.getOrNull(),
        "texts" to runCatching { Telephony.Sms.getDefaultSmsPackage(ctx) }.getOrNull(),
        "maps" to only(ctx, Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=cafe"))),
        "music" to only(ctx, Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)),
        "assistant" to only(ctx, Intent(Intent.ACTION_ASSIST)),
    ).mapNotNull { (kind, pkg) -> pkg?.takeIf { private || !Gate.isPrivate(it) }?.let { kind to label(ctx.packageManager, it) } }

    // private: with the apps the user keeps private, which only their own screens may name.
    fun summary(ctx: Context, private: Boolean = true) = runCatching { apps(ctx, private) }.getOrDefault(emptyList()).joinToString(", ") { (kind, app) -> "$kind $app" }

    // The user's chosen app for i, or the only one that handles it; null when Android would show its picker.
    private fun only(ctx: Context, i: Intent): String? {
        val pm = ctx.packageManager
        // Mitten answers ASSIST itself, in the release and the debug build.
        val all = pm.queryIntentActivities(i, PackageManager.MATCH_DEFAULT_ONLY).map { it.activityInfo.packageName }
            .filter { !it.startsWith(ctx.packageName.removeSuffix(".dev")) }.distinct()
        val best = pm.resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        return best?.takeIf { it in all } ?: all.singleOrNull()
    }

    private fun label(pm: PackageManager, pkg: String) =
        runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
}
