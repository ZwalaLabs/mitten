package dev.irona.hands

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

object Agent {
    const val RUN_PERMISSION = "com.termux.permission.RUN_COMMAND"
    private const val BIN = "/data/data/com.termux/files/usr/bin"
    private const val WORKDIR = "/data/data/com.termux/files/home/work"
    private const val CHANNEL_RUN = "run"
    private const val CHANNEL_ASK = "ask"
    private const val ID_RUN = 1
    private const val ID_ASK = 2
    private const val ID_RESULT = 3
    private const val ACTION_STOP = "dev.irona.hands.STOP"
    private const val ACTION_ANSWER = "dev.irona.hands.ANSWER"
    private const val WATCHDOG_MS = 16 * 60_000L
    private const val HARD_STOP_MS = 20_000L
    private const val MAX_QUEUE = 3

    class Sheet(val userOpened: Boolean, val close: () -> Unit)

    @Volatile
    var stopped = false
        private set

    @Volatile
    var running = false
        private set

    @Volatile
    var task = ""
        private set

    @Volatile
    var step = ""
        private set

    @Volatile
    var result = ""
        private set

    @Volatile
    var waiting = false
        private set

    @Volatile
    var onChange: (() -> Unit)? = null

    @Volatile
    var sheet: Sheet? = null

    // Seeded from the clock so a run orphaned by a restart of this app cannot end a new run with a reused id.
    @Volatile
    private var runId = (System.currentTimeMillis() / 1000 % 1_000_000).toInt()

    private class Pending(val id: Int) {
        val slot = LinkedBlockingQueue<String>(1)
    }

    @Volatile
    private var pending: Pending? = null
    private val askIds = AtomicInteger()
    private val askLock = Any()
    private var channels = false

    private var interactive = false
    private val main = Handler(Looper.getMainLooper())
    private val queue = ArrayDeque<Pair<String, String>>()

    fun note(s: String) {
        step = s
        onChange?.invoke()
    }

    @Synchronized
    fun runOrQueue(ctx: Context, prompt: String, display: String) {
        if (running) {
            if (queue.size < MAX_QUEUE && queue.none { it.second == display }) queue.addLast(prompt to display)
            return
        }
        run(ctx, prompt, display, interactive = false)?.let { Log.w("hands", "could not start a rule's task: $it") }
    }

    @Synchronized
    fun run(context: Context, prompt: String, display: String, interactive: Boolean): String? {
        val ctx = context.applicationContext
        if (running) return "the agent is still working on the last task"
        if (!HandsService.running) return "Irona Hands is off in Accessibility settings"
        val id = runId + 1
        val started = try {
            ctx.startForegroundService(termux("irona-run", arrayOf(prompt, id.toString())))
        } catch (e: RuntimeException) {
            return e.message ?: e.toString()
        } ?: return "Termux is not installed"
        runId = id
        stopped = false
        running = true
        task = display
        step = "getting started"
        this.interactive = interactive
        onChange?.invoke()
        post(ctx, ID_RUN, CHANNEL_RUN, "Working", display, ongoing = true, actions = listOf("Stop" to broadcast(ctx, ACTION_STOP, null, 0)))
        main.postDelayed({
            if (running && runId == id) {
                kill(ctx)
                done(ctx, "The agent stopped responding, so I ended the task.", id)
            }
        }, WATCHDOG_MS)
        Log.i("hands", "run $id started by ${started.className}")
        return null
    }

