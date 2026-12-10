package app.encore.audio

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.Closeable
import java.io.IOException
import java.nio.ByteOrder

data class PcmFormat(val sampleRate: Int, val channels: Int, val bitDepth: Int) {
    val label: String
        get() {
            val khz = if (sampleRate % 1000 == 0) "${sampleRate / 1000}" else "%.1f".format(sampleRate / 1000f)
            return "$bitDepth-bit / $khz kHz"
        }
}

/** Interleaved integer samples, [frames] frames, the first being frame [startFrame] of the track. */
class PcmChunk(var data: IntArray, var frames: Int, var startFrame: Long)

interface Decoder : Closeable {
    val format: PcmFormat
    /** Length in frames, or -1 if unknown. */
    val totalFrames: Long
    /** Next chunk (the returned object is reused), or null at the end. */
    fun read(): PcmChunk?
    fun seek(frame: Long)
    /** True for lossless sources, where bit-perfect output is meaningful. */
    val lossless: Boolean get() = true
}

fun openDecoder(ext: String, src: ByteSource): Decoder = when (ext.lowercase()) {
    "flac" -> FlacDecoder(src)
    "wav", "wave" -> WavDecoder(src)
    else -> CodecDecoder(src)
}

/** RIFF/WAVE PCM. */
class WavDecoder(private val src: ByteSource) : Decoder {
    private var dataStart = 0L
    private var dataLen = 0L
    private var fmtTag = 1
    private var bits = 16
    private var ch = 2
    private var rate = 44100
    private var pos = 0L
    private val raw = ByteArray(4096 * 8 * 4)
    private val out = PcmChunk(IntArray(raw.size), 0, 0)

    init {
        val h = ByteArray(12)
        readFully(0, h, 12)
        if (String(h, 0, 4) != "RIFF" || String(h, 8, 4) != "WAVE") throw IOException("Not a WAV file")
        var p = 12L
        val c = ByteArray(8)
        while (p + 8 <= src.size) {
            readFully(p, c, 8)
            val id = String(c, 0, 4)
            val len = le(c, 4, 4).toLong() and 0xFFFFFFFFL
            if (id == "fmt ") {
                val f = ByteArray(minOf(len, 40).toInt())
                readFully(p + 8, f, f.size)
                fmtTag = le(f, 0, 2)
                ch = le(f, 2, 2)
                rate = le(f, 4, 4)
                bits = le(f, 14, 2)
                if (fmtTag == 0xFFFE && f.size >= 26) fmtTag = le(f, 24, 2)
            } else if (id == "data") {
                dataStart = p + 8
                dataLen = minOf(len, src.size - dataStart)
                break
            }
            p += 8 + len + (len and 1)
        }
        if (dataStart == 0L) throw IOException("WAV without data")
        if (fmtTag != 1 && fmtTag != 3) throw IOException("Compressed WAV is not supported")
    }

    private val frameBytes get() = ch * (bits / 8)
    override val format get() = PcmFormat(rate, ch, if (fmtTag == 3) 24 else bits.coerceAtLeast(16))
    override val totalFrames get() = dataLen / frameBytes

    private fun readFully(at: Long, b: ByteArray, n: Int) {
        var got = 0
        while (got < n) {
            val k = src.readAt(at + got, b, got, n - got)
            if (k < 0) throw IOException("Short file")
            got += k
        }
    }

    private fun le(b: ByteArray, o: Int, n: Int): Int {
        var v = 0
        for (i in n - 1 downTo 0) v = (v shl 8) or (b[o + i].toInt() and 0xFF)
        return v
    }

    override fun read(): PcmChunk? {
        val fb = frameBytes
        val left = dataLen - pos
        if (left < fb) return null
        val frames = (minOf(left, raw.size.toLong()) / fb).toInt()
        val n = frames * fb
        readFully(dataStart + pos, raw, n)
        val d = out.data
        val bps = bits / 8
        var k = 0
        var i = 0
        while (i < n) {
            d[k++] = when {
                fmtTag == 3 && bits == 32 -> {
                    val f = java.lang.Float.intBitsToFloat(le(raw, i, 4))
                    (f.coerceIn(-1f, 1f) * 8388607f).toInt()
                }
                bits == 8 -> ((raw[i].toInt() and 0xFF) - 128) shl 8
                bits == 16 -> (raw[i].toInt() and 0xFF) or (raw[i + 1].toInt() shl 8)
                bits == 24 -> (raw[i].toInt() and 0xFF) or ((raw[i + 1].toInt() and 0xFF) shl 8) or (raw[i + 2].toInt() shl 16)
                else -> le(raw, i, 4)
            }
            i += bps
        }
        out.frames = frames
        out.startFrame = pos / fb
        pos += n
        return out
    }

