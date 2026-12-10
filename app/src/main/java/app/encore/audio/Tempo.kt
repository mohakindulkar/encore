package app.encore.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Speed and Transpose inside Encore, on the decoded samples (float, via Sonic), so they work with
 * every output, Encore's USB driver included, instead of handing the DAC to Android's mixer.
 * Output length is input length / speed; pitch moves by [pitch] without changing length.
 */
class Tempo {
    @Volatile var speed = 1f; private set
    @Volatile var pitch = 1f; private set
    val active get() = speed != 1f || pitch != 1f

    private var sonic: SonicAudioProcessor? = null
    private var fmt: PcmFormat? = null
    private var inBuf: ByteBuffer = ByteBuffer.allocateDirect(0)
    private var out = PcmChunk(IntArray(0), 0, 0)

    /** Takes effect at the next [reset] (the engine restarts playback at the current position). */
    fun set(speed: Float, pitch: Float) { this.speed = speed; this.pitch = pitch }

    /** Drops buffered audio and applies the current speed and pitch. */
    fun reset() {
        sonic?.let { s ->
            s.setSpeed(speed); s.setPitch(pitch)
            s.flush(AudioProcessor.StreamMetadata.DEFAULT)
        }
    }

    private fun ensure(f: PcmFormat): SonicAudioProcessor {
        val s = sonic
        if (s != null && f == fmt) return s
        s?.reset()
        return SonicAudioProcessor().also {
            it.setSpeed(speed); it.setPitch(pitch)
            it.configure(AudioProcessor.AudioFormat(f.sampleRate, f.channels, C.ENCODING_PCM_FLOAT))
            it.flush(AudioProcessor.StreamMetadata.DEFAULT)
            sonic = it; fmt = f
        }
    }

    /** Feeds [c]; returns whatever processed audio is ready (may be empty). The result is reused. */
    fun process(c: PcmChunk, f: PcmFormat): PcmChunk {
        val s = ensure(f)
        val n = c.frames * f.channels
        if (inBuf.capacity() < n * 4) inBuf = ByteBuffer.allocateDirect(n * 4 * 2).order(ByteOrder.nativeOrder())
        inBuf.clear()
        val inv = 1f / (1L shl (f.bitDepth - 1)).toFloat()
        val d = c.data
        for (i in 0 until n) inBuf.putFloat(d[i] * inv)
        inBuf.flip()
        while (inBuf.hasRemaining()) {
            s.queueInput(inBuf)
            if (inBuf.hasRemaining()) collect(s, f, append = true) // Sonic is full: take output first
        }
        return collect(s, f, append = true, start = true)
    }

    /** End of a track: everything still inside Sonic, then ready for the next one. */
    fun drain(f: PcmFormat): PcmChunk {
        val s = sonic ?: return out.also { it.frames = 0 }
        s.queueEndOfStream()
        val r = collect(s, f, append = false, start = true)
        reset()
        return r
    }

    private var pendingFrames = 0

    private fun collect(s: SonicAudioProcessor, f: PcmFormat, append: Boolean, start: Boolean = false): PcmChunk {
        // Output accumulates across calls inside one process() call, then is handed back.
        val ob = s.output
        val ch = f.channels
        val frames = ob.remaining() / 4 / ch
        val need = (pendingFrames + frames) * ch
        if (out.data.size < need) out.data = out.data.copyOf(maxOf(need, out.data.size * 2))
        val full = (1L shl (f.bitDepth - 1)).toFloat()
        val maxV = full - 1; val minV = -full
        val fb = ob.order(ByteOrder.nativeOrder()).asFloatBuffer()
        var p = pendingFrames * ch
        for (i in 0 until frames * ch) {
            val v = fb.get(i) * full
            out.data[p++] = (if (v > maxV) maxV else if (v < minV) minV else v).roundToInt()
        }
        ob.position(ob.position() + frames * ch * 4)
        pendingFrames += frames
        if (!start) return out
        out.frames = pendingFrames
        pendingFrames = 0
        return out
    }
}
