package app.encore.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.encore.EncoreApp
import app.encore.library.Album
import app.encore.library.Artist
import app.encore.library.Track
import app.encore.ui.Dest
import app.encore.ui.LocalNav
import app.encore.ui.shared

/** A song row. [lead] is either the track number (albums) or the cover. */
@Composable
fun TrackRow(
    t: Track,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    number: Int? = null,
    showArt: Boolean = true,
    subtitle: String = t.artist,
) {
    val app = EncoreApp.instance
    val player by app.engine.state.collectAsState()
    val offline by app.storage.offline.collectAsState()
    val stats by app.library.stats.collectAsState()
    val isCurrent = player.current?.id == t.id
    val bg by animateColorAsState(
        if (isCurrent) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f) else Color.Transparent, label = "row",
    )
    var menu by remember { mutableStateOf(false) }
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(bg)
            .combinedClickable(onLongClick = { menu = true }, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            when {
                isCurrent -> EqBars(player.playWhenReady, Modifier.size(22.dp))
                number != null -> Text(
                    number.toString(), style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                showArt -> ArtImage(t.art, Modifier.size(48.dp), RoundedCornerShape(14.dp), size = 128, placeholderKey = t.album)
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                t.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (t.hiRes) QualityBadge("HI-RES", true)
                val off = offline[t.id]
                if (off != null) {
                    if (off >= 1f) Icon(Icons.Rounded.CloudDone, "Offline", Modifier.size(14.dp), tint = MaterialTheme.colorScheme.tertiary)
                    else CircularWavyProgressIndicator(progress = { off }, modifier = Modifier.size(14.dp))
                }
                Text(
                    subtitle, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Text(
            formatTime(t.durationMs), style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 6.dp),
        )
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "More") }
            TrackMenu(t, menu, stats.favorites.containsKey(t.id)) { menu = false }
        }
    }
}

@Composable
fun TrackMenu(t: Track, open: Boolean, fav: Boolean, onDismiss: () -> Unit) {
    val app = EncoreApp.instance
    val nav = LocalNav.current
    DropdownMenu(open, onDismiss, shape = RoundedCornerShape(20.dp)) {
        DropdownMenuItem(
            text = { Text("Play next") }, leadingIcon = { Icon(Icons.AutoMirrored.Rounded.QueueMusic, null) },
            onClick = { app.engine.playNext(listOf(t)); onDismiss() },
        )
        DropdownMenuItem(
            text = { Text("Add to queue") }, leadingIcon = { Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, null) },
            onClick = { app.engine.addToQueue(listOf(t)); onDismiss() },
        )
        DropdownMenuItem(
            text = { Text(if (fav) "Remove from favourites" else "Favourite (keeps it offline)") },
            leadingIcon = { Icon(if (fav) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, null) },
            onClick = { app.toggleFavorite(t); onDismiss() },
        )
        DropdownMenuItem(
            text = { Text("Go to album") }, leadingIcon = { Icon(Icons.Rounded.Album, null) },
            onClick = { nav.push(Dest.Album(t.albumKey)); onDismiss() },
        )
        DropdownMenuItem(
            text = { Text("Go to artist") }, leadingIcon = { Icon(Icons.Rounded.Person, null) },
            onClick = { nav.push(Dest.Artist(t.albumArtist)); onDismiss() },
        )
    }
}

@Composable
fun AlbumCard(a: Album, modifier: Modifier = Modifier, width: androidx.compose.ui.unit.Dp? = null, playOnTap: Boolean = false) {
    val nav = LocalNav.current
    val open = { nav.push(Dest.Album(a.key)) }
    Column(
        (if (width != null) modifier.width(width) else modifier)
            .then(if (playOnTap) Modifier.pressScale(onLongClick = open) { nav.play(a.tracks) } else Modifier.pressScale(onClick = open))
            .padding(6.dp),
    ) {
        Box {
            ArtImage(
                a.art,
                Modifier.fillMaxWidth().aspectRatio(1f).shared("album-art-${a.key}"),
                RoundedCornerShape(28.dp), size = 400, placeholderKey = a.title,
            )
            if (playOnTap) PlayDot(Modifier.align(Alignment.BottomEnd).padding(8.dp))
        }
        Spacer(Modifier.height(8.dp))
        Text(a.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 4.dp))
        Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                a.artist, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f, fill = false),
            )
            if (a.hiRes) { Spacer(Modifier.width(6.dp)); QualityBadge("HR", true) }
        }
    }
}

@Composable
fun ArtistRow(a: Artist, index: Int, modifier: Modifier = Modifier) {
    val nav = LocalNav.current
    Row(
        modifier
            .fillMaxWidth()
            .pressScale { nav.push(Dest.Artist(a.name)) }
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ArtImage(
            a.art, Modifier.size(64.dp).shared("artist-${a.name}"),
            PolygonShape(funShape(index)), size = 192, placeholderKey = a.name,
        )
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(a.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${a.albums.size} album${if (a.albums.size == 1) "" else "s"} · ${a.trackCount} songs",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Small play badge on cards that start playing when tapped (long-press opens them). */
@Composable
fun PlayDot(modifier: Modifier = Modifier, playing: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier.size(36.dp).clip(PolygonShape(androidx.compose.material3.MaterialShapes.Cookie4Sided))
            .background(scheme.primary),
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.material3.Icon(
            if (playing) androidx.compose.material.icons.Icons.Rounded.GraphicEq else androidx.compose.material.icons.Icons.Rounded.PlayArrow,
            null, Modifier.size(20.dp), tint = scheme.onPrimary,
        )
    }
}
