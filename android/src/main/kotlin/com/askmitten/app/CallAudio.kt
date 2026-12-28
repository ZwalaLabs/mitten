package com.askmitten.app

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.SystemClock
import java.io.File

// Turns a recorded call into files the speech service takes: it refuses the .amr many dialers save.
object CallAudio {
    // The longest call Mitten takes, in one part: the speech service numbers the speakers anew in each.
    const val PART_MS = Calls.MAX_MS
    // The proxy takes 8 MB of base64, which is a third larger than the file.
    private const val MAX_BYTES = 6_000_000L
    // Speech needs no more, and the encoder sounds better at this rate for so few bits.
    private const val RATE = 16_000
    private const val BITS = 32_000
    private const val WAIT_US = 5_000L
    private const val STUCK_MS = 10_000L

    class Part(val file: File, val format: String, val start: Long)

    // Null for a file with no sound this phone can read.
    fun length(source: File): Long? = runCatching { open(source) { _, f -> f.getLong(MediaFormat.KEY_DURATION) / 1000 } }.getOrNull()

    // Equal parts, so a call just over the limit doesn't end in a scrap; the same file always splits the same way.
    fun parts(source: File, dir: File): List<Part> = open(source) { x, f ->
        val ms = f.getLong(MediaFormat.KEY_DURATION) / 1000
        val asIs = ready(source, f.getString(MediaFormat.KEY_MIME))
        if (asIs != null && ms <= PART_MS && source.length() <= MAX_BYTES) listOf(Part(source, asIs, 0))
        else convert(x, f, ms, ((ms + PART_MS - 1) / PART_MS).toInt().coerceAtLeast(1), dir)
    }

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

    // By the file's first bytes, not its name: .m4a files also hold other codecs, and loose AAC has no container.
    private fun ready(source: File, mime: String?): String? {
        val head = ByteArray(8).also { b -> source.inputStream().use { it.read(b) } }
        return when {
            mime == MediaFormat.MIMETYPE_AUDIO_MPEG -> "mp3"
            mime == MediaFormat.MIMETYPE_AUDIO_AAC && String(head, 4, 4, Charsets.ISO_8859_1) == "ftyp" -> "m4a"
            else -> null
        }
    }

    private fun convert(x: MediaExtractor, f: MediaFormat, ms: Long, count: Int, dir: File): List<Part> {
        val out = mutableListOf<Part>()
        val dec = MediaCodec.createDecoderByType(f.getString(MediaFormat.KEY_MIME)!!)
        var enc: M4a? = null
        try {
            dec.configure(f, null, null, 0)
            dec.start()
            val info = MediaCodec.BufferInfo()
            var fed = false
            var rate = 0
            // How many samples, over all channels, become one.
            var step = 1
            var perPart = 0L
            var done = 0L
            var sum = 0
            var n = 0
            var moved = SystemClock.elapsedRealtime()
            while (true) {
                while (!fed) {
                    val i = dec.dequeueInputBuffer(0)
                    if (i < 0) break
                    val size = x.readSampleData(dec.getInputBuffer(i)!!, 0)
                    fed = size < 0
                    dec.queueInputBuffer(i, 0, size.coerceAtLeast(0), x.sampleTime.coerceAtLeast(0), if (fed) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                    x.advance()
                }
                val o = dec.dequeueOutputBuffer(info, WAIT_US)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED && rate == 0) {
                    val from = dec.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    val thin = (from / RATE).coerceAtLeast(1)
                    step = dec.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT) * thin
                    rate = from / thin
                    perPart = (ms * rate / 1000 + count - 1) / count
                }
                if (o < 0) {
                    check(SystemClock.elapsedRealtime() - moved < STUCK_MS) { "the decoder stopped" }
                    continue
                }
                moved = SystemClock.elapsedRealtime()
                val pcm = dec.getOutputBuffer(o)!!.order(java.nio.ByteOrder.nativeOrder()).asShortBuffer()
                val mono = ShortArray(pcm.remaining() / step + 1)
                var size = 0
                while (pcm.hasRemaining()) {
                    sum += pcm.get()
                    if (++n < step) continue
                    mono[size++] = (sum / step).toShort()
                    sum = 0
                    n = 0
                }
                dec.releaseOutputBuffer(o, false)
                var at = 0
                while (at < size) {
                    if (enc == null || done == out.size * perPart && out.size < count) {
                        enc?.finish()
                        val part = Part(File(dir, "${out.size}.m4a"), "m4a", done * 1000 / rate)
                        enc = M4a(part.file, rate)
                        out += part
                    }
                    val take = if (out.size == count) size - at else minOf((size - at).toLong(), out.size * perPart - done).toInt()
                    enc.write(mono, at, take)
                    at += take
                    done += take
                }
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
            enc?.finish()
            check(out.isNotEmpty()) { "no sound" }
            return out
        } finally {
            enc?.release()
            dec.release()
        }
    }

    private class M4a(file: File, private val rate: Int) {
        private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        private val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        private val info = MediaCodec.BufferInfo()
        private var track = -1
        private val held = ShortArray(8 * 1024)
        private var kept = 0
        private var fed = 0L
        // Its last piece can come out while the end is still being fed in.
        private var ended = false

        init {
            codec.configure(
                MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 1).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, BITS)
                },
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
            // The encoder runs two frames behind and drops what doesn't fill the last one, which cut a third of a second of speech.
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
