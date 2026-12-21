package com.autolyrics.lyrics.provider

import com.autolyrics.lyrics.LrcParser
import com.autolyrics.lyrics.SyncLrcClient
import com.autolyrics.model.LyricLine
import com.autolyrics.model.LyricsStatus

class SyncLrcProvider : LyricsProvider {

    override val id: String = ID
    override val displayName: String = "SyncLRC"
    override val supportsKaraoke: Boolean = true
    override val supportsSynced: Boolean = true

    override fun fetch(query: LyricsQuery): ProviderResult? {
        val result = try {
            SyncLrcClient.getLyrics(query.track.title, query.track.artist)
        } catch (_: Exception) {
            null
        } ?: return null

        return when (result.type) {
            SyncLrcClient.LyricsType.KARAOKE -> {
                val lines = LrcParser.parseKaraoke(result.lyrics)
                if (lines.any { it.text != "♪" && it.text.isNotBlank() }) {
                    ProviderResult(lines, LyricsStatus.FOUND, "SyncLRC · Karaoke", 92)
                } else null
            }
            SyncLrcClient.LyricsType.SYNCED -> {
                val lines = LrcParser.parse(result.lyrics)
                if (lines.any { it.text != "♪" && it.text.isNotBlank() }) {
                    ProviderResult(lines, LyricsStatus.FOUND, "SyncLRC · Synced", 78)
                } else null
            }
            SyncLrcClient.LyricsType.PLAIN -> {
                val lines = result.lyrics.lines()
                    .filter { it.isNotBlank() }
                    .map { LyricLine(0L, it.trim()) }
                if (lines.isNotEmpty()) {
                    ProviderResult(lines, LyricsStatus.PLAIN_ONLY, "SyncLRC · Plain", 30)
                } else null
            }
        }
    }

    companion object {
        const val ID = "synclrc"
    }
}
