package com.askmitten.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import java.io.DataInputStream
import kotlin.concurrent.thread

const val SHELL_TAG = "mitten-shell"

// Shell-level rights without Shizuku: pair once with Wireless debugging, then start ShellHelper as the shell user through
// this phone's own adbd and talk to it over the Binder it hands back.
object Shell {
    private const val CHANNEL = "setup"
    private const val NOTE = 7301
    private const val CODE = "code"

    @Volatile private var helper: IBinder? = null
    private val lock = Object()
    // ShellHelper links to this Binder's death to learn Mitten's process died.
    val token: IBinder = Binder()

    val running get() = helper?.pingBinder() == true

    fun binder(): IBinder? = helper?.takeIf { it.pingBinder() }

    fun received(b: IBinder) = synchronized(lock) { helper = b; lock.notifyAll() }

    class Result(val code: Int, val out: ByteArray) {
        val text get() = String(out)
    }

    fun exec(command: String): Result {
        val b = helper ?: error("the shell helper isn't running")
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeString(command)
            check(b.transact(ShellHelper.EXEC, data, reply, 0)) { "the shell helper refused" }
            val pfd = ParcelFileDescriptor.CREATOR.createFromParcel(reply)
            DataInputStream(ParcelFileDescriptor.AutoCloseInputStream(pfd)).use {
                val code = it.readInt()
                return Result(code, ByteArray(it.readInt()).also(it::readFully))
            }
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    fun info(): Pair<Int, Int>? {
        val b = helper ?: return null
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            if (b.transact(ShellHelper.INFO, data, reply, 0)) reply.readInt() to reply.readInt() else null
        } catch (e: Exception) { null } finally { data.recycle(); reply.recycle() }
    }

    fun stop() {
        val b = helper ?: return
        helper = null
        runCatching { b.transact(ShellHelper.EXIT, Parcel.obtain(), null, IBinder.FLAG_ONEWAY) }
    }

    // Connects to adbd with the paired key and starts the helper. Blocking: call off the main thread. Returns the reason on failure.
    fun start(ctx: Context, discoverMs: Long = 5000): String? {
        val t0 = SystemClock.elapsedRealtime()
        val port = Adb.discover(ctx, Adb.CONNECT, discoverMs) ?: return "wireless debugging is off or not on Wi-Fi"
        val t1 = SystemClock.elapsedRealtime()
        stop()
        val out = try {
            AdbConnection(AdbKey(ctx), port).connect().use { it.shell(command(ctx)) }
        } catch (e: Exception) {
            Log.w(SHELL_TAG, "adb connect failed", e)
            return "adbd refused: pair again (${e.message})"
        }
        val t2 = SystemClock.elapsedRealtime()
        synchronized(lock) {
            // app_process takes 3-5 s to bring the helper up on a busy emulator.
            val until = t2 + 15_000
            while (!running && SystemClock.elapsedRealtime() < until) lock.wait(until - SystemClock.elapsedRealtime())
        }
        Log.i(SHELL_TAG, "start discover=${t1 - t0}ms adb=${t2 - t1}ms helper=${SystemClock.elapsedRealtime() - t2}ms port=$port out='${out.trim()}' running=$running")
        return if (running) null else "the helper didn't start: ${out.trim()}"
    }

    private fun command(ctx: Context): String {
        val apk = ctx.applicationInfo.sourceDir
        // adbd's legacy shell runs on a pty: until setsid() takes effect, the pty hangup when sh exits can kill the helper (1 in 5 starts).
        return "trap '' HUP; CLASSPATH='$apk' setsid /system/bin/app_process /system/bin --nice-name=${ctx.packageName}:shell " +
            "${ShellHelper::class.java.name} ${ctx.packageName}.shell ${Process.myUid()} </dev/null >/dev/null 2>&1 &"
    }

