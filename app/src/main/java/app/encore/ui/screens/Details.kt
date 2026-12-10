package app.encore.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.encore.EncoreApp
import app.encore.library.SmartKind
import app.encore.ui.Dest
import app.encore.ui.LocalNav
import app.encore.ui.components.AlbumCard
import app.encore.ui.components.ArtImage
import app.encore.ui.components.ArtistRow
import app.encore.ui.components.PolygonShape
import app.encore.ui.components.QualityBadge
import app.encore.ui.components.SectionTitle
import app.encore.ui.components.TrackRow
import app.encore.ui.components.bouncyClick
import app.encore.ui.components.formatTime
import app.encore.ui.components.funShape
import app.encore.ui.shared

@Composable
fun BackButton(modifier: Modifier = Modifier) {
    val nav = LocalNav.current
    Box(
        modifier
            .statusBarsPadding()
            .padding(12.dp)
            .size(48.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.85f))
            .bouncyClick { nav.pop() },
        contentAlignment = Alignment.Center,
    ) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
}

@Composable
fun AlbumScreen(key: String) {
    val app = EncoreApp.instance
    val nav = LocalNav.current
    val lib by app.library.data.collectAsState()
    val album = lib.albumByKey[key]
    if (album == null) { BackButton(); return }
    val list = rememberLazyListState()
    val collapse by remember { derivedStateOf { if (list.firstVisibleItemIndex > 0) 1f else (list.firstVisibleItemScrollOffset / 900f).coerceIn(0f, 1f) } }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(state = list, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = BottomSpace)) {
            item {
                Box(
                    Modifier.fillMaxWidth().background(
                        Brush.verticalGradient(listOf(MaterialTheme.colorScheme.primaryContainer, Color.Transparent)),
                    ),
                ) {
                    Column(Modifier.fillMaxWidth().statusBarsPadding().padding(top = 64.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        ArtImage(
                            album.art,
                            Modifier
                                .fillMaxWidth(0.78f)
                                .aspectRatio(1f)
                                .graphicsLayer {
                                    val s = 1f - collapse * 0.25f
                                    scaleX = s; scaleY = s
                                    translationY = collapse * 200f
                                    alpha = 1f - collapse * 0.6f
                                }
                                .shared("album-art-${album.key}"),
                            RoundedCornerShape(36.dp), size = 900, placeholderKey = album.title,
                        )
                        Spacer(Modifier.height(20.dp))
                        Text(
                            album.title, style = MaterialTheme.typography.headlineLarge, textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 24.dp),
                        )
                        Text(
                            album.artist, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.clip(CircleShape).clickable { nav.push(Dest.Artist(album.artist)) }.padding(8.dp),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            val bits = listOfNotNull(
                                album.year.takeIf { it > 0 }?.toString(),
                                "${album.tracks.size} songs",
                                formatTime(album.durationMs),
                            )
                            Text(bits.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            QualityBadge(album.quality.uppercase(), album.hiRes)
                        }
                    }
                }
            }
            item { PlayShuffleRow(onPlay = { nav.play(album.tracks) }, onShuffle = { nav.shuffle(album.tracks) }) }
            val multiDisc = album.tracks.map { it.discNo }.distinct().size > 1
            var lastDisc = -1
            album.tracks.forEachIndexed { i, t ->
                if (multiDisc && t.discNo != lastDisc) {
                    lastDisc = t.discNo
                    item(key = "disc-${t.discNo}") {
                        Text("Disc ${t.discNo}", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 24.dp, top = 16.dp, bottom = 4.dp))
                    }
                }
                item(key = t.id) {
                    TrackRow(t, onClick = { nav.play(album.tracks, i) }, number = t.trackNo.takeIf { it > 0 } ?: (i + 1), showArt = false)
                }
            }
            val more = lib.albums.filter { it.artist == album.artist && it.key != album.key }
            if (more.isNotEmpty()) {
                item { SectionTitle("More by ${album.artist}", Modifier.padding(top = 24.dp)) }
                item {
                    LazyRow(contentPadding = PaddingValues(horizontal = 14.dp)) { items(more, key = { it.key }) { AlbumCard(it, width = 150.dp) } }
                }
            }
        }
        BackButton()
    }
}

@Composable
fun ArtistScreen(name: String) {
    val app = EncoreApp.instance
    val nav = LocalNav.current
    val lib by app.library.data.collectAsState()
    val stats by app.library.stats.collectAsState()
    val artist = lib.artists.firstOrNull { it.name == name }
    if (artist == null) { BackButton(); return }
    val tracks = remember(artist) { artist.albums.flatMap { it.tracks } }
    val top = remember(artist, stats) {
        tracks.sortedByDescending { stats.plays[it.id] ?: 0 }.take(5).filter { (stats.plays[it.id] ?: 0) > 0 }
    }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = BottomSpace)) {
            item {
                Column(
                    Modifier.fillMaxWidth().statusBarsPadding().padding(top = 72.dp, start = 24.dp, end = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    val index = lib.artists.indexOf(artist)
                    ArtImage(
                        artist.art, Modifier.size(220.dp).shared("artist-${artist.name}"),
                        PolygonShape(funShape(index)), size = 600, placeholderKey = artist.name,
                    )
                    Spacer(Modifier.height(16.dp))
                    Text(artist.name, style = MaterialTheme.typography.displaySmall, textAlign = TextAlign.Center)
                    Text(
                        "${artist.albums.size} albums · ${artist.trackCount} songs",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            item { PlayShuffleRow(onPlay = { nav.play(tracks) }, onShuffle = { nav.shuffle(tracks) }) }
            if (top.isNotEmpty()) {
                item { SectionTitle("Your top tracks", Modifier.padding(top = 8.dp)) }
                itemsIndexed(top, key = { _, t -> "top-${t.id}" }) { i, t -> TrackRow(t, onClick = { nav.play(top, i) }, subtitle = t.album) }
            }
            item { SectionTitle("Albums", Modifier.padding(top = 16.dp)) }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 14.dp)) { items(artist.albums, key = { it.key }) { AlbumCard(it, width = 160.dp) } }
            }
            item { SectionTitle("All songs", Modifier.padding(top = 16.dp)) }
            itemsIndexed(tracks, key = { _, t -> t.id }) { i, t -> TrackRow(t, onClick = { nav.play(tracks, i) }, subtitle = t.album) }
        }
        BackButton()
    }
}

