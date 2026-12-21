package com.autolyrics.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MetadataCleanerTest {

    @Test
    fun cleansKoreanFeatAndOfficialTags() {
        assertEquals("밤편지", MetadataCleaner.cleanTitle("밤편지 (Official MV)"))
        assertEquals("에잇", MetadataCleaner.cleanTitle("에잇 (Prod. & Feat. SUGA of BTS)"))
        assertEquals("Ditto", MetadataCleaner.cleanTitle("Ditto [Lyrics] Hi-Res 24-bit"))
    }

    @Test
    fun buildsDualKoreanEnglishArtistVariants() {
        val variants = MetadataCleaner.buildQueryVariants(
            "Love wins all (Official Video)",
            "아이유(IU)"
        )
        assertTrue(variants.titles.contains("Love wins all"))
        assertTrue(variants.artists.contains("아이유"))
        assertTrue(variants.artists.contains("IU"))
    }

    @Test
    fun handlesCommaAndAmpersandMultiArtists() {
        val variants = MetadataCleaner.buildQueryVariants("APT.", "ROSÉ, Bruno Mars")
        assertTrue(variants.artists.contains("ROSÉ"))
        assertTrue(variants.artists.contains("Bruno Mars"))
    }

    @Test
    fun detectsHangulAndNormalizesForMatch() {
        assertTrue(MetadataCleaner.containsHangul("아이유 - 좋은 날"))
        assertFalse(MetadataCleaner.containsHangul("Taylor Swift - Love Story"))
        assertEquals("lovewinsall", MetadataCleaner.normalizeForMatch("Love wins all!"))
        assertEquals("밤편지", MetadataCleaner.normalizeForMatch(MetadataCleaner.cleanTitle("밤 편지 (Remastered)")))
    }

    @Test
    fun parsesYouTubeAndRevancedVideoTitles() {
        val oneTheK = MetadataCleaner.resolveTrackPair(
            "[MV] IU(아이유) _ Through the Night(밤편지)",
            "1theK (원더케이)",
            "com.google.android.youtube"
        )
        assertEquals("Through the Night(밤편지)", oneTheK.title)
        assertEquals("IU(아이유)", oneTheK.artist)

        val dashPipe = MetadataCleaner.resolveTrackPair(
            "아이유 - 밤편지 (Official MV) | 가사",
            "Stone Music Entertainment",
            "app.revanced.android.youtube"
        )
        assertEquals("밤편지", dashPipe.title)
        assertEquals("아이유", dashPipe.artist)

        val quoted = MetadataCleaner.resolveTrackPair(
            "NewJeans (뉴진스) 'Ditto' Official MV",
            "HYBE LABELS",
            "app.revanced.android.youtube"
        )
        assertEquals("Ditto", quoted.title)
        assertEquals("NewJeans (뉴진스)", quoted.artist)

        val jpCorner = MetadataCleaner.resolveTrackPair(
            "YOASOBI「夜に駆ける」Official Music Video",
            "Ayase / YOASOBI",
            "com.google.android.youtube"
        )
        assertEquals("夜に駆ける", jpCorner.title)
        assertEquals("YOASOBI", jpCorner.artist)
    }

    @Test
    fun stripsTopicSuffixAndKeepsNormalSpotifyTitles() {
        val topic = MetadataCleaner.resolveTrackPair(
            "Ditto",
            "NewJeans - Topic",
            "com.google.android.apps.youtube.music"
        )
        assertEquals("Ditto", topic.title)
        assertEquals("NewJeans", topic.artist)

        val spotify = MetadataCleaner.resolveTrackPair(
            "Love - Acoustic",
            "Artist Name",
            "com.spotify.music"
        )
        assertEquals("Love - Acoustic", spotify.title)
        assertEquals("Artist Name", spotify.artist)
    }
}
