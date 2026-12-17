package app.voicemailbackup

import android.accounts.Account
import android.content.Context
import androidx.annotation.VisibleForTesting
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class DriveDisconnectedException :
    NeedsUserException("Google Drive is not connected. Open the app and tap Connect Google Drive.")

object DriveAuth {
    @VisibleForTesting var tokenForTests: String? = null

    /** Asks which Google account to use. The result usually needs the consent screen. */
    suspend fun chooseAccount(context: Context): AuthorizationResult =
        Identity.getAuthorizationClient(context)
            .authorize(request().setPrompt(AuthorizationRequest.Prompt.SELECT_ACCOUNT).build()).await()

    /** An access token for the connected account, or null if there isn't one. Never shows anything. */
    suspend fun tokenOrNull(context: Context): String? {
        tokenForTests?.let { return it }
        val settings = Settings(context)
        if (settings.disconnected) return null
        val request = request()
        settings.account?.let { request.setAccount(Account(it, "com.google")) }
        val result = Identity.getAuthorizationClient(context).authorize(request.build()).await()
        return result.accessToken?.takeUnless { result.hasResolution() }
    }

    suspend fun token(context: Context): String = tokenOrNull(context) ?: throw DriveDisconnectedException()

    suspend fun forget(context: Context, token: String) {
        Identity.getAuthorizationClient(context)
            .clearToken(ClearTokenRequest.builder().setToken(token).build()).await()
    }

    /** Removes the app's access to the account. Files already in Drive stay there. */
    suspend fun disconnect(context: Context) {
        val token = tokenOrNull(context)
        if (token != null) {
            withContext(Dispatchers.IO) { revoke(token) }
            forget(context, token)
        }
        Settings(context).apply {
            disconnected = true
            account = null
        }
    }

    internal fun revoke(token: String, url: String = "https://oauth2.googleapis.com/revoke") {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.connectTimeout = 30_000
            c.readTimeout = 30_000
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            c.outputStream.use { it.write("token=${URLEncoder.encode(token, "UTF-8")}".toByteArray()) }
            val code = c.responseCode
            // 400 means the token is no longer valid, so there is nothing left to remove.
            if (code != 200 && code != 400) throw IOException("Google error $code")
        } finally {
            c.disconnect()
        }
    }

    private fun request() = AuthorizationRequest.builder()
        .setRequestedScopes(listOf(Scope("https://www.googleapis.com/auth/drive.file")))
}
