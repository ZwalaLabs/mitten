// Delivering the Binder through IActivityManager.getContentProviderExternal and IContentProvider.call follows Shizuku's
// starter/ServiceStarter.java and IContentProviderCompat.java (https://github.com/RikkaApps/Shizuku, Apache-2.0, Copyright RikkaApps).
package com.askmitten.app

import android.content.AttributionSource
import android.content.pm.ProviderInfo
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Parcelable
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.io.DataOutputStream
import java.io.File

// Runs as the shell user (uid 2000) in its own app_process, started through adbd by Shell.start, and outlives that adb
// connection. It hands Mitten a Binder through ShellProvider and answers only Mitten's uid. Uses no Mitten class that needs a Context.
object ShellHelper {
    const val VERSION = 2
    const val EXEC = IBinder.FIRST_CALL_TRANSACTION
    const val INFO = IBinder.FIRST_CALL_TRANSACTION + 1
    const val EXIT = IBinder.FIRST_CALL_TRANSACTION + 2
    private const val TAG = "mitten-shell-helper"
    // While Mitten's process is gone: look again soon after a crash or update, then rarely, so a force-stopped Mitten costs nothing.
    private val WAIT_MS = longArrayOf(1000, 2000, 2000, 5000, 10_000, 30_000, 60_000)

    // Held so the death link to Mitten's token stays registered.
    private var token: IBinder? = null

    @JvmStatic
    fun main(args: Array<String>) {
        val authority = args[0]
        val uid = args[1].toInt()
        val pkg = authority.removeSuffix(".shell")
        val apk = System.getProperty("java.class.path").orEmpty()
        killOthers("$pkg:shell")
        Looper.prepareMainLooper()
        val binder = HelperBinder(uid)
        if (!deliver(binder, authority, uid, pkg, apk)) {
            Log.e(TAG, "could not reach $authority")
            System.exit(1)
        }
        Log.i(TAG, "up pid=${Process.myPid()} uid=${Process.myUid()} for $pkg uid $uid")
        watch(binder, authority, uid, pkg, apk)
        Looper.loop()
    }

    // When Mitten's process dies the helper stays, and hands the Binder over again once Mitten runs; it exits once Mitten's APK is replaced or removed.
    private fun watch(binder: IBinder, authority: String, uid: Int, pkg: String, apk: String) {
        val t = token ?: return
        t.linkToDeath({
            Log.i(TAG, "mitten died, waiting for it")
            Thread {
                var i = 0
                while (true) {
                    Thread.sleep(WAIT_MS[minOf(i++, WAIT_MS.size - 1)])
                    if (!File(apk).exists()) { Log.i(TAG, "apk gone, exiting"); System.exit(0) }
                    if (running(pkg) && deliver(binder, authority, uid, pkg, apk)) { watch(binder, authority, uid, pkg, apk); break }
                }
            }.start()
        }, 0)
    }

    // The provider must belong to the uid this helper serves and run the APK it was started from: an app that took Mitten's
    // authority first would otherwise get the Binder (it still couldn't call it, but Mitten would never hear from the helper).
    private fun deliver(binder: IBinder, authority: String, uid: Int, pkg: String, apk: String): Boolean = try {
        val am = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null)
        val amClass = Class.forName("android.app.IActivityManager")
        val holder = amClass.getMethod("getContentProviderExternal", String::class.java, Int::class.javaPrimitiveType, IBinder::class.java, String::class.java)
            .invoke(am, authority, uid / 100000, null, authority)
        try {
            val owner = (holder?.javaClass?.getField("info")?.get(holder) as ProviderInfo?)?.applicationInfo
            if (holder == null || owner == null || owner.uid != uid || owner.packageName != pkg || owner.sourceDir != apk) {
                Log.e(TAG, "refusing $authority: owned by ${owner?.packageName} uid ${owner?.uid}, apk ${owner?.sourceDir}")
                false
            } else {
                val provider = holder.javaClass.getField("provider").get(holder)
                val cp = Class.forName("android.content.IContentProvider")
                val extras = Bundle().apply { putBinder("binder", binder) }
                val reply = cp.getMethod("call", AttributionSource::class.java, String::class.java, String::class.java, String::class.java, Bundle::class.java)
                    .invoke(provider, AttributionSource.Builder(Process.myUid()).build(), authority, "binder", null, extras) as Bundle?
                token = reply?.getBinder("token")
                token != null
            }
        } finally {
            runCatching { amClass.getMethod("removeContentProviderExternal", String::class.java, IBinder::class.java).invoke(am, authority, null) }
        }
    } catch (e: Throwable) {
        Log.e(TAG, "deliver failed", e)
        false
    }

    private fun pids(cmdline: String) = File("/proc").listFiles().orEmpty().mapNotNull { d ->
        d.name.toIntOrNull()?.takeIf { runCatching { File(d, "cmdline").readText().substringBefore('\u0000') == cmdline }.getOrDefault(false) }
    }

    private fun running(pkg: String) = pids(pkg).isNotEmpty()

    private fun killOthers(name: String) = pids(name).filter { it != Process.myPid() }.forEach { Process.killProcess(it) }

    private class HelperBinder(private val uid: Int) : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code !in EXEC..EXIT) return super.onTransact(code, data, reply, flags)
            val caller = getCallingUid()
            if (caller != uid) {
                Log.w(TAG, "refused uid $caller (code $code)")
                return false
            }
            when (code) {
                EXEC -> {
                    val command = data.readString().orEmpty()
                    val pipe = ParcelFileDescriptor.createPipe()
                    Thread { run(command, pipe[1]) }.start()
                    pipe[0].writeToParcel(reply!!, Parcelable.PARCELABLE_WRITE_RETURN_VALUE)
                }
                INFO -> { reply!!.writeInt(VERSION); reply.writeInt(Process.myPid()) }
                EXIT -> { Log.i(TAG, "exit asked"); Handler(Looper.getMainLooper()).postDelayed({ System.exit(0) }, 100) }
            }
            return true
        }

        // Frame: exit code, length, then stdout and stderr together. Every command is logged here, whatever Mitten's code does.
        private fun run(command: String, out: ParcelFileDescriptor) {
            val t0 = SystemClock.elapsedRealtime()
            DataOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(out)).use { o ->
                val (code, bytes) = try {
                    val p = ProcessBuilder("/system/bin/sh", "-c", command).redirectErrorStream(true).start()
                    val b = p.inputStream.readBytes()
                    p.waitFor() to b
                } catch (e: Exception) {
                    -1 to e.toString().toByteArray()
                }
                Log.i(TAG, "exec exit=$code ${SystemClock.elapsedRealtime() - t0}ms: $command")
                o.writeInt(code)
                o.writeInt(bytes.size)
                o.write(bytes)
            }
        }
    }
}
