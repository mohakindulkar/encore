package app.encore.audio

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.nio.ByteBuffer
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

/** JNI bridge to the native isochronous streamer (src/main/cpp/usbaudio.c). */
object UsbNative {
    val loaded = runCatching { System.loadLibrary("encoreusb") }.isSuccess

    @JvmStatic external fun claim(fd: Int, iface: Int): Int
    @JvmStatic external fun release(fd: Int, iface: Int)
    @JvmStatic external fun setAlt(fd: Int, iface: Int, alt: Int): Int
    @JvmStatic external fun speed(fd: Int): Int
    @JvmStatic external fun start(
        fd: Int, ep: Int, maxPacket: Int, packetsPerSec: Int, rate: Int, frameBytes: Int,
        fbEp: Int, fbMaxPacket: Int, ringBytes: Int,
    ): Long
    @JvmStatic external fun write(h: Long, buf: ByteBuffer, off: Int, len: Int): Int
    @JvmStatic external fun pause(h: Long, paused: Boolean)
    @JvmStatic external fun flush(h: Long)
    @JvmStatic external fun played(h: Long): Long
    @JvmStatic external fun error(h: Long): Int
    @JvmStatic external fun feedbackMilliHz(h: Long, packetsPerSec: Int): Long
    @JvmStatic external fun stop(h: Long)
}

/** One alternate setting of an audio streaming interface that plays PCM. */
data class UacAlt(
    val iface: Int,
    val alt: Int,
    val terminal: Int,
    val channels: Int,
    val subslot: Int,
    val bits: Int,
    /** UAC1: rates listed by the descriptor (empty if continuous). */
    val rates: List<Int>,
    val rateRange: IntRange?,
    val ep: Int,
    val maxPacket: Int,
    val interval: Int,
    val sync: Int, // 1 async, 2 adaptive, 3 synchronous
    val fbEp: Int,
    val fbMaxPacket: Int,
)

