package com.autolyrics.lyrics.provider

import com.autolyrics.model.LyricLine
import com.autolyrics.model.LyricsStatus
import com.autolyrics.model.TrackInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test

class LyricsAggregatorTest {

    private val track = TrackInfo("밤편지", "아이유", "Palette", 253_000L)

    @Before
    fun setUp() {
        ProviderCircuitBreaker.reset()
    }

    private fun fakeProvider(
        id: String,
        result: ProviderResult?,
        shouldThrow: Boolean = false
    ): LyricsProvider = object : LyricsProvider {
        override val id: String = id
        override val displayName: String = id
        override val supportsKaraoke: Boolean = false
        override val supportsSynced: Boolean = true
        override fun fetch(query: LyricsQuery): ProviderResult? {
            if (shouldThrow) throw RuntimeException("boom")
            return result
        }
    }

    @Test
    fun upgradesPlainOnlyToSyncedFromNextProvider() {
        val plain = ProviderResult(listOf(LyricLine(0L, "plain")), LyricsStatus.PLAIN_ONLY, "Genie · Plain", 40)
        val synced = ProviderResult(listOf(LyricLine(1000L, "synced")), LyricsStatus.FOUND, "Musixmatch · Synced", 88)

        val aggregator = LyricsAggregator(
            providers = mapOf(
                GenieProvider.ID to fakeProvider(GenieProvider.ID, plain),
                MusixmatchProvider.ID to fakeProvider(MusixmatchProvider.ID, synced)
            ),
            priorityOrderProvider = { listOf(GenieProvider.ID, MusixmatchProvider.ID) }
        )

        val result = aggregator.fetchBest(track)
        assertNotNull(result)
        assertEquals(LyricsStatus.FOUND, result!!.status)
        assertEquals("Musixmatch · Synced", result.source)
    }

    @Test
    fun fallsBackWhenEarlierProviderFailsOrDisabled() {
        val lrcLib = ProviderResult(listOf(LyricLine(500L, "ok")), LyricsStatus.FOUND, "LRCLIB · Synced", 82)
        val aggregator = LyricsAggregator(
            providers = mapOf(
                GenieProvider.ID to fakeProvider(GenieProvider.ID, null, shouldThrow = true),
                MusixmatchProvider.ID to fakeProvider(MusixmatchProvider.ID, null),
                LrcLibProvider.ID to fakeProvider(LrcLibProvider.ID, lrcLib)
            ),
            isEnabled = { it != MusixmatchProvider.ID },
            priorityOrderProvider = { listOf(GenieProvider.ID, MusixmatchProvider.ID, LrcLibProvider.ID) }
        )

        val result = aggregator.fetchBest(track)
        assertNotNull(result)
        assertEquals("LRCLIB · Synced", result!!.source)
    }

    @Test
    fun circuitBreakerSkipsTrippedProvider() {
        ProviderCircuitBreaker.tripImmediately(MusixmatchProvider.ID)
        var mxmCalled = false
        val mxm = object : LyricsProvider {
            override val id = MusixmatchProvider.ID
            override val displayName = "Musixmatch"
            override val supportsKaraoke = true
            override val supportsSynced = true
            override fun fetch(query: LyricsQuery): ProviderResult? {
                mxmCalled = true
                return ProviderResult(listOf(LyricLine(0L, "mxm")), LyricsStatus.FOUND, "MXM", 95)
            }
        }
        val aggregator = LyricsAggregator(
            providers = mapOf(MusixmatchProvider.ID to mxm),
            priorityOrderProvider = { listOf(MusixmatchProvider.ID) }
        )

        aggregator.fetchBest(track)
        assertEquals(false, mxmCalled)
    }
}
