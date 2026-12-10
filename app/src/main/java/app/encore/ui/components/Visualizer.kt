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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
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
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * FFT of what is audible right now. Bands are auto-gained against the recent loudest moment, so
 * quiet masters and loud ones both fill the screen, and beats come from bass spectral flux against
 * an adaptive threshold, so kicks register as kicks.
 */
class Analyzer {
    private val n = 2048
    private val buf = FloatArray(n)
    private val re = FloatArray(n)
    private val im = FloatArray(n)
    private val window = FloatArray(n) { (0.5 - 0.5 * cos(2 * PI * it / (n - 1))).toFloat() }
    val bandCount = 64
    val bands = FloatArray(bandCount)
    /** Slowly falling peak caps per band (spectrum). */
    val peaks = FloatArray(bandCount)
    val wave = FloatArray(256)
    /** 0..1, low end energy. */
    var bass = 0f; private set
    /** 0..1, overall (auto-gained). */
    var level = 0f; private set
    /** 1 on a kick, decaying. */
    var beat = 0f; private set
    /** Increments on every detected kick. */
    var kicks = 0; private set
    val frame = mutableLongStateOf(0L)
    var dt = 1f / 60f; private set
    var time = 0f; private set

    private var agcDb = -30f
    private var wavePeak = 0.05f
    private val prevMag = FloatArray(64)
    private val flux = FloatArray(48)
    private var fluxI = 0
    private var sinceBeat = 1f
    private var lastNanos = 0L

    // Starfield (Stardust)
    val starCount = 240
    val sx = FloatArray(starCount) { rndXY() }
    val sy = FloatArray(starCount) { rndXY() }
    val sz = FloatArray(starCount) { Random.nextFloat() }
    var warp = 0.1f; private set
    // Shockwaves: age in seconds (<0 = unused)
    val rings = FloatArray(8) { -1f }
    private var ringI = 0

    private fun rndXY() = (Random.nextFloat() * 2f - 1f)

    fun update(lag: Long, playing: Boolean, nanos: Long) {
        dt = if (lastNanos == 0L) 1f / 60f else ((nanos - lastNanos) / 1e9f).coerceIn(1f / 240f, 0.1f)
        lastNanos = nanos
        time += dt
        val k60 = dt * 60f
        sinceBeat += dt
        val ok = playing && Vis.snapshot(buf, lag)
        if (!ok) {
            val d = 0.86f.pow(k60)
            for (i in bands.indices) { bands[i] *= d; peaks[i] *= d }
            for (i in wave.indices) wave[i] *= d
            bass *= d; level *= d; beat *= d
            stepStars(0.05f)
            stepRings()
            return
        }
        // Waveform: last 1024 samples into 256 points, auto-gained.
        var wp = 0f
        for (i in wave.indices) { val v = buf[n - 1024 + i * 4]; wave[i] = v; wp = max(wp, abs(v)) }
        wavePeak = max(wp, wavePeak * 0.985f.pow(k60)).coerceAtLeast(0.02f)
        val wg = 0.95f / wavePeak
        for (i in wave.indices) wave[i] *= wg

        var rms = 0f
        for (i in 0 until n) { val v = buf[i]; rms += v * v; re[i] = v * window[i]; im[i] = 0f }
        rms = sqrt(rms / n)
        fft(re, im)
        val rate = Vis.rate.toFloat()
        val lo = 32f; val hi = min(18000f, rate / 2f)
        val db = FloatArray(bandCount)
        var frameMax = -120f
        var lowFlux = 0f
        var bassSum = 0f; var bassN = 0
        for (b in 0 until bandCount) {
            val f0 = lo * (hi / lo).pow(b / bandCount.toFloat())
            val f1 = lo * (hi / lo).pow((b + 1) / bandCount.toFloat())
            val i0 = max(1, (f0 * n / rate).toInt())
            val i1 = max(i0 + 1, (f1 * n / rate).toInt())
            var m = 0f
            for (i in i0 until min(i1, n / 2)) m = max(m, sqrt(re[i] * re[i] + im[i] * im[i]))
            val mag = m / (n / 4f)
            if (f1 < 180f) {
                lowFlux += max(0f, mag - prevMag[b])
                bassN++
            }
            prevMag[b] = mag
            // Tilt +4.5 dB/octave so highs show up next to the bass.
            val fc = sqrt(f0 * f1)
            db[b] = 20f * log10(mag + 1e-7f) + 4.5f * (ln(fc / 600f) / ln(2f))
            frameMax = max(frameMax, db[b])
        }
        // Automatic gain: follow the loudest band of recent moments, falling ~8 dB/s.
        agcDb = if (frameMax > agcDb) agcDb + (frameMax - agcDb) * 0.5f else agcDb - 8f * dt
        agcDb = agcDb.coerceAtLeast(-70f)
        val floor = agcDb - 42f
        for (b in 0 until bandCount) {
            val v = ((db[b] - floor) / (agcDb - floor)).coerceIn(0f, 1f).pow(1.35f)
            val cur = bands[b]
            bands[b] = if (v > cur) cur + (v - cur) * min(1f, 0.85f * k60) else cur * 0.80f.pow(k60) + v * (1f - 0.80f.pow(k60))
            peaks[b] = if (bands[b] > peaks[b]) bands[b] else max(0f, peaks[b] - 0.6f * dt)
            if (b < bassN) bassSum += bands[b]
        }
        val nb = if (bassN > 0) bassSum / bassN else 0f
        bass = bass * 0.4f + nb * 0.6f
        val lv = (20f * log10(rms + 1e-6f) + 40f) / 34f
        level = level * 0.6f + lv.coerceIn(0f, 1f) * 0.4f

        // Beat: bass spectral flux above mean + 1.4σ of the last ~0.8 s.
        flux[fluxI] = lowFlux; fluxI = (fluxI + 1) % flux.size
        var mean = 0f; for (f in flux) mean += f; mean /= flux.size
        var varc = 0f; for (f in flux) varc += (f - mean) * (f - mean); varc /= flux.size
        val thr = mean + 1.4f * sqrt(varc)
        if (lowFlux > thr && lowFlux > 0.002f && sinceBeat > 0.17f) {
            beat = 1f
            kicks++
            sinceBeat = 0f
            rings[ringI] = 0f; ringI = (ringI + 1) % rings.size
        } else beat *= 0.84f.pow(k60)
        stepStars(0.08f + level * 0.35f + beat * 2.2f)
        stepRings()
    }

