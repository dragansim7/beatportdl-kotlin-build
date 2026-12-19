package com.example.data.network

import com.example.BuildConfig
import com.example.data.model.ApiErrorResponse
import com.example.data.model.AudioQuality
import com.example.data.model.BeatportException
import com.example.data.model.LoginRequest
import com.example.data.model.TokenResponse
import com.example.data.model.TrackDownloadResponse
import com.example.data.model.TrackResponse
import com.example.data.storage.SecureCredentialStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.logging.HttpLoggingInterceptor
import java.io.IOException
import java.io.OutputStream
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

data class DownloadStreamInfo(
    val track: TrackResponse,
    val contentLengthBytes: Long,
    val actualQualityLabel: String,
    val fileName: String,
)

/**
 * Beatport v4 API client mirroring the Go tool OAuth2 authorization code chain:
 * 1. POST /auth/login/ JSON {username, password} -> sessionid cookie
 * 2. GET /auth/o/authorize/?client_id=...&response_type=code -> extract code from Location
 * 3. POST /auth/o/token/ form-encoded -> access_token + refresh_token
 */
class BeatportApiClient(
    private val credentialStore: SecureCredentialStore,
    private val cookieJar: PersistentSessionCookieJar = PersistentSessionCookieJar(credentialStore),
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val authLock = Any()

    private val loggingInterceptor = HttpLoggingInterceptor().apply {
        level = if (BuildConfig.DEBUG) HttpLoggingInterceptor.Level.BASIC else HttpLoggingInterceptor.Level.NONE
        redactHeader("Authorization")
        redactHeader("Cookie")
        redactHeader("Set-Cookie")
    }

    /**
     * Unauthenticated client used for /auth/ endpoints with redirects disabled so Location headers are inspected directly.
     */
    private val authHttpClient: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(cookieJar)
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .addInterceptor(loggingInterceptor)
        .build()

    /**
     * Single token-refresh and 401 retry interceptor for authenticated /catalog/ calls.
     */
    private val tokenAuthInterceptor = Interceptor { chain ->
        val original = chain.request()
        val alreadyRetried = original.header(HEADER_RETRY_MARKER) != null

        val token = try {
            ensureValidAccessTokenLocked(forceRefresh = false)
        } catch (e: BeatportException) {
            throw IOException(e.message, e)
        }

        val authorizedRequest = original.newBuilder()
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .build()

        val response = chain.proceed(authorizedRequest)

        if (response.code == 401 && !alreadyRetried && credentialStore.hasCredentials()) {
            response.close()
            val refreshedToken = try {
                synchronized(authLock) {
                    credentialStore.invalidateTokens()
                    val user = credentialStore.getUsername()
                        ?: throw BeatportException.AuthenticationRequired()
                    val pass = credentialStore.getPassword()
                        ?: throw BeatportException.AuthenticationRequired()
                    performFullLoginSync(user, pass).accessToken
                }
            } catch (e: BeatportException) {
                throw IOException(e.message, e)
            }

            val retryRequest = original.newBuilder()
                .header("Authorization", "Bearer $refreshedToken")
                .header("Accept", "application/json")
                .header(HEADER_RETRY_MARKER, "1")
                .build()
            return@Interceptor chain.proceed(retryRequest)
        }

        response
    }

    private val apiHttpClient: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(cookieJar)
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .addInterceptor(tokenAuthInterceptor)
        .addInterceptor(loggingInterceptor)
        .build()

    /**
     * Separate clean HTTP client for streaming audio bytes from signed CDN URLs without leaking auth headers.
     */
    private val streamHttpClient: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    suspend fun loginAndSave(username: String, password: String): TokenResponse =
        withContext(Dispatchers.IO) {
            val cleanUser = username.trim()
            if (cleanUser.isEmpty() || password.isEmpty()) {
                throw BeatportException.InvalidCredentials("Enter both username and password.")
            }
            val token = synchronized(authLock) {
                cookieJar.clear()
                credentialStore.invalidateTokens()
                val result = performFullLoginSync(cleanUser, password)
                credentialStore.saveCredentials(cleanUser, password)
                result
            }
            token
        }

    suspend fun ensureSessionReady() = withContext(Dispatchers.IO) {
        ensureValidAccessTokenLocked(forceRefresh = false)
    }

    suspend fun fetchTrack(trackId: Long): TrackResponse = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("$BASE_URL/catalog/tracks/$trackId/")
            .get()
            .build()

        executeApiRequest(request) { body, _ ->
            runCatching { json.decodeFromString<TrackResponse>(body) }
                .getOrElse { throw BeatportException.Server("Could not parse track metadata from Beatport.") }
        }
    }

    suspend fun resolveDownloadUrl(trackId: Long, quality: AudioQuality): Pair<String, String> =
        withContext(Dispatchers.IO) {
            val url = "$BASE_URL/catalog/tracks/$trackId/download/?quality=${quality.apiValue}"
            val request = Request.Builder()
                .url(url)
                .get()
                .build()

            try {
                apiHttpClient.newCall(request).execute().use { response ->
                    when (response.code) {
                        301, 302, 303, 307, 308 -> {
                            val location = response.header("Location")
                                ?.takeIf { it.isNotBlank() }
                                ?: throw BeatportException.Server("Download redirect was missing a Location header.")
                            if (!BeatportUrlParser.isSafeHttpsUrl(location)) {
                                throw BeatportException.Server("Download URL returned by server was invalid.")
                            }
                            return@withContext location to quality.shortLabel
                        }
                        in 200..299 -> {
                            val body = response.body?.string().orEmpty()
                            val parsed = runCatching {
                                json.decodeFromString<TrackDownloadResponse>(body)
                            }.getOrNull()
                            val location = parsed?.location
                                ?.takeIf { it.isNotBlank() }
                                ?: throw BeatportException.Server("Beatport did not return a download URL for this track.")
                            if (!BeatportUrlParser.isSafeHttpsUrl(location)) {
                                throw BeatportException.Server("Download URL returned by server was invalid.")
                            }
                            val streamLabel = parsed.streamQuality?.takeIf { it.isNotBlank() }?.uppercase()
                                ?: quality.shortLabel
                            return@withContext location to streamLabel
                        }
                        401 -> throw BeatportException.AuthenticationRequired()
                        403 -> throw BeatportException.SubscriptionRequired(
                            parseErrorMessage(response.body?.string())
                                ?: "Active Beatport streaming plan required to download this track."
                        )
                        404 -> throw BeatportException.NotFound()
                        429 -> throw BeatportException.RateLimited()
                        else -> throw BeatportException.Server(
                            parseErrorMessage(response.body?.string())
                                ?: "Download request failed (HTTP ${response.code})."
                        )
                    }
                }
            } catch (e: BeatportException) {
                throw e
            } catch (e: IOException) {
                val root = e.cause as? BeatportException
                if (root != null) throw root
                throw mapIoException(e)
            }
        }

    suspend fun streamToOutput(
        downloadUrl: String,
        outputStream: OutputStream,
        onProgress: (bytesRead: Long, totalBytes: Long) -> Unit,
        checkCancelled: () -> Unit,
    ): Long = withContext(Dispatchers.IO) {
        if (!BeatportUrlParser.isSafeHttpsUrl(downloadUrl)) {
            throw BeatportException.Server("Refusing to download from an invalid URL.")
        }

        val request = Request.Builder()
            .url(downloadUrl)
            .get()
            .build()

        try {
            streamHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw when (response.code) {
                        403 -> BeatportException.SubscriptionRequired("Stream link expired or access was denied.")
                        404 -> BeatportException.NotFound("Audio file was not found on the media server.")
                        429 -> BeatportException.RateLimited()
                        else -> BeatportException.Server("Audio stream failed (HTTP ${response.code}).")
                    }
                }

                val body = response.body
                    ?: throw BeatportException.Server("Empty audio stream returned by server.")
                val totalBytes = body.contentLength()
                val buffer = ByteArray(STREAM_BUFFER_SIZE)
                var totalRead = 0L

                body.byteStream().use { input ->
                    while (true) {
                        checkCancelled()
                        val read = input.read(buffer)
                        if (read == -1) break
                        outputStream.write(buffer, 0, read)
                        totalRead += read
                        onProgress(totalRead, totalBytes)
                    }
                }
                outputStream.flush()
                if (totalRead == 0L) {
                    throw BeatportException.Server("Downloaded audio stream was empty.")
                }
                totalRead
            }
        } catch (e: BeatportException) {
            throw e
        } catch (e: IOException) {
            throw mapIoException(e)
        }
    }

    fun clearSession() {
        synchronized(authLock) {
            cookieJar.clear()
            credentialStore.clearAll()
        }
    }

    fun invalidateTokenCache() {
        synchronized(authLock) {
            credentialStore.invalidateTokens()
        }
    }

    private fun ensureValidAccessTokenLocked(forceRefresh: Boolean): String {
        synchronized(authLock) {
            val current = credentialStore.getAccessToken()
            if (!forceRefresh && current != null && !credentialStore.isTokenExpiringSoon()) {
                return current
            }

            val refreshToken = credentialStore.getRefreshToken()
            if (!refreshToken.isNullOrBlank()) {
                val refreshed = runCatching { performRefreshTokenSync(refreshToken) }.getOrNull()
                if (refreshed != null) {
                    return refreshed.accessToken
                }
            }

            val username = credentialStore.getUsername()
                ?: throw BeatportException.AuthenticationRequired()
            val password = credentialStore.getPassword()
                ?: throw BeatportException.AuthenticationRequired()
            return performFullLoginSync(username, password).accessToken
        }
    }

    private fun performFullLoginSync(username: String, password: String): TokenResponse {
        // Step 1: POST /auth/login/ JSON {username, password} -> capture sessionid cookie
        val loginPayload = json.encodeToString(LoginRequest(username = username, password = password))
        val loginRequest = Request.Builder()
            .url("$BASE_URL/auth/login/")
            .post(loginPayload.toRequestBody(jsonMediaType))
            .header("Accept", "application/json")
            .build()

        try {
            authHttpClient.newCall(loginRequest).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val serverMsg = parseErrorMessage(body)
                    when (response.code) {
                        400, 401, 403 -> throw BeatportException.InvalidCredentials(
                            serverMsg ?: "Invalid Beatport username or password."
                        )
                        429 -> throw BeatportException.RateLimited()
                        else -> throw BeatportException.Server(
                            serverMsg ?: "Login failed (HTTP ${response.code})."
                        )
                    }
                }
                if (!cookieJar.hasSessionCookie()) {
                    throw BeatportException.InvalidCredentials(
                        "Login succeeded but Beatport did not return a session cookie."
                    )
                }
            }
        } catch (e: BeatportException) {
            throw e
        } catch (e: IOException) {
            throw mapIoException(e)
        }

        // Step 2: GET /auth/o/authorize/?client_id=...&response_type=code -> extract code from Location
        val authorizeUrl = "$BASE_URL/auth/o/authorize/?client_id=$CLIENT_ID&response_type=code"
        val authorizeRequest = Request.Builder()
            .url(authorizeUrl)
            .get()
            .build()

        val authCode = try {
            authHttpClient.newCall(authorizeRequest).execute().use { response ->
                val location = response.header("Location")
                if (location.isNullOrBlank()) {
                    val detail = parseErrorMessage(response.body?.string())
                    throw BeatportException.Server(
                        detail ?: "Authorization step did not return a redirect code (HTTP ${response.code})."
                    )
                }
                extractAuthCode(location)
                    ?: throw BeatportException.Server("Could not read authorization code from redirect URL.")
            }
        } catch (e: BeatportException) {
            throw e
        } catch (e: IOException) {
            throw mapIoException(e)
        }

        // Step 3: POST /auth/o/token/ form-encoded (client_id + code + grant_type)
        val tokenBody = FormBody.Builder()
            .add("client_id", CLIENT_ID)
            .add("code", authCode)
            .add("grant_type", "authorization_code")
            .build()

        val tokenRequest = Request.Builder()
            .url("$BASE_URL/auth/o/token/")
            .post(tokenBody)
            .header("Accept", "application/json")
            .build()

        return executeTokenRequest(tokenRequest)
    }

    private fun performRefreshTokenSync(refreshToken: String): TokenResponse {
        val formBody = FormBody.Builder()
            .add("client_id", CLIENT_ID)
            .add("refresh_token", refreshToken)
            .add("grant_type", "refresh_token")
            .build()

        val request = Request.Builder()
            .url("$BASE_URL/auth/o/token/")
            .post(formBody)
            .header("Accept", "application/json")
            .build()

        return executeTokenRequest(request)
    }

    private fun executeTokenRequest(request: Request): TokenResponse {
        return try {
            authHttpClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val msg = parseErrorMessage(body)
                    when (response.code) {
                        400, 401, 403 -> throw BeatportException.AuthenticationRequired(
                            msg ?: "Token exchange rejected by Beatport (HTTP ${response.code})."
                        )
                        429 -> throw BeatportException.RateLimited()
                        else -> throw BeatportException.Server(
                            msg ?: "Token exchange failed (HTTP ${response.code})."
                        )
                    }
                }
                val parsed = runCatching { json.decodeFromString<TokenResponse>(body) }
                    .getOrElse { throw BeatportException.Server("Invalid token response from Beatport.") }
                val expiryMs = System.currentTimeMillis() + (parsed.expiresIn.coerceAtLeast(60L) * 1000L)
                credentialStore.saveTokens(
                    accessToken = parsed.accessToken,
                    refreshToken = parsed.refreshToken,
                    expiryMillis = expiryMs,
                )
                parsed
            }
        } catch (e: BeatportException) {
            throw e
        } catch (e: IOException) {
            throw mapIoException(e)
        }
    }

    private fun <T> executeApiRequest(
        request: Request,
        parser: (body: String, response: Response) -> T,
    ): T {
        return try {
            apiHttpClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val message = parseErrorMessage(body)
                    throw when (response.code) {
                        401 -> BeatportException.AuthenticationRequired()
                        403 -> BeatportException.SubscriptionRequired(
                            message ?: "Access denied. Verify your Beatport streaming plan is active."
                        )
                        404 -> BeatportException.NotFound()
                        429 -> BeatportException.RateLimited()
                        else -> BeatportException.Server(
                            message ?: "Beatport API error (HTTP ${response.code})."
                        )
                    }
                }
                parser(body, response)
            }
        } catch (e: BeatportException) {
            throw e
        } catch (e: IOException) {
            val root = e.cause as? BeatportException
            if (root != null) throw root
            throw mapIoException(e)
        }
    }

    private fun extractAuthCode(locationHeader: String): String? {
        val absoluteUrl = if (locationHeader.startsWith("http://", ignoreCase = true) ||
            locationHeader.startsWith("https://", ignoreCase = true)
        ) {
            locationHeader
        } else {
            val prefix = if (locationHeader.startsWith("/")) "https://api.beatport.com" else "https://api.beatport.com/"
            prefix + locationHeader
        }
        return absoluteUrl.toHttpUrlOrNull()?.queryParameter("code")?.takeIf { it.isNotBlank() }
    }

    private fun parseErrorMessage(body: String?): String? {
        if (body.isNullOrBlank()) return null
        val parsed = runCatching { json.decodeFromString<ApiErrorResponse>(body) }.getOrNull() ?: return null
        return parsed.detail
            ?: parsed.message
            ?: parsed.errorDescription
            ?: parsed.error
    }

    private fun mapIoException(error: IOException): BeatportException {
        return when (error) {
            is SocketTimeoutException -> BeatportException.Network("Request timed out. Check your connection and retry.", error)
            is UnknownHostException -> BeatportException.Network("Unable to reach Beatport servers. Check your internet connection.", error)
            else -> BeatportException.Network(error.message ?: "Network error while contacting Beatport.", error)
        }
    }

    companion object {
        const val BASE_URL = "https://api.beatport.com/v4"
        const val CLIENT_ID = "ryZ8LuyQVPqbK2mBX2Hwt4qSMtnWuTYSqBPO92yQ"
        private const val HEADER_RETRY_MARKER = "X-BeatportDL-Retry"
        private const val STREAM_BUFFER_SIZE = 16 * 1024
    }
}
