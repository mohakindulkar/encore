package app.encore.audio

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

enum class EqType(val label: String) { LowShelf("Low shelf"), Peak("Peak"), HighShelf("High shelf") }

data class EqBand(val type: EqType, val freq: Float, val gain: Float, val q: Float) {
    fun toJson(): JSONObject = JSONObject().put("t", type.name).put("f", freq.toDouble()).put("g", gain.toDouble()).put("q", q.toDouble())

    companion object {
        fun fromJson(o: JSONObject) = EqBand(
            runCatching { EqType.valueOf(o.getString("t")) }.getOrDefault(EqType.Peak),
            o.getDouble("f").toFloat().coerceIn(MIN_F, MAX_F),
            o.getDouble("g").toFloat().coerceIn(-MAX_GAIN, MAX_GAIN),
            o.getDouble("q").toFloat().coerceIn(MIN_Q, MAX_Q),
        )
        const val MIN_F = 20f
        const val MAX_F = 20000f
        const val MAX_GAIN = 15f
        const val MIN_Q = 0.25f
        const val MAX_Q = 10f
    }
}

data class EqPreset(val name: String, val bands: List<EqBand>, val builtIn: Boolean = false) {
    fun toJson(): JSONObject = JSONObject().put("name", name).put("bands", bandsToJson(bands))
    companion object {
        fun fromJson(o: JSONObject) = EqPreset(o.getString("name"), bandsFromJson(o.getJSONArray("bands")))
    }
}

fun bandsToJson(b: List<EqBand>) = JSONArray().apply { b.forEach { put(it.toJson()) } }
fun bandsFromJson(a: JSONArray) = List(a.length()) { EqBand.fromJson(a.getJSONObject(it)) }

/** The ten-band layout presets start from: shelves at the ends, peaks between. */
private fun ten(vararg g: Float): List<EqBand> {
    val f = floatArrayOf(32f, 64f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f)
    return List(10) { i ->
        EqBand(
            when (i) { 0 -> EqType.LowShelf; 9 -> EqType.HighShelf; else -> EqType.Peak },
            f[i], g[i], if (i == 0 || i == 9) 0.71f else 1.1f,
        )
    }
}

val BuiltInPresets = listOf(
    EqPreset("Flat", ten(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f), true),
    EqPreset("Bass Boost", ten(6f, 5f, 3.5f, 1.5f, 0f, 0f, 0f, 0f, 0f, 0f), true),
    EqPreset("Sub Rumble", listOf(EqBand(EqType.LowShelf, 45f, 8f, 0.7f), EqBand(EqType.Peak, 250f, -1.5f, 1f), EqBand(EqType.HighShelf, 9000f, 1f, 0.7f)), true),
    EqPreset("V-Shape", ten(5f, 4f, 2f, 0f, -2f, -2.5f, -1f, 1.5f, 4f, 5f), true),
    EqPreset("Harman-ish", listOf(
        EqBand(EqType.LowShelf, 105f, 5.5f, 0.71f), EqBand(EqType.Peak, 250f, -1.5f, 0.9f),
        EqBand(EqType.Peak, 3000f, 2f, 1.2f), EqBand(EqType.Peak, 6000f, -2f, 2.5f), EqBand(EqType.HighShelf, 10000f, -1.5f, 0.71f),
    ), true),
    EqPreset("Vocal", ten(-2f, -2f, -1f, 0.5f, 2f, 3f, 3f, 2f, 0.5f, 0f), true),
    EqPreset("Warm", ten(3f, 2.5f, 2f, 1f, 0f, -0.5f, -1f, -1.5f, -2f, -2.5f), true),
    EqPreset("Bright", ten(-1f, -1f, 0f, 0f, 0f, 0.5f, 1.5f, 3f, 4f, 4.5f), true),
    EqPreset("Rock", ten(4.5f, 3.5f, 2f, -0.5f, -1.5f, -0.5f, 1.5f, 3f, 3.5f, 4f), true),
    EqPreset("Electronic", ten(5f, 4.5f, 1.5f, 0f, -1.5f, 1f, 0.5f, 1.5f, 4f, 5f), true),
    EqPreset("Acoustic", ten(3f, 2.5f, 2f, 1f, 1.5f, 1f, 2f, 2.5f, 2f, 1.5f), true),
    EqPreset("Classical", ten(3.5f, 3f, 2f, 1f, -0.5f, -0.5f, 0f, 1.5f, 2.5f, 3f), true),
    EqPreset("Loudness", ten(5.5f, 4f, 0f, 0f, -1f, 0f, -0.5f, 0f, 3.5f, 2f), true),
)

data class EqConfig(val enabled: Boolean, val bands: List<EqBand>) {
    val audible get() = enabled && bands.any { kotlin.math.abs(it.gain) >= 0.05f }
    /** Headroom so boosts can't clip: the curve's highest point, pulled down. */
    val preamp: Float get() = -max(0f, maxResponseDb())

    fun maxResponseDb(): Float {
        var m = -99f
        var f = 20.0
        while (f <= 20000.0) { m = max(m, responseDb(f.toFloat(), 48000)); f *= 1.04 }
        return m
    }

    fun responseDb(f: Float, rate: Int): Float = bands.sumOf { Biquad.design(it, rate).magnitudeDb(f, rate).toDouble() }.toFloat()
}

