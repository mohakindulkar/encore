package app.encore

import android.Manifest
import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import app.encore.ui.EncoreRoot
import app.encore.ui.SignInUi
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val app get() = EncoreApp.instance
    private var signIn by mutableStateOf(SignInUi())
    private var controller: ListenableFuture<MediaController>? = null

    private val consent = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        val result = runCatching { Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(res.data) }
        result.onSuccess { finishSignIn(it) }.onFailure { signIn = SignInUi(error = explain(it)) }
    }

    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        requestTopRefreshRate()
        setContent {
            EncoreRoot(
                signIn = signIn,
                onSignIn = ::startSignIn,
                onSignOut = ::signOut,
            )
        }
    }

    override fun onResume() {
        super.onResume()
        requestTopRefreshRate()
    }

    /**
     * Asks for the display's fastest mode (120 Hz and up) at the current resolution. Many phones
     * hold apps at 60 Hz unless the app asks; the system still drops the rate when nothing moves.
     */
    private fun requestTopRefreshRate() {
        val display = (if (Build.VERSION.SDK_INT >= 30) display else null)
            ?: @Suppress("DEPRECATION") windowManager.defaultDisplay ?: return
        val cur = display.mode
        val best = display.supportedModes
            .filter { it.physicalWidth == cur.physicalWidth && it.physicalHeight == cur.physicalHeight }
            .maxByOrNull { it.refreshRate } ?: return
        val lp = window.attributes
        if (lp.preferredDisplayModeId == best.modeId && lp.preferredRefreshRate == best.refreshRate) return
        lp.preferredDisplayModeId = best.modeId
        lp.preferredRefreshRate = best.refreshRate
        window.attributes = lp
    }

    /** While Encore's USB driver holds the DAC, the volume keys drive Encore's volume. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val engine = (application as EncoreApp).engine
        // Volume keys are left to Android for now (Encore's volume is the slider in the player).
        val keys = false
        if (keys && engine.directActive && (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP || event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                engine.adjustVolume(if (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP) 0.04f else -0.04f)
                engine.showVolume()
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onStart() {
        super.onStart()
        // Connecting a controller starts the session service, which owns the notification.
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        controller = MediaController.Builder(this, token).buildAsync()
    }

    override fun onStop() {
        controller?.let { MediaController.releaseFuture(it) }
        controller = null
        super.onStop()
    }

    private fun startSignIn() {
        signIn = SignInUi(busy = true)
        lifecycleScope.launch {
            try {
                val r = app.auth.authorize()
                if (r.hasResolution()) {
                    consent.launch(IntentSenderRequest.Builder(r.pendingIntent!!.intentSender).build())
                } else finishSignIn(r)
            } catch (e: Exception) {
                signIn = SignInUi(error = explain(e))
            }
        }
    }

    private fun finishSignIn(r: AuthorizationResult) {
        if (r.accessToken == null) { signIn = SignInUi(error = "Google didn't grant access to Drive."); return }
        app.auth.onAuthorized(r)
        lifecycleScope.launch {
            try {
                val me = withContext(Dispatchers.IO) { app.drive.about() }
                app.library.updateSettings { it.copy(signedIn = true, name = me.name, email = me.email, photo = me.photo) }
                signIn = SignInUi()
                askNotifications()
            } catch (e: Exception) {
                signIn = SignInUi(error = "Signed in, but Drive said no: ${e.message}. Is the Drive API enabled in your Google Cloud project?")
            }
        }
    }

    private suspend fun signOut() {
        app.engine.stop()
        app.auth.signOut()
        app.storage.clearOffline()
        app.storage.clearCache()
        app.library.signOutLocal()
    }

    private fun askNotifications() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun explain(e: Throwable): String {
        val code = (e as? ApiException)?.statusCode
        return when (code) {
            10 -> "This app isn't registered with Google yet (error 10). Check the package name and SHA-1 in your Google Cloud OAuth client."
            12501, 16 -> "Sign-in was cancelled."
            7 -> "No internet connection."
            else -> "Sign-in failed: ${e.message ?: e.javaClass.simpleName}"
        }
    }
}
