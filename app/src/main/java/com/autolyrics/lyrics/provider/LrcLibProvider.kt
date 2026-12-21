package com.autolyrics.lyrics.provider

import com.autolyrics.lyrics.LrcLibClient
import com.autolyrics.lyrics.LrcParser
import com.autolyrics.model.LyricLine
import com.autolyrics.model.LyricsStatus

class LrcLibProvider : LyricsProvider {

    override val id: String = ID
    override val displayName: String = "LRCLIB"
    override val supportsKaraoke: Boolean = false
    override val supportsSynced: Boolean = true

    override fun fetch(query: LyricsQuery): ProviderResult? {
        val titles = query.variants.titles.ifEmpty { listOf(query.track.title) }
        val artists = query.variants.artists.ifEmpty { listOf(query.track.artist) }

        var plainFallback: ProviderResult? = null
        val attempts = LinkedHashSet<Pair<String, String>>()

        // Try primary combination first, then Korean/English alternate variants
        val firstTitle = titles.first()
        val firstArtist = artists.firstOrNull().orEmpty()
        attempts.add(firstTitle to firstArtist)
        artists.drop(1).take(2).forEach { attempts.add(firstTitle to it) }
        titles.drop(1).take(1).forEach { attempts.add(it to firstArtist) }

        for ((t, a) in attempts) {
            val result = try {
                LrcLibClient.getLyrics(
                    trackName = t,
                    artistName = a,
                    albumName = query.track.album,
                    durationSec = query.durationSec
                )
            } catch (_: Exception) {
                null
            } ?: continue

            if (!result.syncedLyrics.isNullOrBlank()) {
                val lines = LrcParser.parse(result.syncedLyrics)
                if (lines.any { it.text != "♪" && it.text.isNotBlank() }) {
                    return ProviderResult(
                        lines = lines,
                        status = LyricsStatus.FOUND,
                        source = "LRCLIB · Synced",
                        qualityScore = 82
                    )
                }
            }

            if (plainFallback == null && !result.plainLyrics.isNullOrBlank()) {
                val lines = result.plainLyrics.lines()
                    .filter { it.isNotBlank() }
                    .map { LyricLine(0L, it.trim()) }
                if (lines.isNotEmpty()) {
                    plainFallback = ProviderResult(
                        lines = lines,
                        status = LyricsStatus.PLAIN_ONLY,
                        source = "LRCLIB · Plain",
                        qualityScore = 35
                    )
                }
            }
        }

        return plainFallback
    }

    companion object {
        const val ID = "lrclib"
    }
}
