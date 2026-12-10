package app.encore.ui.components

import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.graphics.shapes.Morph
import app.encore.audio.OutputMode
import app.encore.audio.OutputStatus
import app.encore.ui.theme.MonoLabel
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

fun formatTime(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600
    return if (h > 0) "%d:%02d:%02d".format(h, (s % 3600) / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/** Seek bar whose played part is a travelling wave while music plays, and flattens when paused. */
@Composable
fun WavySeekBar(
    progress: () -> Float,
    playing: Boolean,
    onSeek: (Float) -> Unit,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    track: Color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f),
) {
    val amp by animateFloatAsState(if (playing) 1f else 0f, spring(dampingRatio = 0.5f, stiffness = 120f), label = "amp")
    val phase by rememberInfiniteTransition(label = "wave").animateFloat(
        0f, 2 * PI.toFloat(), infiniteRepeatable(tween(1400, easing = LinearEasing)), label = "phase",
    )
    var dragging by remember { mutableStateOf(false) }
    var dragPos by remember { mutableFloatStateOf(0f) }
    val thumbH by animateFloatAsState(if (dragging) 1.5f else 1f, spring(0.4f, 400f), label = "thumb")
    val view = LocalView.current
    Canvas(
        modifier
            .fillMaxWidth()
            .height(40.dp)
            .pointerInput(Unit) {
                detectTapGestures { o ->
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    onSeek((o.x / size.width).coerceIn(0f, 1f))
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { o -> dragging = true; dragPos = (o.x / size.width).coerceIn(0f, 1f) },
                    onDragEnd = { dragging = false; onSeek(dragPos) },
                    onDragCancel = { dragging = false },
                ) { ch, _ -> dragPos = (ch.position.x / size.width).coerceIn(0f, 1f) }
            },
    ) {
        val p = if (dragging) dragPos else progress().coerceIn(0f, 1f)
        val mid = size.height / 2
        val x = p * size.width
        val gap = 10.dp.toPx()
        val sw = 5.dp.toPx()
        // Remaining track.
        if (x + gap < size.width) {
            drawLine(track, Offset(x + gap, mid), Offset(size.width, mid), sw, StrokeCap.Round)
        }
        // Played wave.
        val end = (x - gap).coerceAtLeast(0f)
        if (end > 0f) {
            val path = Path()
            val wl = 30.dp.toPx()
            val a = 4.dp.toPx() * amp
            var px = 0f
            path.moveTo(0f, mid + sin(phase) * a)
            while (px < end) {
                px = (px + 2f).coerceAtMost(end)
                // Fade the amplitude in at the start so it doesn't look clipped.
                val fade = (px / (wl * 0.75f)).coerceAtMost(1f)
                path.lineTo(px, mid + sin(px / wl * 2 * PI.toFloat() - phase) * a * fade)
            }
            drawPath(path, color, style = Stroke(sw, cap = StrokeCap.Round))
        }
        // Thumb: a vertical pill.
        val th = 22.dp.toPx() * thumbH
        drawLine(color, Offset(x, mid - th / 2), Offset(x, mid + th / 2), 5.dp.toPx(), StrokeCap.Round)
    }
}

/** Play/pause button whose container morphs between a squircle (paused) and a flower (playing). */
@Composable
fun MorphPlayButton(playing: Boolean, size: Dp, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val morph = remember { Morph(MaterialShapes.Cookie4Sided, MaterialShapes.Cookie9Sided) }
    val t by animateFloatAsState(if (playing) 1f else 0f, spring(0.5f, 220f), label = "playmorph")
    val spin by rememberInfiniteTransition(label = "spin").animateFloat(
        0f, 360f, infiniteRepeatable(tween(12000, easing = LinearEasing)), label = "rot",
    )
    val rot = if (playing) spin else 0f
    Box(
        modifier
            .size(size)
            .bouncyClick(pressedScale = 0.82f, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .clip(MorphShape(morph, t, rot))
                .background(MaterialTheme.colorScheme.primary),
        )
        AnimatedContent(
            playing,
            transitionSpec = {
                (scaleIn(spring(0.45f, 500f), initialScale = 0.4f) + fadeIn()) togetherWith
                    (scaleOut(targetScale = 0.4f) + fadeOut())
            },
            label = "playicon",
        ) { p ->
            Icon(
                if (p) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (p) "Pause" else "Play",
                tint = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.size(size * 0.45f),
            )
        }
    }
}

/** Heart with a burst of particles when you favourite something. */
@Composable
fun HeartButton(fav: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier, size: Dp = 48.dp, tint: Color = MaterialTheme.colorScheme.primary) {
    val burst = remember { Animatable(1f) }
    val pop = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    Box(
        modifier.size(size).bouncyClick(haptic = false) {
            if (!fav) {
                view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                scope.launch { burst.snapTo(0f); burst.animateTo(1f, tween(650)) }
                scope.launch { pop.snapTo(0.4f); pop.animateTo(1f, spring(0.3f, 500f)) }
            } else view.performHapticFeedback(HapticFeedbackConstants.REJECT)
            onToggle()
        },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val b = burst.value
            if (b < 1f) {
                val r = this.size.minDimension / 2
                for (i in 0 until 10) {
                    val ang = i / 10f * 2 * PI.toFloat()
                    val d = r * (0.4f + b * 0.9f)
                    val col = if (i % 2 == 0) tint else Color(0xFFFF7AB6)
                    drawCircle(col.copy(alpha = 1f - b), r * 0.12f * (1f - b * 0.6f), Offset(center.x + cos(ang) * d, center.y + sin(ang) * d))
                }
                drawCircle(tint.copy(alpha = (1f - b) * 0.5f), r * (0.3f + b), center, style = Stroke(3.dp.toPx() * (1f - b)))
            }
        }
        Icon(
            if (fav) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
            if (fav) "Remove from favourites" else "Add to favourites",
            tint = if (fav) tint else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(size * 0.55f).graphicsLayer { scaleX = pop.value; scaleY = pop.value },
        )
    }
}

