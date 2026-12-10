package app.encore.audio

import app.encore.drive.Drive
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.util.BitSet
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Random-access bytes of one audio file, wherever they live. Reads may block (network). */
interface ByteSource : Closeable {
    val size: Long
    /** Reads up to [len] bytes at [pos]. Returns -1 at end of file. */
    fun readAt(pos: Long, b: ByteArray, off: Int, len: Int): Int
    /** 0..1, how much of the file is on this device. */
    val downloaded: Float get() = 1f
    /** Makes a blocked [readAt] give up (seek / skip). */
    fun abort() {}
}

class FileSource(file: File) : ByteSource {
    private val raf = RandomAccessFile(file, "r")
    override val size: Long = raf.length()
    override fun readAt(pos: Long, b: ByteArray, off: Int, len: Int): Int {
        if (pos >= size) return -1
        synchronized(raf) {
            raf.seek(pos)
            return raf.read(b, off, minOf(len.toLong(), size - pos).toInt())
        }
    }
    override fun close() = raf.close()
}

/**
 * Light source for reading tags: fetches 128 KB blocks with HTTP range requests on demand and keeps
 * them in memory. The first request is larger so most headers come in one round trip.
 */
class RangeSource(private val drive: Drive, private val id: String, override val size: Long) : ByteSource {
    private val block = 128 * 1024
    private val blocks = HashMap<Long, ByteArray>()
    override fun readAt(pos: Long, b: ByteArray, off: Int, len: Int): Int {
        if (pos >= size) return -1
        val idx = pos / block
        val data = blocks.getOrPut(idx) {
            val start = idx * block
            // Prefetch 2 blocks at the head of the file (STREAMINFO, tags and usually the cover).
            val count = if (idx == 0L) 2 else 1
            val end = minOf(size, start + block.toLong() * count) - 1
            val bytes = drive.bytes(id, start, end)
            if (count > 1 && bytes.size > block) {
                blocks[idx + 1] = bytes.copyOfRange(block, bytes.size)
                bytes.copyOfRange(0, block)
            } else bytes
        }
        val inBlock = (pos - idx * block).toInt()
        if (inBlock >= data.size) return -1
        val n = minOf(len, data.size - inBlock)
        System.arraycopy(data, inBlock, b, off, n)
        return n
    }
    override fun close() = blocks.clear()
}

/**
 * Streams a Drive file into a cache file with one long-running HTTP range request, while the decoder
 * reads behind it. A seek past what has arrived restarts the download at that point. Once every
 * byte is on disk, the file is complete and is kept in the stream cache (and reused next time).
 */
class DriveStreamSource(
    private val drive: Drive,
    private val id: String,
    override val size: Long,
    private val partFile: File,
    private val onComplete: (File) -> Unit,
) : ByteSource {

    private val blockSize = 64 * 1024
    private val blockCount = ((size + blockSize - 1) / blockSize).toInt()
    private val have = BitSet(blockCount)
    private var haveCount = 0
    private val raf = RandomAccessFile(partFile, "rw").apply { setLength(size) }
    private val lock = ReentrantLock()
    private val cond = lock.newCondition()

    @Volatile private var closed = false
    @Volatile private var aborted = false
    @Volatile private var wantBlock = 0
    @Volatile private var restart = false
    @Volatile private var dlBlock = 0
    @Volatile var error: IOException? = null; private set
    @Volatile var complete = false; private set

    private val thread = Thread(::downloadLoop, "dl-$id").apply { isDaemon = true; start() }

    override val downloaded: Float get() = if (blockCount == 0) 1f else haveCount.toFloat() / blockCount

    override fun readAt(pos: Long, b: ByteArray, off: Int, len: Int): Int {
        if (pos >= size) return -1
        val blk = (pos / blockSize).toInt()
        lock.withLock {
            aborted = false
            while (!have[blk]) {
                if (closed) throw IOException("closed")
                if (aborted) { aborted = false; throw InterruptedIOException("aborted") }
                error?.let { if (!thread.isAlive) throw it }
                // Ask the downloader to jump here if it is far behind or past us.
                if (blk < dlBlock || blk > dlBlock + 48) {
                    if (wantBlock != blk) { wantBlock = blk; restart = true }
                }
                cond.await(200, java.util.concurrent.TimeUnit.MILLISECONDS)
            }
        }
        val blockEnd = minOf(size, (blk + 1L) * blockSize)
        val n = minOf(len.toLong(), blockEnd - pos).toInt()
        synchronized(raf) {
            raf.seek(pos)
            raf.readFully(b, off, n)
        }
        return n
    }

    override fun abort() {
        lock.withLock { aborted = true; cond.signalAll() }
    }

    private fun nextMissing(from: Int): Int {
        val a = have.nextClearBit(from)
        if (a < blockCount) return a
        val c = have.nextClearBit(0)
        return if (c < blockCount) c else -1
    }

    private fun downloadLoop() {
        val buf = ByteArray(blockSize)
        var failures = 0
        while (!closed) {
            val start = lock.withLock { restart = false; nextMissing(wantBlock) }
            if (start < 0) break
            try {
                drive.open(id, start.toLong() * blockSize).use { input ->
                    var blk = start
                    while (!closed && !restart && blk < blockCount) {
                        dlBlock = blk
                        val want = (minOf(size, (blk + 1L) * blockSize) - blk.toLong() * blockSize).toInt()
                        var got = 0
                        while (got < want) {
                            val k = input.read(buf, got, want - got)
                            if (k < 0) throw IOException("Unexpected end of stream")
                            got += k
                        }
                        if (!have[blk]) {
                            synchronized(raf) { raf.seek(blk.toLong() * blockSize); raf.write(buf, 0, want) }
                            lock.withLock { have.set(blk); haveCount++; cond.signalAll() }
                        }
                        failures = 0
                        blk++
                        // Already have the next blocks (we seeked back earlier)? Jump to the next hole.
                        if (blk < blockCount && have[blk]) {
                            lock.withLock { wantBlock = blk; restart = true }
                        }
                    }
                }
            } catch (e: IOException) {
                if (closed) break
                failures++
                error = e
                if (failures > 30) break
                Thread.sleep(minOf(5_000L, 300L * failures))
                lock.withLock { cond.signalAll() }
            }
            if (haveCount == blockCount) break
        }
        if (!closed && haveCount == blockCount) {
            complete = true
            error = null
            runCatching { raf.fd.sync() }
            onComplete(partFile)
        }
        lock.withLock { cond.signalAll() }
    }

    override fun close() {
        closed = true
        abort()
        runCatching { raf.close() }
        if (!complete) partFile.delete()
    }
}
