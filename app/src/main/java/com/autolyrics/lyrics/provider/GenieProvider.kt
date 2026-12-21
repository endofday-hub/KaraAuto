package com.autolyrics.lyrics.provider

import com.autolyrics.lyrics.MetadataCleaner
import com.autolyrics.model.LyricLine
import com.autolyrics.model.LyricsStatus
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import kotlin.math.abs

/**
 * Korean synced lyrics provider using Genie Music web search + public timed lyrics endpoint.
 * Reference: navidrome-lyrics-plugin (genie.rs) & rsack (clients/genie.py).
 */
class GenieProvider : LyricsProvider {

    override val id: String = ID
    override val displayName: String = "Genie"
    override val supportsKaraoke: Boolean = false
    override val supportsSynced: Boolean = true

    internal data class GenieCandidate(
        val songId: String,
        val title: String,
        val artist: String,
        val album: String
    )

    override fun fetch(query: LyricsQuery): ProviderResult? {
        val searchQueries = buildSearchQueries(query)
        val seenIds = HashSet<String>()

        for (searchQuery in searchQueries) {
            val html = httpGet(
                "$BASE_URL/search/searchMain".toHttpUrl().newBuilder()
                    .addQueryParameter("query", searchQuery)
                    .build()
                    .toString(),
                referer = "$BASE_URL/"
            ) ?: continue

            val candidates = parseCandidates(html)
            if (candidates.isEmpty()) continue

            val ranked = candidates
                .filter { seenIds.add(it.songId) }
                .map { it to scoreCandidate(it, query) }
                .filter { it.second >= MIN_CANDIDATE_SCORE }
                .sortedByDescending { it.second }
                .take(MAX_PROBE)

            for ((candidate, score) in ranked) {
                if (query.durationSec > 0) {
                    val detailHtml = httpGet(
                        "$BASE_URL/detail/songInfo".toHttpUrl().newBuilder()
                            .addQueryParameter("xgnm", candidate.songId)
                            .build()
                            .toString(),
                        referer = "$BASE_URL/search/searchMain"
                    )
                    val durationSec = detailHtml?.let { parseDurationSec(it) }
                    if (durationSec != null && abs(durationSec - query.durationSec) > DURATION_TOLERANCE_SEC) {
                        continue
                    }
                    // If detail page loaded without duration while we have duration, only allow very high confidence matches
                    if (durationSec == null && score < 90) {
                        continue
                    }
                }

                val lyricsRaw = httpGet(
                    LYRICS_URL.toHttpUrl().newBuilder()
                        .addQueryParameter("path", "a")
                        .addQueryParameter("songid", candidate.songId)
                        .build()
                        .toString(),
                    referer = "$BASE_URL/"
                ) ?: continue

                val lines = parseLyricsJsonp(lyricsRaw) ?: continue
                if (lines.any { it.text.isNotBlank() && it.text != "♪" }) {
                    return ProviderResult(
                        lines = lines,
                        status = LyricsStatus.FOUND,
                        source = "Genie · Synced",
                        qualityScore = 90 + (score.coerceIn(0, 10))
                    )
                }
            }
        }

        return null
    }

    private fun buildSearchQueries(query: LyricsQuery): List<String> {
        val result = LinkedHashSet<String>()
        val titles = query.variants.titles.ifEmpty { listOf(query.track.title) }
        val artists = query.variants.artists.ifEmpty { listOf(query.track.artist) }

        val firstTitle = titles.first()
        val firstArtist = artists.firstOrNull().orEmpty()
        if (firstArtist.isNotBlank()) {
            result.add("$firstTitle $firstArtist")
        } else {
            result.add(firstTitle)
        }

        // Try Korean artist variant or alternate title variant if available
        val altArtist = artists.firstOrNull { it != firstArtist && MetadataCleaner.containsHangul(it) }
            ?: artists.getOrNull(1)
        if (!altArtist.isNullOrBlank()) {
            result.add("$firstTitle $altArtist")
        }

        val altTitle = titles.getOrNull(1)
        if (!altTitle.isNullOrBlank()) {
            if (firstArtist.isNotBlank()) {
                result.add("$altTitle $firstArtist")
            } else {
                result.add(altTitle)
            }
        }

        return result.take(3)
    }

