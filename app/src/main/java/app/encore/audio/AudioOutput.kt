package app.encore.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.media.AudioTrack
import android.media.PlaybackParams
import android.os.Build
import java.io.IOException
import java.util.concurrent.Executors
import java.nio.ByteBuffer
import java.nio.ByteOrder

enum class OutputMode { Direct, BitPerfect, Mixer }

/** Settings › Output: 0 = Encore's USB driver, 1 = Android's bit-perfect mode, 2 = Android's mixer. */
object Driver { const val ENCORE = 0; const val ANDROID_BP = 1; const val MIXER = 2 }

data class OutputPrefs(val driver: Int, val speed: Float = 1f, val pitch: Float = 1f, val volume: Float = 0.35f) {
    val tempo get() = speed != 1f || pitch != 1f
}

/** The USB DAC went away or stopped answering while Encore was driving it. */
class OutputLostException(msg: String) : IOException(msg)

data class OutputStatus(
    val mode: OutputMode,
    val source: PcmFormat,
    /** What the output stream carries, e.g. "24-bit / 96 kHz". */
    val stream: String,
    val device: String,
    val usb: Boolean,
    /** Why it is not bit-perfect (or null). */
    val note: String?,
    /** Direct mode: the DAC's own volume control is used (else digital volume in Encore). */
    val hardwareVolume: Boolean = false,
)

/**
 * Owns the AudioTrack. On Android 14+ with a USB DAC it asks the system for a bit-perfect mixer
 * (AudioManager.setPreferredMixerAttributes with MIXER_BEHAVIOR_BIT_PERFECT): the samples then go
 * to the DAC untouched, at the file's own rate and depth, with no resampling, mixing or volume.
 */
class AudioOutput(private val ctx: Context) {
    private val am = ctx.getSystemService(AudioManager::class.java)
    val usb = UsbDirect(ctx)
    private val usbIo = Executors.newSingleThreadExecutor { r -> Thread(r, "encore-usb-ctl").apply { isDaemon = true } }

    // Direct (Encore USB driver) state.
    @Volatile private var direct: UsbDac? = null
    @Volatile private var directOpen: UsbDac.Open? = null
    @Volatile private var softGain = 1f
    @Volatile var volume = 0.35f; private set
    val mode get() = status?.mode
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

    val isOpen get() = track != null || directOpen != null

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

