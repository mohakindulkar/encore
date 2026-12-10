package app.encore.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.media.AudioTrack
import android.os.Build
import java.nio.ByteBuffer
import java.nio.ByteOrder

enum class OutputMode { BitPerfect, Mixer }

data class OutputStatus(
    val mode: OutputMode,
    val source: PcmFormat,
    /** What the output stream carries, e.g. "24-bit / 96 kHz". */
    val stream: String,
    val device: String,
    val usb: Boolean,
    /** Why it is not bit-perfect (or null). */
    val note: String?,
)

/**
 * Owns the AudioTrack. On Android 14+ with a USB DAC it asks the system for a bit-perfect mixer
 * (AudioManager.setPreferredMixerAttributes with MIXER_BEHAVIOR_BIT_PERFECT): the samples then go
 * to the DAC untouched, at the file's own rate and depth, with no resampling, mixing or volume.
 */
class AudioOutput(private val ctx: Context) {
    private val am = ctx.getSystemService(AudioManager::class.java)
    val attrs: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()

    @Volatile private var track: AudioTrack? = null
    var format: PcmFormat? = null; private set
    var status: OutputStatus? = null; private set
    private var encoding = AudioFormat.ENCODING_PCM_16BIT
    private var down = 1
    private var bpDevice: AudioDeviceInfo? = null

    /** Samples (or bytes, for packed formats) handed to the AudioTrack since configure/flush. */
    @Volatile private var writtenUnits = 0L
    @Volatile private var unitsPerFrame = 2
    /** Source frames the AudioTrack has accepted. */
    val written: Long get() = writtenUnits / unitsPerFrame * down
    /** Source frames accepted plus those still waiting in [pending]. */
    val queued: Long get() = (writtenUnits + (pendingLen - pendingOff)) / unitsPerFrame * down

    // A converted chunk that the AudioTrack hasn't taken yet (writes never block the engine).
    private var pendingKind = 0 // 0 none, 1 shorts, 2 floats, 3 bytes
    @Volatile private var pendingOff = 0
    @Volatile private var pendingLen = 0
    val hasPending get() = pendingKind != 0

    private var lastRaw = 0L
    private var wraps = 0L
    private var paused = true

    private var shorts = ShortArray(0)
    private var floats = FloatArray(0)
    private var bytes: ByteBuffer = ByteBuffer.allocateDirect(0)

    val isOpen get() = track != null

    fun usbDevice(): AudioDeviceInfo? = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull {
        it.type == AudioDeviceInfo.TYPE_USB_HEADSET || it.type == AudioDeviceInfo.TYPE_USB_DEVICE
    }

