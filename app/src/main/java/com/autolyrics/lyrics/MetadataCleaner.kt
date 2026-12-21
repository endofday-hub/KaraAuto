package com.autolyrics.lyrics

data class QueryVariants(
    val titles: List<String>,
    val artists: List<String>
)

data class ResolvedTrack(
    val title: String,
    val artist: String
)

object MetadataCleaner {

    private val QUALITY_PATTERN = Regex(
        """\b(lossless|hi-?res|hires|flac|hi-?fi|hifi|dolby\s*atmos|spatial\s*audio|atmos|mqa|4k|hd|uhd)\b""",
        RegexOption.IGNORE_CASE
    )
    private val BITRATE_PATTERN = Regex("""\b\d{2,3}\s*kbps\b""", RegexOption.IGNORE_CASE)
    private val BIT_DEPTH_PATTERN = Regex("""\b\d{2}-?bit\b""", RegexOption.IGNORE_CASE)
    private val SAMPLE_RATE_PATTERN = Regex("""\b\d{2,3}(\.\d)?\s*khz\b""", RegexOption.IGNORE_CASE)
    private val TITLE_NOISE_BRACKET = Regex(
        """\s*[\(\[【][^\]\)】]*?\b(official|video|music\s*video|m/?v|lyric|lyrics|audio|visualizer|live|acoustic|remaster(?:ed)?|mono|stereo|explicit|clean|deluxe|bonus|radio\s*edit|single\s*ver(?:sion)?|ver(?:sion)?|inst\.?|instrumental|mr|off\s*vocal|special\s*clip|performance|color\s*coded|eng\s*sub|han/?rom/?eng|cc|sub)\b[^\]\)】]*?[\)\]】]""",
        RegexOption.IGNORE_CASE
    )
    private val TITLE_KO_NOISE_BRACKET = Regex(
        """\s*[\(\[【]\s*(?:가사|한글\s*자막|자막|뮤비|뮤직\s*비디오|라이브|공식|티저|클립|직캠)[^\]\)】]*[\)\]】]"""
    )
    private val TRAILING_PIPE_PATTERN = Regex("""\s*\|\s*.*$""")
    private val TRAILING_MV_PATTERN = Regex(
        """\s+(?:official\s+(?:music\s+)?(?:video|m/?v|audio|lyric\s*video|visualizer)|m/?v|music\s*video|lyric\s*video|lyrics)\s*$""",
        RegexOption.IGNORE_CASE
    )
    private val FEAT_BRACKET = Regex(
        """\s*[\(\[]\s*(?:feat\.?|ft\.?|with|prod\.?\s*(?:by)?)\s+[^\)\]]+[\)\]]""",
        RegexOption.IGNORE_CASE
    )
    private val FEAT_INLINE = Regex(
        """\s+(?:feat\.?|ft\.?)\s+.+$""",
        RegexOption.IGNORE_CASE
    )
    private val FROM_OST_BRACKET = Regex(
        """\s*[\(\[]\s*from\s+[^\)\]]+[\)\]]""",
        RegexOption.IGNORE_CASE
    )
    private val ALBUM_NOISE_BRACKET = Regex(
        """\s*[\(\[].*?\b(deluxe|remaster|expanded|bonus|anniversary|edition|explicit|single|ep)\b.*?[\)\]]""",
        RegexOption.IGNORE_CASE
    )
    private val TOPIC_SUFFIX = Regex("""\s*[-–—]\s*(?:topic|주제)\s*$""", RegexOption.IGNORE_CASE)
    private val DUAL_NAME_PATTERN = Regex("""^(.+?)\s*[\(\[]([^\[\]\(\)]+)[\)\]]\s*$""")
    private val TRAILING_PAREN_PATTERN = Regex("""\s*[\(\[][^\)\]]+[\)\]]\s*$""")
    private val DASH_SUBTITLE_PATTERN = Regex("""\s+[-–—]\s+.*$""")
    private val YT_QUOTE_TITLE_PATTERN = Regex("""^(.+?)\s+['"“‘『「]([^'"”’』」]+)['"”’』」](?:\s+.*)?$""")
    private val YT_CORNER_BRACKET_PATTERN = Regex("""^(.+?)\s*[「『]([^」』]+)[」』].*$""")
    private val YT_DASH_SPLIT = Regex("""\s+[-–—]\s+""")
    private val YT_UNDERSCORE_SPLIT = Regex("""\s+_\s+""")
    private val MULTI_ARTIST_SPLIT = Regex("""\s*(?:,|&|•|·|\||(?:\s+[xX×]\s+)|(?:\s+feat\.?\s+)|(?:\s+ft\.?\s+))\s*""")
    private val MULTI_SPACE = Regex("""\s{2,}""")
    private val NON_ALNUM_KO = Regex("""[^\p{L}\p{N}]+""")
    private val HANGUL_REGEX = Regex("""[\uAC00-\uD7A3\u1100-\u11FF\u3130-\u318F]""")

