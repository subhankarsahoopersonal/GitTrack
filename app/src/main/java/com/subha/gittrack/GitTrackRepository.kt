package com.subha.gittrack

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs

data class ContributionDay(
    val date: String,
    val count: Int,
    val level: Int
)

data class GitHubUserStats(
    val username: String,
    val displayName: String,
    val avatarUrl: String,
    val currentStreak: Int,
    val bestStreak: Int,
    val growthPercent: Int,
    val commitsYear: Int,
    val commits16Weeks: Int,
    val commitsMonth: Int,
    val commitsWeek: Int,
    val prsMerged: Int,
    val starsEarned: Int,
    val latestRepo: String,
    val contributions: List<ContributionDay>
)

data class FriendFeedEvent(
    val username: String,
    val avatarUrl: String,
    val actionText: String,
    val repoName: String,
    val repoColorHex: String,
    val targetUrl: String,
    val timestampMillis: Long,
    val timeAgo: String
)

data class TrackedDeveloper(
    val username: String,
    val streakDays: Int,
    val latestRepo: String,
    val avatarUrl: String,
    var isMuted: Boolean = false
)

object GitTrackRepository {

    private const val TAG = "GITTRACK_REPO"
    private const val GITHUB_GRAPHQL_URL = "https://api.github.com/graphql"
    private const val PREFS_NAME = "gittrack_prefs"
    private const val DISK_CACHE_PREFS = "gittrack_disk_cache"
    private const val KEY_GITHUB_HANDLE = "connected_github_handle"
    private const val KEY_TRACKED_DEVS = "tracked_developers_json"
    private const val STATS_CACHE_MS = 10 * 60 * 1000L // 10 minutes
    private const val EVENTS_CACHE_MS = 5 * 60 * 1000L // 5 minutes
    private const val PUSH_DEDUPE_WINDOW_MS = 15 * 60 * 1000L // 15 minutes

    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    private val USER_STATS_GRAPHQL_QUERY = """
        query(${'$'}login: String!) {
          user(login: ${'$'}login) {
            login
            name
            avatarUrl
            contributionsCollection {
              contributionCalendar {
                totalContributions
                weeks {
                  contributionDays {
                    date
                    contributionCount
                    contributionLevel
                  }
                }
              }
            }
            pullRequests(states: [MERGED]) {
              totalCount
            }
            repositories(first: 100, ownerAffiliations: [OWNER], orderBy: {field: PUSHED_AT, direction: DESC}) {
              nodes {
                name
                stargazerCount
              }
            }
          }
        }
    """.trimIndent()

    private val FRIEND_ACTIVITY_GRAPHQL_QUERY = """
        query(${'$'}login: String!) {
          user(login: ${'$'}login) {
            login
            avatarUrl
            repositories(first: 3, ownerAffiliations: [OWNER], orderBy: {field: PUSHED_AT, direction: DESC}) {
              nodes {
                name
                url
                pushedAt
                defaultBranchRef {
                  target {
                    ... on Commit {
                      history(first: 5) {
                        nodes {
                          committedDate
                          url
                        }
                      }
                    }
                  }
                }
              }
            }
          }
        }
    """.trimIndent()

    private data class CacheEntry<T>(val data: T, val timestamp: Long)

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var githubPat: String? = null

    @Volatile
    private var trackedDevsCache: List<Pair<String, Boolean>>? = null

    private val statsCache = ConcurrentHashMap<String, CacheEntry<GitHubUserStats>>()
    private val eventsCache = ConcurrentHashMap<String, CacheEntry<List<FriendFeedEvent>>>()

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

    private val db: FirebaseFirestore get() = FirebaseFirestore.getInstance()
    private val uid: String? get() = FirebaseAuth.getInstance().currentUser?.uid

    private fun ensureContext(context: Context) {
        if (appContext == null) {
            appContext = context.applicationContext
        }
    }

    private fun diskPrefs(): SharedPreferences? {
        return appContext?.getSharedPreferences(DISK_CACHE_PREFS, Context.MODE_PRIVATE)
    }

    fun loadSavedToken(context: Context) {
        ensureContext(context)
        githubPat = SecureTokenStorage.getGithubPat(context).ifBlank { null }
    }

    fun saveGithubToken(context: Context, token: String): Boolean {
        ensureContext(context)
        val cleaned = token.trim()
        if (cleaned.isBlank()) {
            clearGithubToken(context)
            return true
        }
        val saved = SecureTokenStorage.saveGithubPat(context, cleaned)
        if (!saved) {
            Log.e(TAG, "Unable to persist GitHub PAT to Android Keystore")
            return false
        }
        githubPat = cleaned
        clearCache()
        return true
    }

    fun clearGithubToken(context: Context) {
        ensureContext(context)
        SecureTokenStorage.clearGithubPat(context)
        githubPat = null
        clearCache()
    }

    fun hasGithubToken(context: Context): Boolean {
        ensureContext(context)
        if (githubPat.isNullOrBlank()) {
            loadSavedToken(context)
        }
        return !githubPat.isNullOrBlank()
    }

    fun isOAuthConnected(context: Context): Boolean {
        ensureContext(context)
        return SecureTokenStorage.getSession(context)?.isOAuth == true
    }

    fun getActiveGithubToken(context: Context): String? {
        ensureContext(context)
        if (githubPat.isNullOrBlank()) {
            loadSavedToken(context)
        }
        return githubPat?.takeIf { it.isNotBlank() }
    }

    suspend fun getFreshGithubToken(context: Context): String? {
        ensureContext(context)
        return resolveTokenSuspend(forceRefresh = false).ifBlank { null }
    }

    suspend fun verifyGithubToken(token: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val cleaned = token.trim()
        if (cleaned.isBlank()) return@withContext false to "Token cannot be empty"

        val json = httpGetJson(
            url = "https://api.github.com/rate_limit",
            overrideToken = cleaned,
            bypassCache = true
        ) ?: return@withContext false to "Invalid or expired GitHub token"

        val core = json.optJSONObject("resources")?.optJSONObject("core")
        val limit = core?.optInt("limit", 0) ?: 0
        val remaining = core?.optInt("remaining", 0) ?: 0

        if (limit >= 1000) {
            true to "● Verified • $remaining / $limit req/hr • GraphQL unlocked"
        } else {
            false to "Token did not unlock authenticated rate limits"
        }
    }

