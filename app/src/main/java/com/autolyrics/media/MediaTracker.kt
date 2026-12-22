package com.autolyrics.media

import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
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

    @Volatile
    var ignoreSelfMediaKeyUntilMs: Long = 0L
        private set

    @Volatile
    var lastTransportDebug: String = "idle"
        private set

    private val _transportDebugFlow = MutableStateFlow("idle")
    val transportDebugFlow: StateFlow<String> = _transportDebugFlow.asStateFlow()

    private fun updateDebug(msg: String) {
        lastTransportDebug = msg
        _transportDebugFlow.value = msg
    }

    fun getControlDiagnosticSummary(): String {
        val ctrl = activeController
        val pkg = ctrl?.packageName ?: "none"
        val actions = ctrl?.playbackState?.actions ?: 0L
        val actFlags = buildString {
            if ((actions and PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0L) append("P")
            if ((actions and PlaybackState.ACTION_PLAY_PAUSE) != 0L ||
                (actions and PlaybackState.ACTION_PLAY) != 0L ||
                (actions and PlaybackState.ACTION_PAUSE) != 0L
            ) append("C")
            if ((actions and PlaybackState.ACTION_SKIP_TO_NEXT) != 0L) append("N")
            if (isEmpty()) append("-")
        }
        val notif = MediaListenerService.getNotificationActions(ctrl?.packageName ?: lastMusicPackage)
        val nFlags = "${if (notif?.prev != null) "P" else "-"}${if (notif?.playPause != null) "C" else "-"}${if (notif?.next != null) "N" else "-"}"
        return "NLS:${if (MediaListenerService.isConnected) "ON" else "OFF"} · $pkg · A:$actFlags · N:$nFlags · $lastTransportDebug"
    }

    fun getActiveController(): MediaController? {
        // Always prefer a fresh active session to avoid talking to a stale/dead controller
        val fresh = queryBestActiveController()
        if (fresh != null) {
            if (activeController?.sessionToken != fresh.sessionToken) {
                onMediaSessionChanged(fresh)
            }
            return fresh
        }
        return activeController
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
                .filter { !MediaListenerService.isIgnoredPackage(it.packageName, appContext.packageName) }
            if (controllers.isNotEmpty()) {
                MediaListenerService.selectBestController(controllers, lastMusicPackage)
            } else {
                val cached = MediaListenerService.getCachedNotificationControllers()
                    .filter { !MediaListenerService.isIgnoredPackage(it.packageName, appContext.packageName) }
                MediaListenerService.selectBestController(cached, lastMusicPackage)
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "queryBestActiveController SecurityException: ${e.message}")
            val cached = MediaListenerService.getCachedNotificationControllers()
                .filter { !MediaListenerService.isIgnoredPackage(it.packageName, appContext.packageName) }
            MediaListenerService.selectBestController(cached, lastMusicPackage)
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

    fun play(source: String = "UI"): Boolean {
        return dispatchPlayPause(targetPlay = true, source = source)
    }

    fun pause(source: String = "UI"): Boolean {
        return dispatchPlayPause(targetPlay = false, source = source)
    }

    private fun dispatchPlayPause(targetPlay: Boolean, source: String): Boolean {
        val label = if (targetPlay) "PLAY" else "PAUSE"
        val keyCode = if (targetPlay) KeyEvent.KEYCODE_MEDIA_PLAY else KeyEvent.KEYCODE_MEDIA_PAUSE
        val actionFlag = if (targetPlay) PlaybackState.ACTION_PLAY else PlaybackState.ACTION_PAUSE

        val controller = getActiveController()
        if (controller != null) {
            val pkg = controller.packageName
            val beforeState = controller.playbackState?.state ?: PlaybackState.STATE_NONE
            val actions = controller.playbackState?.actions ?: 0L
            val advertised = (actions and actionFlag) != 0L || (actions and PlaybackState.ACTION_PLAY_PAUSE) != 0L
            Log.d(TAG, "$source:$label -> pkg=$pkg state=$beforeState advertised=$advertised actions=$actions")

            if (pkg in NOTIFICATION_FIRST_PACKAGES && sendNotificationAction(pkg, ActionType.PLAY_PAUSE)) {
                updateDebug("$source:$label->T3($pkg)")
                schedulePlayPauseFallback(pkg, beforeState, keyCode, label, source, stage = 2, delayMs = 1500L)
                return true
            }

            if (advertised) {
                try {
                    if (targetPlay) controller.transportControls.play()
                    else controller.transportControls.pause()
                    updateDebug("$source:$label->T1($pkg)")
                    schedulePlayPauseFallback(pkg, beforeState, keyCode, label, source, stage = 1, delayMs = 450L)
                    return true
                } catch (e: Exception) {
                    Log.w(TAG, "$label Tier 1 failed: ${e.message}")
                }
            }

            if (sendNotificationAction(pkg, ActionType.PLAY_PAUSE)) {
                updateDebug("$source:$label->T3($pkg)")
                schedulePlayPauseFallback(pkg, beforeState, keyCode, label, source, stage = 2, delayMs = 1500L)
                return true
            }
            if (dispatchMediaKey(controller, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)) {
                updateDebug("$source:$label->T2pp($pkg)")
                schedulePlayPauseFallback(pkg, beforeState, keyCode, label, source, stage = 3, delayMs = 650L)
                return true
            }
        }

        if (sendNotificationAction(lastMusicPackage, ActionType.PLAY_PAUSE)) {
            updateDebug("$source:$label->T3(last)")
            return true
        }
        val sysOk = dispatchSystemMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        updateDebug("$source:$label->T4pp($sysOk)")
        return sysOk
    }

    private fun schedulePlayPauseFallback(
        pkg: String,
        beforeState: Int,
        keyCode: Int,
        label: String,
        source: String,
        stage: Int,
        delayMs: Long = 450L
    ) {
        handler.postDelayed({
            val fresh = queryBestActiveController()
            val afterState = fresh?.playbackState?.state ?: PlaybackState.STATE_NONE
            if (fresh == null || fresh.packageName != pkg || afterState != beforeState) {
                return@postDelayed
            }
            Log.d(TAG, "$source:$label no state change (stage=$stage) after ${delayMs}ms -> trying next fallback")
            when (stage) {
                1 -> {
                    if (sendNotificationAction(pkg, ActionType.PLAY_PAUSE)) {
                        updateDebug("$source:$label->T1x->T3")
                        schedulePlayPauseFallback(pkg, beforeState, keyCode, label, source, stage = 2, delayMs = 1500L)
                    } else {
                        // Immediately try Tier 2 on the target controller (skip empty wait)
                        val ok = dispatchMediaKey(fresh, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) ||
                            dispatchMediaKey(fresh, keyCode)
                        if (ok) {
                            updateDebug("$source:$label->T1x->T2pp")
                            schedulePlayPauseFallback(pkg, beforeState, keyCode, label, source, stage = 3, delayMs = 650L)
                        } else {
                            updateDebug("$source:$label->T1x->fail")
                        }
                    }
                }
                2 -> {
                    // Many players (including Apple Music) respond to KEYCODE_MEDIA_PLAY_PAUSE rather than PLAY/PAUSE
                    val ok = dispatchMediaKey(fresh, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) ||
                        dispatchMediaKey(fresh, keyCode)
                    if (ok) {
                        updateDebug("$source:$label->T2pp")
                        schedulePlayPauseFallback(pkg, beforeState, keyCode, label, source, stage = 3, delayMs = 650L)
                    } else {
                        updateDebug("$source:$label->T2pp->fail")
                    }
                }
                3 -> {
                    // Do NOT fire global AudioManager.dispatchMediaKeyEvent when targeting a specific app,
                    // because Android routes it to whichever other app holds the system media button session.
                    Log.w(TAG, "$source:$label all targeted tiers exhausted for $pkg")
                    updateDebug("$source:$label->noresp($pkg)")
                }
            }
        }, delayMs)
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

    fun togglePlayPause(source: String = "UI"): Boolean {
        val controller = getActiveController()
        val isPlaying = controller?.playbackState?.state == PlaybackState.STATE_PLAYING
        return if (isPlaying) pause(source) else play(source)
    }

    fun skipToNext(source: String = "UI"): Boolean {
        return dispatchSkip(
            actionFlag = PlaybackState.ACTION_SKIP_TO_NEXT,
            keyCode = KeyEvent.KEYCODE_MEDIA_NEXT,
            actionType = ActionType.NEXT,
            source = source
        ) { it.transportControls.skipToNext() }
    }

    fun skipToPrevious(source: String = "UI"): Boolean {
        return dispatchSkip(
            actionFlag = PlaybackState.ACTION_SKIP_TO_PREVIOUS,
            keyCode = KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            actionType = ActionType.PREV,
            source = source
        ) { it.transportControls.skipToPrevious() }
    }

    private enum class ActionType { PREV, PLAY_PAUSE, NEXT }

    private fun dispatchSkip(
        actionFlag: Long,
        keyCode: Int,
        actionType: ActionType,
        source: String,
        transportCall: (MediaController) -> Unit
    ): Boolean {
        val controller = getActiveController()
        if (controller != null) {
            val pkg = controller.packageName
            val beforeState = controller.playbackState?.state ?: PlaybackState.STATE_NONE
            val beforePos = controller.playbackState?.position ?: -1L
            val beforeTitle = controller.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
                ?: controller.metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            val actions = controller.playbackState?.actions ?: 0L
            val advertised = (actions and actionFlag) != 0L
            Log.d(TAG, "$source:skip($actionType) -> pkg=$pkg advertised=$advertised actions=$actions state=$beforeState pos=$beforePos")

            // Players like Apple Music ignore transportControls and respond immediately to notification PendingIntent
            if (pkg in NOTIFICATION_FIRST_PACKAGES && sendNotificationAction(pkg, actionType)) {
                updateDebug("$source:$actionType->T3($pkg)")
                scheduleSkipFallback(
                    pkg, beforeState, beforePos, beforeTitle, keyCode, actionType, source,
                    delayMs = 1200L, fallbackToT3 = false, transportCall = transportCall
                )
                return true
            }

            // Tier 1: TransportControls + auto-verify fallback if silently ignored
            if (advertised) {
                try {
                    transportCall(controller)
                    updateDebug("$source:$actionType->T1($pkg)")
                    scheduleSkipFallback(
                        pkg, beforeState, beforePos, beforeTitle, keyCode, actionType, source,
                        delayMs = 650L, fallbackToT3 = true, transportCall = transportCall
                    )
                    return true
                } catch (e: Exception) {
                    Log.w(TAG, "Tier 1 transportControls failed for $pkg: ${e.message}")
                }
            }

            // Tier 3: Notification PendingIntent (reliable on Apple Music / Bugs / YTM / Spotify)
            if (sendNotificationAction(pkg, actionType)) {
                updateDebug("$source:$actionType->T3($pkg)")
                return true
            }

            // Tier 2: Properly timestamped MediaController media button event
            if (dispatchMediaKey(controller, keyCode)) {
                updateDebug("$source:$actionType->T2($pkg)")
                return true
            }

            try {
                transportCall(controller)
                updateDebug("$source:$actionType->T1u($pkg)")
                return true
            } catch (_: Exception) { }
        }

        if (sendNotificationAction(lastMusicPackage, actionType)) {
            updateDebug("$source:$actionType->T3(last)")
            return true
        }

        val sysOk = dispatchSystemMediaKey(keyCode)
        updateDebug("$source:$actionType->T4($sysOk)")
        return sysOk
    }

    private fun scheduleSkipFallback(
        pkg: String,
        beforeState: Int,
        beforePos: Long,
        beforeTitle: String?,
        keyCode: Int,
        actionType: ActionType,
        source: String,
        delayMs: Long = 650L,
        fallbackToT3: Boolean = true,
        transportCall: ((MediaController) -> Unit)? = null
    ) {
        handler.postDelayed({
            val fresh = queryBestActiveController() ?: return@postDelayed
            if (fresh.packageName != pkg) return@postDelayed
            val afterState = fresh.playbackState?.state ?: PlaybackState.STATE_NONE
            val afterPos = fresh.playbackState?.position ?: -1L
            val afterTitle = fresh.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
                ?: fresh.metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)

            val trackChanged = afterTitle != beforeTitle
            val stateChanged = afterState != beforeState
            val posJumped = beforePos >= 0L && afterPos >= 0L && (afterPos < beforePos - 1000L || afterPos > beforePos + 3000L)

            if (!trackChanged && !stateChanged && !posJumped) {
                Log.d(TAG, "$source:skip($actionType) ignored by $pkg after ${delayMs}ms -> trying fallback")
                if (fallbackToT3 && sendNotificationAction(pkg, actionType)) {
                    updateDebug("$source:$actionType->T1x->T3")
                } else if (dispatchMediaKey(fresh, keyCode)) {
                    updateDebug("$source:$actionType->T2")
                } else if (transportCall != null) {
                    try {
                        transportCall(fresh)
                        updateDebug("$source:$actionType->T1fb")
                    } catch (_: Exception) {
                        Log.w(TAG, "$source:skip($actionType) all targeted tiers exhausted for $pkg")
                        updateDebug("$source:$actionType->noresp($pkg)")
                    }
                } else {
                    Log.w(TAG, "$source:skip($actionType) all targeted tiers exhausted for $pkg")
                    updateDebug("$source:$actionType->noresp($pkg)")
                }
            }
        }, delayMs)
    }

    private fun sendNotificationAction(preferredPkg: String?, type: ActionType): Boolean {
        val pair = if (!preferredPkg.isNullOrBlank()) {
            MediaListenerService.getNotificationActions(preferredPkg)?.let { preferredPkg to it }
        } else {
            MediaListenerService.getAnyNotificationActions(null)
        } ?: run {
            Log.d(TAG, "Tier 3 skipped: no notification actions for $preferredPkg")
            return false
        }
        val (pkg, actions) = pair
        val pi = when (type) {
            ActionType.PREV -> actions.prev
            ActionType.PLAY_PAUSE -> actions.playPause
            ActionType.NEXT -> actions.next
        } ?: run {
            Log.d(TAG, "Tier 3 skipped: $type action missing for $pkg")
            return false
        }
        return try {
            pi.send()
            Log.d(TAG, "Tier 3 Notification PendingIntent sent ($pkg / $type)")
            true
        } catch (e: Exception) {
            Log.w(TAG, "Notification PendingIntent send failed ($pkg / $type): ${e.message}")
            false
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
            val now = SystemClock.uptimeMillis()
            val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0)
            val up = KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0)
            val downOk = controller.dispatchMediaButtonEvent(down)
            val upOk = controller.dispatchMediaButtonEvent(up)
            Log.d(TAG, "Tier 2 dispatchMediaButtonEvent(${controller.packageName}, key=$keyCode): down=$downOk up=$upOk")
            downOk || upOk
        } catch (e: Exception) {
            Log.w(TAG, "dispatchMediaButtonEvent failed: ${e.message}")
            false
        }
    }

    private fun dispatchSystemMediaKey(keyCode: Int): Boolean {
        return try {
            val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                ?: return false
            ignoreSelfMediaKeyUntilMs = SystemClock.elapsedRealtime() + 600L
            val now = SystemClock.uptimeMillis()
            audioManager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
            audioManager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
            Log.d(TAG, "Tier 4 AudioManager.dispatchMediaKeyEvent sent ($keyCode)")
            true
        } catch (e: Exception) {
            Log.w(TAG, "AudioManager.dispatchMediaKeyEvent failed: ${e.message}")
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
        private const val TAG = "KaraAutoMedia"
        private const val TRACK_CHANGE_DEBOUNCE_MS = 250L

        // Players verified to ignore MediaController.transportControls while responding immediately to MediaStyle PendingIntents
        private val NOTIFICATION_FIRST_PACKAGES = setOf(
            "com.apple.android.music"
        )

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
