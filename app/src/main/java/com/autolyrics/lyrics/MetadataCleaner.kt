package com.autolyrics.lyrics

data class QueryVariants(
    val titles: List<String>,
    val artists: List<String>
)

object MetadataCleaner {

    private val QUALITY_PATTERN = Regex(
        """\b(lossless|hi-?res|hires|flac|hi-?fi|hifi|dolby\s*atmos|spatial\s*audio|atmos|mqa)\b""",
        RegexOption.IGNORE_CASE
    )
    private val BITRATE_PATTERN = Regex("""\b\d{2,3}\s*kbps\b""", RegexOption.IGNORE_CASE)
    private val BIT_DEPTH_PATTERN = Regex("""\b\d{2}-?bit\b""", RegexOption.IGNORE_CASE)
    private val SAMPLE_RATE_PATTERN = Regex("""\b\d{2,3}(\.\d)?\s*khz\b""", RegexOption.IGNORE_CASE)
    private val TITLE_NOISE_BRACKET = Regex(
        """\s*[\(\[].*?\b(official|video|m/?v|lyric|lyrics|audio|visualizer|live|acoustic|remaster(?:ed)?|mono|stereo|explicit|clean|deluxe|bonus|radio\s*edit|single\s*ver(?:sion)?|ver(?:sion)?|inst\.?|instrumental|mr|off\s*vocal)\b.*?[\)\]]""",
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
    private val DUAL_NAME_PATTERN = Regex("""^(.+?)\s*[\(\[]([^\[\]\(\)]+)[\)\]]\s*$""")
    private val TRAILING_PAREN_PATTERN = Regex("""\s*[\(\[][^\)\]]+[\)\]]\s*$""")
    private val DASH_SUBTITLE_PATTERN = Regex("""\s+[-–—]\s+.*$""")
    private val MULTI_ARTIST_SPLIT = Regex("""\s*(?:,|&|•|·|\||(?:\s+[xX×]\s+)|(?:\s+feat\.?\s+)|(?:\s+ft\.?\s+))\s*""")
    private val MULTI_SPACE = Regex("""\s{2,}""")
    private val NON_ALNUM_KO = Regex("""[^\p{L}\p{N}]+""")
    private val HANGUL_REGEX = Regex("""[\uAC00-\uD7A3\u1100-\u11FF\u3130-\u318F]""")

    fun containsHangul(text: String): Boolean = HANGUL_REGEX.containsMatchIn(text)

    fun normalizeForMatch(text: String): String {
        return NON_ALNUM_KO.replace(text.lowercase(), "")
    }

    fun cleanArtist(raw: String): String {
        val primary = raw.split(Regex("""\s*[•·|]\s*""")).first().trim()
        val noDash = primary.split(Regex("""\s+[-–—]\s+""")).first().trim()
        val cleaned = removeQualityTags(noDash)
        return cleaned.ifBlank { raw.split(Regex("""\s*[•·|]\s*""")).first().trim() }
    }

    fun cleanTitle(raw: String): String {
        var s = raw.trim()
        s = s.replace(TITLE_NOISE_BRACKET, "")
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
        val rawFirst = rawArtist.split(MULTI_ARTIST_SPLIT).firstOrNull()?.let { removeQualityTags(it) }
        if (!rawFirst.isNullOrBlank()) {
            addArtistWithDualSplit(rawFirst, artistSet)
        }

        if (titleSet.isEmpty() && rawTitle.isNotBlank()) titleSet.add(rawTitle.trim())
        if (artistSet.isEmpty() && rawArtist.isNotBlank()) artistSet.add(rawArtist.trim())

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
            .trimEnd('-', '–', '—', ',', ';', ':', '•', '·', '(', '[')
            .trimStart('-', '–', '—', ',', ';', ':', '•', '·', ')', ']')
            .trim()
    }
}
