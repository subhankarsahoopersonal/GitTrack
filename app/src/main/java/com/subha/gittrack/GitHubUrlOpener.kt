package com.subha.gittrack

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.widget.Toast
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsIntent

object GitHubUrlOpener {

    fun openUrl(context: Context, url: String) {
        val cleanedUrl = url.trim()
        if (cleanedUrl.isEmpty()) return

        val uri = Uri.parse(cleanedUrl)
        val darkBg = Color.parseColor("#0B0D12")

        val colorParams = CustomTabColorSchemeParams.Builder()
            .setToolbarColor(darkBg)
            .setNavigationBarColor(darkBg)
            .setSecondaryToolbarColor(Color.parseColor("#12161D"))
            .build()

        val customTabsIntent = CustomTabsIntent.Builder()
            .setDefaultColorSchemeParams(colorParams)
            .setColorScheme(CustomTabsIntent.COLOR_SCHEME_DARK)
            .setShowTitle(true)
            .setShareState(CustomTabsIntent.SHARE_STATE_ON)
            .build()

        try {
            customTabsIntent.launchUrl(context, uri)
        } catch (_: ActivityNotFoundException) {
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, uri))
            } catch (_: Exception) {
                Toast.makeText(context, "No browser found to open link", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun openProfile(context: Context, username: String) {
        val handle = username.trim().removePrefix("@")
        if (handle.isNotEmpty()) {
            openUrl(context, "https://github.com/$handle")
        }
    }
}