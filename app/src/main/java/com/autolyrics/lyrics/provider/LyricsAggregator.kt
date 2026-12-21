package com.autolyrics.lyrics.provider

import android.content.SharedPreferences
import com.autolyrics.model.LyricsStatus
import com.autolyrics.model.TrackInfo

/**
 * Queries enabled lyrics providers in priority order with fallback and PLAIN -> SYNCED upgrade.
 * Default priority (Korean coverage first): Genie -> Musixmatch -> LRCLIB -> SyncLRC.
 */
class LyricsAggregator(
    private val providers: Map<String, LyricsProvider>,
    private val isEnabled: (String) -> Boolean = { true },
    private val priorityOrderProvider: () -> List<String> = { KOREAN_FIRST_ORDER }
) {

    fun fetchBest(track: TrackInfo): ProviderResult? {
        val query = LyricsQuery(track)
        val order = priorityOrderProvider().filter { isEnabled(it) }
        var bestPlain: ProviderResult? = null

        for (providerId in order) {
            val provider = providers[providerId] ?: continue
            if (ProviderCircuitBreaker.isOpen(provider.id)) continue

            val result = try {
                provider.fetch(query)
            } catch (_: Exception) {
                ProviderCircuitBreaker.recordFailure(provider.id)
                null
            }

            if (result == null) {
                continue
            }

            ProviderCircuitBreaker.recordSuccess(provider.id)

            if (result.status == LyricsStatus.FOUND) {
                return result
            }

            if (result.status == LyricsStatus.PLAIN_ONLY) {
                if (bestPlain == null || result.qualityScore > bestPlain.qualityScore) {
                    bestPlain = result
                }
            }
        }

        return bestPlain
    }

    companion object {
        const val PREF_PROVIDER_PRESET = "lyrics_provider_preset"
        const val PRESET_KOREAN_FIRST = "korean_first"
        const val PRESET_GLOBAL_FIRST = "global_first"

        const val PREF_GENIE_ENABLED = "provider_genie_enabled"
        const val PREF_MUSIXMATCH_ENABLED = "provider_musixmatch_enabled"
        const val PREF_LRCLIB_ENABLED = "provider_lrclib_enabled"
        const val PREF_SYNCLRC_ENABLED = "provider_synclrc_enabled"

        val KOREAN_FIRST_ORDER = listOf(
            GenieProvider.ID,
            MusixmatchProvider.ID,
            LrcLibProvider.ID,
            SyncLrcProvider.ID
        )

        val GLOBAL_FIRST_ORDER = listOf(
            MusixmatchProvider.ID,
            LrcLibProvider.ID,
            SyncLrcProvider.ID,
            GenieProvider.ID
        )

        fun createDefault(prefs: SharedPreferences): LyricsAggregator {
            val providers = mapOf<String, LyricsProvider>(
                GenieProvider.ID to GenieProvider(),
                MusixmatchProvider.ID to MusixmatchProvider(prefs),
                LrcLibProvider.ID to LrcLibProvider(),
                SyncLrcProvider.ID to SyncLrcProvider()
            )
            return LyricsAggregator(
                providers = providers,
                isEnabled = { id ->
                    when (id) {
                        GenieProvider.ID -> prefs.getBoolean(PREF_GENIE_ENABLED, true)
                        MusixmatchProvider.ID -> prefs.getBoolean(PREF_MUSIXMATCH_ENABLED, true)
                        LrcLibProvider.ID -> prefs.getBoolean(PREF_LRCLIB_ENABLED, true)
                        SyncLrcProvider.ID -> prefs.getBoolean(PREF_SYNCLRC_ENABLED, true)
                        else -> true
                    }
                },
                priorityOrderProvider = {
                    when (prefs.getString(PREF_PROVIDER_PRESET, PRESET_KOREAN_FIRST)) {
                        PRESET_GLOBAL_FIRST -> GLOBAL_FIRST_ORDER
                        else -> KOREAN_FIRST_ORDER
                    }
                }
            )
        }
    }
}
