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
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.runtime.LaunchedEffect
import app.encore.Updater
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.encore.EncoreApp
import app.encore.audio.OutputMode
import app.encore.library.ScanPhase
import app.encore.ui.Dest
import app.encore.ui.LocalNav
import app.encore.ui.components.processingLabel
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
                    Text("Output driver", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(10.dp))
                    val opts = listOf(
                        Triple("Encore USB driver", "Recommended", "Encore talks to your DAC directly over USB, like UAPP and HiBy Music. Bit-perfect on any Android phone, at every sample rate your DAC takes. While Encore holds the DAC, other apps' sounds don't go through it."),
                        Triple("Android bit-perfect", null, "Android's own bit-perfect mode. Needs Android 14+ and a phone maker that enabled it."),
                        Triple("Android mixer", null, "Plain Android audio, resampled and mixed with other sounds."),
                    )
                    opts.forEachIndexed { i, (title, tag, desc) ->
                        DriverOption(title, tag, desc, settings.driver == i) {
                            if (settings.driver != i) {
                                app.library.updateSettings { it.copy(driver = i) }
                                app.engine.reconfigure()
                            }
                        }
                    }
                    if (settings.driver == 0) {
                        val dac = remember(player.output, tick) { app.engine.usbDeviceName() }
                        if (dac != null && player.output?.mode != OutputMode.Direct) {
                            Spacer(Modifier.height(8.dp))
                            ActionChip("Let Encore use $dac", Icons.Rounded.Usb) { app.engine.requestUsbAccess() }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    if (player.output != null) AudioPathCard(player.output, player.current?.codec ?: "", processed = processingLabel(player))
                    else Text("Play something to see the signal path.", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                    if (player.output?.mode == OutputMode.Direct) {
                        Spacer(Modifier.height(16.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Volume", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                            Text("${(player.volume * 100).toInt()}%", style = MaterialTheme.typography.titleMedium, color = scheme.primary)
                        }
                        Slider(player.volume, { app.engine.setVolume(it) })
                        Spacer(Modifier.height(8.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Volume keys control Encore", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "Your phone's volume buttons change this volume and show Encore's volume panel.",
                                    style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                                )
                            }
                            Switch(settings.volumeKeys, { on -> app.library.updateSettings { it.copy(volumeKeys = on) }; app.engine.refresh() })
                        }
                    }
                }
            }

            item { Label("Equalizer") }
            item {
                val eqs by app.library.eq.collectAsState()
                Card {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Parametric EQ", style = MaterialTheme.typography.titleMedium)
                            Text(
                                if (eqs.enabled) (eqs.preset ?: "Custom") + " · ${eqs.bands.size} bands" else "Off",
                                style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant,
                            )
                        }
                        Switch(eqs.enabled, { on -> app.library.updateEq { it.copy(enabled = on) } })
                    }
                    Spacer(Modifier.height(12.dp))
                    ActionChip("Open equalizer") { nav.push(Dest.Eq) }
                }
            }

            item { Label("Normalizer") }
            item {
                Card {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Even out loudness", style = MaterialTheme.typography.titleMedium)
                            Text(
                                if (!settings.normalize) "Off" else if (player.current == null) "On · target -14 LUFS"
                                else "On · this song " + (if (player.normDb >= 0) "+" else "") + "%.1f dB".format(player.normDb),
                                style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant,
                            )
                        }
                        Switch(settings.normalize, { on -> app.library.updateSettings { it.copy(normalize = on) } })
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Plays every song at the same loudness (-14 LUFS, like Spotify), without pushing peaks into clipping. Uses ReplayGain tags when a file has them; otherwise Encore measures each song as it plays and remembers it. With Encore's USB driver and a DAC that has its own volume control, the DAC's volume does the adjusting, so playback stays bit-perfect.",
                        style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                    )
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
                    Text("Encore ${app.updater.currentName}", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "FLAC is decoded by Encore's own decoder (integer samples, exactly as stored). Other formats use Android's decoders.",
                        style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(16.dp))
                    UpdateSection()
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
private fun DriverOption(title: String, tag: String?, desc: String, selected: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val bg by androidx.compose.animation.animateColorAsState(if (selected) scheme.secondaryContainer else Color.Transparent, label = "drv")
    val corner by androidx.compose.animation.core.animateDpAsState(if (selected) 24.dp else 16.dp, label = "drvc")
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(corner)).background(bg)
            .bouncyClick(pressedScale = 0.97f, onClick = onClick).padding(14.dp),
        verticalAlignment = Alignment.Top,
    ) {
        val spin by androidx.compose.animation.core.animateFloatAsState(if (selected) 1f else 0f, androidx.compose.animation.core.spring(0.45f, 300f), label = "drvs")
        Box(Modifier.padding(top = 2.dp).size(22.dp), contentAlignment = Alignment.Center) {
            Box(
                Modifier.fillMaxSize().graphicsLayer { rotationZ = spin * 90f; scaleX = 0.8f + spin * 0.2f; scaleY = 0.8f + spin * 0.2f }
                    .clip(PolygonShape(if (selected) MaterialShapes.Cookie9Sided else MaterialShapes.Circle))
                    .background(if (selected) scheme.primary else scheme.outlineVariant),
            )
            if (selected) Icon(Icons.Rounded.Check, null, Modifier.size(14.dp), tint = scheme.onPrimary)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                if (tag != null) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        tag.uppercase(), style = MaterialTheme.typography.labelSmall, color = scheme.onTertiary,
                        modifier = Modifier.clip(CircleShape).background(scheme.tertiary).padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
            Text(desc, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        }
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

/** "New update dropped!" with an Update button, or a greyed one when you're up to date. */
@Composable
private fun UpdateSection() {
    val app = EncoreApp.instance
    val st by app.updater.state.collectAsState()
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme
    LaunchedEffect(Unit) { if (st is Updater.State.Idle) app.updater.check(quiet = false) }
    val available = st as? Updater.State.Available
    val pulse by rememberInfiniteTransition(label = "upd").animateFloat(
        1f, 1.06f, androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(700), androidx.compose.animation.core.RepeatMode.Reverse), label = "p",
    )
    androidx.compose.animation.AnimatedContent(st::class, label = "updstate") { _ ->
        Column {
            when (val s = st) {
                is Updater.State.Available -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(10.dp).clip(PolygonShape(MaterialShapes.Sunny)).background(scheme.tertiary))
                        Spacer(Modifier.width(8.dp))
                        Text("New update dropped!", style = MaterialTheme.typography.titleLarge, color = scheme.tertiary)
                    }
                    Text("Encore ${s.versionName}" + if (s.notes.isNotBlank()) " · ${s.notes}" else "",
                        style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                }
                is Updater.State.Downloading -> {
                    Text("Downloading ${s.versionName}… ${(s.progress * 100).toInt()}%", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(10.dp))
                    androidx.compose.material3.LinearWavyProgressIndicator(progress = { s.progress }, modifier = Modifier.fillMaxWidth())
                }
                is Updater.State.Installing -> Text("Installing… confirm on the next screen", style = MaterialTheme.typography.titleMedium)
                is Updater.State.Checking -> Text("Checking for updates…", style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                is Updater.State.UpToDate -> Text("You're on the latest version", style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                is Updater.State.Failed -> Text(s.message, style = MaterialTheme.typography.bodyMedium, color = scheme.error)
                Updater.State.Idle -> Unit
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    val enabled = available != null
    val bg by androidx.compose.animation.animateColorAsState(if (enabled) scheme.primary else scheme.onSurface.copy(alpha = 0.12f), label = "ub")
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.height(52.dp).weight(1f)
                .graphicsLayer { val k = if (enabled) pulse else 1f; scaleX = k; scaleY = k }
                .clip(CircleShape).background(bg)
                .bouncyClick(enabled = enabled) { scope.launch { app.updater.downloadAndInstall() } },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                if (enabled) "Update to ${available!!.versionName}" else "Up to date",
                style = MaterialTheme.typography.titleMedium,
                color = if (enabled) scheme.onPrimary else scheme.onSurface.copy(alpha = 0.38f),
            )
        }
        Spacer(Modifier.width(8.dp))
        androidx.compose.material3.TextButton(onClick = { scope.launch { app.updater.check() } }) { Text("Check") }
    }
}
