package app.encore

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Updates Encore from its GitHub repository: dist/version.json says what's newest, dist/Encore.apk
 * is the build. Both are read through GitHub's API (not the raw CDN, which caches for minutes), and
 * installed with Android's package installer (same signing key, so it updates in place).
 */
class Updater(private val ctx: Context) {
    sealed interface State {
        data object Idle : State
        data object Checking : State
        data class UpToDate(val version: String) : State
        data class Available(val versionName: String, val versionCode: Long, val notes: String) : State
        data class Downloading(val versionName: String, val progress: Float) : State
        data object Installing : State
        data class Failed(val message: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state
    private var lastCheck = 0L

    val currentCode: Long get() = runCatching {
        val p = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else @Suppress("DEPRECATION") p.versionCode.toLong()
    }.getOrDefault(0L)
    val currentName: String get() = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "?"

    private fun open(path: String): HttpURLConnection =
        (URL("$API/$path?ref=main").openConnection() as HttpURLConnection).apply {
            setRequestProperty("Accept", "application/vnd.github.raw")
            setRequestProperty("User-Agent", "Encore-Android")
            connectTimeout = 15_000; readTimeout = 30_000
            instanceFollowRedirects = true
        }

    /** Asks GitHub for the newest version. [quiet]: at launch, at most every few hours. */
    suspend fun check(quiet: Boolean = false) {
        if (quiet && System.currentTimeMillis() - lastCheck < 3 * 3600_000L) return
        val s = _state.value
        if (s is State.Downloading || s is State.Installing) return
        lastCheck = System.currentTimeMillis()
        if (!quiet) _state.value = State.Checking
        val r = withContext(Dispatchers.IO) {
            runCatching {
                val c = open("dist/version.json")
                try {
                    if (c.responseCode != 200) error("GitHub said ${c.responseCode}")
                    JSONObject(c.inputStream.bufferedReader().readText())
                } finally { c.disconnect() }
            }
        }
        r.onSuccess { j ->
            val code = j.optLong("versionCode")
            _state.value = if (code > currentCode) State.Available(j.optString("versionName"), code, j.optString("notes"))
            else State.UpToDate(currentName)
        }.onFailure { if (!quiet) _state.value = State.Failed("Couldn't check for updates. Check your connection.") }
    }

    /** True if Android lets Encore install apps; otherwise opens the setting for it. */
    fun ensureInstallAllowed(): Boolean {
        if (ctx.packageManager.canRequestPackageInstalls()) return true
        ctx.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        return false
    }

    suspend fun downloadAndInstall() {
        val a = _state.value as? State.Available ?: return
        if (!ensureInstallAllowed()) return
        _state.value = State.Downloading(a.versionName, 0f)
        val file = File(ctx.cacheDir, "update.apk")
        val ok = withContext(Dispatchers.IO) {
            runCatching {
                val c = open("dist/Encore.apk")
                try {
                    if (c.responseCode != 200) error("GitHub said ${c.responseCode}")
                    val total = c.contentLengthLong.takeIf { it > 0 } ?: 5_000_000L
                    var done = 0L
                    c.inputStream.use { inp ->
                        file.outputStream().use { out ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = inp.read(buf); if (n < 0) break
                                out.write(buf, 0, n); done += n
                                _state.value = State.Downloading(a.versionName, (done.toFloat() / total).coerceAtMost(1f))
                            }
                        }
                    }
                } finally { c.disconnect() }
                // Make sure it's really newer (GitHub may still be publishing it).
                val info = ctx.packageManager.getPackageArchiveInfo(file.path, 0) ?: error("The download is damaged")
                val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
                if (info.packageName != ctx.packageName) error("That isn't an Encore build")
                if (code <= currentCode) error("The new build is still being published. Try again in a few minutes.")
            }
        }
        ok.onFailure { _state.value = State.Failed(it.message ?: "Download failed"); return }
        _state.value = State.Installing
        withContext(Dispatchers.IO) {
            runCatching { install(file) }.onFailure { _state.value = State.Failed("Couldn't install: ${it.message}") }
        }
    }

    private fun install(apk: File) {
        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(ctx.packageName)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = pi.createSession(params)
        pi.openSession(id).use { s ->
            s.openWrite("encore.apk", 0, apk.length()).use { out -> apk.inputStream().use { it.copyTo(out) }; s.fsync(out) }
            val action = "${ctx.packageName}.UPDATE_STATUS"
            ctx.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                        PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                            @Suppress("DEPRECATION")
                            val confirm = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                            confirm?.let { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        }
                        PackageInstaller.STATUS_SUCCESS -> { runCatching { ctx.unregisterReceiver(this) } }
                        else -> {
                            runCatching { ctx.unregisterReceiver(this) }
                            val msg = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "cancelled"
                            _state.value = State.Failed("Update didn't install ($msg)")
                            lastCheck = 0
                        }
                    }
                }
            }, IntentFilter(action), Context.RECEIVER_NOT_EXPORTED.takeIf { Build.VERSION.SDK_INT >= 33 } ?: 0)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val sender = PendingIntent.getBroadcast(ctx, id, Intent(action).setPackage(ctx.packageName), flags)
            s.commit(sender.intentSender)
        }
    }

    private companion object {
        const val API = "https://api.github.com/repos/mohakindulkar/encore/contents"
    }
}