    override fun seek(frame: Long) { pos = (frame.coerceAtLeast(0) * frameBytes).coerceAtMost(dataLen) }
    override fun close() = src.close()
}

/** Everything else (MP3, AAC/M4A, ALAC, Ogg, Opus) through Android's own decoders. */
class CodecDecoder(private val src: ByteSource) : Decoder {
    private val ex = MediaExtractor()
    private val codec: MediaCodec
    private val info = MediaCodec.BufferInfo()
    private var inEos = false
    private var outEos = false
    private var rate: Int
    private var ch: Int
    private var floatOut = false
    private var durationUs = -1L
    private var skipUntilUs = -1L
    private var out = PcmChunk(IntArray(8192), 0, 0)
    private var primed: PcmChunk? = null
    private val mime: String

    init {
        ex.setDataSource(object : MediaDataSource() {
            override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
                if (position >= src.size) return -1
                if (size == 0) return 0
                return src.readAt(position, buffer, offset, size)
            }
            override fun getSize(): Long = src.size
            override fun close() {}
        })
        val idx = (0 until ex.trackCount).firstOrNull {
            ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        } ?: throw IOException("No audio track")
        val f = ex.getTrackFormat(idx)
        ex.selectTrack(idx)
        mime = f.getString(MediaFormat.KEY_MIME)!!
        rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        ch = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        if (f.containsKey(MediaFormat.KEY_DURATION)) durationUs = f.getLong(MediaFormat.KEY_DURATION)
        codec = MediaCodec.createDecoderByType(mime)
        codec.configure(f, null, null, 0)
        codec.start()
        // Decode the first buffer now so the real output format (e.g. HE-AAC rate) is known.
        primed = readInternal()?.let { c -> PcmChunk(c.data.copyOf(c.frames * ch), c.frames, c.startFrame) }
    }

    override val lossless: Boolean get() = mime == "audio/alac" || mime == "audio/raw"
    override val format get() = PcmFormat(rate, ch, if (floatOut) 24 else 16)
    override val totalFrames get() = if (durationUs > 0) durationUs * rate / 1_000_000 else -1

    override fun read(): PcmChunk? {
        primed?.let { primed = null; return it }
        return readInternal()
    }

    private fun readInternal(): PcmChunk? {
        while (!outEos) {
            if (!inEos) {
                val ii = codec.dequeueInputBuffer(5_000)
                if (ii >= 0) {
                    val buf = codec.getInputBuffer(ii)!!
                    val n = ex.readSampleData(buf, 0)
                    if (n < 0) {
                        codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inEos = true
                    } else {
                        codec.queueInputBuffer(ii, 0, n, ex.sampleTime, 0)
                        ex.advance()
                    }
                }
            }
            val oi = codec.dequeueOutputBuffer(info, 5_000)
            if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val of = codec.outputFormat
                rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                ch = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                floatOut = of.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                    of.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
            } else if (oi >= 0) {
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outEos = true
                val buf = codec.getOutputBuffer(oi)!!.order(ByteOrder.LITTLE_ENDIAN)
                buf.position(info.offset); buf.limit(info.offset + info.size)
                val samples = if (floatOut) info.size / 4 else info.size / 2
                if (out.data.size < samples) out.data = IntArray(samples)
                val d = out.data
                if (floatOut) {
                    val fb = buf.asFloatBuffer()
                    for (i in 0 until samples) d[i] = (fb.get(i).coerceIn(-1f, 1f) * 8388607f).toInt()
                } else {
                    val sb = buf.asShortBuffer()
                    for (i in 0 until samples) d[i] = sb.get(i).toInt()
                }
                codec.releaseOutputBuffer(oi, false)
                var frames = samples / ch
                var start = info.presentationTimeUs * rate / 1_000_000
                if (skipUntilUs >= 0) {
                    val skipFrames = ((skipUntilUs - info.presentationTimeUs) * rate / 1_000_000).toInt()
                    if (skipFrames >= frames) continue
                    if (skipFrames > 0) {
                        System.arraycopy(d, skipFrames * ch, d, 0, (frames - skipFrames) * ch)
                        frames -= skipFrames
                        start += skipFrames
                    }
                    skipUntilUs = -1
                }
                if (frames <= 0) continue
                out.frames = frames
                out.startFrame = start
                return out
            }
        }
        return null
    }

    override fun seek(frame: Long) {
        primed = null
        val us = frame * 1_000_000 / rate
        ex.seekTo(us, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        codec.flush()
        inEos = false; outEos = false
        skipUntilUs = us
    }

    override fun close() {
        runCatching { codec.stop() }
        runCatching { codec.release() }
        runCatching { ex.release() }
        src.close()
    }
}
