package app.encore.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.math.PI
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
class TempoLoudnessTest {
    private fun sine(freq: Double, rate: Int, secs: Double, amp: Double, bits: Int, ch: Int = 2): IntArray {
        val n = (rate * secs).toInt()
        val full = (1L shl (bits - 1)) * amp
        return IntArray(n * ch) { (sin(2 * PI * freq * (it / ch) / rate) * full).toInt() }
    }

    /** Runs [src] through Tempo in decoder-sized chunks; returns output frames and zero crossings/s. */
    private fun run(speed: Float, pitch: Float): Pair<Int, Double> {
        val f = PcmFormat(48000, 2, 24)
        val src = sine(440.0, 48000, 4.0, 0.5, 24)
        val t = Tempo().apply { set(speed, pitch); reset() }
        val out = ArrayList<Int>()
        var i = 0
        while (i < src.size / 2) {
            val n = minOf(4096, src.size / 2 - i)
            val c = PcmChunk(src.copyOfRange(i * 2, (i + n) * 2), n, i.toLong())
            val o = t.process(c, f)
            for (k in 0 until o.frames) out += o.data[k * 2]
            i += n
        }
        val d = t.drain(f)
        for (k in 0 until d.frames) out += d.data[k * 2]
        var zc = 0
        for (k in 1 until out.size) if (out[k - 1] < 0 && out[k] >= 0) zc++
        return out.size to zc / (out.size / 48000.0)
    }

    @Test fun speedChangesLengthNotPitch() {
        val (frames, hz) = run(2f, 1f)
        assertEquals(96000.0, frames.toDouble(), 2400.0)
        assertEquals(440.0, hz, 15.0)
    }

    @Test fun transposeChangesPitchNotLength() {
        val (frames, hz) = run(1f, 2f.pow(7 / 12f))
        assertEquals(192000.0, frames.toDouble(), 2400.0)
        assertEquals(440.0 * 2f.pow(7 / 12f), hz, 20.0)
    }

    private fun Float.pow(e: Float) = Math.pow(toDouble(), e.toDouble()).toFloat()

    @Test fun loudnessMatchesBs1770Reference() {
        // EBU Tech 3341: a 1 kHz stereo sine at -18 dBFS reads -18 LUFS (±0.1).
        val amp = Math.pow(10.0, -18.0 / 20)
        val m = LoudnessMeter(48000, 2)
        val s = sine(1000.0, 48000, 10.0, amp, 24)
        m.push(s, s.size / 2, 24)
        assertEquals(-18.0, m.integrated(), 0.1)
        // Same at 44.1 kHz: the K-weighting is designed per rate.
        val m2 = LoudnessMeter(44100, 2)
        val s2 = sine(1000.0, 44100, 10.0, amp, 16)
        m2.push(s2, s2.size / 2, 16)
        assertEquals(-18.0, m2.integrated(), 0.1)
    }

    @Test fun normalizerGainRespectsPeaks() {
        assertEquals(-5f, Normalizer.gainDb(Loudness(-9f, 1f)), 0.01f)
        // A quiet track with high peaks only gets boosted until peaks reach -1 dBFS.
        val g = Normalizer.gainDb(Loudness(-24f, 0.5f))
        assertTrue(g < 10f && g > 4.9f && g < 5.1f)
        assertEquals(-20f, Normalizer.fromReplayGain(2f, 0f).lufs, 0.01f)
    }
}
