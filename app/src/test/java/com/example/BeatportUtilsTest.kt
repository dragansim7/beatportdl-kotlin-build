package com.example

import com.example.data.network.BeatportUrlParser
import com.example.data.network.UrlParseResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BeatportUtilsTest {

    @Test
    fun parseBeatportStandardTrackUrl() {
        val result = BeatportUrlParser.parseTrackUrl("https://www.beatport.com/track/acid-rain/12345678")
        assertTrue(result is UrlParseResult.Valid)
        val valid = result as UrlParseResult.Valid
        assertEquals(12345678L, valid.track.trackId)
        assertEquals("Beatport", valid.track.source)
    }

    @Test
    fun parseLocalizedBeatsourceTrackUrlWithQuery() {
        val result = BeatportUrlParser.parseTrackUrl("https://beatsource.com/es/track/club-anthem/98765432?ref=share#top")
        assertTrue(result is UrlParseResult.Valid)
        val valid = result as UrlParseResult.Valid
        assertEquals(98765432L, valid.track.trackId)
        assertEquals("Beatsource", valid.track.source)
    }

    @Test
    fun parseNumericTrackId() {
        val result = BeatportUrlParser.parseTrackUrl(" 19283746 ")
        assertTrue(result is UrlParseResult.Valid)
        assertEquals(19283746L, (result as UrlParseResult.Valid).track.trackId)
    }

    @Test
    fun rejectReleaseAndPlaylistUrlsAsUnsupportedCollection() {
        val release = BeatportUrlParser.parseTrackUrl("https://www.beatport.com/release/night-drive/445566")
        assertTrue(release is UrlParseResult.UnsupportedCollection)
        assertEquals("release", (release as UrlParseResult.UnsupportedCollection).kind)

        val playlist = BeatportUrlParser.parseTrackUrl("https://www.beatport.com/playlists/share/778899")
        assertTrue(playlist is UrlParseResult.Invalid || playlist is UrlParseResult.UnsupportedCollection)

        val chart = BeatportUrlParser.parseTrackUrl("https://www.beatport.com/chart/top-10/112233")
        assertTrue(chart is UrlParseResult.UnsupportedCollection)
        assertEquals("chart", (chart as UrlParseResult.UnsupportedCollection).kind)
    }

    @Test
    fun rejectUntrustedHost() {
        val result = BeatportUrlParser.parseTrackUrl("https://evil.example.com/track/foo/123456")
        assertTrue(result is UrlParseResult.Invalid)
    }

    @Test
    fun sanitizeFilenameStripsReservedCharsAndPreservesFormat() {
        val name = BeatportUrlParser.buildSanitizedFilename(
            artists = "DJ / One, Two: Three",
            name = "Echoes*Of?Bass",
            mix = "Extended Mix",
            extension = "flac",
        )
        assertEquals("DJ One, Two Three - Echoes Of Bass (Extended Mix).flac", name)
    }

    @Test
    fun sanitizeFilenameOmitsEmptyMix() {
        val name = BeatportUrlParser.buildSanitizedFilename(
            artists = "Artist",
            name = "Track Name",
            mix = "  ",
            extension = "m4a",
        )
        assertEquals("Artist - Track Name.m4a", name)
    }

    @Test
    fun sanitizeSubfolderPreventsTraversal() {
        assertEquals("BeatportDL", BeatportUrlParser.sanitizeSubfolder("../.."))
        assertEquals("My Sets", BeatportUrlParser.sanitizeSubfolder("..//My Sets\\"))
    }

    @Test
    fun validateSafeHttpsUrls() {
        assertTrue(BeatportUrlParser.isSafeHttpsUrl("https://geo-samples.beatport.com/audio/123.flac"))
        assertFalse(BeatportUrlParser.isSafeHttpsUrl("http://geo-samples.beatport.com/audio/123.flac"))
        assertFalse(BeatportUrlParser.isSafeHttpsUrl("https://127.0.0.1/secret"))
        assertFalse(BeatportUrlParser.isSafeHttpsUrl("https://169.254.169.254/latest/meta-data"))
    }
}