    @Synchronized
    fun done(ctx: Context, text: String, id: Int?) {
        if (!running || id != runId) return
        running = false
        val title = if (stopped) "Stopped" else "Done"
        stopped = false
        pending?.slot?.offer("the task has ended")
        result = text.ifBlank { "(no answer)" }
        step = ""
        onChange?.invoke()
        manager(ctx).cancel(ID_RUN)
        manager(ctx).cancel(ID_ASK)
        post(ctx, ID_RESULT, CHANNEL_RUN, title, result, ongoing = false, actions = emptyList())
        if (interactive) {
            interactive = false
            ctx.startActivity(
                Intent(ctx, AskActivity::class.java).putExtra(AskActivity.EXTRA_RESULT, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
        val (prompt, display) = queue.removeFirstOrNull() ?: return
        run(ctx, prompt, display, interactive = false)?.let { Log.w("hands", "could not start a queued task: $it") }
    }

    @Synchronized
    fun stop(ctx: Context) {
        if (!running || stopped) return
        queue.clear()
        stopped = true
        pending?.slot?.offer("stopped by the user")
        onChange?.invoke()
        post(ctx, ID_RUN, CHANNEL_RUN, "Stopping", "The agent will stop at its next step.", ongoing = true, actions = emptyList())
        val id = runId
        // Stop is a request the agent honours at its next phone command; a run busy elsewhere is killed shortly after.
        val app = ctx.applicationContext
        main.postDelayed({
            if (running && runId == id) {
                kill(app)
                done(app, "Stopped.", id)
            }
        }, HARD_STOP_MS)
    }

    fun reset(ctx: Context) {
        if (running) return
        // A run that outlived a restart of this app has no stop button any more.
        kill(ctx)
        manager(ctx).cancel(ID_RUN)
        manager(ctx).cancel(ID_ASK)
    }

    private fun kill(ctx: Context) {
        runCatching { ctx.startForegroundService(termux("irona-stop", emptyArray())) }
    }

    private fun termux(script: String, args: Array<String>) = Intent("com.termux.RUN_COMMAND")
        .setClassName("com.termux", "com.termux.app.RunCommandService")
        .putExtra("com.termux.RUN_COMMAND_PATH", "$BIN/$script")
        .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", args)
        .putExtra("com.termux.RUN_COMMAND_WORKDIR", WORKDIR)
        .putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)

    fun ask(ctx: Context, question: String, timeoutSeconds: Long): String = synchronized(askLock) {
        if (stopped) return "stopped by the user"
        val p = Pending(askIds.incrementAndGet())
        pending = p
        waiting = true
        note(question)
        post(
            ctx, ID_ASK, CHANNEL_ASK, "The agent needs your OK", question, ongoing = true,
            actions = listOf(
                "Approve" to broadcast(ctx, ACTION_ANSWER, "approved", 1, p.id),
                "Deny" to broadcast(ctx, ACTION_ANSWER, "denied", 2, p.id),
            ),
        )
        val answer = p.slot.poll(timeoutSeconds, TimeUnit.SECONDS) ?: "no answer within $timeoutSeconds seconds"
        pending = null
        waiting = false
        manager(ctx).cancel(ID_ASK)
        note(
            when (answer) {
                "approved" -> "you said yes"
                "denied" -> "you said no"
                else -> answer
            },
        )
        answer
    }

    fun answer(a: String) {
        pending?.slot?.offer(a)
    }

    private fun broadcast(ctx: Context, action: String, answer: String?, code: Int, ask: Int = 0): PendingIntent =
        PendingIntent.getBroadcast(
            ctx, code,
            Intent(ctx, ActionReceiver::class.java).setAction(action).putExtra("answer", answer).putExtra("ask", ask),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun manager(ctx: Context): NotificationManager {
        val m = ctx.getSystemService(NotificationManager::class.java)
        if (!channels) {
            m.createNotificationChannel(NotificationChannel(CHANNEL_RUN, "Agent runs", NotificationManager.IMPORTANCE_DEFAULT))
            m.createNotificationChannel(NotificationChannel(CHANNEL_ASK, "Agent questions", NotificationManager.IMPORTANCE_HIGH))
            channels = true
        }
        return m
    }

    private fun post(
        ctx: Context, id: Int, channel: String, title: String, text: String,
        ongoing: Boolean, actions: List<Pair<String, PendingIntent>>,
    ) {
        val b = Notification.Builder(ctx, channel)
            .setSmallIcon(R.drawable.ic_eye_small)
            .setColor(Look.tangerine)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setOngoing(ongoing)
            .setOnlyAlertOnce(id == ID_RUN)
            .setContentIntent(
                PendingIntent.getActivity(
                    ctx, id, Intent(ctx, AskActivity::class.java).putExtra(AskActivity.EXTRA_RESULT, id == ID_RESULT),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
        for ((label, pi) in actions) b.addAction(Notification.Action.Builder(null, label, pi).build())
        manager(ctx).notify(id, b.build())
    }

    class ActionReceiver : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                ACTION_STOP -> stop(ctx)
                // A tap on an older question's notification carries that question's id and is ignored.
                ACTION_ANSWER -> pending?.takeIf { it.id == intent.getIntExtra("ask", -1) }?.slot?.offer(intent.getStringExtra("answer") ?: "denied")
            }
        }
    }
}
