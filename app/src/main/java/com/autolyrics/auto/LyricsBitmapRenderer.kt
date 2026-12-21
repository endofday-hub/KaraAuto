package com.autolyrics.auto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import com.autolyrics.R
import com.autolyrics.model.AlbumColors
import com.autolyrics.model.LyricLine
import com.autolyrics.model.LyricsState
import com.autolyrics.model.LyricsStatus

/**
 * Renders high-contrast, large-print lyrics directly onto a square album art bitmap
 * so Android Auto displays clearly readable lyrics in the large Now Playing / dashboard card.
 */
object LyricsBitmapRenderer {

    private const val SIZE = 640
    private const val H_PAD = 42
    private const val CONTENT_WIDTH = SIZE - H_PAD * 2

    private val DEFAULT_ACCENT = Color.parseColor("#FFD54F")
    private val DEFAULT_TOP_BG = Color.parseColor("#181828")
    private val DEFAULT_BOTTOM_BG = Color.parseColor("#0A0A12")

    private var lastRenderKey: String? = null
    private var lastBitmap: Bitmap? = null

    fun resetCache() {
        lastRenderKey = null
        lastBitmap = null
    }

    fun render(
        context: Context,
        state: LyricsState,
        lineIdx: Int,
        wordIdx: Int,
        karaokeEnabled: Boolean
    ): Bitmap {
        val track = state.track
        val prevText = if (state.status == LyricsStatus.FOUND || state.status == LyricsStatus.PLAIN_ONLY) {
            state.lines.getOrNull(lineIdx - 1)?.text?.ifBlank { "" } ?: ""
        } else ""

        val currentLine: LyricLine? = when (state.status) {
            LyricsStatus.FOUND, LyricsStatus.PLAIN_ONLY -> state.lines.getOrNull(lineIdx)
            else -> null
        }

        val currentText = when (state.status) {
            LyricsStatus.NO_MEDIA -> context.getString(R.string.aa_no_media_card)
            LyricsStatus.LOADING -> context.getString(R.string.status_loading)
            LyricsStatus.NOT_FOUND -> context.getString(R.string.aa_not_found)
            LyricsStatus.ERROR -> context.getString(R.string.aa_error)
            LyricsStatus.FOUND, LyricsStatus.PLAIN_ONLY -> currentLine?.text?.ifBlank { "♪" } ?: "♪"
        }

        val nextText = if (state.status == LyricsStatus.FOUND || state.status == LyricsStatus.PLAIN_ONLY) {
            state.lines.getOrNull(lineIdx + 1)?.text?.ifBlank { "" } ?: ""
        } else ""

        val translatedText = if (state.status == LyricsStatus.FOUND || state.status == LyricsStatus.PLAIN_ONLY) {
            state.translatedLines?.getOrNull(lineIdx)?.takeIf { it.isNotBlank() }
        } else null

        val hasKaraoke = karaokeEnabled &&
            state.status == LyricsStatus.FOUND &&
            currentLine != null &&
            currentLine.words.isNotEmpty() &&
            wordIdx >= 0

        val artId = state.albumArt?.generationId ?: 0
        val renderKey = buildString {
            append(track?.title).append('|').append(track?.artist).append('|')
            append(state.status.name).append('|')
            append(lineIdx).append('|')
            append(if (hasKaraoke) wordIdx else -1).append('|')
            append(translatedText ?: "").append('|')
            append(artId).append('|')
            append(state.source)
        }

        val cached = lastBitmap
        if (renderKey == lastRenderKey && cached != null) {
            return cached
        }

        val bitmap = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        drawBackground(canvas, state.albumArt, state.albumColors)

        val accentColor = state.albumColors?.vibrant?.let { brightenForDarkBg(it) } ?: DEFAULT_ACCENT

        // Top track header
        val headerText = if (track != null) {
            if (track.artist.isNotBlank()) "${track.title}  ·  ${track.artist}" else track.title
        } else {
            context.getString(R.string.app_name)
        }
        val headerPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(200, 255, 255, 255)
            textSize = 24f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        val ellipsizedHeader = TextUtils.ellipsize(
            headerText, headerPaint, CONTENT_WIDTH.toFloat(), TextUtils.TruncateAt.END
        )
        canvas.drawText(ellipsizedHeader, 0, ellipsizedHeader.length, H_PAD.toFloat(), 54f, headerPaint)

        // Subtle accent divider bar
        val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(180, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
        }
        canvas.drawRoundRect(H_PAD.toFloat(), 70f, (H_PAD + 72).toFloat(), 75f, 3f, 3f, barPaint)

        // Previous lyric line
        val prevPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(135, 235, 235, 245)
            textSize = 30f
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        }
        val prevLayout = if (prevText.isNotBlank()) {
            buildStaticLayout(prevText, prevPaint, CONTENT_WIDTH, 2)
        } else null

