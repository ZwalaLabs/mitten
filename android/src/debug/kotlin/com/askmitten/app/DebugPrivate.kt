package com.askmitten.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

// Debug only: evals set the apps Mitten stays out of, since only its own page changes them: --es pkgs "a.b,c.d", or none.
class DebugPrivate : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        val want = i.getStringExtra("pkgs").orEmpty().split(',').filter { it.isNotBlank() }.toSet()
        (Prefs.privateApps(ctx) - want).forEach { PrivateApps.set(ctx, it, false) }
        (want - Prefs.privateApps(ctx)).forEach { PrivateApps.set(ctx, it, true) }
        Log.i("mitten", "private apps: ${Prefs.privateApps(ctx).size}")
    }
}
