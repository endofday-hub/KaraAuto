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
            // Capture already-posted media notifications (e.g. after app update/rebind)
            try {
                activeNotifications?.forEach { sbn ->
                    if (sbn != null && sbn.packageName != packageName) {
                        captureMediaNotification(sbn)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed scanning active notifications: ${e.message}")
            }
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
            val titles = actions.map { it.title?.toString().orEmpty() }
            val compactActions = notif.extras?.getIntArray(Notification.EXTRA_COMPACT_ACTIONS)
            val slots = parseNotificationActionSlots(titles, compactActions)

            var prev = slots.prevIndex?.let { actions.getOrNull(it)?.actionIntent }
            var playPause = slots.playPauseIndex?.let { actions.getOrNull(it)?.actionIntent }
            var next = slots.nextIndex?.let { actions.getOrNull(it)?.actionIntent }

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
                Log.d(
                    TAG,
                    "Captured actions for $pkg: prev=${slots.prevIndex}(${slots.prevIndex?.let { titles.getOrNull(it) }}) " +
                        "pp=${slots.playPauseIndex}(${slots.playPauseIndex?.let { titles.getOrNull(it) }}) " +
                        "next=${slots.nextIndex}(${slots.nextIndex?.let { titles.getOrNull(it) }}) " +
                        "total=${actions.size} compact=${compactActions?.toList()}"
                )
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

    data class NotificationActionSlots(
        val prevIndex: Int? = null,
        val playPauseIndex: Int? = null,
        val nextIndex: Int? = null
    )

    companion object {
        private const val TAG = "KaraAutoMedia"

        @Volatile
        var isConnected: Boolean = false
            private set

        private val notificationActions = ConcurrentHashMap<String, NotificationMediaActions>()
        private val notificationControllers = ConcurrentHashMap<String, MediaController>()

        private val NEXT_KEYWORDS = listOf("next", "다음", "다음 항목", "forward", "skip next", "skip_next", "앞으로")
        private val PREV_KEYWORDS = listOf("prev", "previous", "이전", "이전 항목", "back", "rewind", "skip prev", "skip_previous", "뒤로")
        private val PLAY_PAUSE_KEYWORDS = listOf("play", "pause", "재생", "일시정지", "일시 중지", "중지", "정지")
        private val EXCLUDED_ACTION_KEYWORDS = listOf(
            "임의", "자동", "셔플", "shuffle", "autoplay", "auto play", "auto-play",
            "반복", "repeat", "보관함", "library", "즐겨찾기", "favorite", "좋아요", "like",
            "스테이션", "station", "라디오", "radio", "배속", "speed", "가사", "lyrics"
        )

        /**
         * Resolves which notification action indices correspond to prev / playPause / next.
         * Inspects compactActions first, skips false-positive controls (e.g. "임의 재생", "자동 재생", "Autoplay"),
         * and never overwrites a slot once matched.
         */
        fun parseNotificationActionSlots(
            titles: List<String>,
            compactActions: IntArray? = null
        ): NotificationActionSlots {
            var prevIdx: Int? = null
            var playPauseIdx: Int? = null
            var nextIdx: Int? = null

            val orderedIndices = LinkedHashSet<Int>()
            compactActions?.forEach { idx ->
                if (idx in titles.indices) orderedIndices.add(idx)
            }
            for (i in titles.indices) {
                orderedIndices.add(i)
            }

            for (i in orderedIndices) {
                val label = titles[i].trim().lowercase()
                if (label.isEmpty()) continue
                if (EXCLUDED_ACTION_KEYWORDS.any { label.contains(it) }) continue

                when {
                    NEXT_KEYWORDS.any { label.contains(it) } -> {
                        if (nextIdx == null) nextIdx = i
                    }
                    PREV_KEYWORDS.any { label.contains(it) } -> {
                        if (prevIdx == null) prevIdx = i
                    }
                    PLAY_PAUSE_KEYWORDS.any { label.contains(it) } -> {
                        if (playPauseIdx == null) playPauseIdx = i
                    }
                }
            }

            return NotificationActionSlots(
                prevIndex = prevIdx,
                playPauseIndex = playPauseIdx,
                nextIndex = nextIdx
            )
        }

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