/** Three bouncing bars marking the track that is playing. */
@Composable
fun EqBars(playing: Boolean, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary) {
    val inf = rememberInfiniteTransition(label = "eq")
    val a by inf.animateFloat(0.2f, 1f, infiniteRepeatable(tween(420), RepeatMode.Reverse), label = "a")
    val b by inf.animateFloat(1f, 0.3f, infiniteRepeatable(tween(530), RepeatMode.Reverse), label = "b")
    val c by inf.animateFloat(0.4f, 0.9f, infiniteRepeatable(tween(360), RepeatMode.Reverse), label = "c")
    Canvas(modifier.size(18.dp)) {
        val w = size.width / 5
        val hs = if (playing) listOf(a, b, c) else listOf(0.3f, 0.5f, 0.3f)
        hs.forEachIndexed { i, h ->
            val x = w * (i * 2) + w / 2
            drawLine(color, Offset(x, size.height), Offset(x, size.height * (1 - h)), w, StrokeCap.Round)
        }
    }
}

@Composable
fun QualityBadge(text: String, hi: Boolean, modifier: Modifier = Modifier) {
    val bg = if (hi) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest
    val fg = if (hi) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
    Text(
        text, style = MonoLabel, color = fg,
        modifier = modifier.clip(RoundedCornerShape(6.dp)).background(bg).padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

/** Source → output → device, with signal dots flowing along the line when bit-perfect. */
@Composable
fun AudioPathCard(status: OutputStatus?, codec: String, modifier: Modifier = Modifier, processed: String? = null) {
    val direct = status?.mode == OutputMode.Direct
    val eq = processed != null
    val bp = (status?.mode == OutputMode.BitPerfect || direct) && !eq
    val flow by rememberInfiniteTransition(label = "flow").animateFloat(
        0f, 1f, infiniteRepeatable(tween(1300, easing = LinearEasing)), label = "f",
    )
    val accent = if (bp) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.outline
    Column(
        modifier
            .clip(RoundedCornerShape(28.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(20.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(12.dp).clip(PolygonShape(MaterialShapes.Sunny)).background(accent),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                when {
                    eq && direct -> "$processed · ENCORE USB DRIVER"; eq && status?.mode == OutputMode.BitPerfect -> "$processed · ANDROID DIRECT"
                    eq -> "$processed · SYSTEM MIXER"; direct -> "BIT-PERFECT · ENCORE USB DRIVER"; bp -> "BIT-PERFECT · ANDROID"; else -> "SYSTEM MIXER"
                },
                style = MonoLabel.copy(fontSize = 13.sp), color = accent,
            )
        }
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            PathNode("FILE", "$codec\n${status?.source?.label ?: "—"}")
            PathNode("STREAM", status?.stream ?: "—")
            PathNode("OUTPUT", status?.device ?: "—")
        }
        Canvas(Modifier.fillMaxWidth().height(14.dp)) {
            val y = size.height / 2
            drawLine(accent.copy(alpha = 0.35f), Offset(0f, y), Offset(size.width, y), 3.dp.toPx(), StrokeCap.Round)
            if (bp) for (k in 0 until 6) {
                val x = ((flow + k / 6f) % 1f) * size.width
                drawCircle(accent, 3.5.dp.toPx(), Offset(x, y))
            }
        }
        val note = status?.note
        if (note != null) {
            Spacer(Modifier.height(8.dp))
            Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else if (bp) {
            Spacer(Modifier.height(8.dp))
            Text(
                if (direct) "Encore drives your DAC itself: samples go out over USB untouched, with no Android mixer, resampler or volume in the way. Volume is set on the DAC's own hardware control."
                else "Samples reach your DAC untouched: no resampling, no mixing, no volume. Set the volume on your DAC.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PathNode(label: String, value: String) {
    Column(Modifier.width(100.dp)) {
        Text(label, style = MonoLabel, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, maxLines = 3)
    }
}

/**
 * Slowly drifting, morphing blobs, melted into a mesh gradient by a heavy blur and dusted with film
 * grain. [energy] swells them with the bass; [beat] flashes them on kicks.
 */
@Composable
fun BlobBackdrop(
    colors: List<Color>,
    modifier: Modifier = Modifier,
    energy: () -> Float = { 0f },
    beat: () -> Float = { 0f },
    base: Color = Color.Transparent,
) {
    val inf = rememberInfiniteTransition(label = "blobs")
    val t by inf.animateFloat(0f, 1f, infiniteRepeatable(tween(28000, easing = LinearEasing)), label = "t")
    val morphs = remember {
        listOf(
            Morph(MaterialShapes.Cookie9Sided, MaterialShapes.Clover4Leaf),
            Morph(MaterialShapes.SoftBurst, MaterialShapes.Puffy),
            Morph(MaterialShapes.Flower, MaterialShapes.Cookie6Sided),
            Morph(MaterialShapes.Pill, MaterialShapes.Sunny),
        )
    }
    val canBlur = Build.VERSION.SDK_INT >= 31
    Box(modifier) {
        Box(
            Modifier
                .fillMaxSize()
                .then(if (canBlur) Modifier.blur(64.dp, BlurredEdgeTreatment.Unbounded) else Modifier),
        ) {
            morphs.forEachIndexed { i, m ->
                val ph = (t + i / morphs.size.toFloat()) % 1f
                val ang = ph * 2 * PI.toFloat()
                val prog = (sin(ang * 2) + 1) / 2
                val col = colors[i % colors.size]
                Box(
                    Modifier
                        .fillMaxSize(0.8f)
                        .graphicsLayer {
                            val e = energy(); val b = beat()
                            translationX = cos(ang + i * 1.7f) * size.width * 0.38f + size.width * ((i % 3) - 1) * 0.22f
                            translationY = sin(ang * 1.3f + i) * size.height * 0.3f + (if (i == 3) size.height * 0.35f else 0f)
                            val k = 1f + e * 0.45f + b * 0.12f
                            scaleX = k; scaleY = k
                            alpha = (0.75f + b * 0.25f).coerceAtMost(1f)
                        }
                        .then(
                            if (canBlur) Modifier.clip(MorphShape(m, prog, ph * 360f)).background(col)
                            else Modifier.background(Brush.radialGradient(listOf(col, Color.Transparent))),
                        ),
                )
            }
        }
        // Wash: keeps the bottom calm and readable.
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(0f to Color.Transparent, 0.55f to base.copy(alpha = base.alpha * 0.35f), 1f to base.copy(alpha = base.alpha * 0.85f)),
            ),
        )
        Grain(Modifier.fillMaxSize())
    }
}

private val grainBitmap: ImageBitmap by lazy {
    val sz = 160
    val px = IntArray(sz * sz) {
        val v = Random.nextInt(256)
        val a = 10 + Random.nextInt(34)
        (a shl 24) or (v shl 16) or (v shl 8) or v
    }
    android.graphics.Bitmap.createBitmap(px, sz, sz, android.graphics.Bitmap.Config.ARGB_8888).asImageBitmap()
}

/** Static film grain. */
@Composable
fun Grain(modifier: Modifier = Modifier, alpha: Float = 0.55f) {
    val brush = remember { ShaderBrush(ImageShader(grainBitmap, TileMode.Repeated, TileMode.Repeated)) }
    Canvas(modifier) { drawRect(brush, alpha = alpha, blendMode = BlendMode.Overlay) }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text, style = MaterialTheme.typography.headlineSmall,
        modifier = modifier.padding(horizontal = 20.dp, vertical = 8.dp),
    )
}

@Composable
fun Pill(text: String, modifier: Modifier = Modifier, bg: Color = MaterialTheme.colorScheme.secondaryContainer, fg: Color = MaterialTheme.colorScheme.onSecondaryContainer) {
    Text(
        text, style = MaterialTheme.typography.labelMedium, color = fg,
        modifier = modifier.clip(CircleShape).background(bg).padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

/** What Encore's own processing is doing to the sound, for the signal path; null when nothing. */
fun processingLabel(s: app.encore.audio.PlayerState): String? {
    val parts = buildList {
        if (s.eq) add("EQ")
        if (s.speed != 1f) add("SPEED")
        if (s.transpose != 0) add("TRANSPOSE")
        if (!s.normHardware && kotlin.math.abs(s.normDb) >= 0.05f) add("NORMALIZED")
    }
    return when (parts.size) {
        0 -> null
        1 -> if (parts[0] == "NORMALIZED") "NORMALIZED" else parts[0] + " ON"
        else -> parts.joinToString(" + ")
    }
}
