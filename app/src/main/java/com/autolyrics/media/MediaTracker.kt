package com.autolyrics.media

import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import com.autolyrics.lyrics.LyricsCache
import com.autolyrics.lyrics.LyricsTranslator
import com.autolyrics.lyrics.MetadataCleaner
import com.autolyrics.lyrics.pronunciation.LyricsPronunciation
import com.autolyrics.lyrics.provider.LyricsAggregator
import com.autolyrics.model.LyricLine
import com.autolyrics.model.LyricsState
import com.autolyrics.model.LyricsStatus
import com.autolyrics.model.TrackInfo
import com.autolyrics.util.AlbumColorExtractor
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class MediaTracker private constructor(context: Context) {

    private val appContext: Context = context.applicationContext
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val handler = Handler(Looper.getMainLooper())
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences("auto_lyrics_prefs", Context.MODE_PRIVATE)
    private val lyricsCache = LyricsCache(appContext)
    private val lyricsAggregator = LyricsAggregator.createDefault(prefs)

    private val _state = MutableStateFlow(LyricsState())
    val state: StateFlow<LyricsState> = _state.asStateFlow()

    @Volatile
    private var activeController: MediaController? = null

    @Volatile
    private var lastMusicPackage: String? = null

    private var lastPositionMs: Long = 0
    private var lastPositionUpdateTime: Long = 0
    private var playbackSpeed: Float = 1.0f
    private var fetchJob: Job? = null
    private var prefetchJob: Job? = null
    private var artJob: Job? = null
    private var translationJob: Job? = null
    private var pendingTrack: TrackInfo? = null
    private var pendingArt: Bitmap? = null
    private var lyricsOffsetMs: Long = 0L

    init {
        lyricsOffsetMs = prefs.getLong("lyrics_offset_ms", 0L)
        lastMusicPackage = prefs.getString("last_music_package", null)
        _state.value = _state.value.copy(offsetMs = lyricsOffsetMs)
    }

    private val positionChecker = object : Runnable {
        override fun run() {
            updateCurrentPosition()
            if (_state.value.isPlaying) {
                handler.postDelayed(this, 150)
            }
        }
    }

    private val trackChangeRunnable = Runnable {
        val track = pendingTrack ?: return@Runnable
        val art = pendingArt
        val current = _state.value.track
        if (track.title == current?.title && track.artist == current.artist) return@Runnable

        translationJob?.cancel()
        _state.value = _state.value.copy(
            track = track,
            lines = emptyList(),
            currentIndex = -1,
            currentWordIndex = -1,
            status = LyricsStatus.LOADING,
            source = "",
            albumArt = art,
            albumColors = null,
            translatedLines = null,
            detectedLanguage = null
        )
        fetchLyrics(track)
        extractAlbumColors(art)
    }

    private val mediaCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            handleMetadataChanged(metadata)
        }

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            handlePlaybackStateChanged(state)
        }

        override fun onSessionDestroyed() {
            val replacement = queryBestActiveController()
            onMediaSessionChanged(replacement)
        }
    }

    fun getActiveController(): MediaController? {
        val current = activeController
        if (current != null) return current
        return queryBestActiveController()?.also {
            onMediaSessionChanged(it)
        }
    }

    fun getLastMusicPackage(): String? = lastMusicPackage

    fun getTargetPlaybackActions(): Long {
        val ctrl = activeController ?: return 0L
        return ctrl.playbackState?.actions ?: 0L
    }

    fun queryBestActiveController(): MediaController? {
        val sessionManager = appContext.getSystemService(Context.MEDIA_SESSION_SERVICE)
            as? MediaSessionManager ?: return null
        return try {
            val component = ComponentName(appContext, MediaListenerService::class.java)
            val controllers = sessionManager.getActiveSessions(component)
                .filter { it.packageName != appContext.packageName }
            MediaListenerService.selectBestController(controllers, lastMusicPackage)
        } catch (_: SecurityException) {
            null
        }
    }

    fun adjustOffset(deltaMs: Long) {
        lyricsOffsetMs += deltaMs
        prefs.edit().putLong("lyrics_offset_ms", lyricsOffsetMs).apply()
        _state.value = _state.value.copy(offsetMs = lyricsOffsetMs)
        updateCurrentPosition()
    }

    fun resetOffset() {
        lyricsOffsetMs = 0L
        prefs.edit().putLong("lyrics_offset_ms", 0L).apply()
        _state.value = _state.value.copy(offsetMs = lyricsOffsetMs)
        updateCurrentPosition()
    }

    fun setOffset(ms: Long) {
        lyricsOffsetMs = ms
        prefs.edit().putLong("lyrics_offset_ms", lyricsOffsetMs).apply()
        _state.value = _state.value.copy(offsetMs = lyricsOffsetMs)
        updateCurrentPosition()
    }

    fun resumePlayback() {
        play()
    }

    fun play(): Boolean {
        val controller = getActiveController() ?: return false
        return try {
            controller.transportControls.play()
            if ((controller.playbackState?.actions ?: 0L) and PlaybackState.ACTION_PLAY == 0L) {
                dispatchMediaKey(controller, KeyEvent.KEYCODE_MEDIA_PLAY)
            }
            true
        } catch (_: Exception) {
            dispatchMediaKey(controller, KeyEvent.KEYCODE_MEDIA_PLAY)
        }
    }

    fun pause(): Boolean {
        val controller = getActiveController() ?: return false
        return try {
            controller.transportControls.pause()
            if ((controller.playbackState?.actions ?: 0L) and PlaybackState.ACTION_PAUSE == 0L) {
                dispatchMediaKey(controller, KeyEvent.KEYCODE_MEDIA_PAUSE)
            }
            true
        } catch (_: Exception) {
            dispatchMediaKey(controller, KeyEvent.KEYCODE_MEDIA_PAUSE)
        }
    }

    fun stop(): Boolean {
        val controller = getActiveController() ?: return false
        return try {
            controller.transportControls.stop()
            true
        } catch (_: Exception) {
            dispatchMediaKey(controller, KeyEvent.KEYCODE_MEDIA_STOP)
        }
    }

    fun togglePlayPause(): Boolean {
        val controller = getActiveController() ?: return false
        val isPlaying = controller.playbackState?.state == PlaybackState.STATE_PLAYING
        return if (isPlaying) pause() else play()
    }

    fun skipToNext(): Boolean {
        val controller = getActiveController() ?: return false
        val actions = controller.playbackState?.actions ?: 0L
        return try {
            controller.transportControls.skipToNext()
            if ((actions and PlaybackState.ACTION_SKIP_TO_NEXT) == 0L) {
                dispatchMediaKey(controller, KeyEvent.KEYCODE_MEDIA_NEXT)
            }
            true
        } catch (_: Exception) {
            dispatchMediaKey(controller, KeyEvent.KEYCODE_MEDIA_NEXT)
        }
    }

    fun skipToPrevious(): Boolean {
        val controller = getActiveController() ?: return false
        val actions = controller.playbackState?.actions ?: 0L
        return try {
            controller.transportControls.skipToPrevious()
            if ((actions and PlaybackState.ACTION_SKIP_TO_PREVIOUS) == 0L) {
                dispatchMediaKey(controller, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            }
            true
        } catch (_: Exception) {
            dispatchMediaKey(controller, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        }
    }

    fun seekTo(posMs: Long): Boolean {
        val controller = getActiveController() ?: return false
        return try {
            controller.transportControls.seekTo(posMs.coerceAtLeast(0L))
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun dispatchMediaKey(controller: MediaController, keyCode: Int): Boolean {
        return try {
            val down = KeyEvent(KeyEvent.ACTION_DOWN, keyCode)
            val up = KeyEvent(KeyEvent.ACTION_UP, keyCode)
            controller.dispatchMediaButtonEvent(down)
            controller.dispatchMediaButtonEvent(up)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun refetchCurrentLyrics() {
        val track = _state.value.track ?: return
        _state.value = _state.value.copy(
            status = LyricsStatus.LOADING,
            source = "",
            translatedLines = null,
            detectedLanguage = null
        )
        fetchLyrics(track, bypassCache = true)
    }

    fun retranslateCurrentLyrics() {
        val current = _state.value
        val track = current.track ?: return
        if (current.lines.isEmpty()) return
        val mode = getEffectiveSubtitleMode()
        if (mode == LyricsPronunciation.MODE_OFF) {
            translationJob?.cancel()
            _state.value = current.copy(translatedLines = null, detectedLanguage = null)
        } else {
            _state.value = current.copy(translatedLines = null, detectedLanguage = null)
            translateIfNeeded(current.lines, track)
        }
    }

    fun getCurrentPositionMs(): Long {
        val basePos = if (!_state.value.isPlaying) {
            lastPositionMs
        } else {
            val elapsed = SystemClock.elapsedRealtime() - lastPositionUpdateTime
            lastPositionMs + (elapsed * playbackSpeed).toLong()
        }
        return basePos + lyricsOffsetMs
    }

    private fun updateCurrentPosition() {
        val currentState = _state.value
        val lines = currentState.lines
        if (lines.isEmpty() || currentState.status != LyricsStatus.FOUND) return

        val posMs = getCurrentPositionMs()

        var newLineIndex = -1
        for (i in lines.indices) {
            if (lines[i].timeMs <= posMs) {
                newLineIndex = i
            } else {
                break
            }
        }

        var newWordIndex = -1
        if (newLineIndex >= 0) {
            val words = lines[newLineIndex].words
            if (words.isNotEmpty()) {
                for (i in words.indices) {
                    if (words[i].timeMs <= posMs) {
                        newWordIndex = i
                    } else {
                        break
                    }
                }
            }
        }

        if (newLineIndex != currentState.currentIndex || newWordIndex != currentState.currentWordIndex) {
            _state.value = currentState.copy(
                currentIndex = newLineIndex,
                currentWordIndex = newWordIndex
            )
        }
    }

    fun onMediaSessionChanged(controller: MediaController?) {
        if (controller != null && activeController?.sessionToken == controller.sessionToken) {
            handleMetadataChanged(controller.metadata)
            handlePlaybackStateChanged(controller.playbackState)
            return
        }

        activeController?.unregisterCallback(mediaCallback)
        activeController = controller

        if (controller == null) {
            handler.removeCallbacks(positionChecker)
            handler.removeCallbacks(trackChangeRunnable)
            artJob?.cancel()
            _state.value = LyricsState(offsetMs = lyricsOffsetMs)
            return
        }

        val pkg = controller.packageName
        if (pkg.isNotBlank() && pkg != appContext.packageName) {
            lastMusicPackage = pkg
            prefs.edit().putString("last_music_package", pkg).apply()
        }

        controller.registerCallback(mediaCallback)
        handleMetadataChanged(controller.metadata)
        handlePlaybackStateChanged(controller.playbackState)
    }

    private fun handleMetadataChanged(metadata: MediaMetadata?) {
        if (metadata == null) return

        val rawTitle = metadata.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            ?: return
        val rawArtist = metadata.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: metadata.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: ""
        val rawAlbum = metadata.getString(MediaMetadata.METADATA_KEY_ALBUM) ?: ""
        val duration = metadata.getLong(MediaMetadata.METADATA_KEY_DURATION)

        val resolved = MetadataCleaner.resolveTrackPair(
            rawTitle = rawTitle,
            rawArtist = rawArtist,
            packageName = activeController?.packageName
        )
        val title = resolved.title
        val artist = resolved.artist
        val album = MetadataCleaner.cleanAlbum(rawAlbum)

        val art = metadata.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: metadata.getBitmap(MediaMetadata.METADATA_KEY_ART)

        val newTrack = TrackInfo(title, artist, album, duration)
        val current = _state.value.track

        if (current != null && newTrack.title == current.title && newTrack.artist == current.artist) {
            val needsArt = art != null && _state.value.albumArt == null
            val needsDuration = duration > 0L && current.durationMs <= 0L
            if (needsArt || needsDuration) {
                _state.value = _state.value.copy(
                    track = if (needsDuration) newTrack else current,
                    albumArt = if (needsArt) art else _state.value.albumArt
                )
                if (needsArt) extractAlbumColors(art)
            }
            return
        }

        pendingTrack = newTrack
        pendingArt = art
        handler.removeCallbacks(trackChangeRunnable)
        handler.postDelayed(trackChangeRunnable, TRACK_CHANGE_DEBOUNCE_MS)
    }

    private fun extractAlbumColors(bitmap: Bitmap?) {
        artJob?.cancel()
        if (bitmap == null) return
        artJob = scope.launch(Dispatchers.Default) {
            val colors = AlbumColorExtractor.extract(bitmap)
            withContext(Dispatchers.Main) {
                _state.value = _state.value.copy(albumColors = colors)
            }
        }
    }

    private fun handlePlaybackStateChanged(pbState: PlaybackState?) {
        if (pbState == null) return

        val isPlaying = pbState.state == PlaybackState.STATE_PLAYING
        lastPositionMs = pbState.position
        lastPositionUpdateTime = pbState.lastPositionUpdateTime
        if (lastPositionUpdateTime == 0L) {
            lastPositionUpdateTime = SystemClock.elapsedRealtime()
        }
        playbackSpeed = if (pbState.playbackSpeed > 0) pbState.playbackSpeed else 1.0f

        _state.value = _state.value.copy(isPlaying = isPlaying)

        handler.removeCallbacks(positionChecker)
        if (isPlaying) {
            handler.post(positionChecker)
        } else {
            updateCurrentPosition()
        }
    }

    private fun fetchLyrics(track: TrackInfo, bypassCache: Boolean = false) {
        fetchJob?.cancel()
        fetchJob = scope.launch(Dispatchers.IO) {
            try {
                val cached = if (!bypassCache) lyricsCache.get(track.title, track.artist) else null
                if (cached != null) {
                    val (lines, status, source) = cached
                    withContext(Dispatchers.Main) {
                        if (_state.value.track != track) return@withContext
                        _state.value = _state.value.copy(
                            lines = lines,
                            currentIndex = -1,
                            currentWordIndex = -1,
                            status = status,
                            source = "$source (cached)"
                        )
                        if (status == LyricsStatus.FOUND) {
                            updateCurrentPosition()
                        }
                        translateIfNeeded(lines, track)
                    }

                    val ttl = if (status == LyricsStatus.FOUND) {
                        LyricsCache.SYNCED_TTL_MS
                    } else {
                        LyricsCache.PLAIN_TTL_MS
                    }
                    val cacheAge = lyricsCache.getAge(track.title, track.artist)
                    if (cacheAge < ttl) {
                        prefetchNextSong()
                        return@launch
                    }
                }

                val result = lyricsAggregator.fetchBest(track)

                withContext(Dispatchers.Main) {
                    if (_state.value.track != track) return@withContext

                    if (result != null) {
                        val shouldReplace = cached == null ||
                            result.status == LyricsStatus.FOUND ||
                            cached.second != LyricsStatus.FOUND
                        if (shouldReplace) {
                            lyricsCache.put(track.title, track.artist, result.lines, result.status, result.source)
                            _state.value = _state.value.copy(
                                lines = result.lines,
                                currentIndex = -1,
                                currentWordIndex = -1,
                                status = result.status,
                                source = result.source
                            )
                            if (result.status == LyricsStatus.FOUND) {
                                updateCurrentPosition()
                            }
                            translateIfNeeded(result.lines, track)
                        }
                    } else if (cached == null) {
                        _state.value = _state.value.copy(
                            status = LyricsStatus.NOT_FOUND,
                            source = ""
                        )
                    }
                }

                prefetchNextSong()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    if (_state.value.track == track && _state.value.status == LyricsStatus.LOADING) {
                        _state.value = _state.value.copy(
                            status = LyricsStatus.ERROR,
                            source = ""
                        )
                    }
                }
            }
        }
    }

    private fun prefetchNextSong() {
        prefetchJob?.cancel()
        prefetchJob = scope.launch(Dispatchers.IO) {
            try {
                val controller = activeController ?: return@launch
                val queue = controller.queue ?: return@launch
                val currentTitle = _state.value.track?.title ?: return@launch
                val currentArtist = _state.value.track?.artist ?: return@launch

                var foundCurrent = false
                for (item in queue) {
                    val desc = item.description
                    val title = MetadataCleaner.cleanTitle(desc.title?.toString() ?: continue)
                    val artist = MetadataCleaner.cleanArtist(desc.subtitle?.toString() ?: "")

                    if (!foundCurrent) {
                        if (title.equals(currentTitle, ignoreCase = true) &&
                            artist.equals(currentArtist, ignoreCase = true)
                        ) {
                            foundCurrent = true
                        }
                        continue
                    }

                    if (lyricsCache.get(title, artist) != null) return@launch

                    val nextTrack = TrackInfo(title, artist, "", 0)
                    val result = lyricsAggregator.fetchBest(nextTrack)
                    if (result != null) {
                        lyricsCache.put(title, artist, result.lines, result.status, result.source)
                    }
                    return@launch
                }
            } catch (_: Exception) {
                // prefetch failures are non-fatal
            }
        }
    }

    private fun getEffectiveSubtitleMode(): String {
        val explicit = prefs.getString("subtitle_mode", null)
        if (!explicit.isNullOrBlank()) return explicit
        return if (prefs.getBoolean("translation_enabled", true)) {
            LyricsPronunciation.MODE_TRANSLATE
        } else {
            LyricsPronunciation.MODE_OFF
        }
    }

    private fun getEffectiveTranslationTarget(): String {
        if (!prefs.getBoolean("translation_enabled", true)) return "ko"
        return prefs.getString("translation_target_lang", "ko") ?: "ko"
    }

    private fun translateIfNeeded(lines: List<LyricLine>, track: TrackInfo) {
        val mode = getEffectiveSubtitleMode()
        if (mode == LyricsPronunciation.MODE_OFF) return
        translationJob?.cancel()
        translationJob = scope.launch(Dispatchers.IO) {
            try {
                val result = when (mode) {
                    LyricsPronunciation.MODE_PRON_KO,
                    LyricsPronunciation.MODE_PRON_EN -> {
                        LyricsPronunciation.convertLines(appContext, lines, mode)
                    }
                    LyricsPronunciation.MODE_TRANSLATE -> {
                        val targetLang = getEffectiveTranslationTarget()
                        LyricsTranslator.translateLines(lines, targetLang)
                    }
                    else -> null
                } ?: return@launch
                withContext(Dispatchers.Main) {
                    if (_state.value.track == track) {
                        _state.value = _state.value.copy(
                            translatedLines = result.translatedLines,
                            detectedLanguage = result.detectedLanguage
                        )
                    }
                }
            } catch (_: Exception) { }
        }
    }

    companion object {
        private const val TRACK_CHANGE_DEBOUNCE_MS = 250L

        @Volatile
        private var instance: MediaTracker? = null

        fun init(context: Context) {
            getInstance(context)
        }

        fun getInstance(context: Context): MediaTracker {
            return instance ?: synchronized(this) {
                instance ?: MediaTracker(context.applicationContext).also { instance = it }
            }
        }
    }
}
