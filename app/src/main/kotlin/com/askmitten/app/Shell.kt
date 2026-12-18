package com.askmitten.app

import android.Manifest
import android.app.Activity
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
import android.database.ContentObserver
import android.database.Cursor
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import java.io.DataInputStream
import java.net.ConnectException
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLException
import kotlin.concurrent.thread

const val SHELL_TAG = "mitten-shell"

// One-step settings without a laptop or another app: Mitten pairs once with this phone's own Wireless debugging, starts
// ShellHelper as the shell user through adbd, and talks to it over the Binder the helper hands back through ShellProvider.
object Shell {
    enum class State { ON, STARTING, OFF, NO_WIFI, DEV_OFF, PAIR_AGAIN, FAILED, UNSUPPORTED }

    private const val CHANNEL = "setup"
    private const val NOTE = 7301
    private const val CODE = "code"
    private const val PAIRED = "shell_paired"
    private const val TOLD = "shell_down_told"
    private const val ADB_WIFI = "adb_wifi_enabled"
    // Between automatic starts, so a helper that keeps dying can't keep adbd busy.
    private const val RETRY_MS = 10_000L
    // After Mitten's process starts, the helper that outlived the old one hands its Binder back within about 5 s (ShellHelper.WAIT_MS).
    private const val SETTLE_MS = 6_000L

    @Volatile private var helper: IBinder? = null
    private val lock = Object()
    private val starting = AtomicBoolean(false)
    @Volatile private var lastTry = 0L
    @Volatile private var lastError: String? = null
    @Volatile private var fails = 0
    @Volatile private var later = false
    private const val MAX_FAILS = 5
    private val main = Handler(Looper.getMainLooper())
    // ShellHelper links to this Binder's death to learn Mitten's process died.
    val token: IBinder = Binder()

    // Android 14 is the floor the owner chose; nothing below it is tested.
    fun supported() = Build.VERSION.SDK_INT >= 34

    val running get() = helper?.pingBinder() == true

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("mitten", Context.MODE_PRIVATE)

    fun paired(ctx: Context) = prefs(ctx).getBoolean(PAIRED, false)