/** What the descriptors say about a USB audio device. */
class UacDescriptor(
    val uac2: Boolean,
    val acIface: Int,
    val audioIfaces: List<Int>,
    val alts: List<UacAlt>,
    /** UAC2 entities by id: subtype and raw bytes. UAC1 too (for feature units). */
    val entities: Map<Int, ByteArray>,
) {
    fun subtype(id: Int) = entities[id]?.get(2)?.toInt()?.and(0xff) ?: -1

    companion object {
        fun parse(raw: ByteArray): UacDescriptor? {
            var i = 0
            var curIface = -1; var curAlt = 0; var curClass = -1; var curSub = -1; var curProto = 0
            var uac2 = false
            var acIface = -1
            val audioIfaces = linkedSetOf<Int>()
            val entities = HashMap<Int, ByteArray>()
            val alts = ArrayList<UacAlt>()

            // State for the alt setting being read.
            var terminal = 0; var channels = 0; var subslot = 0; var bits = 0; var pcm = false
            var rates = emptyList<Int>(); var range: IntRange? = null
            var ep = 0; var maxPacket = 0; var interval = 1; var sync = 0; var fbEp = 0; var fbMax = 0
            var synchAddr = 0

            fun flushAlt() {
                if (curClass == 1 && curSub == 2 && curAlt > 0 && pcm && ep != 0 && channels > 0 && subslot > 0) {
                    alts += UacAlt(curIface, curAlt, terminal, channels, subslot, bits, rates, range, ep, maxPacket, interval, sync, fbEp, fbMax)
                }
                terminal = 0; channels = 0; subslot = 0; bits = 0; pcm = false
                rates = emptyList(); range = null
                ep = 0; maxPacket = 0; interval = 1; sync = 0; fbEp = 0; fbMax = 0; synchAddr = 0
            }

            fun u8(o: Int) = raw[o].toInt() and 0xff
            fun u16(o: Int) = u8(o) or (u8(o + 1) shl 8)
            fun u24(o: Int) = u8(o) or (u8(o + 1) shl 8) or (u8(o + 2) shl 16)

            while (i + 2 <= raw.size) {
                val len = u8(i)
                if (len < 2 || i + len > raw.size) break
                val type = u8(i + 1)
                when (type) {
                    0x04 -> if (len >= 9) { // interface
                        flushAlt()
                        curIface = u8(i + 2); curAlt = u8(i + 3)
                        curClass = u8(i + 5); curSub = u8(i + 6); curProto = u8(i + 7)
                        if (curClass == 1) {
                            audioIfaces += curIface
                            if (curSub == 1) { acIface = curIface; uac2 = curProto == 0x20 }
                        }
                    }
                    0x24 -> if (curClass == 1 && len >= 3) { // class-specific interface
                        val sub = u8(i + 2)
                        if (curSub == 1) {
                            if (sub in 2..0x0C && len >= 4) {
                                val id = u8(i + 3)
                                entities[id] = raw.copyOfRange(i, i + len)
                            }
                        } else if (curSub == 2) {
                            if (sub == 1) { // AS_GENERAL
                                terminal = u8(i + 3)
                                if (uac2 && len >= 11) {
                                    pcm = u8(i + 5) == 1 && (u8(i + 6) and 1) != 0
                                    channels = u8(i + 10)
                                } else if (!uac2 && len >= 7) {
                                    pcm = u16(i + 5) == 1
                                }
                            } else if (sub == 2) { // FORMAT_TYPE
                                if (u8(i + 3) != 1) pcm = false
                                if (uac2 && len >= 6) {
                                    subslot = u8(i + 4); bits = u8(i + 5)
                                } else if (!uac2 && len >= 8) {
                                    channels = u8(i + 4); subslot = u8(i + 5); bits = u8(i + 6)
                                    val n = u8(i + 7)
                                    if (n == 0 && len >= 14) range = u24(i + 8)..u24(i + 11)
                                    else rates = List(n) { k -> if (i + 8 + k * 3 + 2 < i + len) u24(i + 8 + k * 3) else 0 }.filter { it > 0 }
                                }
                            }
                        }
                    }
                    0x05 -> if (curClass == 1 && curSub == 2 && len >= 7) { // endpoint
                        val addr = u8(i + 2)
                        val attr = u8(i + 3)
                        val mp = u16(i + 4)
                        val size = (mp and 0x7ff) * (1 + ((mp shr 11) and 3))
                        val isIso = attr and 3 == 1
                        val usage = (attr shr 4) and 3
                        if (isIso && addr and 0x80 == 0 && usage != 1) {
                            ep = addr; maxPacket = size; interval = u8(i + 6).coerceIn(1, 16)
                            sync = (attr shr 2) and 3
                            if (!uac2 && len >= 9) synchAddr = u8(i + 8)
                        } else if (isIso && addr and 0x80 != 0 && (usage == 1 || (!uac2 && usage == 0 && (synchAddr == 0 || synchAddr == addr)))) {
                            if (usage != 2) { fbEp = addr; fbMax = size }
                        }
                    }
                }
                i += len
            }
            flushAlt()
            if (acIface < 0 || alts.isEmpty()) return null
            return UacDescriptor(uac2, acIface, audioIfaces.toList(), alts, entities)
        }
    }
}

/**
 * An open, claimed USB DAC. Owns the device connection while Encore streams to it directly. The
 * kernel's audio driver is detached from every audio interface until [close].
 */
class UsbDac(val device: UsbDevice, private val conn: UsbDeviceConnection, val desc: UacDescriptor) {
    private val fd = conn.fileDescriptor
    val name: String = listOfNotNull(device.manufacturerName, device.productName).joinToString(" ").ifBlank { "USB DAC" }
    private val highSpeed: Boolean
    private var handle = 0L
    private var current: Open? = null
    private var clockId = -1
    private var clockRanges: List<IntArray>? = null

    data class Open(val alt: UacAlt, val rate: Int, val frameBytes: Int, val channels: Int, val packetsPerSec: Int)

    init {
        for (ifc in desc.audioIfaces) {
            val r = UsbNative.claim(fd, ifc)
            if (r != 0) Log.w(TAG, "claim $ifc failed: $r")
        }
        val sp = UsbNative.speed(fd)
        highSpeed = sp >= 3 || (sp < 0 && desc.uac2)
        if (desc.uac2) clockId = findClock()
        Log.i(TAG, "opened $name uac2=${desc.uac2} speed=$sp alts=${desc.alts.size} clock=$clockId")
    }

