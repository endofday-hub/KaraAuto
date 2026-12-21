package com.autolyrics.lyrics.provider

import com.autolyrics.model.TrackInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GenieProviderTest {

    @Test
    fun parsesSearchCandidatesWithTitleArtistAlbum() {
        val html = """
            <tr class="list" songid="99570005">
                <a href="#" class="title ellipsis">Ditto</a>
                <a href="#" class="artist ellipsis">NewJeans</a>
                <a href="#" class="albumtitle ellipsis">NewJeans 'OMG'</a>
            </tr>
            <tr class="list" songid="12345678">
                <a href="#" class="title ellipsis">Hype Boy</a>
                <a href="#" class="artist ellipsis">NewJeans</a>
                <a href="#" class="albumtitle ellipsis">NewJeans 1st EP</a>
            </tr>
        """.trimIndent()

        val candidates = GenieProvider.parseCandidates(html)
        assertEquals(2, candidates.size)
        assertEquals("99570005", candidates[0].songId)
        assertEquals("Ditto", candidates[0].title)
        assertEquals("NewJeans", candidates[0].artist)
        assertEquals("NewJeans 'OMG'", candidates[0].album)
    }

    @Test
    fun parsesDurationFromDetailHtml() {
        val html = """<li><span class="attr"><img src="//x/txt.png" alt="재생시간" /></span> <span class="value">03:06</span></li>"""
        assertEquals(186, GenieProvider.parseDurationSec(html))
        assertNull(GenieProvider.parseDurationSec("<html>no duration</html>"))
    }

    @Test
    fun parsesJsonpTimedLyricsAndHandlesNotFound() {
        val body = """null({"9020":"두 번째 &amp; 줄","1040":"첫 번째 줄"});"""
        val lines = GenieProvider.parseLyricsJsonp(body)!!
        assertEquals(2, lines.size)
        assertEquals(1040L, lines[0].timeMs)
        assertEquals("첫 번째 줄", lines[0].text)
        assertEquals(9020L, lines[1].timeMs)
        assertEquals("두 번째 & 줄", lines[1].text)

        assertNull(GenieProvider.parseLyricsJsonp("NOT FOUND LYRICS"))
        assertNull(GenieProvider.parseLyricsJsonp("null({});"))
        assertNull(GenieProvider.parseLyricsJsonp("<html>Error</html>"))
    }

    @Test
    fun stripsGenieTitleIconBadgeFromCandidateTitle() {
        val html = """
            <tr class="list" songid="87034188">
                <a href="#" class="title ellipsis" title="밤편지">
                    <span class="icon icon-title">TITLE</span>
                    밤편지
                </a>
                <a href="#" class="artist ellipsis">아이유 (IU)</a>
                <a href="#" class="albumtitle ellipsis">밤편지</a>
            </tr>
        """.trimIndent()
        val candidates = GenieProvider.parseCandidates(html)
        assertEquals(1, candidates.size)
        assertEquals("밤편지", candidates[0].title)
    }

    @Test
    fun scoresExactMatchHigherThanInstrumentalAndRejectsWrongArtistOrEmpty() {
        val query = LyricsQuery(TrackInfo("Love wins all", "IU", "The Winning", 271_000L))
        val exact = GenieProvider.GenieCandidate("1", "Love wins all", "아이유 (IU)", "The Winning")
        val inst = GenieProvider.GenieCandidate("2", "Love wins all (Inst.)", "아이유 (IU)", "The Winning")
        val wrongArtist = GenieProvider.GenieCandidate("3", "Love wins all", "Completely Different", "The Winning")
        val emptyTitle = GenieProvider.GenieCandidate("4", "", "아이유 (IU)", "The Winning")
        assertTrue(GenieProvider.scoreCandidate(exact, query) > GenieProvider.scoreCandidate(inst, query))
        assertTrue(GenieProvider.scoreCandidate(exact, query) >= 85)
        assertEquals(0, GenieProvider.scoreCandidate(wrongArtist, query))
        assertEquals(0, GenieProvider.scoreCandidate(emptyTitle, query))

        // Reject short substring false match (e.g. "밤" must not match "밤편지")
        val shortQuery = LyricsQuery(TrackInfo("밤", "아이유", "", 0L))
        val longerSong = GenieProvider.GenieCandidate("5", "밤편지", "아이유", "")
        assertEquals(0, GenieProvider.scoreCandidate(longerSong, shortQuery))
    }
}
