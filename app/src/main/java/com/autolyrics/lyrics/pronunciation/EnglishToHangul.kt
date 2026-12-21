package com.autolyrics.lyrics.pronunciation

import android.content.Context
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.util.zip.GZIPInputStream

/**
 * Offline English -> Hangul pronunciation converter backed by CMU Pronouncing Dictionary
 * (`assets/cmudict.dict.gz`, ~1MB) with a rule-based fallback for out-of-vocabulary words.
 */
object EnglishToHangul {

    @Volatile
    private var dictionary: HashMap<String, String>? = null

    private val WORD_REGEX = Regex("""[A-Za-z']+""")

    // Hangul jamo indices
    private const val CHO_G = 0
    private const val CHO_N = 2
    private const val CHO_D = 3
    private const val CHO_R = 5
    private const val CHO_M = 6
    private const val CHO_B = 7
    private const val CHO_S = 9
    private const val CHO_NG = 11 // ㅇ
    private const val CHO_J = 12
    private const val CHO_CH = 14
    private const val CHO_K = 15
    private const val CHO_T = 16
    private const val CHO_P = 17
    private const val CHO_H = 18

    private const val JUNG_A = 0
    private const val JUNG_AE = 1
    private const val JUNG_YA = 2
    private const val JUNG_EO = 4
    private const val JUNG_E = 5
    private const val JUNG_YEO = 6
    private const val JUNG_YE = 7
    private const val JUNG_O = 8
    private const val JUNG_WA = 9
    private const val JUNG_WE = 10
    private const val JUNG_YO = 12
    private const val JUNG_U = 13
    private const val JUNG_WO = 14
    private const val JUNG_WI = 16
    private const val JUNG_YU = 17
    private const val JUNG_EU = 18
    private const val JUNG_I = 20

    private const val JONG_NONE = 0
    private const val JONG_K = 1
    private const val JONG_N = 4
    private const val JONG_L = 8
    private const val JONG_M = 16
    private const val JONG_P = 17
    private const val JONG_NG = 21

    private val CONSONANTS = setOf(
        "B", "CH", "D", "DH", "F", "G", "HH", "JH", "K", "L",
        "M", "N", "NG", "P", "R", "S", "SH", "T", "TH", "V", "W", "Y", "Z", "ZH"
    )

    private val COMMON_OVERRIDES = mapOf(
        "the" to "더",
        "to" to "투",
        "of" to "오브",
        "i'm" to "아임",
        "you're" to "유어",
        "we're" to "위어",
        "it's" to "잇츠",
        "don't" to "돈트",
        "can't" to "캔트",
        "won't" to "원트",
        "i'll" to "아일",
        "gonna" to "거너",
        "wanna" to "워너",
        "gotta" to "가타",
        "yeah" to "예",
        "ooh" to "우",
        "oh" to "오",
        "hey" to "헤이",
        "bye" to "바이",
        "love" to "러브",
        "night" to "나이트",
        "tonight" to "투나잇",
        "world" to "월드",
        "heart" to "하트",
        "feel" to "필",
        "baby" to "베이비",
        "beautiful" to "뷰티풀"
    )

    fun ensureLoaded(context: Context) {
        if (dictionary != null) return
        synchronized(this) {
            if (dictionary != null) return
            try {
                context.assets.open("cmudict.dict.gz").use { raw ->
                    GZIPInputStream(raw).use { gz ->
                        dictionary = loadFromStream(gz)
                    }
                }
            } catch (_: Exception) {
                dictionary = HashMap()
            }
        }
    }

    internal fun loadFromStream(input: InputStream): HashMap<String, String> {
        val map = HashMap<String, String>(130_000)
        BufferedReader(InputStreamReader(input, Charsets.UTF_8)).useLines { lines ->
            for (line in lines) {
                if (line.isEmpty() || line.startsWith(";;;")) continue
                val spaceIdx = line.indexOf(' ')
                if (spaceIdx <= 0) continue
                val rawWord = line.substring(0, spaceIdx)
                // Skip alternate pronunciation entries like "HELLO(2)"
                if (rawWord.contains('(')) continue
                val key = rawWord.lowercase()
                val rest = line.substring(spaceIdx + 1)
                val commentIdx = rest.indexOf('#')
                val phonemes = if (commentIdx >= 0) rest.substring(0, commentIdx).trim() else rest.trim()
                if (phonemes.isNotEmpty() && !map.containsKey(key)) {
                    map[key] = phonemes
                }
            }
        }
        return map
    }

