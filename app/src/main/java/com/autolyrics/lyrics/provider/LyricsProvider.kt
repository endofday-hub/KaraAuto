package com.autolyrics.lyrics.provider

import com.autolyrics.lyrics.MetadataCleaner
import com.autolyrics.lyrics.QueryVariants
import com.autolyrics.model.LyricLine
import com.autolyrics.model.LyricsStatus
import com.autolyrics.model.TrackInfo
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class LyricsQuery(
    val track: TrackInfo,
    val variants: QueryVariants = MetadataCleaner.buildQueryVariants(track.title, track.artist)
) {
    val durationSec: Int
        get() = if (track.durationMs > 0) (track.durationMs / 1000).toInt() else 0
}

data class ProviderResult(
    val lines: List<LyricLine>,
    val status: LyricsStatus,
    val source: String,
    val qualityScore: Int
)

interface LyricsProvider {
    val id: String
    val displayName: String
    val supportsKaraoke: Boolean
    val supportsSynced: Boolean
    fun fetch(query: LyricsQuery): ProviderResult?
}

object ProviderHttp {
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    const val BROWSER_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
}

/**
 * Simple in-memory circuit breaker so blocked/rate-limited unofficial APIs
 * (e.g., Musixmatch CAPTCHA or Genie downtime) do not stall fallback providers.
 */
object ProviderCircuitBreaker {
    private const val FAILURE_THRESHOLD = 3
    private const val COOLDOWN_MS = 10L * 60 * 1000 // 10 minutes

    private data class State(
        val consecutiveFailures: Int = 0,
        val openUntilMs: Long = 0L
    )

    private val states = ConcurrentHashMap<String, State>()

    fun isOpen(providerId: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val state = states[providerId] ?: return false
        return nowMs < state.openUntilMs
    }

    fun recordSuccess(providerId: String) {
        states.remove(providerId)
    }

    fun recordFailure(providerId: String, nowMs: Long = System.currentTimeMillis()) {
        states.compute(providerId) { _, prev ->
            val count = (prev?.consecutiveFailures ?: 0) + 1
            if (count >= FAILURE_THRESHOLD) {
                State(count, nowMs + COOLDOWN_MS)
            } else {
                State(count, 0L)
            }
        }
    }

    fun tripImmediately(providerId: String, cooldownMs: Long = COOLDOWN_MS, nowMs: Long = System.currentTimeMillis()) {
        states[providerId] = State(FAILURE_THRESHOLD, nowMs + cooldownMs)
    }

    fun reset(providerId: String? = null) {
        if (providerId == null) states.clear() else states.remove(providerId)
    }
}

object HtmlEntityDecoder {
    private val NUMERIC_HEX = Regex("""&#x([0-9a-fA-F]+);""")
    private val NUMERIC_DEC = Regex("""&#(\d+);""")

    fun decode(input: String): String {
        if (!input.contains('&')) return input
        var s = input
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")
        s = NUMERIC_HEX.replace(s) { m ->
            val cp = m.groupValues[1].toIntOrNull(16)
            if (cp != null && Character.isValidCodePoint(cp)) String(Character.toChars(cp)) else m.value
        }
        s = NUMERIC_DEC.replace(s) { m ->
            val cp = m.groupValues[1].toIntOrNull(10)
            if (cp != null && Character.isValidCodePoint(cp)) String(Character.toChars(cp)) else m.value
        }
        return s
    }
}
