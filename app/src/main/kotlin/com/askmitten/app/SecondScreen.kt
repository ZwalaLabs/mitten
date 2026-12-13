package com.askmitten.app

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.content.Context
import android.content.ContextWrapper
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.WindowManager

// A screen only the agent works on (#57), so the owner keeps the phone while a task runs. Only the shell user may make a
// trusted display with its own focus, so ShellHelper owns it and it goes when the helper goes; everything else is Mitten's own.
object SecondScreen {
    const val OPEN = IBinder.FIRST_CALL_TRANSACTION + 10
    const val CLOSE = IBinder.FIRST_CALL_TRANSACTION + 11
    const val TASKS = IBinder.FIRST_CALL_TRANSACTION + 12
    private const val TAG = "mitten-screen"

    // PUBLIC | OWN_CONTENT_ONLY | SUPPORTS_TOUCH | DESTROY_CONTENT_ON_REMOVAL | SHOULD_SHOW_SYSTEM_DECORATIONS | TRUSTED |
    // OWN_DISPLAY_GROUP | ALWAYS_UNLOCKED | TOUCH_FEEDBACK_DISABLED | OWN_FOCUS | STEAL_TOP_FOCUS_DISABLED, the set that kept the
    // user's focus and keyboard on their screen 3/3 on Android 14 and 15; Android 13 drops the last two.
    private const val FLAGS = 0x17F49
    private const val IME_HIDE = 2

    // The agent's display for this run, or DEFAULT_DISPLAY when it works on the user's screen.
    @Volatile
    var id = Display.DEFAULT_DISPLAY
        private set

    @Volatile
    private var triedFor: String? = null

    // Helper's death link: a Mitten that dies mid-run must not leave a display behind.
    private val client = Binder()

    val on get() = id != Display.DEFAULT_DISPLAY

