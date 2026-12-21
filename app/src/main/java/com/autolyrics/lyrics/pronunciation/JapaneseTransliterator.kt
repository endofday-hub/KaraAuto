package com.autolyrics.lyrics.pronunciation

import com.atilika.kuromoji.ipadic.Tokenizer

/**
 * Offline Japanese (Kanji + Hiragana + Katakana) transliterator using Kuromoji IPADIC.
 * Converts Japanese lyrics into either Hangul pronunciation or Hepburn Romaji.
 */
object JapaneseTransliterator {

    @Volatile
    private var tokenizerInstance: Tokenizer? = null

    private fun getTokenizer(): Tokenizer? {
        val existing = tokenizerInstance
        if (existing != null) return existing
        return synchronized(this) {
            tokenizerInstance ?: try {
                Tokenizer().also { tokenizerInstance = it }
            } catch (_: Throwable) {
                null
            }
        }
    }

    fun toHangul(text: String): String {
        val katakana = toKatakanaReading(text)
        return katakanaToHangul(katakana)
    }

    fun toRomaji(text: String): String {
        val katakana = toKatakanaReading(text)
        return katakanaToRomaji(katakana)
    }

    fun containsJapanese(text: String): Boolean {
        return text.any { ch ->
            ch in '\u3040'..'\u309F' || // Hiragana
                ch in '\u30A0'..'\u30FF' || // Katakana
                ch in '\u4E00'..'\u9FFF'    // CJK Unified Ideographs (Kanji)
        }
    }

    private fun toKatakanaReading(text: String): String {
        val tokenizer = getTokenizer() ?: return hiraganaToKatakana(text)
        val tokens = try {
            tokenizer.tokenize(text)
        } catch (_: Throwable) {
            return hiraganaToKatakana(text)
        }
        val sb = StringBuilder()
        for (token in tokens) {
            val reading = token.reading
            val surface = token.surface
            if (!reading.isNullOrBlank() && reading != "*") {
                sb.append(reading)
            } else {
                sb.append(hiraganaToKatakana(surface))
            }
        }
        return sb.toString()
    }

