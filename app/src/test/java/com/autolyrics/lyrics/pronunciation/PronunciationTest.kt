package com.autolyrics.lyrics.pronunciation

import com.autolyrics.model.LyricLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class PronunciationTest {

    @Test
    fun romanizesKoreanWithPhonologicalRules() {
        assertEquals("bampyeonji", KoreanRomanizer.romanize("밤편지"))
        assertEquals("saranghae", KoreanRomanizer.romanize("사랑해"))
        assertEquals("eumak", KoreanRomanizer.romanize("음악"))       // liaison
        assertEquals("gachi", KoreanRomanizer.romanize("같이"))       // palatalization
        assertEquals("hamnida", KoreanRomanizer.romanize("합니다"))   // nasalization
        assertEquals("jota", KoreanRomanizer.romanize("좋다"))        // aspiration
    }

    @Test
    fun convertsKatakanaAndHiraganaToHangulAndRomaji() {
        assertEquals("아이시테루", JapaneseTransliterator.katakanaToHangul("あいしてる"))
        assertEquals("아리가토우", JapaneseTransliterator.katakanaToHangul("ありがとう"))
        assertEquals("샤", JapaneseTransliterator.katakanaToHangul("シャ"))
        assertEquals("콘니치하", JapaneseTransliterator.katakanaToHangul("こんにちは"))

        assertEquals("aishiteru", JapaneseTransliterator.katakanaToRomaji("あいしてる"))
        assertEquals("arigatou", JapaneseTransliterator.katakanaToRomaji("ありがとう"))
        assertEquals("yatta", JapaneseTransliterator.katakanaToRomaji("ヤッタ"))
    }

    @Test
    fun convertsJapaneseKanjiUsingKuromoji() {
        val ko = JapaneseTransliterator.toHangul("愛してる")
        val en = JapaneseTransliterator.toRomaji("愛してる")
        assertTrue("Expected Hangul reading for 愛してる, got: $ko", ko.contains("아이") && ko.contains("시테루"))
        assertTrue("Expected romaji reading for 愛してる, got: $en", en.contains("ai") && en.contains("shiteru"))
    }

    @Test
    fun convertsEnglishArpabetAndCommonWordsToHangul() {
        val sampleDict = "hello HH AH0 L OW1\nmusic M Y UW1 Z IH0 K\nstar S T AA1 R\n"
        val map = EnglishToHangul.loadFromStream(ByteArrayInputStream(sampleDict.toByteArray(Charsets.UTF_8)))
        assertEquals("HH AH0 L OW1", map["hello"])
        assertEquals("M Y UW1 Z IH0 K", map["music"])

        assertTrue(EnglishToHangul.arpabetToHangul("HH AH0 L OW1").startsWith("허"))
        assertEquals("뮤직", EnglishToHangul.arpabetToHangul("M Y UW1 Z IH0 K"))
        assertEquals("러브", EnglishToHangul.convert("love"))
        assertEquals("나이트", EnglishToHangul.convert("night"))
        assertEquals("투나잇", EnglishToHangul.convert("tonight"))
    }

    @Test
    fun handlesMixedScriptLyricsForBothModes() {
        val kpop = listOf(LyricLine(0L, "사랑해 tonight"))
        val koPron = LyricsPronunciation.convertLines(null, kpop, LyricsPronunciation.MODE_PRON_KO)
        assertNotNull(koPron)
        assertTrue(koPron!!.translatedLines[0].contains("투나잇"))

        val enPron = LyricsPronunciation.convertLines(null, kpop, LyricsPronunciation.MODE_PRON_EN)
        assertNotNull(enPron)
        assertEquals("saranghae tonight", enPron!!.translatedLines[0])
    }

    @Test
    fun keepsEnglishAsIsInJapaneseSongsForHangulPronunciation() {
        val jpop = listOf(
            LyricLine(0L, "うちで歌おう 悲しみの向こう"),
            LyricLine(2000L, "愛してるよ Tonight"),
            LyricLine(4000L, "Stay with me")
        )
        val koPron = LyricsPronunciation.convertLines(null, jpop, LyricsPronunciation.MODE_PRON_KO)
        assertNotNull(koPron)
        assertEquals("ja", koPron!!.detectedLanguage)
        assertTrue("Expected Hangul reading, got: ${koPron.translatedLines[0]}", koPron.translatedLines[0].contains("우치데"))
        assertTrue("Expected English preserved in mixed line, got: ${koPron.translatedLines[1]}", koPron.translatedLines[1].endsWith("Tonight"))
        assertEquals("", koPron.translatedLines[2])
    }
}
