package com.askmitten.app

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.SystemClock
import java.io.File

// Turns a recorded call into the one kind of file the proxy takes: mono Ogg Opus, whose length can be counted from its packets.
object CallAudio {
    // Speech needs no more. Opus takes only a few rates, and a call saved below 16,000 keeps the nearest one under its own.
    private val RATES = listOf(16_000, 12_000, 8_000)
    private const val BITS = 24_000
    private const val WAIT_US = 5_000L
    private const val STUCK_MS = 10_000L
    // How far a recording may run past the length its file gives.
    private const val SPARE_MS = 1_000L

    // The recording itself is damaged or of a kind this phone can't decode, so trying again can't help.
    class Unreadable(e: Exception) : Exception(e)

    private inline fun <T> reading(f: () -> T): T = try {
        f()
    } catch (e: Exception) {
        // Other apps can hold every decoder the phone has for a while.
        val busy = e is MediaCodec.CodecException && (e.errorCode == MediaCodec.CodecException.ERROR_INSUFFICIENT_RESOURCE || e.errorCode == MediaCodec.CodecException.ERROR_RECLAIMED)
        throw if (busy) e else Unreadable(e)
    }

    // Null for a file with no sound this phone can read.
    fun length(source: File): Long? = runCatching { open(source) { _, f -> f.getLong(MediaFormat.KEY_DURATION) / 1000 } }.getOrNull()

    private fun <T> open(source: File, use: (MediaExtractor, MediaFormat) -> T): T {
        val x = MediaExtractor()
        try {
            x.setDataSource(source.path)
            val track = (0 until x.trackCount).first { x.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/") }
            x.selectTrack(track)
            return use(x, x.getTrackFormat(track))
        } finally {
            x.release()
        }
    }

    // False for a recording that runs over maxMs, whatever length its file gives.
    fun convert(source: File, to: File, maxMs: Long): Boolean = open(source) { x, f ->
        val dec = reading { MediaCodec.createDecoderByType(f.getString(MediaFormat.KEY_MIME)!!) }
        var enc: Opus? = null
        try {
            reading {
                dec.configure(f, null, null, 0)
                dec.start()
            }
            val info = MediaCodec.BufferInfo()
            var fed = false
            var from = 0
            var channels = 1
            var rate = 0
            var done = 0L
            var sum = 0
            var n = 0
            var due = 0
            var moved = SystemClock.elapsedRealtime()
            while (true) {
                val o = reading {
                    if (!fed) fed = feed(x, dec)
                    dec.dequeueOutputBuffer(info, WAIT_US)
                }
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    from = dec.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = dec.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    if (rate == 0) rate = RATES.first { it <= from }
                }
                if (o < 0) {
                    check(SystemClock.elapsedRealtime() - moved < STUCK_MS) { "the decoder stopped" }
                    continue
                }
                moved = SystemClock.elapsedRealtime()
                val pcm = dec.getOutputBuffer(o)!!.order(java.nio.ByteOrder.nativeOrder()).asShortBuffer()
                val mono = ShortArray(pcm.remaining() / channels + 1)
                var size = 0
                // Each sample out is the average of those that came in since the last one, over all channels.
                while (pcm.hasRemaining()) {
                    sum += pcm.get()
                    if (++n % channels != 0) continue
                    due += rate
                    if (due < from) continue
                    due -= from
                    mono[size++] = (sum / n).toShort()
                    sum = 0
                    n = 0
                }
                dec.releaseOutputBuffer(o, false)
                if (size > 0) (enc ?: Opus(to, rate).also { enc = it }).write(mono, 0, size)
                done += size
                if (done > (maxMs + SPARE_MS) * rate / 1000) return@open false
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
            (enc ?: throw Unreadable(IllegalStateException("no sound"))).finish()
            true
        } finally {
            enc?.release()
            dec.release()
        }
    }

    // True once the whole recording is in.
    private fun feed(x: MediaExtractor, dec: MediaCodec): Boolean {
        while (true) {
            val i = dec.dequeueInputBuffer(0)
            if (i < 0) return false
            val size = x.readSampleData(dec.getInputBuffer(i)!!, 0)
            val end = size < 0
            dec.queueInputBuffer(i, 0, size.coerceAtLeast(0), x.sampleTime.coerceAtLeast(0), if (end) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
            x.advance()
            if (end) return true
        }
    }

    private class Opus(file: File, private val rate: Int) {
        private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
        private val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG)
        private val info = MediaCodec.BufferInfo()
        private var track = -1
        private val held = ShortArray(8 * 1024)
        private var kept = 0
        private var fed = 0L
        // Its last piece can come out while the end is still being fed in.
        private var ended = false

        init {
            codec.configure(
                MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, rate, 1).apply { setInteger(MediaFormat.KEY_BIT_RATE, BITS) },
                null, null, MediaCodec.CONFIGURE_FLAG_ENCODE,
            )
            codec.start()
        }

        // Gathered first: the decoder gives 20 ms at a time, and each trip to the encoder costs about as much however little it carries.
        fun write(pcm: ShortArray, from: Int, size: Int) {
            var at = from
            while (at < from + size) {
                val n = minOf(from + size - at, held.size - kept)
                pcm.copyInto(held, kept, at, at + n)
                kept += n
                at += n
                if (kept == held.size) flush()
            }
        }

        private fun flush() {
            var at = 0
            while (at < kept) at += feed(held, at, kept - at, 0)
            kept = 0
        }

        fun finish() {
            // An encoder runs a little behind and can drop what doesn't fill its last frame, which would cut the last word.
            write(ShortArray(3 * 1024), 0, 3 * 1024)
            flush()
            feed(held, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            val since = SystemClock.elapsedRealtime()
            while (!ended) { drain(WAIT_US); check(SystemClock.elapsedRealtime() - since < STUCK_MS) { "the encoder stopped" } }
            muxer.stop()
            release()
        }

        fun release() {
            codec.release()
            muxer.release()
        }

        private fun feed(pcm: ShortArray, at: Int, size: Int, flags: Int): Int {
            val since = SystemClock.elapsedRealtime()
            while (true) {
                val i = codec.dequeueInputBuffer(WAIT_US)
                if (i >= 0) {
                    val b = codec.getInputBuffer(i)!!.order(java.nio.ByteOrder.nativeOrder()).asShortBuffer()
                    val n = minOf(size, b.remaining())
                    b.put(pcm, at, n)
                    codec.queueInputBuffer(i, 0, n * 2, fed * 1_000_000 / rate, flags)
                    fed += n
                    drain(0)
                    return n
                }
                drain(0)
                check(SystemClock.elapsedRealtime() - since < STUCK_MS) { "the encoder stopped" }
            }
        }

        private fun drain(waitUs: Long) {
            while (!ended) {
                val o = codec.dequeueOutputBuffer(info, waitUs)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = muxer.addTrack(codec.outputFormat)
                    muxer.start()
                } else if (o >= 0) {
                    // The codec's setup bytes already went to the muxer with its format.
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) muxer.writeSampleData(track, codec.getOutputBuffer(o)!!, info)
                    codec.releaseOutputBuffer(o, false)
                    ended = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                } else return
            }
        }
    }
}