    val isStreaming get() = handle != 0L
    val streamHandle get() = handle
    val open get() = current

    // ---- clocks (UAC2) ----

    private fun findClock(): Int {
        val term = desc.alts.firstOrNull()?.terminal ?: return -1
        val it = desc.entities[term] ?: return -1
        if (it.size < 8) return -1
        var id = it[7].toInt() and 0xff
        repeat(8) {
            val e = desc.entities[id] ?: return -1
            when (e[2].toInt() and 0xff) {
                0x0A -> return id
                0x0B -> { // selector: ask which input is active
                    val pin = getCur(0x01 shl 8, (id shl 8) or desc.acIface, 1)?.get(0)?.toInt()?.and(0xff) ?: 1
                    val n = e[4].toInt() and 0xff
                    id = e[5 + (pin - 1).coerceIn(0, maxOf(0, n - 1))].toInt() and 0xff
                }
                0x0C -> id = e[4].toInt() and 0xff
                else -> return -1
            }
        }
        return -1
    }

    private fun ranges(): List<IntArray> {
        clockRanges?.let { return it }
        if (clockId < 0) return emptyList()
        val idx = (clockId shl 8) or desc.acIface
        val head = ByteArray(2)
        val n0 = conn.controlTransfer(0xA1, 0x02, 0x0100, idx, head, 2, 1000)
        val count = if (n0 >= 2) (head[0].toInt() and 0xff) or ((head[1].toInt() and 0xff) shl 8) else 0
        val out = ArrayList<IntArray>()
        if (count in 1..64) {
            val buf = ByteArray(2 + 12 * count)
            val n = conn.controlTransfer(0xA1, 0x02, 0x0100, idx, buf, buf.size, 1000)
            var o = 2
            while (o + 12 <= n) {
                out += intArrayOf(le32(buf, o), le32(buf, o + 4), le32(buf, o + 8))
                o += 12
            }
        }
        clockRanges = out
        return out
    }

    fun supports(alt: UacAlt, rate: Int): Boolean {
        if (desc.uac2) {
            val r = ranges()
            if (r.isEmpty()) return true // device didn't say; try it
            return r.any { (lo, hi, res) -> rate in lo..hi && (res <= 0 || lo == hi || (rate - lo) % res == 0) }
        }
        return alt.rates.contains(rate) || (alt.rateRange?.contains(rate) == true)
    }

    fun supportedRates(): List<Int> {
        val common = listOf(44100, 48000, 88200, 96000, 176400, 192000, 352800, 384000, 705600, 768000)
        return common.filter { r -> desc.alts.any { supports(it, r) } }
    }

    private fun packetsPerSec(alt: UacAlt) =
        if (highSpeed) 8000 shr (alt.interval - 1).coerceIn(0, 3) else 1000 shr (alt.interval - 1).coerceIn(0, 3)

    /** Picks the alt setting that carries [f] untouched, or returns why none can. */
    fun choose(f: PcmFormat): Pair<UacAlt?, String?> {
        val chOk = desc.alts.filter { it.channels == f.channels || (f.channels == 1 && it.channels == 2) }
        if (chOk.isEmpty()) return null to "DAC has no ${f.channels}-channel mode"
        val deep = chOk.filter { it.bits >= f.bitDepth && it.subslot * 8 >= f.bitDepth }
        if (deep.isEmpty()) return null to "DAC can't take ${f.bitDepth}-bit audio"
        val atRate = deep.filter { supports(it, f.sampleRate) }
        if (atRate.isEmpty()) {
            val rates = supportedRates().joinToString { "%.1f".format(it / 1000f).removeSuffix(".0") }
            return null to "DAC can't play ${f.label} (it takes $rates kHz)"
        }
        val fits = atRate.filter {
            val fpp = f.sampleRate.toDouble() / packetsPerSec(it)
            (kotlin.math.ceil(fpp) + 1) * it.subslot * it.channels <= it.maxPacket
        }
        val best = fits.minWithOrNull(compareBy<UacAlt>({ it.subslot }, { it.bits }, { it.channels })) ?: return null to "DAC packets too small for ${f.label}"
        return best to null
    }

