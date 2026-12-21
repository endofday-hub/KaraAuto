package com.autolyrics.media

import android.app.Notification
import android.app.PendingIntent
import android.content.ComponentName
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import java.util.concurrent.ConcurrentHashMap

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
        Log.d(TAG, "NotificationListenerService connected")
        try {
            sessionManager.addOnActiveSessionsChangedListener(
                sessionsListener,
                ComponentName(this, MediaListenerService::class.java)
            )
            updateSessions()
        } catch (e: SecurityException) {
            Log.w(TAG, "SecurityException registering session listener: ${e.message}")
        }
    }

    override fun onListenerDisconnected() {
        isConnected = false
        Log.d(TAG, "NotificationListenerService disconnected")
        super.onListenerDisconnected()
        try {
            sessionManager.removeOnActiveSessionsChangedListener(sessionsListener)
        } catch (_: Exception) { }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn != null && sbn.packageName != packageName) {
            captureMediaNotification(sbn)
        }
        updateSessions()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn != null && sbn.packageName != packageName) {
            val notif = sbn.notification
            if (isMediaNotification(notif)) {
                notificationActions.remove(sbn.packageName)
                notificationControllers.remove(sbn.packageName)
            }
        }
        updateSessions()
    }

    private fun captureMediaNotification(sbn: StatusBarNotification) {
        val notif = sbn.notification ?: return
        if (!isMediaNotification(notif)) return

        val pkg = sbn.packageName
        val token: MediaSession.Token? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notif.extras?.getParcelable(Notification.EXTRA_MEDIA_SESSION, MediaSession.Token::class.java)
        } else {
            @Suppress("DEPRECATION")
            notif.extras?.getParcelable(Notification.EXTRA_MEDIA_SESSION)
        }
        if (token != null) {
            try {
                notificationControllers[pkg] = MediaController(this, token)
            } catch (_: Exception) { }
        }

        val actions = notif.actions
        if (!actions.isNullOrEmpty()) {
            var prev: PendingIntent? = null
            var playPause: PendingIntent? = null
            var next: PendingIntent? = null

            for (action in actions) {
                val pi = action.actionIntent ?: continue
                val label = action.title?.toString()?.lowercase().orEmpty()
                when {
                    NEXT_KEYWORDS.any { label.contains(it) } -> next = pi
                    PREV_KEYWORDS.any { label.contains(it) } -> prev = pi
                    PLAY_PAUSE_KEYWORDS.any { label.contains(it) } -> playPause = pi
                }
            }

            // Standard Android MediaStyle layouts when titles are missing/icon-only
            if (prev == null && next == null) {
                when (actions.size) {
                    3 -> {
                        prev = actions[0].actionIntent
                        if (playPause == null) playPause = actions[1].actionIntent
                        next = actions[2].actionIntent
                    }
                    5 -> {
                        prev = actions[1].actionIntent
                        if (playPause == null) playPause = actions[2].actionIntent
                        next = actions[3].actionIntent
                    }
                }
            }

            if (prev != null || playPause != null || next != null) {
                notificationActions[pkg] = NotificationMediaActions(prev, playPause, next)
            }
        }
    }

    private fun isMediaNotification(notif: Notification): Boolean {
        val extras = notif.extras ?: return false
        if (extras.containsKey(Notification.EXTRA_MEDIA_SESSION)) return true
        val template = extras.getString(Notification.EXTRA_TEMPLATE).orEmpty()
        return template.contains("MediaStyle", ignoreCase = true)
    }

    private fun updateSessions() {
        try {
            val controllers = sessionManager.getActiveSessions(
                ComponentName(this, MediaListenerService::class.java)
            )
            pickBestSession(controllers)
        } catch (e: SecurityException) {
            Log.w(TAG, "SecurityException getting active sessions: ${e.message}")
        }
    }

    private fun pickBestSession(controllers: List<MediaController>?) {
        val filtered = controllers?.filter { !isIgnoredPackage(it.packageName, packageName) }
        val tracker = MediaTracker.getInstance(this)
        val lastPkg = tracker.getLastMusicPackage()

        if (filtered.isNullOrEmpty()) {
            val fallback = getCachedNotificationControllers().filter { !isIgnoredPackage(it.packageName, packageName) }
            if (fallback.isNotEmpty()) {
                tracker.onMediaSessionChanged(selectBestController(fallback, lastPkg))
                return
            }
            tracker.onMediaSessionChanged(null)
            return
        }

        val best = selectBestController(filtered, lastPkg)
        tracker.onMediaSessionChanged(best)
    }

    data class NotificationMediaActions(
        val prev: PendingIntent?,
        val playPause: PendingIntent?,
        val next: PendingIntent?
    )

    companion object {
        private const val TAG = "KaraAutoMedia"

        @Volatile
        var isConnected: Boolean = false
            private set

        private val notificationActions = ConcurrentHashMap<String, NotificationMediaActions>()
        private val notificationControllers = ConcurrentHashMap<String, MediaController>()

        private val NEXT_KEYWORDS = listOf("next", "다음", "forward", "skip next", "skip_next", "앞으로")
        private val PREV_KEYWORDS = listOf("prev", "previous", "이전", "back", "rewind", "skip prev", "뒤로")
        private val PLAY_PAUSE_KEYWORDS = listOf("play", "pause", "재생", "일시정지", "일시 중지", "중지", "정지")

        private val IGNORED_HOST_PACKAGES = setOf(
            "com.google.android.projection.gearhead", // Android Auto host mirror session
            "com.android.systemui",
            "com.android.bluetooth",
            "com.google.android.gms"
        )

        fun isIgnoredPackage(candidatePkg: String?, ownPkg: String): Boolean {
            if (candidatePkg.isNullOrBlank()) return true
            return candidatePkg == ownPkg || candidatePkg in IGNORED_HOST_PACKAGES
        }

        fun getNotificationActions(packageName: String?): NotificationMediaActions? {
            if (packageName.isNullOrBlank()) return null
            return notificationActions[packageName]
        }

        fun getAnyNotificationActions(preferredPkg: String?): Pair<String, NotificationMediaActions>? {
            if (!preferredPkg.isNullOrBlank()) {
                notificationActions[preferredPkg]?.let { return preferredPkg to it }
            }
            return notificationActions.entries.firstOrNull()?.let { it.key to it.value }
        }

        fun getCachedNotificationControllers(): List<MediaController> {
            return notificationControllers.values.toList()
        }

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
