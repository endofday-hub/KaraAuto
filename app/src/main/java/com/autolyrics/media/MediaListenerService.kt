package com.autolyrics.media

import android.content.ComponentName
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class MediaListenerService : NotificationListenerService() {

    private lateinit var sessionManager: MediaSessionManager

    private val sessionsListener =
        MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
            pickBestSession(controllers)
        }

    override fun onCreate() {
        super.onCreate()
        sessionManager = getSystemService(MEDIA_SESSION_SERVICE) as MediaSessionManager
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        isConnected = true
        try {
            sessionManager.addOnActiveSessionsChangedListener(
                sessionsListener,
                ComponentName(this, MediaListenerService::class.java)
            )
            updateSessions()
        } catch (_: SecurityException) { }
    }

    override fun onListenerDisconnected() {
        isConnected = false
        super.onListenerDisconnected()
        try {
            sessionManager.removeOnActiveSessionsChangedListener(sessionsListener)
        } catch (_: Exception) { }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        updateSessions()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        updateSessions()
    }

    private fun updateSessions() {
        try {
            val controllers = sessionManager.getActiveSessions(
                ComponentName(this, MediaListenerService::class.java)
            )
            pickBestSession(controllers)
        } catch (_: SecurityException) { }
    }

    private fun pickBestSession(controllers: List<MediaController>?) {
        val filtered = controllers?.filter { it.packageName != packageName }
        if (filtered.isNullOrEmpty()) {
            MediaTracker.getInstance(this).onMediaSessionChanged(null)
            return
        }

        val tracker = MediaTracker.getInstance(this)
        val lastPkg = tracker.getLastMusicPackage()

        val best = selectBestController(filtered, lastPkg)
        tracker.onMediaSessionChanged(best)
    }

    companion object {
        @Volatile
        var isConnected: Boolean = false
            private set

        private val PREFERRED_MUSIC_PACKAGES = setOf(
            "com.google.android.apps.youtube.music",
            "com.google.android.youtube",
            "app.revanced.android.youtube",
            "app.revanced.android.apps.youtube.music",
            "app.rvx.android.youtube",
            "app.rvx.android.apps.youtube.music",
            "com.apple.android.music",
            "com.spotify.music",
            "com.iloen.melon",
            "com.ktmusic.geniemusic",
            "com.neowiz.android.bugs",
            "com.naver.vibe",
            "skplanet.musicmate",
            "com.sec.android.app.music",
            "com.maxmpz.audioplayer"
        )

        private val ACTIVE_STATES = setOf(
            PlaybackState.STATE_PLAYING,
            PlaybackState.STATE_BUFFERING,
            PlaybackState.STATE_CONNECTING,
            PlaybackState.STATE_FAST_FORWARDING,
            PlaybackState.STATE_REWINDING,
            PlaybackState.STATE_SKIPPING_TO_NEXT,
            PlaybackState.STATE_SKIPPING_TO_PREVIOUS
        )

        fun selectBestController(
            controllers: List<MediaController>,
            lastMusicPackage: String?
        ): MediaController? {
            if (controllers.isEmpty()) return null
            return controllers.maxByOrNull { scoreController(it, lastMusicPackage) }
        }

        private fun scoreController(
            controller: MediaController,
            lastMusicPackage: String?
        ): Int {
            var score = 0
            val pb = controller.playbackState
            val state = pb?.state ?: PlaybackState.STATE_NONE
            val actions = pb?.actions ?: 0L
            val meta = controller.metadata
            val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)
                ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            val duration = meta?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L

            when (state) {
                PlaybackState.STATE_PLAYING -> score += 100
                in ACTIVE_STATES -> score += 75
                PlaybackState.STATE_PAUSED -> score += 35
                PlaybackState.STATE_STOPPED -> score += 5
            }

            if (controller.packageName in PREFERRED_MUSIC_PACKAGES) score += 25
            if (lastMusicPackage != null && controller.packageName == lastMusicPackage) score += 20
            if (!title.isNullOrBlank()) score += 15
            if (duration > 0L) score += 10

            val supportsSkip = (actions and PlaybackState.ACTION_SKIP_TO_NEXT) != 0L ||
                (actions and PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0L
            if (supportsSkip) score += 15
            if ((actions and PlaybackState.ACTION_PLAY_PAUSE) != 0L) score += 5

            return score
        }
    }
}
