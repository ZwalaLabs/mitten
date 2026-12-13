package com.askmitten.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import kotlin.concurrent.thread

// Debug only. `am broadcast -n com.askmitten.app.dev/com.askmitten.app.ShellProbe --es do ask|pair|start|run|stop|status|autostart
// [--es code 123456] [--es cmd '…']` drives the embedded shell spike; results go to `logcat -s mitten-shell`.
// `--es do shot [--ei display N]` saves the agent's second screen (or display N) to files/shot.png.
class ShellProbe : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        val what = i.getStringExtra("do")
        if (what == "ask") return Shell.askForCode(ctx)
        val pending = goAsync()
        thread {
            val t0 = SystemClock.elapsedRealtime()
            val result = try {
                when (what) {
                    "pair" -> Shell.pairAndStart(ctx, i.getStringExtra("code").orEmpty()) ?: "ok"
                    "start" -> Shell.start(ctx) ?: "ok"
                    "autostart" -> Shell.autoStart(ctx) ?: "ok"
                    "stop" -> { Shell.stop(); "stopped" }
                    "shot" -> shot(ctx, i.getIntExtra("display", SecondScreen.id))
                    "status" -> "running=${Shell.running} info=${Shell.info()}"
                    "run" -> Shell.exec(i.getStringExtra("cmd").orEmpty()).let { r ->
                        val png = r.out.size > 8 && r.out[1] == 'P'.code.toByte() && r.out[2] == 'N'.code.toByte()
                        "exit=${r.code} bytes=${r.out.size} " + if (png) "png" else "out='${r.text.trim().take(400)}'"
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

    private fun shot(ctx: Context, display: Int): String {
        val svc = MittenService.service() ?: return "no service"
        val done = java.util.concurrent.CountDownLatch(1)
        var out = "timed out"
        svc.takeScreenshot(display, ctx.mainExecutor, object : android.accessibilityservice.AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(r: android.accessibilityservice.AccessibilityService.ScreenshotResult) {
                val hw = android.graphics.Bitmap.wrapHardwareBuffer(r.hardwareBuffer, r.colorSpace)
                val bmp = hw?.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
                r.hardwareBuffer.close()
                java.io.File(ctx.filesDir, "shot.png").outputStream().use { bmp?.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                out = "display $display ${bmp?.width}x${bmp?.height}"
                done.countDown()
            }

            override fun onFailure(code: Int) {
                out = "display $display failed $code"
                done.countDown()
            }
        })
        done.await(10, java.util.concurrent.TimeUnit.SECONDS)
        return out
    }
}
