package com.askmitten.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

// Short tones for someone who can't read the sheet: the mic is listening, a task is done, or it didn't work.
object Chimes {
    enum class Chime(val noteMs: Int, vararg val notes: Float) { LISTEN(70, 660f, 990f), DONE(120, 784f, 1175f), FAILED(120, 494f, 370f) }

    private const val RATE = 22_050
    private val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
    private val main = Handler(Looper.getMainLooper())
    private val pcm = HashMap<Chime, ShortArray>()

    // How long it plays, or 0 when it stays silent: with spoken answers off, and wherever speech would stay quiet.
    fun play(ctx: Context, chime: Chime): Long {
        if (!Features.SPEECH || !Prefs.speakAnswers(ctx)) return 0L
        Speaker.muted(ctx)?.let {
            Log.i("mitten-speak", "no ${chime.name.lowercase()} chime, $it")
            return 0L
        }
        val data = synchronized(pcm) { pcm.getOrPut(chime) { tone(chime) } }
        val track = runCatching {
            AudioTrack.Builder().setAudioAttributes(attrs)
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(data.size * 2).build()
        }.getOrNull() ?: return 0L
        val ms = data.size * 1000L / RATE
        if (track.write(data, 0, data.size) != data.size || runCatching { track.play() }.isFailure) {
            track.release()
            return 0L
        }
        main.postDelayed({ track.release() }, ms + 100)
        Log.i("mitten-speak", "${chime.name.lowercase()} chime")
        return ms
    }

    // Each note a soft sine that rises fast and rings out, the next starting as it fades, like a small bell.
    private fun tone(c: Chime): ShortArray {
        val step = RATE * c.noteMs / 1000
        val ring = step * 2
        val out = FloatArray(step * (c.notes.size - 1) + ring)
        c.notes.forEachIndexed { n, f ->
            for (i in 0 until ring) {
                val t = i.toDouble() / RATE
                val env = minOf(1.0, i / (RATE * 0.004)) * exp(-t * 4.0 / (ring.toDouble() / RATE))
                out[n * step + i] += (env * (sin(2 * PI * f * t) + 0.2 * sin(4 * PI * f * t))).toFloat()
            }
        }
        return ShortArray(out.size) { (out[it] * 0.28f * Short.MAX_VALUE).toInt().coerceIn(-32768, 32767).toShort() }
    }
}
