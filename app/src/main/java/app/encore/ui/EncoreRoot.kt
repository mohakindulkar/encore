package app.encore.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.encore.EncoreApp
import app.encore.library.ScanPhase
import app.encore.ui.components.ArtCache
import app.encore.ui.components.PolygonShape
import app.encore.ui.components.bouncyClick
import app.encore.ui.components.funShape
import app.encore.ui.components.VolumePopup
import app.encore.ui.screens.EqScreen
import app.encore.ui.screens.AlbumScreen
import app.encore.ui.screens.AlbumsScreen
import app.encore.ui.screens.ArtistScreen
import app.encore.ui.screens.ArtistsScreen
import app.encore.ui.screens.FolderPickerScreen
import app.encore.ui.screens.FullPlayer
import app.encore.ui.screens.HomeScreen
import app.encore.ui.screens.MiniPlayer
import app.encore.ui.screens.ScanScreen
import app.encore.ui.screens.SearchScreen
import app.encore.ui.screens.SettingsScreen
import app.encore.ui.screens.SmartScreen
import app.encore.ui.screens.SongsScreen
import app.encore.ui.screens.WelcomeScreen
import app.encore.ui.theme.DefaultSeed
import app.encore.ui.theme.EncoreTheme
import kotlinx.coroutines.launch

class SignInUi(val busy: Boolean = false, val error: String? = null)

@Composable
fun EncoreRoot(signIn: SignInUi, onSignIn: () -> Unit, onSignOut: suspend () -> Unit) {
    val app = EncoreApp.instance
    val settings by app.library.settings.collectAsState()
    val loaded by app.library.loaded.collectAsState()
    val lib by app.library.data.collectAsState()
    val scan by app.scanner.progress.collectAsState()
    val player by app.engine.state.collectAsState()
    var fullScan by rememberSaveable { mutableStateOf(false) }

    var seed by remember { mutableStateOf(DefaultSeed) }
    LaunchedEffect(player.current?.art) {
        seed = player.current?.art?.let { ArtCache.seed(it) } ?: DefaultSeed
    }

    val startScan: (List<app.encore.library.FolderRef>) -> Unit = { folders ->
        app.library.updateSettings { it.copy(folders = folders) }
        app.scope.launch { app.scanner.scan(folders) }
    }

    EncoreTheme(seed) {
        Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
            val stage = when {
                !loaded -> -1
                !settings.signedIn -> 0
                settings.folders.isEmpty() -> 1
                fullScan || (lib.isEmpty && scan != null) -> 2
                else -> 3
            }
            AnimatedContent(
                stage,
                transitionSpec = {
                    (fadeIn(tween(500)) + scaleIn(spring(0.7f, 120f), initialScale = 0.9f)) togetherWith
                        (fadeOut(tween(300)) + scaleOut(targetScale = 1.08f))
                },
                label = "stage",
            ) { st ->
                when (st) {
                    -1 -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LoadingIndicator(Modifier.size(80.dp)) }
                    0 -> WelcomeScreen(signIn.busy, signIn.error, onSignIn)
                    1 -> FolderPickerScreen(emptyList(), null) { f -> fullScan = true; startScan(f) }
                    2 -> ScanScreen(
                        onFinish = { fullScan = false; app.scanner.dismiss() },
                        onRetry = { startScan(settings.folders) },
                    )
                    else -> MainShell(onSignOut, startScan)
                }
            }
            VolumePopup()
        }
    }
}

