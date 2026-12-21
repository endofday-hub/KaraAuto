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
}