    // Posts the pairing notification and opens Developer options at Wireless debugging; the user types the code into the
    // notification so the pairing dialog stays open.
    fun askForCode(ctx: Context, text: String = "In Wireless debugging, tap Pair device with pairing code, then type the 6-digit code here.") {
        val reply = PendingIntent.getBroadcast(
            ctx, NOTE, Intent(ctx, PairReceiver::class.java),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val action = Notification.Action.Builder(null, "Enter code", reply)
            .addRemoteInput(RemoteInput.Builder(CODE).setLabel("Pairing code").build())
            .build()
        notify(ctx, "Pair Mitten", text, action)
        ctx.startActivity(
            Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                .putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    fun pairAndStart(ctx: Context, code: String): String? {
        val t0 = SystemClock.elapsedRealtime()
        val port = Adb.discover(ctx, Adb.PAIRING, 8000)
            ?: return "the pairing dialog is closed: tap Pair device with pairing code again".also { askForCode(ctx, it) }
        val t1 = SystemClock.elapsedRealtime()
        try {
            Adb.pair(AdbKey(ctx), port, code.trim())
        } catch (e: Exception) {
            Log.w(SHELL_TAG, "pair failed", e)
            return "pairing failed: check the code and try again (${e.message})".also { askForCode(ctx, it) }
        }
        val t2 = SystemClock.elapsedRealtime()
        Log.i(SHELL_TAG, "paired discover=${t1 - t0}ms pair=${t2 - t1}ms")
        start(ctx)?.let { return it }
        // Lets Mitten turn Wireless debugging on by itself after a reboot (see ShellBoot).
        exec("pm grant ${ctx.packageName} ${Manifest.permission.WRITE_SECURE_SETTINGS}")
        return null
    }

    // After a reboot: on Wi-Fi and with WRITE_SECURE_SETTINGS, turn Wireless debugging on, start the helper, and turn it back off.
    fun autoStart(ctx: Context): String? {
        if (ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) != PackageManager.PERMISSION_GRANTED) return "no WRITE_SECURE_SETTINGS"
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        if (cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) return "not on Wi-Fi"
        val cr = ctx.contentResolver
        val was = Settings.Global.getInt(cr, "adb_wifi_enabled", 0)
        Settings.Global.putInt(cr, "adb_wifi_enabled", 1)
        val result = start(ctx, discoverMs = 10_000)
        if (was == 0) Settings.Global.putInt(cr, "adb_wifi_enabled", 0)
        Log.i(SHELL_TAG, "autostart was=$was result=${result ?: "ok"} running=$running")
        return result
    }

    fun notify(ctx: Context, title: String, text: String, action: Notification.Action? = null) {
        val m = ctx.getSystemService(NotificationManager::class.java)
        m.createNotificationChannel(NotificationChannel(CHANNEL, "Setup", NotificationManager.IMPORTANCE_HIGH))
        val n = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_pebble_small)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setOnlyAlertOnce(true)
            .apply { if (action != null) addAction(action) }
            .build()
        m.notify(NOTE, n)
    }

    class PairReceiver : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(CODE)?.toString() ?: return
            notify(ctx, "Pairing…", "Connecting to Wireless debugging.")
            val pending = goAsync()
            thread {
                try {
                    val err = pairAndStart(ctx, code)
                    if (err == null) notify(ctx, "Mitten is set up", "Mitten can now change settings by itself. You can leave Wireless debugging.")
                    Log.i(SHELL_TAG, "pair from notification: ${err ?: "ok"}")
                } finally {
                    pending.finish()
                }
            }
        }
    }

    class Boot : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
            val pending = goAsync()
            thread { try { autoStart(ctx) } finally { pending.finish() } }
        }
    }
}

// Only the shell user may hand Mitten a helper Binder; any other caller could pose as the helper and read Mitten's commands.
class ShellProvider : ContentProvider() {
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (Binder.getCallingUid() != 2000 || method != "binder") return null
        val b = extras?.getBinder("binder") ?: return null
        Shell.received(b)
        Log.i(SHELL_TAG, "helper binder received")
        return Bundle().apply { putBinder("token", Shell.token) }
    }

    override fun onCreate() = true
    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<out String>?) = 0
}
