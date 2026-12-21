package com.autolyrics.auto

import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.MediaDescriptionCompat
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.view.KeyEvent
import androidx.media.MediaBrowserServiceCompat
import com.autolyrics.R
import com.autolyrics.media.MediaListenerService
import com.autolyrics.media.MediaTracker
import com.autolyrics.model.LyricLine
import com.autolyrics.model.LyricsState
import com.autolyrics.model.LyricsStatus
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest

class LyricsBrowserService : MediaBrowserServiceCompat() {

    private lateinit var mediaSession: MediaSessionCompat
    private lateinit var mediaTracker: MediaTracker
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val handler = Handler(Looper.getMainLooper())

    private var lastNotifyTime = 0L
    private var pendingNotify = false
    private var displayedWindowStart = -1
    private var displayedWindowEnd = -1
    private var displayedCurrentIdx = -1
    private var displayedStatus: LyricsStatus? = null
    private var displayedTrackKey: String? = null
    private var lastSubtitleRenderSignature: String? = null
    private var lastAlbumArt: Bitmap? = null

    private var aaKaraokeEnabled = true
    private var aaOffsetMs = 0L
    private var aaDisplayMode = DISPLAY_MODE_TITLE_SWAP
    private var aaShowHeader = true
    private var aaWindowSize = DEFAULT_WINDOW_SIZE

    private var transientPlaybackState: Int? = null
    private val clearTransientStateRunnable = Runnable {
        transientPlaybackState = null
        mediaSession.setPlaybackState(buildPlaybackState(mediaTracker.state.value))
    }

    private var lastKaraokeLineIdx = -1
    private var lastKaraokeWordIdx = -1
    private var lastKaraokeText: String? = null

    private val prefsListener =
        SharedPreferences.OnSharedPreferenceChangeListener { sp, key ->
            when (key) {
                "aa_karaoke_enabled" -> {
                    aaKaraokeEnabled = sp.getBoolean(key, true)
                    forceRefresh()
                }
                "aa_offset_ms" -> {
                    aaOffsetMs = sp.getLong(key, 0L)
                    forceRefresh()
                }
                PREF_DISPLAY_MODE -> {
                    aaDisplayMode = sp.getString(key, DISPLAY_MODE_TITLE_SWAP) ?: DISPLAY_MODE_TITLE_SWAP
                    LyricsBitmapRenderer.resetCache()
                    forceRefresh()
                }
                PREF_SHOW_HEADER -> {
                    aaShowHeader = sp.getBoolean(key, true)
                    forceRefresh()
                }
                PREF_WINDOW_SIZE -> {
                    aaWindowSize = sp.getInt(key, DEFAULT_WINDOW_SIZE).coerceIn(3, 7)
                    forceRefresh()
                }
            }
        }

    companion object {
        const val PREF_DISPLAY_MODE = "aa_display_mode_v2"
        const val PREF_SHOW_HEADER = "aa_show_header"
        const val PREF_WINDOW_SIZE = "aa_window_size"

        const val DISPLAY_MODE_ART_OVERLAY = "art_overlay"
        const val DISPLAY_MODE_TITLE_SWAP = "title_swap"
        const val DISPLAY_MODE_CLASSIC = "classic"

        private const val ROOT_ID = "root"
        private const val SYNC_MENU_ID = "sync_menu"
        private const val SYNC_MINUS_ID = "sync_minus"
        private const val SYNC_PLUS_ID = "sync_plus"
        private const val SYNC_RESET_ID = "sync_reset"
        private const val SYNC_STEP_MS = 50L
        private const val DEFAULT_WINDOW_SIZE = 5
        private const val PLAIN_WINDOW_SIZE = 5
        private const val NOTIFY_THROTTLE_MS = 450L
        private const val BROWSE_KARAOKE_WINDOW_MS = 600L
        private const val SUBTITLE_KARAOKE_WINDOW_MS = 300L
        private const val SESSION_REFRESH_MS = 2000L
        private const val PLAIN_LOOP_DELAY_MS = 2000L
        private const val SKIP_FEEDBACK_MS = 350L
    }

