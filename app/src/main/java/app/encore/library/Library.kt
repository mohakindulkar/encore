package app.encore.library

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import app.encore.audio.BuiltInPresets
import app.encore.audio.EqBand
import app.encore.audio.EqPreset
import app.encore.audio.bandsFromJson
import app.encore.audio.bandsToJson
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Calendar

data class FolderRef(val id: String, val name: String)

data class Stats(
    val favorites: Map<String, Long> = emptyMap(), // id -> time favourited
    val plays: Map<String, Int> = emptyMap(),
    val lastPlayed: Map<String, Long> = emptyMap(),
)

data class Settings(
    val signedIn: Boolean = false,
    val name: String = "",
    val email: String = "",
    val photo: String? = null,
    val folders: List<FolderRef> = emptyList(),
    /** 0 Encore USB driver, 1 Android bit-perfect, 2 Android mixer. */
    val driver: Int = 0,
    val usbVolume: Float = 0.35f,
    val visualizer: Int = 0,
    val normalize: Boolean = true,
    val volumeKeys: Boolean = true,
    val gapless: Boolean = true,
    val lastScan: Long = 0,
)

data class EqState(
    val enabled: Boolean = false,
    val bands: List<EqBand> = BuiltInPresets[0].bands,
    /** Name of the preset the bands came from, null once edited. */
    val preset: String? = "Flat",
    val custom: List<EqPreset> = emptyList(),
) {
    val allPresets get() = BuiltInPresets + custom
}

enum class SmartKind { Favorites, Daily, MostPlayed, RecentlyAdded, RecentlyPlayed, HiRes, Forgotten, Marathon }

data class SmartList(
    val kind: SmartKind,
    val title: String,
    val subtitle: String,
    val tracks: List<Track>,
)

