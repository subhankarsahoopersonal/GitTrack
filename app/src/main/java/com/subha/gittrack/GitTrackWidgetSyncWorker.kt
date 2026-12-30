package com.subha.gittrack

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

class GitTrackWidgetSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
            GitTrackRepository.loadSavedToken(applicationContext)
            val handle = GitTrackRepository.getConnectedGithubHandle(applicationContext)
                .ifBlank { GitTrackRepository.getCachedHandle(applicationContext) }

            if (handle.isNotBlank()) {
                GitTrackRepository.fetchUserStats(handle, forceRefresh = true)
            }
            GitTrackWidgetProvider.refreshAllFromCache(applicationContext)
            Result.success()
        } catch (e: Exception) {
            Log.w("GITTRACK_WIDGET_WORK", "Periodic widget sync failed", e)
            GitTrackWidgetProvider.refreshAllFromCache(applicationContext)
            Result.retry()
        }
    }
}