package com.askmitten.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import kotlin.concurrent.thread

// Debug only. `am broadcast -n com.askmitten.app.dev/com.askmitten.app.ShellProbe --es do pair|up|stop|status|run|set|list|adboff
// [--es code 123456] [--es cmd '…'] [--es name dark --es to on]` drives the built-in helper; results go to `logcat -s mitten-shell`.
class ShellProbe : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        val what = i.getStringExtra("do")
        val pending = goAsync()
        thread {
            val t0 = SystemClock.elapsedRealtime()
            val result = try {
                when (what) {
                    "pair" -> Shell.pair(ctx, i.getStringExtra("code").orEmpty()) ?: "ok"
                    "up" -> Shell.bringUp(ctx) ?: "ok"
                    "stop" -> { Shell.stop(); "stopped" }
                    "status" -> "running=${Shell.running} state=${Shell.state(ctx)} info=${Shell.info()}"
                    "set" -> PhoneSetting.set(ctx, i.getStringExtra("name").orEmpty(), i.getStringExtra("to").orEmpty(), false, Agent::afterRun) {}
                    "list" -> PhoneSetting.list(ctx).replace("\n", "; ")
                    "run" -> Shell.run(i.getStringExtra("cmd").orEmpty())?.let { r -> "exit=${r.code} out='${r.text.trim().take(400)}'" } ?: "not running"
                    // Turns USB and Wireless debugging off as a phone without a cable has them, so Android stops adbd, then back on.
                    "adboff" -> {
                        val cr = ctx.contentResolver
                        val before = Shell.info()
                        Settings.Global.putInt(cr, "adb_wifi_enabled", 0)
                        Settings.Global.putInt(cr, Settings.Global.ADB_ENABLED, 0)
                        Thread.sleep(10_000)
                        val after = "running=${Shell.running} info=${Shell.info()}"
                        Settings.Global.putInt(cr, Settings.Global.ADB_ENABLED, 1)
                        "before=$before after adbd stopped: $after"
                    }
                    else -> "unknown"
                }
            } catch (e: Exception) {
                Log.w(SHELL_TAG, "probe $what", e)
                "error ${e.message}"
            }
            Log.i(SHELL_TAG, "probe $what: $result (${SystemClock.elapsedRealtime() - t0}ms)")
            pending.finish()
        }
    }
}
