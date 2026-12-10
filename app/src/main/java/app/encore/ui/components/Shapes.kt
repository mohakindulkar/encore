package app.encore.ui.components

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.graphics.shapes.Cubic
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import kotlin.math.cos
import kotlin.math.sin

/** The playful shape set used across the app. */
val FunShapes: List<RoundedPolygon> by lazy {
    listOf(
        MaterialShapes.Cookie9Sided, MaterialShapes.Clover4Leaf, MaterialShapes.Sunny,
        MaterialShapes.Cookie6Sided, MaterialShapes.SoftBurst, MaterialShapes.Flower,
        MaterialShapes.Puffy, MaterialShapes.Pentagon, MaterialShapes.Gem, MaterialShapes.Arch,
        MaterialShapes.Clover8Leaf, MaterialShapes.Cookie12Sided, MaterialShapes.Ghostish,
        MaterialShapes.PuffyDiamond, MaterialShapes.Bun, MaterialShapes.Cookie4Sided,
        MaterialShapes.SoftBoom, MaterialShapes.Fan, MaterialShapes.VerySunny, MaterialShapes.Oval,
    )
}

fun funShape(i: Int): RoundedPolygon = FunShapes[((i % FunShapes.size) + FunShapes.size) % FunShapes.size]

private fun cubicsToPath(cubics: List<Cubic>, size: Size, bounds: FloatArray, rotationDeg: Float, scale: Float): Path {
    val path = Path()
    val bw = (bounds[2] - bounds[0]).coerceAtLeast(1e-4f)
    val bh = (bounds[3] - bounds[1]).coerceAtLeast(1e-4f)
    val cx = (bounds[0] + bounds[2]) / 2f
    val cy = (bounds[1] + bounds[3]) / 2f
    val rad = Math.toRadians(rotationDeg.toDouble())
    val c = cos(rad).toFloat()
    val s = sin(rad).toFloat()
    val sx = size.width / bw * scale
    val sy = size.height / bh * scale
    fun tx(x: Float, y: Float): Float = ((x - cx) * c - (y - cy) * s) * sx + size.width / 2f
    fun ty(x: Float, y: Float): Float = ((x - cx) * s + (y - cy) * c) * sy + size.height / 2f
    cubics.forEachIndexed { i, k ->
        if (i == 0) path.moveTo(tx(k.anchor0X, k.anchor0Y), ty(k.anchor0X, k.anchor0Y))
        path.cubicTo(
            tx(k.control0X, k.control0Y), ty(k.control0X, k.control0Y),
            tx(k.control1X, k.control1Y), ty(k.control1X, k.control1Y),
            tx(k.anchor1X, k.anchor1Y), ty(k.anchor1X, k.anchor1Y),
        )
    }
    path.close()
    return path
}

/** A shape from a polygon, optionally rotated and scaled (stretched to fill the box). */
class PolygonShape(
    private val polygon: RoundedPolygon,
    private val rotation: Float = 0f,
    private val scale: Float = 1f,
) : Shape {
    private val bounds = polygon.calculateMaxBounds()
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Generic(cubicsToPath(polygon.cubics, size, bounds, rotation, scale))

    override fun equals(other: Any?) = other is PolygonShape && other.polygon === polygon &&
        other.rotation == rotation && other.scale == scale
    override fun hashCode() = polygon.hashCode() * 31 + rotation.hashCode() * 7 + scale.hashCode()
}

/** A shape partway through morphing between two polygons. */
class MorphShape(
    private val morph: Morph,
    private val progress: Float,
    private val rotation: Float = 0f,
    private val scale: Float = 1f,
) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val bounds = morph.calculateMaxBounds()
        return Outline.Generic(cubicsToPath(morph.asCubics(progress), size, bounds, rotation, scale))
    }
}

/** Springy press: shrinks while held, overshoots back, with a light haptic tick. */
fun Modifier.bouncyClick(
    enabled: Boolean = true,
    pressedScale: Float = 0.88f,
    haptic: Boolean = true,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
): Modifier = composed {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val view = LocalView.current
    val s by animateFloatAsState(
        if (pressed) pressedScale else 1f,
        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "press",
    )
    this
        .graphicsLayer { scaleX = s; scaleY = s }
        .combinedClickable(
            interactionSource = src,
            indication = ripple(bounded = false),
            enabled = enabled,
            onLongClick = onLongClick,
            onClick = {
                if (haptic) view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                onClick()
            },
        )
}

/** Plain springy press without ripple, for cards. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
fun Modifier.pressScale(onLongClick: (() -> Unit)? = null, onClick: () -> Unit): Modifier = composed {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val s by animateFloatAsState(
        if (pressed) 0.94f else 1f,
        spring(dampingRatio = 0.45f, stiffness = Spring.StiffnessMediumLow),
        label = "press",
    )
    val view = LocalView.current
    this.graphicsLayer { scaleX = s; scaleY = s }.combinedClickable(
        src, null, onClick = onClick,
        onLongClick = onLongClick?.let { l -> { view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); l() } },
    )
}