        // Current lyric line (auto-sized for high glanceability)
        val currentCharSeq: CharSequence = if (hasKaraoke && currentLine != null) {
            buildKaraokeSpan(currentLine, wordIdx, accentColor)
        } else {
            currentText
        }
        val currentPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setShadowLayer(8f, 0f, 3f, Color.argb(180, 0, 0, 0))
        }
        val currentLayout = buildAutoSizedLayout(
            text = currentCharSeq,
            paint = currentPaint,
            width = CONTENT_WIDTH,
            maxHeight = 250,
            maxTextSize = 62f,
            minTextSize = 34f,
            maxLines = 4
        )

        // Optional translation line
        val transPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(225, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
            textSize = 26f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        val transLayout = if (!translatedText.isNullOrBlank()) {
            buildStaticLayout(translatedText, transPaint, CONTENT_WIDTH, 2)
        } else null

        // Next lyric line
        val nextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(165, 235, 235, 245)
            textSize = 32f
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        }
        val nextLayout = if (nextText.isNotBlank()) {
            buildStaticLayout(nextText, nextPaint, CONTENT_WIDTH, 2)
        } else null

        // Vertical centering inside [96 .. 586]
        val gap = 24
        val smallGap = 14
        val totalHeight =
            (prevLayout?.let { it.height + gap } ?: 0) +
            currentLayout.height +
            (transLayout?.let { smallGap + it.height } ?: 0) +
            (nextLayout?.let { gap + it.height } ?: 0)

        val zoneTop = 98
        val zoneBottom = 588
        var y = zoneTop + ((zoneBottom - zoneTop - totalHeight) / 2).coerceAtLeast(0)

        prevLayout?.let {
            drawLayout(canvas, it, H_PAD.toFloat(), y.toFloat())
            y += it.height + gap
        }

        // Highlight strip behind current line
        val curTop = y - 10f
        val curBottom = y + currentLayout.height + 10f
        val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(56, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
        }
        canvas.drawRoundRect(
            (H_PAD - 14).toFloat(), curTop,
            (SIZE - H_PAD + 14).toFloat(), curBottom,
            18f, 18f, pillPaint
        )
        drawLayout(canvas, currentLayout, H_PAD.toFloat(), y.toFloat())
        y += currentLayout.height

        transLayout?.let {
            y += smallGap
            drawLayout(canvas, it, H_PAD.toFloat(), y.toFloat())
            y += it.height
        }

        nextLayout?.let {
            y += gap
            drawLayout(canvas, it, H_PAD.toFloat(), y.toFloat())
        }

        // Bottom source badge
        if (state.source.isNotBlank()) {
            val badgePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(140, 220, 220, 235)
                textSize = 20f
                typeface = Typeface.create("sans-serif", Typeface.NORMAL)
                textAlign = Paint.Align.CENTER
            }
            canvas.drawText(state.source, SIZE / 2f, 616f, badgePaint)
        }

        lastRenderKey = renderKey
        lastBitmap = bitmap
        return bitmap
    }

    private fun drawBackground(canvas: Canvas, art: Bitmap?, colors: AlbumColors?) {
        if (art != null && !art.isRecycled) {
            val src = centerCropRect(art.width, art.height)
            val dst = Rect(0, 0, SIZE, SIZE)
            val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(art, src, dst, imgPaint)
            val dimPaint = Paint().apply {
                shader = LinearGradient(
                    0f, 0f, 0f, SIZE.toFloat(),
                    intArrayOf(
                        Color.argb(205, 10, 10, 18),
                        Color.argb(215, 6, 6, 12),
                        Color.argb(225, 8, 8, 16)
                    ),
                    floatArrayOf(0f, 0.5f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, SIZE.toFloat(), SIZE.toFloat(), dimPaint)
        } else {
            val topColor = colors?.dominant ?: DEFAULT_TOP_BG
            val bottomColor = colors?.dominantDark ?: DEFAULT_BOTTOM_BG
            val bgPaint = Paint().apply {
                shader = LinearGradient(
                    0f, 0f, 0f, SIZE.toFloat(),
                    topColor, bottomColor, Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, SIZE.toFloat(), SIZE.toFloat(), bgPaint)
        }
    }

    private fun centerCropRect(w: Int, h: Int): Rect {
        return if (w >= h) {
            val left = (w - h) / 2
            Rect(left, 0, left + h, h)
        } else {
            val top = (h - w) / 2
            Rect(0, top, w, top + w)
        }
    }

    private fun buildKaraokeSpan(line: LyricLine, activeWordIdx: Int, accentColor: Int): CharSequence {
        val ssb = SpannableStringBuilder()
        line.words.forEachIndexed { i, word ->
            val start = ssb.length
            ssb.append(word.text)
            val end = ssb.length
            if (i == activeWordIdx) {
                ssb.setSpan(ForegroundColorSpan(accentColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                ssb.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (i < line.words.size - 1) ssb.append(' ')
        }
        return ssb
    }

    private fun buildAutoSizedLayout(
        text: CharSequence,
        paint: TextPaint,
        width: Int,
        maxHeight: Int,
        maxTextSize: Float,
        minTextSize: Float,
        maxLines: Int
    ): StaticLayout {
        var size = maxTextSize
        while (size > minTextSize) {
            paint.textSize = size
            val layout = buildStaticLayout(text, paint, width, maxLines, ellipsize = false)
            if (layout.height <= maxHeight && layout.lineCount <= maxLines) {
                return layout
            }
            size -= 4f
        }
        paint.textSize = minTextSize
        return buildStaticLayout(text, paint, width, maxLines, ellipsize = true)
    }

    private fun buildStaticLayout(
        text: CharSequence,
        paint: TextPaint,
        width: Int,
        maxLines: Int,
        ellipsize: Boolean = true
    ): StaticLayout {
        val builder = StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(4f, 1.15f)
            .setIncludePad(false)
            .setMaxLines(maxLines)
        if (ellipsize) {
            builder.setEllipsize(TextUtils.TruncateAt.END)
        }
        return builder.build()
    }

    private fun drawLayout(canvas: Canvas, layout: StaticLayout, x: Float, y: Float) {
        canvas.save()
        canvas.translate(x, y)
        layout.draw(canvas)
        canvas.restore()
    }

    private fun brightenForDarkBg(color: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        if (hsv[2] < 0.85f) hsv[2] = 0.92f
        if (hsv[1] > 0.75f) hsv[1] = 0.65f
        return Color.HSVToColor(hsv)
    }
}