    @Suppress("DEPRECATION")
    override fun onCreate() {
        super.onCreate()
        mediaTracker = MediaTracker.getInstance(this)

        val prefs = getSharedPreferences("auto_lyrics_prefs", MODE_PRIVATE)
        aaKaraokeEnabled = prefs.getBoolean("aa_karaoke_enabled", true)
        aaOffsetMs = prefs.getLong("aa_offset_ms", 0L)
        aaDisplayMode = prefs.getString(PREF_DISPLAY_MODE, DISPLAY_MODE_TITLE_SWAP) ?: DISPLAY_MODE_TITLE_SWAP
        aaShowHeader = prefs.getBoolean(PREF_SHOW_HEADER, true)
        aaWindowSize = prefs.getInt(PREF_WINDOW_SIZE, DEFAULT_WINDOW_SIZE).coerceIn(3, 7)
        prefs.registerOnSharedPreferenceChangeListener(prefsListener)

        mediaSession = MediaSessionCompat(this, "KaraAuto").apply {
            setFlags(
                MediaSessionCompat.FLAG_HANDLES_MEDIA_BUTTONS or
                    MediaSessionCompat.FLAG_HANDLES_TRANSPORT_CONTROLS
            )
            setCallback(SessionCallback(), handler)
            isActive = true
        }
        sessionToken = mediaSession.sessionToken

        scope.launch {
            mediaTracker.state.collectLatest { state ->
                updateMediaSession(state)
                throttledNotifyChildren(state)
            }
        }

        scope.launch {
            while (isActive) {
                delay(200)
                updateNowPlayingLyrics()
            }
        }

        scope.launch {
            while (isActive) {
                delay(PLAIN_LOOP_DELAY_MS)
                val state = mediaTracker.state.value
                if (state.isPlaying && state.status == LyricsStatus.PLAIN_ONLY && state.lines.isNotEmpty()) {
                    throttledNotifyChildren(state)
                }
            }
        }

        // Refresh PlaybackState position without repeatedly stealing active media-button focus.
        scope.launch {
            while (isActive) {
                delay(SESSION_REFRESH_MS)
                val state = mediaTracker.state.value
                if (state.isPlaying && state.track != null) {
                    mediaSession.setPlaybackState(buildPlaybackState(state))
                }
            }
        }
    }

    override fun onDestroy() {
        getSharedPreferences("auto_lyrics_prefs", MODE_PRIVATE)
            .unregisterOnSharedPreferenceChangeListener(prefsListener)
        handler.removeCallbacksAndMessages(null)
        scope.cancel()
        mediaSession.isActive = false
        mediaSession.release()
        super.onDestroy()
    }

    override fun onGetRoot(
        clientPackageName: String,
        clientUid: Int,
        rootHints: Bundle?
    ): BrowserRoot {
        return BrowserRoot(ROOT_ID, null)
    }

