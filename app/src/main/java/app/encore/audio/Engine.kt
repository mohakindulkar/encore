package app.encore.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import app.encore.library.Track
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.pow
import kotlin.math.roundToInt

enum class RepeatMode { Off, All, One }

data class PlayerState(
    val queue: List<Track> = emptyList(),
    val index: Int = 0,
    val playWhenReady: Boolean = false,
    val buffering: Boolean = false,
    val ended: Boolean = false,
    val shuffle: Boolean = false,
    val repeat: RepeatMode = RepeatMode.Off,
    val output: OutputStatus? = null,
    val error: String? = null,
    val downloaded: Float = 0f,
    val speed: Float = 1f,
    /** Semitones, -12..12. */
    val transpose: Int = 0,
    /** Encore's own volume, used while its USB driver drives the DAC. */
    val volume: Float = 0.35f,
    /** The EQ is on and changing the sound (so output isn't bit-perfect). */
    val eq: Boolean = false,
    /** Normalizer gain for the song being heard (dB). */
    val normDb: Float = 0f,
    /** The normalizer uses the DAC's hardware volume, so samples stay bit-perfect. */
    val normHardware: Boolean = false,
) {
    val current: Track? get() = queue.getOrNull(index)
}

/**
 * The player. One thread decodes and writes to [AudioOutput]; commands are queued to it. Tracks with
 * the same format play back-to-back in one stream (gapless). Position is derived from what the
 * DAC has actually played, so the UI and visualizer stay in sync with your ears.
 */
