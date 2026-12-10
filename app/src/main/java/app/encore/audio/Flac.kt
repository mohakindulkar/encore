package app.encore.audio

import java.io.EOFException
import java.io.IOException

/** Buffered big-endian bit reader over a [ByteSource]. */
class BitReader(private val src: ByteSource) {
    private val buf = ByteArray(64 * 1024)
    private var bufLen = 0
    private var bufPos = 0
    private var bufStart = 0L
    private var bitBuf = 0L
    private var bitCnt = 0

    fun seek(pos: Long) {
        bufStart = pos; bufLen = 0; bufPos = 0; bitCnt = 0; bitBuf = 0
    }

    /** Byte position of the next unread whole byte (only meaningful when byte aligned). */
    val position: Long get() = bufStart + bufPos - bitCnt / 8

    private fun refill() {
        bufStart += bufLen
        bufPos = 0
        bufLen = 0
        var n = src.readAt(bufStart, buf, 0, buf.size)
        if (n < 0) throw EOFException()
        // Fill a bit more if the source handed back a short chunk.
        while (n in 1 until 4096) {
            val k = src.readAt(bufStart + n, buf, n, buf.size - n)
            if (k <= 0) break
            n += k
        }
        bufLen = n
    }

    private fun nextByte(): Int {
        if (bufPos >= bufLen) {
            refill()
            if (bufLen <= 0) throw EOFException()
        }
        return buf[bufPos++].toInt() and 0xFF
    }

    fun readByte(): Int = readBits(8)

    /** Reads up to 32 bits as an unsigned value (returned in an Int; 32 bits may come back negative). */
    fun readBits(n: Int): Int {
        if (n == 0) return 0
        while (bitCnt < n) {
            bitBuf = (bitBuf shl 8) or nextByte().toLong()
            bitCnt += 8
        }
        bitCnt -= n
        return ((bitBuf ushr bitCnt) and ((1L shl n) - 1)).toInt()
    }

    fun readLong(n: Int): Long {
        return if (n <= 32) readBits(n).toLong() and 0xFFFFFFFFL
        else (readBits(n - 32).toLong() shl 32) or (readBits(32).toLong() and 0xFFFFFFFFL)
    }

    fun readSigned(n: Int): Int {
        if (n == 0) return 0
        val v = readBits(n)
        val s = 32 - n
        return (v shl s) shr s
    }

    fun readUnary(): Int {
        var count = 0
        while (true) {
            if (bitCnt == 0) { bitBuf = nextByte().toLong(); bitCnt = 8 }
            val rem = bitBuf and ((1L shl bitCnt) - 1)
            if (rem == 0L) { count += bitCnt; bitCnt = 0; continue }
            val lz = java.lang.Long.numberOfLeadingZeros(rem) - (64 - bitCnt)
            count += lz
            bitCnt -= lz + 1
            return count
        }
    }

    fun readRice(k: Int): Int {
        val q = readUnary()
        val v = (q shl k) or readBits(k)
        return (v ushr 1) xor -(v and 1)
    }

    fun align() { bitCnt -= bitCnt % 8 }

    fun skipBytes(n: Long) {
        align()
        seek(position + n)
    }

    fun readBytes(n: Int): ByteArray = ByteArray(n) { readByte().toByte() }
}

class FlacPicture(val type: Int, val mime: String, val data: ByteArray)

class FlacInfo(
    val minBlock: Int,
    val maxBlock: Int,
    val sampleRate: Int,
    val channels: Int,
    val bitsPerSample: Int,
    val totalSamples: Long,
    val firstFrame: Long,
    val seekTable: LongArray, // pairs: sample, byte offset (relative to first frame)
    val tags: Map<String, List<String>>,
    val picture: FlacPicture?,
)

