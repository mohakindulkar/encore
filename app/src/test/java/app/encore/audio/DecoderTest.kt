package app.encore.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Bit-exactness check against reference decodes. Set ENCORE_TEST_DIR to a folder of X.flac + X.raw
 * pairs (X.raw = ffmpeg -f s32le -acodec pcm_s32le output).
 */
class DecoderTest {
    private val dir = System.getenv("ENCORE_TEST_DIR")?.let(::File)

    private fun ref(f: File): IntArray {
        val b = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer()
        return IntArray(b.remaining()).also { b.get(it) }
    }

    private fun check(name: String, d: Decoder, ref: IntArray) {
        val ch = d.format.channels
        val shift = 32 - d.format.bitDepth
        var pos = 0
        var mismatches = 0
        var firstBad = -1
        val t0 = System.nanoTime()
        while (true) {
            val c = d.read() ?: break
            assertEquals("$name chunk start", pos.toLong() / ch, c.startFrame)
            for (i in 0 until c.frames * ch) {
                val r = ref[pos + i] shr shift
                if (r != c.data[i]) { mismatches++; if (firstBad < 0) firstBad = pos + i }
            }
            pos += c.frames * ch
        }
        val secs = (System.nanoTime() - t0) / 1e9
        val audioSecs = ref.size.toDouble() / ch / d.format.sampleRate
        println("%-16s %s ch=%d frames=%d mismatches=%d speed=%.0fx realtime".format(name, d.format.label, ch, pos / ch, mismatches, audioSecs / secs))
        assertEquals("$name first mismatch at $firstBad", 0, mismatches)
        assertEquals("$name sample count", ref.size, pos)
    }

    @Test fun flacIsBitExact() {
        assumeTrue(dir != null)
        val files = dir!!.listFiles { f -> f.name.endsWith(".flac") }!!.sortedBy { it.name }
        assumeTrue(files.isNotEmpty())
        for (f in files) {
            val ref = ref(File(f.path.removeSuffix(".flac") + ".raw"))
            FlacDecoder(FileSource(f)).use { check(f.name, it, ref) }
        }
    }

    @Test fun flacSeeksExactly() {
        assumeTrue(dir != null)
        val rnd = java.util.Random(42)
        for (f in dir!!.listFiles { x -> x.name.endsWith(".flac") }!!.sortedBy { it.name }) {
            val ref = ref(File(f.path.removeSuffix(".flac") + ".raw"))
            FlacDecoder(FileSource(f)).use { d ->
                val ch = d.format.channels
                val shift = 32 - d.format.bitDepth
                val total = ref.size / ch
                repeat(12) {
                    val target = rnd.nextInt(total - 10).toLong()
                    d.seek(target)
                    val c = d.read()!!
                    assertEquals("${f.name} seek start", target, c.startFrame)
                    for (i in 0 until minOf(c.frames * ch, 4096)) {
                        assertEquals("${f.name} seek $target sample $i", ref[(target * ch).toInt() + i] shr shift, c.data[i])
                    }
                }
                // Seeking back to 0 and to the very end.
                d.seek(0); assertEquals(0L, d.read()!!.startFrame)
                d.seek(total - 1L); val last = d.read()!!; assertEquals(total - 1L, last.startFrame)
            }
            println("seek ok: ${f.name}")
        }
    }

    @Test fun flacTagsAndCover() {
        assumeTrue(dir != null)
        val f = File(dir, "k_tagged.flac")
        assumeTrue(f.exists())
        val info = FlacMeta.parse(FileSource(f))
        assertEquals("Test Title", info.tags["TITLE"]?.first())
        assertEquals("Test Artist", info.tags["ARTIST"]?.first())
        assertEquals("7", info.tags["TRACKNUMBER"]?.first())
        assertNotNull(info.picture)
        println("cover: ${info.picture!!.mime} ${info.picture!!.data.size} bytes, type ${info.picture!!.type}")
    }

    @Test fun wavIsBitExact() {
        assumeTrue(dir != null)
        val f = File(dir, "l24.wav")
        assumeTrue(f.exists())
        WavDecoder(FileSource(f)).use { check("l24.wav", it, ref(File(dir, "l24.wavraw"))) }
    }
}