class Engine(
    private val ctx: Context,
    private val openSource: (Track) -> ByteSource,
    private val isLocal: (Track) -> Boolean,
    private val onHeard: (Track) -> Unit,
    private val driver: () -> Int,
    private val normalize: () -> Boolean,
    initialVolume: Float,
    private val saveVolume: (Float) -> Unit,
) {
    private val _state = MutableStateFlow(PlayerState())
    val state: StateFlow<PlayerState> = _state

    private val output = AudioOutput(ctx)
    val eq = Equalizer()
    private val tempo = Tempo()
    private val loudness = LoudnessStore(ctx)
    private val am = ctx.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())

    private sealed interface Cmd {
        data class SetQueue(val tracks: List<Track>, val start: Int, val play: Boolean, val shuffle: Boolean?) : Cmd
        data class Insert(val tracks: List<Track>, val next: Boolean) : Cmd
        data object Play : Cmd
        data object Pause : Cmd
        data class Seek(val ms: Long) : Cmd
        data class Jump(val index: Int, val ms: Long) : Cmd
        data object Next : Cmd
        data object Prev : Cmd
        data class Shuffle(val on: Boolean) : Cmd
        data class Repeat(val mode: RepeatMode) : Cmd
        data class Remove(val index: Int) : Cmd
        data class Move(val from: Int, val to: Int) : Cmd
        data object Reconfigure : Cmd
        data class Tempo(val speed: Float, val semis: Int) : Cmd
        data object ReleaseOutput : Cmd
        data object Norm : Cmd
        data object Stop : Cmd
    }

    private val cmds = LinkedBlockingQueue<Cmd>()

    // ---- engine-thread state ----
    @Volatile private var queue: List<Track> = emptyList()
    private var original: List<Track> = emptyList()
    @Volatile private var shuffle = false
    @Volatile private var repeat = RepeatMode.Off
    @Volatile private var playWhenReady = false
    @Volatile private var speed = 1f
    @Volatile private var semis = 0
    @Volatile private var volume = initialVolume.coerceIn(0f, 1f)

    // Speed and Transpose run inside Encore (see Tempo), so the output itself never changes for them.
    private fun prefs() = OutputPrefs(driver(), 1f, 1f, volume)
    private fun pitchRatio() = 2f.pow(semis / 12f)

    @Volatile private var decIndex = -1
    @Volatile private var decoder: Decoder? = null
    @Volatile private var source: ByteSource? = null
    private var startTarget = 0L
    private var decodedUpTo = 0L
    private var prefetch: Pair<String, ByteSource>? = null

    // What is being heard (shared with the ticker).
    private val lock = Any()
    @Volatile private var heardIndex = 0
    @Volatile private var segStart = 0L      // output frame where the heard track's segment starts
    @Volatile private var segFrame = 0L      // track frame at segStart
    @Volatile private var segRate = 44100
    @Volatile private var segSpeed = 1f     // track frames per output frame
    @Volatile private var boundary = -1L     // output frame where decIndex's track begins (gapless)
    @Volatile private var boundaryRate = 44100
    @Volatile private var finished = false   // everything decoded, waiting for the DAC to finish
    @Volatile private var heardCounted = false
    @Volatile private var lastError: String? = null

    // Normalizer, for the track being decoded.
    private var meter: LoudnessMeter? = null
    private var meterFromStart = false
    private var known: Loudness? = null
    @Volatile private var decGainDb = 0f
    @Volatile private var heardGainDb = 0f
    private var lastAdapt = 0.0

    private val wake = (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "encore:play").apply { setReferenceCounted(false) }
    @Suppress("DEPRECATION")
    private val wifi = (ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
        .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "encore:stream").apply { setReferenceCounted(false) }

    private var resumeOnFocus = false
    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(output.attrs)
        .setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener { f ->
            when (f) {
                AudioManager.AUDIOFOCUS_LOSS -> { resumeOnFocus = false; pause() }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                    resumeOnFocus = _state.value.playWhenReady; pause()
                }
                AudioManager.AUDIOFOCUS_GAIN -> if (resumeOnFocus) { resumeOnFocus = false; play() }
            }
        }
        .build()

    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { pause() }
    }

    private val thread = Thread(::loop, "encore-engine").apply {
        priority = Thread.MAX_PRIORITY
        isDaemon = true
        start()
    }

    init {
        ctx.registerReceiver(noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        am.registerAudioDeviceCallback(object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) {
                if (ownUsbChange()) return
                if (added.any { it.isUsb() }) send(Cmd.Reconfigure)
            }
            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) {
                // Taking over the DAC makes Android see it disappear: that's us, not an unplug.
                if (ownUsbChange()) return
                if (removed.any { it.isUsb() }) { pause(); send(Cmd.Reconfigure) }
            }
        }, main)
        output.usb.onGranted = { send(Cmd.Reconfigure) }
        output.usb.onDetached = { pause(); send(Cmd.Reconfigure) }
        tick()
    }

    private fun ownUsbChange() = output.mode == OutputMode.Direct || output.usb.dac != null ||
        System.currentTimeMillis() < output.usb.busyUntil

    private fun AudioDeviceInfo.isUsb() = type == AudioDeviceInfo.TYPE_USB_HEADSET || type == AudioDeviceInfo.TYPE_USB_DEVICE

    // ---- public API (any thread) ----

    fun setQueue(tracks: List<Track>, start: Int = 0, play: Boolean = true, shuffle: Boolean? = null) =
        send(Cmd.SetQueue(tracks, start, play, shuffle))
    fun playNext(tracks: List<Track>) = send(Cmd.Insert(tracks, true))
    fun addToQueue(tracks: List<Track>) = send(Cmd.Insert(tracks, false))
    fun play() = send(Cmd.Play)
    fun pause() = send(Cmd.Pause)
    fun toggle() = if (_state.value.playWhenReady) pause() else play()
    fun seekTo(ms: Long) = send(Cmd.Seek(ms))
    fun jumpTo(index: Int, ms: Long = 0) = send(Cmd.Jump(index, ms))
    fun next() = send(Cmd.Next)
    fun previous() = send(Cmd.Prev)
    fun setShuffle(on: Boolean) = send(Cmd.Shuffle(on))
    fun setRepeat(mode: RepeatMode) = send(Cmd.Repeat(mode))
    fun remove(index: Int) = send(Cmd.Remove(index))
    fun move(from: Int, to: Int) = send(Cmd.Move(from, to))
    fun reconfigure() = send(Cmd.Reconfigure)
    fun setSpeed(s: Float) = send(Cmd.Tempo(s.coerceIn(0.5f, 2f), semis))
    fun setTranspose(st: Int) = send(Cmd.Tempo(speed, st.coerceIn(-12, 12)))
    fun resetTempo() = send(Cmd.Tempo(1f, 0))

    /** Encore's own volume (USB driver only). Applies immediately. */
    fun setVolume(v: Float) {
        val nv = (v.coerceIn(0f, 1f) * 1000).roundToInt() / 1000f
        if (nv == volume && _state.value.volume == nv) return
        volume = nv
        output.setVolume(volume)
        // Saved once the keys go quiet, not on every step.
        main.removeCallbacks(saveVolumeNow)
        main.postDelayed(saveVolumeNow, 600)
        _state.update { it.copy(volume = volume) }
    }
    private val saveVolumeNow = Runnable { saveVolume(volume) }
    fun adjustVolume(delta: Float) = setVolume(volume + delta)
    /** Ticks each time the volume keys are used, so the UI can show its volume panel. */
    val volumeEvents = MutableStateFlow(0L)
    fun showVolume() { volumeEvents.value = System.nanoTime() }
    val directActive get() = output.mode == OutputMode.Direct

    /** Grant flow from Settings: asks for USB permission again. */
    fun requestUsbAccess() {
        output.usb.findDevice()?.let { if (output.usb.hasPermission(it)) send(Cmd.Reconfigure) else output.usb.requestPermission(it, force = true) }
    }
    fun usbDeviceName(): String? = output.usb.deviceName()
    fun stop() = send(Cmd.Stop)
    /** Gives a USB DAC back to Android (e.g. when the app goes away); playback resumes where it was. */
    fun releaseOutput() = send(Cmd.ReleaseOutput)
    /** The normalizer setting changed. */
    fun normalizeChanged() = send(Cmd.Norm)

    private fun send(c: Cmd) {
        cmds.add(c)
        if (c != Cmd.Play && c !is Cmd.Insert && c !is Cmd.Repeat && c !is Cmd.Tempo && c != Cmd.Norm) source?.abort()
    }

    /** Position in the track being heard. */
    fun positionMs(): Long {
        synchronized(lock) {
            val head = output.head()
            val rate = segRate.coerceAtLeast(1)
            val frames = segFrame + ((head - segStart).coerceAtLeast(0) * segSpeed).toLong()
            val dur = _state.value.queue.getOrNull(heardIndex)?.durationMs ?: Long.MAX_VALUE
            return (frames * 1000 / rate).coerceIn(0, maxOf(0, dur))
        }
    }

    /** Output frames written but not yet heard: lets the visualizer show what is audible now. */
    fun lagFrames(): Long = (output.queued - output.head()).coerceAtLeast(0)

    /** Writes give way when a command is waiting or playback was paused. */
    private val yieldNow: () -> Boolean = { cmds.isNotEmpty() || !playWhenReady }

    // ---- engine thread ----

    private fun loop() {
        while (true) {
            try {
                val active = playWhenReady && queue.isNotEmpty() && !finished
                val c = if (active) cmds.poll() else cmds.poll(250, TimeUnit.MILLISECONDS)
                if (c != null) {
                    try {
                        handle(c)
                    } catch (e: InterruptedIOException) {
                        // Another command arrived while this one waited on the network.
                        closeDecoder()
                    }
                    publish()
                    continue
                }
                if (!active) continue
                try {
                    step()
                } catch (e: InterruptedIOException) {
                    // A command interrupted a blocked network read: resync the decoder.
                    runCatching { decoder?.seek(decodedUpTo) }.onFailure { closeDecoder() }
                }
            } catch (e: Throwable) {
                runCatching { fail(e) }
            }
        }
    }

    private fun fail(e: Throwable) {
        val pos = positionMs()
        closeDecoder()
        if (e is OutputLostException) {
            startTarget = pos
            lastError = "Your USB DAC stopped responding. Playback paused. Replug it and press play."
            playWhenReady = false
            runCatching { output.release() }
        } else if (e is IOException) {
            startTarget = pos
            // Most likely the network: pause here and let the user retry.
            lastError = "Can't reach Google Drive right now. Check your connection."
            playWhenReady = false
            output.pause()
        } else {
            lastError = "Couldn't play ${queue.getOrNull(heardIndex)?.title ?: "this file"}: " +
                (e.message ?: e.javaClass.simpleName)
            output.flush()
            if (heardIndex + 1 < queue.size) {
                synchronized(lock) { heardIndex += 1; boundary = -1 }
                startTarget = 0
            } else {
                playWhenReady = false
            }
        }
        publish()
    }

    private fun step() {
        if (decoder == null) {
            val i = heardIndex.coerceIn(0, queue.lastIndex)
            startAt(i, startTarget)
            return
        }
        if (output.hasPending) {
            if (playWhenReady) output.play()
            if (!output.pump(yieldNow)) return
        }
        val d = decoder!!
        val chunk = d.read()
        if (chunk == null) {
            onDecoderEnd()
            return
        }
        if (!output.isOpen) {
            output.configure(d.format, prefs(), d.lossless)
            synchronized(lock) { segStart = 0; segRate = d.format.sampleRate }
            applyGain(heard = true)
            publish()
        }
        measure(chunk, d.format)
        if (playWhenReady) output.play()
        eq.process(chunk, d.format)
        if (tempo.active) {
            val o = tempo.process(chunk, d.format)
            if (o.frames > 0) output.queue(o)
        } else output.queue(chunk)
        decodedUpTo = chunk.startFrame + chunk.frames
        output.pump(yieldNow)
        maybePrefetch()
    }

    /** Current decoder ran out: continue gaplessly with the next track if possible. */
    private fun onDecoderEnd() {
        saveLoudness()
        // Speed/Transpose holds a little audio back: let it out before the track boundary.
        val ef = decoder?.format
        if (tempo.active && ef != null && output.isOpen) {
            val o = tempo.drain(ef)
            if (o.frames > 0) { output.queue(o); output.pump { cmds.isNotEmpty() } }
        }
        val nextIdx = when {
            repeat == RepeatMode.One -> decIndex
            decIndex + 1 < queue.size -> decIndex + 1
            repeat == RepeatMode.All && queue.isNotEmpty() -> 0
            else -> -1
        }
        closeDecoder()
        if (nextIdx < 0) {
            finished = true
            return
        }
        decIndex = nextIdx
        openDecoder(0)
        val d = decoder ?: return
        beginLoudness(fromStart = true)
        val f = output.format
        if (f != null && f == d.format && output.isOpen) {
            // Gapless: next track starts where this one's samples end.
            synchronized(lock) { boundary = output.queued; boundaryRate = d.format.sampleRate }
            applyGain(heard = false)
        } else {
            // Different format: let the DAC finish, then switch.
            waitForDrain()
            output.close()
            synchronized(lock) {
                heardIndex = decIndex
                segStart = 0; segFrame = 0; boundary = -1
                heardCounted = false
            }
            publish()
        }
    }

    private fun waitForDrain() {
        if (!output.pump { cmds.isNotEmpty() }) return
        val deadline = System.currentTimeMillis() + 3_000 +
            (output.written - output.head()) * 1000 / (output.format?.sampleRate ?: 44100)
        while (output.head() < output.written && System.currentTimeMillis() < deadline) {
            if (cmds.isNotEmpty()) return
            Thread.sleep(10)
        }
    }

    private fun closeDecoder() {
        val d = decoder
        if (d != null) runCatching { d.close() } else source?.let { runCatching { it.close() } }
        decoder = null
        source = null
    }

    private fun openDecoder(startMs: Long) {
        val t = queue[decIndex]
        val src = prefetch?.takeIf { it.first == t.id }?.second?.also { prefetch = null } ?: openSource(t)
        source = src
        val d = try {
            openDecoder(t.ext, src).also { if (startMs > 0) it.seek(startMs * it.format.sampleRate / 1000) }
        } catch (e: Throwable) {
            runCatching { src.close() }
            source = null
            throw e
        }
        decoder = d
        decodedUpTo = startMs * d.format.sampleRate / 1000
    }

    /** Starts playing [index] at [ms], dropping anything queued in the output. */
    private fun startAt(index: Int, ms: Long) {
        closeDecoder()
        startTarget = ms
        finished = false
        if (index !in queue.indices) { publish(); return }
        decIndex = index
        output.flush()
        eq.reset()
        tempo.set(speed, pitchRatio())
        tempo.reset()
        synchronized(lock) {
            heardIndex = index
            segStart = 0
            segSpeed = speed
            boundary = -1
            heardCounted = false
        }
        lastError = null
        publish()
        openDecoder(ms)
        val d = decoder!!
        if (output.format != d.format || !output.isOpen) {
            output.configure(d.format, prefs(), d.lossless)
        }
        synchronized(lock) { segFrame = decodedUpTo; segRate = d.format.sampleRate }
        beginLoudness(fromStart = ms == 0L)
        applyGain(heard = true)
        eq.reset()
        startTarget = 0
        publish()
    }

    // ---- normalizer ----

    private fun beginLoudness(fromStart: Boolean) {
        val t = queue.getOrNull(decIndex) ?: return
        val f = decoder?.format ?: return
        meter = LoudnessMeter(f.sampleRate, f.channels)
        meterFromStart = fromStart
        lastAdapt = 0.0
        known = loudness.get(t.id) ?: t.rgGain.takeIf { !it.isNaN() }?.let { Normalizer.fromReplayGain(it, t.rgPeak) }
        decGainDb = if (!normalize()) 0f else Normalizer.gainDb(known ?: Loudness(Normalizer.GUESS_LUFS, 0f))
    }

    /**
     * Puts the decoded track's gain where it belongs: the DAC's hardware volume when it has one
     * (bit-perfect), else the digital stage. [heard]: that track is the one playing now.
     */
    private fun applyGain(heard: Boolean) {
        if (output.hardwareGain) {
            eq.gainDb = 0f
            if (heard) { heardGainDb = decGainDb; output.setHardwareTrackGain(decGainDb) }
        } else {
            eq.gainDb = decGainDb
            output.setHardwareTrackGain(0f)
            if (heard) heardGainDb = decGainDb
        }
    }

    /** Measures as it decodes; for a song never measured, the gain follows the measurement. */
    private fun measure(c: PcmChunk, f: PcmFormat) {
        val m = meter ?: return
        m.push(c.data, c.frames, f.bitDepth)
        if (known != null || !normalize()) return
        val sec = m.seconds
        if (sec < 3.0 || sec - lastAdapt < 1.0) return
        val lufs = m.integrated()
        if (lufs.isNaN()) return
        val target = Normalizer.gainDb(Loudness(lufs.toFloat(), m.peak.toFloat()))
        // First estimate lands at once (at 3 s); after that, glide at most 1 dB per second.
        val step = if (lastAdapt == 0.0) 99f else (sec - lastAdapt).toFloat()
        lastAdapt = sec
        val next = decGainDb + (target - decGainDb).coerceIn(-step, step)
        // The DAC's volume is only touched for changes you could hear (>= 0.5 dB).
        if (output.hardwareGain && kotlin.math.abs(next - heardGainDb) < 0.5f && lastAdapt > 3.5) { decGainDb = next; return }
        decGainDb = next
        applyGain(heard = decIndex == heardIndex && boundary < 0)
    }

    private fun saveLoudness() {
        val m = meter ?: return
        meter = null
        val t = queue.getOrNull(decIndex) ?: return
        val dur = t.durationMs / 1000.0
        if (!(meterFromStart && m.seconds >= dur * 0.95) && m.seconds < maxOf(60.0, dur * 0.6)) return
        val lufs = m.integrated()
        if (lufs.isNaN()) return
        val l = Loudness(lufs.toFloat(), m.peak.toFloat())
        loudness.put(t.id, l)
    }

    private fun maybePrefetch() {
        val src = source ?: return
        if (src.downloaded < 1f || prefetch != null) return
        val n = when {
            decIndex + 1 < queue.size -> decIndex + 1
            repeat == RepeatMode.All && queue.size > 1 -> 0
            else -> return
        }
        val t = queue[n]
        if (isLocal(t)) return
        prefetch = t.id to openSource(t)
    }

    private fun dropPrefetch() {
        prefetch?.second?.let { runCatching { it.close() } }
        prefetch = null
    }

    private fun handle(c: Cmd) {
        when (c) {
            is Cmd.SetQueue -> {
                dropPrefetch()
                original = c.tracks
                val sh = c.shuffle ?: shuffle
                shuffle = sh
                var start = c.start.coerceIn(0, maxOf(0, c.tracks.lastIndex))
                queue = if (sh && c.tracks.isNotEmpty()) {
                    val first = c.tracks[start]
                    val rest = c.tracks.filterIndexed { i, _ -> i != start }.shuffled()
                    start = 0
                    listOf(first) + rest
                } else c.tracks
                playWhenReady = c.play
                if (c.play) requestFocus()
                startAt(start, 0)
                if (c.play) output.play()
            }
            is Cmd.Insert -> {
                val at = if (c.next) (heardIndex + 1).coerceAtMost(queue.size) else queue.size
                if (queue.isEmpty()) {
                    queue = c.tracks; original = c.tracks
                    startAt(0, 0)
                } else {
                    queue = queue.take(at) + c.tracks + queue.drop(at)
                    original = original + c.tracks
                    if (decIndex >= at) decIndex += c.tracks.size
                    if (heardIndex >= at) synchronized(lock) { heardIndex += c.tracks.size }
                    dropPrefetch()
                    if (finished) finished = false
                }
            }
            Cmd.Play -> {
                if (queue.isEmpty()) return
                if (finished && output.head() >= output.written) {
                    // Ended: start the current track over.
                    startAt(heardIndex, 0)
                }
                playWhenReady = true
                requestFocus()
                output.play()
            }
            Cmd.Pause -> {
                playWhenReady = false
                output.pause()
            }
            is Cmd.Seek -> startAt(heardIndex, c.ms.coerceAtLeast(0))
            is Cmd.Jump -> {
                startAt(c.index, c.ms.coerceAtLeast(0))
                if (playWhenReady) output.play()
            }
            Cmd.Next -> {
                val n = when {
                    heardIndex + 1 < queue.size -> heardIndex + 1
                    repeat != RepeatMode.Off && queue.isNotEmpty() -> 0
                    else -> -1
                }
                if (n >= 0) startAt(n, 0)
            }
            Cmd.Prev -> {
                if (positionMs() > 3_000 || heardIndex == 0) startAt(heardIndex, 0)
                else startAt(heardIndex - 1, 0)
            }
            is Cmd.Shuffle -> {
                if (c.on == shuffle || queue.isEmpty()) { shuffle = c.on; publish(); return }
                shuffle = c.on
                val cur = queue[heardIndex]
                val newQueue = if (c.on) {
                    original = queue
                    listOf(cur) + queue.filterIndexed { i, _ -> i != heardIndex }.shuffled()
                } else original.ifEmpty { queue }
                remapQueue(newQueue, cur)
            }
            is Cmd.Repeat -> { repeat = c.mode; if (finished && c.mode != RepeatMode.Off) finished = false }
            is Cmd.Remove -> {
                if (c.index !in queue.indices) return
                val removed = queue[c.index]
                if (c.index == heardIndex) {
                    queue = queue.toMutableList().apply { removeAt(c.index) }
                    original = original - removed
                    if (queue.isEmpty()) { closeDecoder(); output.flush(); playWhenReady = false }
                    else startAt(c.index.coerceAtMost(queue.lastIndex), 0)
                } else {
                    val cur = queue[heardIndex]
                    original = original - removed
                    remapQueue(queue.toMutableList().apply { removeAt(c.index) }, cur)
                }
            }
            is Cmd.Move -> {
                if (c.from !in queue.indices || c.to !in queue.indices) return
                val cur = queue[heardIndex]
                val l = queue.toMutableList()
                l.add(c.to, l.removeAt(c.from))
                remapQueue(l, cur)
            }
            Cmd.Reconfigure -> {
                if (decoder != null || output.isOpen) {
                    val pos = positionMs()
                    output.close()
                    if (queue.isNotEmpty()) startAt(heardIndex, pos)
                    if (playWhenReady) output.play()
                }
            }
            is Cmd.Tempo -> {
                speed = c.speed; semis = c.semis
                // A slider drag sends many: only restart for the last one.
                if (cmds.peek() is Cmd.Tempo) return
                if ((decoder != null || output.isOpen) && queue.isNotEmpty()) {
                    // Restart where we are, with the new speed and pitch. The output stays open
                    // (Encore's USB driver keeps the DAC).
                    val pos = positionMs()
                    startAt(heardIndex, pos)
                    if (playWhenReady) output.play()
                } else tempo.set(speed, pitchRatio())
            }
            Cmd.Norm -> {
                if (decoder != null) {
                    known = known ?: queue.getOrNull(decIndex)?.let { loudness.get(it.id) }
                    val m = meter
                    val est = known ?: m?.integrated()?.takeIf { !it.isNaN() }?.let { Loudness(it.toFloat(), m.peak.toFloat()) }
                    decGainDb = if (!normalize()) 0f else Normalizer.gainDb(est ?: Loudness(Normalizer.GUESS_LUFS, 0f))
                    applyGain(heard = decIndex == heardIndex && boundary < 0)
                }
            }
            Cmd.ReleaseOutput -> {
                if (output.isOpen || output.usb.dac != null) {
                    val pos = positionMs()
                    closeDecoder()
                    output.release()
                    startTarget = pos
                }
            }
            Cmd.Stop -> {
                playWhenReady = false
                closeDecoder()
                dropPrefetch()
                output.release()
                queue = emptyList(); original = emptyList()
                synchronized(lock) { heardIndex = 0 }
            }
        }
        publish()
    }

    /** Swap in a reordered queue without interrupting the track being heard. */
    private fun remapQueue(newQueue: List<Track>, cur: Track) {
        val gaplessPending = boundary >= 0
        queue = newQueue
        val hi = newQueue.indexOfFirst { it.id == cur.id }.coerceAtLeast(0)
        synchronized(lock) { heardIndex = hi; boundary = -1 }
        dropPrefetch()
        if (decIndex != hi || gaplessPending) {
            // The decoder had moved on to a following track: go back to decoding the current one.
            val pos = positionMs()
            startAt(hi, pos)
            if (playWhenReady) output.play()
        } else decIndex = hi
    }

    private fun requestFocus() {
        am.requestAudioFocus(focusRequest)
    }

    // ---- state publishing (main thread ticker) ----

    private fun tick() {
        synchronized(lock) {
            val head = output.head()
            if (boundary >= 0 && head >= boundary) {
                segStart = boundary
                segFrame = 0
                segRate = boundaryRate
                boundary = -1
                heardIndex = decIndex.coerceAtLeast(0)
                heardCounted = false
                heardGainDb = decGainDb
                if (output.hardwareGain) output.setHardwareTrackGain(decGainDb)
            }
        }
        val s = _state.value
        val cur = s.queue.getOrNull(heardIndex)
        if (cur != null && !heardCounted && s.playWhenReady) {
            val pos = positionMs()
            if (pos > 30_000 || (cur.durationMs > 0 && pos > cur.durationMs / 2)) {
                heardCounted = true
                onHeard(cur)
            }
        }
        if (output.directFailed() && playWhenReady) {
            lastError = "Your USB DAC stopped responding. Playback paused. Replug it and press play."
            pause()
            send(Cmd.ReleaseOutput)
        }
        if (finished && playWhenReady && output.head() >= output.written) {
            playWhenReady = false
            output.pause()
            _state.update { it.copy(playWhenReady = false, ended = true) }
        }
        publish()
        // Locks only while playing.
        if (playWhenReady) {
            if (!wake.isHeld) wake.acquire(6 * 3600_000L)
            if (!wifi.isHeld) wifi.acquire()
        } else {
            if (wake.isHeld) wake.release()
            if (wifi.isHeld) wifi.release()
        }
        main.postDelayed(::tick, if (playWhenReady) 200 else 600)
    }

    @Volatile private var preview = false

    /** For screenshots/previews only: shows a fixed state instead of the real one. */
    fun previewState(s: PlayerState) { preview = true; _state.value = s }

    private fun publish() {
        if (preview) return
        val src = source
        val starving = playWhenReady && output.isOpen && output.head() >= output.written - 64 && src != null && src.downloaded < 1f
        val n = PlayerState(
            queue = queue,
            index = heardIndex.coerceIn(0, maxOf(0, queue.lastIndex)),
            playWhenReady = playWhenReady,
            buffering = starving || (playWhenReady && decoder != null && !output.isOpen),
            ended = finished && !playWhenReady,
            shuffle = shuffle,
            repeat = repeat,
            output = output.status,
            error = lastError,
            downloaded = if (decIndex == heardIndex) src?.downloaded ?: 1f else 1f,
            speed = speed,
            transpose = semis,
            volume = volume,
            eq = eq.active,
            normDb = heardGainDb,
            normHardware = output.hardwareGain,
        )
        if (n != _state.value) _state.value = n
    }

    /** Re-publishes state (e.g. after the EQ changed). */
    fun refresh() = main.post { publish() }

    fun clearError() { lastError = null; _state.update { it.copy(error = null) } }
}