/** The library on this device: tracks, play stats, favourites and settings. */
class Library(private val ctx: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val libFile = File(ctx.filesDir, "library.json")
    private val statsFile = File(ctx.filesDir, "stats.json")
    private val prefs: SharedPreferences = ctx.getSharedPreferences("encore", Context.MODE_PRIVATE)

    private val _data = MutableStateFlow(LibraryData(emptyList()))
    val data: StateFlow<LibraryData> = _data

    private val _loaded = MutableStateFlow(false)
    val loaded: StateFlow<Boolean> = _loaded

    private val _stats = MutableStateFlow(Stats())
    val stats: StateFlow<Stats> = _stats

    private val _settings = MutableStateFlow(readSettings())
    val settings: StateFlow<Settings> = _settings

    private var saveStatsJob: Job? = null

    private val _eq = MutableStateFlow(readEq())
    val eq: StateFlow<EqState> = _eq

    private fun readEq(): EqState = runCatching {
        val bands = prefs.getString("eqBands", null)?.let { bandsFromJson(JSONArray(it)) }?.takeIf { it.isNotEmpty() }
        val custom = prefs.getString("eqCustom", null)?.let { a -> JSONArray(a).let { arr -> List(arr.length()) { EqPreset.fromJson(arr.getJSONObject(it)) } } }
        EqState(
            enabled = prefs.getBoolean("eqEnabled", false),
            bands = bands ?: BuiltInPresets[0].bands,
            preset = if (prefs.contains("eqPreset")) prefs.getString("eqPreset", null) else "Flat",
            custom = custom ?: emptyList(),
        )
    }.getOrDefault(EqState())

    fun updateEq(f: (EqState) -> EqState) {
        val e = f(_eq.value)
        _eq.value = e
        val custom = JSONArray().apply { e.custom.forEach { put(it.toJson()) } }
        prefs.edit()
            .putBoolean("eqEnabled", e.enabled)
            .putString("eqBands", bandsToJson(e.bands).toString())
            .putString("eqPreset", e.preset)
            .putString("eqCustom", custom.toString())
            .apply()
    }

    init {
        scope.launch {
            runCatching {
                if (libFile.exists()) {
                    val arr = JSONObject(libFile.readText()).getJSONArray("tracks")
                    _data.value = LibraryData(List(arr.length()) { Track.fromJson(arr.getJSONObject(it)) })
                }
            }
            runCatching {
                if (statsFile.exists()) {
                    val o = JSONObject(statsFile.readText())
                    _stats.value = Stats(
                        favorites = o.optJSONObject("fav").toLongMap(),
                        plays = o.optJSONObject("plays").toLongMap().mapValues { it.value.toInt() },
                        lastPlayed = o.optJSONObject("last").toLongMap(),
                    )
                }
            }
            _loaded.value = true
        }
    }

    private fun JSONObject?.toLongMap(): Map<String, Long> {
        if (this == null) return emptyMap()
        val m = HashMap<String, Long>()
        keys().forEach { m[it] = optLong(it) }
        return m
    }

    fun setTracks(tracks: List<Track>) {
        _data.value = LibraryData(tracks)
        val arr = JSONArray()
        tracks.forEach { arr.put(it.toJson()) }
        val tmp = File(libFile.path + ".tmp")
        tmp.writeText(JSONObject().put("tracks", arr).toString())
        tmp.renameTo(libFile)
    }

    // ---- stats ----

    fun isFavorite(id: String) = _stats.value.favorites.containsKey(id)

    fun setFavorite(id: String, fav: Boolean) {
        _stats.update {
            it.copy(favorites = if (fav) it.favorites + (id to System.currentTimeMillis()) else it.favorites - id)
        }
        saveStats()
    }

    fun recordPlay(id: String) {
        _stats.update {
            it.copy(
                plays = it.plays + (id to (it.plays[id] ?: 0) + 1),
                lastPlayed = it.lastPlayed + (id to System.currentTimeMillis()),
            )
        }
        saveStats()
    }

    private fun saveStats() {
        saveStatsJob?.cancel()
        saveStatsJob = scope.launch {
            delay(800)
            val s = _stats.value
            val o = JSONObject()
                .put("fav", JSONObject(s.favorites as Map<*, *>))
                .put("plays", JSONObject(s.plays as Map<*, *>))
                .put("last", JSONObject(s.lastPlayed as Map<*, *>))
            val tmp = File(statsFile.path + ".tmp")
            tmp.writeText(o.toString())
            tmp.renameTo(statsFile)
        }
    }

    // ---- settings ----

    private fun readSettings(): Settings {
        val folders = runCatching {
            val a = JSONArray(prefs.getString("folders", "[]"))
            List(a.length()) { FolderRef(a.getJSONObject(it).getString("id"), a.getJSONObject(it).getString("name")) }
        }.getOrDefault(emptyList())
        return Settings(
            signedIn = prefs.getBoolean("signedIn", false),
            name = prefs.getString("name", "") ?: "",
            email = prefs.getString("email", "") ?: "",
            photo = prefs.getString("photo", null),
            folders = folders,
            driver = prefs.getInt("driver", if (prefs.getBoolean("bitPerfect", true)) 0 else 2),
            usbVolume = prefs.getFloat("usbVolume", 0.35f),
            visualizer = prefs.getInt("visualizer", 0),
            normalize = prefs.getBoolean("normalize", true),
            volumeKeys = prefs.getBoolean("volumeKeys", true),
            gapless = prefs.getBoolean("gapless", true),
            lastScan = prefs.getLong("lastScan", 0),
        )
    }

    fun updateSettings(f: (Settings) -> Settings) {
        val s = f(_settings.value)
        _settings.value = s
        val a = JSONArray()
        s.folders.forEach { a.put(JSONObject().put("id", it.id).put("name", it.name)) }
        prefs.edit()
            .putBoolean("signedIn", s.signedIn)
            .putString("name", s.name).putString("email", s.email).putString("photo", s.photo)
            .putString("folders", a.toString())
            .putInt("driver", s.driver)
            .putFloat("usbVolume", s.usbVolume)
            .putInt("visualizer", s.visualizer)
            .putBoolean("normalize", s.normalize)
            .putBoolean("volumeKeys", s.volumeKeys)
            .putBoolean("gapless", s.gapless)
            .putLong("lastScan", s.lastScan)
            .apply()
    }

    fun signOutLocal() {
        updateSettings { Settings(driver = it.driver, usbVolume = it.usbVolume, normalize = it.normalize) }
        setTracks(emptyList())
        File(ctx.filesDir, "art").deleteRecursively()
        _stats.value = Stats()
        statsFile.delete()
    }

    // ---- smart playlists ----

    fun smartLists(lib: LibraryData, s: Stats): List<SmartList> {
        if (lib.isEmpty) return emptyList()
        val now = System.currentTimeMillis()
        val day = 24 * 3600 * 1000L
        val out = ArrayList<SmartList>()

        // Daily mix: changes once a day; leans towards artists you favourite and play.
        val cal = Calendar.getInstance()
        val seed = cal.get(Calendar.YEAR) * 1000L + cal.get(Calendar.DAY_OF_YEAR)
        val artistScore = HashMap<String, Double>()
        lib.tracks.forEach { t ->
            val sc = (s.plays[t.id] ?: 0) + if (s.favorites.containsKey(t.id)) 5 else 0
            if (sc > 0) artistScore[t.albumArtist] = (artistScore[t.albumArtist] ?: 0.0) + sc
        }
        val rnd = java.util.Random(seed)
        val daily = lib.tracks
            .map { t -> t to (rnd.nextDouble() * (1.0 + kotlin.math.ln(1.0 + (artistScore[t.albumArtist] ?: 0.0)))) }
            .sortedByDescending { it.second }
            .take(40).map { it.first }
        out += SmartList(SmartKind.Daily, "Daily Mix", "Fresh every morning", daily)

        val favs = s.favorites.entries.sortedByDescending { it.value }.mapNotNull { lib.byId[it.key] }
        out += SmartList(SmartKind.Favorites, "Favourites", "Saved for offline", favs)

        val most = s.plays.entries.filter { it.value > 0 }.sortedByDescending { it.value }.take(50).mapNotNull { lib.byId[it.key] }
        if (most.isNotEmpty()) out += SmartList(SmartKind.MostPlayed, "On Repeat", "Your most played", most)

        val recentPlayed = s.lastPlayed.entries.sortedByDescending { it.value }.take(50).mapNotNull { lib.byId[it.key] }
        if (recentPlayed.isNotEmpty()) out += SmartList(SmartKind.RecentlyPlayed, "Jump Back In", "Recently played", recentPlayed)

        val added = lib.tracks.sortedByDescending { it.added }.take(60)
        out += SmartList(SmartKind.RecentlyAdded, "Fresh Drops", "Recently added", added)

        val hires = lib.tracks.filter { it.hiRes }.shuffled(java.util.Random(seed + 7)).take(80)
        if (hires.isNotEmpty()) out += SmartList(SmartKind.HiRes, "Hi-Res Lounge", "24-bit and beyond", hires)

        val forgotten = lib.tracks.filter { t ->
            val last = s.lastPlayed[t.id]
            last == null || now - last > 45 * day
        }.shuffled(java.util.Random(seed + 13)).take(40)
        if (forgotten.isNotEmpty()) out += SmartList(SmartKind.Forgotten, "Lost & Found", "Haven't heard these lately", forgotten)

        val long = lib.tracks.filter { it.durationMs > 7 * 60_000 }.shuffled(java.util.Random(seed + 21)).take(40)
        if (long.size >= 5) out += SmartList(SmartKind.Marathon, "The Long Haul", "Tracks over 7 minutes", long)

        return out
    }
}