    private val NOISE_CHANNEL_KEYWORDS = listOf(
        "1thek", "원더케이", "stone music", "hybe labels", "smtown", "jyp entertainment",
        "yg entertainment", "starship", "mnet", "kbs ", "kbskpop", "sbs ", "mbc ", "jtbc",
        "dingo", "딩고", "genie music", "bugs", "melon", "vevo", "the first take",
        "it's live", "colors", "official", "lyrics", "lyric", "가사", "music video",
        "k-pop", "kpop", "entertainment", "records", "label", "music channel",
        "뮤직", "tv", "studio", "플리", "playlist", "차트", "노래"
    )

    private val YOUTUBE_PACKAGES = setOf(
        "com.google.android.youtube",
        "app.revanced.android.youtube",
        "app.revanced.android.apps.youtube.music",
        "app.rvx.android.youtube",
        "app.rvx.android.apps.youtube.music",
        "com.vanced.android.youtube",
        "com.vanced.android.apps.youtube.music"
    )

    fun isYouTubeVideoPackage(packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return false
        return packageName in YOUTUBE_PACKAGES ||
            packageName.contains("youtube", ignoreCase = true) ||
            packageName.contains("revanced", ignoreCase = true)
    }

    fun isNoiseChannel(rawArtist: String): Boolean {
        val lower = rawArtist.lowercase().trim()
        if (lower.isEmpty()) return true
        if (TOPIC_SUFFIX.containsMatchIn(rawArtist)) return false
        return NOISE_CHANNEL_KEYWORDS.any { lower.contains(it) }
    }

    fun containsHangul(text: String): Boolean = HANGUL_REGEX.containsMatchIn(text)

    fun normalizeForMatch(text: String): String {
        return NON_ALNUM_KO.replace(text.lowercase(), "")
    }

