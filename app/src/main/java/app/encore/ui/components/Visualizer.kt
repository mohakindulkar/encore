package app.encore.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import app.encore.audio.Vis
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** FFT of what is audible right now, smoothed into bands for drawing. */
class Analyzer {
    private val n = 2048
    private val buf = FloatArray(n)
    private val re = FloatArray(n)
    private val im = FloatArray(n)
    private val window = FloatArray(n) { (0.5 - 0.5 * cos(2 * PI * it / (n - 1))).toFloat() }
    val bandCount = 64
    val bands = FloatArray(bandCount)
    val wave = FloatArray(256)
    var bass = 0f; private set
    var level = 0f; private set
    var beat = 0f; private set
    private var bassAvg = 0f
    val frame = mutableLongStateOf(0L)

    // Particles
    val px = FloatArray(160); val py = FloatArray(160); val vx = FloatArray(160); val vy = FloatArray(160)
    val life = FloatArray(160)
    private var nextP = 0

    fun update(lag: Long, playing: Boolean) {
        val ok = playing && Vis.snapshot(buf, lag)
        if (!ok) {
            for (i in bands.indices) bands[i] *= 0.88f
            for (i in wave.indices) wave[i] *= 0.85f
            bass *= 0.9f; level *= 0.9f; beat *= 0.85f
            stepParticles(0f)
            return
        }
        // Waveform: last 1024 samples squeezed into 256 points.
        for (i in wave.indices) wave[i] = buf[n - 1024 + i * 4]
        var rms = 0f
        for (i in 0 until n) { val v = buf[i]; rms += v * v; re[i] = v * window[i]; im[i] = 0f }
        rms = sqrt(rms / n)
        fft(re, im)
        val rate = Vis.rate.toFloat()
        val lo = 35f; val hi = min(16000f, rate / 2f)
        var bassSum = 0f; var bassN = 0
        for (b in 0 until bandCount) {
            val f0 = lo * (hi / lo).pow(b / bandCount.toFloat())
            val f1 = lo * (hi / lo).pow((b + 1) / bandCount.toFloat())
            val i0 = max(1, (f0 * n / rate).toInt())
            val i1 = max(i0 + 1, (f1 * n / rate).toInt())
            var m = 0f
            for (i in i0 until min(i1, n / 2)) m = max(m, sqrt(re[i] * re[i] + im[i] * im[i]))
            val db = 20f * log10(m / (n / 4f) + 1e-6f)
            val v = ((db + 62f) / 58f).coerceIn(0f, 1f)
            // Fast attack, slow release.
            bands[b] = if (v > bands[b]) bands[b] + (v - bands[b]) * 0.65f else bands[b] * 0.9f + v * 0.1f
            if (f1 < 160f) { bassSum += bands[b]; bassN++ }
        }
        val nb = if (bassN > 0) bassSum / bassN else 0f
        bass = bass * 0.5f + nb * 0.5f
        level = level * 0.7f + rms * 0.3f
        bassAvg = bassAvg * 0.96f + bass * 0.04f
        val hit = bass - bassAvg
        beat = if (hit > 0.08f) min(1f, beat + hit * 3f) else beat * 0.88f
        stepParticles(beat)
    }

    private fun stepParticles(energy: Float) {
        val spawn = (energy * 6).toInt() + if (Random.nextFloat() < level * 4) 1 else 0
        repeat(spawn) {
            val i = nextP; nextP = (nextP + 1) % life.size
            val a = Random.nextFloat() * 2 * PI.toFloat()
            val sp = 0.004f + Random.nextFloat() * 0.01f + energy * 0.012f
            px[i] = cos(a) * 0.32f; py[i] = sin(a) * 0.32f
            vx[i] = cos(a) * sp; vy[i] = sin(a) * sp
            life[i] = 1f
        }
        for (i in life.indices) if (life[i] > 0f) {
            px[i] += vx[i]; py[i] += vy[i]
            vx[i] *= 0.985f; vy[i] *= 0.985f
            life[i] -= 0.012f
        }
    }

    private fun fft(re: FloatArray, im: FloatArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wr = cos(ang).toFloat(); val wi = sin(ang).toFloat()
            val half = len / 2
            var i = 0
            while (i < n) {
                var cr = 1f; var ci = 0f
                for (k in 0 until half) {
                    val a = i + k; val b = a + half
                    val tr = re[b] * cr - im[b] * ci
                    val ti = re[b] * ci + im[b] * cr
                    re[b] = re[a] - tr; im[b] = im[a] - ti
                    re[a] += tr; im[a] += ti
                    val ncr = cr * wr - ci * wi
                    ci = cr * wi + ci * wr
                    cr = ncr
                }
                i += len
            }
            len = len shl 1
        }
    }
}

/** Runs the analyzer every frame while on screen. */
@Composable
fun rememberAnalyzer(lagFrames: () -> Long, playing: Boolean): Analyzer {
    val a = remember { Analyzer() }
    val p by rememberUpdatedState(playing)
    val lag by rememberUpdatedState(lagFrames)
    LaunchedEffect(a) {
        while (true) {
            withFrameNanos { t ->
                a.update(lag(), p)
                a.frame.longValue = t
            }
        }
    }
    return a
}