    override fun onLoadChildren(
        parentId: String,
        result: Result<MutableList<MediaBrowserCompat.MediaItem>>
    ) {
        val state = mediaTracker.state.value
        val items = mutableListOf<MediaBrowserCompat.MediaItem>()

        if (parentId == SYNC_MENU_ID) {
            buildSyncMenu(state, items)
            result.sendResult(items)
            return
        }

        if (parentId == SYNC_MINUS_ID || parentId == SYNC_PLUS_ID || parentId == SYNC_RESET_ID) {
            result.sendResult(items)
            return
        }

        when (state.status) {
            LyricsStatus.NO_MEDIA -> {
                val message = if (!MediaListenerService.isConnected) {
                    getString(R.string.aa_no_permission)
                } else {
                    getString(R.string.aa_waiting)
                }
                items.add(buildTextItem("no_media", message))
            }
            LyricsStatus.LOADING -> {
                if (aaShowHeader) addTrackHeader(state, items)
                items.add(buildTextItem("loading", getString(R.string.status_loading)))
            }
            LyricsStatus.NOT_FOUND -> {
                if (aaShowHeader) addTrackHeader(state, items)
                items.add(buildTextItem("not_found", getString(R.string.aa_not_found)))
            }
            LyricsStatus.ERROR -> {
                if (aaShowHeader) addTrackHeader(state, items)
                items.add(buildTextItem("error", getString(R.string.aa_error)))
            }
            LyricsStatus.FOUND -> {
                if (aaShowHeader) addTrackHeader(state, items)
                buildWindowedLyrics(state, items)
                items.add(
                    buildBrowsableItem(
                        SYNC_MENU_ID,
                        getString(R.string.aa_sync_menu_title),
                        getString(R.string.aa_sync_menu_sub, formatOffset(aaOffsetMs))
                    )
                )
            }
            LyricsStatus.PLAIN_ONLY -> {
                if (aaShowHeader) addTrackHeader(state, items)
                if (state.lines.isEmpty()) {
                    items.add(buildTextItem("empty", "♪"))
                } else {
                    val estimatedIdx = estimatePlainLineIndex(state)
                    val winSize = PLAIN_WINDOW_SIZE
                    val half = winSize / 2
                    val winStart = maxOf(0, estimatedIdx - half)
                    val winEnd = minOf(state.lines.size, winStart + winSize)
                    val adjStart = maxOf(0, winEnd - winSize)

                    for (i in adjStart until winEnd) {
                        val isCurrent = i == estimatedIdx
                        val text = state.lines[i].text.ifBlank { "♪" }
                        val prefix = if (isCurrent) "▶ " else ""
                        val trans = state.translatedLines?.getOrNull(i)?.takeIf { it.isNotBlank() }
                        items.add(buildTextItem("line_$i", "$prefix$text", subtitle = trans))
                    }
                }
                items.add(
                    buildBrowsableItem(
                        SYNC_MENU_ID,
                        getString(R.string.aa_sync_menu_title),
                        getString(R.string.aa_sync_menu_sub, formatOffset(aaOffsetMs))
                    )
                )
            }
        }

        result.sendResult(items)
    }

    private fun buildSyncMenu(
        state: LyricsState,
        items: MutableList<MediaBrowserCompat.MediaItem>
    ) {
        items.add(buildTextItem("sync_offset", getString(R.string.aa_sync_offset_item, formatOffset(aaOffsetMs))))

        if (state.lines.isNotEmpty()) {
            val posMs = getAaPositionMs()
            val idx = currentDisplayLineIndex(state, posMs).coerceAtLeast(0)
            val curLine = state.lines.getOrNull(idx)
            val curText = if (curLine != null && aaKaraokeEnabled && curLine.words.isNotEmpty()) {
                buildKaraokeText(curLine, idx, posMs, BROWSE_KARAOKE_WINDOW_MS)
            } else {
                curLine?.text ?: "♪"
            }
            val curTrans = state.translatedLines?.getOrNull(idx)?.takeIf { it.isNotBlank() }
            items.add(buildTextItem("sync_cur", "▶ $curText", subtitle = curTrans))
            val nextText = state.lines.getOrNull(idx + 1)?.text
            if (!nextText.isNullOrBlank()) {
                val nextTrans = state.translatedLines?.getOrNull(idx + 1)?.takeIf { it.isNotBlank() }
                items.add(buildTextItem("sync_next", nextText, subtitle = nextTrans))
            }
        }

        items.add(buildTextItem(SYNC_MINUS_ID, "⏪ − 50ms"))
        items.add(buildTextItem(SYNC_PLUS_ID, "⏩ + 50ms"))
        items.add(buildTextItem(SYNC_RESET_ID, getString(R.string.aa_sync_reset_item)))
    }

    private fun addTrackHeader(
        state: LyricsState,
        items: MutableList<MediaBrowserCompat.MediaItem>
    ) {
        val track = state.track ?: return

        val subtitle = buildString {
            if (track.artist.isNotBlank()) append(track.artist)
            val posMs = try {
                mediaTracker.getCurrentPositionMs().coerceAtLeast(0)
            } catch (_: Exception) { -1L }
            if (posMs >= 0 && track.durationMs > 0) {
                if (isNotEmpty()) append(" · ")
                append(formatTime(posMs))
                append("/")
                append(formatTime(track.durationMs))
            }
            val typeLabel = lyricsTypeLabel(state)
            if (typeLabel.isNotBlank()) {
                if (isNotEmpty()) append(" · ")
                append(typeLabel)
            }
        }

        val descBuilder = MediaDescriptionCompat.Builder()
            .setMediaId("header")
            .setTitle(track.title)
            .setSubtitle(subtitle)

        val headerArt = state.albumArt ?: lastAlbumArt
        headerArt?.let { descBuilder.setIconBitmap(it) }

        items.add(
            MediaBrowserCompat.MediaItem(
                descBuilder.build(),
                MediaBrowserCompat.MediaItem.FLAG_PLAYABLE
            )
        )
    }

