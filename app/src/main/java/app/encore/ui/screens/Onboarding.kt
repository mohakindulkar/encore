package app.encore.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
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
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderShared
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.graphics.shapes.Morph
import app.encore.EncoreApp
import app.encore.drive.DriveFile
import app.encore.library.FolderRef
import app.encore.library.ScanPhase
import app.encore.ui.components.ArtImage
import app.encore.ui.components.BlobBackdrop
import app.encore.ui.components.MorphShape
import app.encore.ui.components.PolygonShape
import app.encore.ui.components.bouncyClick
import app.encore.ui.components.funShape
import app.encore.ui.theme.CalSans
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun WelcomeScreen(busy: Boolean, error: String?, onSignIn: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val appear = remember { List(6) { Animatable(0f) } }
    LaunchedEffect(Unit) {
        appear.forEachIndexed { i, a ->
            delay(if (i == 0) 150 else 110)
            launch { a.animateTo(1f, spring(0.55f, 160f)) }
        }
    }
    fun Modifier.rise(i: Int) = graphicsLayer {
        val v = appear[i].value
        alpha = v.coerceIn(0f, 1f)
        translationY = (1f - v) * 120f
        scaleX = 0.9f + 0.1f * v; scaleY = 0.9f + 0.1f * v
    }

    Box(Modifier.fillMaxSize().background(scheme.background)) {
        BlobBackdrop(
            listOf(scheme.primary.copy(alpha = 0.55f), scheme.tertiary.copy(alpha = 0.45f), scheme.secondary.copy(alpha = 0.4f)),
            Modifier.fillMaxSize(),
        )
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, scheme.background.copy(alpha = 0.92f), scheme.background), startY = 500f)))
        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(28.dp),
            verticalArrangement = Arrangement.Bottom,
        ) {
            Text("encore", fontFamily = CalSans, fontSize = 84.sp, lineHeight = 84.sp, letterSpacing = (-3).sp, modifier = Modifier.rise(0))
            Text(
                "Your FLAC library, straight from Google Drive. Bit-perfect.",
                style = MaterialTheme.typography.headlineSmall, color = scheme.onSurfaceVariant, modifier = Modifier.rise(1),
            )
            Spacer(Modifier.height(28.dp))
            Feature(Icons.Rounded.GraphicEq, "Lossless, byte for byte", "Drive sends the original file. Nothing is converted.", Modifier.rise(2))
            Feature(Icons.Rounded.Usb, "Bit-perfect to your USB DAC", "Untouched samples at the file's own rate (Android 14+).", Modifier.rise(3))
            Feature(Icons.Rounded.CloudOff, "Favourites go offline", "Heart a song and it's saved on your phone.", Modifier.rise(4))
            Spacer(Modifier.height(28.dp))
            Box(Modifier.rise(5)) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(68.dp)
                        .clip(CircleShape)
                        .background(scheme.primary)
                        .bouncyClick(enabled = !busy, pressedScale = 0.95f, onClick = onSignIn),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AnimatedContent(busy, label = "signin") { b ->
                        if (b) LoadingIndicator(Modifier.size(44.dp), color = scheme.onPrimary)
                        else Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(30.dp).clip(CircleShape).background(Color.White), contentAlignment = Alignment.Center) {
                                Text("G", fontWeight = FontWeight.Black, color = Color(0xFF4285F4), fontSize = 18.sp)
                            }
                            Spacer(Modifier.width(14.dp))
                            Text("Continue with Google", style = MaterialTheme.typography.titleLarge, color = scheme.onPrimary)
                        }
                    }
                }
            }
            AnimatedVisibility(error != null) {
                Text(
                    error ?: "", color = scheme.error, style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 14.dp),
                )
            }
        }
    }
}