    private fun stepStars(speed: Float) {
        warp += (speed - warp) * min(1f, 0.25f * dt * 60f)
        for (i in 0 until starCount) {
            sz[i] -= warp * dt
            if (sz[i] <= 0.03f) {
                var x: Float; var y: Float
                do { x = rndXY(); y = rndXY() } while (x * x + y * y < 0.04f)
                sx[i] = x; sy[i] = y; sz[i] = 1f
            }
        }
    }

    private fun stepRings() {
        for (i in rings.indices) if (rings[i] >= 0f) { rings[i] += dt; if (rings[i] > 0.9f) rings[i] = -1f }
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
                a.update(lag(), p, t)
                a.frame.longValue = t
            }
        }
    }
    return a
}

val VisualizerNames = listOf("Halo", "Spectrum", "Waveform", "Stardust", "Off")

object Vz { const val HALO = 0; const val SPECTRUM = 1; const val WAVEFORM = 2; const val STARDUST = 3 }

/** Styles drawn around the cover (Halo, Waveform). [artRadius] is the cover's radius in px. */
@Composable
fun CoverVisualizer(style: Int, a: Analyzer, c1: Color, c2: Color, artRadius: () -> Float, modifier: Modifier = Modifier) {
    if (style != Vz.HALO && style != Vz.WAVEFORM) return
    Canvas(modifier) {
        a.frame.longValue
        if (style == Vz.HALO) halo(a, c1, c2, artRadius()) else waveform(a, c1, c2)
    }
}

/** Styles drawn full screen behind the player (Spectrum, Stardust). */
@Composable
fun BackdropVisualizer(style: Int, a: Analyzer, c1: Color, c2: Color, center: () -> Offset, artRadius: () -> Float, modifier: Modifier = Modifier) {
    if (style != Vz.SPECTRUM && style != Vz.STARDUST) return
    Canvas(modifier) {
        a.frame.longValue
        if (style == Vz.SPECTRUM) spectrum(a, c1, c2) else stardust(a, c1, c2, center(), artRadius())
    }
}

private fun DrawScope.halo(a: Analyzer, c1: Color, c2: Color, artR: Float) {
    val c = center
    val r0 = artR + 6f
    val maxLen = min(size.width, size.height) / 2f - r0
    val bars = 120
    // Glow that breathes with the bass and flashes on kicks.
    drawCircle(
        Brush.radialGradient(
            listOf(c1.copy(alpha = 0.45f * a.bass + 0.35f * a.beat), c2.copy(alpha = 0.12f * a.bass), Color.Transparent),
            c, r0 + maxLen,
        ),
        r0 + maxLen, c,
    )
    val spin = a.time * 0.15f
    val w = (2 * PI.toFloat() * r0 / bars) * 0.6f
    for (i in 0 until bars) {
        val t = i / bars.toFloat()
        val m = if (i < bars / 2) i else bars - 1 - i
        val v = a.bands[(m * 2 * a.bandCount / bars).coerceIn(0, a.bandCount - 1)]
        val ang = t * 2 * PI.toFloat() - PI.toFloat() / 2 + spin
        val len = 4f + v * maxLen * (0.9f + 0.25f * a.beat)
        val dx = cos(ang); val dy = sin(ang)
        val col = lerp(c1, c2, v)
        val s = Offset(c.x + dx * r0, c.y + dy * r0)
        val e = Offset(c.x + dx * (r0 + len), c.y + dy * (r0 + len))
        drawLine(col, s, e, strokeWidth = w * 2.2f, cap = StrokeCap.Round, alpha = 0.18f * v, blendMode = BlendMode.Plus)
        drawLine(col, s, e, strokeWidth = w, cap = StrokeCap.Round, alpha = 0.6f + 0.4f * v)
    }
    // Kick ring hugging the cover.
    if (a.beat > 0.05f) {
        drawCircle(c1.copy(alpha = a.beat * 0.8f), r0 + a.beat * 10f, c, style = Stroke(3f + a.beat * 6f))
    }
}