    private fun buildWindowedLyrics(
        state: LyricsState,
        items: MutableList<MediaBrowserCompat.MediaItem>
    ) {
        val lines = state.lines
        if (lines.isEmpty()) {
            items.add(buildTextItem("empty", "♪"))
            return
        }

        val posMs = getAaPositionMs()
        val aaCurrentIdx = findLineIndex(lines, posMs).coerceAtLeast(0)
        val half = aaWindowSize / 2

        val windowStart = maxOf(0, aaCurrentIdx - half)
        val windowEnd = minOf(lines.size, windowStart + aaWindowSize)
        val adjustedStart = maxOf(0, windowEnd - aaWindowSize)

        for (i in adjustedStart until windowEnd) {
            val line = lines[i]
            val isCurrent = i == aaCurrentIdx
            val prefix = if (isCurrent) "▶ " else ""

            val text = if (isCurrent && aaKaraokeEnabled && line.words.isNotEmpty()) {
                buildKaraokeText(line, i, posMs, BROWSE_KARAOKE_WINDOW_MS)
            } else {
                line.text.ifBlank { "♪" }
            }

            val trans = state.translatedLines?.getOrNull(i)?.takeIf { it.isNotBlank() }
            items.add(buildTextItem("line_$i", "$prefix$text", subtitle = trans))
        }
    }

    private fun buildTextItem(id: String, text: String, subtitle: String? = null): MediaBrowserCompat.MediaItem {
        val builder = MediaDescriptionCompat.Builder()
            .setMediaId(id)
            .setTitle(text)
        if (!subtitle.isNullOrBlank()) builder.setSubtitle(subtitle)
        return MediaBrowserCompat.MediaItem(
            builder.build(),
            MediaBrowserCompat.MediaItem.FLAG_PLAYABLE
        )
    }

    private fun buildBrowsableItem(id: String, title: String, subtitle: String): MediaBrowserCompat.MediaItem {
        return MediaBrowserCompat.MediaItem(
            MediaDescriptionCompat.Builder()
                .setMediaId(id)
                .setTitle(title)
                .setSubtitle(subtitle)
                .build(),
            MediaBrowserCompat.MediaItem.FLAG_BROWSABLE
        )
    }

    private fun lyricsTypeLabel(state: LyricsState): String {
        val sourceShort = state.source.substringBefore(" ·").takeIf { it.isNotBlank() }
        return when (state.status) {
            LyricsStatus.FOUND -> {
                val hasKaraoke = state.lines.any { it.words.isNotEmpty() }
                val mode = if (hasKaraoke && aaKaraokeEnabled) "Karaoke" else "Synced"
                if (sourceShort != null) "$sourceShort $mode" else mode
            }
            LyricsStatus.PLAIN_ONLY -> {
                if (sourceShort != null) "$sourceShort Plain" else "Plain"
            }
            else -> ""
        }
    }

    private fun formatTime(ms: Long): String {
        val totalSec = ms / 1000
        return "%d:%02d".format(totalSec / 60, totalSec % 60)
    }

    private fun formatOffset(ms: Long): String {
        val sign = if (ms >= 0) "+" else ""
        return "${sign}${ms}ms"
    }

    // --- Position & Karaoke helpers ---

    private fun getAaPositionMs(): Long {
        return try {
            mediaTracker.getCurrentPositionMs() + aaOffsetMs
        } catch (_: Exception) {
            0L
        }
    }

    private fun estimatePlainLineIndex(state: LyricsState): Int {
        val durationMs = state.track?.durationMs ?: 0L
        val posMs = getAaPositionMs().coerceAtLeast(0L)
        return if (durationMs > 0L && state.lines.isNotEmpty()) {
            ((posMs.toFloat() / durationMs) * state.lines.size).toInt()
                .coerceIn(0, state.lines.size - 1)
        } else 0
    }

