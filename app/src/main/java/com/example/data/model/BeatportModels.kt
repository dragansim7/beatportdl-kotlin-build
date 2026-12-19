package com.example.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

enum class AudioQuality(
    val apiValue: String,
    val label: String,
    val shortLabel: String,
    val extension: String,
    val mimeType: String,
    val detail: String,
) {
    LOSSLESS(
        apiValue = "lossless",
        label = "Lossless",
        shortLabel = "FLAC",
        extension = "flac",
        mimeType = "audio/flac",
        detail = "Uncompressed CD quality",
    ),
    HIGH(
        apiValue = "high",
        label = "High",
        shortLabel = "256 AAC",
        extension = "m4a",
        mimeType = "audio/mp4",
        detail = "256 kbps AAC stream",
    ),
    MEDIUM(
        apiValue = "medium",
        label = "Medium",
        shortLabel = "128 AAC",
        extension = "m4a",
        mimeType = "audio/mp4",
        detail = "128 kbps AAC stream",
    );

    companion object {
        fun fromApiValue(value: String?): AudioQuality =
            entries.firstOrNull { it.apiValue.equals(value, ignoreCase = true) } ?: LOSSLESS
    }
}

@Serializable
data class LoginRequest(
    val username: String,
    val password: String,
)

@Serializable
data class TokenResponse(
    @SerialName("access_token") val accessToken: String,
    @SerialName("refresh_token") val refreshToken: String? = null,
    @SerialName("expires_in") val expiresIn: Long = 3600L,
    @SerialName("token_type") val tokenType: String? = null,
    val scope: String? = null,
)

@Serializable
data class ApiErrorResponse(
    val message: String? = null,
    val detail: String? = null,
    val error: String? = null,
    @SerialName("error_description") val errorDescription: String? = null,
)

@Serializable
data class TrackArtist(
    val id: Long = 0L,
    val name: String = "",
    val slug: String? = null,
)

@Serializable
data class TrackResponse(
    val id: Long,
    val name: String = "",
    @SerialName("mix_name") val mixName: String? = null,
    val artists: List<TrackArtist> = emptyList(),
    @SerialName("length_ms") val lengthMs: Long? = null,
    val bpm: Int? = null,
) {
    val artistsDisplay: String
        get() = artists
            .map { it.name.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(", ")
            .ifBlank { "Unknown Artist" }
}

@Serializable
data class TrackDownloadResponse(
    val location: String? = null,
    @SerialName("stream_quality") val streamQuality: String? = null,
)

@Serializable
data class DownloadRecord(
    val id: String,
    val trackId: Long,
    val title: String,
    val artists: String,
    val mix: String? = null,
    val qualityApiValue: String,
    val qualityBadge: String,
    val fileName: String,
    val fileSizeBytes: Long,
    val savedLocation: String,
    val timestampMillis: Long,
)

data class AppSettings(
    val defaultQuality: AudioQuality = AudioQuality.LOSSLESS,
    val downloadSubfolder: String = DEFAULT_DOWNLOAD_SUBFOLDER,
    val showNotifications: Boolean = true,
) {
    companion object {
        const val DEFAULT_DOWNLOAD_SUBFOLDER = "BeatportDL"
    }
}

sealed class BeatportException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class InvalidCredentials(message: String = "Invalid username or password.") : BeatportException(message)
    class AuthenticationRequired(message: String = "Your session expired. Please sign in again.") : BeatportException(message)
    class SubscriptionRequired(
        message: String = "Active Beatport streaming plan required to download this track."
    ) : BeatportException(message)
    class NotFound(message: String = "Track not found on Beatport.") : BeatportException(message)
    class RateLimited(message: String = "Too many requests. Please wait a moment and try again.") : BeatportException(message)
    class Network(message: String, cause: Throwable? = null) : BeatportException(message, cause)
    class InvalidUrl(message: String) : BeatportException(message)
    class Storage(message: String, cause: Throwable? = null) : BeatportException(message, cause)
    class Server(message: String) : BeatportException(message)
}
