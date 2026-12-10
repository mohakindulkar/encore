package app.encore

import android.app.Application
import app.encore.audio.Engine
import app.encore.audio.EqConfig
import app.encore.drive.Drive
import app.encore.drive.GoogleAuth
import app.encore.library.Library
import app.encore.library.Scanner
import app.encore.library.Storage
import app.encore.library.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

open class EncoreApp : Application() {
    lateinit var auth: GoogleAuth
    lateinit var drive: Drive
    lateinit var library: Library
    lateinit var storage: Storage
    lateinit var scanner: Scanner
    lateinit var engine: Engine
    lateinit var updater: Updater
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate() {
        super.onCreate()
        instance = this
        auth = GoogleAuth(this)
        drive = Drive(auth)
        library = Library(this)
        storage = Storage(this, drive)
        scanner = Scanner(this, drive, library)
        updater = Updater(this)
        scope.launch { updater.check(quiet = true) }
        engine = Engine(
            ctx = this,
            openSource = storage::open,
            isLocal = storage::isLocal,
            onHeard = { library.recordPlay(it.id) },
            driver = { library.settings.value.driver },
            normalize = { false }, // normalizer removed: it reacted too late
            initialVolume = library.settings.value.usbVolume,
            saveVolume = { v -> library.updateSettings { it.copy(usbVolume = v) } },
        )
        scope.launch {
            library.settings.map { it.normalize }.distinctUntilChanged().collect { engine.normalizeChanged() }
        }
        scope.launch {
            library.eq.collect { engine.eq.config = EqConfig(it.enabled, it.bands); engine.refresh() }
        }
        scope.launch {
            library.loaded.first { it }
            if (library.settings.value.signedIn) syncOffline()
        }
    }

    /** Makes sure every favourite is downloaded. */
    fun syncOffline() {
        val lib = library.data.value
        library.stats.value.favorites.keys.forEach { id -> lib.byId[id]?.let { storage.makeOffline(it) } }
    }

    fun toggleFavorite(t: Track) {
        val fav = !library.isFavorite(t.id)
        library.setFavorite(t.id, fav)
        if (fav) storage.makeOffline(t) else storage.removeOffline(t.id)
    }

    companion object {
        lateinit var instance: EncoreApp
            private set
    }
}
