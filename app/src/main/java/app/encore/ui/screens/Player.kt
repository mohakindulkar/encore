package app.encore.ui.screens

import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Piano
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.TextButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph
import app.encore.EncoreApp
import app.encore.audio.OutputMode
import app.encore.audio.RepeatMode
import app.encore.ui.Dest
import app.encore.ui.LocalNav
import app.encore.ui.components.ArtImage
import app.encore.ui.components.AudioPathCard
import app.encore.ui.components.processingLabel
import app.encore.ui.components.BlobBackdrop
import app.encore.ui.components.EqBars
import app.encore.ui.components.HeartButton
import app.encore.ui.components.MorphPlayButton
import app.encore.ui.components.MorphShape
import app.encore.ui.components.QualityBadge
import app.encore.ui.components.BackdropVisualizer
import app.encore.ui.components.CoverVisualizer
import app.encore.ui.components.VisualizerNames
import app.encore.ui.components.Vz
import app.encore.ui.components.WavySeekBar
import app.encore.ui.components.bouncyClick
import app.encore.ui.components.formatTime
import app.encore.ui.components.rememberAnalyzer
import app.encore.ui.shared
import app.encore.ui.theme.MonoLabel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun MiniPlayer(modifier: Modifier = Modifier) {
    val app = EncoreApp.instance
    val s by app.engine.state.collectAsState()
    val t = s.current ?: return
    val nav = LocalNav.current
    val view = LocalView.current
    val drag = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    var pos by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { while (true) { pos = app.engine.positionMs(); delay(250) } }

    Box(
        modifier
            .padding(horizontal = 12.dp)
            .fillMaxWidth()
            .height(72.dp)
            .graphicsLayer {
                translationX = drag.value
                rotationZ = drag.value / 60f
                alpha = 1f - (abs(drag.value) / 900f).coerceAtMost(0.5f)
            }
            .shadow(16.dp, RoundedCornerShape(28.dp))
            .clip(RoundedCornerShape(28.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .clickable { nav.expandPlayer() }
            .pointerInput(Unit) {
                detectVerticalDragGestures { _, dy -> if (dy < -12) nav.expandPlayer() }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragEnd = {
                        scope.launch {
                            val v = drag.value
                            if (abs(v) > 160) {
                                view.performHapticFeedback(HapticFeedbackConstants.GESTURE_END)
                                if (v < 0) app.engine.next() else app.engine.previous()
                            }
                            drag.animateTo(0f, spring(0.55f, 400f))
                        }
                    },
                ) { _, dx -> scope.launch { drag.snapTo(drag.value + dx) } }
            },
    ) {
        // Progress glow along the bottom.
        val frac = if (t.durationMs > 0) pos.toFloat() / t.durationMs else 0f
        Box(
            Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth(frac.coerceIn(0f, 1f))
                .height(3.dp)
                .background(MaterialTheme.colorScheme.primary),
        )
        Row(Modifier.fillMaxSize().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            ArtImage(
                t.art, Modifier.size(52.dp).shared("player-art"),
                RoundedCornerShape(18.dp), size = 256, placeholderKey = t.album,
            )
            Spacer(Modifier.width(12.dp))
            AnimatedContent(
                t,
                transitionSpec = {
                    (slideInVertically { it / 2 } + fadeIn()) togetherWith (slideOutVertically { -it / 2 } + fadeOut())
                },
                modifier = Modifier.weight(1f),
                label = "mini-title",
            ) { tr ->
                Column {
                    Text(tr.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, modifier = Modifier.basicMarquee())
                    Text(
                        tr.artist, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (s.buffering) {
                LoadingIndicator(Modifier.size(40.dp))
            } else {
                Box(
                    Modifier
                        .size(48.dp)
                        .shared("player-play")
                        .bouncyClick { app.engine.toggle() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (s.playWhenReady) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        if (s.playWhenReady) "Pause" else "Play",
                        modifier = Modifier.size(30.dp),
                    )
                }
            }
            Box(Modifier.size(44.dp).bouncyClick { app.engine.next() }, contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.SkipNext, "Next")
            }
        }
    }
}

@Composable
fun FullPlayer(onCollapse: () -> Unit, modifier: Modifier = Modifier) {
    val app = EncoreApp.instance
    val s by app.engine.state.collectAsState()
    val settings by app.library.settings.collectAsState()
    val stats by app.library.stats.collectAsState()
    val t = s.current ?: return
    val nav = LocalNav.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val analyzer = rememberAnalyzer({ app.engine.lagFrames() }, s.playWhenReady)
    val scheme = MaterialTheme.colorScheme
    var showQueue by remember { mutableStateOf(false) }
    var showPath by remember { mutableStateOf(false) }
    var pos by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { while (true) { pos = app.engine.positionMs(); delay(200) } }

    val dismiss = remember { Animatable(0f) }
    val swipe = remember { Animatable(0f) }
    val artMorph = remember { Morph(MaterialShapes.Circle, MaterialShapes.Cookie12Sided) }
    val vis = settings.visualizer
    val halo = vis == Vz.HALO
    // Halo wants a round cover so the ring of bars sits evenly around it.
    val playT by animateFloatAsState(if (s.playWhenReady && !halo) 1f else 0f, spring(0.45f, 140f), label = "artmorph")
    val artFrac by animateFloatAsState(
        when (vis) { Vz.HALO -> 0.6f; Vz.WAVEFORM -> 0.6f; Vz.STARDUST -> 0.7f; else -> 0.86f },
        spring(0.6f, 200f), label = "artfrac",
    )
    // Cover centre and radius in this screen's coordinates, for the full-screen visualizers.
    val artGeo = remember { FloatArray(3) }
    val rootPos = remember { FloatArray(2) }
    val spin = remember { FloatArray(1) }
    val pulse = { 1f + analyzer.beat * 0.085f + analyzer.bass * 0.03f }
    var showTempo by remember { mutableStateOf(false) }

    Box(
        modifier
            .fillMaxSize()
            .graphicsLayer {
                translationY = dismiss.value
                val k = 1f - (dismiss.value / 3000f).coerceIn(0f, 0.12f)
                scaleX = k; scaleY = k
            }
            .clip(RoundedCornerShape((dismiss.value / 12f).coerceIn(0f, 40f).dp))
            .onGloballyPositioned { val p = it.positionInRoot(); rootPos[0] = p.x; rootPos[1] = p.y }
            .background(
                Brush.verticalGradient(
                    listOf(scheme.primaryContainer, scheme.surfaceContainerLow, scheme.surfaceContainerLowest),
                ),
            )
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragEnd = {
                        scope.launch {
                            if (dismiss.value > 260) onCollapse() else dismiss.animateTo(0f, spring(0.6f, 300f))
                        }
                    },
                ) { _, dy -> scope.launch { dismiss.snapTo((dismiss.value + dy).coerceAtLeast(0f)) } }
            },
    ) {
        BlobBackdrop(
            listOf(scheme.primary.copy(alpha = 0.55f), scheme.tertiary.copy(alpha = 0.45f), scheme.secondary.copy(alpha = 0.5f), scheme.primaryContainer.copy(alpha = 0.7f)),
            Modifier.fillMaxSize(),
            energy = { analyzer.bass },
            beat = { analyzer.beat },
            base = scheme.surfaceContainerLowest,
        )
        BackdropVisualizer(
            settings.visualizer, analyzer, scheme.primary, scheme.tertiary,
            center = { Offset(artGeo[0], artGeo[1]) }, artRadius = { artGeo[2] * pulse() },
            modifier = Modifier.fillMaxSize(),
        )
        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Top bar
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onCollapse) { Icon(Icons.Rounded.KeyboardArrowDown, "Collapse", Modifier.size(32.dp)) }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("PLAYING FROM", style = MonoLabel, color = scheme.onSurfaceVariant)
                    Text(
                        t.album, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clickable { onCollapse(); nav.push(Dest.Album(t.albumKey)) },
                    )
                }
                IconButton(onClick = { onCollapse(); nav.push(Dest.Eq) }) {
                    Icon(Icons.Rounded.GraphicEq, "Equalizer", tint = if (s.eq) scheme.primary else LocalContentColor.current)
                }
                if (s.output?.mode == OutputMode.Direct) {
                    IconButton(onClick = { showTempo = true }) { Icon(Icons.AutoMirrored.Rounded.VolumeUp, "Volume") }
                }
                IconButton(onClick = { showQueue = true }) { Icon(Icons.AutoMirrored.Rounded.QueueMusic, "Queue") }
            }

            // Cover + visualizer
            BoxWithConstraints(
                Modifier.fillMaxWidth().weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                val side = minOf(maxWidth, maxHeight)
                CoverVisualizer(
                    vis, analyzer, scheme.primary, scheme.tertiary,
                    artRadius = { artGeo[2] * pulse() },
                    modifier = Modifier.size(side),
                )
                Box(
                    Modifier
                        .size(side * artFrac)
                        .onGloballyPositioned {
                            val b = it.boundsInRoot()
                            artGeo[0] = b.center.x - rootPos[0]; artGeo[1] = b.center.y - rootPos[1]
                            artGeo[2] = it.size.width / 2f
                        }
                        .graphicsLayer {
                            analyzer.frame.longValue
                            val k = pulse()
                            scaleX = k; scaleY = k
                            translationX = swipe.value
                            // Halo: the round cover spins slowly like a record while playing.
                            if (halo && s.playWhenReady) spin[0] = (spin[0] + analyzer.dt * 14f) % 360f
                            rotationZ = swipe.value / 25f + if (halo) spin[0] else 0f
                        }
                        .pointerInput(t.id) {
                            detectHorizontalDragGestures(
                                onDragEnd = {
                                    scope.launch {
                                        val v = swipe.value
                                        if (abs(v) > 200) {
                                            view.performHapticFeedback(HapticFeedbackConstants.GESTURE_END)
                                            swipe.animateTo(if (v < 0) -1400f else 1400f, spring(1f, 900f))
                                            if (v < 0) app.engine.next() else app.engine.previous()
                                            swipe.snapTo(if (v < 0) 700f else -700f)
                                        }
                                        swipe.animateTo(0f, spring(0.6f, 260f))
                                    }
                                },
                            ) { _, dx -> scope.launch { swipe.snapTo(swipe.value + dx) } }
                        },
                ) {
                    ArtImage(
                        t.art,
                        Modifier.fillMaxSize().shared("player-art"),
                        MorphShape(artMorph, playT, 0f), size = 900, placeholderKey = t.album,
                    )
                }
            }

            // Title row
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                AnimatedContent(
                    t,
                    transitionSpec = {
                        (slideInHorizontally { it / 3 } + fadeIn()) togetherWith (slideOutHorizontally { -it / 3 } + fadeOut())
                    },
                    modifier = Modifier.weight(1f),
                    label = "title",
                ) { tr ->
                    Column {
                        Text(
                            tr.title, style = MaterialTheme.typography.headlineMedium, maxLines = 1,
                            modifier = Modifier.basicMarquee(),
                        )
                        Text(
                            tr.artist, style = MaterialTheme.typography.titleMedium, color = scheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clickable { onCollapse(); nav.push(Dest.Artist(tr.albumArtist)) },
                        )
                    }
                }
                HeartButton(stats.favorites.containsKey(t.id), { app.toggleFavorite(t) })
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                QualityBadge(t.qualityLabel.uppercase(), t.hiRes)
                val out = s.output
                val bp = processingLabel(s) == null && (out?.mode == OutputMode.BitPerfect ||
                    (out?.mode == OutputMode.Direct && (out.hardwareVolume || s.volume >= 0.999f)))
                AnimatedVisibility(bp, enter = scaleIn(spring(0.4f, 400f)) + fadeIn(), exit = fadeOut()) {
                    QualityBadge("BIT-PERFECT", true)
                }
                if (s.downloaded < 1f) {
                    Text(
                        "streaming ${(s.downloaded * 100).toInt()}%", style = MonoLabel, color = scheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.weight(1f))
                Box(
                    Modifier.clip(CircleShape).clickable { showPath = true }.padding(horizontal = 10.dp, vertical = 4.dp),
                ) { Text("SIGNAL PATH", style = MonoLabel, color = scheme.primary) }
            }

            // Seek
            Spacer(Modifier.height(6.dp))
            WavySeekBar(
                progress = { if (t.durationMs > 0) app.engine.positionMs().toFloat() / t.durationMs else 0f },
                playing = s.playWhenReady && !s.buffering,
                onSeek = { f -> app.engine.seekTo((f * t.durationMs).toLong()) },
            )
            Row(Modifier.fillMaxWidth()) {
                Text(formatTime(pos), style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                Spacer(Modifier.weight(1f))
                Text(formatTime(t.durationMs), style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
            }

            // Controls
            Row(
                Modifier.fillMaxWidth().padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ToggleIcon(s.shuffle, { app.engine.setShuffle(!s.shuffle) }) { Icon(Icons.Rounded.Shuffle, "Shuffle") }
                Box(Modifier.size(64.dp).bouncyClick { app.engine.previous() }, contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.SkipPrevious, "Previous", Modifier.size(40.dp))
                }
                Box(Modifier.shared("player-play")) {
                    if (s.buffering) {
                        Box(Modifier.size(92.dp), contentAlignment = Alignment.Center) { LoadingIndicator(Modifier.size(80.dp)) }
                    } else {
                        MorphPlayButton(s.playWhenReady, 92.dp, { app.engine.toggle() })
                    }
                }
                Box(Modifier.size(64.dp).bouncyClick { app.engine.next() }, contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.SkipNext, "Next", Modifier.size(40.dp))
                }
                ToggleIcon(s.repeat != RepeatMode.Off, {
                    app.engine.setRepeat(when (s.repeat) { RepeatMode.Off -> RepeatMode.All; RepeatMode.All -> RepeatMode.One; RepeatMode.One -> RepeatMode.Off })
                }) { Icon(if (s.repeat == RepeatMode.One) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat, "Repeat") }
            }

            // Volume, right here while Encore's USB driver drives the DAC.
            val direct = s.output?.mode == OutputMode.Direct
            if (direct) VolumeRow(s.volume)

            // Speed · visualizer · transpose
            Row(
                Modifier.padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PlayerChip(Icons.Rounded.Speed, speedLabel(s.speed), s.speed != 1f) { showTempo = true }
                PlayerChip(Icons.Rounded.GraphicEq, VisualizerNames[vis.coerceIn(0, VisualizerNames.lastIndex)], false) {
                    app.library.updateSettings { it.copy(visualizer = (it.visualizer + 1) % VisualizerNames.size) }
                }
                PlayerChip(Icons.Rounded.Piano, if (s.transpose == 0) "Transpose" else transposeLabel(s.transpose), s.transpose != 0) { showTempo = true }
            }
        }

        s.error?.let { err ->
            Row(
                Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 64.dp, start = 24.dp, end = 24.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(scheme.errorContainer)
                    .padding(start = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(err, color = scheme.onErrorContainer, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                IconButton(onClick = { app.engine.clearError() }) { Icon(Icons.Rounded.Close, "Dismiss", tint = scheme.onErrorContainer) }
            }
        }
    }

    if (showQueue) QueueSheet { showQueue = false }
    if (showTempo) TempoSheet { showTempo = false }
    if (showPath) {
        ModalBottomSheet(onDismissRequest = { showPath = false }, containerColor = scheme.surfaceContainer) {
            Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 32.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Tune, null, tint = scheme.primary)
                    Spacer(Modifier.width(10.dp))
                    Text("Signal path", style = MaterialTheme.typography.headlineSmall)
                }
                Spacer(Modifier.height(16.dp))
                AudioPathCard(s.output, t.codec, processed = processingLabel(s))
                Spacer(Modifier.height(12.dp))
                Text(
                    "Drive sends the original file byte-for-byte. Encore decodes FLAC with its own decoder, so every sample stays exactly as it was ripped.",
                    style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ToggleIcon(on: Boolean, onClick: () -> Unit, icon: @Composable () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val bg by androidx.compose.animation.animateColorAsState(if (on) scheme.secondaryContainer else Color.Transparent, label = "tg")
    Box(
        Modifier.size(52.dp).clip(RoundedCornerShape(if (on) 16.dp else 26.dp)).background(bg).bouncyClick(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.material3.LocalContentColor provides if (on) scheme.onSecondaryContainer else scheme.onSurfaceVariant,
        ) { icon() }
    }
}

@Composable
fun QueueSheet(onDismiss: () -> Unit) {
    val app = EncoreApp.instance
    val s by app.engine.state.collectAsState()
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (s.index - 1).coerceAtLeast(0))
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Text("Up next", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
        LazyColumn(state = list, modifier = Modifier.fillMaxWidth().height(520.dp)) {
            itemsIndexed(s.queue, key = { i, t -> "$i-${t.id}" }) { i, t ->
                val cur = i == s.index
                Row(
                    Modifier
                        .animateItem()
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(if (cur) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                        .clickable { app.engine.jumpTo(i) }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .graphicsLayer { alpha = if (i < s.index) 0.5f else 1f },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                        if (cur) EqBars(s.playWhenReady)
                        else ArtImage(t.art, Modifier.size(44.dp), RoundedCornerShape(12.dp), size = 128, placeholderKey = t.album)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(t.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = if (cur) FontWeight.Bold else null)
                        Text(t.artist, style = MaterialTheme.typography.bodySmall, maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (!cur) IconButton(onClick = { app.engine.remove(i) }) { Icon(Icons.Rounded.Close, "Remove") }
                }
            }
        }
    }
}

fun speedLabel(v: Float): String = (if ((v * 100).roundToInt() % 10 == 0) "%.1f×" else "%.2f×").format(v)
fun transposeLabel(st: Int): String = if (st > 0) "+$st st" else "$st st"

@Composable
private fun PlayerChip(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, active: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val bg by androidx.compose.animation.animateColorAsState(
        if (active) scheme.primary else scheme.surfaceContainerHigh.copy(alpha = 0.7f), label = "chipbg",
    )
    val fg = if (active) scheme.onPrimary else scheme.onSurface
    Row(
        Modifier
            .clip(CircleShape)
            .background(bg)
            .bouncyClick(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(18.dp), tint = if (active) fg else scheme.primary)
        Spacer(Modifier.width(5.dp))
        AnimatedContent(label, label = "chiplabel") { l -> Text(l, style = MaterialTheme.typography.labelLarge, color = fg, maxLines = 1) }
    }
}

/** Speed, Transpose and (with Encore's USB driver) volume. */
@Composable
fun TempoSheet(onDismiss: () -> Unit) {
    val app = EncoreApp.instance
    val s by app.engine.state.collectAsState()
    val scheme = MaterialTheme.colorScheme
    val direct = s.output?.mode == OutputMode.Direct
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = scheme.surfaceContainer) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 32.dp)) {
            if (direct) {
                SheetHeader("Volume", "${(s.volume * 100).toInt()}%")
                Slider(s.volume, { app.engine.setVolume(it) }, valueRange = 0f..1f)
                Text(
                    if (s.output?.hardwareVolume == true) "Uses your DAC's own volume control, so every sample still arrives untouched."
                    else "Your DAC has no volume control, so Encore sets volume digitally. At 100% playback is bit-perfect.",
                    style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(20.dp))
            }
            SheetHeader("Speed", speedLabel(s.speed))
            Slider(
                s.speed, { app.engine.setSpeed((it * 20).roundToInt() / 20f) },
                valueRange = 0.5f..2f, steps = 29,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0.75f, 1f, 1.25f, 1.5f).forEach { v ->
                    FilterChip(s.speed == v, { app.engine.setSpeed(v) }, { Text(speedLabel(v)) }, shape = CircleShape)
                }
            }
            Spacer(Modifier.height(20.dp))
            SheetHeader("Transpose", if (s.transpose == 0) "Original key" else transposeLabel(s.transpose).replace("st", "semitones"))
            Row(verticalAlignment = Alignment.CenterVertically) {
                FilledTonalIconButton(onClick = { app.engine.setTranspose(s.transpose - 1) }, enabled = s.transpose > -12, modifier = Modifier.size(52.dp)) {
                    Icon(Icons.Rounded.Remove, "Down a semitone")
                }
                Slider(
                    s.transpose.toFloat(), { app.engine.setTranspose(it.roundToInt()) },
                    valueRange = -12f..12f, steps = 23, modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                )
                FilledTonalIconButton(onClick = { app.engine.setTranspose(s.transpose + 1) }, enabled = s.transpose < 12, modifier = Modifier.size(52.dp)) {
                    Icon(Icons.Rounded.Add, "Up a semitone")
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Speed keeps the pitch; Transpose keeps the tempo. Both run inside Encore, so your output (Encore's USB driver too) stays the same; it just isn't bit-perfect while either is on.",
                    style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(12.dp))
                TextButton(onClick = { app.engine.resetTempo() }, enabled = s.speed != 1f || s.transpose != 0) { Text("Reset") }
            }
        }
    }
}