object FlacMeta {
    /** Skips an ID3v2 tag if the file starts with one. Returns the offset of "fLaC". */
    private fun id3Skip(r: BitReader): Long {
        r.seek(0)
        val a = r.readBits(24)
        if (a == 0x494433) { // "ID3"
            r.readBits(16) // version
            val flags = r.readByte()
            var sz = 0
            repeat(4) { sz = (sz shl 7) or (r.readByte() and 0x7F) }
            val footer = if (flags and 0x10 != 0) 10 else 0
            return 10L + sz + footer
        }
        return 0
    }

    fun parse(src: ByteSource, wantPicture: Boolean = true, wantSeekTable: Boolean = true): FlacInfo {
        val r = BitReader(src)
        val start = id3Skip(r)
        r.seek(start)
        if (r.readBits(32) != 0x664C6143) throw IOException("Not a FLAC file")
        var minBlock = 0; var maxBlock = 0; var rate = 0; var ch = 0; var bps = 0; var total = 0L
        var seek = LongArray(0)
        val tags = LinkedHashMap<String, MutableList<String>>()
        var pic: FlacPicture? = null
        var last = false
        while (!last) {
            last = r.readBits(1) == 1
            val type = r.readBits(7)
            val len = r.readBits(24)
            val blockStart = r.position
            when (type) {
                0 -> {
                    minBlock = r.readBits(16); maxBlock = r.readBits(16)
                    r.readBits(24); r.readBits(24)
                    rate = r.readBits(20); ch = r.readBits(3) + 1; bps = r.readBits(5) + 1
                    total = r.readLong(36)
                }
                3 -> if (wantSeekTable) {
                    val n = len / 18
                    val list = ArrayList<Long>(n * 2)
                    repeat(n) {
                        val s = r.readLong(64); val o = r.readLong(64); r.readBits(16)
                        if (s != -1L) { list += s; list += o }
                    }
                    seek = list.toLongArray()
                }
                4 -> {
                    val raw = r.readBytes(len)
                    parseVorbis(raw, tags)
                }
                6 -> if (wantPicture && pic?.type != 3) {
                    val ptype = r.readBits(32)
                    val mimeLen = r.readBits(32)
                    val mime = String(r.readBytes(mimeLen))
                    val descLen = r.readBits(32)
                    r.skipBytes(descLen.toLong())
                    repeat(4) { r.readBits(32) }
                    val dataLen = r.readBits(32)
                    if (dataLen in 1..(16 shl 20)) {
                        val data = r.readBytes(dataLen)
                        if (pic == null || ptype == 3) pic = FlacPicture(ptype, mime, data)
                    }
                }
            }
            r.align()
            r.seek(blockStart + len)
        }
        if (rate == 0) throw IOException("FLAC without STREAMINFO")
        return FlacInfo(minBlock, maxBlock, rate, ch, bps, total, r.position, seek, tags, pic)
    }

    private fun parseVorbis(raw: ByteArray, out: MutableMap<String, MutableList<String>>) {
        var p = 0
        fun le32(): Int {
            val v = (raw[p].toInt() and 0xFF) or ((raw[p + 1].toInt() and 0xFF) shl 8) or
                ((raw[p + 2].toInt() and 0xFF) shl 16) or ((raw[p + 3].toInt() and 0xFF) shl 24)
            p += 4
            return v
        }
        runCatching {
            val vendor = le32(); p += vendor
            val n = le32()
            repeat(n) {
                val l = le32()
                val s = String(raw, p, l, Charsets.UTF_8); p += l
                val eq = s.indexOf('=')
                if (eq > 0) out.getOrPut(s.substring(0, eq).uppercase()) { ArrayList() } += s.substring(eq + 1)
            }
        }
    }
}

/** Pure Kotlin FLAC decoder: integer samples, exactly as encoded. */
class FlacDecoder(private val src: ByteSource) : Decoder {
    val info = FlacMeta.parse(src, wantPicture = false)
    private val r = BitReader(src).apply { seek(info.firstFrame) }

    override val format = PcmFormat(info.sampleRate, info.channels, info.bitsPerSample)
    override val totalFrames: Long = if (info.totalSamples > 0) info.totalSamples else -1

