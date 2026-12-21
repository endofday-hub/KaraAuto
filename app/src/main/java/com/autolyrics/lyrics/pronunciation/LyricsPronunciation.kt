package com.autolyrics.lyrics.pronunciation

import android.content.Context
import com.autolyrics.lyrics.TranslationResult
import com.autolyrics.model.LyricLine

/**
 * Unified offline pronunciation engine supporting:
 * - `pron_ko` (한글 발음): Japanese (Kanji/Kana) & English -> Hangul; skips pure Korean lines.
 * - `pron_en` (영문 발음): Korean (Hangul) & Japanese (Kanji/Kana) -> Romanized English; skips pure English lines.
 *
 * Works per-segment so mixed K-pop / J-pop lines (e.g., "사랑해 Tonight", "愛してるよ Baby")
 * convert only the non-target script segments naturally.
 */
object LyricsPronunciation {

    const val MODE_OFF = "off"
    const val MODE_TRANSLATE = "translate"
    const val MODE_PRON_KO = "pron_ko"
    const val MODE_PRON_EN = "pron_en"

    private val HANGUL_CHAR = { ch: Char -> ch in '\uAC00'..'\uD7A3' || ch in '\u3130'..'\u318F' }
    private val JAPANESE_CHAR = { ch: Char ->
        ch in '\u3040'..'\u309F' || ch in '\u30A0'..'\u30FF' || ch in '\u4E00'..'\u9FFF'
    }
    private val LATIN_CHAR = { ch: Char -> ch in 'A'..'Z' || ch in 'a'..'z' }

    fun convertLines(
        context: Context?,
        lines: List<LyricLine>,
        mode: String
    ): TranslationResult? {
        if (lines.isEmpty()) return null
        if (mode != MODE_PRON_KO && mode != MODE_PRON_EN) return null

        val detected = detectPrimaryScript(lines)
        val keepEnglishAsIs = (mode == MODE_PRON_KO && detected == "ja")

        val converted = lines.map { line ->
            val raw = line.text.trim()
            if (raw.isBlank() || raw == "♪") {
                ""
            } else {
                val result = when (mode) {
                    MODE_PRON_KO -> toHangulPronunciation(raw, context, keepEnglishAsIs = keepEnglishAsIs)
                    MODE_PRON_EN -> toEnglishPronunciation(raw)
                    else -> ""
                }.trim()
                if (result.equals(raw, ignoreCase = true)) "" else result
            }
        }

        if (converted.all { it.isBlank() }) return null

        val label = if (mode == MODE_PRON_KO) "한글발음" else "영문발음"
        return TranslationResult(
            translatedLines = converted,
            detectedLanguage = detected,
            targetLanguage = label
        )
    }

    internal fun toHangulPronunciation(
        text: String,
        context: Context? = null,
        keepEnglishAsIs: Boolean = false
    ): String {
        val hasJapanese = text.any(JAPANESE_CHAR)
        val hasLatin = text.any(LATIN_CHAR)
        if (!hasJapanese && !hasLatin) return ""

        if (hasJapanese && !hasLatin) {
            return JapaneseTransliterator.toHangul(text)
        }
        if (hasLatin && !hasJapanese) {
            return if (keepEnglishAsIs) "" else EnglishToHangul.convert(text, context)
        }

        // Mixed line: convert Japanese to Hangul; keep English as-is inside Japanese songs
        val sb = StringBuilder()
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            when {
                JAPANESE_CHAR(ch) -> {
                    val start = i
                    while (i < text.length && (JAPANESE_CHAR(text[i]) || text[i] == 'ー')) i++
                    sb.append(JapaneseTransliterator.toHangul(text.substring(start, i)))
                }
                LATIN_CHAR(ch) -> {
                    val start = i
                    while (i < text.length && (LATIN_CHAR(text[i]) || text[i] == '\'')) i++
                    val segment = text.substring(start, i)
                    sb.append(if (keepEnglishAsIs) segment else EnglishToHangul.convert(segment, context))
                }
                else -> {
                    sb.append(ch)
                    i++
                }
            }
        }
        return sb.toString()
    }

    internal fun toEnglishPronunciation(text: String): String {
        val hasHangul = text.any(HANGUL_CHAR)
        val hasJapanese = text.any(JAPANESE_CHAR)
        if (!hasHangul && !hasJapanese) return ""

        val sb = StringBuilder()
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            when {
                HANGUL_CHAR(ch) -> {
                    val start = i
                    while (i < text.length && HANGUL_CHAR(text[i])) i++
                    sb.append(KoreanRomanizer.romanize(text.substring(start, i)))
                }
                JAPANESE_CHAR(ch) -> {
                    val start = i
                    while (i < text.length && (JAPANESE_CHAR(text[i]) || text[i] == 'ー')) i++
                    sb.append(JapaneseTransliterator.toRomaji(text.substring(start, i)))
                }
                else -> {
                    sb.append(ch)
                    i++
                }
            }
        }
        return sb.toString()
    }

    private fun detectPrimaryScript(lines: List<LyricLine>): String {
        var ko = 0
        var ja = 0
        var en = 0
        for (line in lines.take(25)) {
            for (ch in line.text) {
                when {
                    HANGUL_CHAR(ch) -> ko++
                    JAPANESE_CHAR(ch) -> ja++
                    LATIN_CHAR(ch) -> en++
                }
            }
        }
        return when {
            ja > 0 && ja >= ko && (ja * 3 >= en || ja >= 10) -> "ja"
            ko >= ja && ko >= en && ko > 0 -> "ko"
            en > 0 -> "en"
            else -> "auto"
        }
    }
}
