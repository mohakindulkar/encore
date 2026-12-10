package app.encore.ui.screens

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Casino
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.carousel.HorizontalMultiBrowseCarousel
import androidx.compose.material3.carousel.rememberCarouselState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.encore.EncoreApp
import app.encore.library.SmartList
import app.encore.ui.Dest
import app.encore.ui.LocalNav
import app.encore.ui.components.AlbumCard
import app.encore.ui.components.PlayDot
import app.encore.ui.components.ArtImage
import app.encore.ui.components.ArtistRow
import app.encore.ui.components.PolygonShape
import app.encore.ui.components.SectionTitle
import app.encore.ui.components.TrackRow
import app.encore.ui.components.bouncyClick
import app.encore.ui.components.funShape
import app.encore.ui.components.pressScale
import java.util.Calendar

val BottomSpace = 190.dp

@Composable
fun HomeScreen() {
    val app = EncoreApp.instance
    val nav = LocalNav.current
    val lib by app.library.data.collectAsState()
    val stats by app.library.stats.collectAsState()
    val settings by app.library.settings.collectAsState()
    val smart = remember(lib, stats) { app.library.smartLists(lib, stats) }
    var roll by rememberSaveable { mutableIntStateOf(0) }
    val spin = remember(lib, roll) {
        val day = Calendar.getInstance().get(Calendar.DAY_OF_YEAR)
        lib.albums.shuffled(java.util.Random(day * 31L + roll)).take(12)
    }
    val fresh = remember(lib) { lib.albums.sortedByDescending { it.added }.take(14) }
    val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    val greet = when (hour) { in 5..11 -> "Good morning"; in 12..16 -> "Good afternoon"; in 17..21 -> "Good evening"; else -> "Late night" }
    val first = settings.name.substringBefore(' ').ifBlank { "there" }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = BottomSpace)) {
        item {
            Column(Modifier.statusBarsPadding().padding(start = 20.dp, end = 20.dp, top = 20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(greet, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(first, style = MaterialTheme.typography.displayMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    val spinAvatar by rememberInfiniteTransition(label = "av").animateFloat(
                        0f, 360f, infiniteRepeatable(tween(20000, easing = LinearEasing)), label = "r",
                    )
                    Box(
                        Modifier
                            .size(56.dp)
                            .bouncyClick { nav.push(Dest.Settings) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier.fillMaxSize()
                                .clip(PolygonShape(funShape(0), rotation = spinAvatar))
                                .background(Brush.linearGradient(listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.tertiary))),
                        )
                        Text(
                            first.take(1).uppercase(), style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        val upd by EncoreApp.instance.updater.state.collectAsState()
                        if (upd is app.encore.Updater.State.Available) Box(
                            Modifier.align(Alignment.TopEnd).size(16.dp).clip(CircleShape)
                                .background(MaterialTheme.colorScheme.error),
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
                // Search pill
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(56.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .pressScale { nav.push(Dest.Search) }
                        .padding(horizontal = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(12.dp))
                    Text(
                        "Search ${lib.tracks.size} songs", color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
                Spacer(Modifier.height(12.dp))
                val hires = remember(lib) { lib.tracks.count { it.hiRes } }
                val gb = remember(lib) { lib.tracks.sumOf { it.size } / 1e9 }
                Text(
                    "${lib.albums.size} albums · ${lib.artists.size} artists · $hires hi-res · %.1f GB".format(gb),
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (smart.isNotEmpty()) {
            item { SectionTitle("Made for you", Modifier.padding(top = 20.dp)) }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    itemsIndexed(smart, key = { _, s -> s.kind.name }) { i, s -> SmartCard(s, i) }
                }
            }
        }

        if (spin.isNotEmpty()) {
            item {
                Row(Modifier.padding(top = 24.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    SectionTitle("Spin something", Modifier.weight(1f))
                    Box(
                        Modifier.size(44.dp).clip(PolygonShape(funShape(3))).background(MaterialTheme.colorScheme.tertiaryContainer)
                            .bouncyClick { roll++ },
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Rounded.Casino, "Reroll", tint = MaterialTheme.colorScheme.onTertiaryContainer) }
                }
            }
            item {
                val state = rememberCarouselState(0) { spin.size }
                HorizontalMultiBrowseCarousel(
                    state = state,
                    preferredItemWidth = 240.dp,
                    itemSpacing = 8.dp,
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    modifier = Modifier.fillMaxWidth().height(240.dp),
                ) { i ->
                    val a = spin[i]
                    Box(
                        Modifier
                            .fillMaxHeight()
                            .maskClip(MaterialTheme.shapes.extraLarge)
                            .pressScale(onLongClick = { nav.push(Dest.Album(a.key)) }) { nav.play(a.tracks) },
                    ) {
                        ArtImage(a.art, Modifier.fillMaxSize(), size = 600, placeholderKey = a.title)
                        Box(
                            Modifier.fillMaxSize().background(
                                Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.7f)), startY = 300f),
                            ),
                        )
                        Column(Modifier.align(Alignment.BottomStart).padding(14.dp)) {
                            Text(a.title, style = MaterialTheme.typography.titleMedium, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(a.artist, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.8f), maxLines = 1)
                        }
                        PlayDot(Modifier.align(Alignment.TopEnd).padding(12.dp))
                    }
                }
            }
        }

        if (fresh.isNotEmpty()) {
            item { SectionTitle("Fresh drops", Modifier.padding(top = 24.dp)) }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 14.dp)) {
                    items(fresh, key = { it.key }) { AlbumCard(it, width = 160.dp, playOnTap = true) }
                }
            }
        }

        item {
            Row(
                Modifier
                    .padding(20.dp)
                    .fillMaxWidth()
                    .height(88.dp)
                    .clip(RoundedCornerShape(32.dp))
                    .background(Brush.horizontalGradient(listOf(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.tertiaryContainer)))
                    .pressScale { nav.shuffle(lib.tracks) }
                    .padding(horizontal = 24.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Shuffle, null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
                Spacer(Modifier.width(16.dp))
                Column {
                    Text("Shuffle everything", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
                    Text("${lib.tracks.size} songs, random order", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.75f))
                }
            }
        }
    }
}

@Composable
fun SmartCard(s: SmartList, index: Int) {
    val nav = LocalNav.current
    val covers = remember(s) { s.tracks.mapNotNull { it.art }.distinct().take(4) }
    val shape = funShape(index * 3 + 1)
    val rot by rememberInfiniteTransition(label = "smart").animateFloat(
        0f, 360f, infiniteRepeatable(tween(30000 + index * 3000, easing = LinearEasing)), label = "r",
    )
    Column(Modifier.width(168.dp).pressScale(onLongClick = { nav.push(Dest.Smart(s.kind)) }) { nav.play(s.tracks) }) {
        Box(Modifier.size(168.dp), contentAlignment = Alignment.Center) {
            Box(
                Modifier.fillMaxSize()
                    .clip(PolygonShape(shape, rotation = rot))
                    .background(
                        Brush.linearGradient(
                            listOf(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.tertiaryContainer),
                        ),
                    ),
            ) {
                if (covers.isNotEmpty()) {
                    Column(Modifier.fillMaxSize().graphicsLayer { alpha = 0.9f }) {
                        for (r in 0 until 2) Row(Modifier.weight(1f)) {
                            for (c in 0 until 2) {
                                val p = covers.getOrNull((r * 2 + c) % covers.size)
                                ArtImage(p, Modifier.weight(1f).fillMaxHeight(), size = 200)
                            }
                        }
                    }
                }
            }
            Box(
                Modifier.align(Alignment.BottomEnd).padding(6.dp).size(44.dp)
                    .clip(CircleShape).background(MaterialTheme.colorScheme.primary)
                    .bouncyClick { nav.play(s.tracks) },
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Rounded.PlayArrow, "Play", tint = MaterialTheme.colorScheme.onPrimary) }
        }
        Spacer(Modifier.height(8.dp))
        Text(s.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(s.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

@Composable
fun TabHeader(title: String, subtitle: String) {
    Column(Modifier.statusBarsPadding().padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 8.dp)) {
        Text(title, style = MaterialTheme.typography.displayMedium)
        Text(subtitle, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun AlbumsScreen() {
    val app = EncoreApp.instance
    val lib by app.library.data.collectAsState()
    var sort by rememberSaveable { mutableIntStateOf(0) }
    val sorts = listOf("A–Z", "Artist", "Newest", "Recently added", "Hi-Res")
    val albums = remember(lib, sort) {
        when (sort) {
            1 -> lib.albums.sortedWith(compareBy({ it.artist.lowercase() }, { it.year }))
            2 -> lib.albums.sortedByDescending { it.year }
            3 -> lib.albums.sortedByDescending { it.added }
            4 -> lib.albums.filter { it.hiRes }
            else -> lib.albums
        }
    }
    LazyVerticalGrid(
        GridCells.Adaptive(160.dp),
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 10.dp, end = 10.dp, bottom = BottomSpace),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column {
                TabHeader("Albums", "${lib.albums.size} in your library")
                LazyRow(contentPadding = PaddingValues(horizontal = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(sorts) { i, s ->
                        FilterChip(selected = sort == i, onClick = { sort = i }, label = { Text(s) }, shape = CircleShape)
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
        items(albums, key = { it.key }) { a -> AlbumCard(a, Modifier.animateItem()) }
    }
}

@Composable
fun ArtistsScreen() {
    val app = EncoreApp.instance
    val lib by app.library.data.collectAsState()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = BottomSpace)) {
        item { TabHeader("Artists", "${lib.artists.size} artists") }
        itemsIndexed(lib.artists, key = { _, a -> a.name }) { i, a -> ArtistRow(a, i, Modifier.animateItem()) }
    }
}

@Composable
fun SongsScreen() {
    val app = EncoreApp.instance
    val nav = LocalNav.current
    val lib by app.library.data.collectAsState()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = BottomSpace)) {
        item { TabHeader("Songs", "${lib.tracks.size} songs") }
        item { PlayShuffleRow(onPlay = { nav.play(lib.songs) }, onShuffle = { nav.shuffle(lib.songs) }) }
        itemsIndexed(lib.songs, key = { _, t -> t.id }) { i, t ->
            TrackRow(t, onClick = { nav.play(lib.songs, i) })
        }
    }
}

/** Big Play pill + round Shuffle button, side by side. */
@Composable
fun PlayShuffleRow(onPlay: () -> Unit, onShuffle: () -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            Modifier
                .weight(1f)
                .height(60.dp)
                .clip(RoundedCornerShape(30.dp))
                .background(MaterialTheme.colorScheme.primary)
                .bouncyClick(pressedScale = 0.94f, onClick = onPlay),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.PlayArrow, null, tint = MaterialTheme.colorScheme.onPrimary)
            Spacer(Modifier.width(8.dp))
            Text("Play", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimary)
        }
        Row(
            Modifier
                .weight(1f)
                .height(60.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(MaterialTheme.colorScheme.secondaryContainer)
                .bouncyClick(pressedScale = 0.94f, onClick = onShuffle),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.Shuffle, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
            Spacer(Modifier.width(8.dp))
            Text("Shuffle", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
        }
    }
}

@Suppress("unused")
private fun Modifier.square() = this.aspectRatio(1f)
