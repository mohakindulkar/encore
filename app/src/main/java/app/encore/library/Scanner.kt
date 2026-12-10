package app.encore.library

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.os.Build
import app.encore.audio.FlacMeta
import app.encore.audio.RangeSource
import app.encore.audio.WavDecoder
import app.encore.drive.Drive
import app.encore.drive.DriveFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

enum class ScanPhase { Listing, Reading, Covers, Done, Failed }

data class ScanProgress(
    val phase: ScanPhase = ScanPhase.Listing,
    val folders: Int = 0,
    val found: Int = 0,
    val done: Int = 0,
    val total: Int = 0,
    val current: String = "",
    val covers: List<String> = emptyList(),
    val error: String? = null,
)

/** Walks the chosen Drive folders, reads tags and covers of new or changed files. */
class Scanner(private val ctx: Context, private val drive: Drive, private val library: Library) {

    private val _progress = MutableStateFlow<ScanProgress?>(null)
    val progress: StateFlow<ScanProgress?> = _progress

    private val artDir = File(ctx.filesDir, "art").apply { mkdirs() }

    companion object {
        val AUDIO = setOf("flac", "wav", "wave", "mp3", "m4a", "aac", "ogg", "oga", "opus")
        val IMAGE = setOf("jpg", "jpeg", "png", "webp")
        private val COVER_NAMES = listOf("cover", "folder", "front", "album", "albumart", "art")
    }

    private class Found(val file: DriveFile, val folderName: String)

    suspend fun scan(folders: List<FolderRef>) = withContext(Dispatchers.IO) {
        _progress.value = ScanProgress()
        try {
            val audio = ArrayList<Found>()
            val images = HashMap<String, MutableList<DriveFile>>()
            listAll(folders, audio, images)

            val old = library.data.value.byId
            val keep = ArrayList<Track>()
            val todo = ArrayList<Found>()
            for (f in audio) {
                val o = old[f.file.id]
                if (o != null && o.scanV >= SCAN_V && o.size == f.file.size && (o.md5 == f.file.md5 || o.modified == f.file.modified)) {
                    keep += o.copy(folderName = f.folderName, folderId = f.file.parent ?: o.folderId)
                } else todo += f
            }
            _progress.update { it?.copy(phase = ScanPhase.Reading, total = todo.size, done = 0) }

            val sem = Semaphore(6)
            val fresh = coroutineScope {
                todo.map { f ->
                    async {
                        sem.withPermit {
                            ensureActive()
                            _progress.update { it?.copy(current = f.file.name) }
                            val t = runCatching { read(f) }.getOrElse { fallbackTrack(f, 0, 0, 0, 2) }
                            _progress.update { p ->
                                p?.copy(
                                    done = p.done + 1,
                                    covers = if (t.art != null && t.art !in p.covers) (p.covers + t.art!!).takeLast(48) else p.covers,
                                )
                            }
                            t
                        }
                    }
                }.awaitAll()
            }

            var all = keep + fresh
            _progress.update { it?.copy(phase = ScanPhase.Covers, current = "") }
            all = fillFolderCovers(all, images)

            library.setTracks(all)
            library.updateSettings { it.copy(lastScan = System.currentTimeMillis()) }
            // Drop covers no album uses any more.
            val used = all.mapNotNull { it.art }.toSet()
            artDir.listFiles()?.forEach { if (it.path !in used) it.delete() }
            _progress.update { it?.copy(phase = ScanPhase.Done, done = it.total) }
        } catch (e: Exception) {
            coroutineContext.ensureActive()
            _progress.update { (it ?: ScanProgress()).copy(phase = ScanPhase.Failed, error = e.message ?: e.toString()) }
        }
    }

    fun dismiss() { _progress.value = null }

