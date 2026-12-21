package com.autolyrics.lyrics.pronunciation

/**
 * Converts Korean Hangul text into natural Revised Romanization (with common spoken
 * phonological rules: liaison, palatalization, nasalization, liquid assimilation, aspiration).
 */
object KoreanRomanizer {

    private val CHO_ROMAN = arrayOf(
        "g", "kk", "n", "d", "tt", "r", "m", "b", "pp", "s",
        "ss", "", "j", "jj", "ch", "k", "t", "p", "h"
    )
    private val JUNG_ROMAN = arrayOf(
        "a", "ae", "ya", "yae", "eo", "e", "yeo", "ye", "o", "wa",
        "wae", "oe", "yo", "u", "wo", "we", "wi", "yu", "eu", "ui", "i"
    )
    private val JONG_ROMAN = arrayOf(
        "", "k", "k", "k", "n", "n", "n", "t", "l", "k",
        "m", "p", "l", "l", "p", "l", "m", "p", "p", "t",
        "t", "ng", "t", "t", "k", "t", "p", "t"
    )

    // Mapping jongseong index (1..27) -> representative choseong index for liaison
    private val JONG_TO_CHO = mapOf(
        1 to 0,   // ㄱ -> ㄱ
        2 to 1,   // ㄲ -> ㄲ
        4 to 2,   // ㄴ -> ㄴ
        7 to 3,   // ㄷ -> ㄷ
        8 to 5,   // ㄹ -> ㄹ
        16 to 6,  // ㅁ -> ㅁ
        17 to 7,  // ㅂ -> ㅂ
        19 to 9,  // ㅅ -> ㅅ
        20 to 10, // ㅆ -> ㅆ
        22 to 12, // ㅈ -> ㅈ
        23 to 14, // ㅊ -> ㅊ
        24 to 15, // ㅋ -> ㅋ
        25 to 16, // ㅌ -> ㅌ
        26 to 17, // ㅍ -> ㅍ
        27 to 18  // ㅎ -> ㅎ
    )

    // Double jongseong split: (jongIndex) -> Pair(stayJong, carryCho)
    private val DOUBLE_JONG_SPLIT = mapOf(
        3 to (1 to 9),    // ㄳ -> ㄱ, ㅅ
        5 to (4 to 12),   // ㄵ -> ㄴ, ㅈ
        6 to (4 to 18),   // ㄶ -> ㄴ, ㅎ
        9 to (8 to 0),    // ㄺ -> ㄹ, ㄱ
        10 to (8 to 6),   // ㄻ -> ㄹ, ㅁ
        11 to (8 to 7),   // ㄼ -> ㄹ, ㅂ
        12 to (8 to 9),   // ㄽ -> ㄹ, ㅅ
        13 to (8 to 16),  // ㄾ -> ㄹ, ㅌ
        14 to (8 to 17),  // ㄿ -> ㄹ, ㅍ
        15 to (8 to 18),  // ㅀ -> ㄹ, ㅎ
        18 to (17 to 9)   // ㅄ -> ㅂ, ㅅ
    )

    // Neutralized jongseong representative sound (1=ㄱ, 4=ㄴ, 7=ㄷ, 8=ㄹ, 16=ㅁ, 17=ㅂ, 21=ㅇ)
    private fun neutralizeJong(jong: Int): Int = when (jong) {
        1, 2, 3, 24 -> 1
        4, 5, 6 -> 4
        7, 19, 20, 22, 23, 25, 27 -> 7
        8, 9, 12, 13, 15 -> 8
        10, 16 -> 16
        11, 14, 17, 18, 26 -> 17
        21 -> 21
        else -> 0
    }

    private data class Syllable(var cho: Int, var jung: Int, var jong: Int)

    private fun isHangulSyllable(ch: Char): Boolean = ch in '\uAC00'..'\uD7A3'

