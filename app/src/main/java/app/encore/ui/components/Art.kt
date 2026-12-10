package app.encore.ui.components

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.palette.graphics.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs

/** Loads album covers from disk with a memory cache, and picks their accent colours. */
object ArtCache {
    private val cache = object : LruCache<String, ImageBitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }
    private val colors = HashMap<String, Color>()

    fun peek(path: String, size: Int) = cache.get("$path@$size")

    suspend fun load(path: String, size: Int): ImageBitmap? {
        val key = "$path@$size"
        cache.get(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            runCatching {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(path, o)
                var s = 1
                while (o.outWidth / (s * 2) >= size) s *= 2
                BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = s })?.asImageBitmap()
            }.getOrNull()?.also { cache.put(key, it) }
        }
    }

    /** A vivid colour from the cover, nudged so it works as a theme seed. */
    suspend fun seed(path: String): Color? {
        synchronized(colors) { colors[path] }?.let { return it }
        return withContext(Dispatchers.IO) {
            val bmp = runCatching {
                BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = 8 })
            }.getOrNull() ?: return@withContext null
            val p = Palette.from(bmp).maximumColorCount(16).generate()
            val sw = listOfNotNull(p.vibrantSwatch, p.lightVibrantSwatch, p.darkVibrantSwatch, p.mutedSwatch, p.dominantSwatch)
                .maxByOrNull { it.population * (0.3f + it.hsl[1]) }
            bmp.recycle()
            sw?.let { Color(it.rgb) }?.also { synchronized(colors) { colors[path] = it } }
        }
    }
}

/** Stable placeholder colours per name, so covers without art still look intentional. */
fun placeholderBrush(key: String): Brush {
    val h = (abs(key.hashCode()) % 360).toFloat()
    val a = Color.hsl(h, 0.55f, 0.42f)
    val b = Color.hsl((h + 50) % 360, 0.6f, 0.22f)
    return Brush.linearGradient(listOf(a, b))
}

@Composable
fun ArtImage(
    path: String?,
    modifier: Modifier = Modifier,
    shape: Shape = RectangleShape,
    size: Int = 512,
    placeholderKey: String = path ?: "",
) {
    // produceState keeps its last value when the key changes: always replace it for the new path
    // (from memory if cached, else after loading; the old cover stays up meanwhile).
    val bmp by produceState(path?.let { ArtCache.peek(it, size) }, path, size) {
        value = if (path == null) null else ArtCache.peek(path, size) ?: ArtCache.load(path, size)
    }
    Box(modifier.clip(shape)) {
        Crossfade(bmp, animationSpec = tween(350), label = "art") { b ->
            if (b != null) {
                Image(b, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            } else {
                Box(Modifier.fillMaxSize().background(placeholderBrush(placeholderKey)), contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Rounded.MusicNote, null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.55f),
                        modifier = Modifier.fillMaxWidth(0.35f),
                    )
                }
            }
        }
    }
}