    private suspend fun listAll(
        roots: List<FolderRef>,
        audio: MutableList<Found>,
        images: MutableMap<String, MutableList<DriveFile>>,
    ) = coroutineScope {
        var level = roots.map { it.id to it.name }
        val seen = HashSet<String>()
        val sem = Semaphore(8)
        while (level.isNotEmpty()) {
            val results = level.filter { seen.add(it.first) }.map { (id, name) ->
                async(Dispatchers.IO) {
                    sem.withPermit {
                        val kids = drive.children(id)
                        _progress.update { it?.copy(folders = it.folders + 1, current = name) }
                        Triple(id, name, kids)
                    }
                }
            }.awaitAll()
            val next = ArrayList<Pair<String, String>>()
            for ((id, name, kids) in results) {
                for (k in kids) {
                    when {
                        k.isFolder -> next += k.id to k.name
                        k.ext in AUDIO -> audio += Found(k.copy(parent = id), name)
                        k.ext in IMAGE -> images.getOrPut(id) { ArrayList() } += k
                    }
                }
                _progress.update { it?.copy(found = audio.size) }
            }
            level = next
        }
    }

    private fun artFile(albumKey: String): File {
        val h = MessageDigest.getInstance("SHA-1").digest(albumKey.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(20)
        return File(artDir, "$h.jpg")
    }

    private val artLocks = ConcurrentHashMap<String, Any>()

    private fun saveArt(albumKey: String, bytes: ByteArray): String? {
        val f = artFile(albumKey)
        synchronized(artLocks.getOrPut(albumKey) { Any() }) {
            if (f.exists()) return f.path
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
            if (o.outWidth <= 0) return null
            var sample = 1
            while (o.outWidth / (sample * 2) >= 900) sample *= 2
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: return null
            val tmp = File(f.path + ".tmp")
            tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            bmp.recycle()
            tmp.renameTo(f)
            return f.path
        }
    }

    private fun read(f: Found): Track {
        val file = f.file
        val src = RangeSource(drive, file.id, file.size)
        return src.use {
            when (file.ext) {
                "flac" -> {
                    val info = FlacMeta.parse(src, wantPicture = true, wantSeekTable = false)
                    val tg = info.tags
                    fun tag(vararg k: String) = k.firstNotNullOfOrNull { tg[it]?.firstOrNull()?.trim()?.ifBlank { null } }
                    val base = fallbackTrack(f, info.sampleRate, info.bitsPerSample, info.totalSamples * 1000 / info.sampleRate, info.channels)
                    val artist = tag("ARTIST") ?: base.artist
                    val albumArtist = tag("ALBUMARTIST", "ALBUM ARTIST", "ALBUM_ARTIST") ?: artist
                    val album = tag("ALBUM") ?: base.album
                    val t = base.copy(
                        title = tag("TITLE") ?: base.title,
                        artist = artist,
                        albumArtist = albumArtist,
                        album = album,
                        trackNo = tag("TRACKNUMBER")?.substringBefore('/')?.trim()?.toIntOrNull() ?: base.trackNo,
                        discNo = tag("DISCNUMBER")?.substringBefore('/')?.trim()?.toIntOrNull() ?: 1,
                        year = tag("DATE", "YEAR", "ORIGINALDATE")?.take(4)?.toIntOrNull() ?: 0,
                        genre = tag("GENRE") ?: "",
                        rgGain = tag("REPLAYGAIN_TRACK_GAIN")?.let { parseDb(it) } ?: Float.NaN,
                        rgPeak = tag("REPLAYGAIN_TRACK_PEAK")?.trim()?.toFloatOrNull() ?: 0f,
                    )
                    t.art = info.picture?.let { saveArt(t.albumKey, it.data) } ?: artFile(t.albumKey).takeIf { it.exists() }?.path
                    t
                }
                "wav", "wave" -> {
                    val w = WavDecoder(src)
                    val fm = w.format
                    fallbackTrack(f, fm.sampleRate, fm.bitDepth, w.totalFrames * 1000 / fm.sampleRate, fm.channels)
                }
                else -> readWithRetriever(f, src)
            }
        }
    }

    private fun readWithRetriever(f: Found, src: RangeSource): Track {
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(object : MediaDataSource() {
                override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
                    if (position >= src.size) return -1
                    if (size == 0) return 0
                    return src.readAt(position, buffer, offset, size)
                }
                override fun getSize() = src.size
                override fun close() {}
            })
            fun m(k: Int) = mmr.extractMetadata(k)?.trim()?.ifBlank { null }
            val rate = if (Build.VERSION.SDK_INT >= 31) m(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)?.toIntOrNull() ?: 44100 else 44100
            val bits = if (Build.VERSION.SDK_INT >= 31) m(MediaMetadataRetriever.METADATA_KEY_BITS_PER_SAMPLE)?.toIntOrNull() ?: 16 else 16
            val base = fallbackTrack(f, rate, bits, m(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0, 2)
            val artist = m(MediaMetadataRetriever.METADATA_KEY_ARTIST) ?: base.artist
            val t = base.copy(
                title = m(MediaMetadataRetriever.METADATA_KEY_TITLE) ?: base.title,
                artist = artist,
                albumArtist = m(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST) ?: artist,
                album = m(MediaMetadataRetriever.METADATA_KEY_ALBUM) ?: base.album,
                trackNo = m(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)?.substringBefore('/')?.toIntOrNull() ?: base.trackNo,
                discNo = m(MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER)?.substringBefore('/')?.toIntOrNull() ?: 1,
                year = m(MediaMetadataRetriever.METADATA_KEY_YEAR)?.take(4)?.toIntOrNull() ?: 0,
                genre = m(MediaMetadataRetriever.METADATA_KEY_GENRE) ?: "",
            )
            t.art = mmr.embeddedPicture?.let { saveArt(t.albumKey, it) } ?: artFile(t.albumKey).takeIf { it.exists() }?.path
            return t
        } finally {
            runCatching { mmr.release() }
        }
    }

