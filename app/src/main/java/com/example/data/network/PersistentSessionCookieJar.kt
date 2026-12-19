package com.example.data.network

import com.example.data.storage.SecureCredentialStore
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl

/**
 * Explicit OkHttp CookieJar storing cookies in memory and persisting sessionid in EncryptedSharedPreferences.
 */
class PersistentSessionCookieJar(
    private val credentialStore: SecureCredentialStore,
) : CookieJar {

    private val lock = Any()
    private val cookiesByHost = mutableMapOf<String, MutableList<Cookie>>()

    init {
        credentialStore.getSessionCookie()?.let { raw ->
            val bootstrapUrl = HttpUrl.Builder()
                .scheme("https")
                .host("api.beatport.com")
                .build()
            val parsed = Cookie.parse(bootstrapUrl, raw)
            if (parsed != null && parsed.expiresAt > System.currentTimeMillis()) {
                cookiesByHost.getOrPut(parsed.domain) { mutableListOf() }.add(parsed)
            }
        }
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        synchronized(lock) {
            val now = System.currentTimeMillis()
            for (cookie in cookies) {
                val bucket = cookiesByHost.getOrPut(cookie.domain) { mutableListOf() }
                bucket.removeAll { it.name == cookie.name && it.path == cookie.path }
                if (cookie.expiresAt > now) {
                    bucket.add(cookie)
                }
                if (cookie.name.equals(SESSION_COOKIE_NAME, ignoreCase = true) &&
                    cookie.domain.contains("beatport.com", ignoreCase = true)
                ) {
                    if (cookie.expiresAt > now && cookie.value.isNotBlank()) {
                        credentialStore.saveSessionCookie(cookie.toString())
                    } else {
                        credentialStore.saveSessionCookie(null)
                    }
                }
            }
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        synchronized(lock) {
            val now = System.currentTimeMillis()
            val matched = mutableListOf<Cookie>()
            val iterator = cookiesByHost.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                entry.value.removeAll { it.expiresAt <= now }
                if (entry.value.isEmpty()) {
                    iterator.remove()
                    continue
                }
                for (cookie in entry.value) {
                    if (cookie.matches(url)) {
                        matched.add(cookie)
                    }
                }
            }
            return matched
        }
    }

    fun hasSessionCookie(): Boolean {
        synchronized(lock) {
            val now = System.currentTimeMillis()
            return cookiesByHost.values.flatten().any {
                it.name.equals(SESSION_COOKIE_NAME, ignoreCase = true) &&
                    it.expiresAt > now &&
                    it.value.isNotBlank()
            } || !credentialStore.getSessionCookie().isNullOrBlank()
        }
    }

    fun clear() {
        synchronized(lock) {
            cookiesByHost.clear()
            credentialStore.saveSessionCookie(null)
        }
    }

    private companion object {
        const val SESSION_COOKIE_NAME = "sessionid"
    }
}