    /** Sets up the DAC for [f] and starts the stream (paused, sending silence). */
    fun start(f: PcmFormat, alt: UacAlt): Open {
        stopStream()
        val prev = current
        if (prev != null && prev.alt.iface != alt.iface) UsbNative.setAlt(fd, prev.alt.iface, 0)
        UsbNative.setAlt(fd, alt.iface, 0)
        if (desc.uac2 && clockId >= 0) {
            val b = ByteArray(4); put32(b, 0, f.sampleRate)
            val r = conn.controlTransfer(0x21, 0x01, 0x0100, (clockId shl 8) or desc.acIface, b, 4, 1000)
            if (r < 0) Log.w(TAG, "set clock rate failed")
        }
        val sa = UsbNative.setAlt(fd, alt.iface, alt.alt)
        if (sa != 0) error("DAC refused the stream format ($sa)")
        if (!desc.uac2) {
            val b = byteArrayOf(f.sampleRate.toByte(), (f.sampleRate shr 8).toByte(), (f.sampleRate shr 16).toByte())
            conn.controlTransfer(0x22, 0x01, 0x0100, alt.ep, b, 3, 1000)
        }
        if (desc.uac2 && clockId >= 0) {
            val cur = getCur(0x0100, (clockId shl 8) or desc.acIface, 4)
            if (cur != null && le32(cur, 0) != f.sampleRate) Log.w(TAG, "clock reports ${le32(cur, 0)} instead of ${f.sampleRate}")
        }
        val pps = packetsPerSec(alt)
        val frameBytes = alt.subslot * alt.channels
        val ring = maxOf(f.sampleRate * frameBytes * 2 / 5, frameBytes * 4096)
        val h = UsbNative.start(
            fd, alt.ep, alt.maxPacket, pps, f.sampleRate, frameBytes,
            if (alt.sync == 1) alt.fbEp else 0, alt.fbMaxPacket, ring,
        )
        if (h == 0L) error("Couldn't start the USB stream")
        handle = h
        return Open(alt, f.sampleRate, frameBytes, alt.channels, pps).also { current = it }
    }

    fun stopStream() {
        if (handle != 0L) {
            UsbNative.stop(handle)
            handle = 0
        }
    }

    // ---- hardware volume ----

    private var volUnit = -1
    private var volChannels = emptyList<Int>()
    private var volMin = 0; private var volMax = 0; private var volRes = 1
    val hasHardwareVolume: Boolean

    init {
        hasHardwareVolume = runCatching { findVolume() }.getOrDefault(false)
    }

    private fun findVolume(): Boolean {
        val term = desc.alts.firstOrNull()?.terminal ?: return false
        // Feature units fed (directly or not) by our streaming terminal.
        fun sources(e: ByteArray): List<Int> {
            val sub = e[2].toInt() and 0xff
            return when (sub) {
                0x03 -> listOf(e[if (desc.uac2) 7 else 7].toInt() and 0xff) // output terminal
                0x06 -> listOf(e[4].toInt() and 0xff) // feature unit
                0x04, 0x05 -> { // mixer / selector
                    val n = e[4].toInt() and 0xff
                    List(n) { k -> e.getOrNull(5 + k)?.toInt()?.and(0xff) ?: 0 }
                }
                else -> emptyList()
            }
        }
        fun reaches(id: Int, depth: Int = 0): Boolean {
            if (id == term) return true
            if (depth > 10) return false
            val e = desc.entities[id] ?: return false
            return sources(e).any { reaches(it, depth + 1) }
        }
        val fus = desc.entities.filter { (it.value[2].toInt() and 0xff) == 0x06 && reaches(it.key) }
        for ((id, e) in fus) {
            val chans = ArrayList<Int>()
            if (desc.uac2) {
                val n = (e.size - 6) / 4
                for (ch in 0 until n) {
                    val o = 5 + ch * 4
                    if (o + 4 > e.size) break
                    val ctl = le32(e, o)
                    if ((ctl shr 2) and 3 == 3) chans += ch
                }
            } else {
                val cs = e[5].toInt() and 0xff
                if (cs == 0) continue
                val n = (e.size - 7) / cs
                for (ch in 0 until n) {
                    val o = 6 + ch * cs
                    if (o >= e.size) break
                    if ((e[o].toInt() and 0x02) != 0) chans += ch
                }
            }
            if (chans.isEmpty()) continue
            val use = if (0 in chans) listOf(0) else chans.filter { it > 0 }
            val ch0 = use.first()
            val wIndex = (id shl 8) or desc.acIface
            val wValue = (0x02 shl 8) or ch0
            if (desc.uac2) {
                val buf = ByteArray(8)
                val n = conn.controlTransfer(0xA1, 0x02, wValue, wIndex, buf, 8, 1000)
                if (n < 8) continue
                volMin = le16s(buf, 2); volMax = le16s(buf, 4); volRes = le16s(buf, 6).coerceAtLeast(1)
            } else {
                volMin = getS16(0x82, wValue, wIndex) ?: continue
                volMax = getS16(0x83, wValue, wIndex) ?: continue
                volRes = (getS16(0x84, wValue, wIndex) ?: 1).coerceAtLeast(1)
            }
            if (volMax <= volMin) continue
            volUnit = id; volChannels = use
            Log.i(TAG, "hardware volume: unit $id ch $use ${volMin / 256f}..${volMax / 256f} dB")
            return true
        }
        return false
    }