    private val maxBlock = maxOf(info.maxBlock, 16)
    private val ch = Array(8) { IntArray(maxBlock) }
    private val out = PcmChunk(IntArray(maxBlock * info.channels), 0, 0)
    private var skip = 0 // samples to drop from the next frame (after a seek)
    private var pendingStart = -1L
    private var nextSample = 0L

    init {
        if (info.bitsPerSample > 32) throw IOException("Unsupported FLAC bit depth")
    }

    override fun read(): PcmChunk? {
        while (true) {
            if (totalFrames > 0 && nextSample >= totalFrames) return null
            val hdr = try { readFrameHeader() } catch (e: EOFException) { return null } ?: return null
            decodeFrame(hdr)
            var start = hdr.sample
            var from = 0
            if (skip > 0) {
                from = minOf(skip, hdr.blockSize)
                skip = 0
                start += from
            }
            val n = hdr.blockSize - from
            if (n <= 0) continue
            val chs = info.channels
            if (out.data.size < n * chs) out.data = IntArray(n * chs)
            val d = out.data
            var k = 0
            for (i in from until hdr.blockSize) {
                for (c in 0 until chs) d[k++] = ch[c][i]
            }
            out.frames = n
            out.startFrame = start
            nextSample = hdr.sample + hdr.blockSize
            return out
        }
    }

    private class Header(val blockSize: Int, val sample: Long, val chAssign: Int, val bps: Int)

    private fun readFrameHeader(): Header? {
        r.align()
        // Find sync (normally right here).
        var sync = r.readBits(15)
        var guard = 0
        while (sync != 0x7FFC) {
            sync = ((sync shl 1) or r.readBits(1)) and 0x7FFF
            if (++guard > 1 shl 22) return null
        }
        val variable = r.readBits(1) == 1
        val bsCode = r.readBits(4)
        val srCode = r.readBits(4)
        val chAssign = r.readBits(4)
        val ssCode = r.readBits(3)
        r.readBits(1)
        val num = readUtf8Number()
        val blockSize = when (bsCode) {
            1 -> 192
            in 2..5 -> 576 shl (bsCode - 2)
            6 -> r.readBits(8) + 1
            7 -> r.readBits(16) + 1
            in 8..15 -> 256 shl (bsCode - 8)
            else -> throw IOException("Bad block size")
        }
        when (srCode) {
            12 -> r.readBits(8)
            13, 14 -> r.readBits(16)
        }
        val bps = when (ssCode) {
            0 -> info.bitsPerSample
            1 -> 8; 2 -> 12; 4 -> 16; 5 -> 20; 6 -> 24; 7 -> 32
            else -> throw IOException("Bad sample size")
        }
        r.readBits(8) // CRC-8
        val sample = if (variable) num else num * info.maxBlock
        if (blockSize > maxBlock) throw IOException("Block larger than STREAMINFO says")
        return Header(blockSize, sample, chAssign, bps)
    }

    private fun readUtf8Number(): Long {
        val first = r.readByte()
        if (first and 0x80 == 0) return first.toLong()
        var n = 0
        var mask = 0x80
        while (first and mask != 0) { n++; mask = mask shr 1 }
        var v = (first and (mask - 1)).toLong()
        repeat(n - 1) { v = (v shl 6) or (r.readByte() and 0x3F).toLong() }
        return v
    }

    private fun decodeFrame(h: Header) {
        val nch = if (h.chAssign < 8) h.chAssign + 1 else 2
        for (c in 0 until nch) {
            val sideBit = when (h.chAssign) { 8 -> c == 1; 9 -> c == 0; 10 -> c == 1; else -> false }
            decodeSubframe(ch[c], h.blockSize, h.bps + if (sideBit) 1 else 0)
        }
        r.align()
        r.readBits(16) // CRC-16
        val a = ch[0]; val b = ch[1]
        when (h.chAssign) {
            8 -> for (i in 0 until h.blockSize) b[i] = a[i] - b[i]
            9 -> for (i in 0 until h.blockSize) a[i] += b[i]
            10 -> for (i in 0 until h.blockSize) {
                var mid = a[i] shl 1
                val side = b[i]
                mid = mid or (side and 1)
                a[i] = (mid + side) shr 1
                b[i] = (mid - side) shr 1
            }
        }
    }

