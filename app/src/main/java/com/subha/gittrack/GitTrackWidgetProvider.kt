package com.subha.gittrack

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.util.Log
import android.widget.RemoteViews
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

class GitTrackWidgetProvider : AppWidgetProvider() {

    companion object {
        private const val TAG = "GITTRACK_WIDGET"
        const val ACTION_WIDGET_REFRESH = "com.subha.gittrack.ACTION_WIDGET_REFRESH"
        private const val PERIODIC_WORK_NAME = "gittrack_widget_periodic_sync"

        /**
         * Call after any in-app refresh (Home, Streaks, Settings) to push fresh cached stats
         * straight to all placed Home Screen Widgets without extra API calls.
         */
        fun refreshAllFromCache(context: Context) {
            val appCtx = context.applicationContext
            val manager = AppWidgetManager.getInstance(appCtx)
            val ids = manager.getAppWidgetIds(ComponentName(appCtx, GitTrackWidgetProvider::class.java))
            if (ids.isEmpty()) return

            for (widgetId in ids) {
                renderWidget(appCtx, manager, widgetId, isSyncing = false)
            }
        }

        fun schedulePeriodicSync(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = PeriodicWorkRequestBuilder<GitTrackWidgetSyncWorker>(
                30, TimeUnit.MINUTES
            )
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }

        fun cancelPeriodicSync(context: Context) {
            WorkManager.getInstance(context.applicationContext)
                .cancelUniqueWork(PERIODIC_WORK_NAME)
        }

        internal fun renderWidget(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetId: Int,
            isSyncing: Boolean
        ) {
            val appCtx = context.applicationContext
            val views = RemoteViews(appCtx.packageName, R.layout.widget_streak_heatmap)

            // 1. Tap anywhere on widget -> launch MainActivity directly into Streaks tab
            val openIntent = Intent(appCtx, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra("target_tab", "streaks")
            }
            val openPendingIntent = PendingIntent.getActivity(
                appCtx,
                1001,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widgetRoot, openPendingIntent)

            // 2. Tap refresh icon -> force live GitHub refresh in background
            val refreshIntent = Intent(appCtx, GitTrackWidgetProvider::class.java).apply {
                action = ACTION_WIDGET_REFRESH
            }
            val refreshPendingIntent = PendingIntent.getBroadcast(
                appCtx,
                1002,
                refreshIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.btnWidgetRefresh, refreshPendingIntent)

            // 3. Bind cached stats + render 16-week Canvas heatmap
            val handle = GitTrackRepository.getCachedHandle(appCtx)
            val stats = if (handle.isNotBlank()) GitTrackRepository.getCachedUserStats(handle) else null
            val cachedTs = if (handle.isNotBlank()) GitTrackRepository.getCachedStatsTimestamp(handle) else null

            if (handle.isBlank()) {
                views.setTextViewText(R.id.tvWidgetStreak, "🔥 0d")
                views.setTextViewText(R.id.tvWidgetStatusPill, "Link GitHub")
                views.setTextColor(R.id.tvWidgetStatusPill, Color.parseColor("#FBBF24"))
                views.setInt(R.id.tvWidgetStatusPill, "setBackgroundResource", R.drawable.bg_widget_pill_amber)
                views.setTextViewText(R.id.tvWidgetHandle, "Open Profile to connect")
                views.setTextViewText(R.id.tvWidgetSyncTime, "Tap to setup")
                views.setImageViewBitmap(
                    R.id.ivWidgetHeatmap,
                    GitTrackWidgetRenderer.renderHeatmapBitmap(emptyList())
                )
            } else if (stats == null) {
                views.setTextViewText(R.id.tvWidgetStreak, "🔥 --d")
                views.setTextViewText(
                    R.id.tvWidgetStatusPill,
                    if (isSyncing) "Syncing..." else "⚠ Tap refresh"
                )
                views.setTextColor(R.id.tvWidgetStatusPill, Color.parseColor("#FBBF24"))
                views.setInt(R.id.tvWidgetStatusPill, "setBackgroundResource", R.drawable.bg_widget_pill_amber)
                views.setTextViewText(R.id.tvWidgetHandle, "@$handle • 16w")
                views.setTextViewText(R.id.tvWidgetSyncTime, if (isSyncing) "Syncing..." else "No cache")
                views.setImageViewBitmap(
                    R.id.ivWidgetHeatmap,
                    GitTrackWidgetRenderer.renderHeatmapBitmap(emptyList())
                )
            } else {
                val todayCommits = GitTrackWidgetRenderer.getTodayCommitCount(stats.contributions)
                views.setTextViewText(R.id.tvWidgetStreak, "🔥 ${stats.currentStreak}d")

                if (todayCommits > 0) {
                    val label = if (todayCommits == 1) "✓ 1 commit today" else "✓ $todayCommits today"
                    views.setTextViewText(R.id.tvWidgetStatusPill, label)
                    views.setTextColor(R.id.tvWidgetStatusPill, Color.parseColor("#39FF88"))
                    views.setInt(
                        R.id.tvWidgetStatusPill,
                        "setBackgroundResource",
                        R.drawable.bg_widget_pill_green
                    )
                } else {
                    views.setTextViewText(R.id.tvWidgetStatusPill, "⚠ 0 commits today")
                    views.setTextColor(R.id.tvWidgetStatusPill, Color.parseColor("#FBBF24"))
                    views.setInt(
                        R.id.tvWidgetStatusPill,
                        "setBackgroundResource",
                        R.drawable.bg_widget_pill_amber
                    )
                }

                views.setTextViewText(
                    R.id.tvWidgetHandle,
                    "@${stats.username} • ${stats.commits16Weeks} in 16w"
                )

                val syncLabel = when {
                    isSyncing -> "Syncing..."
                    cachedTs != null -> "Synced ${GitTrackRepository.formatSyncAge(cachedTs)}"
                    else -> "16w heatmap"
                }
                views.setTextViewText(R.id.tvWidgetSyncTime, syncLabel)
                views.setImageViewBitmap(
                    R.id.ivWidgetHeatmap,
                    GitTrackWidgetRenderer.renderHeatmapBitmap(stats.contributions)
                )
            }

            appWidgetManager.updateAppWidget(appWidgetId, views)
        }
    }

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        schedulePeriodicSync(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        cancelPeriodicSync(context)
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        schedulePeriodicSync(context)
        for (appWidgetId in appWidgetIds) {
            renderWidget(context, appWidgetManager, appWidgetId, isSyncing = false)
        }
        // Trigger a silent refresh if cache is missing or stale
        val handle = GitTrackRepository.getCachedHandle(context)
        if (handle.isNotBlank() && !GitTrackRepository.isUserStatsFresh(handle)) {
            triggerBackgroundRefresh(context, forceRefresh = false)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_WIDGET_REFRESH) {
            triggerBackgroundRefresh(context, forceRefresh = true)
        }
    }

    private fun triggerBackgroundRefresh(context: Context, forceRefresh: Boolean) {
        val appCtx = context.applicationContext
        val manager = AppWidgetManager.getInstance(appCtx)
        val ids = manager.getAppWidgetIds(ComponentName(appCtx, GitTrackWidgetProvider::class.java))
        if (ids.isEmpty()) return

        // Show immediate "Syncing..." state on the widget
        for (id in ids) {
            renderWidget(appCtx, manager, id, isSyncing = true)
        }

        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                GitTrackRepository.loadSavedToken(appCtx)
                val handle = GitTrackRepository.getConnectedGithubHandle(appCtx)
                    .ifBlank { GitTrackRepository.getCachedHandle(appCtx) }

                if (handle.isNotBlank()) {
                    GitTrackRepository.fetchUserStats(handle, forceRefresh = forceRefresh)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Widget refresh failed", e)
            } finally {
                refreshAllFromCache(appCtx)
                pendingResult.finish()
            }
        }
    }
}