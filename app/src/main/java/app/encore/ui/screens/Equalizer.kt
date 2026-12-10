package app.encore.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.encore.EncoreApp
import app.encore.audio.Biquad
import app.encore.audio.EqBand
import app.encore.audio.EqConfig
import app.encore.audio.EqPreset
import app.encore.audio.EqType
import app.encore.library.EqState
import app.encore.ui.components.PolygonShape
import app.encore.ui.components.bouncyClick
import app.encore.ui.components.rememberAnalyzer
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

private const val DB_RANGE = 15f
private val LOG_LO = ln(20f)
private val LOG_HI = ln(20000f)

private fun freqToX(f: Float, w: Float) = (ln(f) - LOG_LO) / (LOG_HI - LOG_LO) * w
private fun xToFreq(x: Float, w: Float) = kotlin.math.exp(LOG_LO + (x / w).coerceIn(0f, 1f) * (LOG_HI - LOG_LO))
private fun dbToY(db: Float, h: Float) = h / 2f - db / DB_RANGE * (h / 2f * 0.9f)
private fun yToDb(y: Float, h: Float) = ((h / 2f - y) / (h / 2f * 0.9f) * DB_RANGE).coerceIn(-DB_RANGE, DB_RANGE)

fun freqLabel(f: Float): String =
    if (f >= 1000f) ("%.1f".format(f / 1000f)).removeSuffix(".0") + " kHz" else "${f.roundToInt()} Hz"

private fun gainLabel(g: Float) = (if (g > 0.05f) "+" else "") + "%.1f dB".format(g)

