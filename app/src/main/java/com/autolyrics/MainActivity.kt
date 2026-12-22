package com.autolyrics

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.widget.Toast
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.autolyrics.auto.LyricsBrowserService
import com.autolyrics.lyrics.pronunciation.LyricsPronunciation
import com.autolyrics.lyrics.provider.LyricsAggregator
import com.autolyrics.media.MediaListenerService
import com.autolyrics.media.MediaTracker
import com.autolyrics.model.AlbumColors
import com.autolyrics.model.LyricsState
import com.autolyrics.model.LyricsStatus
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var mediaTracker: MediaTracker
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private lateinit var rootLayout: LinearLayout
    private lateinit var appBar: LinearLayout
    private lateinit var tvAppTitle: TextView
    private lateinit var tvAppSubtitle: TextView
    private lateinit var tvStatus: TextView
    private lateinit var btnPermission: Button
    private lateinit var ivAlbumArt: ImageView
    private lateinit var tvTrack: TextView
    private lateinit var tvSource: TextView
    private lateinit var tvLyrics: TextView
    private lateinit var scrollView: ScrollView
    private lateinit var scrollSettings: ScrollView
    private lateinit var delayBar: LinearLayout
    private lateinit var tvDelay: TextView
    private lateinit var divider: View
    private lateinit var tvFontSize: TextView
    private lateinit var switchAaKaraoke: SwitchCompat
    private lateinit var switchAaHeader: SwitchCompat
    private lateinit var switchProviderGenie: SwitchCompat
    private lateinit var switchProviderMxm: SwitchCompat
    private lateinit var switchProviderLrcLib: SwitchCompat
    private lateinit var switchProviderSyncLrc: SwitchCompat
    private lateinit var tvAaDelay: TextView
    private lateinit var btnJumpToCurrent: Button
    private lateinit var btnPlayPause: Button
    private lateinit var tvControlDiag: TextView
    private lateinit var prefs: SharedPreferences

    private var lastScrolledIndex = -1
    private var lineStartOffsets: IntArray = IntArray(0)
    private var currentColors: AlbumColors? = null
    private var lyricsFontSizeSp = DEFAULT_FONT_SIZE_SP
    private var lyricsFontFamily = "sans-serif"
    private var aaOffsetMs = 0L
    private var aaDisplayMode = LyricsBrowserService.DISPLAY_MODE_TITLE_SWAP
    private var providerPreset = LyricsAggregator.PRESET_KOREAN_FIRST
    private var subtitleMode = LyricsPronunciation.MODE_TRANSLATE
    private var translationTargetLang = "ko"
    private lateinit var layoutTransLang: LinearLayout
    private var userScrolling = false
    private var userTouching = false

    private var plainScrollAnimator: ValueAnimator? = null
    private var lastPlainTrackKey: String? = null

    private lateinit var btnTapSync: Button
    private lateinit var tvSyncStatus: TextView
    private var tapSyncActive = false
    private var tapSyncTargetLineIndex = -1
    private var tapSyncOffsets = mutableListOf<Long>()

    private val fontButtons = mutableMapOf<String, Button>()
    private val aaModeButtons = mutableMapOf<String, Button>()
    private val presetButtons = mutableMapOf<String, Button>()
    private val subtitleModeButtons = mutableMapOf<String, Button>()
    private val transButtons = mutableMapOf<String, Button>()

    private val scrollResetRunnable = Runnable {
        userScrolling = false
        btnJumpToCurrent.visibility = View.GONE
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        mediaTracker = MediaTracker.getInstance(this)
        prefs = getSharedPreferences("auto_lyrics_prefs", MODE_PRIVATE)

        rootLayout = findViewById(R.id.root_layout)
        appBar = findViewById(R.id.layout_app_bar)
        tvAppTitle = findViewById(R.id.tv_app_title)
        tvAppSubtitle = findViewById(R.id.tv_app_subtitle)
        tvStatus = findViewById(R.id.tv_status)
        btnPermission = findViewById(R.id.btn_permission)
        ivAlbumArt = findViewById(R.id.iv_album_art)
        tvTrack = findViewById(R.id.tv_track)
        tvSource = findViewById(R.id.tv_source)
        tvLyrics = findViewById(R.id.tv_lyrics)
        scrollView = findViewById(R.id.scroll_lyrics)
        scrollSettings = findViewById(R.id.scroll_settings)
        delayBar = findViewById(R.id.layout_delay)
        tvDelay = findViewById(R.id.tv_delay)
        divider = findViewById(R.id.divider)
        btnJumpToCurrent = findViewById(R.id.btn_jump_to_current)
        btnPlayPause = findViewById(R.id.btn_play_pause)
        tvControlDiag = findViewById(R.id.tv_control_diag)

        ivAlbumArt.clipToOutline = true
        setupScrollDetection()

        btnPermission.setOnClickListener {
            startActivity(Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"))
        }

        // Transport controls for phone mount
        findViewById<Button>(R.id.btn_prev_track).setOnClickListener {
            if (!mediaTracker.skipToPrevious()) showControlFailureToast()
            tvControlDiag.text = mediaTracker.getControlDiagnosticSummary()
        }
        btnPlayPause.setOnClickListener {
            if (!mediaTracker.togglePlayPause()) showControlFailureToast()
            tvControlDiag.text = mediaTracker.getControlDiagnosticSummary()
        }
        findViewById<Button>(R.id.btn_next_track).setOnClickListener {
            if (!mediaTracker.skipToNext()) showControlFailureToast()
            tvControlDiag.text = mediaTracker.getControlDiagnosticSummary()
        }

        // Sync bar toggle & controls
        findViewById<Button>(R.id.btn_sync_toggle).setOnClickListener {
            delayBar.visibility = if (delayBar.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        findViewById<Button>(R.id.btn_delay_minus).setOnClickListener {
            mediaTracker.adjustOffset(-100)
        }
        findViewById<Button>(R.id.btn_delay_plus).setOnClickListener {
            mediaTracker.adjustOffset(100)
        }
        findViewById<Button>(R.id.btn_delay_reset).setOnClickListener {
            mediaTracker.resetOffset()
        }

        // Settings panel toggle
        findViewById<ImageButton>(R.id.btn_settings_toggle).setOnClickListener {
            scrollSettings.visibility = if (scrollSettings.visibility == View.VISIBLE)
                View.GONE else View.VISIBLE
        }
        findViewById<Button>(R.id.btn_performance_mode).setOnClickListener {
            startActivity(Intent(this, PerformanceActivity::class.java))
        }

        // Font settings
        tvFontSize = findViewById(R.id.tv_font_size)
        lyricsFontSizeSp = prefs.getInt("lyrics_font_size_v2", DEFAULT_FONT_SIZE_SP)
            .coerceIn(MIN_FONT_SIZE_SP, MAX_FONT_SIZE_SP)
        lyricsFontFamily = prefs.getString("lyrics_font_family", "sans-serif") ?: "sans-serif"
        applyFontSettings()

        findViewById<Button>(R.id.btn_font_size_minus).setOnClickListener {
            if (lyricsFontSizeSp > MIN_FONT_SIZE_SP) {
                lyricsFontSizeSp -= 2
                saveFontSettings()
                applyFontSettings()
            }
        }
        findViewById<Button>(R.id.btn_font_size_plus).setOnClickListener {
            if (lyricsFontSizeSp < MAX_FONT_SIZE_SP) {
                lyricsFontSizeSp += 2
                saveFontSettings()
                applyFontSettings()
            }
        }

        fontButtons["sans-serif"] = findViewById(R.id.btn_font_sans)
        fontButtons["serif"] = findViewById(R.id.btn_font_serif)
        fontButtons["monospace"] = findViewById(R.id.btn_font_mono)
        fontButtons["cursive"] = findViewById(R.id.btn_font_cursive)
        fontButtons.forEach { (family, btn) ->
            btn.setOnClickListener { selectFont(family) }
        }
        updateButtonHighlights(fontButtons, lyricsFontFamily)

        // Android Auto display mode & toggles
        aaDisplayMode = prefs.getString(
            LyricsBrowserService.PREF_DISPLAY_MODE,
            LyricsBrowserService.DISPLAY_MODE_TITLE_SWAP
        ) ?: LyricsBrowserService.DISPLAY_MODE_TITLE_SWAP
        aaModeButtons[LyricsBrowserService.DISPLAY_MODE_ART_OVERLAY] = findViewById(R.id.btn_aa_mode_art)
        aaModeButtons[LyricsBrowserService.DISPLAY_MODE_TITLE_SWAP] = findViewById(R.id.btn_aa_mode_title)
        aaModeButtons[LyricsBrowserService.DISPLAY_MODE_CLASSIC] = findViewById(R.id.btn_aa_mode_classic)
        aaModeButtons.forEach { (mode, btn) ->
            btn.setOnClickListener {
                aaDisplayMode = mode
                prefs.edit().putString(LyricsBrowserService.PREF_DISPLAY_MODE, mode).apply()
                updateButtonHighlights(aaModeButtons, mode)
            }
        }
        updateButtonHighlights(aaModeButtons, aaDisplayMode)

        switchAaKaraoke = findViewById(R.id.switch_aa_karaoke)
        switchAaKaraoke.isChecked = prefs.getBoolean("aa_karaoke_enabled", true)
        switchAaKaraoke.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("aa_karaoke_enabled", isChecked).apply()
        }

        switchAaHeader = findViewById(R.id.switch_aa_header)
        switchAaHeader.isChecked = prefs.getBoolean(LyricsBrowserService.PREF_SHOW_HEADER, true)
        switchAaHeader.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean(LyricsBrowserService.PREF_SHOW_HEADER, isChecked).apply()
        }

        tvAaDelay = findViewById(R.id.tv_aa_delay)
        aaOffsetMs = prefs.getLong("aa_offset_ms", 0L)
        updateAaDelayDisplay()

        findViewById<Button>(R.id.btn_aa_delay_minus).setOnClickListener {
            aaOffsetMs -= 100
            prefs.edit().putLong("aa_offset_ms", aaOffsetMs).apply()
            updateAaDelayDisplay()
        }
        findViewById<Button>(R.id.btn_aa_delay_plus).setOnClickListener {
            aaOffsetMs += 100
            prefs.edit().putLong("aa_offset_ms", aaOffsetMs).apply()
            updateAaDelayDisplay()
        }
        findViewById<Button>(R.id.btn_aa_delay_reset).setOnClickListener {
            aaOffsetMs = 0L
            prefs.edit().putLong("aa_offset_ms", 0L).apply()
            updateAaDelayDisplay()
        }

        // Provider settings
        providerPreset = prefs.getString(
            LyricsAggregator.PREF_PROVIDER_PRESET,
            LyricsAggregator.PRESET_KOREAN_FIRST
        ) ?: LyricsAggregator.PRESET_KOREAN_FIRST
        presetButtons[LyricsAggregator.PRESET_KOREAN_FIRST] = findViewById(R.id.btn_preset_korean)
        presetButtons[LyricsAggregator.PRESET_GLOBAL_FIRST] = findViewById(R.id.btn_preset_global)
        presetButtons.forEach { (preset, btn) ->
            btn.setOnClickListener {
                providerPreset = preset
                prefs.edit().putString(LyricsAggregator.PREF_PROVIDER_PRESET, preset).apply()
                updateButtonHighlights(presetButtons, preset)
                mediaTracker.refetchCurrentLyrics()
            }
        }
        updateButtonHighlights(presetButtons, providerPreset)

        switchProviderGenie = findViewById(R.id.switch_provider_genie)
        switchProviderMxm = findViewById(R.id.switch_provider_mxm)
        switchProviderLrcLib = findViewById(R.id.switch_provider_lrclib)
        switchProviderSyncLrc = findViewById(R.id.switch_provider_synclrc)

        switchProviderGenie.isChecked = prefs.getBoolean(LyricsAggregator.PREF_GENIE_ENABLED, true)
        switchProviderMxm.isChecked = prefs.getBoolean(LyricsAggregator.PREF_MUSIXMATCH_ENABLED, true)
        switchProviderLrcLib.isChecked = prefs.getBoolean(LyricsAggregator.PREF_LRCLIB_ENABLED, true)
        switchProviderSyncLrc.isChecked = prefs.getBoolean(LyricsAggregator.PREF_SYNCLRC_ENABLED, true)

        switchProviderGenie.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean(LyricsAggregator.PREF_GENIE_ENABLED, isChecked).apply()
        }
        switchProviderMxm.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean(LyricsAggregator.PREF_MUSIXMATCH_ENABLED, isChecked).apply()
        }
        switchProviderLrcLib.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean(LyricsAggregator.PREF_LRCLIB_ENABLED, isChecked).apply()
        }
        switchProviderSyncLrc.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean(LyricsAggregator.PREF_SYNCLRC_ENABLED, isChecked).apply()
        }

        findViewById<Button>(R.id.btn_refetch_lyrics).setOnClickListener {
            mediaTracker.refetchCurrentLyrics()
        }

        // Secondary line mode: 한글 발음 / 영문 발음 / 의미 번역 / 끄기
        layoutTransLang = findViewById(R.id.layout_trans_lang)
        subtitleMode = prefs.getString("subtitle_mode", null) ?: if (prefs.getBoolean("translation_enabled", true)) {
            LyricsPronunciation.MODE_TRANSLATE
        } else {
            LyricsPronunciation.MODE_OFF
        }
        subtitleModeButtons[LyricsPronunciation.MODE_PRON_KO] = findViewById(R.id.btn_sub_pron_ko)
        subtitleModeButtons[LyricsPronunciation.MODE_PRON_EN] = findViewById(R.id.btn_sub_pron_en)
        subtitleModeButtons[LyricsPronunciation.MODE_TRANSLATE] = findViewById(R.id.btn_sub_translate)
        subtitleModeButtons[LyricsPronunciation.MODE_OFF] = findViewById(R.id.btn_sub_off)
        subtitleModeButtons.forEach { (mode, btn) ->
            btn.setOnClickListener {
                subtitleMode = mode
                prefs.edit()
                    .putString("subtitle_mode", mode)
                    .putBoolean("translation_enabled", mode != LyricsPronunciation.MODE_OFF)
                    .apply()
                updateButtonHighlights(subtitleModeButtons, mode)
                layoutTransLang.visibility = if (mode == LyricsPronunciation.MODE_TRANSLATE) View.VISIBLE else View.GONE
                mediaTracker.retranslateCurrentLyrics()
            }
        }
        updateButtonHighlights(subtitleModeButtons, subtitleMode)
        layoutTransLang.visibility = if (subtitleMode == LyricsPronunciation.MODE_TRANSLATE) View.VISIBLE else View.GONE

        // Translation target language settings (default Korean, skipped for Korean songs)
        translationTargetLang = prefs.getString("translation_target_lang", "ko") ?: "ko"
        transButtons["ko"] = findViewById(R.id.btn_trans_ko)
        transButtons["en"] = findViewById(R.id.btn_trans_en)
        transButtons.forEach { (lang, btn) ->
            btn.setOnClickListener {
                translationTargetLang = lang
                prefs.edit()
                    .putString("subtitle_mode", LyricsPronunciation.MODE_TRANSLATE)
                    .putBoolean("translation_enabled", true)
                    .putString("translation_target_lang", lang)
                    .apply()
                subtitleMode = LyricsPronunciation.MODE_TRANSLATE
                updateButtonHighlights(subtitleModeButtons, subtitleMode)
                updateButtonHighlights(transButtons, lang)
                mediaTracker.retranslateCurrentLyrics()
            }
        }
        updateButtonHighlights(transButtons, translationTargetLang)

        // Tap-to-sync & quick offsets
        btnTapSync = findViewById(R.id.btn_tap_sync)
        tvSyncStatus = findViewById(R.id.tv_sync_status)
        btnTapSync.setOnClickListener { onTapSyncPressed() }

        findViewById<Button>(R.id.btn_quick_minus_1s).setOnClickListener {
            mediaTracker.adjustOffset(-1000)
            showSyncStatus(getString(R.string.sync_offset_status, formatOffset(mediaTracker.state.value.offsetMs)))
        }
        findViewById<Button>(R.id.btn_quick_minus_half).setOnClickListener {
            mediaTracker.adjustOffset(-500)
            showSyncStatus(getString(R.string.sync_offset_status, formatOffset(mediaTracker.state.value.offsetMs)))
        }
        findViewById<Button>(R.id.btn_quick_plus_half).setOnClickListener {
            mediaTracker.adjustOffset(500)
            showSyncStatus(getString(R.string.sync_offset_status, formatOffset(mediaTracker.state.value.offsetMs)))
        }
        findViewById<Button>(R.id.btn_quick_plus_1s).setOnClickListener {
            mediaTracker.adjustOffset(1000)
            showSyncStatus(getString(R.string.sync_offset_status, formatOffset(mediaTracker.state.value.offsetMs)))
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    mediaTracker.transportDebugFlow.collect {
                        tvControlDiag.text = mediaTracker.getControlDiagnosticSummary()
                    }
                }
                mediaTracker.state.collect { state ->
                    updatePermissionUi()
                    updateDelayDisplay(state.offsetMs)
                    updateAlbumArt(state)
                    applyThemeColors(state.albumColors)

                    btnPlayPause.text = if (state.isPlaying) {
                        getString(R.string.btn_pause)
                    } else {
                        getString(R.string.btn_play)
                    }
                    tvControlDiag.text = mediaTracker.getControlDiagnosticSummary()

                    if (state.track != null) {
                        tvAppTitle.text = state.track.title
                        tvAppSubtitle.text = state.track.artist.ifBlank { getString(R.string.unknown_artist) }
                    } else {
                        tvAppTitle.text = getString(R.string.app_name)
                        tvAppSubtitle.text = getString(R.string.app_subtitle_aa)
                    }

                    if (state.source.isNotBlank()) {
                        val compactSource = state.source
                            .removeSuffix(" (cached)")
                            .replace(" · Synced", "")
                            .replace("Musixmatch", "MXM")
                        val subSuffix = when {
                            subtitleMode == LyricsPronunciation.MODE_PRON_KO && state.translatedLines != null -> getString(R.string.badge_pron_ko)
                            subtitleMode == LyricsPronunciation.MODE_PRON_EN && state.translatedLines != null -> getString(R.string.badge_pron_en)
                            subtitleMode == LyricsPronunciation.MODE_TRANSLATE && state.detectedLanguage != null -> "${state.detectedLanguage}→$translationTargetLang"
                            else -> null
                        }
                        tvSource.text = if (subSuffix != null) "$compactSource · $subSuffix" else compactSource
                        tvSource.visibility = View.VISIBLE
                    } else {
                        tvSource.visibility = View.GONE
                    }

                    if (state.status != LyricsStatus.PLAIN_ONLY) {
                        stopPlainScroll()
                    } else {
                        plainScrollAnimator?.let { anim ->
                            if (state.isPlaying && anim.isPaused) anim.resume()
                            else if (!state.isPlaying && anim.isRunning) anim.pause()
                        }
                    }

                    when (state.status) {
                        LyricsStatus.NO_MEDIA -> {
                            lineStartOffsets = IntArray(0)
                            tvLyrics.text = getString(R.string.main_no_media)
                        }
                        LyricsStatus.LOADING -> {
                            lineStartOffsets = IntArray(0)
                            tvLyrics.text = getString(R.string.status_loading)
                        }
                        LyricsStatus.NOT_FOUND -> {
                            lineStartOffsets = IntArray(0)
                            tvLyrics.text = getString(R.string.main_not_found)
                        }
                        LyricsStatus.ERROR -> {
                            lineStartOffsets = IntArray(0)
                            tvLyrics.text = getString(R.string.main_error)
                        }
                        LyricsStatus.FOUND -> {
                            renderSyncedLyrics(state)
                        }
                        LyricsStatus.PLAIN_ONLY -> {
                            stopPlainScroll()
                            renderPlainLyrics(state)
                        }
                    }
                }
            }
        }
    }

    private fun renderPlainLyrics(state: LyricsState) {
        lineStartOffsets = IntArray(0)
        val hasTrans = state.translatedLines != null
        val sb = SpannableStringBuilder()
        sb.append(getString(R.string.plain_lyrics_header))
        sb.append("\n\n")
        val dimColor = state.albumColors?.textDim ?: DEFAULT_DIM
        state.lines.forEachIndexed { i, line ->
            sb.append("${line.text}\n")
            if (hasTrans) {
                val tl = state.translatedLines?.getOrNull(i)
                if (!tl.isNullOrBlank()) {
                    val tlStart = sb.length
                    sb.append("$tl\n")
                    sb.setSpan(RelativeSizeSpan(0.75f), tlStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(ForegroundColorSpan(dimColor), tlStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            sb.append("\n")
        }
        tvLyrics.text = sb
        startPlainScroll(state)
    }

    private fun updateAlbumArt(state: LyricsState) {
        val art = state.albumArt
        if (art != null) {
            ivAlbumArt.setImageBitmap(art)
            ivAlbumArt.visibility = View.VISIBLE
        } else {
            ivAlbumArt.setImageDrawable(null)
            ivAlbumArt.visibility = View.GONE
        }
    }

    private fun applyThemeColors(colors: AlbumColors?) {
        if (colors == currentColors) return
        currentColors = colors

        if (colors != null) {
            val gradient = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(colors.dominant, colors.dominantDark)
            )
            rootLayout.background = gradient
            appBar.setBackgroundColor(lighten(colors.dominant, 1.3f))
            delayBar.setBackgroundColor(lighten(colors.dominantDark, 1.2f))
            divider.setBackgroundColor(lighten(colors.dominant, 1.8f))
            tvAppTitle.setTextColor(colors.textPrimary)
            tvAppSubtitle.setTextColor(colors.textDim)
            tvLyrics.setTextColor(colors.textPrimary)
        } else {
            rootLayout.setBackgroundColor(DEFAULT_BG)
            appBar.setBackgroundColor(DEFAULT_APP_BAR)
            delayBar.setBackgroundColor(DEFAULT_DELAY_BAR)
            divider.setBackgroundColor(DEFAULT_DIVIDER)
            tvAppTitle.setTextColor(Color.parseColor("#E0E0FF"))
            tvAppSubtitle.setTextColor(Color.parseColor("#8888AA"))
            tvLyrics.setTextColor(Color.parseColor("#CCCCDD"))
        }
    }

    private fun lighten(color: Int, factor: Float): Int {
        val r = (Color.red(color) * factor).toInt().coerceIn(0, 255)
        val g = (Color.green(color) * factor).toInt().coerceIn(0, 255)
        val b = (Color.blue(color) * factor).toInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }

    private fun updateDelayDisplay(offsetMs: Long) {
        tvDelay.text = getString(R.string.label_sync_offset, formatOffset(offsetMs))
    }

    private fun renderSyncedLyrics(state: LyricsState) {
        val ssb = SpannableStringBuilder()
        val offsets = IntArray(state.lines.size)
        val hasKaraoke = state.lines.any { it.words.isNotEmpty() }
        val colors = state.albumColors
        val highlightColor = colors?.vibrant ?: DEFAULT_HIGHLIGHT
        val highlightBg = setAlpha(highlightColor, 0.22f)
        val dimColor = colors?.textDim ?: DEFAULT_DIM

        state.lines.forEachIndexed { i, line ->
            val isCurrentLine = i == state.currentIndex
            val lineStart = ssb.length
            offsets[i] = lineStart

            if (isCurrentLine && hasKaraoke && line.words.isNotEmpty()) {
                line.words.forEachIndexed { wi, word ->
                    val wordStart = ssb.length
                    ssb.append(word.text)
                    val wordEnd = ssb.length
                    if (wi == state.currentWordIndex) {
                        ssb.setSpan(ForegroundColorSpan(highlightColor), wordStart, wordEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        ssb.setSpan(BackgroundColorSpan(highlightBg), wordStart, wordEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    if (wi < line.words.size - 1) ssb.append(" ")
                }
                ssb.setSpan(StyleSpan(Typeface.BOLD), lineStart, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                ssb.setSpan(RelativeSizeSpan(1.45f), lineStart, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else {
                ssb.append(line.text)
                if (isCurrentLine) {
                    ssb.setSpan(StyleSpan(Typeface.BOLD), lineStart, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    ssb.setSpan(RelativeSizeSpan(1.45f), lineStart, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    ssb.setSpan(ForegroundColorSpan(Color.WHITE), lineStart, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }

            if (!isCurrentLine) {
                ssb.setSpan(ForegroundColorSpan(dimColor), lineStart, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }

            val translatedLine = state.translatedLines?.getOrNull(i)
            if (!translatedLine.isNullOrBlank()) {
                ssb.append("\n")
                val tlStart = ssb.length
                ssb.append(translatedLine)
                ssb.setSpan(
                    RelativeSizeSpan(if (isCurrentLine) 0.9f else 0.78f),
                    tlStart, ssb.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                ssb.setSpan(
                    ForegroundColorSpan(if (isCurrentLine) setAlpha(highlightColor, 0.9f) else dimColor),
                    tlStart, ssb.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }

            ssb.append("\n\n")
        }

        lineStartOffsets = offsets
        tvLyrics.text = ssb

        if (state.currentIndex != lastScrolledIndex && state.currentIndex >= 0) {
            lastScrolledIndex = state.currentIndex
            if (!userScrolling) {
                autoScrollToCurrentLine(state.currentIndex)
            }
        }
    }

    private fun showControlFailureToast() {
        val msgRes = if (!isNotificationListenerEnabled()) {
            R.string.transport_no_permission
        } else {
            R.string.transport_no_player
        }
        Toast.makeText(this, getString(msgRes), Toast.LENGTH_SHORT).show()
    }

    override fun onResume() {
        super.onResume()
        updatePermissionUi()
        if (isNotificationListenerEnabled() && !MediaListenerService.isConnected) {
            try {
                NotificationListenerService.requestRebind(
                    ComponentName(this, MediaListenerService::class.java)
                )
            } catch (_: Exception) { }
        }
    }

    override fun onDestroy() {
        stopPlainScroll()
        super.onDestroy()
    }

    private fun updatePermissionUi() {
        val enabled = isNotificationListenerEnabled()
        if (enabled) {
            tvStatus.visibility = View.GONE
            btnPermission.visibility = View.GONE
        } else {
            tvStatus.text = getString(R.string.status_permission_required)
            tvStatus.setBackgroundResource(R.drawable.bg_status_warn)
            tvStatus.visibility = View.VISIBLE
            btnPermission.visibility = View.VISIBLE
        }
    }

    private fun isNotificationListenerEnabled(): Boolean {
        val flat = Settings.Secure.getString(
            contentResolver,
            "enabled_notification_listeners"
        )
        val component = ComponentName(this, MediaListenerService::class.java)
        return flat?.contains(component.flattenToString()) == true
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupScrollDetection() {
        scrollView.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    userTouching = true
                    handler.removeCallbacks(scrollResetRunnable)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    userTouching = false
                    if (userScrolling) {
                        handler.removeCallbacks(scrollResetRunnable)
                        handler.postDelayed(scrollResetRunnable, 8000)
                    }
                }
            }
            false
        }

        scrollView.setOnScrollChangeListener { _, _, _, _, _ ->
            if (userTouching && !userScrolling) {
                userScrolling = true
                btnJumpToCurrent.visibility = View.VISIBLE
            }
        }

        btnJumpToCurrent.setOnClickListener {
            userScrolling = false
            btnJumpToCurrent.visibility = View.GONE
            handler.removeCallbacks(scrollResetRunnable)
            val state = mediaTracker.state.value
            if (state.currentIndex >= 0) {
                lastScrolledIndex = state.currentIndex
                autoScrollToCurrentLine(state.currentIndex)
            }
        }
    }

    private fun autoScrollToCurrentLine(currentIndex: Int) {
        if (currentIndex < 0) return
        tvLyrics.post {
            val layout = tvLyrics.layout ?: return@post
            val offset = lineStartOffsets.getOrNull(currentIndex) ?: return@post
            val safeOffset = offset.coerceIn(0, (tvLyrics.text?.length ?: 0))
            val lineNumber = layout.getLineForOffset(safeOffset)
            val lineTop = layout.getLineTop(lineNumber) + tvLyrics.paddingTop
            val lineBottom = layout.getLineBottom(lineNumber) + tvLyrics.paddingTop
            val lineCenter = (lineTop + lineBottom) / 2
            val targetY = (lineCenter - scrollView.height / 2).coerceAtLeast(0)
            scrollView.smoothScrollTo(0, targetY)
        }
    }

    private fun updateAaDelayDisplay() {
        tvAaDelay.text = formatOffset(aaOffsetMs)
    }

    private fun selectFont(family: String) {
        lyricsFontFamily = family
        saveFontSettings()
        applyFontSettings()
        updateButtonHighlights(fontButtons, family)
    }

    private fun saveFontSettings() {
        prefs.edit()
            .putInt("lyrics_font_size_v2", lyricsFontSizeSp)
            .putString("lyrics_font_family", lyricsFontFamily)
            .apply()
    }

    private fun applyFontSettings() {
        tvLyrics.textSize = lyricsFontSizeSp.toFloat()
        tvLyrics.typeface = Typeface.create(lyricsFontFamily, Typeface.NORMAL)
        tvFontSize.text = "${lyricsFontSizeSp}sp"
    }

    private fun updateButtonHighlights(buttons: Map<String, Button>, selectedKey: String) {
        val selectedTint = Color.parseColor("#4A3A7E")
        val normalTint = Color.parseColor("#2A2A3E")
        buttons.forEach { (key, button) ->
            button.backgroundTintList = ColorStateList.valueOf(
                if (key == selectedKey) selectedTint else normalTint
            )
            button.setTextColor(
                if (key == selectedKey) Color.WHITE else Color.parseColor("#CCCCDD")
            )
        }
    }

    private fun onTapSyncPressed() {
        val state = mediaTracker.state.value
        if (state.status != LyricsStatus.FOUND || !state.isPlaying) {
            showSyncStatus(getString(R.string.tap_sync_prompt_play))
            return
        }

        if (!tapSyncActive) {
            tapSyncActive = true
            tapSyncOffsets.clear()
            val nextIdx = (state.currentIndex + 1).coerceAtMost(state.lines.size - 1)
            tapSyncTargetLineIndex = nextIdx
            setTapSyncActiveStyle(true)
            btnTapSync.text = getString(R.string.tap_sync_step, 1)
            val lineText = state.lines.getOrNull(nextIdx)?.text?.take(40) ?: "…"
            showSyncStatus(getString(R.string.tap_sync_listen, lineText))
        } else {
            val targetLine = state.lines.getOrNull(tapSyncTargetLineIndex)
            if (targetLine != null && targetLine.timeMs > 0) {
                val rawPos = getCurrentRawPositionMs()
                tapSyncOffsets.add(rawPos - targetLine.timeMs)
            }

            if (tapSyncOffsets.size >= 3) {
                val avgOffset = tapSyncOffsets.average().toLong()
                mediaTracker.setOffset(avgOffset)
                showSyncStatus(getString(R.string.tap_sync_done, formatOffset(avgOffset)))
                tapSyncActive = false
                setTapSyncActiveStyle(false)
                btnTapSync.text = getString(R.string.btn_tap_sync)
            } else {
                tapSyncTargetLineIndex = (tapSyncTargetLineIndex + 1).coerceAtMost(state.lines.size - 1)
                btnTapSync.text = getString(R.string.tap_sync_step, tapSyncOffsets.size + 1)
                val lineText = state.lines.getOrNull(tapSyncTargetLineIndex)?.text?.take(40) ?: "…"
                showSyncStatus(getString(R.string.tap_sync_listen, lineText))
            }
        }
    }

    private fun setTapSyncActiveStyle(active: Boolean) {
        if (active) {
            btnTapSync.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#6A3A9E"))
            btnTapSync.setTextColor(Color.WHITE)
        } else {
            btnTapSync.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#2A2A3E"))
            btnTapSync.setTextColor(Color.parseColor("#CCCCDD"))
        }
    }

    private fun getCurrentRawPositionMs(): Long {
        return try {
            mediaTracker.getCurrentPositionMs() - mediaTracker.state.value.offsetMs
        } catch (_: Exception) { 0L }
    }

    private val hideSyncStatusRunnable = Runnable {
        if (!tapSyncActive) {
            tvSyncStatus.visibility = View.GONE
        }
    }

    private fun showSyncStatus(text: String) {
        tvSyncStatus.text = text
        tvSyncStatus.visibility = View.VISIBLE
        handler.removeCallbacks(hideSyncStatusRunnable)
        handler.postDelayed(hideSyncStatusRunnable, 8000)
    }

    private fun formatOffset(ms: Long): String {
        val sign = if (ms > 0) "+" else ""
        return "${sign}${ms}ms"
    }

    private fun startPlainScroll(state: LyricsState) {
        val durationMs = state.track?.durationMs ?: 0
        if (durationMs <= 0 || state.lines.isEmpty()) {
            scrollView.scrollTo(0, 0)
            return
        }

        val trackKey = "${state.track?.title}|${state.track?.artist}"
        val isNewTrack = trackKey != lastPlainTrackKey
        lastPlainTrackKey = trackKey

        tvLyrics.post {
            val maxScroll = tvLyrics.height - scrollView.height
            if (maxScroll <= 0) return@post

            val posMs = try {
                mediaTracker.getCurrentPositionMs().coerceAtLeast(0)
            } catch (_: Exception) { 0L }
            val remainingMs = (durationMs - posMs).coerceAtLeast(0)
            val startFraction = posMs.toFloat() / durationMs
            val startScrollY = (startFraction * maxScroll).toInt().coerceIn(0, maxScroll)

            if (isNewTrack || !userScrolling) {
                scrollView.scrollTo(0, startScrollY)
            }

            plainScrollAnimator?.cancel()
            plainScrollAnimator = ValueAnimator.ofInt(startScrollY, maxScroll).apply {
                duration = remainingMs
                interpolator = LinearInterpolator()
                addUpdateListener { anim ->
                    if (!userScrolling) {
                        scrollView.scrollTo(0, anim.animatedValue as Int)
                    }
                }
                start()
                if (!state.isPlaying) pause()
            }
        }
    }

    private fun stopPlainScroll() {
        plainScrollAnimator?.cancel()
        plainScrollAnimator = null
        lastPlainTrackKey = null
    }

    companion object {
        private const val DEFAULT_FONT_SIZE_SP = 28
        private const val MIN_FONT_SIZE_SP = 16
        private const val MAX_FONT_SIZE_SP = 52

        private val DEFAULT_BG = Color.parseColor("#121212")
        private val DEFAULT_APP_BAR = Color.parseColor("#1E1E2E")
        private val DEFAULT_DELAY_BAR = Color.parseColor("#1A1A2A")
        private val DEFAULT_DIVIDER = Color.parseColor("#2A2A3A")
        private val DEFAULT_HIGHLIGHT = Color.parseColor("#FFD54F")
        private val DEFAULT_DIM = Color.parseColor("#88FFFFFF")

        private fun setAlpha(color: Int, alpha: Float): Int {
            val a = (alpha * 255).toInt().coerceIn(0, 255)
            return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
        }
    }
}