    private fun currentDeviceName(): String {
        val outs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val usb = outs.firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_HEADSET || it.type == AudioDeviceInfo.TYPE_USB_DEVICE }
        if (usb != null) return "USB DAC · " + usb.productName
        outs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET }
            ?.let { return "Bluetooth · " + it.productName }
        outs.firstOrNull { it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET }
            ?.let { return "Wired headphones" }
        return "Phone speaker"
    }

    private fun mask(ch: Int) = when (ch) {
        1 -> AudioFormat.CHANNEL_OUT_MONO
        2 -> AudioFormat.CHANNEL_OUT_STEREO
        4 -> AudioFormat.CHANNEL_OUT_QUAD
        6 -> AudioFormat.CHANNEL_OUT_5POINT1
        8 -> AudioFormat.CHANNEL_OUT_7POINT1_SURROUND
        else -> AudioFormat.CHANNEL_OUT_STEREO
    }

    private fun bytesPer(enc: Int) = when (enc) {
        AudioFormat.ENCODING_PCM_16BIT -> 2
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
        else -> 4
    }

    private fun encName(enc: Int, depth: Int) = when (enc) {
        AudioFormat.ENCODING_PCM_16BIT -> "16-bit"
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> "24-bit"
        AudioFormat.ENCODING_PCM_32BIT -> if (depth < 32) "$depth-bit in 32" else "32-bit"
        AudioFormat.ENCODING_PCM_FLOAT -> "32-bit float"
        else -> "PCM"
    }

    /** Picks a bit-perfect mixer config that carries [f] unchanged, or explains why there is none. */
    private fun findBitPerfect(dev: AudioDeviceInfo, f: PcmFormat): Pair<Any?, String?> {
        if (Build.VERSION.SDK_INT < 34) return null to "Bit-perfect needs Android 14 or newer"
        val all = am.getSupportedMixerAttributes(dev)
            .filter { it.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT }
        if (all.isEmpty()) return null to "This phone doesn't offer bit-perfect USB output"
        val atRate = all.filter { it.format.sampleRate == f.sampleRate && it.format.channelMask == mask(f.channels) }
        if (atRate.isEmpty()) {
            val rates = all.map { it.format.sampleRate }.distinct().sorted().joinToString { "%.1f".format(it / 1000f).removeSuffix(".0") }
            return null to "DAC can't take ${f.label} bit-perfect (it offers $rates kHz)"
        }
        val prefs = when {
            f.bitDepth <= 16 -> listOf(AudioFormat.ENCODING_PCM_16BIT, AudioFormat.ENCODING_PCM_24BIT_PACKED, AudioFormat.ENCODING_PCM_32BIT)
            f.bitDepth <= 24 -> listOf(AudioFormat.ENCODING_PCM_24BIT_PACKED, AudioFormat.ENCODING_PCM_32BIT)
            else -> listOf(AudioFormat.ENCODING_PCM_32BIT)
        }
        for (e in prefs) atRate.firstOrNull { it.format.encoding == e }?.let { return it to null }
        return null to "DAC can't take ${f.bitDepth}-bit bit-perfect at this rate"
    }

    /** (Re)creates the AudioTrack for [f]. */
    @Synchronized
    fun configure(f: PcmFormat, wantBitPerfect: Boolean, lossless: Boolean) {
        close()
        val usb = usbDevice()
        var note: String? = null
        var mode = OutputMode.Mixer
        down = 1
        encoding = if (f.bitDepth <= 16) AudioFormat.ENCODING_PCM_16BIT else AudioFormat.ENCODING_PCM_FLOAT
        if (usb != null) {
            if (!wantBitPerfect) note = "Bit-perfect is turned off in Settings"
            else {
                val (mix, why) = findBitPerfect(usb, f)
                note = why
                if (mix != null && Build.VERSION.SDK_INT >= 34) {
                    val m = mix as AudioMixerAttributes
                    if (am.setPreferredMixerAttributes(attrs, usb, m)) {
                        mode = OutputMode.BitPerfect
                        encoding = m.format.encoding
                        bpDevice = usb
                    } else note = "Android refused the bit-perfect request"
                }
            }
            if (mode != OutputMode.BitPerfect && Build.VERSION.SDK_INT >= 34) {
                runCatching { am.clearPreferredMixerAttributes(attrs, usb) }
            }
        } else note = "Connect a USB DAC for bit-perfect output"
        if (!lossless && mode == OutputMode.BitPerfect) note = "Lossy file: output is exact, but the file itself isn't lossless"

        var rate = f.sampleRate
        var t: AudioTrack? = null
        while (t == null) {
            t = runCatching { build(rate, f.channels, encoding) }.getOrNull()
            if (t == null) {
                if (mode == OutputMode.BitPerfect) {
                    // Fall back to the normal mixer.
                    mode = OutputMode.Mixer
                    note = "Bit-perfect stream couldn't open"
                    if (Build.VERSION.SDK_INT >= 34) usb?.let { runCatching { am.clearPreferredMixerAttributes(attrs, it) } }
                    bpDevice = null
                    encoding = AudioFormat.ENCODING_PCM_FLOAT
                } else if (rate > 48000) {
                    rate /= 2; down *= 2
                    encoding = AudioFormat.ENCODING_PCM_FLOAT
                } else throw IllegalStateException("Couldn't open audio output for ${f.label}")
            }
        }
        if (mode == OutputMode.BitPerfect) usb?.let { t.preferredDevice = it }
        track = t
        format = f
        clearPending()
        writtenUnits = 0; lastRaw = 0; wraps = 0
        unitsPerFrame = f.channels * when (encoding) {
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
            AudioFormat.ENCODING_PCM_32BIT -> 4
            else -> 1
        }
        paused = true
        val streamRate = if (rate % 1000 == 0) "${rate / 1000}" else "%.1f".format(rate / 1000f)
        status = OutputStatus(
            mode = mode,
            source = f,
            stream = encName(encoding, f.bitDepth) + " / $streamRate kHz",
            device = currentDeviceName(),
            usb = usb != null,
            note = if (mode == OutputMode.BitPerfect) (if (!lossless) note else null) else note,
        )
        Vis.reset(rate)
    }

    private fun build(rate: Int, ch: Int, enc: Int): AudioTrack {
        val fmt = AudioFormat.Builder().setSampleRate(rate).setEncoding(enc).setChannelMask(mask(ch)).build()
        val frameBytes = ch * bytesPer(enc)
        val min = AudioTrack.getMinBufferSize(rate, mask(ch), enc).coerceAtLeast(frameBytes * 256)
        val size = maxOf(min * 2, rate * frameBytes * 3 / 10) // ~300 ms
        return AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(fmt)
            .setBufferSizeInBytes(size)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build().also {
                if (it.state != AudioTrack.STATE_INITIALIZED) { it.release(); error("AudioTrack init failed") }
            }
    }

    fun play() { track?.let { if (paused) { it.play(); paused = false } } }
    fun pause() { track?.let { it.pause(); paused = true } }

    @Synchronized
    fun flush() {
        track?.let {
            it.pause(); it.flush()
            paused = true
        }
        clearPending()
        writtenUnits = 0; lastRaw = 0; wraps = 0
    }

    /** Frames the listener has actually heard since configure/flush. */
    @Synchronized
    fun head(): Long {
        val t = track ?: return 0
        val raw = t.playbackHeadPosition.toLong() and 0xFFFFFFFFL
        if (raw < lastRaw && lastRaw - raw > 0x80000000L) wraps++
        lastRaw = raw
        return minOf(((wraps shl 32) + raw) * down, written)
    }

    private fun clearPending() { pendingKind = 0; pendingOff = 0; pendingLen = 0 }

    /** Converts a chunk for the output; then call [pump] to hand it over. */
    fun queue(c: PcmChunk) {
        val f = format ?: return
        val ch = f.channels
        val n = c.frames * ch
        val d = c.data
        val depth = f.bitDepth
        Vis.push(d, c.frames, ch, depth)
        when (encoding) {
            AudioFormat.ENCODING_PCM_16BIT -> {
                if (shorts.size < n) shorts = ShortArray(n)
                val sh = depth - 16
                if (sh >= 0) for (i in 0 until n) shorts[i] = (d[i] shr sh).toShort()
                else for (i in 0 until n) shorts[i] = (d[i] shl -sh).toShort()
                setPending(1, n)
            }
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val scale = 1f / (1L shl (depth - 1)).toFloat()
                if (down == 1) {
                    if (floats.size < n) floats = FloatArray(n)
                    for (i in 0 until n) floats[i] = d[i] * scale
                    setPending(2, n)
                } else {
                    val frames = c.frames / down
                    val m = frames * ch
                    if (floats.size < m) floats = FloatArray(m)
                    for (fr in 0 until frames) for (k in 0 until ch) {
                        var s = 0f
                        for (j in 0 until down) s += d[(fr * down + j) * ch + k]
                        floats[fr * ch + k] = s * scale / down
                    }
                    setPending(2, m)
                }
            }
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
                val buf = buffer(n * 3)
                val sh = 24 - depth
                for (i in 0 until n) {
                    val v = d[i] shl sh
                    buf.put(v.toByte()); buf.put((v shr 8).toByte()); buf.put((v shr 16).toByte())
                }
                setPending(3, n * 3)
            }
            else -> { // 32-bit integer
                val buf = buffer(n * 4)
                val sh = 32 - depth
                for (i in 0 until n) buf.putInt(d[i] shl sh)
                setPending(3, n * 4)
            }
        }
    }

    private fun setPending(kind: Int, len: Int) {
        pendingKind = kind; pendingOff = 0; pendingLen = len
    }

    /**
     * Hands the pending chunk to the AudioTrack without blocking: while the buffer is full it naps a
     * few ms, and gives up (returning false, data kept) as soon as [yieldNow] says so.
     */
    fun pump(yieldNow: () -> Boolean): Boolean {
        val t = track ?: run { clearPending(); return true }
        while (pendingOff < pendingLen) {
            val left = pendingLen - pendingOff
            val k = when (pendingKind) {
                1 -> t.write(shorts, pendingOff, left, AudioTrack.WRITE_NON_BLOCKING)
                2 -> t.write(floats, pendingOff, left, AudioTrack.WRITE_NON_BLOCKING)
                else -> {
                    bytes.limit(pendingLen); bytes.position(pendingOff)
                    t.write(bytes, left, AudioTrack.WRITE_NON_BLOCKING)
                }
            }
            if (k < 0) { clearPending(); return true }
            if (k == 0) {
                if (yieldNow()) return false
                Thread.sleep(4)
            } else {
                pendingOff += k
                writtenUnits += k
            }
        }
        clearPending()
        return true
    }

    private fun buffer(size: Int): ByteBuffer {
        if (bytes.capacity() < size) bytes = ByteBuffer.allocateDirect(size).order(ByteOrder.LITTLE_ENDIAN)
        bytes.clear()
        return bytes
    }

    @Synchronized
    fun close() {
        track?.let { runCatching { it.pause(); it.flush() }; it.release() }
        track = null
        clearPending()
        format = null
        if (Build.VERSION.SDK_INT >= 34) bpDevice?.let { dev -> runCatching { am.clearPreferredMixerAttributes(attrs, dev) } }
        bpDevice = null
    }
}

