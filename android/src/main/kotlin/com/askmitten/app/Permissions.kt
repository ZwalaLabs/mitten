package com.askmitten.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.widget.FrameLayout
import java.lang.ref.WeakReference
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

// Android's own permission question, asked the moment a run's command needs it rather than in setup. Only the user answers it:
// the permission controller is off limits to the agent (Gate.offLimits).
object Permissions {
    enum class Answer { YES, NO, NO_ANSWER, NOT_SHOWN, NOT_ASKED }

    private const val WAIT_MS = 60_000L
    private const val POLL_MS = 250L

    private class Wait(val permission: String, val line: String) {
        val slot = LinkedBlockingQueue<Answer>(1)
    }

    @Volatile
    private var wait: Wait? = null
    @Volatile
    private var shown: WeakReference<Activity>? = null
    // One question per permission per run: a no or no answer stands for the rest of it.
    private var askedIn: String? = null
    private val asked = HashMap<String, Answer>()

    fun granted(ctx: Context, permission: String) = ctx.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    // This run's answer for the permission, if it asked.
    @Synchronized
    fun answer(permission: String): Answer? = if (askedIn == Agent.logId) asked[permission] else null

    // Blocks the command's thread until the user answers, the run stops or WAIT_MS passes.
    fun get(ctx: Context, permission: String, line: String): Answer {
        if (granted(ctx, permission)) return Answer.YES
        val run = Agent.logId
        synchronized(this) {
            if (askedIn != run) {
                askedIn = run
                asked.clear()
            }
            asked[permission]?.let { return it }
            if (!Agent.running || run == null || Agent.alone() || wait != null) return Answer.NOT_ASKED
            asked[permission] = Answer.NO_ANSWER
        }
        val w = Wait(permission, line)
        wait = w
        Log.i("mitten", "asking for $permission")
        Agent.note(line)
        Agent.sayAside(ctx, line)
        val a = try {
            // Mitten killed while its question was out of sight leaves it in this task, and without CLEAR_TASK Android only brings that one back.
            ctx.startActivity(Intent(ctx, PermissionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
            val until = SystemClock.elapsedRealtime() + WAIT_MS
            var got: Answer? = null
            while (got == null) {
                got = when {
                    granted(ctx, permission) -> Answer.YES
                    Agent.halted() || !Agent.running || Agent.logId != run || SystemClock.elapsedRealtime() > until -> Answer.NO_ANSWER
                    else -> w.slot.poll(POLL_MS, TimeUnit.MILLISECONDS)
                }
                Agent.beat()
            }
            if (got == Answer.NO && granted(ctx, permission)) Answer.YES else got
        } catch (e: Exception) {
            Log.w("mitten", "couldn't ask for $permission", e)
            Answer.NOT_SHOWN
        } finally {
            wait = null
            // Android's question sits over this screen in the same task and would outlive a plain finish().
            shown?.get()?.let { act -> Handler(Looper.getMainLooper()).post { act.finishAndRemoveTask() } }
        }
        Log.i("mitten", "asked for $permission: $a")
        Analytics.approval("permission", a.name.lowercase(), 0)
        synchronized(this) { if (askedIn == run) asked[permission] = a }
        return a
    }

    internal fun current(): Pair<String, String>? = wait?.let { it.permission to it.line }

    internal fun opened(act: Activity) {
        shown = WeakReference(act)
    }

    internal fun answered(permission: String, a: Answer) {
        wait?.takeIf { it.permission == permission }?.slot?.offer(a)
    }
}

// Shows why in Mitten's words for a moment, then Android's question over whatever is on screen.
class PermissionActivity : Activity() {
    private var permission: String? = null
    private var requested = false
    private var lostFocus = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val (p, line) = Permissions.current() ?: return finishAndRemoveTask()
        permission = p
        Permissions.opened(this)
        Look.use(this)
        val card = card(color = Look.peach).apply {
            val pad = dp(Space.s16)
            setPadding(pad, pad, pad, pad)
            addView(text(Type.answer(line.length), line, Look.ink, Weight.strong))
        }
        setContentView(FrameLayout(this).apply {
            addView(card, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP).apply {
                val m = dp(Space.s16)
                setMargins(m, dp(Space.s48), m, m)
            })
        })
        Handler(Looper.getMainLooper()).postDelayed({
            if (isFinishing) return@postDelayed
            requested = true
            requestPermissions(arrayOf(p), REQ)
        }, LINE_MS)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus && requested) lostFocus = true
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        val p = permission ?: return finish()
        // Empty when the question was closed without an answer; a no with focus never lost means Android didn't ask, as after "don't ask again".
        val a = when {
            grantResults.isEmpty() -> Permissions.Answer.NO_ANSWER
            grantResults.all { it == PackageManager.PERMISSION_GRANTED } -> Permissions.Answer.YES
            !lostFocus -> Permissions.Answer.NOT_SHOWN
            else -> Permissions.Answer.NO
        }
        Permissions.answered(p, a)
        finish()
    }

    override fun onDestroy() {
        permission?.let { Permissions.answered(it, Permissions.Answer.NO_ANSWER) }
        super.onDestroy()
    }

    companion object {
        private const val REQ = 41
        // Long enough to read one short line before Android's question covers it.
        private const val LINE_MS = 1200L
    }
}
