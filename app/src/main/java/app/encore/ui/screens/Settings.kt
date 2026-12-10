package app.encore.ui.screens

import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.encore.EncoreApp
import app.encore.library.ScanPhase
import app.encore.ui.Dest
import app.encore.ui.LocalNav
import app.encore.ui.components.AudioPathCard
import app.encore.ui.components.PolygonShape
import app.encore.ui.components.VisualizerNames
import app.encore.ui.components.bouncyClick
import app.encore.ui.components.funShape
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(onSignOut: suspend () -> Unit) {
    val app = EncoreApp.instance
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val settings by app.library.settings.collectAsState()
    val player by app.engine.state.collectAsState()
    val scan by app.scanner.progress.collectAsState()
    val offline by app.storage.offline.collectAsState()
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    val cache = remember(tick, offline) { app.storage.cacheBytes() }
    val offBytes = remember(tick, offline) { app.storage.offlineBytes() }
    var confirmOut by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = BottomSpace)) {
            item {
                Column(Modifier.statusBarsPadding().padding(start = 24.dp, end = 24.dp, top = 72.dp, bottom = 8.dp)) {
                    Text("Settings", style = MaterialTheme.typography.displayMedium)
                }
            }
            item {
                Card {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(56.dp).clip(PolygonShape(funShape(0))).background(scheme.primary),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(settings.name.take(1).uppercase(), style = MaterialTheme.typography.headlineSmall, color = scheme.onPrimary)
                        }
                        Spacer(Modifier.width(16.dp))
                        Column {
                            Text(settings.name.ifBlank { "Signed in" }, style = MaterialTheme.typography.titleLarge)
                            Text(settings.email, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                        }
                    }
                }
            }

            item { Label("Library") }
            item {
                Card {
                    settings.folders.forEach { f ->
                        Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Folder, null, tint = scheme.primary)
                            Spacer(Modifier.width(12.dp))
                            Text(f.name, style = MaterialTheme.typography.titleMedium)
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    val scanning = scan != null && scan?.phase != ScanPhase.Done && scan?.phase != ScanPhase.Failed
                    Text(
                        when {
                            scanning -> "Scanning… ${scan?.done ?: 0} / ${scan?.total ?: 0}"
                            settings.lastScan > 0 -> "Last scanned " + DateUtils.getRelativeTimeSpanString(settings.lastScan)
                            else -> "Not scanned yet"
                        },
                        style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        ActionChip("Change folders") { nav.push(Dest.Folders) }
                        ActionChip(if (scanning) "Scanning…" else "Rescan", Icons.Rounded.Refresh, enabled = !scanning) {
                            app.scope.launch { app.scanner.scan(settings.folders) }
                        }
                    }
                }
            }

            item { Label("Sound") }
            item {
                Card {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Bit-perfect USB output", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "With a USB DAC on Android 14+, samples go to the DAC untouched at the file's own sample rate. Other sounds are muted while it plays, and volume is set on the DAC.",
                                style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Switch(
                            checked = settings.bitPerfect,
                            onCheckedChange = { on -> app.library.updateSettings { it.copy(bitPerfect = on) }; app.engine.reconfigure() },
                            thumbContent = if (settings.bitPerfect) { { Icon(Icons.Rounded.Check, null, Modifier.size(16.dp)) } } else null,
                        )
                    }
                    Spacer(Modifier.height(16.dp))
                    if (player.output != null) AudioPathCard(player.output, player.current?.codec ?: "")
                    else Text("Play something to see the signal path.", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
            }

            item { Label("Visualizer") }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(VisualizerNames) { i, n ->
                        FilterChip(settings.visualizer == i, { app.library.updateSettings { it.copy(visualizer = i) } }, { Text(n) }, shape = CircleShape)
                    }
                }
            }

            item { Label("Storage") }
            item {
                Card {
                    Text("Offline favourites", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "${offline.count { it.value >= 1f }} songs · ${Formatter.formatShortFileSize(ctx, offBytes)}",
                        style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(14.dp))
                    Text("Stream cache", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Recently played songs, so replays start instantly · ${Formatter.formatShortFileSize(ctx, cache)} of 2 GB",
                        style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                    ActionChip("Clear cache") { app.storage.clearCache(); tick++ }
                }
            }

            item { Label("About") }
            item {
                Card {
                    Text("Encore 1.0", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "FLAC is decoded by Encore's own decoder (integer samples, exactly as stored). Other formats use Android's decoders.",
                        style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                    )
                }
            }
            item {
                Box(
                    Modifier.padding(20.dp).fillMaxWidth().height(56.dp).clip(CircleShape)
                        .background(scheme.errorContainer).bouncyClick(pressedScale = 0.95f) { confirmOut = true },
                    contentAlignment = Alignment.Center,
                ) { Text("Sign out", color = scheme.onErrorContainer, style = MaterialTheme.typography.titleMedium) }
            }
        }
        BackButton()
    }

    if (confirmOut) {
        AlertDialog(
            onDismissRequest = { confirmOut = false },
            title = { Text("Sign out?") },
            text = { Text("Your library, favourites and offline songs are removed from this phone. Your Drive is not touched.") },
            confirmButton = { TextButton(onClick = { confirmOut = false; scope.launch { onSignOut() } }) { Text("Sign out") } },
            dismissButton = { TextButton(onClick = { confirmOut = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Label(text: String) {
    Text(
        text.uppercase(), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 28.dp, top = 24.dp, bottom = 8.dp),
    )
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    Column(
        Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(28.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer).padding(20.dp),
    ) { content() }
}

@Composable
private fun ActionChip(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector? = null, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        Modifier.clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer)
            .bouncyClick(enabled = enabled, pressedScale = 0.92f, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) { Icon(icon, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer); Spacer(Modifier.width(6.dp)) }
        Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSecondaryContainer)
    }
}