/** Ring buffer of what was written, so the visualizer can draw what is being heard right now. */
object Vis {
    private const val SIZE = 1 shl 15
    private val ring = FloatArray(SIZE)
    @Volatile private var count = 0L
    @Volatile var rate = 44100; private set
    private var decim = 1
    private var phase = 0

    fun reset(sampleRate: Int) {
        decim = maxOf(1, sampleRate / 48000)
        rate = sampleRate / decim
        count = 0
        phase = 0
    }

    fun push(d: IntArray, frames: Int, ch: Int, depth: Int) {
        val scale = 1f / (1L shl (depth - 1)).toFloat() / ch
        var c = count
        for (f in 0 until frames) {
            if (++phase < decim) continue
            phase = 0
            var s = 0f
            val b = f * ch
            for (k in 0 until ch) s += d[b + k]
            ring[(c and (SIZE - 1).toLong()).toInt()] = s * scale
            c++
        }
        count = c
    }

    /** Copies the [dst].size samples that end [lagFrames] output frames before the write head. */
    fun snapshot(dst: FloatArray, lagFrames: Long): Boolean {
        val end = count - lagFrames / decim
        if (end < dst.size) return false
        val start = end - dst.size
        for (i in dst.indices) dst[i] = ring[((start + i) and (SIZE - 1).toLong()).toInt()]
        return true
    }
}