    /**
     * Resolves clean (title, artist) from raw player metadata.
     * For YouTube / ReVanced videos (or distributor channels like 1theK, Stone Music, HYBE LABELS),
     * splits patterns such as:
     *  - "아이유 - 밤편지 (Official MV) | 가사"
     *  - "[MV] IU(아이유) _ Through the Night(밤편지)"
     *  - "NewJeans (뉴진스) 'Ditto' Official MV"
     *  - "YOASOBI「夜に駆ける」Official Music Video"
     */
    fun resolveTrackPair(
        rawTitle: String,
        rawArtist: String,
        packageName: String? = null
    ): ResolvedTrack {
        val artistNoTopic = rawArtist.replace(TOPIC_SUFFIX, "").trim()
        val isYtSource = isYouTubeVideoPackage(packageName) &&
            !packageName.equals("com.google.android.apps.youtube.music", ignoreCase = true) &&
            !packageName.equals("app.revanced.android.apps.youtube.music", ignoreCase = true) &&
            !packageName.equals("app.rvx.android.apps.youtube.music", ignoreCase = true)
        val noisyChannel = isNoiseChannel(rawArtist)

        if (isYtSource || noisyChannel) {
            val ytCleanedTitle = stripYouTubeNoise(rawTitle)

            // 1) "Artist _ Title" (e.g. 1theK: "[MV] IU(아이유) _ Through the Night(밤편지)")
            val underParts = ytCleanedTitle.split(YT_UNDERSCORE_SPLIT, limit = 2)
            if (underParts.size == 2) {
                val parsedArtist = cleanArtist(underParts[0])
                val parsedTitle = cleanTitle(underParts[1])
                if (parsedArtist.isNotBlank() && parsedTitle.isNotBlank()) {
                    return ResolvedTrack(parsedTitle, parsedArtist)
                }
            }

            // 2) "Artist - Title" (e.g. "아이유 - 밤편지 (Official MV) | 가사")
            val dashParts = ytCleanedTitle.split(YT_DASH_SPLIT, limit = 2)
            if (dashParts.size == 2) {
                val parsedArtist = cleanArtist(dashParts[0])
                val parsedTitle = cleanTitle(stripQuotes(dashParts[1]))
                if (parsedArtist.isNotBlank() && parsedTitle.isNotBlank()) {
                    return ResolvedTrack(parsedTitle, parsedArtist)
                }
            }

            // 3) "Artist「Title」Official Music Video"
            val cornerMatch = YT_CORNER_BRACKET_PATTERN.matchEntire(ytCleanedTitle)
            if (cornerMatch != null) {
                val parsedArtist = cleanArtist(cornerMatch.groupValues[1])
                val parsedTitle = cleanTitle(cornerMatch.groupValues[2])
                if (parsedArtist.isNotBlank() && parsedTitle.isNotBlank()) {
                    return ResolvedTrack(parsedTitle, parsedArtist)
                }
            }

            // 4) "NewJeans (뉴진스) 'Ditto' Official MV"
            val quoteMatch = YT_QUOTE_TITLE_PATTERN.matchEntire(ytCleanedTitle)
            if (quoteMatch != null) {
                val parsedArtist = cleanArtist(quoteMatch.groupValues[1])
                val parsedTitle = cleanTitle(quoteMatch.groupValues[2])
                if (parsedArtist.isNotBlank() && parsedTitle.isNotBlank()) {
                    return ResolvedTrack(parsedTitle, parsedArtist)
                }
            }

            val fallbackTitle = cleanTitle(stripQuotes(ytCleanedTitle))
            val fallbackArtist = if (noisyChannel) "" else cleanArtist(artistNoTopic)
            return ResolvedTrack(fallbackTitle, fallbackArtist)
        }

        return ResolvedTrack(
            title = cleanTitle(rawTitle),
            artist = cleanArtist(artistNoTopic)
        )
    }

    fun cleanArtist(raw: String): String {
        val noTopic = raw.replace(TOPIC_SUFFIX, "").trim()
        val primary = noTopic.split(Regex("""\s*[•·|]\s*""")).first().trim()
        val noDash = primary.split(Regex("""\s+[-–—]\s+""")).first().trim()
        val cleaned = removeQualityTags(noDash)
        return cleaned.ifBlank { primary }
    }

    fun cleanTitle(raw: String): String {
        var s = stripYouTubeNoise(raw)
        s = s.replace(FEAT_BRACKET, "")
        s = s.replace(FROM_OST_BRACKET, "")
        s = removeQualityTags(s)
        return s.trim().ifBlank { raw.trim() }
    }

    fun cleanAlbum(raw: String): String {
        var s = raw.trim()
        s = removeQualityTags(s)
        s = s.replace(ALBUM_NOISE_BRACKET, "")
        return s.trim().ifBlank { raw.trim() }
    }

    private fun stripYouTubeNoise(raw: String): String {
        var s = raw.trim()
        s = s.replace(TRAILING_PIPE_PATTERN, "")
        s = s.replace(TITLE_NOISE_BRACKET, "")
        s = s.replace(TITLE_KO_NOISE_BRACKET, "")
        s = s.replace(TRAILING_MV_PATTERN, "")
        return s.trim()
    }

    private fun stripQuotes(s: String): String {
        val trimmed = s.trim()
        return if (trimmed.length >= 2 &&
            ((trimmed.first() == '\'' && trimmed.last() == '\'') ||
                (trimmed.first() == '"' && trimmed.last() == '"') ||
                (trimmed.first() == '“' && trimmed.last() == '”') ||
                (trimmed.first() == '‘' && trimmed.last() == '’'))
        ) {
            trimmed.substring(1, trimmed.length - 1).trim()
        } else {
            trimmed
        }
    }

