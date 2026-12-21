package com.autolyrics.lyrics.provider

import android.content.SharedPreferences
import com.autolyrics.lyrics.LrcParser
import com.autolyrics.lyrics.MetadataCleaner
import com.autolyrics.model.LyricLine
import com.autolyrics.model.LyricWord
import com.autolyrics.model.LyricsStatus
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.util.UUID

/**
 * Musixmatch desktop API provider (unofficial guest token flow).
 * Supports line-synced subtitles, richsync (word-level karaoke), and plain lyrics.
 * Automatically handles token renewal and trips the circuit breaker on CAPTCHA/block.
 */
class MusixmatchProvider(
    private val prefs: SharedPreferences? = null
) : LyricsProvider {

    override val id: String = ID
    override val displayName: String = "Musixmatch"
    override val supportsKaraoke: Boolean = true
    override val supportsSynced: Boolean = true

    @Volatile
    private var cachedToken: String? = null

    @Volatile
    private var tokenTimestampMs: Long = 0L

    @Volatile
    private var tokenGuid: String = UUID.randomUUID().toString()

    override fun fetch(query: LyricsQuery): ProviderResult? {
        var token = getOrFetchToken(forceRefresh = false) ?: return null

        val titles = query.variants.titles.ifEmpty { listOf(query.track.title) }
        val artists = query.variants.artists.ifEmpty { listOf(query.track.artist) }
        val title = titles.first()
        val artist = artists.firstOrNull().orEmpty()

        val firstAttempt = callMacro(title, artist, query.durationSec, token)
        return when (firstAttempt) {
            is MacroCallResult.Found -> firstAttempt.result
            is MacroCallResult.TokenExpired -> {
                token = getOrFetchToken(forceRefresh = true) ?: return null
                when (val retry = callMacro(title, artist, query.durationSec, token)) {
                    is MacroCallResult.Found -> retry.result
                    is MacroCallResult.Blocked -> {
                        ProviderCircuitBreaker.tripImmediately(id, BLOCK_COOLDOWN_MS)
                        null
                    }
                    else -> null
                }
            }
            is MacroCallResult.Blocked -> {
                ProviderCircuitBreaker.tripImmediately(id, BLOCK_COOLDOWN_MS)
                null
            }
            is MacroCallResult.NotFound -> {
                // Retry once with alternate Korean/English artist or title variant if available
                val altTitle = titles.getOrNull(1) ?: title
                val altArtist = artists.getOrNull(1) ?: artist
                if (altTitle != title || altArtist != artist) {
                    (callMacro(altTitle, altArtist, query.durationSec, token) as? MacroCallResult.Found)?.result
                } else {
                    null
                }
            }
        }
    }

    private sealed class MacroCallResult {
        data class Found(val result: ProviderResult) : MacroCallResult()
        data object TokenExpired : MacroCallResult()
        data object Blocked : MacroCallResult()
        data object NotFound : MacroCallResult()
    }

    private fun getOrFetchToken(forceRefresh: Boolean): String? {
        val now = System.currentTimeMillis()
        if (!forceRefresh) {
            val mem = cachedToken
            if (!mem.isNullOrBlank() && (now - tokenTimestampMs) < TOKEN_TTL_MS) {
                return mem
            }
            val saved = prefs?.getString(PREF_TOKEN, null)
            val savedAt = prefs?.getLong(PREF_TOKEN_AT, 0L) ?: 0L
            val savedGuid = prefs?.getString(PREF_GUID, null)
            if (!savedGuid.isNullOrBlank()) tokenGuid = savedGuid
            if (!saved.isNullOrBlank() && (now - savedAt) < TOKEN_TTL_MS) {
                cachedToken = saved
                tokenTimestampMs = savedAt
                return saved
            }
        }

        tokenGuid = UUID.randomUUID().toString()
        val url = "$BASE_URL/token.get".toHttpUrl().newBuilder()
            .addQueryParameter("format", "json")
            .addQueryParameter("app_id", APP_ID)
            .addQueryParameter("user_language", "ko")
            .build()

        val request = Request.Builder()
            .url(url)
            .header("User-Agent", ProviderHttp.BROWSER_USER_AGENT)
            .header("Origin", "https://www.musixmatch.com")
            .header("Referer", "https://www.musixmatch.com/")
            .header("Cookie", "x-mxm-token-guid=$tokenGuid")
            .build()

        return try {
            ProviderHttp.client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    if (response.code == 403 || response.code == 429) {
                        ProviderCircuitBreaker.tripImmediately(id, BLOCK_COOLDOWN_MS)
                    }
                    return@use null
                }
                val body = response.body?.string() ?: return@use null
                val root = JsonParser.parseString(body).asJsonObject
                val header = root.getAsJsonObject("message")?.getAsJsonObject("header")
                val code = header?.get("status_code")?.asInt ?: 0
                val hint = header?.get("hint")?.asString.orEmpty()
                if (code == 401 && hint.contains("captcha", ignoreCase = true)) {
                    ProviderCircuitBreaker.tripImmediately(id, BLOCK_COOLDOWN_MS)
                    return@use null
                }
                val token = root.getAsJsonObject("message")
                    ?.getAsJsonObject("body")
                    ?.get("user_token")
                    ?.asString
                if (token.isNullOrBlank() || token.contains("UpgradeOnly", ignoreCase = true)) {
                    return@use null
                }
                cachedToken = token
                tokenTimestampMs = now
                prefs?.edit()
                    ?.putString(PREF_TOKEN, token)
                    ?.putLong(PREF_TOKEN_AT, now)
                    ?.putString(PREF_GUID, tokenGuid)
                    ?.apply()
                token
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun callMacro(
        title: String,
        artist: String,
        durationSec: Int,
        token: String
    ): MacroCallResult {
        val urlBuilder = "$BASE_URL/macro.subtitles.get".toHttpUrl().newBuilder()
            .addQueryParameter("format", "json")
            .addQueryParameter("namespace", "lyrics_richsynched")
            .addQueryParameter("subtitle_format", "mxm")
            .addQueryParameter("app_id", APP_ID)
            .addQueryParameter("usertoken", token)
            .addQueryParameter("q_track", title)
            .addQueryParameter("q_artist", artist)

        if (durationSec > 0) {
            urlBuilder.addQueryParameter("q_duration", durationSec.toString())
            urlBuilder.addQueryParameter("f_subtitle_length", durationSec.toString())
            urlBuilder.addQueryParameter("f_subtitle_length_max_deviation", "15")
        }

        val request = Request.Builder()
            .url(urlBuilder.build())
            .header("User-Agent", ProviderHttp.BROWSER_USER_AGENT)
            .header("Origin", "https://www.musixmatch.com")
            .header("Referer", "https://www.musixmatch.com/")
            .header("Cookie", "x-mxm-token-guid=$tokenGuid")
            .build()

        return try {
            ProviderHttp.client.newCall(request).execute().use { response ->
                when (response.code) {
                    401 -> return@use MacroCallResult.TokenExpired
                    403, 429 -> return@use MacroCallResult.Blocked
                }
                if (!response.isSuccessful) return@use MacroCallResult.NotFound
                val body = response.body?.string() ?: return@use MacroCallResult.NotFound
                val status = inspectMacroStatus(body)
                when (status) {
                    MacroStatus.CAPTCHA -> MacroCallResult.Blocked
                    MacroStatus.RENEW_TOKEN -> MacroCallResult.TokenExpired
                    MacroStatus.OK -> {
                        val parsed = parseMacroResponse(body, title, artist, durationSec)
                        if (parsed != null) MacroCallResult.Found(parsed) else MacroCallResult.NotFound
                    }
                }
            }
        } catch (_: Exception) {
            MacroCallResult.NotFound
        }
    }

    internal enum class MacroStatus {
        OK,
        RENEW_TOKEN,
        CAPTCHA
    }

    companion object {
        const val ID = "musixmatch"
        private const val BASE_URL = "https://apic-desktop.musixmatch.com/ws/1.1"
        private const val APP_ID = "web-desktop-app-v1.0"
        private const val TOKEN_TTL_MS = 12L * 60 * 60 * 1000
        private const val BLOCK_COOLDOWN_MS = 15L * 60 * 1000

        private const val PREF_TOKEN = "mxm_user_token"
        private const val PREF_TOKEN_AT = "mxm_user_token_at"
        private const val PREF_GUID = "mxm_token_guid"

        private val DISCLAIMER_REGEX = Regex(
            """\*{3,}.*?\*{3,}.*$""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        )

        internal fun inspectMacroStatus(rawJson: String): MacroStatus {
            return try {
                val root = JsonParser.parseString(rawJson).asJsonObject
                val header = root.getAsJsonObject("message")?.getAsJsonObject("header")
                val code = header?.get("status_code")?.asInt ?: 200
                val hint = header?.get("hint")?.asString.orEmpty()
                when {
                    code == 401 && hint.contains("captcha", ignoreCase = true) -> MacroStatus.CAPTCHA
                    code == 401 -> MacroStatus.RENEW_TOKEN
                    else -> MacroStatus.OK
                }
            } catch (_: Exception) {
                MacroStatus.OK
            }
        }

        internal fun parseMacroResponse(
            rawJson: String,
            expectedTitle: String = "",
            expectedArtist: String = "",
            expectedDurationSec: Int = 0
        ): ProviderResult? {
            return try {
                val root = JsonParser.parseString(rawJson).asJsonObject
                val macroCalls = root.getAsJsonObject("message")
                    ?.getAsJsonObject("body")
                    ?.getAsJsonObject("macro_calls")
                    ?: return null

                // Reject mismatched fuzzy hits from matcher.track.get
                val matchedTrack = macroCalls.getAsJsonObject("matcher.track.get")
                    ?.getAsJsonObject("message")
                    ?.getAsJsonObject("body")
                    ?.getAsJsonObject("track")
                if (matchedTrack != null) {
                    val mTitle = matchedTrack.get("track_name")?.asString.orEmpty()
                    val mArtist = matchedTrack.get("artist_name")?.asString.orEmpty()
                    val mDuration = matchedTrack.get("track_length")?.asInt ?: 0
                    if (expectedDurationSec > 0 && mDuration > 0 && kotlin.math.abs(mDuration - expectedDurationSec) > 10) {
                        return null
                    }
                    if (expectedTitle.isNotBlank() && mTitle.isNotBlank()) {
                        val qt = MetadataCleaner.normalizeForMatch(MetadataCleaner.cleanTitle(expectedTitle))
                        val mt = MetadataCleaner.normalizeForMatch(MetadataCleaner.cleanTitle(mTitle))
                        val titleOk = qt == mt || (minOf(qt.length, mt.length) >= 3 && (mt.contains(qt) || qt.contains(mt)))
                        if (!titleOk) return null
                    }
                    if (expectedArtist.isNotBlank() && mArtist.isNotBlank()) {
                        val qa = MetadataCleaner.normalizeForMatch(MetadataCleaner.cleanArtist(expectedArtist))
                        val ma = MetadataCleaner.normalizeForMatch(MetadataCleaner.cleanArtist(mArtist))
                        val artistOk = qa == ma || (minOf(qa.length, ma.length) >= 2 && (ma.contains(qa) || qa.contains(ma)))
                        if (!artistOk) return null
                    }
                }

                // 1) Word-level RichSync if available
                val richSyncBody = macroCalls.getAsJsonObject("track.richsync.get")
                    ?.getAsJsonObject("message")
                    ?.getAsJsonObject("body")
                    ?.getAsJsonObject("richsync")
                    ?.get("richsync_body")
                    ?.asString
                if (!richSyncBody.isNullOrBlank()) {
                    val lines = parseRichSyncBody(richSyncBody)
                    if (!lines.isNullOrEmpty()) {
                        return ProviderResult(
                            lines = lines,
                            status = LyricsStatus.FOUND,
                            source = "Musixmatch · Karaoke",
                            qualityScore = 95
                        )
                    }
                }

                // 2) Line-synced subtitles
                val subtitleBody = macroCalls.getAsJsonObject("track.subtitles.get")
                    ?.getAsJsonObject("message")
                    ?.getAsJsonObject("body")
                    ?.getAsJsonArray("subtitle_list")
                    ?.firstOrNull()
                    ?.asJsonObject
                    ?.getAsJsonObject("subtitle")
                    ?.get("subtitle_body")
                    ?.asString
                if (!subtitleBody.isNullOrBlank()) {
                    val lines = parseSubtitleBody(subtitleBody)
                    if (!lines.isNullOrEmpty()) {
                        return ProviderResult(
                            lines = lines,
                            status = LyricsStatus.FOUND,
                            source = "Musixmatch · Synced",
                            qualityScore = 88
                        )
                    }
                }

                // 3) Plain lyrics fallback
                val plainBody = macroCalls.getAsJsonObject("track.lyrics.get")
                    ?.getAsJsonObject("message")
                    ?.getAsJsonObject("body")
                    ?.getAsJsonObject("lyrics")
                    ?.get("lyrics_body")
                    ?.asString
                if (!plainBody.isNullOrBlank()) {
                    val cleaned = plainBody.replace(DISCLAIMER_REGEX, "").trim()
                    val lines = cleaned.lines()
                        .map { it.trim() }
                        .filter { it.isNotBlank() }
                        .map { LyricLine(0L, it) }
                    if (lines.isNotEmpty()) {
                        return ProviderResult(
                            lines = lines,
                            status = LyricsStatus.PLAIN_ONLY,
                            source = "Musixmatch · Plain",
                            qualityScore = 40
                        )
                    }
                }

                null
            } catch (_: Exception) {
                null
            }
        }

        internal fun parseSubtitleBody(body: String): List<LyricLine>? {
            val trimmed = body.trim()
            if (trimmed.isEmpty()) return null

            // Musixmatch JSON subtitle array (handles optional whitespace/newlines between '[' and '{')
            if (trimmed.startsWith("[") && trimmed.drop(1).trimStart().startsWith("{")) {
                return try {
                    val arr: JsonArray = JsonParser.parseString(trimmed).asJsonArray
                    val lines = arr.mapNotNull { elem ->
                        val obj = elem.asJsonObject
                        val totalSec = obj.getAsJsonObject("time")?.get("total")?.asDouble ?: return@mapNotNull null
                        val text = obj.get("text")?.asString?.trim().orEmpty().ifBlank { "♪" }
                        LyricLine((totalSec * 1000.0).toLong().coerceAtLeast(0L), text)
                    }.sortedBy { it.timeMs }
                    lines.takeIf { it.any { line -> line.text.isNotBlank() && line.text != "♪" } }
                } catch (_: Exception) {
                    null
                }
            }

            // LRC text format
            if (trimmed.startsWith("[")) {
                val parsed = LrcParser.parse(trimmed)
                return parsed.takeIf { lines -> lines.any { it.text.isNotBlank() && it.text != "♪" } }
            }

            return null
        }

        internal fun parseRichSyncBody(body: String): List<LyricLine>? {
            val trimmed = body.trim()
            if (!trimmed.startsWith("[")) return null
            return try {
                val arr: JsonArray = JsonParser.parseString(trimmed).asJsonArray
                val lines = arr.mapNotNull { elem ->
                    val obj: JsonObject = elem.asJsonObject
                    val lineStartSec = obj.get("ts")?.asDouble ?: return@mapNotNull null
                    val fullText = obj.get("x")?.asString?.trim().orEmpty()
                    val segments = obj.getAsJsonArray("l")
                    val words = mutableListOf<LyricWord>()
                    if (segments != null) {
                        for (segElem in segments) {
                            val segObj = segElem.asJsonObject
                            val offsetSec = segObj.get("o")?.asDouble ?: 0.0
                            val tokenText = segObj.get("c")?.asString?.trim().orEmpty()
                            if (tokenText.isNotEmpty()) {
                                val wordTimeMs = ((lineStartSec + offsetSec) * 1000.0).toLong().coerceAtLeast(0L)
                                words.add(LyricWord(wordTimeMs, tokenText))
                            }
                        }
                    }
                    val displayText = fullText.ifBlank { words.joinToString(" ") { it.text } }.ifBlank { "♪" }
                    LyricLine(
                        timeMs = (lineStartSec * 1000.0).toLong().coerceAtLeast(0L),
                        text = displayText,
                        words = words
                    )
                }.sortedBy { it.timeMs }
                lines.takeIf { it.any { line -> line.text.isNotBlank() && line.text != "♪" } }
            } catch (_: Exception) {
                null
            }
        }
    }
}
