package com.subha.gittrack

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.util.Log
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsIntent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom

sealed class OAuthResult {
    data class Success(val login: String, val avatarUrl: String) : OAuthResult()
    data class Error(val message: String) : OAuthResult()
}

object GitHubOAuthManager {

    private const val TAG = "GITHUB_OAUTH"
    private const val WORKER_BASE_URL = "https://gittrack-notifier.sahoosubhankar313.workers.dev"
    private const val PREFS_OAUTH = "gittrack_oauth_temp"
    private const val KEY_PENDING_STATE = "pending_oauth_state"

    private val refreshMutex = Mutex()
    private val _authEvents = MutableSharedFlow<OAuthResult>(extraBufferCapacity = 1)
    val authEvents = _authEvents.asSharedFlow()

    fun isOAuthCallback(uri: Uri?): Boolean {
        return uri != null && uri.scheme == "gittrack" && uri.host == "oauth"
    }

    fun startLogin(context: Context) {
        val state = generateNonce()
        context.applicationContext
            .getSharedPreferences(PREFS_OAUTH, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PENDING_STATE, state)
            .apply()

        val authUri = Uri.parse("$WORKER_BASE_URL/auth/github/start")
            .buildUpon()
            .appendQueryParameter("state", state)
            .build()

        val colorParams = CustomTabColorSchemeParams.Builder()
            .setToolbarColor(Color.parseColor("#0B0D12"))
            .build()

        val customTabsIntent = CustomTabsIntent.Builder()
            .setDefaultColorSchemeParams(colorParams)
            .setShowTitle(true)
            .build()

        try {
            customTabsIntent.launchUrl(context, authUri)
        } catch (e: Exception) {
            Log.w(TAG, "Custom Tabs unavailable, falling back to browser intent", e)
            context.startActivity(Intent(Intent.ACTION_VIEW, authUri))
        }
    }

    suspend fun handleCallbackUri(context: Context, uri: Uri): OAuthResult {
        val appCtx = context.applicationContext
        val error = uri.getQueryParameter("error")
        if (!error.isNullOrBlank()) {
            val result = OAuthResult.Error("GitHub sign-in cancelled ($error)")
            _authEvents.tryEmit(result)
            return result
        }

        val ticket = uri.getQueryParameter("ticket").orEmpty()
        val returnedState = uri.getQueryParameter("state").orEmpty()
        val prefs = appCtx.getSharedPreferences(PREFS_OAUTH, Context.MODE_PRIVATE)
        val expectedState = prefs.getString(KEY_PENDING_STATE, "").orEmpty()
        prefs.edit().remove(KEY_PENDING_STATE).apply()

        if (ticket.isBlank() || expectedState.isBlank() || returnedState != expectedState) {
            val result = OAuthResult.Error("Security check failed — please try connecting again")
            _authEvents.tryEmit(result)
            return result
        }

        val response = postJson(
            "$WORKER_BASE_URL/auth/github/exchange",
            JSONObject().apply {
                put("ticket", ticket)
                put("state", returnedState)
            }
        )

        if (response == null || !response.optBoolean("ok", false)) {
            val msg = response?.optString("error", "Exchange failed") ?: "Network error"
            val result = OAuthResult.Error("GitHub connect failed: $msg")
            _authEvents.tryEmit(result)
            return result
        }

        val session = GithubAuthSession(
            accessToken = response.optString("accessToken", ""),
            refreshToken = response.optString("refreshToken", ""),
            expiresAtMs = response.optLong("expiresAtMs", 0L),
            login = response.optString("login", ""),
            isOAuth = true
        )

        if (session.accessToken.isBlank() || !SecureTokenStorage.saveSession(appCtx, session)) {
            val result = OAuthResult.Error("Could not store GitHub session in Android Keystore")
            _authEvents.tryEmit(result)
            return result
        }

        // Sync in-memory token + auto-link verified GitHub handle in Firestore
        GitTrackRepository.loadSavedToken(appCtx)
        if (session.login.isNotBlank()) {
            GitTrackRepository.saveConnectedGithubHandle(appCtx, session.login)
        }
        GitTrackRepository.clearCache()

        val success = OAuthResult.Success(
            login = session.login,
            avatarUrl = response.optString("avatarUrl", "")
        )
        _authEvents.tryEmit(success)
        return success
    }

    /**
     * Returns a fresh GitHub access token, automatically rotating expired 8-hour tokens
     * using the stored 6-month refresh token without prompting the user.
     */
    suspend fun getValidAccessToken(context: Context, forceRefresh: Boolean = false): String {
        val appCtx = context.applicationContext
        val current = SecureTokenStorage.getSession(appCtx) ?: return ""

        if (!forceRefresh && !current.needsRefresh()) {
            return current.accessToken
        }

        if (!current.isOAuth || current.refreshToken.isBlank()) {
            return current.accessToken
        }

        return refreshMutex.withLock {
            // Re-check inside lock in case another coroutine already refreshed it
            val latest = SecureTokenStorage.getSession(appCtx) ?: return@withLock ""
            if (!forceRefresh && !latest.needsRefresh()) {
                return@withLock latest.accessToken
            }

            val resp = postJson(
                "$WORKER_BASE_URL/auth/github/refresh",
                JSONObject().apply { put("refreshToken", latest.refreshToken) }
            )

            if (resp != null && resp.optBoolean("ok", false)) {
                val updated = latest.copy(
                    accessToken = resp.optString("accessToken", latest.accessToken),
                    refreshToken = resp.optString("refreshToken", latest.refreshToken),
                    expiresAtMs = resp.optLong("expiresAtMs", latest.expiresAtMs)
                )
                SecureTokenStorage.saveSession(appCtx, updated)
                GitTrackRepository.loadSavedToken(appCtx)
                return@withLock updated.accessToken
            }

            val err = resp?.optString("error", "").orEmpty()
            if (err == "bad_refresh_token" || err == "incorrect_client_credentials") {
                Log.w(TAG, "Refresh token revoked/expired; clearing session")
                SecureTokenStorage.clearGithubPat(appCtx)
                GitTrackRepository.clearGithubToken(appCtx)
                return@withLock ""
            }

            // Transient network failure: keep existing token for retry
            latest.accessToken
        }
    }

    private suspend fun postJson(urlStr: String, body: JSONObject): JSONObject? =
        withContext(Dispatchers.IO) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 10_000
                    readTimeout = 10_000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Accept", "application/json")
                }
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
                val raw = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (raw.isBlank()) null else JSONObject(raw)
            } catch (e: Exception) {
                Log.e(TAG, "POST $urlStr failed", e)
                null
            } finally {
                conn?.disconnect()
            }
        }

    private fun generateNonce(): String {
        val bytes = ByteArray(24)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }
}