@Composable
private fun MainShell(onSignOut: suspend () -> Unit, startScan: (List<app.encore.library.FolderRef>) -> Unit) {
    val app = EncoreApp.instance
    val player by app.engine.state.collectAsState()
    val scan by app.scanner.progress.collectAsState()
    val settings by app.library.settings.collectAsState()
    var stack by remember { mutableStateOf(listOf<Dest>(Dest.Home)) }
    var forward by remember { mutableStateOf(true) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    val hasTrack = player.current != null

    val nav = remember {
        Nav(
            push = { d -> forward = true; stack = stack + d },
            pop = { if (stack.size > 1) { forward = false; stack = stack.dropLast(1) } },
            tab = { d -> forward = Tabs.indexOf(d) >= Tabs.indexOf(stack.first()); stack = listOf(d) },
            expandPlayer = { expanded = true },
        )
    }
    BackHandler(enabled = expanded || stack.size > 1) {
        if (expanded) expanded = false else nav.pop()
    }
    LaunchedEffect(hasTrack) { if (!hasTrack) expanded = false }

    CompositionLocalProvider(LocalNav provides nav) {
        SharedTransitionLayout(Modifier.fillMaxSize()) {
            CompositionLocalProvider(LocalShared provides this) {
                Box(Modifier.fillMaxSize()) {
                    AnimatedContent(
                        stack.last(),
                        transitionSpec = {
                            val tabSwitch = initialState in Tabs && targetState in Tabs
                            if (tabSwitch) {
                                (fadeIn(tween(260, 60)) + scaleIn(spring(0.8f, 300f), initialScale = 0.96f)) togetherWith fadeOut(tween(120))
                            } else if (forward) {
                                (slideInHorizontally(spring(0.85f, 320f, IntOffset.VisibilityThreshold)) { it / 3 } + fadeIn()) togetherWith
                                    (slideOutHorizontally { -it / 6 } + fadeOut())
                            } else {
                                (slideInHorizontally(spring(0.85f, 320f, IntOffset.VisibilityThreshold)) { -it / 3 } + fadeIn()) togetherWith
                                    (slideOutHorizontally { it / 6 } + fadeOut())
                            }
                        },
                        label = "page",
                    ) { dest ->
                        CompositionLocalProvider(LocalAnimScope provides this) {
                            when (dest) {
                                Dest.Home -> HomeScreen()
                                Dest.Albums -> AlbumsScreen()
                                Dest.Artists -> ArtistsScreen()
                                Dest.Songs -> SongsScreen()
                                is Dest.Album -> AlbumScreen(dest.key)
                                is Dest.Artist -> ArtistScreen(dest.name)
                                is Dest.Smart -> SmartScreen(dest.kind)
                                Dest.Search -> SearchScreen()
                                Dest.Settings -> SettingsScreen(onSignOut)
                                Dest.Eq -> EqScreen()
                                Dest.Folders -> FolderPickerScreen(settings.folders, onBack = { nav.pop() }) { f ->
                                    nav.pop(); startScan(f)
                                }
                            }
                        }
                    }

                    val showChrome = stack.last() != Dest.Folders
                    // Player: two layers that each animate (and reverse) on their own, sharing the
                    // cover art. No content swap, so an interrupted drag can't leave it half-way.
                    val full = expanded && hasTrack
                    if (showChrome) {
                        AnimatedVisibility(
                            !full,
                            enter = fadeIn(tween(220, 60)) + slideInVertically(spring(0.85f, 380f)) { it / 3 },
                            exit = fadeOut(tween(140)) + slideOutVertically(tween(220)) { it / 3 },
                            modifier = Modifier.align(Alignment.BottomCenter),
                        ) {
                            CompositionLocalProvider(LocalAnimScope provides this) {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .background(
                                    androidx.compose.ui.graphics.Brush.verticalGradient(
                                        listOf(Color.Transparent, MaterialTheme.colorScheme.background.copy(alpha = 0.92f), MaterialTheme.colorScheme.background),
                                    ),
                                )
                                .padding(top = 28.dp)
                                .navigationBarsPadding().padding(bottom = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            val s = scan
                            AnimatedVisibility(
                                s != null && s.phase != ScanPhase.Done && s.phase != ScanPhase.Failed,
                                enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut(),
                            ) {
                                Row(
                                    Modifier.padding(bottom = 8.dp).clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.tertiaryContainer)
                                        .padding(horizontal = 14.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    LoadingIndicator(Modifier.size(22.dp), color = MaterialTheme.colorScheme.onTertiaryContainer)
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        "Updating library · ${s?.done ?: 0}/${s?.total ?: 0}",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                                    )
                                }
                            }
                            AnimatedVisibility(
                                hasTrack,
                                enter = slideInVertically(spring(0.6f, 300f)) { it } + fadeIn(),
                                exit = slideOutVertically { it } + fadeOut(),
                            ) { MiniPlayer(Modifier.padding(bottom = 10.dp)) }
                            NavBar(stack.first(), stack.size == 1) { nav.tab(it) }
                        }
                            }
                        }
                    }
                    AnimatedVisibility(
                        full,
                        enter = fadeIn(tween(220)) + slideInVertically(spring(0.85f, 320f)) { it / 4 },
                        exit = fadeOut(tween(180)) + slideOutVertically(tween(240)) { it / 4 },
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        CompositionLocalProvider(LocalAnimScope provides this) {
                            FullPlayer(onCollapse = { expanded = false }, modifier = Modifier.fillMaxSize())
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NavBar(current: Dest, atRoot: Boolean, onTab: (Dest) -> Unit) {
    val nav = LocalNav.current
    val items = listOf(
        Triple(Dest.Home, Icons.Rounded.Home, "Home"),
        Triple(Dest.Albums, Icons.Rounded.Album, "Albums"),
        Triple(Dest.Artists, Icons.Rounded.Person, "Artists"),
        Triple(Dest.Songs, Icons.Rounded.MusicNote, "Songs"),
    )
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            Modifier
                .shadow(20.dp, CircleShape)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .padding(6.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            items.forEach { (d, icon, label) ->
                val sel = current == d
                val bg by animateColorAsState(if (sel) MaterialTheme.colorScheme.primaryContainer else Color.Transparent, label = "navbg")
                Row(
                    Modifier
                        .height(52.dp)
                        .clip(CircleShape)
                        .background(bg)
                        .bouncyClick(pressedScale = 0.9f) { if (!sel || !atRoot) onTab(d) }
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        icon, label,
                        tint = if (sel) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    AnimatedVisibility(
                        sel,
                        enter = expandHorizontally(spring(0.7f, 400f)) + fadeIn(),
                        exit = shrinkHorizontally(spring(0.9f, 500f)) + fadeOut(),
                    ) {
                        Text(
                            label, style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                }
            }
        }
        Box(
            Modifier
                .size(60.dp)
                .shadow(20.dp, PolygonShape(funShape(0)))
                .clip(PolygonShape(funShape(0)))
                .background(MaterialTheme.colorScheme.tertiaryContainer)
                .bouncyClick { nav.push(Dest.Search) },
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Rounded.Search, "Search", tint = MaterialTheme.colorScheme.onTertiaryContainer) }
    }
}

@Suppress("unused")
private val pillShape = RoundedCornerShape(50)
