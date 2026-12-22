package com.autolyrics.media

import org.junit.Assert.assertEquals
import org.junit.Test

class NotificationActionParserTest {

    @Test
    fun parsesAppleMusicKoreanNotificationWithoutShuffleOrAutoplayOverwrite() {
        val titles = listOf(
            "이전 항목 찾기",
            "재생",
            "다음 항목 찾기",
            "즐겨찾기",
            "임의 재생",
            "반복",
            "자동 재생",
            "보관함에 추가",
            "스테이션 생성"
        )
        val slots = MediaListenerService.parseNotificationActionSlots(
            titles = titles,
            compactActions = intArrayOf(0, 1, 2)
        )
        assertEquals(0, slots.prevIndex)
        assertEquals(1, slots.playPauseIndex)
        assertEquals(2, slots.nextIndex)
    }

    @Test
    fun parsesAppleMusicKoreanNotificationWithoutCompactActions() {
        val titles = listOf(
            "이전 항목 찾기",
            "일시정지",
            "다음 항목 찾기",
            "임의 재생",
            "자동 재생"
        )
        val slots = MediaListenerService.parseNotificationActionSlots(titles)
        assertEquals(0, slots.prevIndex)
        assertEquals(1, slots.playPauseIndex)
        assertEquals(2, slots.nextIndex)
    }

    @Test
    fun parsesEnglishNotificationIgnoringAutoplayAndShuffle() {
        val titles = listOf(
            "Shuffle Play",
            "Previous",
            "Play",
            "Next",
            "Autoplay",
            "Repeat"
        )
        val slots = MediaListenerService.parseNotificationActionSlots(
            titles = titles,
            compactActions = intArrayOf(1, 2, 3)
        )
        assertEquals(1, slots.prevIndex)
        assertEquals(2, slots.playPauseIndex)
        assertEquals(3, slots.nextIndex)
    }

    @Test
    fun excludesShuffleAndAutoplayEvenWhenPlayIsMissing() {
        val titles = listOf("Shuffle", "Autoplay", "Repeat", "Favorite")
        val slots = MediaListenerService.parseNotificationActionSlots(titles)
        assertEquals(null, slots.prevIndex)
        assertEquals(null, slots.playPauseIndex)
        assertEquals(null, slots.nextIndex)
    }

    @Test
    fun prefersCompactActionsOrderWhenMultipleMatchesExist() {
        val titles = listOf("Play preview", "Previous", "Pause", "Next")
        val slots = MediaListenerService.parseNotificationActionSlots(
            titles = titles,
            compactActions = intArrayOf(1, 2, 3)
        )
        assertEquals(1, slots.prevIndex)
        assertEquals(2, slots.playPauseIndex)
        assertEquals(3, slots.nextIndex)
    }
}