    private fun decodeSubframe(s: IntArray, n: Int, bpsIn: Int) {
        r.readBits(1)
        val type = r.readBits(6)
        var wasted = 0
        if (r.readBits(1) == 1) wasted = r.readUnary() + 1
        val bps = bpsIn - wasted
        when {
            type == 0 -> { val v = r.readSigned(bps); java.util.Arrays.fill(s, 0, n, v) }
            type == 1 -> for (i in 0 until n) s[i] = r.readSigned(bps)
            type in 8..12 -> fixed(s, n, bps, type - 8)
            type >= 32 -> lpc(s, n, bps, type - 31)
            else -> throw IOException("Reserved subframe type $type")
        }
        if (wasted > 0) for (i in 0 until n) s[i] = s[i] shl wasted
    }

    private fun fixed(s: IntArray, n: Int, bps: Int, order: Int) {
        for (i in 0 until order) s[i] = r.readSigned(bps)
        residual(s, n, order)
        when (order) {
            1 -> for (i in 1 until n) s[i] += s[i - 1]
            2 -> for (i in 2 until n) s[i] += 2 * s[i - 1] - s[i - 2]
            3 -> for (i in 3 until n) s[i] += 3 * s[i - 1] - 3 * s[i - 2] + s[i - 3]
            4 -> for (i in 4 until n) s[i] += 4 * s[i - 1] - 6 * s[i - 2] + 4 * s[i - 3] - s[i - 4]
        }
    }

    private val coefs = IntArray(32)

    private fun lpc(s: IntArray, n: Int, bps: Int, order: Int) {
        for (i in 0 until order) s[i] = r.readSigned(bps)
        val precision = r.readBits(4) + 1
        if (precision == 16) throw IOException("Bad LPC precision")
        val shift = r.readSigned(5)
        for (i in 0 until order) coefs[i] = r.readSigned(precision)
        residual(s, n, order)
        val c = coefs
        if (bps <= 16 && precision + bps + ceilLog2(order) <= 32) {
            for (i in order until n) {
                var sum = 0
                var j = 0
                while (j < order) { sum += c[j] * s[i - 1 - j]; j++ }
                s[i] += sum shr shift
            }
        } else {
            for (i in order until n) {
                var sum = 0L
                var j = 0
                while (j < order) { sum += c[j].toLong() * s[i - 1 - j]; j++ }
                s[i] += (sum shr shift).toInt()
            }
        }
    }

    private fun ceilLog2(x: Int): Int = 32 - Integer.numberOfLeadingZeros(maxOf(x - 1, 0))

    /** Reads residuals into s[order until n] (they are then turned into samples in place). */
    private fun residual(s: IntArray, n: Int, order: Int) {
        val method = r.readBits(2)
        if (method > 1) throw IOException("Reserved residual coding")
        val paramBits = if (method == 0) 4 else 5
        val escape = if (method == 0) 15 else 31
        val po = r.readBits(4)
        val parts = 1 shl po
        var i = order
        for (p in 0 until parts) {
            val count = if (p == 0) (n shr po) - order else n shr po
            val k = r.readBits(paramBits)
            val end = i + count
            if (k == escape) {
                val bits = r.readBits(5)
                while (i < end) { s[i] = r.readSigned(bits); i++ }
            } else {
                while (i < end) { s[i] = r.readRice(k); i++ }
            }
        }
    }