    fun buildQueryVariants(rawTitle: String, rawArtist: String): QueryVariants {
        val titleSet = LinkedHashSet<String>()
        val artistSet = LinkedHashSet<String>()

        val baseTitle = cleanTitle(rawTitle)
        if (baseTitle.isNotBlank()) titleSet.add(baseTitle)

        val noFeatInline = removeQualityTags(baseTitle.replace(FEAT_INLINE, ""))
        if (noFeatInline.isNotBlank()) titleSet.add(noFeatInline)

        val noDashSubtitle = removeQualityTags(baseTitle.replace(DASH_SUBTITLE_PATTERN, ""))
        if (noDashSubtitle.isNotBlank()) titleSet.add(noDashSubtitle)

        val dualTitleMatch = DUAL_NAME_PATTERN.matchEntire(baseTitle)
        if (dualTitleMatch != null) {
            val main = removeQualityTags(dualTitleMatch.groupValues[1])
            val inner = removeQualityTags(dualTitleMatch.groupValues[2])
            if (main.isNotBlank()) titleSet.add(main)
            if (inner.isNotBlank() && !isNoiseDescriptor(inner)) titleSet.add(inner)
        } else {
            val noTrailingParen = removeQualityTags(baseTitle.replace(TRAILING_PAREN_PATTERN, ""))
            if (noTrailingParen.isNotBlank()) titleSet.add(noTrailingParen)
        }

        // Artist variants: handle "아이유(IU)", "방탄소년단 (BTS)", "IU, SUGA", "NewJeans & ..."
        val cleanedArtist = cleanArtist(rawArtist)
        if (cleanedArtist.isNotBlank()) {
            addArtistWithDualSplit(cleanedArtist, artistSet)
            for (part in cleanedArtist.split(MULTI_ARTIST_SPLIT)) {
                val trimmed = removeQualityTags(part)
                if (trimmed.isNotBlank()) {
                    addArtistWithDualSplit(trimmed, artistSet)
                }
            }
        }
        val rawFirst = rawArtist.replace(TOPIC_SUFFIX, "").split(MULTI_ARTIST_SPLIT).firstOrNull()?.let { removeQualityTags(it) }
        if (!rawFirst.isNullOrBlank()) {
            addArtistWithDualSplit(rawFirst, artistSet)
        }

        if (titleSet.isEmpty() && rawTitle.isNotBlank()) titleSet.add(rawTitle.trim())
        if (artistSet.isEmpty() && rawArtist.isNotBlank() && !isNoiseChannel(rawArtist)) {
            artistSet.add(rawArtist.replace(TOPIC_SUFFIX, "").trim())
        }

        return QueryVariants(
            titles = titleSet.take(4),
            artists = artistSet.take(4)
        )
    }

    private fun addArtistWithDualSplit(candidate: String, out: LinkedHashSet<String>) {
        val m = DUAL_NAME_PATTERN.matchEntire(candidate)
        if (m != null) {
            val left = removeQualityTags(m.groupValues[1])
            val right = removeQualityTags(m.groupValues[2])
            if (left.isNotBlank()) out.add(left)
            if (right.isNotBlank() && !isNoiseDescriptor(right)) out.add(right)
        }
        out.add(candidate)
    }

    private fun isNoiseDescriptor(s: String): Boolean {
        val lower = s.lowercase()
        return lower.startsWith("feat") ||
            lower.startsWith("ft.") ||
            lower.startsWith("prod") ||
            lower.startsWith("with ") ||
            lower.startsWith("from ") ||
            lower.contains("ver.") ||
            lower.contains("version") ||
            lower.contains("remaster") ||
            lower.contains("live") ||
            lower.contains("acoustic") ||
            lower.contains("inst") ||
            lower.contains("mr") ||
            lower == "ost"
    }

    private fun removeQualityTags(s: String): String {
        return s
            .replace(QUALITY_PATTERN, "")
            .replace(BITRATE_PATTERN, "")
            .replace(BIT_DEPTH_PATTERN, "")
            .replace(SAMPLE_RATE_PATTERN, "")
            .replace(MULTI_SPACE, " ")
            .trim()
            .trimEnd('-', '–', '—', ',', ';', ':', '•', '·', '(', '[', '_')
            .trimStart('-', '–', '—', ',', ';', ':', '•', '·', ')', ']', '_')
            .trim()
    }
}