    /** "-7.32 dB" → -7.32 */
    private fun parseDb(s: String) = s.trim().removeSuffix("dB").removeSuffix("db").trim().replace(',', '.').toFloatOrNull()

    private val numPrefix = Regex("""^\s*(\d{1,3})\s*[-._)]?\s*""")

    private fun fallbackTrack(f: Found, rate: Int, bits: Int, durMs: Long, ch: Int): Track {
        val file = f.file
        val stem = file.name.substringBeforeLast('.')
        val m = numPrefix.find(stem)
        val trackNo = m?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val title = (if (m != null && m.range.last + 1 < stem.length) stem.substring(m.range.last + 1) else stem).trim()
        return Track(
            id = file.id, fileName = file.name, title = title.ifBlank { stem },
            artist = "Unknown artist", albumArtist = "Unknown artist", album = f.folderName,
            trackNo = trackNo, discNo = 1, year = 0, genre = "",
            durationMs = durMs, sampleRate = rate, bitDepth = bits, channels = ch,
            size = file.size, md5 = file.md5, modified = file.modified, added = file.created.takeIf { it > 0 } ?: file.modified,
            folderId = file.parent ?: "", folderName = f.folderName, art = null, scanV = SCAN_V,
        )
    }

    /** Albums without embedded art: use cover.jpg / folder.jpg (or the biggest image) in their folder. */
    private fun fillFolderCovers(all: List<Track>, images: Map<String, List<DriveFile>>): List<Track> {
        val byAlbum = all.groupBy { it.albumKey }
        val artFor = HashMap<String, String?>()
        for ((key, ts) in byAlbum) {
            val existing = ts.firstNotNullOfOrNull { it.art } ?: artFile(key).takeIf { it.exists() }?.path
            if (existing != null) { artFor[key] = existing; continue }
            val imgs = ts.map { it.folderId }.distinct().flatMap { images[it].orEmpty() }
            if (imgs.isEmpty()) { artFor[key] = null; continue }
            val pick = imgs.firstOrNull { img -> COVER_NAMES.any { img.name.substringBeforeLast('.').lowercase() == it } }
                ?: imgs.maxBy { it.size }
            if (pick.size > 20L shl 20) { artFor[key] = null; continue }
            artFor[key] = runCatching { saveArt(key, drive.bytes(pick.id, 0, pick.size - 1)) }.getOrNull()
            artFor[key]?.let { p -> _progress.update { it?.copy(covers = (it.covers + p).takeLast(48)) } }
        }
        return all.map { t -> val a = artFor[t.albumKey]; if (a != t.art) t.copy(art = a) else t }
    }
}

/** Bump to make the next scan re-read every file's tags (2: ReplayGain). */
private const val SCAN_V = 2