    private fun currentDisplayLineIndex(state: LyricsState, posMs: Long): Int {
        return when (state.status) {
            LyricsStatus.FOUND -> findLineIndex(state.lines, posMs)
            LyricsStatus.PLAIN_ONLY -> estimatePlainLineIndex(state)
            else -> -1
        }
    }

    private fun findLineIndex(lines: List<LyricLine>, posMs: Long): Int {
        var idx = -1
        for (i in lines.indices) {
            if (lines[i].timeMs <= posMs) idx = i
            else break
        }
        return idx
    }

    private fun findWordIndex(line: LyricLine?, posMs: Long): Int {
        if (line == null || line.words.isEmpty()) return -1
        var idx = -1
        for (i in line.words.indices) {
            if (line.words[i].timeMs <= posMs) idx = i
            else break
        }
        return idx
    }

    private fun buildKaraokeText(line: LyricLine, lineIdx: Int, posMs: Long, windowMs: Long): String {
        val words = line.words
        if (words.isEmpty()) return line.text

        val currentIdx = findWordIndex(line, posMs)
        if (currentIdx < 0) return line.text

        val sameLine = lineIdx == lastKaraokeLineIdx
        if (sameLine && currentIdx <= lastKaraokeWordIdx && lastKaraokeText != null) {
            return lastKaraokeText!!
        }

        var endIdx = currentIdx
        for (i in (currentIdx + 1) until words.size) {
            if (words[i].timeMs <= posMs + windowMs) endIdx = i
            else break
        }
        if (sameLine) {
            endIdx = maxOf(endIdx, lastKaraokeWordIdx)
        }

        lastKaraokeLineIdx = lineIdx
        lastKaraokeWordIdx = currentIdx
        val sb = StringBuilder()
        for (i in words.indices) {
            if (i == currentIdx) sb.append("【")
            sb.append(words[i].text)
            if (i == endIdx) sb.append("】")
            if (i < words.size - 1) sb.append(" ")
        }
        lastKaraokeText = sb.toString()
        return lastKaraokeText!!
    }

    private fun resetKaraokeState() {
        lastKaraokeLineIdx = -1
        lastKaraokeWordIdx = -1
        lastKaraokeText = null
    }

    // --- MediaSession metadata & playback state ---

    private fun trackKey(state: LyricsState): String? {
        val t = state.track ?: return null
        return "${t.title}|${t.artist}"
    }

