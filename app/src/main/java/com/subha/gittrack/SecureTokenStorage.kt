package com.subha.gittrack

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

@Suppress("DEPRECATION")
object SecureTokenStorage {

    private const val FILE_NAME = "gittrack_secure_prefs"
    private const val KEY_GITHUB_PAT = "github_pat"

    private fun getEncryptedPrefs(context: Context): SharedPreferences? {
        return try {
            val masterKey = MasterKey.Builder(context.applicationContext)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()

            EncryptedSharedPreferences.create(
                context.applicationContext,
                FILE_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (e: Exception) {
            Log.e("SECURE_STORAGE", "Failed to open EncryptedSharedPreferences", e)
            null
        }
    }

    fun saveGithubPat(context: Context, token: String) {
        getEncryptedPrefs(context)?.edit()?.putString(KEY_GITHUB_PAT, token.trim())?.apply()
    }

    fun getGithubPat(context: Context): String {
        return getEncryptedPrefs(context)?.getString(KEY_GITHUB_PAT, "").orEmpty()
    }

    fun clearGithubPat(context: Context) {
        getEncryptedPrefs(context)?.edit()?.remove(KEY_GITHUB_PAT)?.apply()
    }
}