@Composable
fun SmartScreen(kind: SmartKind) {
    val app = EncoreApp.instance
    val nav = LocalNav.current
    val lib by app.library.data.collectAsState()
    val stats by app.library.stats.collectAsState()
    val offline by app.storage.offline.collectAsState()
    val list = remember(lib, stats, kind) { app.library.smartLists(lib, stats).firstOrNull { it.kind == kind } }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = BottomSpace)) {
            item {
                Column(
                    Modifier.fillMaxWidth().statusBarsPadding().padding(top = 72.dp, start = 24.dp, end = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    val covers = list?.tracks?.mapNotNull { it.art }?.distinct()?.take(4).orEmpty()
                    Box(
                        Modifier.size(200.dp).clip(PolygonShape(funShape(kind.ordinal * 3 + 1)))
                            .background(Brush.linearGradient(listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.tertiary))),
                    ) {
                        if (covers.isNotEmpty()) ArtImage(covers.first(), Modifier.fillMaxSize().graphicsLayer { alpha = 0.85f }, size = 500)
                    }
                    Spacer(Modifier.height(16.dp))
                    Text(list?.title ?: "", style = MaterialTheme.typography.displaySmall)
                    Text(list?.subtitle ?: "", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (kind == SmartKind.Favorites && list != null && list.tracks.isNotEmpty()) {
                        val done = list.tracks.count { (offline[it.id] ?: 0f) >= 1f }
                        val p by animateFloatAsState(done / list.tracks.size.toFloat(), spring(), label = "off")
                        Spacer(Modifier.height(8.dp))
                        Text("$done of ${list.tracks.size} on this phone", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.tertiary)
                        Spacer(Modifier.height(6.dp))
                        androidx.compose.material3.LinearWavyProgressIndicator(progress = { p }, modifier = Modifier.width(200.dp))
                    }
                }
            }
            if (list == null || list.tracks.isEmpty()) {
                item {
                    Text(
                        if (kind == SmartKind.Favorites) "Tap the heart on any song. Favourites are downloaded so they play offline."
                        else "Nothing here yet. Keep listening!",
                        style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth().padding(32.dp),
                    )
                }
            } else {
                item { PlayShuffleRow(onPlay = { nav.play(list.tracks) }, onShuffle = { nav.shuffle(list.tracks) }) }
                itemsIndexed(list.tracks, key = { _, t -> t.id }) { i, t -> TrackRow(t, onClick = { nav.play(list.tracks, i) }, modifier = Modifier.animateItem()) }
            }
        }
        BackButton()
    }
}

@Composable
fun SearchScreen() {
    val app = EncoreApp.instance
    val nav = LocalNav.current
    val lib by app.library.data.collectAsState()
    var q by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val query = q.trim().lowercase()
    val songs = remember(lib, query) {
        if (query.isEmpty()) emptyList() else lib.songs.filter {
            it.title.lowercase().contains(query) || it.artist.lowercase().contains(query) || it.album.lowercase().contains(query)
        }.take(80)
    }
    val albums = remember(lib, query) { if (query.isEmpty()) emptyList() else lib.albums.filter { it.title.lowercase().contains(query) || it.artist.lowercase().contains(query) }.take(20) }
    val artists = remember(lib, query) { if (query.isEmpty()) emptyList() else lib.artists.filter { it.name.lowercase().contains(query) }.take(10) }

    Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
        Row(
            Modifier.padding(12.dp).fillMaxWidth().height(60.dp).clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(start = 4.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { nav.pop() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            Box(Modifier.weight(1f)) {
                if (q.isEmpty()) Text("Songs, albums, artists", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
                BasicTextField(
                    q, { q = it }, singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
            }
            AnimatedVisibility(q.isNotEmpty(), enter = fadeIn(), exit = fadeOut()) {
                IconButton(onClick = { q = "" }) { Icon(Icons.Rounded.Close, "Clear") }
            }
            if (q.isEmpty()) Icon(Icons.Rounded.Search, null, Modifier.padding(12.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = BottomSpace)) {
            if (artists.isNotEmpty()) {
                item { SectionTitle("Artists") }
                itemsIndexed(artists, key = { _, a -> "ar-${a.name}" }) { i, a -> ArtistRow(a, i) }
            }
            if (albums.isNotEmpty()) {
                item { SectionTitle("Albums") }
                item { LazyRow(contentPadding = PaddingValues(horizontal = 14.dp)) { items(albums, key = { it.key }) { AlbumCard(it, width = 150.dp) } } }
            }
            if (songs.isNotEmpty()) {
                item { SectionTitle("Songs") }
                itemsIndexed(songs, key = { _, t -> "s-${t.id}" }) { i, t -> TrackRow(t, onClick = { nav.play(songs, i) }) }
            }
            if (query.isNotEmpty() && songs.isEmpty() && albums.isEmpty() && artists.isEmpty()) {
                item {
                    Text("No matches for “$q”", modifier = Modifier.fillMaxWidth().padding(40.dp), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