    private fun buildNowPlayingMetadata(state: LyricsState, posMs: Long): Pair<MediaMetadataCompat, String> {
        val metaBuilder = MediaMetadataCompat.Builder()
        val track = state.track
        val lineIdx = currentDisplayLineIndex(state, posMs)
        val line = state.lines.getOrNull(lineIdx)
        val wordIdx = if (aaKaraokeEnabled && state.status == LyricsStatus.FOUND) {
            findWordIndex(line, posMs)
        } else -1

        val currentLyricText = when (state.status) {
            LyricsStatus.FOUND, LyricsStatus.PLAIN_ONLY -> {
                if (line != null) {
                    if (aaKaraokeEnabled && state.status == LyricsStatus.FOUND && line.words.isNotEmpty()) {
                        buildKaraokeText(line, lineIdx, posMs, SUBTITLE_KARAOKE_WINDOW_MS)
                    } else {
                        line.text.ifBlank { "♪" }
                    }
                } else ""
            }
            LyricsStatus.LOADING -> getString(R.string.status_loading)
            LyricsStatus.NOT_FOUND -> getString(R.string.aa_not_found)
            LyricsStatus.ERROR -> getString(R.string.aa_error)
            LyricsStatus.NO_MEDIA -> ""
        }

        val nextLyricText = if (state.status == LyricsStatus.FOUND || state.status == LyricsStatus.PLAIN_ONLY) {
            state.lines.getOrNull(lineIdx + 1)?.text?.takeIf { it.isNotBlank() }.orEmpty()
        } else ""

        val translatedCurrent = if (state.status == LyricsStatus.FOUND || state.status == LyricsStatus.PLAIN_ONLY) {
            state.translatedLines?.getOrNull(lineIdx)?.takeIf { it.isNotBlank() }.orEmpty()
        } else ""

        val trackLabel = when {
            track == null -> getString(R.string.app_name)
            track.artist.isNotBlank() -> "${track.title} · ${track.artist}"
            else -> track.title
        }

        if (track != null && track.durationMs > 0) {
            metaBuilder.putLong(MediaMetadataCompat.METADATA_KEY_DURATION, track.durationMs)
        }
        if (track != null) {
            metaBuilder.putString(MediaMetadataCompat.METADATA_KEY_ALBUM, track.album)
        }

        when (aaDisplayMode) {
            DISPLAY_MODE_TITLE_SWAP, DISPLAY_MODE_ART_OVERLAY -> {
                val bigTitle = currentLyricText.ifBlank { track?.title ?: getString(R.string.app_name) }
                val secondary = when {
                    translatedCurrent.isNotBlank() -> translatedCurrent
                    nextLyricText.isNotBlank() -> nextLyricText
                    else -> trackLabel
                }
                metaBuilder.putString(MediaMetadataCompat.METADATA_KEY_TITLE, bigTitle)
                metaBuilder.putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE, bigTitle)
                metaBuilder.putString(MediaMetadataCompat.METADATA_KEY_ARTIST, secondary)
                metaBuilder.putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE, secondary)
            }
            else -> {
                val displayTitle = track?.title ?: getString(R.string.app_name)
                val subtitle = if (translatedCurrent.isNotBlank()) {
                    "$currentLyricText\n$translatedCurrent"
                } else {
                    currentLyricText
                }
                metaBuilder.putString(MediaMetadataCompat.METADATA_KEY_TITLE, displayTitle)
                metaBuilder.putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE, trackLabel)
                metaBuilder.putString(MediaMetadataCompat.METADATA_KEY_ARTIST, track?.artist ?: "")
                if (subtitle.isNotBlank()) {
                    metaBuilder.putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE, subtitle)
                }
            }
        }

        val art = state.albumArt ?: lastAlbumArt
        if (state.albumArt != null) {
            lastAlbumArt = state.albumArt
        }

        if (aaDisplayMode == DISPLAY_MODE_ART_OVERLAY) {
            val rendered = LyricsBitmapRenderer.render(
                context = this,
                state = state,
                lineIdx = lineIdx,
                wordIdx = wordIdx,
                karaokeEnabled = aaKaraokeEnabled
            )
            metaBuilder.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, rendered)
            metaBuilder.putBitmap(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON, rendered)
        } else if (art != null) {
            metaBuilder.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, art)
        }

        val signature = buildString {
            append(aaDisplayMode).append('|')
            append(trackKey(state)).append('|')
            append(state.status.name).append('|')
            append(lineIdx).append('|')
            append(wordIdx).append('|')
            append(currentLyricText).append('|')
            append(nextLyricText).append('|')
            append(translatedCurrent).append('|')
            append(art?.generationId ?: 0)
        }
        return metaBuilder.build() to signature
    }

    private fun updateMediaSession(state: LyricsState) {
        val currentKey = trackKey(state)
        val trackChanged = currentKey != displayedTrackKey
        if (trackChanged) {
            if (state.track != null && !mediaSession.isActive) {
                mediaSession.isActive = true
            }
            lastSubtitleRenderSignature = null
            lastAlbumArt = state.albumArt
            resetKaraokeState()
            LyricsBitmapRenderer.resetCache()
        }

        val posMs = getAaPositionMs()
        val (metadata, signature) = buildNowPlayingMetadata(state, posMs)
        lastSubtitleRenderSignature = signature

        mediaSession.setMetadata(metadata)
        mediaSession.setPlaybackState(buildPlaybackState(state))
    }

    private fun updateNowPlayingLyrics() {
        val state = mediaTracker.state.value
        if (!state.isPlaying) return
        if (state.status != LyricsStatus.FOUND && state.status != LyricsStatus.PLAIN_ONLY) return

        val posMs = getAaPositionMs()
        val (metadata, signature) = buildNowPlayingMetadata(state, posMs)
        if (signature == lastSubtitleRenderSignature) return
        lastSubtitleRenderSignature = signature

        mediaSession.setMetadata(metadata)
        mediaSession.setPlaybackState(buildPlaybackState(state))
    }

    private fun buildPlaybackState(state: LyricsState): PlaybackStateCompat {
        val pbState = transientPlaybackState ?: when {
            state.isPlaying -> PlaybackStateCompat.STATE_PLAYING
            state.track != null -> PlaybackStateCompat.STATE_PAUSED
            else -> PlaybackStateCompat.STATE_NONE
        }

        val position = try {
            mediaTracker.getCurrentPositionMs().coerceAtLeast(0L)
        } catch (_: Exception) {
            0L
        }

        val actions =
            PlaybackStateCompat.ACTION_PLAY or
                PlaybackStateCompat.ACTION_PAUSE or
                PlaybackStateCompat.ACTION_PLAY_PAUSE or
                PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
                PlaybackStateCompat.ACTION_STOP or
                PlaybackStateCompat.ACTION_SEEK_TO

        return PlaybackStateCompat.Builder()
            .setState(pbState, position, if (state.isPlaying) 1.0f else 0f)
            .setActions(actions)
            .build()
    }

    private fun showSkipFeedback(stateCode: Int) {
        transientPlaybackState = stateCode
        handler.removeCallbacks(clearTransientStateRunnable)
        mediaSession.setPlaybackState(buildPlaybackState(mediaTracker.state.value))
        handler.postDelayed(clearTransientStateRunnable, SKIP_FEEDBACK_MS)
    }

    // --- Throttled browse tree updates ---

    private data class WindowInfo(val start: Int, val end: Int, val currentIdx: Int)

    private fun computeWindow(state: LyricsState): WindowInfo {
        val lines = state.lines
        if (lines.isEmpty()) return WindowInfo(-1, -1, -1)

        val isPlain = state.status == LyricsStatus.PLAIN_ONLY
        val currentIdx = if (isPlain) {
            estimatePlainLineIndex(state)
        } else {
            findLineIndex(lines, getAaPositionMs()).coerceAtLeast(0)
        }

        val winSize = if (isPlain) PLAIN_WINDOW_SIZE else aaWindowSize
        val half = winSize / 2
        val windowStart = maxOf(0, currentIdx - half)
        val windowEnd = minOf(lines.size, windowStart + winSize)
        val adjustedStart = maxOf(0, windowEnd - winSize)
        return WindowInfo(adjustedStart, windowEnd, currentIdx)
    }

    private fun forceRefresh() {
        displayedWindowStart = -1
        displayedWindowEnd = -1
        displayedCurrentIdx = -1
        lastSubtitleRenderSignature = null
        lastNotifyTime = 0L
        resetKaraokeState()
        updateMediaSession(mediaTracker.state.value)
        notifyChildrenChanged(ROOT_ID)
        notifyChildrenChanged(SYNC_MENU_ID)
    }

    private fun throttledNotifyChildren(state: LyricsState) {
        val statusChanged = state.status != displayedStatus
        val currentKey = trackKey(state)
        val trackChanged = currentKey != displayedTrackKey

        if (trackChanged) {
            displayedWindowStart = -1
            displayedWindowEnd = -1
            displayedCurrentIdx = -1
            displayedStatus = state.status
            displayedTrackKey = currentKey
            lastNotifyTime = System.currentTimeMillis()
            handler.removeCallbacksAndMessages(null)
            transientPlaybackState = null
            pendingNotify = false
            resetKaraokeState()
            notifyChildrenChanged(ROOT_ID)
            notifyChildrenChanged(SYNC_MENU_ID)
            return
        }

        val win = computeWindow(state)
        val windowChanged = win.start != displayedWindowStart || win.end != displayedWindowEnd
        val lineChanged = win.currentIdx != displayedCurrentIdx
        val karaokeActive = aaKaraokeEnabled && state.status == LyricsStatus.FOUND &&
            state.lines.getOrNull(state.currentIndex)?.words?.isNotEmpty() == true

        if (!windowChanged && !lineChanged && !statusChanged && !karaokeActive) return

        displayedWindowStart = win.start
        displayedWindowEnd = win.end
        displayedCurrentIdx = win.currentIdx
        displayedStatus = state.status

        val now = System.currentTimeMillis()
        val elapsed = now - lastNotifyTime

        if (elapsed >= NOTIFY_THROTTLE_MS) {
            lastNotifyTime = now
            notifyChildrenChanged(ROOT_ID)
            notifyChildrenChanged(SYNC_MENU_ID)
        } else if (!pendingNotify) {
            pendingNotify = true
            handler.postDelayed({
                pendingNotify = false
                lastNotifyTime = System.currentTimeMillis()
                notifyChildrenChanged(ROOT_ID)
                notifyChildrenChanged(SYNC_MENU_ID)
            }, NOTIFY_THROTTLE_MS - elapsed)
        }
    }

    // --- Transport controls forwarding ---

    private inner class SessionCallback : MediaSessionCompat.Callback() {

        override fun onMediaButtonEvent(mediaButtonEvent: Intent?): Boolean {
            if (SystemClock.elapsedRealtime() < mediaTracker.ignoreSelfMediaKeyUntilMs) {
                return false
            }
            val keyEvent: KeyEvent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                mediaButtonEvent?.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
            } else {
                @Suppress("DEPRECATION")
                mediaButtonEvent?.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
            }

            if (keyEvent != null && keyEvent.action == KeyEvent.ACTION_DOWN) {
                when (keyEvent.keyCode) {
                    KeyEvent.KEYCODE_MEDIA_NEXT -> {
                        onSkipToNext()
                        return true
                    }
                    KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                        onSkipToPrevious()
                        return true
                    }
                    KeyEvent.KEYCODE_MEDIA_PLAY -> {
                        onPlay()
                        return true
                    }
                    KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                        onPause()
                        return true
                    }
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                    KeyEvent.KEYCODE_HEADSETHOOK -> {
                        mediaTracker.togglePlayPause(source = "AA_KEY")
                        return true
                    }
                    KeyEvent.KEYCODE_MEDIA_STOP -> {
                        onStop()
                        return true
                    }
                }
            }
            return super.onMediaButtonEvent(mediaButtonEvent)
        }

        override fun onPlay() {
            mediaTracker.play(source = "AA")
        }

        override fun onPause() {
            mediaTracker.pause(source = "AA")
        }

        override fun onSkipToNext() {
            if (mediaTracker.skipToNext(source = "AA")) {
                showSkipFeedback(PlaybackStateCompat.STATE_SKIPPING_TO_NEXT)
            }
        }

        override fun onSkipToPrevious() {
            if (mediaTracker.skipToPrevious(source = "AA")) {
                showSkipFeedback(PlaybackStateCompat.STATE_SKIPPING_TO_PREVIOUS)
            }
        }

        override fun onStop() {
            mediaTracker.stop()
        }

        override fun onSeekTo(pos: Long) {
            mediaTracker.seekTo(pos)
        }

        override fun onPlayFromMediaId(mediaId: String?, extras: Bundle?) {
            if (mediaId == null) return

            when (mediaId) {
                SYNC_MINUS_ID -> {
                    aaOffsetMs -= SYNC_STEP_MS
                    saveAaOffset()
                    return
                }
                SYNC_PLUS_ID -> {
                    aaOffsetMs += SYNC_STEP_MS
                    saveAaOffset()
                    return
                }
                SYNC_RESET_ID -> {
                    aaOffsetMs = 0L
                    saveAaOffset()
                    return
                }
            }

            if (!mediaId.startsWith("line_")) return
            val index = mediaId.removePrefix("line_").toIntOrNull() ?: return
            val state = mediaTracker.state.value
            if (state.status != LyricsStatus.FOUND) return
            val line = state.lines.getOrNull(index) ?: return
            if (line.timeMs > 0) {
                mediaTracker.seekTo(line.timeMs)
            }
        }

        private fun saveAaOffset() {
            getSharedPreferences("auto_lyrics_prefs", MODE_PRIVATE)
                .edit().putLong("aa_offset_ms", aaOffsetMs).apply()
            notifyChildrenChanged(ROOT_ID)
            notifyChildrenChanged(SYNC_MENU_ID)
        }
    }
}
