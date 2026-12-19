package com.example.data.network

import java.net.URI
import java.util.Locale

data class ParsedTrackUrl(
    val trackId: Long,
    val source: String,
    val canonicalUrl: String,
)

sealed class UrlParseResult {
    data class Valid(val track: ParsedTrackUrl) : UrlParseResult()
    data class UnsupportedCollection(val kind: String) : UrlParseResult()
    data class Invalid(val message: String) : UrlParseResult()
}

object BeatportUrlParser {

    private val ALLOWED_HOSTS = setOf(
        "beatport.com",
        "www.beatport.com",
        "beatsource.com",
        "www.beatsource.com",
        "api.beatport.com",
    )

    private val TRACK_PATH_REGEX = Regex("""^(?:/[a-z]{2}(?:-[a-z]{2})?)?/track/(?:[^/]+/)?(\d+)/?$""", RegexOption.IGNORE_CASE)
    private val COLLECTION_PATH_REGEX = Regex("""^(?:/[a-z]{2}(?:-[a-z]{2})?)?/(releases?|playlists?|charts?|artists?|labels?)(?:/|$)""", RegexOption.IGNORE_CASE)
    private val NUMERIC_ID_REGEX = Regex("""^\d{4,15}$""")

    private val INVALID_FILENAME_CHARS = Regex("""[<>:"/\\|?*\u0000-\u001F\u007F]""")
    private val MULTIPLE_SPACES = Regex("""\s+""")
    private val MULTIPLE_DOTS = Regex("""\.{2,}""")
    private val UNSAFE_FOLDER_CHARS = Regex("""[^A-Za-z0-9 _-]""")

    fun parseTrackUrl(rawInput: String): UrlParseResult {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) {
            return UrlParseResult.Invalid("Paste a Beatport or Beatsource track URL.")
        }

        if (NUMERIC_ID_REGEX.matches(trimmed)) {
            val id = trimmed.toLongOrNull() ?: return UrlParseResult.Invalid("Track ID is out of range.")
            return UrlParseResult.Valid(
                ParsedTrackUrl(
                    trackId = id,
                    source = "Beatport",
                    canonicalUrl = "https://www.beatport.com/track/-/$id",
                )
            )
        }

        val normalized = if (trimmed.startsWith("beatport.com", ignoreCase = true) ||
            trimmed.startsWith("www.beatport.com", ignoreCase = true) ||
            trimmed.startsWith("beatsource.com", ignoreCase = true) ||
            trimmed.startsWith("www.beatsource.com", ignoreCase = true)
        ) {
            "https://$trimmed"
        } else {
            trimmed
        }

        val uri = runCatching { URI(normalized) }.getOrNull()
            ?: return UrlParseResult.Invalid("URL format is invalid.")

        val scheme = uri.scheme?.lowercase(Locale.US)
        if (scheme != "https" && scheme != "http") {
            return UrlParseResult.Invalid("Only HTTPS Beatport or Beatsource links are supported.")
        }

        val host = uri.host?.lowercase(Locale.US)
            ?: return UrlParseResult.Invalid("URL is missing a host name.")

        if (host !in ALLOWED_HOSTS) {
            return UrlParseResult.Invalid("Only beatport.com and beatsource.com URLs are supported.")
        }

        val path = uri.path.orEmpty()

        val trackMatch = TRACK_PATH_REGEX.matchEntire(path)
        if (trackMatch != null) {
            val id = trackMatch.groupValues[1].toLongOrNull()
                ?: return UrlParseResult.Invalid("Could not parse a valid numeric track ID.")
            val source = if (host.contains("beatsource")) "Beatsource" else "Beatport"
            return UrlParseResult.Valid(
                ParsedTrackUrl(
                    trackId = id,
                    source = source,
                    canonicalUrl = "https://www.${if (source == "Beatsource") "beatsource" else "beatport"}.com$path",
                )
            )
        }

        val collectionMatch = COLLECTION_PATH_REGEX.find(path)
        if (collectionMatch != null) {
            val kind = collectionMatch.groupValues[1].lowercase(Locale.US)
            return UrlParseResult.UnsupportedCollection(kind)
        }

        return UrlParseResult.Invalid("Expected a single track link such as beatport.com/track/title/123456.")
    }

    /**
     * Produces "{artists} - {name} ({mix}).{ext}" sanitized strictly for Android/desktop filesystems.
     */
    fun buildSanitizedFilename(
        artists: String,
        name: String,
        mix: String?,
        extension: String,
    ): String {
        val cleanExt = extension.lowercase(Locale.US).filter { it.isLetterOrDigit() }.ifBlank { "flac" }
        val cleanArtists = cleanComponent(artists).ifBlank { "Unknown Artist" }
        val cleanName = cleanComponent(name).ifBlank { "Untitled Track" }
        val cleanMix = mix?.let(::cleanComponent).orEmpty()

        val rawBase = if (cleanMix.isNotBlank()) {
            "$cleanArtists - $cleanName ($cleanMix)"
        } else {
            "$cleanArtists - $cleanName"
        }

        val sanitizedBase = rawBase
            .replace(INVALID_FILENAME_CHARS, " ")
            .replace(MULTIPLE_DOTS, ".")
            .replace(MULTIPLE_SPACES, " ")
            .trim(' ', '.', '-', '_')
            .take(MAX_BASENAME_LENGTH)
            .trimEnd(' ', '.')
            .ifBlank { "track" }

        return "$sanitizedBase.$cleanExt"
    }

    /**
     * Keeps download subfolder strictly a single relative directory name under Downloads/.
     */
    fun sanitizeSubfolder(raw: String): String {
        val cleaned = raw
            .replace("/", "")
            .replace("\\", "")
            .replace("..", "")
            .replace(UNSAFE_FOLDER_CHARS, " ")
            .replace(MULTIPLE_SPACES, " ")
            .trim(' ', '.', '-', '_')
            .take(40)
        return cleaned.ifBlank { "BeatportDL" }
    }

    fun isSafeHttpsUrl(rawUrl: String): Boolean {
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase(Locale.US)
        val host = uri.host?.lowercase(Locale.US) ?: return false
        if (scheme != "https") return false
        if (host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "169.254.169.254") {
            return false
        }
        return !host.startsWith("10.") && !host.startsWith("192.168.") && !host.startsWith("172.16.")
    }

    private fun cleanComponent(value: String): String {
        return value
            .replace(INVALID_FILENAME_CHARS, " ")
            .replace(MULTIPLE_DOTS, ".")
            .replace(MULTIPLE_SPACES, " ")
            .trim()
    }

    private const val MAX_BASENAME_LENGTH = 180
}
