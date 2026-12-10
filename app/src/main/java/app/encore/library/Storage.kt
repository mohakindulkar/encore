package app.encore.library

import android.content.Context
import app.encore.audio.ByteSource
import app.encore.audio.DriveStreamSource
import app.encore.audio.FileSource
import app.encore.drive.Drive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

/**
 * Where audio bytes come from: offline favourites (kept until un-favourited), the stream cache
 * (tracks streamed recently, trimmed to a size limit), or Drive itself.
 */
class Storage(ctx: Context, private val drive: Drive) {
    private val streamDir = File(ctx.cacheDir, "stream").apply { mkdirs() }
    private val offlineDir = File(ctx.filesDir, "offline").apply { mkdirs() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Offline download progress per track id (1f = done). */
    private val _offline = MutableStateFlow<Map<String, Float>>(emptyMap())
    val offline: StateFlow<Map<String, Float>> = _offline
    private val jobs = HashMap<String, Job>()

    var cacheLimitBytes = 2L shl 30

    init {
        val done = offlineDir.listFiles()?.filter { it.name.endsWith(".bin") }
            ?.associate { it.name.removeSuffix(".bin") to 1f } ?: emptyMap()
        _offline.value = done
        offlineDir.listFiles()?.filter { it.name.endsWith(".part") }?.forEach { it.delete() }
        streamDir.listFiles()?.filter { it.name.endsWith(".part") }?.forEach { it.delete() }
    }

    private fun offlineFile(id: String) = File(offlineDir, "$id.bin")
    private fun cacheFile(id: String) = File(streamDir, "$id.bin")

    fun isLocal(t: Track) = offlineFile(t.id).exists() || cacheFile(t.id).exists()

    fun open(t: Track): ByteSource {
        offlineFile(t.id).takeIf { it.exists() }?.let { return FileSource(it) }
        cacheFile(t.id).takeIf { it.exists() }?.let { it.setLastModified(System.currentTimeMillis()); return FileSource(it) }
        val part = File(streamDir, "${t.id}.${System.nanoTime()}.part")
        return DriveStreamSource(drive, t.id, t.size, part) { f ->
            val dst = cacheFile(t.id)
            if (!dst.exists()) f.renameTo(dst) else f.delete()
            trim()
        }
    }

    private fun trim() {
        val files = streamDir.listFiles()?.filter { it.name.endsWith(".bin") } ?: return
        var total = files.sumOf { it.length() }
        for (f in files.sortedBy { it.lastModified() }) {
            if (total <= cacheLimitBytes) break
            total -= f.length()
            f.delete()
        }
    }

    fun cacheBytes(): Long = streamDir.listFiles()?.sumOf { it.length() } ?: 0L
    fun offlineBytes(): Long = offlineDir.listFiles()?.sumOf { it.length() } ?: 0L
    fun clearCache() { streamDir.listFiles()?.filter { it.name.endsWith(".bin") }?.forEach { it.delete() } }

    /** Keeps [t] on the device (favourites). */
    fun makeOffline(t: Track) {
        if (offlineFile(t.id).exists() || jobs.containsKey(t.id)) return
        _offline.update { it + (t.id to 0f) }
        jobs[t.id] = scope.launch {
            val dst = offlineFile(t.id)
            val cached = cacheFile(t.id)
            try {
                if (cached.exists()) {
                    cached.copyTo(dst, overwrite = true)
                } else {
                    val part = File(offlineDir, "${t.id}.part")
                    drive.open(t.id, 0).use { input ->
                        part.outputStream().use { out ->
                            val buf = ByteArray(256 * 1024)
                            var got = 0L
                            var lastReport = 0L
                            while (isActive) {
                                val k = input.read(buf)
                                if (k < 0) break
                                out.write(buf, 0, k)
                                got += k
                                if (got - lastReport > 512 * 1024) {
                                    lastReport = got
                                    val p = if (t.size > 0) got.toFloat() / t.size else 0f
                                    _offline.update { it + (t.id to p.coerceIn(0f, 0.99f)) }
                                }
                            }
                        }
                    }
                    if (!isActive) { part.delete(); return@launch }
                    part.renameTo(dst)
                }
                _offline.update { it + (t.id to 1f) }
            } catch (e: Exception) {
                File(offlineDir, "${t.id}.part").delete()
                _offline.update { it - t.id }
            } finally {
                synchronized(jobs) { jobs.remove(t.id) }
            }
        }
    }

    fun removeOffline(id: String) {
        jobs.remove(id)?.cancel()
        val f = offlineFile(id)
        // Keep the bytes as ordinary cache instead of throwing them away.
        if (f.exists() && !cacheFile(id).exists()) f.renameTo(cacheFile(id)) else f.delete()
        _offline.update { it - id }
        trim()
    }

    fun clearOffline() {
        jobs.values.forEach { it.cancel() }; jobs.clear()
        offlineDir.listFiles()?.forEach { it.delete() }
        _offline.value = emptyMap()
    }
}