val VisualizerNames = listOf("Halo", "Spectrum", "Waveform", "Stardust", "Off")

/**
 * Draws one of the visualizer styles. [hole] is the fraction of the smaller side kept clear in the
 * middle (for the cover).
 */
@Composable
fun Visualizer(style: Int, a: Analyzer, c1: Color, c2: Color, modifier: Modifier = Modifier, hole: Float = 0.62f) {
    if (style >= 4) return
    Canvas(modifier) {
        a.frame.longValue // redraw every frame
        when (style) {
            0 -> halo(a, c1, c2, hole)
            1 -> spectrum(a, c1, c2)
            2 -> waveform(a, c1, c2)
            3 -> stardust(a, c1, c2)
        }
    }
}

private fun DrawScope.halo(a: Analyzer, c1: Color, c2: Color, hole: Float) {
    val r0 = min(size.width, size.height) * hole / 2f + 8f
    val maxLen = min(size.width, size.height) / 2f - r0
    val c = center
    val bars = 96
    drawCircle(
        Brush.radialGradient(listOf(c1.copy(alpha = 0.32f * a.bass + 0.05f), Color.Transparent), c, r0 + maxLen),
        r0 + maxLen, c,
    )
    for (i in 0 until bars) {
        val t = i / bars.toFloat()
        // Mirror the spectrum so it's symmetric left/right.
        val m = if (i < bars / 2) i else bars - 1 - i
        val v = a.bands[(m * 2 * a.bandCount / bars).coerceIn(0, a.bandCount - 1)]
        val ang = t * 2 * PI.toFloat() - PI.toFloat() / 2
        val len = 6f + v * v * maxLen * 0.95f
        val dx = cos(ang); val dy = sin(ang)
        drawLine(
            lerp(c1, c2, v),
            Offset(c.x + dx * r0, c.y + dy * r0),
            Offset(c.x + dx * (r0 + len), c.y + dy * (r0 + len)),
            strokeWidth = (2 * PI.toFloat() * r0 / bars) * 0.55f,
            cap = StrokeCap.Round,
            alpha = 0.55f + 0.45f * v,
        )
    }
}

private fun DrawScope.spectrum(a: Analyzer, c1: Color, c2: Color) {
    val n = 48
    val gap = 4f
    val w = (size.width - gap * (n - 1)) / n
    val base = size.height * 0.72f
    for (i in 0 until n) {
        val v = a.bands[(i * a.bandCount / n).coerceIn(0, a.bandCount - 1)]
        val h = 6f + v * v * base * 0.95f
        val x = i * (w + gap)
        val col = lerp(c1, c2, i / n.toFloat())
        drawRoundRect(col, Offset(x, base - h), androidx.compose.ui.geometry.Size(w, h), androidx.compose.ui.geometry.CornerRadius(w / 2))
        drawRoundRect(
            Brush.verticalGradient(listOf(col.copy(alpha = 0.35f), Color.Transparent), base + 4, base + 4 + h * 0.45f),
            Offset(x, base + 4), androidx.compose.ui.geometry.Size(w, h * 0.45f), androidx.compose.ui.geometry.CornerRadius(w / 2),
        )
    }
}

private fun DrawScope.waveform(a: Analyzer, c1: Color, c2: Color) {
    val mid = size.height / 2
    val amp = size.height * 0.42f
    val p = Path()
    val n = a.wave.size
    for (i in 0 until n) {
        val x = i / (n - 1f) * size.width
        // Taper at the edges.
        val taper = sin(PI.toFloat() * i / (n - 1f))
        val y = mid + a.wave[i] * amp * 2.2f * taper
        if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
    }
    val brush = Brush.horizontalGradient(listOf(c1, c2, c1))
    drawPath(p, brush, alpha = 0.25f, style = Stroke(width = 18f + a.bass * 30f, cap = StrokeCap.Round), blendMode = BlendMode.Plus)
    drawPath(p, brush, alpha = 0.5f, style = Stroke(width = 8f, cap = StrokeCap.Round))
    drawPath(p, Color.White, alpha = 0.85f, style = Stroke(width = 2.5f, cap = StrokeCap.Round))
}

private fun DrawScope.stardust(a: Analyzer, c1: Color, c2: Color) {
    val s = min(size.width, size.height)
    val c = center
    for (i in a.life.indices) {
        val l = a.life[i]
        if (l <= 0f) continue
        val x = c.x + a.px[i] * s
        val y = c.y + a.py[i] * s
        val col = lerp(c2, c1, l)
        drawCircle(col.copy(alpha = l * 0.25f), 10f * l + 4f, Offset(x, y))
        drawCircle(col.copy(alpha = l), 3.5f * l + 1f, Offset(x, y))
    }
    drawCircle(
        Brush.radialGradient(listOf(c1.copy(alpha = 0.35f * a.beat), Color.Transparent), c, s * 0.5f),
        s * 0.5f, c,
    )
}
