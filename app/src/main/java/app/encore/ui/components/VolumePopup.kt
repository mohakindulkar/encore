package app.encore.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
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
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeMute
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.encore.EncoreApp
import app.encore.ui.theme.MonoLabel
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Encore's own volume panel. While Encore's USB driver drives the DAC, the volume keys change
 * Encore's volume (Android's volume panel doesn't apply), and this shows it: a squishy pill on the
 * right edge with a liquid fill. Drag it to set the volume.
 */
@Composable
fun VolumePopup(modifier: Modifier = Modifier) {
    val app = EncoreApp.instance
    val events by app.engine.volumeEvents.collectAsState()
    val s by app.engine.state.collectAsState()
    var visible by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    val squish = remember { Animatable(1f) }

    LaunchedEffect(events) {
        if (events == 0L) return@LaunchedEffect
        visible = true
        squish.snapTo(1.12f)
        squish.animateTo(1f, spring(0.35f, 500f))
    }
    LaunchedEffect(events, dragging) {
        if (dragging) return@LaunchedEffect
        delay(1800)
        visible = false
    }

    Box(modifier.fillMaxSize(), contentAlignment = Alignment.CenterEnd) {
        AnimatedVisibility(
            visible,
            enter = slideInHorizontally(spring(0.6f, 380f)) { it } + scaleIn(spring(0.5f, 300f), 0.6f) + fadeIn(),
            exit = slideOutHorizontally(tween(260)) { it } + scaleOut(tween(260), 0.8f) + fadeOut(tween(200)),
            modifier = Modifier.padding(end = 14.dp),
        ) {
            VolumePill(s.volume, squish.value, s.output?.hardwareVolume == true, onDrag = { dragging = it }) { v ->
                app.engine.setVolume(v); app.engine.showVolume()
            }
        }
    }
}

@Composable
private fun VolumePill(volume: Float, squish: Float, hardware: Boolean, onDrag: (Boolean) -> Unit, onSet: (Float) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val fill by animateFloatAsState(volume, spring(0.55f, 420f), label = "vol")
    val wave by rememberInfiniteTransition(label = "wave").animateFloat(
        0f, 1f, infiniteRepeatable(tween(1600, easing = LinearEasing)), label = "w",
    )
    val pct = (volume * 100).roundToInt()
    val h = 260.dp
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Percentage bubble: a cookie that pops on every change.
        Box(
            Modifier.size(56.dp).graphicsLayer { scaleX = squish; scaleY = squish; rotationZ = (squish - 1f) * 120f }
                .shadow(10.dp, PolygonShape(MaterialShapes.Cookie9Sided))
                .clip(PolygonShape(MaterialShapes.Cookie9Sided))
                .background(scheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            AnimatedContent(pct, transitionSpec = {
                val up = targetState > initialState
                (androidx.compose.animation.slideInVertically { if (up) it else -it } + fadeIn()) togetherWith
                    (androidx.compose.animation.slideOutVertically { if (up) -it else it } + fadeOut())
            }, label = "pct") { p ->
                Text("$p", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Black, color = scheme.onPrimaryContainer)
            }
        }
        Box(
            Modifier.width(76.dp).height(h)
                .graphicsLayer { scaleX = 1f + (squish - 1f) * 0.6f; scaleY = 1f - (squish - 1f) * 0.25f }
                .shadow(18.dp, RoundedCornerShape(38.dp))
                .clip(RoundedCornerShape(38.dp))
                .background(scheme.surfaceContainerHighest)
                .pointerInput(Unit) {
                    fun set(y: Float) = onSet((1f - y / size.height).coerceIn(0f, 1f))
                    detectVerticalDragGestures(
                        onDragStart = { onDrag(true); set(it.y) },
                        onDragEnd = { onDrag(false) }, onDragCancel = { onDrag(false) },
                    ) { ch, _ -> ch.consume(); set(ch.position.y) }
                },
        ) {
            // Liquid fill with a moving wavy top.
            Canvas(Modifier.fillMaxSize()) {
                val w = size.width; val hh = size.height
                val top = hh * (1f - fill)
                val amp = if (fill in 0.02f..0.98f) 6.dp.toPx() else 0f
                val p = Path().apply {
                    moveTo(0f, hh)
                    lineTo(0f, top)
                    val n = 24
                    for (i in 0..n) {
                        val x = w * i / n
                        lineTo(x, top + amp * sin(2 * PI * (i / n.toFloat() + wave)).toFloat())
                    }
                    lineTo(w, hh); close()
                }
                drawPath(p, Brush.verticalGradient(listOf(scheme.primary, scheme.tertiary), top - amp, hh))
                // Glossy highlight along the left edge.
                drawLine(scheme.onPrimary.copy(alpha = 0.18f), Offset(w * 0.22f, top + 14.dp.toPx()), Offset(w * 0.22f, hh - 14.dp.toPx()),
                    5.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round)
            }
            val icon = when {
                volume <= 0.001f -> Icons.AutoMirrored.Rounded.VolumeOff
                volume < 0.34f -> Icons.AutoMirrored.Rounded.VolumeMute
                volume < 0.67f -> Icons.AutoMirrored.Rounded.VolumeDown
                else -> Icons.AutoMirrored.Rounded.VolumeUp
            }
            AnimatedContent(icon, Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp),
                transitionSpec = { (scaleIn(spring(0.4f, 500f)) + fadeIn()) togetherWith (scaleOut() + fadeOut()) }, label = "icon") { ic ->
                Icon(ic, "Volume", Modifier.size(30.dp), tint = if (fill > 0.12f) scheme.onPrimary else scheme.onSurface)
            }
        }
        Text(
            if (hardware) "DAC VOLUME" else "ENCORE", style = MonoLabel,
            color = scheme.onSurface,
            modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(scheme.surfaceContainerHighest.copy(alpha = 0.85f)).padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}