    fun clearCache() {
        statsCache.clear()
        eventsCache.clear()
        trackedDevsCache = null
        diskPrefs()?.edit()?.clear()?.apply()
    }

    // -------------------------------------------------------------------------
    // SYNCHRONOUS CACHE ACCESSORS (ZERO-FLASH TAB & COLD-START BINDING)
    // -------------------------------------------------------------------------

    fun getCachedHandle(context: Context): String {
        ensureContext(context)
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_GITHUB_HANDLE, "")
            .orEmpty()
    }

    fun getCachedTrackedDevelopers(context: Context? = null): List<Pair<String, Boolean>> {
        context?.let { ensureContext(it) }
        trackedDevsCache?.let { return it }

        val raw = diskPrefs()?.getString(KEY_TRACKED_DEVS, null) ?: return emptyList()
        val parsed = deserializeTrackedDevs(raw)
        trackedDevsCache = parsed
        return parsed
    }

    fun getCachedUserStats(username: String): GitHubUserStats? {
        val key = username.trim().lowercase(Locale.US)
        if (key.isEmpty()) return null
        return getOrLoadStatsEntry(key)?.data
    }

    fun isUserStatsFresh(username: String): Boolean {
        val key = username.trim().lowercase(Locale.US)
        if (key.isEmpty()) return false
        val entry = getOrLoadStatsEntry(key) ?: return false
        return System.currentTimeMillis() - entry.timestamp < STATS_CACHE_MS
    }

    fun getCachedFriendsFeed(usernames: List<String>): List<FriendFeedEvent> {
        if (usernames.isEmpty()) return emptyList()
        return usernames.flatMap { username ->
            val key = username.trim().lowercase(Locale.US)
            getOrLoadEventsEntry(key)?.data?.map { it.copy(timeAgo = formatTimeAgo(it.timestampMillis)) }
                ?: emptyList()
        }.sortedByDescending { it.timestampMillis }.take(10)
    }

    fun getCachedStatsTimestamp(username: String): Long? {
        val key = username.trim().lowercase(Locale.US)
        if (key.isEmpty()) return null
        return getOrLoadStatsEntry(key)?.timestamp?.takeIf { it > 0L }
    }

    fun formatSyncAge(timestampMillis: Long): String {
        val diffSec = ((System.currentTimeMillis() - timestampMillis) / 1000L).coerceAtLeast(0L)
        return when {
            diffSec < 60L -> "just now"
            diffSec < 3600L -> "${diffSec / 60L}m ago"
            diffSec < 86400L -> "${diffSec / 3600L}h ago"
            else -> "${diffSec / 86400L}d ago"
        }
    }

    // -------------------------------------------------------------------------
    // FIRESTORE: USER PROFILE & CONNECTED GITHUB HANDLE
    // -------------------------------------------------------------------------

    suspend fun getConnectedGithubHandle(context: Context): String {
        ensureContext(context)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val local = prefs.getString(KEY_GITHUB_HANDLE, "").orEmpty()
        val userId = uid ?: return local

        return try {
            val doc = db.collection("users").document(userId).get().await()
            val remote = doc.getString("githubHandle").orEmpty()
            when {
                remote.isNotBlank() -> {
                    if (remote != local) {
                        prefs.edit().putString(KEY_GITHUB_HANDLE, remote).apply()
                    }
                    remote
                }
                local.isNotBlank() -> {
                    db.collection("users").document(userId)
                        .set(
                            mapOf("githubHandle" to local, "updatedAt" to System.currentTimeMillis()),
                            SetOptions.merge()
                        )
                        .await()
                    local
                }
                else -> ""
            }
        } catch (e: Exception) {
            Log.w(TAG, "Firestore handle read failed, using local cache", e)
            local
        }
    }

    suspend fun saveConnectedGithubHandle(context: Context, handle: String) {
        ensureContext(context)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_GITHUB_HANDLE, handle).apply()
        clearCache()

        val userId = uid ?: return
        try {
            db.collection("users").document(userId)
                .set(
                    mapOf("githubHandle" to handle, "updatedAt" to System.currentTimeMillis()),
                    SetOptions.merge()
                )
                .await()
        } catch (e: Exception) {
            Log.w(TAG, "Firestore handle save failed", e)
        }
    }

    suspend fun saveNotificationPreference(key: String, enabled: Boolean) {
        val userId = uid ?: return
        try {
            db.collection("users").document(userId)
                .set(mapOf(key to enabled), SetOptions.merge())
                .await()
        } catch (e: Exception) {
            Log.w(TAG, "Firestore preference save failed", e)
        }
    }

    fun saveFcmTokenToFirestore(token: String) {
        val userId = uid ?: return
        if (token.isBlank()) return

        db.collection("users").document(userId)
            .set(
                mapOf(
                    "fcmToken" to token,
                    "fcmTokenUpdatedAt" to System.currentTimeMillis()
                ),
                SetOptions.merge()
            )
            .addOnFailureListener { e ->
                Log.w(TAG, "Failed saving FCM token to Firestore", e)
            }
    }

    // -------------------------------------------------------------------------
    // FIRESTORE: TRACKED DEVELOPERS
    // -------------------------------------------------------------------------

    suspend fun getTrackedDevelopersFromFirestore(): List<Pair<String, Boolean>> {
        val userId = uid ?: return getCachedTrackedDevelopers()
        return try {
            val snapshot = db.collection("users")
                .document(userId)
                .collection("tracked_developers")
                .orderBy("addedAt")
                .get()
                .await()

            val list = snapshot.documents.mapNotNull { doc ->
                val username = doc.getString("username")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val muted = doc.getBoolean("isMuted") ?: false
                username to muted
            }
            saveTrackedDevsToCache(list)
            list
        } catch (e: Exception) {
            Log.w(TAG, "Failed loading tracked developers, using cached list", e)
            getCachedTrackedDevelopers()
        }
    }

    suspend fun addTrackedDeveloperToFirestore(username: String) {
        val userId = uid ?: return
        try {
            db.collection("users")
                .document(userId)
                .collection("tracked_developers")
                .document(username.lowercase(Locale.US))
                .set(
                    mapOf(
                        "username" to username,
                        "isMuted" to false,
                        "addedAt" to System.currentTimeMillis()
                    )
                )
                .await()

            val updated = getCachedTrackedDevelopers()
                .filterNot { it.first.equals(username, ignoreCase = true) } + (username to false)
            saveTrackedDevsToCache(updated)
        } catch (e: Exception) {
            Log.w(TAG, "Failed adding tracked developer", e)
        }
    }

    suspend fun updateDeveloperMuteInFirestore(username: String, isMuted: Boolean) {
        val userId = uid ?: return
        try {
            db.collection("users")
                .document(userId)
                .collection("tracked_developers")
                .document(username.lowercase(Locale.US))
                .set(mapOf("isMuted" to isMuted), SetOptions.merge())
                .await()

            val updated = getCachedTrackedDevelopers().map { (u, muted) ->
                if (u.equals(username, ignoreCase = true)) u to isMuted else u to muted
            }
            saveTrackedDevsToCache(updated)
        } catch (e: Exception) {
            Log.w(TAG, "Failed updating mute state", e)
        }
    }

    suspend fun removeTrackedDeveloperFromFirestore(username: String) {
        val userId = uid ?: return
        try {
            db.collection("users")
                .document(userId)
                .collection("tracked_developers")
                .document(username.lowercase(Locale.US))
                .delete()
                .await()

            val updated = getCachedTrackedDevelopers()
                .filterNot { it.first.equals(username, ignoreCase = true) }
            saveTrackedDevsToCache(updated)
        } catch (e: Exception) {
            Log.w(TAG, "Failed removing tracked developer", e)
        }
    }

    // -------------------------------------------------------------------------
    // GITHUB LIVE API (GRAPHQL FAST PATH + PUBLIC REST AUTOMATIC FALLBACK)
    // -------------------------------------------------------------------------

    suspend fun fetchUserStats(username: String, forceRefresh: Boolean = false): GitHubUserStats? =
        withContext(Dispatchers.IO) {
            val cleanedUsername = username.trim()
            val key = cleanedUsername.lowercase(Locale.US)
            if (key.isEmpty()) return@withContext null

            val existingCached = getOrLoadStatsEntry(key)
            if (!forceRefresh && existingCached != null &&
                System.currentTimeMillis() - existingCached.timestamp < STATS_CACHE_MS
            ) {
                return@withContext existingCached.data
            }

            val activeToken = resolveTokenSuspend(forceRefresh = false).ifBlank { null }

            val stats = if (!activeToken.isNullOrBlank()) {
                fetchUserStatsViaGraphQL(cleanedUsername, activeToken, forceRefresh)
                    ?: run {
                        Log.w(TAG, "GraphQL fetch failed for @$cleanedUsername, falling back to public REST")
                        fetchUserStatsViaPublicRest(cleanedUsername, existingCached, forceRefresh)
                    }
            } else {
                fetchUserStatsViaPublicRest(cleanedUsername, existingCached, forceRefresh)
            }

            if (stats != null) {
                val now = System.currentTimeMillis()
                statsCache[key] = CacheEntry(stats, now)
                saveStatsToDisk(key, stats, now)
            }

            stats
        }

    private fun fetchUserStatsViaGraphQL(
        username: String,
        token: String,
        forceRefresh: Boolean
    ): GitHubUserStats? {
        return try {
            val variables = JSONObject().put("login", username)
            val root = httpPostGraphQL(
                query = USER_STATS_GRAPHQL_QUERY,
                variables = variables,
                token = token,
                bypassCache = forceRefresh
            ) ?: return null

            val userObj = root.optJSONObject("data")?.optJSONObject("user") ?: return null
            val login = userObj.optString("login", username).ifBlank { username }
            val rawName = if (userObj.isNull("name")) "" else userObj.optString("name", "")
            val displayName = rawName.ifBlank { login }
            val avatarUrl = userObj.optString("avatarUrl", "https://github.com/$login.png")
                .ifBlank { "https://github.com/$login.png" }

            val calendarObj = userObj.optJSONObject("contributionsCollection")
                ?.optJSONObject("contributionCalendar")
            var commitsYear = calendarObj?.optInt("totalContributions", 0) ?: 0
            val contributions = mutableListOf<ContributionDay>()

            val weeksArr = calendarObj?.optJSONArray("weeks")
            if (weeksArr != null) {
                for (w in 0 until weeksArr.length()) {
                    val daysArr = weeksArr.optJSONObject(w)?.optJSONArray("contributionDays") ?: continue
                    for (d in 0 until daysArr.length()) {
                        val dayObj = daysArr.optJSONObject(d) ?: continue
                        val date = dayObj.optString("date")
                        if (date.isBlank()) continue
                        contributions.add(
                            ContributionDay(
                                date = date,
                                count = dayObj.optInt("contributionCount", 0),
                                level = mapGraphQLLevel(dayObj.optString("contributionLevel"))
                            )
                        )
                    }
                }
            }

            contributions.sortBy { it.date }
            if (commitsYear == 0) {
                commitsYear = contributions.sumOf { it.count }
            }

            val prsMerged = userObj.optJSONObject("pullRequests")?.optInt("totalCount", 0) ?: 0

            val repoNodes = userObj.optJSONObject("repositories")?.optJSONArray("nodes")
            var totalStars = 0
            var latestRepo = "no public repos"
            if (repoNodes != null && repoNodes.length() > 0) {
                for (i in 0 until repoNodes.length()) {
                    val repo = repoNodes.optJSONObject(i) ?: continue
                    if (latestRepo == "no public repos") {
                        latestRepo = repo.optString("name", "repository").ifBlank { "repository" }
                    }
                    totalStars += repo.optInt("stargazerCount", 0)
                }
            }

            Log.d(TAG, "Synced @$login via GitHub GraphQL (1 call)")
            buildUserStats(
                login = login,
                displayName = displayName,
                avatarUrl = avatarUrl,
                commitsYear = commitsYear,
                prsMerged = prsMerged,
                totalStars = totalStars,
                latestRepo = latestRepo,
                contributions = contributions
            )
        } catch (e: Exception) {
            Log.w(TAG, "GraphQL parse error for $username", e)
            null
        }
    }

    private suspend fun fetchUserStatsViaPublicRest(
        username: String,
        existingCached: CacheEntry<GitHubUserStats>?,
        forceRefresh: Boolean
    ): GitHubUserStats? {
        return try {
            coroutineScope {
                val profileDeferred = async {
                    httpGetJson(
                        url = "https://api.github.com/users/$username",
                        bypassCache = forceRefresh
                    )
                }
                val reposDeferred = async {
                    httpGetArray(
                        url = "https://api.github.com/users/$username/repos?per_page=100&sort=pushed&type=owner",
                        bypassCache = forceRefresh
                    )
                }
                val prsDeferred = async {
                    httpGetJson(
                        url = "https://api.github.com/search/issues?q=author:$username+type:pr+is:merged&per_page=1",
                        bypassCache = forceRefresh
                    )
                }
                val contribDeferred = async {
                    httpGetJson(
                        url = "https://github-contributions-api.jogruber.de/v4/$username?y=last",
                        bypassCache = forceRefresh
                    )
                }

                val profileJson = profileDeferred.await() ?: return@coroutineScope null
                val login = profileJson.optString("login", username)
                val rawName = if (profileJson.isNull("name")) "" else profileJson.optString("name", "")
                val displayName = rawName.ifBlank { login }
                val avatarUrl = profileJson.optString("avatar_url", "https://github.com/$login.png")

                val reposArray = reposDeferred.await()
                var totalStars = 0
                var latestRepo = "no public repos"
                if (reposArray != null && reposArray.length() > 0) {
                    latestRepo = reposArray.getJSONObject(0).optString("name", "repository")
                    for (i in 0 until reposArray.length()) {
                        totalStars += reposArray.getJSONObject(i).optInt("stargazers_count", 0)
                    }
                }

                val prsMerged = prsDeferred.await()?.optInt("total_count", 0) ?: 0

                val contributions = mutableListOf<ContributionDay>()
                var commitsYear = 0
                val contribJson = contribDeferred.await()
                if (contribJson != null) {
                    val totalObj = contribJson.optJSONObject("total")
                    commitsYear = totalObj?.optInt("lastYear", 0) ?: 0
                    val arr = contribJson.optJSONArray("contributions")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val item = arr.getJSONObject(i)
                            contributions.add(
                                ContributionDay(
                                    date = item.optString("date"),
                                    count = item.optInt("count", 0),
                                    level = item.optInt("level", 0).coerceIn(0, 4)
                                )
                            )
                        }
                    }
                    if (commitsYear == 0) {
                        commitsYear = contributions.sumOf { it.count }
                    }
                } else if (existingCached != null) {
                    contributions.addAll(existingCached.data.contributions)
                    commitsYear = existingCached.data.commitsYear
                }

                Log.d(TAG, "Synced @$login via Public REST fallback")
                buildUserStats(
                    login = login,
                    displayName = displayName,
                    avatarUrl = avatarUrl,
                    commitsYear = commitsYear,
                    prsMerged = prsMerged,
                    totalStars = totalStars,
                    latestRepo = latestRepo,
                    contributions = contributions
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error fetching GitHub REST stats for $username", e)
            null
        }
    }

    private fun buildUserStats(
        login: String,
        displayName: String,
        avatarUrl: String,
        commitsYear: Int,
        prsMerged: Int,
        totalStars: Int,
        latestRepo: String,
        contributions: List<ContributionDay>
    ): GitHubUserStats {
        val (currentStreak, bestStreak) = calculateStreaks(contributions)
        val commitsWeek = contributions.takeLast(7).sumOf { it.count }
        val commitsMonth = contributions.takeLast(30).sumOf { it.count }
        val prevMonth = contributions.dropLast(30).takeLast(30).sumOf { it.count }
        val commits16Weeks = contributions.takeLast(112).sumOf { it.count }

        val growthPercent = when {
            prevMonth > 0 -> (((commitsMonth - prevMonth) * 100.0) / prevMonth).toInt()
            commitsMonth > 0 -> 100
            else -> 0
        }

        return GitHubUserStats(
            username = login,
            displayName = displayName,
            avatarUrl = avatarUrl,
            currentStreak = currentStreak,
            bestStreak = bestStreak,
            growthPercent = growthPercent,
            commitsYear = commitsYear,
            commits16Weeks = commits16Weeks,
            commitsMonth = commitsMonth,
            commitsWeek = commitsWeek,
            prsMerged = prsMerged,
            starsEarned = totalStars,
            latestRepo = latestRepo,
            contributions = contributions
        )
    }

    private fun mapGraphQLLevel(level: String): Int = when (level) {
        "FIRST_QUARTILE" -> 1
        "SECOND_QUARTILE" -> 2
        "THIRD_QUARTILE" -> 3
        "FOURTH_QUARTILE" -> 4
        else -> 0
    }

    // -------------------------------------------------------------------------
    // FRIENDS FEED (REAL-TIME REPO PUSHES + PUBLIC EVENTS MERGED)
    // -------------------------------------------------------------------------

    suspend fun fetchFriendsFeed(usernames: List<String>, forceRefresh: Boolean = false): List<FriendFeedEvent> =
        withContext(Dispatchers.IO) {
            if (usernames.isEmpty()) return@withContext emptyList()

            coroutineScope {
                usernames.map { username ->
                    async { fetchEventsForUser(username, forceRefresh) }
                }.flatMap { it.await() }
                    .sortedByDescending { it.timestampMillis }
                    .take(10)
            }
        }

    private suspend fun fetchEventsForUser(username: String, forceRefresh: Boolean): List<FriendFeedEvent> {
        val cleaned = username.trim()
        val key = cleaned.lowercase(Locale.US)
        val existingCached = getOrLoadEventsEntry(key)

        if (!forceRefresh && existingCached != null &&
            System.currentTimeMillis() - existingCached.timestamp < EVENTS_CACHE_MS
        ) {
            return existingCached.data.map { it.copy(timeAgo = formatTimeAgo(it.timestampMillis)) }
        }

        val activeToken = resolveTokenSuspend(forceRefresh = false).ifBlank { null }

        val (realtimePushes, publicEvents) = coroutineScope {
            val realtimeDeferred = async {
                if (!activeToken.isNullOrBlank()) {
                    fetchRealtimePushesViaGraphQL(cleaned, activeToken, forceRefresh)
                        ?: fetchRealtimePushesViaRest(cleaned, forceRefresh)
                } else {
                    fetchRealtimePushesViaRest(cleaned, forceRefresh)
                }
            }
            val publicEventsDeferred = async {
                fetchPublicEventsViaRest(cleaned, forceRefresh)
            }
            realtimeDeferred.await() to publicEventsDeferred.await()
        }

        // Both endpoints failed (likely offline) -> preserve existing cache
        if (realtimePushes == null && publicEvents == null) {
            return existingCached?.data?.map { it.copy(timeAgo = formatTimeAgo(it.timestampMillis)) }
                ?: emptyList()
        }

        val merged = mergeAndDedupeFriendEvents(
            realtimePushes = realtimePushes.orEmpty(),
            publicEvents = publicEvents.orEmpty()
        )

        val now = System.currentTimeMillis()
        eventsCache[key] = CacheEntry(merged, now)
        saveEventsToDisk(key, merged, now)
        return merged
    }

    private fun fetchRealtimePushesViaGraphQL(
        username: String,
        token: String,
        forceRefresh: Boolean
    ): List<FriendFeedEvent>? {
        return try {
            val root = httpPostGraphQL(
                query = FRIEND_ACTIVITY_GRAPHQL_QUERY,
                variables = JSONObject().put("login", username),
                token = token,
                bypassCache = forceRefresh
            ) ?: return null

            val userObj = root.optJSONObject("data")?.optJSONObject("user") ?: return null
            val login = userObj.optString("login", username).ifBlank { username }
            val avatarUrl = userObj.optString("avatarUrl", "https://github.com/$login.png")
                .ifBlank { "https://github.com/$login.png" }

            val repoNodes = userObj.optJSONObject("repositories")?.optJSONArray("nodes")
                ?: return emptyList()

            val result = mutableListOf<FriendFeedEvent>()
            for (i in 0 until repoNodes.length()) {
                val repo = repoNodes.optJSONObject(i) ?: continue
                val repoName = repo.optString("name").ifBlank { continue }
                val repoUrl = repo.optString("url").ifBlank { "https://github.com/$login/$repoName" }
                val pushedAtMillis = parseIsoMillis(repo.optString("pushedAt")) ?: continue

                val historyNodes = repo.optJSONObject("defaultBranchRef")
                    ?.optJSONObject("target")
                    ?.optJSONObject("history")
                    ?.optJSONArray("nodes")

                var eventMillis = pushedAtMillis
                var targetUrl = repoUrl
                var actionText = "$login pushed new commits"

                if (historyNodes != null && historyNodes.length() > 0) {
                    val latestCommit = historyNodes.optJSONObject(0)
                    val latestCommitMillis = parseIsoMillis(latestCommit?.optString("committedDate"))
                    val latestCommitUrl = latestCommit?.optString("url").orEmpty()

                    if (latestCommitMillis != null && abs(pushedAtMillis - latestCommitMillis) <= PUSH_DEDUPE_WINDOW_MS) {
                        var commitCount = 0
                        for (c in 0 until historyNodes.length()) {
                            val cMillis = parseIsoMillis(historyNodes.optJSONObject(c)?.optString("committedDate"))
                                ?: continue
                            if (abs(latestCommitMillis - cMillis) <= PUSH_DEDUPE_WINDOW_MS) {
                                commitCount++
                            }
                        }
                        commitCount = commitCount.coerceAtLeast(1)
                        val plural = if (commitCount == 1) "commit" else "commits"
                        actionText = "$login pushed $commitCount $plural"
                        eventMillis = maxOf(pushedAtMillis, latestCommitMillis)
                        if (latestCommitUrl.isNotBlank()) {
                            targetUrl = latestCommitUrl
                        }
                    }
                }

                result.add(
                    FriendFeedEvent(
                        username = login,
                        avatarUrl = avatarUrl,
                        actionText = actionText,
                        repoName = repoName,
                        repoColorHex = "#58A6FF",
                        targetUrl = targetUrl,
                        timestampMillis = eventMillis,
                        timeAgo = formatTimeAgo(eventMillis)
                    )
                )
            }
            result
        } catch (e: Exception) {
            Log.w(TAG, "GraphQL realtime feed error for $username", e)
            null
        }
    }

    private fun fetchRealtimePushesViaRest(
        username: String,
        forceRefresh: Boolean
    ): List<FriendFeedEvent>? {
        val reposArray = httpGetArray(
            url = "https://api.github.com/users/$username/repos?per_page=3&sort=pushed&type=owner",
            bypassCache = forceRefresh
        ) ?: return null

        val result = mutableListOf<FriendFeedEvent>()
        for (i in 0 until reposArray.length()) {
            val repo = reposArray.optJSONObject(i) ?: continue
            val repoName = repo.optString("name").ifBlank { continue }
            val owner = repo.optJSONObject("owner")
            val login = owner?.optString("login", username).orEmpty().ifBlank { username }
            val avatarUrl = owner?.optString("avatar_url", "https://github.com/$login.png")
                .orEmpty()
                .ifBlank { "https://github.com/$login.png" }
            val repoUrl = repo.optString("html_url").ifBlank { "https://github.com/$login/$repoName" }
            val pushedAtMillis = parseIsoMillis(repo.optString("pushed_at")) ?: continue

            result.add(
                FriendFeedEvent(
                    username = login,
                    avatarUrl = avatarUrl,
                    actionText = "$login pushed new commits",
                    repoName = repoName,
                    repoColorHex = "#58A6FF",
                    targetUrl = repoUrl,
                    timestampMillis = pushedAtMillis,
                    timeAgo = formatTimeAgo(pushedAtMillis)
                )
            )
        }
        return result
    }

    private fun fetchPublicEventsViaRest(
        username: String,
        forceRefresh: Boolean
    ): List<FriendFeedEvent>? {
        val eventsArray = httpGetArray(
            url = "https://api.github.com/users/$username/events/public?per_page=15",
            bypassCache = forceRefresh
        ) ?: return null

        val result = mutableListOf<FriendFeedEvent>()
        for (i in 0 until eventsArray.length()) {
            val event = eventsArray.optJSONObject(i) ?: continue
            val type = event.optString("type")
            val actor = event.optJSONObject("actor")
            val login = actor?.optString("login", username) ?: username
            val avatarUrl = actor?.optString("avatar_url", "https://github.com/$login.png")
                ?: "https://github.com/$login.png"
            val fullRepo = event.optJSONObject("repo")?.optString("name", "") ?: ""
            val shortRepo = fullRepo.substringAfter("/", fullRepo)
            val millis = parseIsoMillis(event.optString("created_at")) ?: continue

            val repoUrl = if (fullRepo.isNotBlank()) {
                "https://github.com/$fullRepo"
            } else {
                "https://github.com/$login"
            }

            when (type) {
                "PushEvent" -> {
                    val payload = event.optJSONObject("payload")
                    val commitCount = payload?.optInt("size", 0)
                        ?.takeIf { it > 0 }
                        ?: payload?.optJSONArray("commits")?.length()
                        ?: 1
                    val plural = if (commitCount == 1) "commit" else "commits"
                    result.add(
                        FriendFeedEvent(
                            username = login,
                            avatarUrl = avatarUrl,
                            actionText = "$login pushed $commitCount $plural",
                            repoName = shortRepo,
                            repoColorHex = "#58A6FF",
                            targetUrl = repoUrl,
                            timestampMillis = millis,
                            timeAgo = formatTimeAgo(millis)
                        )
                    )
                }

                "PullRequestEvent" -> {
                    val payload = event.optJSONObject("payload")
                    val action = payload?.optString("action", "opened") ?: "opened"
                    val prUrl = payload?.optJSONObject("pull_request")
                        ?.optString("html_url")
                        ?.takeIf { it.isNotBlank() }
                        ?: "$repoUrl/pulls"

                    result.add(
                        FriendFeedEvent(
                            username = login,
                            avatarUrl = avatarUrl,
                            actionText = "$login $action a PR",
                            repoName = shortRepo,
                            repoColorHex = "#D08CFF",
                            targetUrl = prUrl,
                            timestampMillis = millis,
                            timeAgo = formatTimeAgo(millis)
                        )
                    )
                }

                "CreateEvent" -> {
                    val refType = event.optJSONObject("payload")?.optString("ref_type", "repo") ?: "repo"
                    if (refType == "repository") {
                        result.add(
                            FriendFeedEvent(
                                username = login,
                                avatarUrl = avatarUrl,
                                actionText = "$login created a new repo",
                                repoName = shortRepo,
                                repoColorHex = "#39FF88",
                                targetUrl = repoUrl,
                                timestampMillis = millis,
                                timeAgo = formatTimeAgo(millis)
                            )
                        )
                    }
                }
            }

            if (result.size >= 5) break
        }

        return result
    }

    private fun mergeAndDedupeFriendEvents(
        realtimePushes: List<FriendFeedEvent>,
        publicEvents: List<FriendFeedEvent>
    ): List<FriendFeedEvent> {
        val merged = mutableListOf<FriendFeedEvent>()
        merged.addAll(realtimePushes)

        for (ev in publicEvents) {
            val isPush = ev.repoColorHex == "#58A6FF"
            if (!isPush) {
                merged.add(ev)
                continue
            }

            val duplicateIdx = merged.indexOfFirst { existing ->
                existing.repoColorHex == "#58A6FF" &&
                        existing.repoName.equals(ev.repoName, ignoreCase = true) &&
                        abs(existing.timestampMillis - ev.timestampMillis) <= PUSH_DEDUPE_WINDOW_MS
            }

            if (duplicateIdx == -1) {
                merged.add(ev)
            } else {
                val existing = merged[duplicateIdx]
                if (existing.actionText.endsWith("pushed new commits")) {
                    val fresherMillis = maxOf(existing.timestampMillis, ev.timestampMillis)
                    merged[duplicateIdx] = existing.copy(
                        actionText = ev.actionText,
                        timestampMillis = fresherMillis,
                        timeAgo = formatTimeAgo(fresherMillis)
                    )
                }
            }
        }

        return merged
            .sortedByDescending { it.timestampMillis }
            .take(3)
    }

    // -------------------------------------------------------------------------
    // PERSISTENT DISK CACHE SERIALIZATION
    // -------------------------------------------------------------------------

    private fun getOrLoadStatsEntry(key: String): CacheEntry<GitHubUserStats>? {
        statsCache[key]?.let { return it }
        val raw = diskPrefs()?.getString("stats_$key", null) ?: return null
        val loaded = deserializeStats(raw) ?: return null
        statsCache[key] = loaded
        return loaded
    }

    private fun getOrLoadEventsEntry(key: String): CacheEntry<List<FriendFeedEvent>>? {
        eventsCache[key]?.let { return it }
        val raw = diskPrefs()?.getString("events_$key", null) ?: return null
        val loaded = deserializeEvents(raw) ?: return null
        eventsCache[key] = loaded
        return loaded
    }

    private fun saveTrackedDevsToCache(list: List<Pair<String, Boolean>>) {
        trackedDevsCache = list
        val arr = JSONArray()
        list.forEach { (username, isMuted) ->
            arr.put(
                JSONObject().apply {
                    put("username", username)
                    put("isMuted", isMuted)
                }
            )
        }
        diskPrefs()?.edit()?.putString(KEY_TRACKED_DEVS, arr.toString())?.apply()
    }

    private fun deserializeTrackedDevs(raw: String): List<Pair<String, Boolean>> {
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val username = obj.optString("username")
                    if (username.isNotBlank()) {
                        add(username to obj.optBoolean("isMuted", false))
                    }
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveStatsToDisk(key: String, stats: GitHubUserStats, timestamp: Long) {
        try {
            val contribArr = JSONArray()
            stats.contributions.forEach { day ->
                contribArr.put(
                    JSONObject().apply {
                        put("date", day.date)
                        put("count", day.count)
                        put("level", day.level)
                    }
                )
            }
            val json = JSONObject().apply {
                put("cachedAt", timestamp)
                put("username", stats.username)
                put("displayName", stats.displayName)
                put("avatarUrl", stats.avatarUrl)
                put("currentStreak", stats.currentStreak)
                put("bestStreak", stats.bestStreak)
                put("growthPercent", stats.growthPercent)
                put("commitsYear", stats.commitsYear)
                put("commits16Weeks", stats.commits16Weeks)
                put("commitsMonth", stats.commitsMonth)
                put("commitsWeek", stats.commitsWeek)
                put("prsMerged", stats.prsMerged)
                put("starsEarned", stats.starsEarned)
                put("latestRepo", stats.latestRepo)
                put("contributions", contribArr)
            }.toString()
            diskPrefs()?.edit()?.putString("stats_$key", json)?.apply()
        } catch (e: Exception) {
            Log.w(TAG, "Failed saving stats cache for $key", e)
        }
    }

    private fun deserializeStats(raw: String): CacheEntry<GitHubUserStats>? {
        return try {
            val obj = JSONObject(raw)
            val cachedAt = obj.optLong("cachedAt", 0L)
            val contribArr = obj.optJSONArray("contributions") ?: JSONArray()
            val contributions = buildList {
                for (i in 0 until contribArr.length()) {
                    val item = contribArr.getJSONObject(i)
                    add(
                        ContributionDay(
                            date = item.optString("date"),
                            count = item.optInt("count", 0),
                            level = item.optInt("level", 0).coerceIn(0, 4)
                        )
                    )
                }
            }
            val stats = GitHubUserStats(
                username = obj.optString("username"),
                displayName = obj.optString("displayName"),
                avatarUrl = obj.optString("avatarUrl"),
                currentStreak = obj.optInt("currentStreak"),
                bestStreak = obj.optInt("bestStreak"),
                growthPercent = obj.optInt("growthPercent"),
                commitsYear = obj.optInt("commitsYear"),
                commits16Weeks = obj.optInt("commits16Weeks"),
                commitsMonth = obj.optInt("commitsMonth"),
                commitsWeek = obj.optInt("commitsWeek"),
                prsMerged = obj.optInt("prsMerged"),
                starsEarned = obj.optInt("starsEarned"),
                latestRepo = obj.optString("latestRepo"),
                contributions = contributions
            )
            if (stats.username.isBlank()) null else CacheEntry(stats, cachedAt)
        } catch (_: Exception) {
            null
        }
    }

    private fun saveEventsToDisk(key: String, events: List<FriendFeedEvent>, timestamp: Long) {
        try {
            val arr = JSONArray()
            events.forEach { ev ->
                arr.put(
                    JSONObject().apply {
                        put("username", ev.username)
                        put("avatarUrl", ev.avatarUrl)
                        put("actionText", ev.actionText)
                        put("repoName", ev.repoName)
                        put("repoColorHex", ev.repoColorHex)
                        put("targetUrl", ev.targetUrl)
                        put("timestampMillis", ev.timestampMillis)
                    }
                )
            }
            val wrapper = JSONObject().apply {
                put("cachedAt", timestamp)
                put("events", arr)
            }.toString()
            diskPrefs()?.edit()?.putString("events_$key", wrapper)?.apply()
        } catch (e: Exception) {
            Log.w(TAG, "Failed saving events cache for $key", e)
        }
    }

    private fun deserializeEvents(raw: String): CacheEntry<List<FriendFeedEvent>>? {
        return try {
            val wrapper = JSONObject(raw)
            val cachedAt = wrapper.optLong("cachedAt", 0L)
            val arr = wrapper.optJSONArray("events") ?: JSONArray()
            val list = buildList {
                for (i in 0 until arr.length()) {
                    val ev = arr.getJSONObject(i)
                    val ts = ev.optLong("timestampMillis", System.currentTimeMillis())
                    add(
                        FriendFeedEvent(
                            username = ev.optString("username"),
                            avatarUrl = ev.optString("avatarUrl"),
                            actionText = ev.optString("actionText"),
                            repoName = ev.optString("repoName"),
                            repoColorHex = ev.optString("repoColorHex", "#58A6FF"),
                            targetUrl = ev.optString("targetUrl"),
                            timestampMillis = ts,
                            timeAgo = formatTimeAgo(ts)
                        )
                    )
                }
            }
            CacheEntry(list, cachedAt)
        } catch (_: Exception) {
            null
        }
    }

    // -------------------------------------------------------------------------
    // HELPERS & AUTO-REFRESHING AUTH TRANSPORT
    // -------------------------------------------------------------------------

    private fun parseIsoMillis(iso: String?): Long? {
        if (iso.isNullOrBlank()) return null
        return try {
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }.parse(iso)?.time
        } catch (_: Exception) {
            null
        }
    }

    private fun calculateStreaks(days: List<ContributionDay>): Pair<Int, Int> {
        if (days.isEmpty()) return 0 to 0

        var best = 0
        var running = 0
        for (day in days) {
            if (day.count > 0) {
                running++
                if (running > best) best = running
            } else {
                running = 0
            }
        }

        var current = 0
        var index = days.lastIndex
        if (index >= 0 && days[index].count == 0) {
            index--
        }
        while (index >= 0 && days[index].count > 0) {
            current++
            index--
        }

        return current to maxOf(best, current)
    }

    private fun formatTimeAgo(timestampMillis: Long): String {
        val diffMinutes = ((System.currentTimeMillis() - timestampMillis) / 60000L).coerceAtLeast(1L)
        return when {
            diffMinutes < 60 -> "${diffMinutes}m"
            diffMinutes < 1440 -> "${diffMinutes / 60}h"
            else -> "${diffMinutes / 1440}d"
        }
    }

    private suspend fun resolveTokenSuspend(forceRefresh: Boolean = false): String {
        val ctx = appContext ?: return githubPat.orEmpty()
        val fresh = GitHubOAuthManager.getValidAccessToken(ctx, forceRefresh = forceRefresh)
        githubPat = fresh.ifBlank { null }
        return fresh
    }

    private fun resolveToken(forceRefresh: Boolean = false): String {
        val ctx = appContext ?: return githubPat.orEmpty()
        val fresh = runBlocking {
            GitHubOAuthManager.getValidAccessToken(ctx, forceRefresh = forceRefresh)
        }
        githubPat = fresh.ifBlank { null }
        return fresh
    }

    private fun httpPostGraphQL(
        query: String,
        variables: JSONObject,
        token: String,
        bypassCache: Boolean,
        allowAuthRetry: Boolean = true
    ): JSONObject? {
        val payload = JSONObject().apply {
            put("query", query)
            put("variables", variables)
        }.toString()

        val builder = Request.Builder()
            .url(GITHUB_GRAPHQL_URL)
            .header("User-Agent", "GitTrack-Android")
            .header("Accept", "application/vnd.github+json")
            .header("Authorization", "Bearer $token")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))

        if (bypassCache) {
            builder.header("Cache-Control", "no-cache")
            builder.header("Pragma", "no-cache")
        }

        var shouldRetryAfterRefresh = false

        val result = try {
            httpClient.newCall(builder.build()).execute().use { response ->
                if (response.code == 401 && allowAuthRetry) {
                    shouldRetryAfterRefresh = true
                    null
                } else if (!response.isSuccessful) {
                    Log.w(TAG, "GraphQL HTTP ${response.code}")
                    null
                } else {
                    response.body?.string()?.let { JSONObject(it) }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "GraphQL network error", e)
            null
        }

        if (shouldRetryAfterRefresh) {
            val refreshed = resolveToken(forceRefresh = true)
            if (refreshed.isNotBlank() && refreshed != token) {
                return httpPostGraphQL(
                    query = query,
                    variables = variables,
                    token = refreshed,
                    bypassCache = bypassCache,
                    allowAuthRetry = false
                )
            }
        }

        return result
    }

    private fun httpGetString(
        url: String,
        overrideToken: String? = null,
        bypassCache: Boolean = false,
        allowAuthRetry: Boolean = true
    ): String? {
        val isGithubApi = url.startsWith("https://api.github.com/")
        val tokenToUse = when {
            !overrideToken.isNullOrBlank() -> overrideToken
            isGithubApi -> resolveToken(forceRefresh = false)
            else -> ""
        }

        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", "GitTrack-Android")

        if (isGithubApi) {
            builder.header("Accept", "application/vnd.github+json")
            if (tokenToUse.isNotBlank()) {
                builder.header("Authorization", "Bearer $tokenToUse")
            }
        } else {
            builder.header("Accept", "application/json")
        }

        if (bypassCache) {
            builder.header("Cache-Control", "no-cache")
            builder.header("Pragma", "no-cache")
        }

        var shouldRetryAfterRefresh = false

        val result = try {
            httpClient.newCall(builder.build()).execute().use { response ->
                if (response.code == 401 && isGithubApi && overrideToken == null && allowAuthRetry) {
                    shouldRetryAfterRefresh = true
                    null
                } else if (!response.isSuccessful) {
                    Log.w(TAG, "HTTP ${response.code} for $url")
                    null
                } else {
                    response.body?.string()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "HTTP error for $url", e)
            null
        }

        if (shouldRetryAfterRefresh) {
            val refreshed = resolveToken(forceRefresh = true)
            if (refreshed.isNotBlank() && refreshed != tokenToUse) {
                return httpGetString(
                    url = url,
                    overrideToken = null,
                    bypassCache = bypassCache,
                    allowAuthRetry = false
                )
            }
        }

        return result
    }

    private fun httpGetJson(
        url: String,
        overrideToken: String? = null,
        bypassCache: Boolean = false
    ): JSONObject? {
        val body = httpGetString(url, overrideToken, bypassCache) ?: return null
        return try {
            JSONObject(body)
        } catch (_: Exception) {
            null
        }
    }

    private fun httpGetArray(
        url: String,
        bypassCache: Boolean = false
    ): JSONArray? {
        val body = httpGetString(url, bypassCache = bypassCache) ?: return null
        return try {
            JSONArray(body)
        } catch (_: Exception) {
            null
        }
    }

    fun getDayInitial(dateString: String): String {
        return try {
            val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            val date = sdf.parse(dateString) ?: return "-"
            val cal = Calendar.getInstance().apply { time = date }
            when (cal.get(Calendar.DAY_OF_WEEK)) {
                Calendar.MONDAY -> "M"
                Calendar.TUESDAY -> "T"
                Calendar.WEDNESDAY -> "W"
                Calendar.THURSDAY -> "T"
                Calendar.FRIDAY -> "F"
                Calendar.SATURDAY -> "S"
                Calendar.SUNDAY -> "S"
                else -> "-"
            }
        } catch (_: Exception) {
            "-"
        }
    }

    fun clearLocalSession(context: Context) {
        ensureContext(context)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_GITHUB_HANDLE)
            .apply()
        clearCache()
        clearGithubToken(context)
    }
}