    /**
     * [v] 0..1, perceptual, plus [extraDb] (the normalizer's gain; a boost can't go past the DAC's
     * maximum). Returns false if the DAC has no volume control.
     */
    @Volatile private var lastVol = Int.MIN_VALUE
    @Volatile private var volFailures = 0
    fun setVolume(v: Float, extraDb: Float = 0f): Boolean {
        if (volUnit < 0) return false
        val db256 = if (v <= 0.001f) volMin else {
            val db = volMax / 256f + 40f * log10(v.coerceIn(0f, 1f)) + extraDb
            ((db * 256f).roundToInt()).coerceIn(volMin, volMax)
        }
        val stepped = volMin + ((db256 - volMin) / volRes) * volRes
        if (stepped == lastVol || volFailures >= 3) return true
        val b = byteArrayOf(stepped.toByte(), (stepped shr 8).toByte())
        var ok = true
        for (ch in volChannels) {
            if (conn.controlTransfer(0x21, 0x01, (0x02 shl 8) or ch, (volUnit shl 8) or desc.acIface, b, 2, 200) < 0) ok = false
        }
        // A DAC that keeps refusing gets left alone rather than hammered.
        if (ok) { lastVol = stepped; volFailures = 0 } else volFailures++
        return true
    }

    private fun getS16(req: Int, wValue: Int, wIndex: Int): Int? {
        val b = ByteArray(2)
        return if (conn.controlTransfer(0xA1, req, wValue, wIndex, b, 2, 1000) == 2) le16s(b, 0) else null
    }

    private fun getCur(wValue: Int, wIndex: Int, len: Int): ByteArray? {
        val b = ByteArray(len)
        return if (conn.controlTransfer(0xA1, 0x01, wValue, wIndex, b, len, 1000) == len) b else null
    }

    /** Stops streaming and gives the DAC back to Android. */
    fun close() {
        stopStream()
        current?.let { UsbNative.setAlt(fd, it.alt.iface, 0) }
        current = null
        for (ifc in desc.audioIfaces) UsbNative.release(fd, ifc)
        runCatching { conn.close() }
    }

    companion object {
        private const val TAG = "EncoreUsb"
        fun le32(b: ByteArray, o: Int) =
            (b[o].toInt() and 0xff) or ((b[o + 1].toInt() and 0xff) shl 8) or ((b[o + 2].toInt() and 0xff) shl 16) or ((b[o + 3].toInt() and 0xff) shl 24)
        fun le16s(b: ByteArray, o: Int) = ((b[o].toInt() and 0xff) or ((b[o + 1].toInt() and 0xff) shl 8)).toShort().toInt()
        fun put32(b: ByteArray, o: Int, v: Int) { for (k in 0..3) b[o + k] = (v shr (8 * k)).toByte() }
    }
}

/**
 * Finds USB DACs, asks for permission, and keeps the one Encore is driving open across tracks.
 */
