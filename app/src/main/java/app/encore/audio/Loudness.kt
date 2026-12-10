package app.encore.audio

import android.content.Context
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.tan

/**
 * Integrated loudness (ITU-R BS.1770 / EBU R128): K-weighting, 400 ms blocks with 75 % overlap,
 * absolute gate at -70 LUFS and relative gate at -10 LU. Also tracks the sample peak.
 */
class LoudnessMeter(private val rate: Int, private val channels: Int) {
    private class Bq(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double) {
        var x1 = 0.0; var x2 = 0.0; var y1 = 0.0; var y2 = 0.0
        fun run(x: Double): Double {
            val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1; x1 = x; y2 = y1; y1 = y
            return y
        }
    }

    // K-weighting for any sample rate (the analog prototype behind BS.1770's 48 kHz coefficients).
    private val shelf = Array(channels) {
        val f0 = 1681.974450955533; val g = 3.999843853973347; val q = 0.7071752369554196
        val k = tan(PI * f0 / rate); val vh = 10.0.pow(g / 20); val vb = vh.pow(0.4996667741545416)
        val a0 = 1 + k / q + k * k
        Bq((vh + vb * k / q + k * k) / a0, 2 * (k * k - vh) / a0, (vh - vb * k / q + k * k) / a0, 2 * (k * k - 1) / a0, (1 - k / q + k * k) / a0)
    }
    private val hp = Array(channels) {
        val f0 = 38.13547087602444; val q = 0.5003270373238773
        val k = tan(PI * f0 / rate)
        val a0 = 1 + k / q + k * k
        Bq(1.0, -2.0, 1.0, 2 * (k * k - 1) / a0, (1 - k / q + k * k) / a0)
    }
    // Surround weights: LFE skipped, rear channels +1.5 dB (5.1 order L R C LFE Ls Rs).
    private val weight = DoubleArray(channels) { c ->
        when {
            channels >= 6 && c == 3 -> 0.0
            channels >= 6 && c >= 4 -> 1.41
            else -> 1.0
        }
    }

    private val sub = rate / 10          // 100 ms
    private var subFill = 0
    private var subSum = 0.0
    private val last4 = DoubleArray(4)
    private var subs = 0
    private var blocks = DoubleArray(1024)
    private var nBlocks = 0
    var peak = 0.0; private set
    var frames = 0L; private set

    fun push(d: IntArray, n: Int, bitDepth: Int) {
        val inv = 1.0 / (1L shl (bitDepth - 1))
        for (f in 0 until n) {
            var s = 0.0
            for (c in 0 until channels) {
                val x = d[f * channels + c] * inv
                val ax = abs(x); if (ax > peak) peak = ax
                val y = hp[c].run(shelf[c].run(x))
                s += weight[c] * y * y
            }
            subSum += s
            if (++subFill == sub) {
                last4[subs % 4] = subSum / sub
                subs++
                subFill = 0; subSum = 0.0
                if (subs >= 4) {
                    if (nBlocks == blocks.size) blocks = blocks.copyOf(nBlocks * 2)
                    blocks[nBlocks++] = (last4[0] + last4[1] + last4[2] + last4[3]) / 4
                }
            }
        }
        frames += n
    }

    val seconds get() = frames.toDouble() / rate

    /** Gated integrated loudness in LUFS, or NaN with too little (or only silent) audio. */
    fun integrated(): Double {
        if (nBlocks == 0) return Double.NaN
        val abs = 10.0.pow((-70.0 + 0.691) / 10)
        var sum = 0.0; var n = 0
        for (i in 0 until nBlocks) if (blocks[i] > abs) { sum += blocks[i]; n++ }
        if (n == 0) return Double.NaN
        val rel = sum / n * 10.0.pow(-1.0)
        sum = 0.0; n = 0
        for (i in 0 until nBlocks) if (blocks[i] > abs && blocks[i] > rel) { sum += blocks[i]; n++ }
        if (n == 0) return Double.NaN
        return -0.691 + 10 * log10(sum / n)
    }
}

/** Loudness of a track: LUFS and sample peak (linear, 1.0 = full scale). */
data class Loudness(val lufs: Float, val peak: Float)

object Normalizer {
    /** Same reference level as Spotify, YouTube Music and Apple Music's Sound Check (roughly). */
    const val TARGET_LUFS = -14f
    /** Used until a new song has been measured for a few seconds: typical modern masters. */
    const val GUESS_LUFS = -9.5f

    /** Gain in dB to bring [l] to the target, never pushing peaks above -1 dBFS. */
    fun gainDb(l: Loudness): Float {
        var g = TARGET_LUFS - l.lufs
        if (l.peak > 0f) g = min(g, -1f - 20f * log10(l.peak))
        return g.coerceIn(-20f, 12f)
    }

    /** ReplayGain tags are relative to -18 LUFS. */
    fun fromReplayGain(gainDb: Float, peak: Float) = Loudness(-18f - gainDb, peak)
}

/** Measured loudness per track, kept across launches. */
class LoudnessStore(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("loudness", Context.MODE_PRIVATE)
    private val mem = HashMap<String, Loudness>()

    @Synchronized fun get(id: String): Loudness? = mem[id] ?: prefs.getString(id, null)?.let { s ->
        val p = s.split(','); runCatching { Loudness(p[0].toFloat(), p[1].toFloat()) }.getOrNull()
    }?.also { mem[id] = it }

    @Synchronized fun put(id: String, l: Loudness) {
        mem[id] = l
        prefs.edit().putString(id, "${l.lufs},${l.peak}").apply()
    }
}