@Composable
private fun SheetHeader(title: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.Bottom) {
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        AnimatedContent(value, label = "sheetval") { v ->
            Text(v, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        }
    }
}

/** Encore's volume as a slider (USB driver). Drags locally and hands the engine ~30 updates a second. */
@Composable
private fun VolumeRow(volume: Float) {
    val app = EncoreApp.instance
    val scheme = MaterialTheme.colorScheme
    var local by remember { mutableStateOf<Float?>(null) }
    var lastSent by remember { mutableLongStateOf(0L) }
    val v = local ?: volume
    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(
            if (v <= 0.001f) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeDown, "Volume",
            Modifier.size(22.dp).clickable { app.engine.setVolume((v - 0.05f).coerceAtLeast(0f)) }, tint = scheme.onSurfaceVariant,
        )
        Slider(
            v,
            onValueChange = { nv ->
                local = nv
                val now = System.nanoTime()
                if (now - lastSent > 33_000_000L) { lastSent = now; app.engine.setVolume(nv) }
            },
            onValueChangeFinished = { local?.let { app.engine.setVolume(it) }; local = null },
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp).height(36.dp),
        )
        Icon(
            Icons.AutoMirrored.Rounded.VolumeUp, null,
            Modifier.size(22.dp).clickable { app.engine.setVolume((v + 0.05f).coerceAtMost(1f)) }, tint = scheme.onSurfaceVariant,
        )
        Text("${(v * 100).roundToInt()}%", style = MaterialTheme.typography.labelLarge, color = scheme.primary,
            modifier = Modifier.width(48.dp).padding(start = 8.dp))
    }
}
