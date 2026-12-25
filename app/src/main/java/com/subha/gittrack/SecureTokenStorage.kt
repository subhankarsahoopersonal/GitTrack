package com.subha.gittrack

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class GithubAuthSession(
    val accessToken: String,
    val refreshToken: String = "",
    val expiresAtMs: Long = 0L,
    val login: String = "",
    val isOAuth: Boolean = false
) {
    fun needsRefresh(bufferMs: Long = 5 * 60 * 1000L): Boolean {
        if (!isOAuth || refreshToken.isBlank() || expiresAtMs <= 0L) return false
        return System.currentTimeMillis() >= (expiresAtMs - bufferMs)
    }
}

object SecureTokenStorage {

    private const val TAG = "SECURE_STORAGE"
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "gittrack_pat_aes256_gcm"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128

    private const val VAULT_PREFS = "gittrack_secure_vault"
    private const val KEY_GITHUB_SESSION_ENC = "github_session_enc"
    private const val KEY_GITHUB_PAT_ENC = "github_pat_enc" // legacy fallback

    private fun vaultPrefs(context: Context): SharedPreferences {
        return context.applicationContext.getSharedPreferences(VAULT_PREFS, Context.MODE_PRIVATE)
    }

    @Synchronized
    private fun getOrCreateSecretKey(forceRecreate: Boolean = false): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }

        if (forceRecreate && keyStore.containsAlias(KEY_ALIAS)) {
            runCatching { keyStore.deleteEntry(KEY_ALIAS) }
        }

        if (!forceRecreate && keyStore.containsAlias(KEY_ALIAS)) {
            val existing = runCatching {
                (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey
            }.getOrNull()
            if (existing != null) return existing
            runCatching { keyStore.deleteEntry(KEY_ALIAS) }
        }

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()

        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    private fun encrypt(plainText: String, forceRecreateKey: Boolean = false): String {
        val secretKey = getOrCreateSecretKey(forceRecreateKey)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val ivB64 = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
        val dataB64 = Base64.encodeToString(
            cipher.doFinal(plainText.toByteArray(Charsets.UTF_8)),
            Base64.NO_WRAP
        )
        return "$ivB64:$dataB64"
    }

    private fun decrypt(encoded: String): String? {
        val parts = encoded.split(":")
        if (parts.size != 2) return null
        val iv = Base64.decode(parts[0], Base64.NO_WRAP)
        val cipherBytes = Base64.decode(parts[1], Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(false), GCMParameterSpec(GCM_TAG_BITS, iv))
        return String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
    }

    @Synchronized
    fun saveSession(context: Context, session: GithubAuthSession): Boolean {
        val json = JSONObject().apply {
            put("accessToken", session.accessToken.trim())
            put("refreshToken", session.refreshToken.trim())
            put("expiresAtMs", session.expiresAtMs)
            put("login", session.login.trim())
            put("isOAuth", session.isOAuth)
        }.toString()

        return try {
            val payload = encrypt(json, forceRecreateKey = false)
            vaultPrefs(context).edit()
                .putString(KEY_GITHUB_SESSION_ENC, payload)
                .remove(KEY_GITHUB_PAT_ENC)
                .commit()
        } catch (firstErr: Exception) {
            Log.w(TAG, "Encrypt failed, regenerating Keystore key", firstErr)
            try {
                val payload = encrypt(json, forceRecreateKey = true)
                vaultPrefs(context).edit()
                    .putString(KEY_GITHUB_SESSION_ENC, payload)
                    .remove(KEY_GITHUB_PAT_ENC)
                    .commit()
            } catch (retryErr: Exception) {
                Log.e(TAG, "Failed to persist encrypted GitHub session", retryErr)
                false
            }
        }
    }

    @Synchronized
    fun getSession(context: Context): GithubAuthSession? {
        val prefs = vaultPrefs(context)
        val encodedSession = prefs.getString(KEY_GITHUB_SESSION_ENC, null)
        if (encodedSession != null) {
            return try {
                val json = JSONObject(decrypt(encodedSession) ?: return null)
                val access = json.optString("accessToken", "").trim()
                if (access.isEmpty()) return null
                GithubAuthSession(
                    accessToken = access,
                    refreshToken = json.optString("refreshToken", ""),
                    expiresAtMs = json.optLong("expiresAtMs", 0L),
                    login = json.optString("login", ""),
                    isOAuth = json.optBoolean("isOAuth", false)
                )
            } catch (e: Exception) {
                Log.e(TAG, "Corrupted session entry; resetting vault", e)
                prefs.edit().remove(KEY_GITHUB_SESSION_ENC).commit()
                null
            }
        }

        // Seamless migration for users who already saved a PAT in v1.0.1
        val legacyPatEnc = prefs.getString(KEY_GITHUB_PAT_ENC, null) ?: return null
        return try {
            val pat = decrypt(legacyPatEnc).orEmpty().trim()
            if (pat.isEmpty()) null else GithubAuthSession(accessToken = pat, isOAuth = false)
        } catch (e: Exception) {
            prefs.edit().remove(KEY_GITHUB_PAT_ENC).commit()
            null
        }
    }

    // Backward-compatible helpers so existing callers compile unchanged
    fun saveGithubPat(context: Context, token: String): Boolean {
        val cleaned = token.trim()
        if (cleaned.isEmpty()) {
            clearGithubPat(context)
            return true
        }
        return saveSession(context, GithubAuthSession(accessToken = cleaned, isOAuth = false))
    }

    fun getGithubPat(context: Context): String = getSession(context)?.accessToken.orEmpty()

    @Synchronized
    fun clearGithubPat(context: Context) {
        vaultPrefs(context).edit()
            .remove(KEY_GITHUB_SESSION_ENC)
            .remove(KEY_GITHUB_PAT_ENC)
            .commit()
    }
}