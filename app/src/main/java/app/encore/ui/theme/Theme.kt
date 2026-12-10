package app.encore.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.graphics.ColorUtils
import app.encore.R

val CalSans = FontFamily(Font(R.font.cal_sans))

val DefaultSeed = Color(0xFF8B6CFF)

private fun tone(h: Float, s: Float, l: Float): Color =
    Color(ColorUtils.HSLToColor(floatArrayOf(((h % 360f) + 360f) % 360f, s.coerceIn(0f, 1f), l.coerceIn(0f, 1f))))

/** A dark Material scheme grown from one seed colour (usually picked from the album cover). */
fun schemeFromSeed(seed: Color): ColorScheme {
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(seed.toArgb(), hsl)
    val h = hsl[0]
    val s = hsl[1].coerceIn(0.35f, 0.95f)
    val ns = (s * 0.22f).coerceAtMost(0.18f)
    return darkColorScheme(
        primary = tone(h, s, 0.78f),
        onPrimary = tone(h, s, 0.14f),
        primaryContainer = tone(h, s * 0.75f, 0.32f),
        onPrimaryContainer = tone(h, s, 0.92f),
        inversePrimary = tone(h, s, 0.40f),
        secondary = tone(h + 15f, s * 0.45f, 0.76f),
        onSecondary = tone(h, s * 0.4f, 0.16f),
        secondaryContainer = tone(h + 15f, s * 0.35f, 0.25f),
        onSecondaryContainer = tone(h + 15f, s * 0.45f, 0.90f),
        tertiary = tone(h + 70f, s * 0.7f, 0.78f),
        onTertiary = tone(h + 70f, s, 0.15f),
        tertiaryContainer = tone(h + 70f, s * 0.55f, 0.30f),
        onTertiaryContainer = tone(h + 70f, s, 0.92f),
        background = tone(h, ns, 0.055f),
        onBackground = tone(h, ns, 0.93f),
        surface = tone(h, ns, 0.055f),
        onSurface = tone(h, ns, 0.93f),
        surfaceVariant = tone(h, ns * 1.4f, 0.22f),
        onSurfaceVariant = tone(h, ns * 1.4f, 0.76f),
        surfaceTint = tone(h, s, 0.78f),
        inverseSurface = tone(h, ns, 0.90f),
        inverseOnSurface = tone(h, ns, 0.15f),
        outline = tone(h, ns, 0.46f),
        outlineVariant = tone(h, ns, 0.28f),
        surfaceBright = tone(h, ns, 0.22f),
        surfaceDim = tone(h, ns, 0.055f),
        surfaceContainerLowest = tone(h, ns, 0.035f),
        surfaceContainerLow = tone(h, ns, 0.085f),
        surfaceContainer = tone(h, ns, 0.11f),
        surfaceContainerHigh = tone(h, ns, 0.15f),
        surfaceContainerHighest = tone(h, ns, 0.19f),
    )
}

@Composable
private fun ColorScheme.animated(): ColorScheme {
    val spec = tween<Color>(durationMillis = 900)
    @Composable fun a(c: Color) = animateColorAsState(c, spec, label = "scheme").value
    return copy(
        primary = a(primary), onPrimary = a(onPrimary), primaryContainer = a(primaryContainer),
        onPrimaryContainer = a(onPrimaryContainer), secondary = a(secondary),
        secondaryContainer = a(secondaryContainer), onSecondaryContainer = a(onSecondaryContainer),
        tertiary = a(tertiary), tertiaryContainer = a(tertiaryContainer), onTertiaryContainer = a(onTertiaryContainer),
        background = a(background), surface = a(surface), surfaceVariant = a(surfaceVariant),
        onSurfaceVariant = a(onSurfaceVariant), surfaceContainerLowest = a(surfaceContainerLowest),
        surfaceContainerLow = a(surfaceContainerLow), surfaceContainer = a(surfaceContainer),
        surfaceContainerHigh = a(surfaceContainerHigh), surfaceContainerHighest = a(surfaceContainerHighest),
        outlineVariant = a(outlineVariant), inversePrimary = a(inversePrimary),
    )
}

private val base = Typography()

val EncoreType = Typography(
    displayLarge = base.displayLarge.copy(fontFamily = CalSans, letterSpacing = (-1).sp),
    displayMedium = base.displayMedium.copy(fontFamily = CalSans, letterSpacing = (-0.5).sp),
    displaySmall = base.displaySmall.copy(fontFamily = CalSans),
    headlineLarge = base.headlineLarge.copy(fontFamily = CalSans),
    headlineMedium = base.headlineMedium.copy(fontFamily = CalSans),
    headlineSmall = base.headlineSmall.copy(fontFamily = CalSans),
    titleLarge = base.titleLarge.copy(fontWeight = FontWeight.Bold),
    titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
    titleSmall = base.titleSmall.copy(fontWeight = FontWeight.SemiBold),
    labelLarge = base.labelLarge.copy(fontWeight = FontWeight.SemiBold),
)

val MonoLabel = TextStyle(fontWeight = FontWeight.Bold, fontSize = 11.sp, letterSpacing = 0.6.sp)

@Composable
fun EncoreTheme(seed: Color, content: @Composable () -> Unit) {
    val scheme = remember(seed) { schemeFromSeed(seed) }.animated()
    MaterialExpressiveTheme(
        colorScheme = scheme,
        motionScheme = MotionScheme.expressive(),
        typography = EncoreType,
        content = content,
    )
}