    fun romanize(text: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < text.length) {
            if (isHangulSyllable(text[i])) {
                val start = i
                while (i < text.length && isHangulSyllable(text[i])) i++
                out.append(romanizeWord(text.substring(start, i)))
            } else {
                out.append(text[i])
                i++
            }
        }
        return out.toString()
    }

    private fun romanizeWord(word: String): String {
        val syllables = word.map { ch ->
            val code = ch.code - 0xAC00
            Syllable(
                cho = code / 588,
                jung = (code % 588) / 28,
                jong = code % 28
            )
        }.toMutableList()

        // Apply adjacent phonological rules
        for (i in 0 until syllables.size - 1) {
            val cur = syllables[i]
            val next = syllables[i + 1]
            if (cur.jong == 0) continue

            // 1. Aspiration with ㅎ (좋다 -> 조타, 축하 -> 추카, 많아 -> 마나)
            if (cur.jong == 27 || cur.jong == 6 || cur.jong == 15) {
                val aspirated = when (next.cho) {
                    0 -> 15 // ㄱ -> ㅋ
                    3 -> 16 // ㄷ -> ㅌ
                    7 -> 17 // ㅂ -> ㅍ
                    12 -> 14 // ㅈ -> ㅊ
                    else -> -1
                }
                if (aspirated >= 0) {
                    cur.jong = when (cur.jong) {
                        6 -> 4   // ㄶ -> ㄴ
                        15 -> 8  // ㅀ -> ㄹ
                        else -> 0
                    }
                    next.cho = aspirated
                    continue
                }
                if (next.cho == 11) {
                    // ㅎ drops before vowel (좋아 -> 조아, 많아 -> 마나)
                    cur.jong = when (cur.jong) {
                        6 -> { next.cho = 2; 0 }
                        15 -> { next.cho = 5; 0 }
                        else -> 0
                    }
                    continue
                }
            }
            if (next.cho == 18) {
                val neut = neutralizeJong(cur.jong)
                val aspirated = when (neut) {
                    1 -> 15 // ㄱ + ㅎ -> ㅋ
                    7 -> 16 // ㄷ + ㅎ -> ㅌ
                    17 -> 17 // ㅂ + ㅎ -> ㅍ
                    else -> -1
                }
                if (aspirated >= 0) {
                    cur.jong = 0
                    next.cho = aspirated
                    continue
                }
            }

            // 2. Palatalization (같이 -> 가치, 굳이 -> 구지)
            if (next.cho == 11 && next.jung == 20) {
                when (cur.jong) {
                    7 -> { cur.jong = 0; next.cho = 12; continue } // ㄷ + 이 -> 지
                    25 -> { cur.jong = 0; next.cho = 14; continue } // ㅌ + 이 -> 치
                }
            }

            // 3. Liaison when next syllable starts with silent ㅇ (11)
            if (next.cho == 11 && cur.jong != 21) {
                val doubleSplit = DOUBLE_JONG_SPLIT[cur.jong]
                if (doubleSplit != null) {
                    cur.jong = doubleSplit.first
                    next.cho = doubleSplit.second
                    continue
                }
                val carry = JONG_TO_CHO[cur.jong]
                if (carry != null) {
                    cur.jong = 0
                    next.cho = carry
                    continue
                }
            }

            // 4. Liquid assimilation (ㄴ+ㄹ, ㄹ+ㄴ -> ㄹ+ㄹ)
            val neutJong = neutralizeJong(cur.jong)
            if (neutJong == 4 && next.cho == 5) {
                cur.jong = 8
                continue
            }
            if (neutJong == 8 && next.cho == 2) {
                next.cho = 5
                continue
            }

            // 5. Nasalization (ㄱ/ㄷ/ㅂ before ㄴ/ㅁ -> ㅇ/ㄴ/ㅁ)
            if (next.cho == 2 || next.cho == 6) {
                when (neutJong) {
                    1 -> { cur.jong = 21; continue } // ㄱ -> ㅇ
                    7 -> { cur.jong = 4; continue }  // ㄷ -> ㄴ
                    17 -> { cur.jong = 16; continue } // ㅂ -> ㅁ
                }
            }
            if (neutJong == 16 && next.cho == 5) {
                next.cho = 2 // ㅁ + ㄹ -> ㅁ + ㄴ
            }
            if (neutJong == 21 && next.cho == 5) {
                next.cho = 2 // ㅇ + ㄹ -> ㅇ + ㄴ
            }
        }

        val sb = StringBuilder()
        for (i in syllables.indices) {
            val s = syllables[i]
            val cho = CHO_ROMAN[s.cho]
            val jung = JUNG_ROMAN[s.jung]
            var jong = JONG_ROMAN[s.jong]
            // Better double-ㄹ rendering: "l" + "l" instead of "l" + "r"
            val adjustedCho = if (i > 0 && neutralizeJong(syllables[i - 1].jong) == 8 && s.cho == 5) {
                "l"
            } else {
                cho
            }
            if (i > 0 && neutralizeJong(syllables[i - 1].jong) == 8 && s.cho == 5) {
                // previous already appended "l"
            }
            // Avoid awkward "kk" + "k" duplicates? Standard RR keeps jong crisp.
            sb.append(adjustedCho).append(jung).append(jong)
        }
        return sb.toString()
    }
}
