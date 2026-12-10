package app.encore.library

import org.json.JSONObject

data class Track(
    val id: String,
    val fileName: String,
    val title: String,
    val artist: String,
    val albumArtist: String,
    val album: String,
    val trackNo: Int,
    val discNo: Int,
    val year: Int,
    val genre: String,
    val durationMs: Long,
    val sampleRate: Int,
    val bitDepth: Int,
    val channels: Int,
    val size: Long,
    val md5: String?,
    val modified: Long,
    val added: Long,
    val folderId: String,
    val folderName: String,
    var art: String?,
    /** ReplayGain track gain (dB) and peak from tags; NaN / 0 when absent. */
    val rgGain: Float = Float.NaN,
    val rgPeak: Float = 0f,
    /** Scanner version that read this track (re-read when older). */
    val scanV: Int = 0,
) {
    val ext: String get() = fileName.substringAfterLast('.', "").lowercase()
    val codec: String get() = when (ext) {
        "flac" -> "FLAC"; "wav", "wave" -> "WAV"; "mp3" -> "MP3"; "m4a", "aac" -> "AAC"
        "ogg", "oga" -> "OGG"; "opus" -> "OPUS"; else -> ext.uppercase()
    }
    val lossless: Boolean get() = ext == "flac" || ext == "wav" || ext == "wave"
    val hiRes: Boolean get() = lossless && (bitDepth > 16 || sampleRate > 48000)
    val albumKey: String get() = albumKey(albumArtist, album)
    val qualityLabel: String
        get() {
            if (!lossless) return codec
            val khz = if (sampleRate % 1000 == 0) "${sampleRate / 1000}" else "%.1f".format(sampleRate / 1000f)
            return "$codec · $bitDepth/$khz"
        }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("f", fileName); put("t", title); put("a", artist); put("aa", albumArtist)
        put("al", album); put("tn", trackNo); put("dn", discNo); put("y", year); put("g", genre)
        put("d", durationMs); put("sr", sampleRate); put("bd", bitDepth); put("ch", channels)
        put("sz", size); put("md5", md5 ?: ""); put("m", modified); put("ad", added)
        put("fo", folderId); put("fn", folderName); put("art", art ?: "")
        if (!rgGain.isNaN()) { put("rg", rgGain.toDouble()); put("rp", rgPeak.toDouble()) }
        put("sv", scanV)
    }

    companion object {
        fun albumKey(artist: String, album: String) = artist.trim().lowercase() + "\u0001" + album.trim().lowercase()

        fun fromJson(o: JSONObject) = Track(
            id = o.getString("id"), fileName = o.optString("f"), title = o.optString("t"),
            artist = o.optString("a"), albumArtist = o.optString("aa"), album = o.optString("al"),
            trackNo = o.optInt("tn"), discNo = o.optInt("dn"), year = o.optInt("y"), genre = o.optString("g"),
            durationMs = o.optLong("d"), sampleRate = o.optInt("sr"), bitDepth = o.optInt("bd"),
            channels = o.optInt("ch", 2), size = o.optLong("sz"), md5 = o.optString("md5").ifBlank { null },
            modified = o.optLong("m"), added = o.optLong("ad"), folderId = o.optString("fo"),
            folderName = o.optString("fn"), art = o.optString("art").ifBlank { null },
            rgGain = if (o.has("rg")) o.optDouble("rg").toFloat() else Float.NaN, rgPeak = o.optDouble("rp", 0.0).toFloat(),
            scanV = o.optInt("sv"),
        )
    }
}

data class Album(
    val key: String,
    val title: String,
    val artist: String,
    val year: Int,
    val tracks: List<Track>,
    val art: String?,
) {
    val durationMs: Long get() = tracks.sumOf { it.durationMs }
    val hiRes: Boolean get() = tracks.any { it.hiRes }
    val added: Long get() = tracks.maxOf { it.added }
    val quality: String get() = tracks.firstOrNull()?.qualityLabel ?: ""
}

data class Artist(
    val name: String,
    val albums: List<Album>,
    val trackCount: Int,
) {
    val art: String? get() = albums.firstNotNullOfOrNull { it.art }
}

class LibraryData(val tracks: List<Track>) {
    val byId: Map<String, Track> = tracks.associateBy { it.id }

    val albums: List<Album> = tracks.groupBy { it.albumKey }.map { (key, ts) ->
        val sorted = ts.sortedWith(compareBy({ it.discNo }, { it.trackNo }, { it.fileName.lowercase() }))
        val first = sorted.first()
        Album(
            key = key,
            title = first.album,
            artist = first.albumArtist,
            year = sorted.maxOf { it.year },
            tracks = sorted,
            art = sorted.firstNotNullOfOrNull { it.art },
        )
    }.sortedBy { it.title.lowercase().removePrefix("the ") }

    val albumByKey: Map<String, Album> = albums.associateBy { it.key }

    val artists: List<Artist> = albums.groupBy { it.artist.trim().lowercase() }.map { (_, als) ->
        Artist(
            name = als.first().artist,
            albums = als.sortedByDescending { it.year },
            trackCount = als.sumOf { it.tracks.size },
        )
    }.sortedBy { it.name.lowercase().removePrefix("the ") }

    val songs: List<Track> = tracks.sortedBy { it.title.lowercase() }

    val isEmpty get() = tracks.isEmpty()
}
