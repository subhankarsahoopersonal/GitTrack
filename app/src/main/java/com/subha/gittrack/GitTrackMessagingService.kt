package com.subha.gittrack

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

class GitTrackMessagingService : FirebaseMessagingService() {

    companion object {
        const val CHANNEL_FRIEND_ALERTS = "gittrack_friend_alerts"
        const val CHANNEL_STREAK_GUARD = "gittrack_streak_guard"
        const val EXTRA_TARGET_TAB = "extra_target_tab"

        fun createNotificationChannels(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return

            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

            val friendChannel = NotificationChannel(
                CHANNEL_FRIEND_ALERTS,
                "Friend Commit & PR Alerts",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Live push notifications when tracked developers push commits or open PRs"
                enableLights(true)
                lightColor = Color.parseColor("#39FF88")
            }

            val streakChannel = NotificationChannel(
                CHANNEL_STREAK_GUARD,
                "Daily Streak Guard",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Evening reminders to protect your GitHub commit streak"
                enableLights(true)
                lightColor = Color.parseColor("#39FF88")
            }

            manager.createNotificationChannel(friendChannel)
            manager.createNotificationChannel(streakChannel)
        }
    }

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        Log.d("GITHUB_TRACKER", "FCM token refreshed: $token")
        GitTrackRepository.saveFcmTokenToFirestore(token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)

        val title = message.notification?.title ?: message.data["title"] ?: "GitTrack Update"
        val body = message.notification?.body ?: message.data["body"] ?: return
        val alertType = message.data["type"] ?: "friend_alert"
        val targetTab = message.data["target_tab"]
            ?: if (alertType == "streak_guard") "streaks" else "home"

        val channelId = if (alertType == "streak_guard") {
            CHANNEL_STREAK_GUARD
        } else {
            CHANNEL_FRIEND_ALERTS
        }

        showNotification(title, body, channelId, targetTab)
    }

    private fun showNotification(
        title: String,
        body: String,
        channelId: String,
        targetTab: String
    ) {
        createNotificationChannels(this)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_TARGET_TAB, targetTab)
        }

        val pendingIntent = PendingIntent.getActivity(
            this,
            targetTab.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val accentColor = if (channelId == CHANNEL_STREAK_GUARD) {
            Color.parseColor("#FDBA74")
        } else {
            Color.parseColor("#39FF88")
        }

        val notification = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.drawable.ic_github_logo)
            .setColor(accentColor)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        NotificationManagerCompat.from(this)
            .notify((System.currentTimeMillis() % Int.MAX_VALUE).toInt(), notification)
    }
}