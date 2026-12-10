package app.encore.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

@RunWith(RobolectricTestRunner::class)
class EqualizerTest {
    private fun tone(freq: Double, rate: Int, n: Int, amp: Double, bits: Int): IntArray {
        val full = (1L shl (bits - 1)) * amp
        return IntArray(n) { (sin(2 * PI * freq * it / rate) * full).toInt() }
    }
    private fun rms(a: IntArray, from: Int) = sqrt(a.drop(from).sumOf { it.toDouble() * it } / (a.size - from))

    @Test fun flatOrOffIsBitExact() {
        val src = tone(1000.0, 48000, 4800, 0.9, 24)
        for (cfg in listOf(EqConfig(true, BuiltInPresets[0].bands), EqConfig(false, BuiltInPresets[1].bands))) {
            val eq = Equalizer().apply { config = cfg }
            val c = PcmChunk(src.copyOf(), src.size, 0)
            eq.process(c, PcmFormat(48000, 1, 24))
            assertArrayEquals(src, c.data)
        }
    }

    @Test fun peakBoostMatchesDesignAndNeverClips() {
        val band = EqBand(EqType.Peak, 1000f, 6f, 1f)
        val cfg = EqConfig(true, listOf(band))
        assertEquals(-6f, cfg.preamp, 0.05f)
        val eq = Equalizer().apply { config = cfg }
        val src = tone(1000.0, 48000, 48000, 0.99, 24)
        val c = PcmChunk(src.copyOf(), src.size, 0)
        eq.process(c, PcmFormat(48000, 1, 24))
        // +6 dB boost with -6 dB auto headroom: same level at the centre, no clipping.
        val db = 20 * log10(rms(c.data, 4800) / rms(src, 4800))
        assertEquals(0.0, db, 0.1)
        val max = (1 shl 23) - 1
        assertTrue(c.data.none { it >= max || it <= -max - 1 })
        // Far from the band: cut by the headroom.
        val lo = tone(60.0, 48000, 48000, 0.5, 24)
        val c2 = PcmChunk(lo.copyOf(), lo.size, 0)
        Equalizer().apply { config = cfg }.process(c2, PcmFormat(48000, 1, 24))
        assertEquals(-6.0, 20 * log10(rms(c2.data, 4800) / rms(lo, 4800)), 0.3)
    }

    @Test fun presetsRoundTripThroughJson() {
        BuiltInPresets.forEach { p ->
            val back = EqPreset.fromJson(p.toJson())
            assertEquals(p.name, back.name)
            assertEquals(p.bands, back.bands)
        }
    }
}