@Composable
fun EqScreen() {
    val app = EncoreApp.instance
    val eq by app.library.eq.collectAsState()
    val player by app.engine.state.collectAsState()
    val scheme = MaterialTheme.colorScheme
    var sel by remember { mutableIntStateOf(0) }
    var saving by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<EqPreset?>(null) }
    val analyzer = rememberAnalyzer({ app.engine.lagFrames() }, player.playWhenReady)
    val selIdx = sel.coerceIn(0, eq.bands.lastIndex)

    fun edit(f: (List<EqBand>) -> List<EqBand>) =
        app.library.updateEq { it.copy(bands = f(it.bands), preset = null, enabled = true) }
    fun setBand(i: Int, b: EqBand) = edit { l -> l.mapIndexed { k, x -> if (k == i) b else x } }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = BottomSpace)) {
            item {
                Row(
                    Modifier.statusBarsPadding().padding(start = 24.dp, end = 24.dp, top = 72.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Equalizer", style = MaterialTheme.typography.displayMedium)
                        val pre = remember(eq.bands) { EqConfig(true, eq.bands).preamp }
                        Text(
                            if (!eq.enabled) "Off · output stays bit-perfect"
                            else "Parametric · ${eq.bands.size} bands · headroom ${"%.1f".format(pre)} dB",
                            style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        eq.enabled, { on -> app.library.updateEq { it.copy(enabled = on) } },
                        thumbContent = if (eq.enabled) { { Icon(Icons.Rounded.Check, null, Modifier.size(16.dp)) } } else null,
                    )
                }
            }
            item {
                Box(
                    Modifier.padding(horizontal = 16.dp, vertical = 12.dp).fillMaxWidth().height(300.dp)
                        .clip(RoundedCornerShape(32.dp)).background(scheme.surfaceContainer),
                ) {
                    EqCurve(eq, selIdx, analyzer, onSelect = { sel = it }, onMove = { i, f, g ->
                        val b = eq.bands[i]
                        setBand(i, b.copy(freq = f.coerceIn(EqBand.MIN_F, EqBand.MAX_F), gain = (g * 10).roundToInt() / 10f))
                    })
                }
            }

            item { EqLabel("Presets") }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(eq.allPresets, key = { (if (it.builtIn) "b:" else "c:") + it.name }) { p ->
                        PresetChip(p.name, eq.preset == p.name, !p.builtIn,
                            onClick = { app.library.updateEq { it.copy(bands = p.bands, preset = p.name, enabled = true) }; sel = 0 },
                            onLongClick = { if (!p.builtIn) deleting = p },
                        )
                    }
                    item { PresetChip("Save", false, false, icon = true, onClick = { saving = true }) }
                }
            }

            item { EqLabel("Band ${selIdx + 1}") }
            item {
                val b = eq.bands[selIdx]
                Column(
                    Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(28.dp))
                        .background(scheme.surfaceContainer).padding(20.dp),
                ) {
                    // Band picker
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LazyRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(eq.bands.size) { i ->
                                val on = i == selIdx
                                val col = bandColor(i, eq.bands.size)
                                val k by animateFloatAsState(if (on) 1f else 0f, spring(0.5f, 400f), label = "bk")
                                Box(
                                    Modifier.size(40.dp).graphicsLayer { rotationZ = k * 45f }
                                        .clip(PolygonShape(if (on) MaterialShapes.Cookie7Sided else MaterialShapes.Circle))
                                        .background(if (on) col else col.copy(alpha = 0.25f))
                                        .bouncyClick { sel = i },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text("${i + 1}", style = MaterialTheme.typography.labelLarge, color = if (on) Color.Black else scheme.onSurface,
                                        modifier = Modifier.graphicsLayer { rotationZ = -k * 45f })
                                }
                            }
                        }
                        Spacer(Modifier.width(10.dp))
                        RoundIcon(Icons.Rounded.Remove, "Remove band", eq.bands.size > 1) {
                            edit { it.filterIndexed { k, _ -> k != selIdx } }; sel = (selIdx - 1).coerceAtLeast(0)
                        }
                        Spacer(Modifier.width(6.dp))
                        RoundIcon(Icons.Rounded.Add, "Add band", eq.bands.size < 10) {
                            // New band in the widest gap of the spectrum.
                            val fs = (listOf(20f) + eq.bands.map { it.freq }.sorted() + listOf(20000f))
                            val gap = fs.zipWithNext().maxBy { (a, c) -> ln(c / a) }
                            val f = kotlin.math.sqrt(gap.first * gap.second)
                            edit { it + EqBand(EqType.Peak, f, 0f, 1f) }; sel = eq.bands.size
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        EqType.entries.forEachIndexed { i, t ->
                            SegmentedButton(
                                selected = b.type == t, onClick = { setBand(selIdx, b.copy(type = t)) },
                                shape = SegmentedButtonDefaults.itemShape(i, EqType.entries.size),
                            ) { Text(t.label, maxLines = 1) }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    ParamSlider("Frequency", freqLabel(b.freq),
                        (ln(b.freq) - LOG_LO) / (LOG_HI - LOG_LO),
                    ) { v -> setBand(selIdx, b.copy(freq = roundFreq(kotlin.math.exp(LOG_LO + v * (LOG_HI - LOG_LO))))) }
                    ParamSlider("Gain", gainLabel(b.gain), (b.gain + DB_RANGE) / (2 * DB_RANGE)) { v ->
                        setBand(selIdx, b.copy(gain = ((v * 2 * DB_RANGE - DB_RANGE) * 2).roundToInt() / 2f))
                    }
                    val qLo = ln(EqBand.MIN_Q); val qHi = ln(EqBand.MAX_Q)
                    ParamSlider(if (b.type == EqType.Peak) "Width (Q)" else "Slope (Q)", "%.2f".format(b.q), (ln(b.q) - qLo) / (qHi - qLo)) { v ->
                        setBand(selIdx, b.copy(q = (kotlin.math.exp(qLo + v * (qHi - qLo)) * 100).roundToInt() / 100f))
                    }
                }
            }
            item {
                Text(
                    "The EQ works with every output, Encore's USB driver included. It changes the samples, so output isn't bit-perfect while it's on; turn it off and it is again. Headroom is set automatically so boosts never clip.",
                    style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 28.dp, vertical = 16.dp),
                )
            }
        }
        BackButton()
    }

    if (saving) {
        var name by remember { mutableStateOf(eq.preset?.takeIf { p -> eq.custom.any { it.name == p } } ?: "") }
        AlertDialog(
            onDismissRequest = { saving = false },
            title = { Text("Save preset") },
            text = {
                OutlinedTextField(name, { name = it.take(24) }, singleLine = true, label = { Text("Name") }, shape = RoundedCornerShape(16.dp))
            },
            confirmButton = {
                val clean = name.trim()
                val clash = BuiltInPresets().any { it.name.equals(clean, true) }
                TextButton(enabled = clean.isNotEmpty() && !clash, onClick = {
                    app.library.updateEq { s ->
                        val p = EqPreset(clean, s.bands)
                        s.copy(custom = s.custom.filterNot { it.name == clean } + p, preset = clean)
                    }
                    saving = false
                }) { Text(if (clash) "Name taken" else "Save") }
            },
            dismissButton = { TextButton(onClick = { saving = false }) { Text("Cancel") } },
        )
    }
    deleting?.let { p ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            icon = { Icon(Icons.Rounded.Delete, null) },
            title = { Text("Delete “${p.name}”?") },
            confirmButton = {
                TextButton(onClick = {
                    app.library.updateEq { s -> s.copy(custom = s.custom.filterNot { it.name == p.name }, preset = if (s.preset == p.name) null else s.preset) }
                    deleting = null
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}

private fun BuiltInPresets() = app.encore.audio.BuiltInPresets

private fun roundFreq(f: Float): Float = when {
    f < 100f -> f.roundToInt().toFloat()
    f < 1000f -> (f / 5f).roundToInt() * 5f
    f < 10000f -> (f / 50f).roundToInt() * 50f
    else -> (f / 100f).roundToInt() * 100f
}

@Composable
private fun bandColor(i: Int, n: Int): Color {
    val s = MaterialTheme.colorScheme
    val t = if (n <= 1) 0f else i / (n - 1f)
    return if (t < 0.5f) lerp(s.primary, s.tertiary, t * 2) else lerp(s.tertiary, s.secondary, (t - 0.5f) * 2)
}

/** Frequency response you can grab: drag a dot sideways for frequency, up and down for gain. */
@Composable
private fun EqCurve(
    eq: EqState, sel: Int, analyzer: app.encore.ui.components.Analyzer,
    onSelect: (Int) -> Unit, onMove: (Int, Float, Float) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val tm = rememberTextMeasurer()
    val colors = List(eq.bands.size) { bandColor(it, eq.bands.size) }
    val bands by rememberUpdatedState(eq.bands)
    val selNow by rememberUpdatedState(sel)
    val on by animateFloatAsState(if (eq.enabled) 1f else 0f, label = "eqon")
    // Curve sampled once per edit.
    val curve = remember(eq.bands) {
        val bq = eq.bands.map { Biquad.design(it, 48000) }
        FloatArray(160) { i ->
            val f = kotlin.math.exp(LOG_LO + i / 159f * (LOG_HI - LOG_LO))
            bq.sumOf { it.magnitudeDb(f, 48000).toDouble() }.toFloat()
        }
    }
    val labelStyle = TextStyle(fontSize = 10.sp, color = scheme.onSurfaceVariant.copy(alpha = 0.7f))
    val line by animateColorAsState(if (eq.enabled) scheme.primary else scheme.outline, label = "eqline")

    Canvas(
        Modifier.fillMaxSize().padding(vertical = 12.dp)
            .pointerInput(Unit) {
                fun nearest(p: Offset): Int {
                    var best = -1; var bd = Float.MAX_VALUE
                    bands.forEachIndexed { i, b ->
                        val d = hypot(freqToX(b.freq, size.width.toFloat()) - p.x, dbToY(b.gain, size.height.toFloat()) - p.y)
                        if (d < bd) { bd = d; best = i }
                    }
                    return if (bd < 56.dp.toPx()) best else -1
                }
                detectTapGestures { p -> nearest(p).let { if (it >= 0) onSelect(it) } }
            }
            .pointerInput(Unit) {
                var drag = -1
                detectDragGestures(
                    onDragStart = { p ->
                        var best = -1; var bd = Float.MAX_VALUE
                        bands.forEachIndexed { i, b ->
                            val d = hypot(freqToX(b.freq, size.width.toFloat()) - p.x, dbToY(b.gain, size.height.toFloat()) - p.y)
                            if (d < bd) { bd = d; best = i }
                        }
                        drag = if (bd < 64.dp.toPx()) best else selNow
                        onSelect(drag)
                    },
                    onDragEnd = { drag = -1 },
                ) { change, _ ->
                    if (drag in bands.indices) {
                        change.consume()
                        val p = change.position
                        onMove(drag, xToFreq(p.x, size.width.toFloat()), yToDb(p.y, size.height.toFloat()))
                    }
                }
            },
    ) {
        analyzer.frame.longValue
        val w = size.width; val h = size.height
        // Grid
        for (db in listOf(-12f, -6f, 0f, 6f, 12f)) {
            val y = dbToY(db, h)
            drawLine(scheme.outlineVariant.copy(alpha = if (db == 0f) 0.7f else 0.3f), Offset(0f, y), Offset(w, y), if (db == 0f) 2f else 1f)
            if (db != 0f) drawText(tm, (if (db > 0) "+" else "") + db.toInt(), Offset(10f, y - 26f), labelStyle)
        }
        for (f in listOf(50f, 100f, 200f, 500f, 1000f, 2000f, 5000f, 10000f)) {
            val x = freqToX(f, w)
            drawLine(scheme.outlineVariant.copy(alpha = 0.25f), Offset(x, 0f), Offset(x, h), 1f)
            drawText(tm, freqLabel(f).replace(" ", ""), Offset(x + 6f, h - 34f), labelStyle)
        }
        // Live spectrum behind the curve.
        val sp = Path()
        sp.moveTo(0f, h)
        val n = analyzer.bandCount
        for (b in 0 until n) {
            val f = 32f * (18000f / 32f).pow((b + 0.5f) / n)
            sp.lineTo(freqToX(f, w), h - analyzer.bands[b] * h * 0.75f)
        }
        sp.lineTo(w, h); sp.close()
        drawPath(sp, Brush.verticalGradient(listOf(scheme.tertiary.copy(alpha = 0.22f), Color.Transparent), 0f, h))

        // Response curve with a glowing fill to the 0 dB line.
        val zero = dbToY(0f, h)
        val p = Path()
        curve.forEachIndexed { i, db ->
            val x = i / 159f * w
            val y = dbToY(db.coerceIn(-DB_RANGE, DB_RANGE), h)
            if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
        }
        val fill = Path().apply { addPath(p); lineTo(w, zero); lineTo(0f, zero); close() }
        drawPath(fill, Brush.verticalGradient(listOf(line.copy(alpha = 0.35f * on + 0.05f), line.copy(alpha = 0.02f)), 0f, h))
        drawPath(p, line.copy(alpha = 0.25f), style = Stroke(14f, cap = StrokeCap.Round))
        drawPath(
            p, Brush.horizontalGradient(listOf(scheme.primary, scheme.tertiary, scheme.secondary)).takeIf { eq.enabled } ?: Brush.linearGradient(listOf(line, line)),
            style = Stroke(5f, cap = StrokeCap.Round, pathEffect = if (eq.enabled) null else PathEffect.dashPathEffect(floatArrayOf(18f, 12f))),
        )
        // Band handles
        eq.bands.forEachIndexed { i, b ->
            val c = Offset(freqToX(b.freq, w), dbToY(b.gain, h))
            val isSel = i == sel
            val beat = analyzer.beat
            if (isSel) {
                drawCircle(colors[i].copy(alpha = 0.25f), 34f + beat * 8f, c)
                drawLine(colors[i].copy(alpha = 0.5f), Offset(c.x, zero), c, 3f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f)))
            }
            drawCircle(Color.Black.copy(alpha = 0.35f), if (isSel) 21f else 15f, c + Offset(0f, 3f))
            drawCircle(colors[i], if (isSel) 20f else 14f, c)
            drawCircle(Color.White.copy(alpha = 0.9f), if (isSel) 7f else 4.5f, c)
        }
        if (on < 1f) drawRect(scheme.surfaceContainer.copy(alpha = 0.35f * (1f - on)), Offset.Zero, Size(w, h))
    }
}

@Composable
private fun ParamSlider(title: String, value: String, frac: Float, onChange: (Float) -> Unit) {
    Column(Modifier.padding(top = 8.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            AnimatedContent(value, label = "pv") { v -> Text(v, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary) }
        }
        Slider(frac.coerceIn(0f, 1f), onChange)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PresetChip(name: String, selected: Boolean, custom: Boolean, icon: Boolean = false, onClick: () -> Unit, onLongClick: () -> Unit = {}) {
    val scheme = MaterialTheme.colorScheme
    val bg by animateColorAsState(if (selected) scheme.primary else scheme.surfaceContainerHigh, label = "pc")
    val corner by androidx.compose.animation.core.animateDpAsState(if (selected) 14.dp else 22.dp, label = "pcr")
    Row(
        Modifier.clip(RoundedCornerShape(corner)).background(bg)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon) { Icon(Icons.Rounded.Save, null, Modifier.size(18.dp), tint = scheme.primary); Spacer(Modifier.width(6.dp)) }
        if (custom && !selected) { Box(Modifier.size(6.dp).clip(CircleShape).background(scheme.tertiary)); Spacer(Modifier.width(6.dp)) }
        Text(name, style = MaterialTheme.typography.labelLarge, color = if (selected) scheme.onPrimary else scheme.onSurface)
    }
}

@Composable
private fun RoundIcon(icon: androidx.compose.ui.graphics.vector.ImageVector, desc: String, enabled: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier.size(40.dp).clip(CircleShape).background(scheme.secondaryContainer.copy(alpha = if (enabled) 1f else 0.4f))
            .bouncyClick(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, desc, tint = scheme.onSecondaryContainer.copy(alpha = if (enabled) 1f else 0.4f)) }
}

@Composable
private fun EqLabel(text: String) {
    Text(
        text.uppercase(), style = MaterialTheme.typography.labelLarge, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 28.dp, top = 16.dp, bottom = 8.dp),
    )
}

@Suppress("unused") private val keepAbs = abs(0f)
