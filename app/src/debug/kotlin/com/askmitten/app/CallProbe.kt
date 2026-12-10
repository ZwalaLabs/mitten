package com.askmitten.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build

// Debug only. `am broadcast -n com.askmitten.app.dev/com.askmitten.app.CallProbe --es do ring|ringout|live|end` posts a call notification that reads as
// ringing, then switches the audio and the notification to a live VoIP call with a Hang up action, as an app placing an
// outgoing call might.
class CallProbe : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) = act(ctx, i.getStringExtra("do"))

    // The notification's own Hang up lands here; CallProbe itself takes only the shell's broadcasts.
    class End : BroadcastReceiver() {
        override fun onReceive(ctx: Context, i: Intent) = act(ctx, "end")
    }

    private companion object {
        const val ID = 4242

        fun act(ctx: Context, what: String?) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            val audio = ctx.getSystemService(AudioManager::class.java)
            val end = PendingIntent.getBroadcast(ctx, 0, Intent(ctx, End::class.java), PendingIntent.FLAG_IMMUTABLE)
            nm.createNotificationChannel(NotificationChannel("probe", "Call probe", NotificationManager.IMPORTANCE_HIGH))
            when (what) {
                "ring" -> {
                    if (Build.VERSION.SDK_INT < 31) return
                    val n = Notification.Builder(ctx, "probe")
                        .setSmallIcon(android.R.drawable.sym_call_outgoing)
                        .setCategory(Notification.CATEGORY_CALL)
                        .setOngoing(true)
                        .setFullScreenIntent(end, true)
                        .setStyle(Notification.CallStyle.forIncomingCall(Person.Builder().setName("Probe").build(), end, end))
                        .build()
                    nm.notify(ID, n)
                }
                // A call style typed ongoing from the start, as an app placing a call may post it.
                "ringout" -> {
                    if (Build.VERSION.SDK_INT < 31) return
                    val n = Notification.Builder(ctx, "probe")
                        .setSmallIcon(android.R.drawable.sym_call_outgoing)
                        .setCategory(Notification.CATEGORY_CALL)
                        .setOngoing(true)
                        .setFullScreenIntent(end, true)
                        .setStyle(Notification.CallStyle.forOngoingCall(Person.Builder().setName("Probe").build(), end))
                        .addAction(Notification.Action.Builder(null, "Hang up", end).build())
                        .build()
                    nm.notify(ID, n)
                }
                "live" -> {
                    audio.mode = AudioManager.MODE_IN_COMMUNICATION
                    val n = Notification.Builder(ctx, "probe")
                        .setSmallIcon(android.R.drawable.sym_call_outgoing)
                        .setCategory(Notification.CATEGORY_CALL)
                        .setOngoing(true)
                        .setContentTitle("Probe call")
                        .addAction(Notification.Action.Builder(null, "Hang up", end).build())
                        .build()
                    nm.notify(ID, n)
                }
                "end" -> {
                    nm.cancel(ID)
                    audio.mode = AudioManager.MODE_NORMAL
                    android.util.Log.i("mitten", "call probe ended")
                }
            }
        }
    }
}