private fun DrawScope.spectrum(a: Analyzer, c1: Color, c2: Color) {
    val n = 48
    val gap = 5f
    val w = (size.width - gap * (n + 1)) / n
    val base = size.height
    val maxH = size.height * 0.62f
    val r = CornerRadius(w / 2)
    for (i in 0 until n) {
        val bi = (i * a.bandCount / n).coerceIn(0, a.bandCount - 1)
        val v = a.bands[bi]
        val h = w + v * maxH * (0.92f + 0.12f * a.beat)
        val x = gap + i * (w + gap)
        val col = lerp(c1, c2, i / n.toFloat())
        // Sits behind the controls: bright at the floor, fading as it climbs.
        val brush = Brush.verticalGradient(listOf(col.copy(alpha = 0.18f), col.copy(alpha = 0.7f)), base - h, base)
        drawRoundRect(col.copy(alpha = 0.06f + 0.12f * v), Offset(x - w * 0.6f, base - h - w * 0.6f), Size(w * 2.2f, h + w), CornerRadius(w), blendMode = BlendMode.Plus)
        drawRoundRect(brush, Offset(x, base - h), Size(w, h), r)
        val ph = w + a.peaks[bi] * maxH * (0.92f + 0.12f * a.beat)
        drawRoundRect(col.copy(alpha = 0.55f), Offset(x, base - ph - w * 0.9f), Size(w, w * 0.45f), r)
    }
    // Floor flash on kicks.
    drawRect(
        Brush.verticalGradient(listOf(Color.Transparent, c1.copy(alpha = 0.35f * a.beat)), base - maxH * 0.5f, base),
        Offset(0f, base - maxH * 0.5f), Size(size.width, maxH * 0.5f), blendMode = BlendMode.Plus,
    )
}

private fun DrawScope.waveform(a: Analyzer, c1: Color, c2: Color) {
    val mid = size.height / 2
    val amp = size.height * 0.46f * (0.85f + 0.3f * a.beat)
    val p = Path()
    val n = a.wave.size
    for (i in 0 until n) {
        val x = i / (n - 1f) * size.width
        val taper = sin(PI.toFloat() * i / (n - 1f)).coerceAtLeast(0f).pow(0.35f)
        val y = mid + a.wave[i] * amp * taper
        if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
    }
    val brush = Brush.horizontalGradient(listOf(c1, c2, c1))
    drawPath(p, brush, alpha = 0.3f + 0.3f * a.beat, style = Stroke(width = 26f + a.bass * 46f, cap = StrokeCap.Round), blendMode = BlendMode.Plus)
    drawPath(p, brush, alpha = 0.65f, style = Stroke(width = 9f + a.beat * 6f, cap = StrokeCap.Round))
    drawPath(p, Color.White, alpha = 0.9f, style = Stroke(width = 3f, cap = StrokeCap.Round))
}

/** Warp-speed starfield: kicks punch it into hyperspace and fire a shockwave off the cover. */
private fun DrawScope.stardust(a: Analyzer, c1: Color, c2: Color, c: Offset, artR: Float) {
    val focal = min(size.width, size.height) * 0.42f
    val trail = (a.warp * 0.09f).coerceIn(0.004f, 0.12f)
    for (i in 0 until a.starCount) {
        val z = a.sz[i]
        val x = a.sx[i]; val y = a.sy[i]
        val px = c.x + x / z * focal; val py = c.y + y / z * focal
        val z2 = z + trail
        val qx = c.x + x / z2 * focal; val qy = c.y + y / z2 * focal
        val near = (1f - z).coerceIn(0f, 1f)
        val col = lerp(c2, c1, near).copy(alpha = (near * 1.2f).coerceIn(0f, 1f))
        val w = 1.2f + near * near * 7f
        drawLine(col, Offset(qx, qy), Offset(px, py), strokeWidth = w, cap = StrokeCap.Round)
        if (near > 0.7f) drawCircle(Color.White.copy(alpha = (near - 0.7f) * 2.4f), w * 0.55f, Offset(px, py))
    }
    // Shockwaves from the cover edge.
    val reach = max(size.width, size.height) * 0.75f
    for (age in a.rings) if (age >= 0f) {
        val t = age / 0.9f
        val ease = 1f - (1f - t).pow(3)
        val r = artR + ease * reach
        drawCircle(c1.copy(alpha = (1f - t) * 0.55f), r, c, style = Stroke(width = 4f + (1f - t) * 22f), blendMode = BlendMode.Plus)
    }
    drawCircle(
        Brush.radialGradient(listOf(c1.copy(alpha = 0.5f * a.beat + 0.15f * a.bass), Color.Transparent), c, artR * 2.2f),
        artR * 2.2f, c,
    )
}
