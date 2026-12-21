package com.autolyrics

import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.autolyrics.media.MediaTracker
import com.autolyrics.model.LyricLine
import com.autolyrics.model.LyricsState
import com.autolyrics.model.LyricsStatus
import kotlinx.coroutines.launch

class PerformanceActivity : AppCompatActivity() {

    private lateinit var mediaTracker: MediaTracker
    private lateinit var root: FrameLayout
    private lateinit var albumBg: ImageView
    private lateinit var albumArt: ImageView
    private lateinit var trackTitle: TextView
    private lateinit var trackArtist: TextView
    private lateinit var sourceLabel: TextView
    private lateinit var prevLine: TextView
    private lateinit var currentLine: TextView
    private lateinit var transLine: TextView
    private lateinit var nextLine: TextView
    private lateinit var controlsBar: LinearLayout
    private lateinit var btnPlayPause: Button
    private lateinit var exitHint: TextView

    private val handler = Handler(Looper.getMainLooper())
    private val hideControlsRunnable = Runnable {
        controlsBar.visibility = View.GONE
    }

    private var lastRenderedIndex = -1
    private var lastRenderedWord = -1
    private var lastRenderedTrans: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_performance)

        enterImmersiveMode()

        mediaTracker = MediaTracker.getInstance(this)

        root = findViewById(R.id.perf_root)
        albumBg = findViewById(R.id.perf_album_bg)
        albumArt = findViewById(R.id.perf_album_art)
        trackTitle = findViewById(R.id.perf_track_title)
        trackArtist = findViewById(R.id.perf_track_artist)
        sourceLabel = findViewById(R.id.perf_source)
        prevLine = findViewById(R.id.perf_prev_line)
        currentLine = findViewById(R.id.perf_current_line)
        transLine = findViewById(R.id.perf_trans_line)
        nextLine = findViewById(R.id.perf_next_line)
        controlsBar = findViewById(R.id.perf_controls)
        btnPlayPause = findViewById(R.id.perf_btn_play_pause)
        exitHint = findViewById(R.id.perf_exit_hint)

        root.setOnClickListener {
            toggleControlsOverlay()
        }

        findViewById<Button>(R.id.perf_btn_prev).setOnClickListener {
            if (!mediaTracker.skipToPrevious()) {
                Toast.makeText(this, getString(R.string.transport_no_player), Toast.LENGTH_SHORT).show()
            }
            scheduleHideControls()
        }
        btnPlayPause.setOnClickListener {
            if (!mediaTracker.togglePlayPause()) {
                Toast.makeText(this, getString(R.string.transport_no_player), Toast.LENGTH_SHORT).show()
            }
            scheduleHideControls()
        }
        findViewById<Button>(R.id.perf_btn_next).setOnClickListener {
            if (!mediaTracker.skipToNext()) {
                Toast.makeText(this, getString(R.string.transport_no_player), Toast.LENGTH_SHORT).show()
            }
            scheduleHideControls()
        }
        findViewById<Button>(R.id.perf_btn_close).setOnClickListener {
            finish()
        }

        exitHint.animate().alpha(0f).setStartDelay(3000).setDuration(1000).start()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                mediaTracker.state.collect { state -> render(state) }
            }
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun toggleControlsOverlay() {
        if (controlsBar.visibility == View.VISIBLE) {
            handler.removeCallbacks(hideControlsRunnable)
            controlsBar.visibility = View.GONE
        } else {
            controlsBar.visibility = View.VISIBLE
            scheduleHideControls()
        }
    }

    private fun scheduleHideControls() {
        handler.removeCallbacks(hideControlsRunnable)
        handler.postDelayed(hideControlsRunnable, 4500L)
    }

    private fun enterImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowInsetsControllerCompat(window, window.decorView).let { ctrl ->
            ctrl.hide(WindowInsetsCompat.Type.systemBars())
            ctrl.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun render(state: LyricsState) {
        btnPlayPause.text = if (state.isPlaying) {
            getString(R.string.perf_btn_pause)
        } else {
            getString(R.string.perf_btn_play)
        }

        state.track?.let { track ->
            trackTitle.text = track.title
            trackArtist.text = track.artist.ifBlank { "" }
        }

        state.albumArt?.let { art ->
            albumBg.setImageBitmap(art)
            albumArt.setImageBitmap(art)
            albumArt.visibility = View.VISIBLE
        } ?: run {
            albumBg.setImageDrawable(null)
            albumArt.visibility = View.GONE
        }

        if (state.source.isNotBlank()) {
            sourceLabel.text = state.source
            sourceLabel.visibility = View.VISIBLE
        } else {
            sourceLabel.visibility = View.GONE
        }

        val accentColor = state.albumColors?.vibrant ?: DEFAULT_ACCENT

        when (state.status) {
            LyricsStatus.NO_MEDIA -> {
                resetCache()
                prevLine.text = ""
                currentLine.text = getString(R.string.perf_no_media)
                transLine.visibility = View.GONE
                nextLine.text = ""
            }
            LyricsStatus.LOADING -> {
                resetCache()
                prevLine.text = ""
                currentLine.text = getString(R.string.status_loading)
                transLine.visibility = View.GONE
                nextLine.text = ""
            }
            LyricsStatus.NOT_FOUND -> {
                resetCache()
                prevLine.text = ""
                currentLine.text = getString(R.string.perf_not_found)
                transLine.visibility = View.GONE
                nextLine.text = ""
            }
            LyricsStatus.ERROR -> {
                resetCache()
                prevLine.text = ""
                currentLine.text = getString(R.string.perf_error)
                transLine.visibility = View.GONE
                nextLine.text = ""
            }
            LyricsStatus.PLAIN_ONLY -> {
                renderPlain(state)
            }
            LyricsStatus.FOUND -> {
                renderSynced(state, accentColor)
            }
        }
    }

    private fun resetCache() {
        lastRenderedIndex = -1
        lastRenderedWord = -1
        lastRenderedTrans = null
    }

    private fun renderPlain(state: LyricsState) {
        val lines = state.lines
        if (lines.isEmpty()) {
            prevLine.text = ""
            currentLine.text = "♪"
            transLine.visibility = View.GONE
            nextLine.text = ""
            return
        }

        val durationMs = state.track?.durationMs ?: 0
        val posMs = try {
            mediaTracker.getCurrentPositionMs().coerceAtLeast(0)
        } catch (_: Exception) { 0L }

        val idx = if (durationMs > 0) {
            ((posMs.toFloat() / durationMs) * lines.size).toInt()
                .coerceIn(0, lines.size - 1)
        } else 0

        updateSideLine(prevLine, lines.getOrNull(idx - 1)?.text)
        currentLine.text = lines[idx].text.ifBlank { "♪" }
        updateTranslation(state.translatedLines?.getOrNull(idx))
        updateSideLine(nextLine, lines.getOrNull(idx + 1)?.text)
    }

    private fun renderSynced(state: LyricsState, accentColor: Int) {
        val idx = state.currentIndex
        val wordIdx = state.currentWordIndex
        val lines = state.lines

        if (idx < 0 || idx >= lines.size) {
            prevLine.text = ""
            currentLine.text = "♪"
            transLine.visibility = View.GONE
            nextLine.text = ""
            return
        }

        val currentTrans = state.translatedLines?.getOrNull(idx)?.takeIf { it.isNotBlank() }
        val lineChanged = idx != lastRenderedIndex
        val wordChanged = wordIdx != lastRenderedWord
        val transChanged = currentTrans != lastRenderedTrans
        if (!lineChanged && !wordChanged && !transChanged) return

        lastRenderedIndex = idx
        lastRenderedWord = wordIdx
        lastRenderedTrans = currentTrans

        if (lineChanged) {
            updateSideLine(prevLine, lines.getOrNull(idx - 1)?.text)
            updateSideLine(nextLine, lines.getOrNull(idx + 1)?.text)
        }

        updateTranslation(currentTrans)

        val line = lines[idx]
        if (line.words.isNotEmpty() && wordIdx >= 0) {
            val accentBg = setAlpha(accentColor, 0.30f)
            currentLine.text = buildKaraokeSpannable(line, wordIdx, accentColor, accentBg)
        } else {
            currentLine.text = line.text.ifBlank { "♪" }
        }
    }

    private fun updateTranslation(text: String?) {
        if (!text.isNullOrBlank()) {
            transLine.text = text
            transLine.visibility = View.VISIBLE
        } else {
            transLine.visibility = View.GONE
        }
    }

    private fun buildKaraokeSpannable(
        line: LyricLine,
        activeWordIdx: Int,
        accentColor: Int,
        accentBg: Int
    ): SpannableStringBuilder {
        val ssb = SpannableStringBuilder()
        line.words.forEachIndexed { wi, word ->
            val start = ssb.length
            ssb.append(word.text)
            val end = ssb.length

            if (wi == activeWordIdx) {
                ssb.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                ssb.setSpan(ForegroundColorSpan(accentColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                ssb.setSpan(BackgroundColorSpan(accentBg), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }

            if (wi < line.words.size - 1) ssb.append(" ")
        }
        return ssb
    }

    private fun updateSideLine(tv: TextView, text: String?) {
        val newText = text ?: ""
        if (tv.text.toString() == newText) return
        tv.animate().alpha(0f).setDuration(90).withEndAction {
            tv.text = newText
            tv.animate().alpha(1f).setDuration(160).start()
        }.start()
    }

    companion object {
        private val DEFAULT_ACCENT = Color.parseColor("#FFD54F")

        private fun setAlpha(color: Int, alpha: Float): Int {
            val a = (alpha * 255).toInt().coerceIn(0, 255)
            return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
        }
    }
}
