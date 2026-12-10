package app.encore.drive

import android.content.Context
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Google sign-in for Drive. Uses Play services' AuthorizationClient: the first call shows the
 * account picker and consent screen (returned as a PendingIntent), later calls hand back a fresh
 * access token silently.
 */
class GoogleAuth(private val context: Context) {

    @Volatile private var token: String? = null
    private val mutex = Mutex()

    private fun request(): AuthorizationRequest = AuthorizationRequest.builder()
        .setRequestedScopes(listOf(Scope(DRIVE_SCOPE)))
        .build()

    /** First step of sign-in. If [AuthorizationResult.hasResolution], launch its PendingIntent. */
    suspend fun authorize(): AuthorizationResult =
        Identity.getAuthorizationClient(context).authorize(request()).await()

    fun onAuthorized(result: AuthorizationResult) {
        token = result.accessToken
    }

    /** A valid access token, fetched silently. Throws [NotSignedInException] if consent is needed. */
    suspend fun token(): String = mutex.withLock {
        token?.let { return it }
        val r = authorize()
        if (r.hasResolution() || r.accessToken == null) throw NotSignedInException()
        token = r.accessToken
        r.accessToken!!
    }

    fun tokenBlocking(): String = runBlocking { token() }

    /** Called after a 401: drops the cached token so the next call gets a new one. */
    suspend fun invalidate(bad: String) = mutex.withLock {
        if (token == bad) token = null
        withContext(Dispatchers.IO) {
            runCatching { GoogleAuthUtil.clearToken(context, bad) }
        }
    }

    fun invalidateBlocking(bad: String) = runBlocking { invalidate(bad) }

    /** Signs out for real: revokes the app's access so the next sign-in asks again. */
    suspend fun signOut() = withContext(Dispatchers.IO) {
        val t = token ?: runCatching { token() }.getOrNull()
        if (t != null) {
            runCatching {
                val c = URL("https://oauth2.googleapis.com/revoke?token=" + URLEncoder.encode(t, "UTF-8"))
                    .openConnection() as HttpURLConnection
                c.requestMethod = "POST"
                c.doOutput = true
                c.outputStream.close()
                c.responseCode
                c.disconnect()
            }
            runCatching { GoogleAuthUtil.clearToken(context, t) }
        }
        token = null
    }

    class NotSignedInException : Exception("Not signed in")

    companion object {
        const val DRIVE_SCOPE = "https://www.googleapis.com/auth/drive.readonly"
    }
}