    private fun devOptions(ctx: Context) = Settings.Global.getInt(ctx.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1

    private fun wirelessOn(ctx: Context) = Settings.Global.getInt(ctx.contentResolver, ADB_WIFI, 0) == 1

    fun onWifi(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true ||
            cm.allNetworks.any { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
    }

    fun state(ctx: Context): State = when {
        !supported() -> State.UNSUPPORTED
        running -> State.ON
        !paired(ctx) -> State.OFF
        starting.get() -> State.STARTING
        !devOptions(ctx) -> State.DEV_OFF
        lastError == PAIR_AGAIN -> State.PAIR_AGAIN
        !onWifi(ctx) -> State.NO_WIFI
        lastError != null -> State.FAILED
        else -> State.STARTING
    }

    fun received(b: IBinder) {
        synchronized(lock) { helper = b; lock.notifyAll() }
        runCatching {
            b.linkToDeath({
                if (helper === b) helper = null
                Log.i(SHELL_TAG, "helper died")
                MittenApp.instance?.let { ctx -> main.postDelayed({ ensure(ctx) }, 2000) }
            }, 0)
        }
        lastError = null
        MittenApp.instance?.let { prefs(it).edit().remove(TOLD).apply() }
    }

    class Result(val code: Int, val out: ByteArray) {
        val text get() = String(out)
        val ok get() = code == 0
    }

    // Runs one command as the shell user. Every command is logged, here and in the helper. Null while the helper isn't up.
    fun run(command: String): Result? {
        val b = helper ?: return null
        val t0 = SystemClock.elapsedRealtime()
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeString(command)
            if (!b.transact(ShellHelper.EXEC, data, reply, 0)) return null
            val pfd = ParcelFileDescriptor.CREATOR.createFromParcel(reply)
            DataInputStream(ParcelFileDescriptor.AutoCloseInputStream(pfd)).use {
                val code = it.readInt()
                Result(code, ByteArray(it.readInt()).also(it::readFully))
            }.also { Log.i(SHELL_TAG, "run exit=${it.code} ${SystemClock.elapsedRealtime() - t0}ms: $command") }
        } catch (e: Exception) {
            Log.w(SHELL_TAG, "run failed: $command", e)
            null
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

    private const val PAIR_AGAIN = "pair again"

    // Connects to adbd with the paired key and starts the helper. Blocking: call off the main thread. Returns the reason on failure.
    fun start(ctx: Context, discoverMs: Long = 5000): String? {
        val t0 = SystemClock.elapsedRealtime()
        val refused = HashSet<Int>()
        var out: String? = null
        var port: Int? = null
        // A refused port is mDNS's stale answer from before adbd restarted; the fresh one follows within a second or two.
        while (out == null) {
            val left = discoverMs - (SystemClock.elapsedRealtime() - t0)
            port = if (left > 0) Adb.discover(ctx, Adb.CONNECT, left, refused) else null
            if (port == null) return if (refused.isEmpty()) "Wireless debugging is off or not on Wi-Fi" else "adbd refused ports $refused"
            out = try {
                AdbConnection(AdbKey(ctx), port).connect().use { it.shell(command(ctx)) }
            } catch (e: ConnectException) {
                Log.i(SHELL_TAG, "port $port refused, looking again")
                refused += port
                null
            } catch (e: SSLException) {
                Log.w(SHELL_TAG, "adbd turned the key down", e)
                return PAIR_AGAIN
            } catch (e: Exception) {
                Log.w(SHELL_TAG, "adb connect failed", e)
                return "adb connect failed: ${e.message}"
            }
        }
        val t1 = SystemClock.elapsedRealtime()
        prefs(ctx).edit().putLong(FRESH, System.currentTimeMillis()).apply()
        synchronized(lock) {
            // app_process takes 3-5 s to bring the helper up on a busy emulator.
            val until = t1 + 15_000
            while (!running && SystemClock.elapsedRealtime() < until) lock.wait(until - SystemClock.elapsedRealtime())
        }
        Log.i(SHELL_TAG, "start adb=${t1 - t0}ms helper=${SystemClock.elapsedRealtime() - t1}ms port=$port out='${out.trim()}' running=$running")
        return if (running) null else "the helper didn't start: ${out.trim()}"
    }

    private fun command(ctx: Context): String {
        val apk = ctx.applicationInfo.sourceDir
        // adbd's legacy shell runs on a pty: until setsid() takes effect, the pty hangup when sh exits can kill the helper (1 in 5 starts).
        return "trap '' HUP; CLASSPATH='$apk' setsid /system/bin/app_process /system/bin --nice-name=${ctx.packageName}:shell " +
            "${ShellHelper::class.java.name} ${ctx.packageName}.shell ${Process.myUid()} </dev/null >/dev/null 2>&1 &"
    }

    // Starts the helper without the user once paired: turns Wireless debugging on (WRITE_SECURE_SETTINGS) and leaves it on,
    // since with USB debugging off Android stops adbd when it goes off, and init kills adbd's whole process group, the helper with it.
    fun bringUp(ctx: Context): String? {
        if (running) return null
        if (!supported()) return "needs Android 14"
        if (!paired(ctx)) return "not set up"
        if (!devOptions(ctx)) return "Developer options are off"
        if (!onWifi(ctx)) return "not on Wi-Fi"
        val t0 = SystemClock.elapsedRealtime()
        if (!wirelessOn(ctx)) {
            if (ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) != PackageManager.PERMISSION_GRANTED) return PAIR_AGAIN
            Settings.Global.putInt(ctx.contentResolver, ADB_WIFI, 1)
        }
        val result = start(ctx, discoverMs = 15_000)
        lastError = result
        if (result == PAIR_AGAIN) prefs(ctx).edit().putBoolean(PAIRED, false).apply()
        if (result == null) grant(ctx, first = false)
        Log.i(SHELL_TAG, "bring up ${result ?: "ok"} in ${SystemClock.elapsedRealtime() - t0}ms")
        return result
    }

    // Brings the helper up in the background when it should be up and isn't. Safe to call often: a call inside RETRY_MS of the
    // last try comes back once that is over, and after MAX_FAILS failed tries in a row only Wi-Fi coming back or a command tries again.
    fun ensure(ctx: Context, force: Boolean = false) {
        if (!supported() || running || !paired(ctx) || !onWifi(ctx)) return
        if (!force && fails >= MAX_FAILS) return
        val app = ctx.applicationContext
        val wait = RETRY_MS - (SystemClock.elapsedRealtime() - lastTry)
        if (!force && wait > 0) {
            if (!later) { later = true; main.postDelayed({ later = false; ensure(app) }, wait) }
            return
        }
        if (!starting.compareAndSet(false, true)) return
        lastTry = SystemClock.elapsedRealtime()
        thread(name = "mitten-shell-start") {
            try { if (bringUp(app) == null) fails = 0 else fails++ } finally { starting.set(false) }
        }
    }

    // For a command that wants the helper now: waits for a start already going, or starts one, up to waitMs.
    fun await(ctx: Context, waitMs: Long): Boolean {
        if (running) return true
        ensure(ctx, force = true)
        val until = SystemClock.elapsedRealtime() + waitMs
        while (!running && starting.get() && SystemClock.elapsedRealtime() < until) Thread.sleep(100)
        return running
    }

    // adbd forgets a key that hasn't connected for 7 days (Developer options' "Disable adb authorization timeout" says so),
    // and the helper can run for weeks on one connection, so Mitten connects again once 3 days have passed, at an unlock.
    private const val FRESH = "shell_adb_at"
    private const val FRESH_MS = 3 * 24 * 3600_000L

    fun keepFresh(ctx: Context) {
        if (!running || !paired(ctx) || !wirelessOn(ctx) || System.currentTimeMillis() - prefs(ctx).getLong(FRESH, 0) < FRESH_MS) return
        val app = ctx.applicationContext
        thread(name = "mitten-shell-fresh") {
            val port = Adb.discover(app, Adb.CONNECT, 5000) ?: return@thread
            runCatching { AdbConnection(AdbKey(app), port).connect().use { it.shell("true") } }
                .onSuccess { prefs(app).edit().putLong(FRESH, System.currentTimeMillis()).apply(); Log.i(SHELL_TAG, "key kept fresh") }
                .onFailure { Log.w(SHELL_TAG, "keep fresh failed", it) }
        }
    }

    // Rights that outlive the helper and reboots. WRITE_SECURE_SETTINGS lets Mitten turn Wireless debugging back on and set
    // location; the other two let it set brightness, rotation and Do Not Disturb with plain APIs when the helper is down.
    private fun grant(ctx: Context, first: Boolean) {
        val pkg = ctx.packageName
        if (ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) != PackageManager.PERMISSION_GRANTED) run("pm grant $pkg ${Manifest.permission.WRITE_SECURE_SETTINGS}")
        if (!first) return
        run("appops set $pkg WRITE_SETTINGS allow")
        run("cmd notification allow_dnd $pkg")
    }

    // Called once per process: watches for Wi-Fi so a helper lost with it (or not yet started after a reboot) comes back.
    private val watching = AtomicBoolean(false)

    fun boot(ctx: Context) {
        if (!supported() || !paired(ctx) || !watching.compareAndSet(false, true)) return
        val app = ctx.applicationContext
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        cm.registerNetworkCallback(request, object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                Log.i(SHELL_TAG, "wifi available")
                fails = 0
                main.postDelayed({ ensure(app) }, SETTLE_MS)
            }
        })
    }

    // Once per stretch without the helper: a setting fell back to the screen, so the user hears why, then not again until it is back.
    fun fellBack(ctx: Context) {
        if (!paired(ctx) || running) return
        val p = prefs(ctx)
        if (p.getBoolean(TOLD, false)) return
        p.edit().putBoolean(TOLD, true).apply()
        val why = when (state(ctx)) {
            State.NO_WIFI -> "One-step settings need Wi-Fi after a restart or when Wi-Fi drops. ${Wording.APP} turns them back on by itself once you're on Wi-Fi. Until then it changes settings on screen."
            State.DEV_OFF -> "Developer options are off, so ${Wording.APP} changes settings on screen. To switch them in one step again, set it up in ${Wording.APP}'s settings."
            State.PAIR_AGAIN -> "Wireless debugging no longer knows ${Wording.APP}, so ${Wording.APP} changes settings on screen. Set it up again in ${Wording.APP}'s settings."
            State.FAILED -> "${Wording.APP} couldn't start one-step settings, so it changes settings on screen for now. It tries again when Wi-Fi reconnects."
            else -> "${Wording.APP} couldn't start one-step settings, so it changes settings on screen for now."
        }
        notify(ctx, "One-step settings are paused", why)
    }

    // A short line for the agent and Settings saying why the helper is down.
    fun why(ctx: Context): String = when (state(ctx)) {
        State.ON -> "ready"
        State.STARTING -> "starting"
        State.OFF -> "not set up on this phone"
        State.NO_WIFI -> "paused until the phone is on Wi-Fi"
        State.DEV_OFF -> "off: Developer options are off"
        State.PAIR_AGAIN -> "off: needs setting up again"
        State.FAILED -> "couldn't start: $lastError"
        State.UNSUPPORTED -> "not available before Android 14"
    }

    fun pair(ctx: Context, code: String): String? {
        val t0 = SystemClock.elapsedRealtime()
        val port = Adb.discover(ctx, Adb.PAIRING, 8000) ?: return "closed"
        try {
            Adb.pair(AdbKey(ctx), port, code.trim())
        } catch (e: Exception) {
            Log.w(SHELL_TAG, "pair failed", e)
            return "wrong"
        }
        Log.i(SHELL_TAG, "paired in ${SystemClock.elapsedRealtime() - t0}ms")
        prefs(ctx).edit().putBoolean(PAIRED, true).apply()
        lastError = null
        // Android 16's adbd can turn the new key down for a second or two after pairing, until system_server has saved it.
        var err = start(ctx, discoverMs = 10_000)
        for (i in 1..3) {
            if (err != PAIR_AGAIN) break
            SystemClock.sleep(2000L * i)
            err = start(ctx, discoverMs = 10_000)
        }
        err?.let { return it }
        grant(ctx, first = true)
        boot(ctx)
        return null
    }

    fun notify(ctx: Context, title: String, text: String, action: Notification.Action? = null, tap: PendingIntent? = null) {
        val m = ctx.getSystemService(NotificationManager::class.java)
        m.createNotificationChannel(NotificationChannel(CHANNEL, "Setting up", NotificationManager.IMPORTANCE_HIGH))
        val n = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_pebble_small)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .apply { if (action != null) addAction(action) }
            .apply { if (tap != null) setContentIntent(tap) }
            .build()
        m.notify(NOTE, n)
    }

    // The setup the user walks through on the phone: Developer options, Wireless debugging, then the pairing code typed into
    // Mitten's notification so Android's pairing dialog stays open. Each step moves on by itself when Android's setting changes.
    object Guide {
        private const val STEPS = 3
        private const val LIFE_MS = 20 * 60_000L
        @Volatile private var active = false
        @Volatile private var at = 0
        @Volatile private var furthest = 0
        private var since = 0L
        private var observer: ContentObserver? = null

        fun begin(a: Activity) {
            val ctx = a.applicationContext
            if (!supported()) return
            active = true
            at = 0
            furthest = 0
            since = SystemClock.elapsedRealtime()
            if (observer == null) {
                observer = object : ContentObserver(main) {
                    override fun onChange(selfChange: Boolean) { if (active) advance(ctx) }
                }.also {
                    ctx.contentResolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.DEVELOPMENT_SETTINGS_ENABLED), false, it)
                    ctx.contentResolver.registerContentObserver(Settings.Global.getUriFor(ADB_WIFI), false, it)
                }
            }
            main.postDelayed({ end(ctx) }, LIFE_MS)
            Analytics.capture("one_step_setup", "step" to "begin")
            advance(ctx)
        }

        private fun end(ctx: Context) {
            active = false
            observer?.let { ctx.contentResolver.unregisterContentObserver(it) }
            observer = null
        }

        private fun advance(ctx: Context) {
            val step = when {
                running -> 4
                !devOptions(ctx) -> 1
                !wirelessOn(ctx) -> 2
                else -> 3
            }
            if (step == at) return
            Log.i(SHELL_TAG, "guide step $step after ${SystemClock.elapsedRealtime() - since}ms")
            // Turning Wireless debugging on flips the setting on, then off again while Android asks about the network; opening
            // a screen then would cover Android's question, so a screen opens only the first time a step is reached.
            val first = step > furthest
            furthest = maxOf(furthest, step)
            at = step
            Analytics.capture("one_step_setup", "step" to step)
            when (step) {
                1 -> {
                    notify(ctx, "Turn on Developer options (1 of $STEPS)", "On About phone, scroll down and tap Build number 7 times. Enter your PIN if asked.")
                    if (first) open(ctx, Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))
                }
                2 -> {
                    val wifi = onWifi(ctx)
                    notify(ctx, "Turn on Wireless debugging (2 of $STEPS)",
                        if (wifi) "Scroll down to Debugging and turn on Wireless debugging. Tick “Always allow on this network”, then tap Allow."
                        else "Connect to Wi-Fi first, then scroll down to Debugging and turn on Wireless debugging.")
                    if (first) open(ctx, developer())
                }
                3 -> askForCode(ctx)
                4 -> end(ctx)
            }
        }

        fun askForCode(ctx: Context, why: String? = null) {
            val reply = PendingIntent.getBroadcast(
                ctx, NOTE, Intent(ctx, PairReceiver::class.java),
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val action = Notification.Action.Builder(null, "Enter code", reply)
                .addRemoteInput(RemoteInput.Builder(CODE).setLabel("6-digit code").build())
                .build()
            val text = "Tap Wireless debugging, then “Pair device with pairing code”. Type the 6-digit code here."
            notify(ctx, "Pair ${Wording.APP} (3 of $STEPS)", why?.let { "$it $text" } ?: text, action)
        }

        private fun developer() = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).putExtra(":settings:fragment_args_key", "toggle_adb_wireless")

        // Allowed from the background while screen access is bound: Android exempts apps whose accessibility service it binds.
        private fun open(ctx: Context, i: Intent) {
            runCatching { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure { Log.w(SHELL_TAG, "could not open ${i.action}", it) }
        }

        fun finished(ctx: Context, err: String?) {
            when (err) {
                null -> {
                    Analytics.capture("one_step_setup", "step" to "done")
                    end(ctx)
                    val back = PendingIntent.getActivity(ctx, NOTE, Intent(ctx, MittenActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
                    notify(ctx, "${Wording.APP} is set up",
                        "${Wording.APP} now switches Wi-Fi, dark theme and other settings in one step. Leave Developer options and Wireless debugging on; ${Wording.APP} turns Wireless debugging back on by itself after a restart.",
                        tap = back)
                    runCatching { ctx.startActivity(Intent(ctx, MittenActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }
                "closed" -> askForCode(ctx, "The pairing code closed before ${Wording.APP} could use it.")
                "wrong" -> askForCode(ctx, "That code didn't work; codes change each time the dialog opens.")
                else -> {
                    Analytics.capture("one_step_setup", "step" to "failed")
                    notify(ctx, "Couldn't finish setting up", "${Wording.APP} paired but couldn't start. Try again from ${Wording.APP}'s settings.")
                }
            }
        }
    }

    class PairReceiver : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(CODE)?.toString() ?: return
            notify(ctx, "Pairing…", "Connecting to Wireless debugging.")
            val pending = goAsync()
            thread {
                try {
                    val err = pair(ctx, code)
                    Log.i(SHELL_TAG, "pair from notification: ${err ?: "ok"}")
                    Guide.finished(ctx, err)
                } finally {
                    pending.finish()
                }
            }
        }
    }

    // After a reboot or an update the process starts here if nothing else started it; MittenApp then calls boot.
    class Boot : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            Log.i(SHELL_TAG, "${intent.action}")
            boot(ctx)
            ensure(ctx)
        }
    }
}

// Only the shell user may hand Mitten a helper Binder; any other caller could pose as the helper and read Mitten's commands.
// ContentProvider.call has no check of its own beyond the manifest permission, so this one stays even if that changes.
class ShellProvider : ContentProvider() {
    private val SHELL_UID = 2000

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (Binder.getCallingUid() != SHELL_UID || method != "binder") return null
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