    fun convert(text: String, context: Context? = null): String {
        if (context != null) ensureLoaded(context)
        val dict = dictionary
        return WORD_REGEX.replace(text) { match ->
            val word = match.value
            val lower = word.lowercase().trim('\'')
            if (lower.isEmpty()) return@replace word
            COMMON_OVERRIDES[lower]?.let { return@replace it }
            val fullLower = word.lowercase()
            COMMON_OVERRIDES[fullLower]?.let { return@replace it }

            val arpabet = dict?.get(fullLower) ?: dict?.get(lower)
            if (arpabet != null) {
                arpabetToHangul(arpabet)
            } else {
                fallbackWordToHangul(lower)
            }
        }
    }

    internal fun arpabetToHangul(arpabet: String): String {
        val tokens = arpabet.trim().split(Regex("""\s+""")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return ""

        val out = StringBuilder()
        var i = 0
        while (i < tokens.size) {
            val raw = tokens[i]
            val phone = stripStress(raw)

            if (phone in CONSONANTS) {
                // Handle consonant + Y + vowel palatal/y-glide (e.g. B Y UW -> 뷰, N Y UW -> 뉴)
                if (i + 2 < tokens.size && stripStress(tokens[i + 1]) == "Y" && stripStress(tokens[i + 2]) !in CONSONANTS) {
                    val cho = consonantToCho(phone)
                    val yJung = yVowelToJung(tokens[i + 2])
                    if (yJung != null) {
                        out.append(compose(cho, yJung, JONG_NONE))
                        i += 3
                        i = consumeCoda(tokens, i, out)
                        continue
                    }
                }

                // Handle consonant + W + vowel (e.g. K W IH -> 퀴)
                if (i + 2 < tokens.size && stripStress(tokens[i + 1]) == "W" && stripStress(tokens[i + 2]) !in CONSONANTS) {
                    val cho = consonantToCho(phone)
                    val wJung = wVowelToJung(tokens[i + 2])
                    if (wJung != null) {
                        out.append(compose(cho, wJung, JONG_NONE))
                        i += 3
                        i = consumeCoda(tokens, i, out)
                        continue
                    }
                }

                // Standard C + V
                if (i + 1 < tokens.size && stripStress(tokens[i + 1]) !in CONSONANTS) {
                    val cho = consonantToCho(phone)
                    val vowelRaw = tokens[i + 1]
                    val vowel = stripStress(vowelRaw)
                    if (vowel == "AY") {
                        out.append(compose(cho, JUNG_A, JONG_NONE))
                        out.append(compose(CHO_NG, JUNG_I, JONG_NONE))
                    } else if (vowel == "EY") {
                        out.append(compose(cho, JUNG_E, JONG_NONE))
                        out.append(compose(CHO_NG, JUNG_I, JONG_NONE))
                    } else if (vowel == "OY") {
                        out.append(compose(cho, JUNG_O, JONG_NONE))
                        out.append(compose(CHO_NG, JUNG_I, JONG_NONE))
                    } else if (vowel == "AW") {
                        out.append(compose(cho, JUNG_A, JONG_NONE))
                        out.append(compose(CHO_NG, JUNG_U, JONG_NONE))
                    } else if (vowel == "OW") {
                        out.append(compose(cho, JUNG_O, JONG_NONE))
                        if (i + 2 < tokens.size && stripStress(tokens[i + 2]) == "L") {
                            // e.g. cold -> 콜드
                        }
                    } else {
                        out.append(compose(cho, vowelToJung(vowelRaw), JONG_NONE))
                    }
                    i += 2
                    // Attach 'L' batchim for ER unless the very next consonant is already 'L' (e.g. "world")
                    val nextCons = tokens.getOrNull(i)?.let { stripStress(it) }
                    if (vowel == "ER" && nextCons != "L" && (nextCons == null || nextCons in CONSONANTS)) {
                        attachBatchim(out, JONG_L)
                    }
                    i = consumeCoda(tokens, i, out)
                    continue
                }

                // Standalone consonant (cluster or trailing)
                val standalone = standaloneConsonantToHangul(phone, i == tokens.lastIndex)
                out.append(standalone)
                i++
            } else {
                // Vowel without leading consonant
                when (phone) {
                    "AY" -> {
                        out.append(compose(CHO_NG, JUNG_A, JONG_NONE))
                        out.append(compose(CHO_NG, JUNG_I, JONG_NONE))
                    }
                    "EY" -> {
                        out.append(compose(CHO_NG, JUNG_E, JONG_NONE))
                        out.append(compose(CHO_NG, JUNG_I, JONG_NONE))
                    }
                    "OY" -> {
                        out.append(compose(CHO_NG, JUNG_O, JONG_NONE))
                        out.append(compose(CHO_NG, JUNG_I, JONG_NONE))
                    }
                    "AW" -> {
                        out.append(compose(CHO_NG, JUNG_A, JONG_NONE))
                        out.append(compose(CHO_NG, JUNG_U, JONG_NONE))
                    }
                    else -> {
                        out.append(compose(CHO_NG, vowelToJung(raw), JONG_NONE))
                        val nextCons = tokens.getOrNull(i + 1)?.let { stripStress(it) }
                        if (phone == "ER" && nextCons != "L" && (nextCons == null || nextCons in CONSONANTS)) {
                            attachBatchim(out, JONG_L)
                        }
                    }
                }
                i++
                i = consumeCoda(tokens, i, out)
            }
        }
        return out.toString()
    }

    private fun consumeCoda(tokens: List<String>, startIdx: Int, out: StringBuilder): Int {
        var i = startIdx
        if (i >= tokens.size) return i
        val nextPhone = stripStress(tokens[i])
        val afterIsVowel = i + 1 < tokens.size && stripStress(tokens[i + 1]) !in CONSONANTS
        if (afterIsVowel) return i

        val jong = when (nextPhone) {
            "N" -> JONG_N
            "M" -> JONG_M
            "NG" -> JONG_NG
            "L" -> JONG_L
            "K" -> if (i == tokens.lastIndex) JONG_K else JONG_NONE
            "P" -> if (i == tokens.lastIndex && out.isNotEmpty() && hasOpenLast(out)) JONG_P else JONG_NONE
            else -> JONG_NONE
        }
        if (jong != JONG_NONE && attachBatchim(out, jong)) {
            i++
        }
        return i
    }

    private fun stripStress(token: String): String {
        return if (token.isNotEmpty() && token.last().isDigit()) token.dropLast(1) else token
    }

    private fun vowelToJung(raw: String): Int {
        val phone = stripStress(raw)
        val stress = raw.lastOrNull()?.takeIf { it.isDigit() }?.digitToInt() ?: 1
        return when (phone) {
            "AA" -> JUNG_A
            "AE" -> JUNG_AE
            "AH" -> if (stress == 0) JUNG_EO else JUNG_EO
            "AO" -> JUNG_O
            "EH" -> JUNG_E
            "ER" -> JUNG_EO
            "IH" -> JUNG_I
            "IY" -> JUNG_I
            "OW" -> JUNG_O
            "UH" -> JUNG_U
            "UW" -> JUNG_U
            else -> JUNG_EO
        }
    }

    private fun yVowelToJung(raw: String): Int? {
        return when (stripStress(raw)) {
            "AA", "AH" -> JUNG_YA
            "AE" -> JUNG_YE
            "AO", "OW" -> JUNG_YO
            "EH" -> JUNG_YE
            "ER" -> JUNG_YEO
            "UH", "UW" -> JUNG_YU
            "IH", "IY" -> JUNG_I
            else -> null
        }
    }

    private fun wVowelToJung(raw: String): Int? {
        return when (stripStress(raw)) {
            "AA", "AH" -> JUNG_WA
            "AE", "EH", "EY" -> JUNG_WE
            "AO", "OW" -> JUNG_WO
            "IH", "IY" -> JUNG_WI
            "UH", "UW" -> JUNG_U
            else -> null
        }
    }

    private fun consonantToCho(phone: String): Int = when (phone) {
        "B", "V" -> CHO_B
        "P", "F" -> CHO_P
        "D", "DH" -> CHO_D
        "T", "TH" -> CHO_T
        "G" -> CHO_G
        "K" -> CHO_K
        "S", "SH" -> CHO_S
        "Z", "ZH" -> CHO_J
        "CH" -> CHO_CH
        "JH" -> CHO_J
        "HH" -> CHO_H
        "M" -> CHO_M
        "N" -> CHO_N
        "NG" -> CHO_NG
        "L", "R" -> CHO_R
        "W", "Y" -> CHO_NG
        else -> CHO_NG
    }

    private fun standaloneConsonantToHangul(phone: String, isWordEnd: Boolean): String = when (phone) {
        "B", "V" -> "브"
        "P", "F" -> "프"
        "D", "DH" -> "드"
        "T", "TH" -> "트"
        "G" -> "그"
        "K" -> "크"
        "S" -> "스"
        "Z" -> "즈"
        "SH" -> if (isWordEnd) "시" else "슈"
        "ZH" -> if (isWordEnd) "지" else "즈"
        "CH" -> if (isWordEnd) "치" else "츠"
        "JH" -> if (isWordEnd) "지" else "즈"
        "HH" -> "흐"
        "M" -> "음"
        "N" -> "은"
        "NG" -> "응"
        "L" -> "을"
        "R" -> if (isWordEnd) "어" else "르"
        "W" -> "우"
        "Y" -> "이"
        else -> ""
    }

    private fun hasOpenLast(sb: StringBuilder): Boolean {
        val last = sb[sb.length - 1]
        return last in '\uAC00'..'\uD7A3' && (last.code - 0xAC00) % 28 == 0
    }

    private fun attachBatchim(sb: StringBuilder, jong: Int): Boolean {
        if (sb.isEmpty()) return false
        val last = sb[sb.length - 1]
        if (last !in '\uAC00'..'\uD7A3') return false
        val code = last.code - 0xAC00
        if (code % 28 != 0) return false
        sb.setCharAt(sb.length - 1, (0xAC00 + code + jong).toChar())
        return true
    }

    private fun compose(cho: Int, jung: Int, jong: Int): Char {
        return (0xAC00 + cho * 588 + jung * 28 + jong).toChar()
    }

    private fun fallbackWordToHangul(word: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < word.length) {
            val ch = word[i]
            val next = word.getOrNull(i + 1)
            when (ch) {
                'a' -> sb.append('아')
                'e' -> if (i != word.lastIndex) sb.append('에')
                'i' -> sb.append('이')
                'o' -> sb.append('오')
                'u' -> sb.append('우')
                'y' -> sb.append('이')
                's' -> if (next == 'h') { sb.append("시"); i++ } else sb.append('스')
                'c' -> if (next == 'h') { sb.append("치"); i++ } else sb.append('크')
                't' -> if (next == 'h') { sb.append("스"); i++ } else sb.append('트')
                'p' -> if (next == 'h') { sb.append("프"); i++ } else sb.append('프')
                'b', 'v' -> sb.append('브')
                'd' -> sb.append('드')
                'f' -> sb.append('프')
                'g', 'k', 'q', 'x' -> sb.append('크')
                'h' -> sb.append('흐')
                'j' -> sb.append('즈')
                'l', 'r' -> sb.append('르')
                'm' -> if (!attachBatchim(sb, JONG_M)) sb.append('음')
                'n' -> if (!attachBatchim(sb, JONG_N)) sb.append('은')
                'w' -> sb.append('우')
                'z' -> sb.append('즈')
                else -> sb.append(ch)
            }
            i++
        }
        return sb.toString()
    }
}