    private fun httpGet(url: String, referer: String): String? {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", ProviderHttp.BROWSER_USER_AGENT)
            .header("Accept-Language", "ko-KR,ko;q=0.9,en-US;q=0.8,en;q=0.7")
            .header("Referer", referer)
            .build()

        return try {
            ProviderHttp.client.newCall(request).execute().use { response ->
                when (response.code) {
                    200 -> response.body?.string()
                    429 -> {
                        ProviderCircuitBreaker.tripImmediately(id, 5L * 60 * 1000)
                        null
                    }
                    500 -> null
                    else -> null
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        const val ID = "genie"
        private const val BASE_URL = "https://www.genie.co.kr"
        private const val LYRICS_URL = "https://dn.genie.co.kr/app/purchase/get_msl.asp"
        private const val MAX_PROBE = 5
        private const val DURATION_TOLERANCE_SEC = 6
        private const val MIN_CANDIDATE_SCORE = 65

        private val gson = Gson()
        private val MAP_TYPE = object : TypeToken<Map<String, String>>() {}.type

        private val ROW_REGEX = Regex(
            """<tr\s+class="list"[^>]*\bsongid="(\d+)"[^>]*>(.*?)</tr>""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        )
        private val TITLE_REGEX = Regex(
            """class="title\s+ellipsis"[^>]*>(.*?)</a>""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        )
        private val ARTIST_REGEX = Regex(
            """class="artist\s+ellipsis"[^>]*>(.*?)</a>""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        )
        private val ALBUM_REGEX = Regex(
            """class="albumtitle\s+ellipsis"[^>]*>(.*?)</a>""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        )
        private val ICON_SPAN_REGEX = Regex(
            """<span\s+class="icon[^"]*"[^>]*>.*?</span>""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        )
        private val HTML_TAG_REGEX = Regex("""<[^>]+>""")
        private val MULTI_SPACE = Regex("""\s+""")
        private val DURATION_REGEX = Regex(
            """alt="재생시간"\s*/?>\s*</span>\s*<span\s+class="value">(\d{1,2}):(\d{2})<"""
        )

        internal fun parseCandidates(html: String): List<GenieCandidate> {
            return ROW_REGEX.findAll(html).mapNotNull { match ->
                val songId = match.groupValues[1]
                val rowHtml = match.groupValues[2]
                val title = TITLE_REGEX.find(rowHtml)?.groupValues?.get(1)?.let(::stripTitleHtml).orEmpty()
                val artist = ARTIST_REGEX.find(rowHtml)?.groupValues?.get(1)?.let(::stripHtml).orEmpty()
                val album = ALBUM_REGEX.find(rowHtml)?.groupValues?.get(1)?.let(::stripHtml).orEmpty()
                if (songId.isBlank()) null else GenieCandidate(songId, title, artist, album)
            }.toList()
        }

        internal fun parseDurationSec(html: String): Int? {
            val match = DURATION_REGEX.find(html) ?: return null
            val min = match.groupValues[1].toIntOrNull() ?: return null
            val sec = match.groupValues[2].toIntOrNull() ?: return null
            return min * 60 + sec
        }

        internal fun parseLyricsJsonp(body: String): List<LyricLine>? {
            val trimmed = body.trim()
            if (trimmed.isEmpty() || trimmed.equals("NOT FOUND LYRICS", ignoreCase = true)) {
                return null
            }
            val start = trimmed.indexOf('{')
            val end = trimmed.lastIndexOf('}')
            if (start < 0 || end <= start) return null

            val json = trimmed.substring(start, end + 1)
            val map: Map<String, String> = try {
                gson.fromJson(json, MAP_TYPE) ?: return null
            } catch (_: Exception) {
                return null
            }
            if (map.isEmpty()) return null

            val entries = map.entries.mapNotNull { (k, v) ->
                val timeMs = k.trim().toLongOrNull() ?: return@mapNotNull null
                val text = HtmlEntityDecoder.decode(v).trim().ifBlank { "♪" }
                timeMs.coerceAtLeast(0L) to text
            }.sortedBy { it.first }

            if (entries.isEmpty()) return null
            return entries.map { (ms, text) -> LyricLine(ms, text) }
        }

        internal fun scoreCandidate(candidate: GenieCandidate, query: LyricsQuery): Int {
            val candTitleNorm = MetadataCleaner.normalizeForMatch(MetadataCleaner.cleanTitle(candidate.title))
            val candTitleRawNorm = MetadataCleaner.normalizeForMatch(candidate.title)
            val candArtistNorm = MetadataCleaner.normalizeForMatch(candidate.artist)
            val candAlbumNorm = MetadataCleaner.normalizeForMatch(candidate.album)

            if (candTitleRawNorm.isEmpty()) return 0

            var score = 0
            val titleVariants = query.variants.titles.map { MetadataCleaner.normalizeForMatch(it) }.filter { it.isNotEmpty() }
            val titleMatched = when {
                titleVariants.any { it == candTitleNorm || it == candTitleRawNorm } -> {
                    score += 60
                    true
                }
                titleVariants.any { q -> isSafeSubstringMatch(q, candTitleNorm) } -> {
                    score += 42
                    true
                }
                else -> false
            }
            if (!titleMatched) return 0

            val artistVariants = query.variants.artists.map { MetadataCleaner.normalizeForMatch(it) }.filter { it.isNotEmpty() }
            if (artistVariants.isNotEmpty()) {
                if (candArtistNorm.isEmpty()) return 0
                when {
                    artistVariants.any { it == candArtistNorm } -> score += 35
                    artistVariants.any { q -> isSafeSubstringMatch(q, candArtistNorm, minLen = 2, minRatio = 0.35f) } -> score += 28
                    else -> return 0 // Strictly reject wrong artist!
                }
            } else if (score < 60) {
                return 0 // Without artist, require exact title match
            }

            val queryAlbumNorm = MetadataCleaner.normalizeForMatch(query.track.album)
            if (queryAlbumNorm.isNotEmpty() && candAlbumNorm.isNotEmpty() &&
                (candAlbumNorm == queryAlbumNorm || candAlbumNorm.contains(queryAlbumNorm) || queryAlbumNorm.contains(candAlbumNorm))
            ) {
                score += 10
            }

            // Penalize instrumental/MR/remix if user track didn't ask for it
            val queryLower = query.track.title.lowercase()
            val candLower = candidate.title.lowercase()
            if ((candLower.contains("inst.") || candLower.contains("(inst)") || candLower.contains("(mr)") || candLower.contains("instrumental")) &&
                !(queryLower.contains("inst") || queryLower.contains("mr"))
            ) {
                score -= 60
            }
            if (candLower.contains("remix") && !queryLower.contains("remix")) {
                score -= 25
            }

            return score
        }

        private fun isSafeSubstringMatch(
            queryNorm: String,
            candNorm: String,
            minLen: Int = 3,
            minRatio: Float = 0.55f
        ): Boolean {
            if (queryNorm.isEmpty() || candNorm.isEmpty()) return false
            val shorter = minOf(queryNorm.length, candNorm.length)
            val longer = maxOf(queryNorm.length, candNorm.length)
            if (shorter < minLen) return false
            val ratio = shorter.toFloat() / longer.toFloat()
            if (ratio < minRatio) return false
            return candNorm.contains(queryNorm) || queryNorm.contains(candNorm)
        }

        private fun stripTitleHtml(raw: String): String {
            return stripHtml(raw.replace(ICON_SPAN_REGEX, " "))
        }

        private fun stripHtml(raw: String): String {
            return HtmlEntityDecoder.decode(raw.replace(HTML_TAG_REGEX, " "))
                .replace(MULTI_SPACE, " ")
                .trim()
        }
    }
}
