package app.encore.ui

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.spring
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import app.encore.EncoreApp
import app.encore.library.SmartKind
import app.encore.library.Track

sealed interface Dest {
    data object Home : Dest
    data object Albums : Dest
    data object Artists : Dest
    data object Songs : Dest
    data class Album(val key: String) : Dest
    data class Artist(val name: String) : Dest
    data class Smart(val kind: SmartKind) : Dest
    data object Search : Dest
    data object Settings : Dest
    data object Folders : Dest
    data object Eq : Dest
}

val Tabs = listOf(Dest.Home, Dest.Albums, Dest.Artists, Dest.Songs)

class Nav(
    val push: (Dest) -> Unit,
    val pop: () -> Unit,
    val tab: (Dest) -> Unit,
    val expandPlayer: () -> Unit,
) {
    private val engine get() = EncoreApp.instance.engine

    fun play(tracks: List<Track>, start: Int = 0, shuffle: Boolean = false) {
        if (tracks.isEmpty()) return
        engine.setQueue(tracks, start, play = true, shuffle = shuffle)
    }

    fun shuffle(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        engine.setQueue(tracks, (tracks.indices).random(), play = true, shuffle = true)
    }
}

val LocalNav = compositionLocalOf<Nav> { error("no nav") }
val LocalShared = compositionLocalOf<SharedTransitionScope?> { null }
val LocalAnimScope = compositionLocalOf<AnimatedVisibilityScope?> { null }

private val springBounds = BoundsTransform { _, _ -> spring(dampingRatio = 0.8f, stiffness = 380f) }

/** Shared-element hook: the same [key] on two screens morphs from one to the other. */
fun Modifier.shared(key: String): Modifier = composed {
    val s = LocalShared.current
    val a = LocalAnimScope.current
    if (s == null || a == null) this
    else with(s) {
        this@shared.sharedElement(
            sharedContentState = rememberSharedContentState(key),
            animatedVisibilityScope = a,
            boundsTransform = springBounds,
        )
    }
}

fun Modifier.sharedBounds(key: String): Modifier = composed {
    val s = LocalShared.current
    val a = LocalAnimScope.current
    if (s == null || a == null) this
    else with(s) {
        this@sharedBounds.sharedBounds(
            sharedContentState = rememberSharedContentState(key),
            animatedVisibilityScope = a,
            boundsTransform = springBounds,
            resizeMode = SharedTransitionScope.ResizeMode.scaleToBounds(),
        )
    }
}