    /**
     * (Re)creates the output for [f]. Not synchronized as a whole: taking over or giving back a USB
     * DAC can take a moment, and the UI keeps asking [head] meanwhile.
     */
    fun configure(f: PcmFormat, prefs: OutputPrefs, lossless: Boolean) {
        close()
        volume = prefs.volume
        var directNote: String? = null
        if (prefs.driver == Driver.ENCORE && !prefs.tempo) {
            val (dac, why) = usb.acquire()
            if (dac != null) {
                val (alt, why2) = dac.choose(f)
                if (alt != null) {
                    val ok = runCatching { configureDirect(f, dac, alt, lossless) }
                    if (ok.isSuccess) return
                    directNote = "USB driver couldn't start: " + (ok.exceptionOrNull()?.message ?: "unknown error")
                } else directNote = why2
            } else directNote = why
        }
        if (usb.dac != null) {
            usb.release()
            waitForAndroidUsb()
        }
        val wantBitPerfect = prefs.driver != Driver.MIXER && !prefs.tempo
        val usb = usbDevice()
        var note: String? = directNote
        var mode = OutputMode.Mixer
        down = 1
        encoding = if (f.bitDepth <= 16) AudioFormat.ENCODING_PCM_16BIT else AudioFormat.ENCODING_PCM_FLOAT
        if (prefs.tempo) note = "Speed or Transpose is on, so audio goes through Android's mixer"
        if (usb != null) {
            if (prefs.tempo) Unit
            else if (!wantBitPerfect) note = "Bit-perfect is turned off in Settings"
            else {
                val (mix, why) = findBitPerfect(usb, f)
                note = why
                if (directNote != null && mix == null) note = directNote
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
        } else if (note == null) note = "Connect a USB DAC for bit-perfect output"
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
        if (prefs.tempo) {
            runCatching { t.playbackParams = PlaybackParams().setSpeed(prefs.speed).setPitch(prefs.pitch) }
                .onFailure { note = "This phone couldn't change speed or pitch" }
        }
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

    private fun configureDirect(f: PcmFormat, dac: UsbDac, alt: UacAlt, lossless: Boolean) {
        val o = dac.start(f, alt)
        direct = dac
        directOpen = o
        format = f
        down = 1
        clearPending()
        writtenUnits = 0; lastRaw = 0; wraps = 0
        unitsPerFrame = o.frameBytes
        paused = true
        val hw = dac.hasHardwareVolume
        applyVolume(volume)
        val rate = f.sampleRate
        val streamRate = if (rate % 1000 == 0) "${rate / 1000}" else "%.1f".format(rate / 1000f)
        val slot = if (alt.subslot * 8 == alt.bits) "${alt.bits}-bit" else "${alt.bits}-bit in ${alt.subslot * 8}"
        status = OutputStatus(
            mode = OutputMode.Direct,
            source = f,
            stream = "$slot / $streamRate kHz",
            device = "USB DAC · " + dac.name,
            usb = true,
            note = when {
                !lossless -> "Lossy file: output is exact, but the file itself isn't lossless"
                !hw -> "This DAC has no volume control, so Encore sets volume digitally. At 100% it's bit-perfect."
                else -> null
            },
            hardwareVolume = hw,
        )
        Vis.reset(rate)
    }

    /** After giving the DAC back to Android, wait until Android lists it again so audio doesn't hit the speaker. */
    private fun waitForAndroidUsb() {
        val end = System.currentTimeMillis() + 2500
        while (usbDevice() == null && System.currentTimeMillis() < end) Thread.sleep(50)
    }

    /** Volume for direct mode (0..1). Hardware volume if the DAC has it, else digital. */
    fun setVolume(v: Float) {
        volume = v.coerceIn(0f, 1f)
        applyVolume(volume)
    }

    /** Normalizer gain for the DAC's hardware volume (dB); samples stay bit-perfect. */
    @Volatile private var hwTrackDb = 0f
    @Volatile private var wantVol: Pair<Float, Float>? = null
    private val volBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    val hardwareGain get() = direct?.hasHardwareVolume == true
    fun setHardwareTrackGain(db: Float) {
        if (db == hwTrackDb) return
        hwTrackDb = db
        applyVolume(volume)
    }

    private fun applyVolume(v: Float) {
        val d = direct ?: return
        if (d.hasHardwareVolume) {
            softGain = 1f
            // Latest wins: one writer, at most one USB volume request in flight, ~30 a second max.
            // Holding a volume key used to queue a request per step.
            wantVol = v to hwTrackDb
            if (volBusy.compareAndSet(false, true)) usbIo.execute {
                try {
                    while (true) {
                        val w = wantVol ?: break
                        wantVol = null
                        val dac = direct ?: break
                        runCatching { dac.setVolume(w.first, w.second) }
                        Thread.sleep(30)
                    }
                } finally {
                    volBusy.set(false)
                    if (wantVol != null) applyVolume(volume)
                }
            }
        } else softGain = volumeGain(v)
    }

    /** Changes speed/pitch live. Returns false when the current output can't (direct or bit-perfect). */
    fun setTempo(speed: Float, pitch: Float): Boolean {
        val t = track ?: return false
        if (status?.mode != OutputMode.Mixer) return false
        return runCatching { t.playbackParams = PlaybackParams().setSpeed(speed).setPitch(pitch) }.isSuccess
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

    @Synchronized
    fun play() {
        directOpen?.let { if (paused) { direct?.streamHandle?.let { h -> UsbNative.pause(h, false) }; paused = false }; return }
        track?.let { if (paused) { it.play(); paused = false } }
    }
    @Synchronized
    fun pause() {
        directOpen?.let { direct?.streamHandle?.let { h -> UsbNative.pause(h, true) }; paused = true; return }
        track?.let { it.pause(); paused = true }
    }

    @Synchronized
    fun flush() {
        if (directOpen != null) direct?.streamHandle?.let { UsbNative.pause(it, true); UsbNative.flush(it) }
        if (directOpen != null) paused = true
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
        if (directOpen != null) {
            val h = direct?.streamHandle ?: return 0
            return minOf(UsbNative.played(h), written)
        }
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
        directOpen?.let { o ->
            val slot = o.alt.subslot
            val outCh = o.channels
            val buf = buffer(c.frames * outCh * slot)
            val sh = slot * 8 - depth
            val g = softGain
            val gq = (g.toDouble() * (1L shl 30)).toLong()
            var p = 0
            val arr = bytes
            for (fr in 0 until c.frames) {
                val b = fr * ch
                for (k in 0 until outCh) {
                    var s = d[b + if (k < ch) k else ch - 1]
                    if (g < 1f) s = ((s.toLong() * gq) shr 30).toInt()
                    val v = s shl sh
                    arr.put(p, v.toByte())
                    if (slot > 1) arr.put(p + 1, (v shr 8).toByte())
                    if (slot > 2) arr.put(p + 2, (v shr 16).toByte())
                    if (slot > 3) arr.put(p + 3, (v shr 24).toByte())
                    p += slot
                }
            }
            setPending(4, p)
            return
        }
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
        if (directOpen != null) return pumpDirect(yieldNow)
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

    private fun pumpDirect(yieldNow: () -> Boolean): Boolean {
        val h = direct?.streamHandle ?: run { clearPending(); return true }
        while (pendingOff < pendingLen) {
            val k = UsbNative.write(h, bytes, pendingOff, pendingLen - pendingOff)
            if (k < 0) {
                val err = UsbNative.error(h)
                clearPending()
                throw OutputLostException("USB DAC stopped responding" + if (err != 0) " ($err)" else "")
            }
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

    /** True if the direct stream died (e.g. the DAC was unplugged). */
    @Synchronized
    fun directFailed(): Boolean {
        val h = direct?.streamHandle ?: return false
        return directOpen != null && UsbNative.error(h) != 0
    }

    private fun buffer(size: Int): ByteBuffer {
        if (bytes.capacity() < size) bytes = ByteBuffer.allocateDirect(size).order(ByteOrder.LITTLE_ENDIAN)
        bytes.clear()
        return bytes
    }

    @Synchronized
    fun close() {
        if (directOpen != null) {
            runCatching { direct?.stopStream() }
            directOpen = null
            direct = null
        }
        track?.let { runCatching { it.pause(); it.flush() }; it.release() }
        track = null
        clearPending()
        format = null
        if (Build.VERSION.SDK_INT >= 34) bpDevice?.let { dev -> runCatching { am.clearPreferredMixerAttributes(attrs, dev) } }
        bpDevice = null
    }

    /** Closes everything and hands a USB DAC back to Android. Engine thread only. */
    fun release() {
        close()
        usb.release()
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
