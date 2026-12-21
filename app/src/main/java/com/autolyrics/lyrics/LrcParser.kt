package com.autolyrics.lyrics

import com.autolyrics.model.LyricLine
import com.autolyrics.model.LyricWord

object LrcParser {

    private val LINE_TIMESTAMP = Regex("""\[(\d{1,2}):(\d{2})(?:[\.:](\d{1,3}))?]""")
    private val WORD_TIMESTAMP = Regex("""<(\d{1,2}):(\d{2})(?:[\.:](\d{1,3}))?>""")
    private val OFFSET_TAG = Regex("""\[offset:\s*([+-]?\d+)\s*]""", RegexOption.IGNORE_CASE)

    fun formatTimestamp(ms: Long): String {
        val clamped = ms.coerceAtLeast(0L)
        val totalSec = clamped / 1000
        val min = totalSec / 60
        val sec = totalSec % 60
        val hundredths = (clamped % 1000) / 10
        return "%02d:%02d.%02d".format(min, sec, hundredths)
    }

    fun parse(lrc: String): List<LyricLine> {
        val offsetMs = parseOffsetTag(lrc)
        return lrc.lines()
            .flatMap { line -> parseLine(line, offsetMs) }
            .sortedBy { it.timeMs }
    }

    fun parseKaraoke(lrc: String): List<LyricLine> {
        val offsetMs = parseOffsetTag(lrc)
        return lrc.lines()
            .flatMap { line -> parseKaraokeLine(line, offsetMs) }
            .sortedBy { it.timeMs }
    }

    private fun parseOffsetTag(lrc: String): Long {
        val match = OFFSET_TAG.find(lrc) ?: return 0L
        return match.groupValues[1].toLongOrNull() ?: 0L
    }

    private fun parseLine(line: String, offsetMs: Long): List<LyricLine> {
        val timestamps = mutableListOf<Long>()
        var remaining = line.trim()

        while (remaining.startsWith("[")) {
            val match = LINE_TIMESTAMP.find(remaining) ?: break
            if (match.range.first != 0) break
            timestamps.add((parseTimestamp(match) + offsetMs).coerceAtLeast(0L))
            remaining = remaining.substring(match.range.last + 1)
        }

        if (timestamps.isEmpty()) return emptyList()

        val text = remaining.trim()
        return timestamps.map { ts ->
            LyricLine(ts, text.ifBlank { "♪" })
        }
    }

    private fun parseKaraokeLine(line: String, offsetMs: Long): List<LyricLine> {
        val timestamps = mutableListOf<Long>()
        var remaining = line.trim()

        while (remaining.startsWith("[")) {
            val match = LINE_TIMESTAMP.find(remaining) ?: break
            if (match.range.first != 0) break
            timestamps.add((parseTimestamp(match) + offsetMs).coerceAtLeast(0L))
            remaining = remaining.substring(match.range.last + 1)
        }

        if (timestamps.isEmpty()) return emptyList()

        val words = parseWords(remaining, offsetMs)
        val fullText = words.joinToString(" ") { it.text }.trim()

        return timestamps.map { ts ->
            if (words.isNotEmpty() && fullText.isNotBlank()) {
                LyricLine(ts, fullText, words)
            } else {
                LyricLine(ts, fullText.ifBlank { "♪" })
            }
        }
    }

    private fun parseWords(text: String, offsetMs: Long): List<LyricWord> {
        val words = mutableListOf<LyricWord>()
        var remaining = text

        while (remaining.isNotEmpty()) {
            val match = WORD_TIMESTAMP.find(remaining)
            if (match == null) {
                val leftover = remaining.trim()
                if (leftover.isNotBlank() && words.isNotEmpty()) {
                    val last = words.removeAt(words.lastIndex)
                    words.add(LyricWord(last.timeMs, (last.text + " " + leftover).trim()))
                }
                break
            }

            val beforeTag = remaining.substring(0, match.range.first).trim()
            if (beforeTag.isNotBlank() && words.isNotEmpty()) {
                val last = words.removeAt(words.lastIndex)
                words.add(LyricWord(last.timeMs, (last.text + " " + beforeTag).trim()))
            }

            val timeMs = (parseTimestamp(match) + offsetMs).coerceAtLeast(0L)
            remaining = remaining.substring(match.range.last + 1)

            val nextMatch = WORD_TIMESTAMP.find(remaining)
            val wordText = if (nextMatch != null) {
                remaining.substring(0, nextMatch.range.first).trim()
            } else {
                remaining.trim().also { remaining = "" }
            }
            if (nextMatch != null) {
                remaining = remaining.substring(nextMatch.range.first)
            }

            if (wordText.isNotBlank()) {
                words.add(LyricWord(timeMs, wordText))
            } else {
                words.add(LyricWord(timeMs, ""))
            }
        }

        return words.filter { it.text.isNotBlank() }
    }

    private fun parseTimestamp(match: MatchResult): Long {
        val min = match.groupValues[1].toLong()
        val sec = match.groupValues[2].toLong()
        val msRaw = match.groupValues[3]
        val ms = when (msRaw.length) {
            0 -> 0L
            1 -> msRaw.toLong() * 100
            2 -> msRaw.toLong() * 10
            else -> msRaw.take(3).toLong()
        }
        return min * 60_000 + sec * 1_000 + ms
    }
}