class UsbDirect(private val ctx: Context) {
    private val um = ctx.getSystemService(UsbManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    @Volatile var dac: UsbDac? = null; private set

    /** Called on the main thread when permission is granted or a DAC Encore was driving is unplugged. */
    var onGranted: () -> Unit = {}
    var onDetached: () -> Unit = {}

    /** While true, Android's own audio-device add/remove events are side effects of our claim/release. */
    @Volatile var busyUntil = 0L; private set

    private val action = ctx.packageName + ".USB_PERMISSION"
    private var asked = mutableSetOf<String>()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                action -> if (i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) onGranted()
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    val d: UsbDevice? = if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                    else @Suppress("DEPRECATION") i.getParcelableExtra(UsbManager.EXTRA_DEVICE)
                    val cur = dac
                    if (cur != null && d != null && d.deviceName == cur.device.deviceName) {
                        // The engine thread stops the stream and frees it (never here, mid-write).
                        asked.clear()
                        onDetached()
                    }
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> asked.clear()
            }
        }
    }

    init {
        val f = IntentFilter().apply {
            addAction(action)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
        }
        if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(receiver, f, Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("UnspecifiedRegisterReceiverFlag") ctx.registerReceiver(receiver, f)
    }

    private fun isAudioOut(d: UsbDevice): Boolean {
        for (k in 0 until d.interfaceCount) {
            val ifc = d.getInterface(k)
            if (ifc.interfaceClass == UsbConstants.USB_CLASS_AUDIO && ifc.interfaceSubclass == 2) {
                for (e in 0 until ifc.endpointCount) {
                    val ep = ifc.getEndpoint(e)
                    if (ep.type == UsbConstants.USB_ENDPOINT_XFER_ISOC && ep.direction == UsbConstants.USB_DIR_OUT) return true
                }
            }
        }
        return false
    }

    fun findDevice(): UsbDevice? = um.deviceList.values.firstOrNull(::isAudioOut)

    fun hasPermission(d: UsbDevice) = um.hasPermission(d)

    /** Shows Android's "Allow Encore to access…" dialog, once per plug-in unless [force]. */
    fun requestPermission(d: UsbDevice, force: Boolean = false) {
        if (!force && !asked.add(d.deviceName)) return
        val pi = PendingIntent.getBroadcast(
            ctx, 7, Intent(action).setPackage(ctx.packageName),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        main.post { runCatching { um.requestPermission(d, pi) } }
    }

    /** Opens (or reuses) the DAC for direct streaming. Returns null with a reason if it can't. */
    fun acquire(): Pair<UsbDac?, String?> {
        if (!UsbNative.loaded) return null to "Encore's USB driver isn't available on this phone"
        val d = findDevice() ?: return null to "Connect a USB DAC"
        dac?.let { if (it.device.deviceName == d.deviceName) return it to null else release() }
        if (!um.hasPermission(d)) {
            requestPermission(d)
            return null to "Allow Encore to use the USB DAC (tap Allow on the popup)"
        }
        val conn = um.openDevice(d) ?: return null to "Couldn't open the USB DAC"
        val desc = UacDescriptor.parse(conn.rawDescriptors ?: ByteArray(0))
        if (desc == null) { conn.close(); return null to "This USB device isn't a DAC Encore can drive" }
        busyUntil = System.currentTimeMillis() + 4000
        val dac = runCatching { UsbDac(d, conn, desc) }.getOrElse { conn.close(); return null to "Couldn't take over the DAC: ${it.message}" }
        this.dac = dac
        return dac to null
    }

    /** Gives the DAC back to Android. */
    fun release() {
        val d = dac ?: return
        dac = null
        busyUntil = System.currentTimeMillis() + 4000
        runCatching { d.close() }
    }

    fun deviceName(): String? = findDevice()?.let { listOfNotNull(it.manufacturerName, it.productName).joinToString(" ").ifBlank { "USB DAC" } }
}

/** Perceptual volume curve shared by the hardware and software paths: 0..1 → linear gain. */
fun volumeGain(v: Float): Float = if (v <= 0.001f) 0f else v.coerceIn(0f, 1f).pow(2)