/** RBJ audio-EQ-cookbook biquad, coefficients normalised by a0. */
class Biquad(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double) {
    fun magnitudeDb(f: Float, rate: Int): Float {
        val w = 2 * PI * f / rate
        val c1 = cos(w); val s1 = sin(w); val c2 = cos(2 * w); val s2 = sin(2 * w)
        val nr = b0 + b1 * c1 + b2 * c2; val ni = -(b1 * s1 + b2 * s2)
        val dr = 1 + a1 * c1 + a2 * c2; val di = -(a1 * s1 + a2 * s2)
        val mag = sqrt((nr * nr + ni * ni) / (dr * dr + di * di))
        return (20 * log10(mag.coerceAtLeast(1e-9))).toFloat()
    }

    companion object {
        fun design(b: EqBand, rate: Int): Biquad {
            val f = b.freq.coerceAtMost(rate * 0.49f)
            val a = 10.0.pow(b.gain / 40.0)
            val w0 = 2 * PI * f / rate
            val cw = cos(w0); val sw = sin(w0)
            val alpha = sw / (2 * b.q)
            val (b0, b1, b2, a0, a1, a2) = when (b.type) {
                EqType.Peak -> Six(1 + alpha * a, -2 * cw, 1 - alpha * a, 1 + alpha / a, -2 * cw, 1 - alpha / a)
                EqType.LowShelf -> {
                    val sa = 2 * sqrt(a) * alpha
                    Six(
                        a * ((a + 1) - (a - 1) * cw + sa), 2 * a * ((a - 1) - (a + 1) * cw), a * ((a + 1) - (a - 1) * cw - sa),
                        (a + 1) + (a - 1) * cw + sa, -2 * ((a - 1) + (a + 1) * cw), (a + 1) + (a - 1) * cw - sa,
                    )
                }
                EqType.HighShelf -> {
                    val sa = 2 * sqrt(a) * alpha
                    Six(
                        a * ((a + 1) + (a - 1) * cw + sa), -2 * a * ((a - 1) + (a + 1) * cw), a * ((a + 1) + (a - 1) * cw - sa),
                        (a + 1) - (a - 1) * cw + sa, 2 * ((a - 1) - (a + 1) * cw), (a + 1) - (a - 1) * cw - sa,
                    )
                }
            }
            return Biquad(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)
        }
    }

    private data class Six(val a: Double, val b: Double, val c: Double, val d: Double, val e: Double, val f: Double)
}

/**
 * Parametric EQ on the decoded integer samples, in double precision. Runs before the output, so it
 * works with every driver (Encore's USB driver included). When off, or flat, samples pass through
 * untouched and output stays bit-perfect.
 */
class Equalizer {
    @Volatile var config = EqConfig(false, BuiltInPresets[0].bands)

    private var built: EqConfig? = null
    private var builtRate = 0
    private var builtCh = 0
    private var filters = emptyArray<Biquad>()
    private var state = DoubleArray(0) // per channel, per band: x1 x2 y1 y2
    private var gain = 1.0

    val active get() = config.audible

    /** Normalizer gain (dB), applied here when it can't go to the DAC's hardware volume. Ramped. */
    @Volatile var gainDb = 0f
    private var curGain = 1.0

    /** True when this stage changes the samples at all. */
    val changesSound get() = config.audible || gainDb != 0f

    /** Clears filter memory (after a seek or a new track that isn't gapless). */
    fun reset() { state.fill(0.0); curGain = 10.0.pow(gainDb / 20.0) }

    fun process(c: PcmChunk, f: PcmFormat) {
        val cfg = config
        val norm = 10.0.pow(gainDb / 20.0)
        if (!cfg.audible && norm == 1.0 && curGain == 1.0) return
        if (cfg.audible && (cfg !== built || f.sampleRate != builtRate || f.channels != builtCh)) {
            val keep = f.sampleRate == builtRate && f.channels == builtCh && cfg.bands.size == built?.bands?.size
            filters = cfg.bands.map { Biquad.design(it, f.sampleRate) }.toTypedArray()
            if (!keep) state = DoubleArray(f.channels * filters.size * 4)
            gain = 10.0.pow(cfg.preamp / 20.0)
            built = cfg; builtRate = f.sampleRate; builtCh = f.channels
        }
        val filters = if (cfg.audible) filters else emptyArray()
        val pre = if (cfg.audible) gain else 1.0
        val target = norm
        val start = curGain
        val step = if (c.frames > 0) (target - start) / c.frames else 0.0
        curGain = target
        val ch = f.channels
        val nb = filters.size
        val full = (1L shl (f.bitDepth - 1)).toDouble()
        val inv = 1.0 / full
        val maxV = full - 1; val minV = -full
        val dither = f.bitDepth <= 16
        val d = c.data
        val st = state
        for (fr in 0 until c.frames) {
            val g = pre * (start + step * fr)
            for (k in 0 until ch) {
                val idx = fr * ch + k
                var x = d[idx] * inv * g
                var o = k * nb * 4
                for (bq in filters) {
                    val y = bq.b0 * x + bq.b1 * st[o] + bq.b2 * st[o + 1] - bq.a1 * st[o + 2] - bq.a2 * st[o + 3]
                    st[o + 1] = st[o]; st[o] = x
                    st[o + 3] = st[o + 2]; st[o + 2] = y
                    x = y
                    o += 4
                }
                var v = x * full
                if (dither) v += (Random.nextDouble() - Random.nextDouble())
                d[idx] = (if (v > maxV) maxV else if (v < minV) minV else v).let { Math.round(it).toInt() }
            }
        }
        // Flush denormals that creep in during silence.
        for (i in st.indices) if (kotlin.math.abs(st[i]) < 1e-25) st[i] = 0.0
    }
}