@Composable
private fun Feature(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, body: String, modifier: Modifier) {
    Row(modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(48.dp).clip(PolygonShape(MaterialShapes.Cookie9Sided)).background(MaterialTheme.colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null, tint = MaterialTheme.colorScheme.onSecondaryContainer) }
        Spacer(Modifier.width(16.dp))
        Column {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun FolderPickerScreen(initial: List<FolderRef>, onBack: (() -> Unit)?, onDone: (List<FolderRef>) -> Unit) {
    val app = EncoreApp.instance
    val scheme = MaterialTheme.colorScheme
    var tab by remember { mutableIntStateOf(0) }
    val path = remember { mutableStateListOf<FolderRef>() }
    val selected = remember { mutableStateListOf<FolderRef>().apply { addAll(initial) } }
    var folders by remember { mutableStateOf<List<DriveFile>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val here = path.lastOrNull()

    LaunchedEffect(tab, here?.id) {
        folders = null; error = null
        folders = runCatching {
            withContext(Dispatchers.IO) {
                when {
                    here != null -> app.drive.children(here.id, foldersOnly = true)
                    tab == 0 -> app.drive.children("root", foldersOnly = true)
                    else -> app.drive.sharedFolders()
                }
            }
        }.onFailure { error = it.message }.getOrNull() ?: emptyList()
    }

    Column(Modifier.fillMaxSize().background(scheme.background).statusBarsPadding()) {
        Row(Modifier.padding(start = 8.dp, top = 8.dp, end = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null || path.isNotEmpty()) {
                IconButton(onClick = { if (path.isNotEmpty()) path.removeAt(path.lastIndex) else onBack?.invoke() }) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back")
                }
            } else Spacer(Modifier.width(12.dp))
        }
        Text("Where's your music?", style = MaterialTheme.typography.displaySmall, modifier = Modifier.padding(horizontal = 24.dp))
        Text(
            "Pick one or more folders. Everything inside them, subfolders too, becomes your library.",
            style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        )
        Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(tab == 0, { tab = 0; path.clear() }, { Text("My Drive") }, leadingIcon = { Icon(Icons.Rounded.Folder, null, Modifier.size(18.dp)) }, shape = CircleShape)
            FilterChip(tab == 1, { tab = 1; path.clear() }, { Text("Shared with me") }, leadingIcon = { Icon(Icons.Rounded.FolderShared, null, Modifier.size(18.dp)) }, shape = CircleShape)
        }
        // Breadcrumb
        LazyRow(contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            item {
                Text(
                    if (tab == 0) "My Drive" else "Shared", style = MaterialTheme.typography.labelLarge,
                    color = if (path.isEmpty()) scheme.primary else scheme.onSurfaceVariant,
                    modifier = Modifier.clip(CircleShape).clickable { path.clear() }.padding(6.dp),
                )
            }
            itemsIndexed(path.toList()) { i, f ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.ChevronRight, null, Modifier.size(16.dp), tint = scheme.onSurfaceVariant)
                    Text(
                        f.name, style = MaterialTheme.typography.labelLarge,
                        color = if (i == path.lastIndex) scheme.primary else scheme.onSurfaceVariant,
                        modifier = Modifier.clip(CircleShape).clickable { while (path.size > i + 1) path.removeAt(path.lastIndex) }.padding(6.dp),
                    )
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val list = folders
            when {
                error != null -> Text("Couldn't load folders: $error", color = scheme.error, modifier = Modifier.padding(24.dp))
                list == null -> LoadingIndicator(Modifier.align(Alignment.Center).size(72.dp))
                list.isEmpty() -> Text(
                    "No folders here.", color = scheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.Center),
                )
                else -> LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                    itemsIndexed(list, key = { _, f -> f.id }) { i, f ->
                        val ref = FolderRef(f.id, f.name)
                        val sel = selected.any { it.id == f.id }
                        FolderRow(f.name, i, sel, Modifier.animateItem(), onOpen = { path.add(ref) }) {
                            if (sel) selected.removeAll { it.id == f.id } else selected.add(ref)
                        }
                    }
                }
            }
        }
        // Bottom action
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp))
                .background(scheme.surfaceContainer).navigationBarsPadding().padding(20.dp),
        ) {
            if (selected.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(selected.toList(), key = { it.id }) { f ->
                        Text(
                            f.name + "  ✕", style = MaterialTheme.typography.labelLarge, color = scheme.onSecondaryContainer,
                            modifier = Modifier.animateItem().clip(CircleShape).background(scheme.secondaryContainer)
                                .clickable { selected.removeAll { it.id == f.id } }.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            val enabled = selected.isNotEmpty()
            val bg by animateColorAsState(if (enabled) scheme.primary else scheme.surfaceContainerHighest, label = "go")
            Box(
                Modifier.fillMaxWidth().height(64.dp).clip(CircleShape).background(bg)
                    .bouncyClick(enabled = enabled, pressedScale = 0.95f) { onDone(selected.toList()) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (enabled) "Use ${selected.size} folder${if (selected.size == 1) "" else "s"}" else "Select a folder",
                    style = MaterialTheme.typography.titleMedium,
                    color = if (enabled) scheme.onPrimary else scheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun FolderRow(name: String, index: Int, selected: Boolean, modifier: Modifier, onOpen: () -> Unit, onToggle: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val morph = remember { Morph(MaterialShapes.Circle, MaterialShapes.Cookie9Sided) }
    val t by animateFloatAsState(if (selected) 1f else 0f, spring(0.45f, 300f), label = "sel")
    Row(
        modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(48.dp).clip(PolygonShape(funShape(index))).background(scheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Rounded.Folder, null, tint = scheme.primary) }
        Spacer(Modifier.width(16.dp))
        Text(name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Box(
            Modifier.size(44.dp).bouncyClick(onClick = onToggle),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier.size(34.dp).graphicsLayer { rotationZ = t * 90f }
                    .clip(MorphShape(morph, t))
                    .background(if (selected) scheme.primary else scheme.surfaceContainerHighest),
            )
            if (selected) Icon(Icons.Rounded.Check, "Selected", tint = scheme.onPrimary, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
fun ScanScreen(onFinish: () -> Unit, onRetry: () -> Unit) {
    val app = EncoreApp.instance
    val p by app.scanner.progress.collectAsState()
    val scheme = MaterialTheme.colorScheme
    val prog = p ?: return
    val done = prog.phase == ScanPhase.Done
    val spin by rememberInfiniteTransition(label = "scan").animateFloat(
        0f, 360f, infiniteRepeatable(tween(9000, easing = LinearEasing)), label = "r",
    )
    Box(Modifier.fillMaxSize().background(scheme.background)) {
        BlobBackdrop(
            listOf(scheme.primary.copy(alpha = 0.3f), scheme.tertiary.copy(alpha = 0.25f), scheme.secondary.copy(alpha = 0.25f)),
            Modifier.fillMaxSize(),
        )
        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(40.dp))
            Box(Modifier.size(150.dp), contentAlignment = Alignment.Center) {
                AnimatedContent(done, transitionSpec = { scaleIn(spring(0.4f, 200f)) + fadeIn() togetherWith fadeOut() }, label = "scanicon") { d ->
                    if (d) {
                        Box(
                            Modifier.size(140.dp).clip(PolygonShape(MaterialShapes.SoftBurst, rotation = spin)).background(scheme.primary),
                            contentAlignment = Alignment.Center,
                        ) { Icon(Icons.Rounded.Check, null, Modifier.size(64.dp), tint = scheme.onPrimary) }
                    } else LoadingIndicator(Modifier.size(150.dp))
                }
            }
            Spacer(Modifier.height(24.dp))
            AnimatedContent(
                prog.phase,
                transitionSpec = { (slideInVertically { it } + fadeIn()) togetherWith (slideOutVertically { -it } + fadeOut()) },
                label = "phase",
            ) { ph ->
                Text(
                    when (ph) {
                        ScanPhase.Listing -> "Exploring your folders"
                        ScanPhase.Reading -> "Reading tags & covers"
                        ScanPhase.Covers -> "Finding missing covers"
                        ScanPhase.Done -> "Your library is ready"
                        ScanPhase.Failed -> "Something went wrong"
                    },
                    style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center,
                )
            }
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                Counter(prog.folders, "folders")
                Counter(prog.found, "songs")
                Counter(prog.covers.size, "covers")
            }
            if (prog.phase == ScanPhase.Reading && prog.total > 0) {
                Spacer(Modifier.height(16.dp))
                val f by animateFloatAsState(prog.done / prog.total.toFloat(), spring(), label = "read")
                androidx.compose.material3.LinearWavyProgressIndicator(progress = { f }, modifier = Modifier.fillMaxWidth(0.8f))
                Text("${prog.done} / ${prog.total}", style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
            }
            Text(
                prog.current, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp),
            )
            prog.error?.let { Text(it, color = scheme.error, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 12.dp)) }
            Spacer(Modifier.height(20.dp))
            // Covers pop in as they're found.
            LazyVerticalGrid(GridCells.Fixed(4), Modifier.weight(1f).fillMaxWidth(), userScrollEnabled = false) {
                items(prog.covers.takeLast(16).reversed(), key = { it }) { c ->
                    val k = remember { Animatable(0f) }
                    LaunchedEffect(Unit) { k.animateTo(1f, spring(0.45f, 220f)) }
                    ArtImage(
                        c,
                        Modifier.animateItem().padding(4.dp).aspectRatio(1f).graphicsLayer {
                            scaleX = k.value; scaleY = k.value; rotationZ = (1 - k.value) * -30f
                        },
                        PolygonShape(funShape(c.hashCode())), size = 200,
                    )
                }
            }
            if (done || prog.phase == ScanPhase.Failed) {
                Box(
                    Modifier.fillMaxWidth().height(64.dp).clip(CircleShape).background(scheme.primary)
                        .bouncyClick(pressedScale = 0.95f) { if (done) onFinish() else onRetry() },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(if (done) "Start listening" else "Try again", style = MaterialTheme.typography.titleMedium, color = scheme.onPrimary)
                }
            }
        }
    }
}

@Composable
private fun Counter(n: Int, label: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        AnimatedContent(
            n,
            transitionSpec = { (slideInVertically { it } + fadeIn(tween(120))) togetherWith (slideOutVertically { -it } + fadeOut(tween(120))) },
            label = "count",
        ) { v -> Text("$v", style = MaterialTheme.typography.headlineLarge, color = MaterialTheme.colorScheme.primary) }
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