    internal fun hiraganaToKatakana(text: String): String {
        val sb = StringBuilder(text.length)
        for (ch in text) {
            if (ch in '\u3041'..'\u3096') {
                sb.append((ch.code + 0x60).toChar())
            } else {
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    private val KATA_DIGRAPH_HANGUL = mapOf(
        "キャ" to "캬", "キュ" to "큐", "キョ" to "쿄",
        "ギャ" to "갸", "ギュ" to "규", "ギョ" to "교",
        "シャ" to "샤", "シュ" to "슈", "ショ" to "쇼", "シェ" to "셰",
        "ジャ" to "자", "ジュ" to "주", "ジョ" to "조", "ジェ" to "제",
        "チャ" to "차", "チュ" to "추", "チョ" to "초", "チェ" to "체",
        "ニャ" to "냐", "ニュ" to "뉴", "ニョ" to "뇨",
        "ヒャ" to "햐", "ヒュ" to "휴", "ヒョ" to "효",
        "ビャ" to "뱌", "ビュ" to "뷰", "ビョ" to "뵤",
        "ピャ" to "퍄", "ピュ" to "퓨", "ピョ" to "표",
        "ミャ" to "먀", "ミュ" to "뮤", "ミョ" to "묘",
        "リャ" to "랴", "リュ" to "류", "リョ" to "료",
        "ファ" to "파", "フィ" to "피", "フェ" to "페", "フォ" to "포", "フュ" to "퓨",
        "ヴァ" to "바", "ヴィ" to "비", "ヴ" to "부", "ヴェ" to "베", "ヴォ" to "보",
        "ティ" to "티", "ディ" to "디", "トゥ" to "투", "ドゥ" to "두",
        "ウィ" to "위", "ウェ" to "웨", "ウォ" to "워",
        "ツァ" to "차", "ツィ" to "치", "ツェ" to "체", "ツォ" to "초",
        "ヂャ" to "자", "ヂュ" to "주", "ヂョ" to "조"
    )

    private val KATA_SINGLE_HANGUL = mapOf(
        'ア' to "아", 'イ' to "이", 'ウ' to "우", 'エ' to "에", 'オ' to "오",
        'ァ' to "아", 'ィ' to "이", 'ゥ' to "우", 'ェ' to "에", 'ォ' to "오",
        'カ' to "카", 'キ' to "키", 'ク' to "쿠", 'ケ' to "케", 'コ' to "코",
        'ガ' to "가", 'ギ' to "기", 'グ' to "구", 'ゲ' to "게", 'ゴ' to "고",
        'サ' to "사", 'シ' to "시", 'ス' to "스", 'セ' to "세", 'ソ' to "소",
        'ザ' to "자", 'ジ' to "지", 'ズ' to "즈", 'ゼ' to "제", 'ゾ' to "조",
        'タ' to "타", 'チ' to "치", 'ツ' to "츠", 'テ' to "테", 'ト' to "토",
        'ダ' to "다", 'ヂ' to "지", 'ヅ' to "즈", 'デ' to "데", 'ド' to "도",
        'ナ' to "나", 'ニ' to "니", 'ヌ' to "누", 'ネ' to "네", 'ノ' to "노",
        'ハ' to "하", 'ヒ' to "히", 'フ' to "후", 'ヘ' to "헤", 'ホ' to "호",
        'バ' to "바", 'ビ' to "비", 'ブ' to "부", 'ベ' to "베", 'ボ' to "보",
        'パ' to "파", 'ピ' to "피", 'プ' to "푸", 'ペ' to "페", 'ポ' to "포",
        'マ' to "마", 'ミ' to "미", 'ム' to "무", 'メ' to "메", 'モ' to "모",
        'ヤ' to "야", 'ユ' to "유", 'ヨ' to "요",
        'ャ' to "야", 'ュ' to "유", 'ョ' to "요",
        'ラ' to "라", 'リ' to "리", 'ル' to "루", 'レ' to "레", 'ロ' to "로",
        'ワ' to "와", 'ヲ' to "오", 'ン' to "응", 'ヴ' to "부",
        'ヵ' to "카", 'ヶ' to "케"
    )

    private val KATA_DIGRAPH_ROMAJI = mapOf(
        "キャ" to "kya", "キュ" to "kyu", "キョ" to "kyo",
        "ギャ" to "gya", "ギュ" to "gyu", "ギョ" to "gyo",
        "シャ" to "sha", "シュ" to "shu", "ショ" to "sho", "シェ" to "she",
        "ジャ" to "ja", "ジュ" to "ju", "ジョ" to "jo", "ジェ" to "je",
        "チャ" to "cha", "チュ" to "chu", "チョ" to "cho", "チェ" to "che",
        "ニャ" to "nya", "ニュ" to "nyu", "ニョ" to "nyo",
        "ヒャ" to "hya", "ヒュ" to "hyu", "ヒョ" to "hyo",
        "ビャ" to "bya", "ビュ" to "byu", "ビョ" to "byo",
        "ピャ" to "pya", "ピュ" to "pyu", "ピョ" to "pyo",
        "ミャ" to "mya", "ミュ" to "myu", "ミョ" to "myo",
        "リャ" to "rya", "リュ" to "ryu", "リョ" to "ryo",
        "ファ" to "fa", "フィ" to "fi", "フェ" to "fe", "フォ" to "fo", "フュ" to "fyu",
        "ヴァ" to "va", "ヴィ" to "vi", "ヴェ" to "ve", "ヴォ" to "vo",
        "ティ" to "ti", "ディ" to "di", "トゥ" to "tu", "ドゥ" to "du",
        "ウィ" to "wi", "ウェ" to "we", "ウォ" to "wo",
        "ツァ" to "tsa", "ツィ" to "tsi", "ツェ" to "tse", "ツォ" to "tso",
        "ヂャ" to "ja", "ヂュ" to "ju", "ヂョ" to "jo"
    )

    private val KATA_SINGLE_ROMAJI = mapOf(
        'ア' to "a", 'イ' to "i", 'ウ' to "u", 'エ' to "e", 'オ' to "o",
        'ァ' to "a", 'ィ' to "i", 'ゥ' to "u", 'ェ' to "e", 'ォ' to "o",
        'カ' to "ka", 'キ' to "ki", 'ク' to "ku", 'ケ' to "ke", 'コ' to "ko",
        'ガ' to "ga", 'ギ' to "gi", 'グ' to "gu", 'ゲ' to "ge", 'ゴ' to "go",
        'サ' to "sa", 'シ' to "shi", 'ス' to "su", 'セ' to "se", 'ソ' to "so",
        'ザ' to "za", 'ジ' to "ji", 'ズ' to "zu", 'ゼ' to "ze", 'ゾ' to "zo",
        'タ' to "ta", 'チ' to "chi", 'ツ' to "tsu", 'テ' to "te", 'ト' to "to",
        'ダ' to "da", 'ヂ' to "ji", 'ヅ' to "zu", 'デ' to "de", 'ド' to "do",
        'ナ' to "na", 'ニ' to "ni", 'ヌ' to "nu", 'ネ' to "ne", 'ノ' to "no",
        'ハ' to "ha", 'ヒ' to "hi", 'フ' to "fu", 'ヘ' to "he", 'ホ' to "ho",
        'バ' to "ba", 'ビ' to "bi", 'ブ' to "bu", 'ベ' to "be", 'ボ' to "bo",
        'パ' to "pa", 'ピ' to "pi", 'プ' to "pu", 'ペ' to "pe", 'ポ' to "po",
        'マ' to "ma", 'ミ' to "mi", 'ム' to "mu", 'メ' to "me", 'モ' to "mo",
        'ヤ' to "ya", 'ユ' to "yu", 'ヨ' to "yo",
        'ャ' to "ya", 'ュ' to "yu", 'ョ' to "yo",
        'ラ' to "ra", 'リ' to "ri", 'ル' to "ru", 'レ' to "re", 'ロ' to "ro",
        'ワ' to "wa", 'ヲ' to "o", 'ン' to "n", 'ヴ' to "vu",
        'ヵ' to "ka", 'ヶ' to "ke"
    )

    internal fun katakanaToHangul(input: String): String {
        val text = hiraganaToKatakana(input)
        val out = StringBuilder()
        var i = 0
        while (i < text.length) {
            val ch = text[i]

            // Sokuon (small ッ): attach ㅅ batchim to previous Hangul syllable if open
            if (ch == 'ッ') {
                appendBatchimIfOpen(out, 19) // ㅅ
                i++
                continue
            }

            // Long vowel mark (ー) — keep output crisp without stray hyphen
            if (ch == 'ー') {
                i++
                continue
            }

            // Moraic nasal (ン): attach ㄴ/ㅁ/ㅇ batchim to previous open Hangul syllable
            if (ch == 'ン') {
                val next = text.getOrNull(i + 1)
                val jongIdx = when (next) {
                    'バ', 'ビ', 'ブ', 'ベ', 'ボ', 'パ', 'ピ', 'プ', 'ペ', 'ポ', 'マ', 'ミ', 'ム', 'メ', 'モ' -> 16 // ㅁ
                    'カ', 'キ', 'ク', 'ケ', 'コ', 'ガ', 'ギ', 'グ', 'ゲ', 'ゴ' -> 21 // ㅇ
                    null, ' ', '　', ',', '.', '!', '?', '、', '。' -> 4 // ㄴ (or natural Korean lyric ending)
                    else -> 4 // ㄴ
                }
                if (!appendBatchimIfOpen(out, jongIdx)) {
                    out.append("응")
                }
                i++
                continue
            }

            // Digraph check
            if (i + 1 < text.length) {
                val pair = text.substring(i, i + 2)
                val mapped = KATA_DIGRAPH_HANGUL[pair]
                if (mapped != null) {
                    out.append(mapped)
                    i += 2
                    continue
                }
            }

            val single = KATA_SINGLE_HANGUL[ch]
            if (single != null) {
                out.append(single)
            } else {
                out.append(ch)
            }
            i++
        }
        return out.toString()
    }

    internal fun katakanaToRomaji(input: String): String {
        val text = hiraganaToKatakana(input)
        val out = StringBuilder()
        var i = 0
        var geminate = false
        while (i < text.length) {
            val ch = text[i]

            if (ch == 'ッ') {
                geminate = true
                i++
                continue
            }

            if (ch == 'ー') {
                // Repeat last vowel for readability if available
                val last = out.lastOrNull()
                if (last != null && last in "aeiou") {
                    out.append(last)
                }
                i++
                continue
            }

            var chunk: String? = null
            var step = 1
            if (i + 1 < text.length) {
                val pair = text.substring(i, i + 2)
                val dig = KATA_DIGRAPH_ROMAJI[pair]
                if (dig != null) {
                    chunk = dig
                    step = 2
                }
            }
            if (chunk == null) {
                chunk = KATA_SINGLE_ROMAJI[ch]
            }

            if (chunk != null) {
                if (geminate && chunk.isNotEmpty() && chunk[0] !in "aeiou") {
                    val doubleChar = if (chunk.startsWith("ch")) "t" else chunk[0].toString()
                    out.append(doubleChar)
                }
                geminate = false
                out.append(chunk)
            } else {
                geminate = false
                out.append(ch)
            }
            i += step
        }
        return out.toString()
    }

    private fun appendBatchimIfOpen(sb: StringBuilder, jongIdx: Int): Boolean {
        if (sb.isEmpty()) return false
        val last = sb[sb.length - 1]
        if (last !in '\uAC00'..'\uD7A3') return false
        val code = last.code - 0xAC00
        val currentJong = code % 28
        if (currentJong != 0) return false
        val updated = (0xAC00 + code + jongIdx).toChar()
        sb.setCharAt(sb.length - 1, updated)
        return true
    }
}
