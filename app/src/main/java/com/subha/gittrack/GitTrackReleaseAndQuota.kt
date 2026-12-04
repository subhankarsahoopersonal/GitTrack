package com.subha.gittrack

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ApiQuotaInfo(
    val limit: Int,
    val remaining: Int,
    val used: Int,
    val resetEpochSeconds: Long,
    val isAuthenticated: Boolean
) {
    val remainingPercent: Int
        get() = if (limit > 0) ((remaining * 100f) / limit).toInt().coerceIn(0, 100) else 0

    fun formatResetCountdown(): String {
        val diffSec = (resetEpochSeconds - System.currentTimeMillis() / 1000L).coerceAtLeast(0L)
        val mins = (diffSec / 60L).toInt()
        return when {
            diffSec < 60L -> "resets <1m"
            mins < 60 -> "resets in ${mins}m"
            else -> {
                val fmt = SimpleDateFormat("h:mm a", Locale.getDefault())
                "resets ${fmt.format(Date(resetEpochSeconds * 1000L))}"
            }
        }
    }
}

data class ReleaseUpdateInfo(
    val latestTag: String,
    val latestVersion: String,
    val installedVersion: String,
    val releasePageUrl: String,
    val apkDownloadUrl: String?
) {
    val targetUrl: String
        get() = apkDownloadUrl ?: releasePageUrl
}

object GitTrackReleaseAndQuota {

    private const val REPO_OWNER = "subhankarsahoopersonal"
    private const val REPO_NAME = "GitTrack"

    private const val PREFS_RELEASE = "gittrack_release_prefs"
    private const val KEY_LAST_CHECK_MS = "last_release_check_ms"
    private const val KEY_CACHED_TAG = "cached_latest_tag"
    private const val KEY_CACHED_URL = "cached_latest_url"
    private const val CHECK_COOLDOWN_MS = 6L * 60L * 60L * 1000L // 6 hours

    /**
     * Fetches live core REST API quota from GitHub.
     * Calling GET /rate_limit does not consume primary rate-limit points.
     */
    suspend fun fetchApiQuota(token: String?): ApiQuotaInfo? = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL("https://api.github.com/rate_limit").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 8_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "GitTrack-Android")
                if (!token.isNullOrBlank()) {
                    setRequestProperty("Authorization", "Bearer $token")
                }
            }

            if (conn.responseCode != HttpURLConnection.HTTP_OK) return@withContext null

            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val core = JSONObject(body).optJSONObject("resources")?.optJSONObject("core")
                ?: return@withContext null

            val limit = core.optInt("limit", if (token.isNullOrBlank()) 60 else 5000)
            val remaining = core.optInt("remaining", 0)
            val used = core.optInt("used", (limit - remaining).coerceAtLeast(0))
            val reset = core.optLong("reset", 0L)

            ApiQuotaInfo(
                limit = limit,
                remaining = remaining,
                used = used,
                resetEpochSeconds = reset,
                isAuthenticated = !token.isNullOrBlank()
            )
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * Silently checks GitHub Releases for a newer version.
     * Throttled to once every 6 hours unless forceCheck = true.
     * Returns null if already up to date, offline, or no release is published yet.
     */
    suspend fun checkForUpdate(
        context: Context,
        token: String? = null,
        forceCheck: Boolean = false
    ): ReleaseUpdateInfo? = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences(PREFS_RELEASE, Context.MODE_PRIVATE)
        val installed = getInstalledVersionName(context)
        val now = System.currentTimeMillis()

        if (!forceCheck) {
            val lastCheck = prefs.getLong(KEY_LAST_CHECK_MS, 0L)
            if (now - lastCheck < CHECK_COOLDOWN_MS) {
                val cachedTag = prefs.getString(KEY_CACHED_TAG, null)
                val cachedUrl = prefs.getString(KEY_CACHED_URL, null)
                if (!cachedTag.isNullOrBlank() && !cachedUrl.isNullOrBlank() && isNewerVersion(cachedTag, installed)) {
                    return@withContext ReleaseUpdateInfo(
                        latestTag = cachedTag,
                        latestVersion = cleanVersion(cachedTag),
                        installedVersion = installed,
                        releasePageUrl = cachedUrl,
                        apkDownloadUrl = null
                    )
                }
                return@withContext null
            }
        }

        var conn: HttpURLConnection? = null
        try {
            val endpoint = "https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/releases/latest"
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 8_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "GitTrack-Android")
                if (!token.isNullOrBlank()) {
                    setRequestProperty("Authorization", "Bearer $token")
                }
            }

            // 404 simply means no published GitHub Release exists yet
            if (conn.responseCode != HttpURLConnection.HTTP_OK) {
                prefs.edit().putLong(KEY_LAST_CHECK_MS, now).apply()
                return@withContext null
            }

            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val tagName = json.optString("tag_name").trim()
            val htmlUrl = json.optString("html_url").trim()
            if (tagName.isEmpty() || htmlUrl.isEmpty()) return@withContext null

            var apkUrl: String? = null
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name").lowercase(Locale.US)
                    if (name.endsWith(".apk")) {
                        apkUrl = asset.optString("browser_download_url").takeIf { it.isNotBlank() }
                        break
                    }
                }
            }

            prefs.edit()
                .putLong(KEY_LAST_CHECK_MS, now)
                .putString(KEY_CACHED_TAG, tagName)
                .putString(KEY_CACHED_URL, apkUrl ?: htmlUrl)
                .apply()

            if (!isNewerVersion(tagName, installed)) {
                return@withContext null
            }

            ReleaseUpdateInfo(
                latestTag = tagName,
                latestVersion = cleanVersion(tagName),
                installedVersion = installed,
                releasePageUrl = htmlUrl,
                apkDownloadUrl = apkUrl
            )
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    fun getInstalledVersionName(context: Context): String {
        return try {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0)
            }
            info.versionName?.takeIf { it.isNotBlank() } ?: "1.0.0"
        } catch (_: Exception) {
            "1.0.0"
        }
    }

    fun isNewerVersion(remoteTag: String, localVersion: String): Boolean {
        val remoteParts = parseSemVer(remoteTag)
        val localParts = parseSemVer(localVersion)
        val maxLen = maxOf(remoteParts.size, localParts.size)
        for (i in 0 until maxLen) {
            val r = remoteParts.getOrElse(i) { 0 }
            val l = localParts.getOrElse(i) { 0 }
            if (r != l) return r > l
        }
        return false
    }

    private fun cleanVersion(raw: String): String =
        raw.trim().removePrefix("v").removePrefix("V")

    private fun parseSemVer(raw: String): List<Int> =
        cleanVersion(raw)
            .substringBefore("-")
            .substringBefore("+")
            .split(".")
            .map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
}