    override fun seek(frame: Long) {
        val target = frame.coerceIn(0, maxOf(0, (totalFrames.takeIf { it > 0 } ?: Long.MAX_VALUE) - 1))
        // Best seek point at or before the target.
        var bestSample = 0L
        var bestOffset = 0L
        val t = info.seekTable
        var i = 0
        while (i + 1 < t.size) {
            if (t[i] <= target && t[i] >= bestSample) { bestSample = t[i]; bestOffset = t[i + 1] }
            i += 2
        }
        var pos = info.firstFrame + bestOffset
        var at = bestSample
        if (target - bestSample > info.sampleRate * 20L && src.size > 0 && totalFrames > 0) {
            // No useful seek table: bisect by byte position.
            var lo = pos
            var hi = src.size
            repeat(24) {
                if (hi - lo < 64 * 1024) return@repeat
                val mid = lo + (hi - lo) / 2
                val f = findFrame(mid) ?: run { hi = mid; return@repeat }
                if (f.second <= target) { lo = f.first; at = f.second } else hi = mid
            }
            pos = lo
        }
        r.seek(pos)
        // Decode forward until the frame holding the target.
        while (true) {
            val before = r.position
            val h = try { readFrameHeader() } catch (e: EOFException) { null } ?: break
            if (h.sample + h.blockSize > target) {
                r.seek(before)
                skip = (target - h.sample).toInt().coerceAtLeast(0)
                nextSample = h.sample
                return
            }
            decodeFrame(h)
        }
        skip = 0
    }

    /** Finds the next frame header at or after [from]; returns its byte offset and first sample. */
    private fun findFrame(from: Long): Pair<Long, Long>? {
        val win = ByteArray(64 * 1024)
        var base = from
        repeat(8) {
            val n = src.readAt(base, win, 0, win.size)
            if (n <= 16) return null
            for (i in 0 until n - 16) {
                if (win[i] == 0xFF.toByte() && (win[i + 1].toInt() and 0xFE) == 0xF8) {
                    val s = parseHeaderBytes(win, i, n) ?: continue
                    return (base + i) to s
                }
            }
            base += n - 16
        }
        return null
    }

    private fun parseHeaderBytes(b: ByteArray, at: Int, lim: Int): Long? {
        var p = at + 2
        val b2 = b[p++].toInt() and 0xFF
        val b3 = b[p++].toInt() and 0xFF
        val bs = b2 shr 4; val sr = b2 and 15
        val chA = b3 shr 4; val ss = (b3 shr 1) and 7
        if (bs == 0 || sr == 15 || chA > 10 || ss == 3 || b3 and 1 != 0) return null
        val variable = b[at + 1].toInt() and 1 == 1
        val first = b[p++].toInt() and 0xFF
        var num: Long
        if (first and 0x80 == 0) num = first.toLong() else {
            var n = 0; var mask = 0x80
            while (first and mask != 0) { n++; mask = mask shr 1 }
            if (n < 2 || n > 7) return null
            num = (first and (mask - 1)).toLong()
            repeat(n - 1) {
                val c = b[p++].toInt() and 0xFF
                if (c and 0xC0 != 0x80) return null
                num = (num shl 6) or (c and 0x3F).toLong()
            }
        }
        if (bs == 6) p += 1 else if (bs == 7) p += 2
        if (sr == 12) p += 1 else if (sr == 13 || sr == 14) p += 2
        if (p >= lim) return null
        var crc = 0
        for (i in at until p) crc = CRC8[(crc xor (b[i].toInt() and 0xFF)) and 0xFF]
        if (crc != (b[p].toInt() and 0xFF)) return null
        return if (variable) num else num * info.maxBlock
    }

    override fun close() = src.close()

    companion object {
        private val CRC8 = IntArray(256).also { t ->
            for (i in 0 until 256) {
                var c = i
                repeat(8) { c = if (c and 0x80 != 0) ((c shl 1) xor 0x07) and 0xFF else (c shl 1) and 0xFF }
                t[i] = c
            }
        }
    }
}
