package com.example.data.storage

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.io.IOException
import java.security.GeneralSecurityException

/**
 * Keystore-backed encrypted storage for Beatport credentials, OAuth tokens, and session cookie.
 */
class SecureCredentialStore(context: Context) {

    private val appContext = context.applicationContext
    private val prefs: SharedPreferences = createEncryptedPrefs()

    private fun createEncryptedPrefs(): SharedPreferences {
        return try {
            buildEncryptedPrefs()
        } catch (_: GeneralSecurityException) {
            appContext.deleteSharedPreferences(PREFS_NAME)
            buildEncryptedPrefs()
        } catch (_: IOException) {
            appContext.deleteSharedPreferences(PREFS_NAME)
            buildEncryptedPrefs()
        }
    }

    private fun buildEncryptedPrefs(): SharedPreferences {
        val masterKey = MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            appContext,
            PREFS_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    @Synchronized
    fun saveCredentials(username: String, password: String) {
        prefs.edit()
            .putString(KEY_USERNAME, username.trim())
            .putString(KEY_PASSWORD, password)
            .apply()
    }

    @Synchronized
    fun getUsername(): String? = prefs.getString(KEY_USERNAME, null)?.takeIf { it.isNotBlank() }

    @Synchronized
    fun getPassword(): String? = prefs.getString(KEY_PASSWORD, null)?.takeIf { it.isNotEmpty() }

    @Synchronized
    fun hasCredentials(): Boolean = getUsername() != null && getPassword() != null

    @Synchronized
    fun saveTokens(accessToken: String, refreshToken: String?, expiryMillis: Long) {
        prefs.edit()
            .putString(KEY_ACCESS_TOKEN, accessToken)
            .apply {
                if (!refreshToken.isNullOrBlank()) {
                    putString(KEY_REFRESH_TOKEN, refreshToken)
                }
            }
            .putLong(KEY_TOKEN_EXPIRY_MS, expiryMillis)
            .apply()
    }

    @Synchronized
    fun getAccessToken(): String? = prefs.getString(KEY_ACCESS_TOKEN, null)?.takeIf { it.isNotBlank() }

    @Synchronized
    fun getRefreshToken(): String? = prefs.getString(KEY_REFRESH_TOKEN, null)?.takeIf { it.isNotBlank() }

    @Synchronized
    fun getTokenExpiryMillis(): Long = prefs.getLong(KEY_TOKEN_EXPIRY_MS, 0L)

    @Synchronized
    fun isTokenExpiringSoon(bufferMillis: Long = DEFAULT_EXPIRY_BUFFER_MS): Boolean {
        val token = getAccessToken() ?: return true
        if (token.isBlank()) return true
        val expiry = getTokenExpiryMillis()
        return expiry <= 0L || System.currentTimeMillis() + bufferMillis >= expiry
    }

    @Synchronized
    fun invalidateTokens() {
        prefs.edit()
            .remove(KEY_ACCESS_TOKEN)
            .remove(KEY_REFRESH_TOKEN)
            .remove(KEY_TOKEN_EXPIRY_MS)
            .apply()
    }

    @Synchronized
    fun saveSessionCookie(cookieHeader: String?) {
        prefs.edit().apply {
            if (cookieHeader.isNullOrBlank()) {
                remove(KEY_SESSION_COOKIE)
            } else {
                putString(KEY_SESSION_COOKIE, cookieHeader)
            }
        }.apply()
    }

    @Synchronized
    fun getSessionCookie(): String? = prefs.getString(KEY_SESSION_COOKIE, null)?.takeIf { it.isNotBlank() }

    @Synchronized
    fun clearAll() {
        prefs.edit().clear().apply()
    }

    companion object {
        const val PREFS_NAME = "beatport_secure_prefs"
        private const val KEY_USERNAME = "username"
        private const val KEY_PASSWORD = "password"
        private const val KEY_ACCESS_TOKEN = "access_token"
        private const val KEY_REFRESH_TOKEN = "refresh_token"
        private const val KEY_TOKEN_EXPIRY_MS = "token_expiry_ms"
        private const val KEY_SESSION_COOKIE = "session_cookie"
        const val DEFAULT_EXPIRY_BUFFER_MS = 90_000L
    }
}
