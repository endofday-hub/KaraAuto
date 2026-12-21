package com.autolyrics.lyrics.provider

import com.autolyrics.model.LyricsStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test

class MusixmatchProviderTest {

    @Test
    fun detectsCaptchaAndRenewTokenStatuses() {
        val captchaJson = """{"message":{"header":{"status_code":401,"hint":"captcha"}}}"""
        val renewJson = """{"message":{"header":{"status_code":401,"hint":"renew"}}}"""
        val okJson = """{"message":{"header":{"status_code":200}}}"""

        assertEquals(MusixmatchProvider.MacroStatus.CAPTCHA, MusixmatchProvider.inspectMacroStatus(captchaJson))
        assertEquals(MusixmatchProvider.MacroStatus.RENEW_TOKEN, MusixmatchProvider.inspectMacroStatus(renewJson))
        assertEquals(MusixmatchProvider.MacroStatus.OK, MusixmatchProvider.inspectMacroStatus(okJson))
    }

    @Test
    fun parsesSubtitleJsonArray() {
        val body = """[{"text":"첫 줄","time":{"total":1.25}},{"text":"둘째 줄","time":{"total":4.50}}]"""
        val lines = MusixmatchProvider.parseSubtitleBody(body)!!
        assertEquals(2, lines.size)
        assertEquals(1250L, lines[0].timeMs)
        assertEquals("첫 줄", lines[0].text)
        assertEquals(4500L, lines[1].timeMs)
    }

    @Test
    fun parsesLrcFormattedSubtitleBody() {
        val body = "[00:02.10] 안녕\n[00:05.50] 반가워"
        val lines = MusixmatchProvider.parseSubtitleBody(body)!!
        assertEquals(2, lines.size)
        assertEquals(2100L, lines[0].timeMs)
        assertEquals("안녕", lines[0].text)
        assertEquals(5500L, lines[1].timeMs)
    }

    @Test
    fun parsesRichSyncWordTimings() {
        val json = """
            {
              "message": {
                "header": {"status_code": 200},
                "body": {
                  "macro_calls": {
                    "track.richsync.get": {
                      "message": {
                        "body": {
                          "richsync": {
                            "richsync_body": "[{\"ts\":10.0,\"x\":\"안녕 세상\",\"l\":[{\"o\":0.0,\"c\":\"안녕\"},{\"o\":0.8,\"c\":\"세상\"}]}]"
                          }
                        }
                      }
                    }
                  }
                }
              }
            }
        """.trimIndent()
        val result = MusixmatchProvider.parseMacroResponse(json)
        assertNotNull(result)
        assertEquals(LyricsStatus.FOUND, result!!.status)
        assertEquals("Musixmatch · Karaoke", result.source)
        assertEquals(2, result.lines[0].words.size)
        assertEquals(10_800L, result.lines[0].words[1].timeMs)
    }

    @Test
    fun stripsCommercialDisclaimerFromPlainLyrics() {
        val json = """
            {
              "message": {
                "header": {"status_code": 200},
                "body": {
                  "macro_calls": {
                    "track.lyrics.get": {
                      "message": {
                        "body": {
                          "lyrics": {
                            "lyrics_body": "라인1\n라인2\n\n******* This Lyrics is NOT for Commercial use *******"
                          }
                        }
                      }
                    }
                  }
                }
              }
            }
        """.trimIndent()
        val result = MusixmatchProvider.parseMacroResponse(json)
        assertNotNull(result)
        assertEquals(LyricsStatus.PLAIN_ONLY, result!!.status)
        assertEquals(2, result.lines.size)
        assertFalse(result.lines.any { it.text.contains("Commercial") })
    }

    @Test
    fun rejectsMismatchedTrackFromMatcher() {
        val json = """
            {
              "message": {
                "header": {"status_code": 200},
                "body": {
                  "macro_calls": {
                    "matcher.track.get": {
                      "message": {
                        "body": {
                          "track": {
                            "track_name": "Wrong Song",
                            "artist_name": "Other Artist",
                            "track_length": 190
                          }
                        }
                      }
                    },
                    "track.lyrics.get": {
                      "message": {
                        "body": {
                          "lyrics": {
                            "lyrics_body": "wrong lyrics line"
                          }
                        }
                      }
                    }
                  }
                }
              }
            }
        """.trimIndent()
        val result = MusixmatchProvider.parseMacroResponse(
            rawJson = json,
            expectedTitle = "밤편지",
            expectedArtist = "아이유",
            expectedDurationSec = 253
        )
        assertEquals(null, result)
    }
}
