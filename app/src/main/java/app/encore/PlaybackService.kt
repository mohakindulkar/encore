package app.encore

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import app.encore.audio.Engine
import app.encore.audio.RepeatMode
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.io.File

/** Hosts the MediaSession: notification, lock screen, headset and Bluetooth buttons. */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate() {
        super.onCreate()
        val engine = EncoreApp.instance.engine
        val player = EnginePlayer(engine)
        // Only what the session shows, at most ~8 updates a second: holding a volume key or a
        // streaming download must not flood Android's media system (it runs the lock screen too).
        scope.launch {
            engine.state
                .map { s -> SessionView(s.queue, s.index, s.playWhenReady, s.buffering, s.ended, s.shuffle, s.repeat,
                    if (engine.directActive && EncoreApp.instance.library.settings.value.volumeKeys) (s.volume * EnginePlayer.VOL_STEPS).roundToInt() else -1) }
                .distinctUntilChanged()
                .conflate()
                .collect { player.refresh(); delay(120) }
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, player).setSessionActivity(open).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!EncoreApp.instance.engine.state.value.playWhenReady) stopSelf()
    }

    override fun onDestroy() {
        // Hand a USB DAC Encore was driving back to Android, so other apps can use it again.
        EncoreApp.instance.engine.releaseOutput()
        scope.cancel()
        session?.run { player.release(); release() }
        session = null
        super.onDestroy()
    }
}

/** Presents the Engine to Media3 as a Player. */
class EnginePlayer(private val engine: Engine) : SimpleBasePlayer(Looper.getMainLooper()) {

    fun refresh() = invalidateState()

    // The playlist is rebuilt only when the queue itself changes (it can be thousands of songs).
    private var itemsFor: List<app.encore.library.Track>? = null
    private var items: List<MediaItemData> = emptyList()

    private val commands = Player.Commands.Builder().addAll(
        Player.COMMAND_PLAY_PAUSE, Player.COMMAND_STOP, Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
        Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_NEXT,
        Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, Player.COMMAND_SEEK_TO_PREVIOUS,
        Player.COMMAND_SEEK_TO_MEDIA_ITEM, Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
        Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_TIMELINE, Player.COMMAND_GET_METADATA,
        Player.COMMAND_SET_SHUFFLE_MODE, Player.COMMAND_SET_REPEAT_MODE,
    ).build()

    // While Encore's USB driver holds the DAC, the session presents a "remote" volume so the
    // hardware volume keys (screen off or other apps open) drive Encore's volume.
    private val volCommands = Player.Commands.Builder().addAll(commands)
        .addAll(Player.COMMAND_GET_DEVICE_VOLUME, Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS, Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS)
        .build()
    private val remote = DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).setMinVolume(0).setMaxVolume(VOL_STEPS).build()

    override fun getState(): State {
        val s = engine.state.value
        val direct = engine.directActive && EncoreApp.instance.library.settings.value.volumeKeys
        if (itemsFor !== s.queue) { itemsFor = s.queue; items = s.queue.mapIndexed { i, t ->
            val meta = MediaMetadata.Builder()
                .setTitle(t.title).setArtist(t.artist).setAlbumTitle(t.album).setAlbumArtist(t.albumArtist)
                .setArtworkUri(t.art?.let { Uri.fromFile(File(it)) })
                .setIsPlayable(true).setIsBrowsable(false)
                .build()
            MediaItemData.Builder("$i:${t.id}")
                .setMediaItem(MediaItem.Builder().setMediaId(t.id).setMediaMetadata(meta).build())
                .setDurationUs(if (t.durationMs > 0) t.durationMs * 1000 else C.TIME_UNSET)
                .setIsSeekable(true)
                .build()
        } }
        val items = items
        val b = State.Builder()
            .setAvailableCommands(if (direct) volCommands else commands)
            .setPlaylist(items)
            .setPlayWhenReady(s.playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setShuffleModeEnabled(s.shuffle)
            .setRepeatMode(when (s.repeat) { RepeatMode.Off -> Player.REPEAT_MODE_OFF; RepeatMode.All -> Player.REPEAT_MODE_ALL; RepeatMode.One -> Player.REPEAT_MODE_ONE })
        if (direct) b.setDeviceInfo(remote).setDeviceVolume((s.volume * VOL_STEPS).roundToInt().coerceIn(0, VOL_STEPS))
        if (items.isEmpty()) {
            b.setPlaybackState(Player.STATE_IDLE)
        } else {
            b.setCurrentMediaItemIndex(s.index.coerceIn(0, items.lastIndex))
                .setContentPositionMs { engine.positionMs() }
                .setPlaybackState(
                    when {
                        s.ended -> Player.STATE_ENDED
                        s.buffering -> Player.STATE_BUFFERING
                        else -> Player.STATE_READY
                    }
                )
        }
        return b.build()
    }

    private fun done(): ListenableFuture<*> = Futures.immediateVoidFuture()

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (playWhenReady) engine.play() else engine.pause(); return done()
    }

    override fun handleStop(): ListenableFuture<*> { engine.pause(); return done() }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        val s = engine.state.value
        val pos = if (positionMs == C.TIME_UNSET) 0 else positionMs
        when (seekCommand) {
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> engine.next()
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> engine.previous()
            else -> if (mediaItemIndex != s.index) engine.jumpTo(mediaItemIndex, pos) else engine.seekTo(pos)
        }
        return done()
    }

    override fun handleSetShuffleModeEnabled(shuffleModeEnabled: Boolean): ListenableFuture<*> {
        engine.setShuffle(shuffleModeEnabled); return done()
    }

    override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> {
        engine.setRepeat(when (repeatMode) { Player.REPEAT_MODE_ONE -> RepeatMode.One; Player.REPEAT_MODE_ALL -> RepeatMode.All; else -> RepeatMode.Off })
        return done()
    }

    override fun handleSetDeviceVolume(deviceVolume: Int, flags: Int): ListenableFuture<*> {
        // Ignore echoes of the volume we already have (some volume panels send it back).
        val cur = (engine.state.value.volume * VOL_STEPS).roundToInt()
        if (deviceVolume != cur) engine.setVolume(deviceVolume / VOL_STEPS.toFloat())
        return done()
    }

    override fun handleIncreaseDeviceVolume(flags: Int): ListenableFuture<*> {
        engine.adjustVolume(1f / VOL_STEPS); return done()
    }

    override fun handleDecreaseDeviceVolume(flags: Int): ListenableFuture<*> {
        engine.adjustVolume(-1f / VOL_STEPS); return done()
    }

    override fun handleRelease(): ListenableFuture<*> = done()

    companion object { const val VOL_STEPS = 25 }
}

private data class SessionView(
    val queue: List<app.encore.library.Track>, val index: Int, val play: Boolean, val buffering: Boolean,
    val ended: Boolean, val shuffle: Boolean, val repeat: RepeatMode, val volStep: Int,
)