    // Opens the screen once per run; a run that couldn't get one stays on the user's screen.
    @Synchronized
    fun ensure(ctx: Context, run: String?): Int {
        if (on || run == null || triedFor == run) return id
        triedFor = run
        if (Build.VERSION.SDK_INT < 34) return id
        val helper = Shell.binder() ?: return id.also { Log.i(TAG, "no shell helper, working on the main screen") }
        val t0 = SystemClock.elapsedRealtime()
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        ctx.getSystemService(WindowManager::class.java).defaultDisplay.getRealMetrics(dm)
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInt(minOf(dm.widthPixels, dm.heightPixels))
            data.writeInt(maxOf(dm.widthPixels, dm.heightPixels))
            data.writeInt(dm.densityDpi)
            data.writeStrongBinder(client)
            if (!helper.transact(OPEN, data, reply, 0)) return id.also { Log.w(TAG, "the helper refused to open a screen") }
            val got = reply.readInt()
            if (got <= 0) return id.also { Log.w(TAG, "the helper couldn't open a screen: ${reply.readString()}") }
            id = got
            Log.i(TAG, "opened display $got in ${SystemClock.elapsedRealtime() - t0} ms")
        } catch (e: Exception) {
            Log.w(TAG, "open failed", e)
        } finally {
            data.recycle()
            reply.recycle()
        }
        return id
    }

    @Synchronized
    fun close() {
        val d = id
        if (d == Display.DEFAULT_DISPLAY) return
        id = Display.DEFAULT_DISPLAY
        val helper = Shell.binder() ?: return
        val data = Parcel.obtain()
        try {
            data.writeInt(d)
            helper.transact(CLOSE, data, null, IBinder.FLAG_ONEWAY)
            Log.i(TAG, "closed display $d")
        } catch (e: Exception) {
            Log.w(TAG, "close failed", e)
        } finally {
            data.recycle()
        }
    }

    // A plain launch moves the user's own task of that app onto this screen, so the agent always gets a copy of its own.
    fun launch(ctx: Context, i: android.content.Intent) {
        val d = id
        if (d == Display.DEFAULT_DISPLAY) return ctx.startActivity(i)
        i.addFlags(android.content.Intent.FLAG_ACTIVITY_MULTIPLE_TASK or android.content.Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
        ctx.startActivity(i, ActivityOptions.makeBasic().setLaunchDisplayId(d).toBundle())
    }

    // Packages with a task on the user's screen, shown or not; null when the helper can't tell.
    fun userTasks(): Set<String>? {
        val helper = Shell.binder() ?: return null
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInt(Display.DEFAULT_DISPLAY)
            if (!helper.transact(TASKS, data, reply, 0) || reply.readInt() < 0) null else reply.createStringArrayList()?.toSet()
        } catch (e: Exception) {
            Log.w(TAG, "tasks failed", e)
            null
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    // Global actions reach only the focused display, which stays the user's; `input -d` reaches this one.
    fun key(code: Int): Boolean {
        val d = id
        if (d == Display.DEFAULT_DISPLAY || !Shell.running) return false
        val t0 = SystemClock.elapsedRealtime()
        val r = runCatching { Shell.exec("input -d $d keyevent $code") }.getOrNull()
        Log.i(TAG, "key $code on display $d: exit ${r?.code} in ${SystemClock.elapsedRealtime() - t0} ms")
        return r?.code == 0
    }

    // In the helper's process, as the shell user.
    private class Opened(val display: VirtualDisplay, val reader: ImageReader)

    private val opened = HashMap<Int, Opened>()
    private var displays: DisplayManager? = null
    private val helperMain by lazy { Handler(Looper.getMainLooper()) }

    // Runs in ShellHelper's process for the OPEN and CLOSE codes.
    fun serve(code: Int, data: Parcel, reply: Parcel?) {
        when (code) {
            OPEN -> {
                val w = data.readInt()
                val h = data.readInt()
                val dpi = data.readInt()
                val owner = data.readStrongBinder()
                try {
                    // The system context and the display's callbacks want the helper's main thread, not this binder thread.
                    val d = java.util.concurrent.FutureTask { create(w, h, dpi) }.also { helperMain.post(it) }.get()
                    owner?.linkToDeath({ helperMain.post { release(d) } }, 0)
                    reply?.writeInt(d)
                } catch (e: Throwable) {
                    Log.e(TAG, "create failed", e)
                    reply?.writeInt(-1)
                    reply?.writeString(e.toString())
                }
            }
            CLOSE -> data.readInt().let { d -> helperMain.post { release(d) } }
            TASKS -> try {
                val pkgs = tasksOn(data.readInt())
                reply?.writeInt(0)
                reply?.writeStringList(pkgs)
            } catch (e: Throwable) {
                Log.e(TAG, "tasks failed", e)
                reply?.writeInt(-1)
            }
        }
    }

    @Synchronized
    private fun create(w: Int, h: Int, dpi: Int): Int {
        val dm = displays ?: DisplayManager::class.java.getDeclaredConstructor(Context::class.java).apply { isAccessible = true }
            .newInstance(shellContext()).also { displays = it }
        val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        // Frames nobody reads still have to be taken, or the apps on the screen stall once the queue is full.
        reader.setOnImageAvailableListener({ r -> r.acquireLatestImage()?.close() }, helperMain)
        val vd = dm.createVirtualDisplay("mitten", w, h, dpi, reader.surface, FLAGS)
        val d = vd.display.displayId
        opened[d] = Opened(vd, reader)
        runCatching {
            val wm = Class.forName("android.view.WindowManagerGlobal").getMethod("getWindowManagerService").invoke(null)!!
            wm.javaClass.getMethod("setDisplayImePolicy", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType).invoke(wm, d, IME_HIDE)
        }.onFailure { Log.w(TAG, "ime policy", it) }
        Log.i(TAG, "display $d ${w}x$h/$dpi flags 0x${Integer.toHexString(vd.display.flags)}")
        return d
    }

    @SuppressLint("PrivateApi")
    private fun tasksOn(display: Int): List<String> {
        val atm = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)!!
        val infos = atm.javaClass.getMethod("getAllRootTaskInfosOnDisplay", Int::class.javaPrimitiveType).invoke(atm, display) as List<*>
        return infos.flatMap { info ->
            @Suppress("UNCHECKED_CAST")
            val names = info!!.javaClass.getField("childTaskNames").get(info) as Array<String>?
            names.orEmpty().map { it.substringBefore('/') }
        }.distinct()
    }

    @Synchronized
    private fun release(d: Int) {
        val o = opened.remove(d) ?: return
        o.display.release()
        o.reader.close()
        Log.i(TAG, "released display $d")
    }

    // DisplayManager wants a Context; the helper has none, so it borrows the system one under the shell's package, as scrcpy does.
    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun shellContext(): Context {
        val at = Class.forName("android.app.ActivityThread")
        val thread = at.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
        at.getDeclaredField("sCurrentActivityThread").apply { isAccessible = true }.set(null, thread)
        val system = at.getDeclaredMethod("getSystemContext").apply { isAccessible = true }.invoke(thread) as Context
        return object : ContextWrapper(system) {
            override fun getPackageName() = "com.android.shell"
            override fun getOpPackageName() = "com.android.shell"
            override fun getApplicationContext() = this
        }
    }
}
