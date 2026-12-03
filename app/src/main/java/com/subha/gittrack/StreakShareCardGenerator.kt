package com.subha.gittrack

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.content.res.ResourcesCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.NumberFormat
import java.util.Locale

object StreakShareCardGenerator {

    private const val CARD_WIDTH = 1200
    private const val CARD_HEIGHT = 820

    private val HEATMAP_PALETTE = intArrayOf(
        Color.parseColor("#1B2028"),
        Color.parseColor("#0E4429"),
        Color.parseColor("#006D32"),
        Color.parseColor("#26A641"),
        Color.parseColor("#39FF88")
    )

    suspend fun shareStreakCard(context: Context, stats: GitHubUserStats) {
        val file = withContext(Dispatchers.Default) {
            val bitmap = renderCardBitmap(context, stats)
            try {
                saveBitmapToCache(context, bitmap, stats.username)
            } finally {
                bitmap.recycle()
            }
        }

        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )

        val shareText = buildString {
            append("${stats.currentStreak}-day GitHub streak")
            if (stats.commitsYear > 0) {
                val formatted = NumberFormat.getIntegerInstance(Locale.US).format(stats.commitsYear)
                append(" • $formatted commits this year")
            }
            append(" (@${stats.username}) via #GitTrack")
        }

        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, shareText)
            clipData = ClipData.newUri(context.contentResolver, "GitTrack Streak Card", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        context.startActivity(Intent.createChooser(shareIntent, "Share Streak Card"))
    }

    private fun renderCardBitmap(context: Context, stats: GitHubUserStats): Bitmap {
        val bitmap = Bitmap.createBitmap(CARD_WIDTH, CARD_HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val spaceGrotesk = ResourcesCompat.getFont(context, R.font.space_grotesk) ?: Typeface.DEFAULT
        val spaceGroteskBold = Typeface.create(spaceGrotesk, Typeface.BOLD)
        val jetbrainsMono = ResourcesCompat.getFont(context, R.font.jetbrains_mono) ?: Typeface.MONOSPACE
        val jetbrainsMonoBold = Typeface.create(jetbrainsMono, Typeface.BOLD)
        val numberFmt = NumberFormat.getIntegerInstance(Locale.US)

        // 1. Deep dark background + ambient emerald spotlight
        canvas.drawColor(Color.parseColor("#0B0D12"))
        val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                240f, 120f, 680f,
                intArrayOf(Color.parseColor("#2B39FF88"), Color.parseColor("#000B0D12")),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, CARD_WIDTH.toFloat(), CARD_HEIGHT.toFloat(), glowPaint)

        // 2. Main top-lit glass card container
        val cardRect = RectF(48f, 48f, CARD_WIDTH - 48f, CARD_HEIGHT - 48f)
        val cardFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, cardRect.top, 0f, cardRect.bottom,
                Color.parseColor("#151B24"),
                Color.parseColor("#10141B"),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRoundRect(cardRect, 40f, 40f, cardFillPaint)

        val cardBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
            shader = LinearGradient(
                0f, cardRect.top, 0f, cardRect.bottom,
                intArrayOf(
                    Color.parseColor("#33FFFFFF"),
                    Color.parseColor("#14FFFFFF"),
                    Color.parseColor("#0AFFFFFF")
                ),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRoundRect(cardRect, 40f, 40f, cardBorderPaint)

        // 3. Top Header: Brand squircle + GitTrack title + @handle pill
        val logoSquircle = RectF(96f, 96f, 168f, 168f)
        val logoBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#162820")
        }
        val logoBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = Color.parseColor("#3D39FF88")
        }
        canvas.drawRoundRect(logoSquircle, 20f, 20f, logoBgPaint)
        canvas.drawRoundRect(logoSquircle, 20f, 20f, logoBorderPaint)

        ContextCompat.getDrawable(context, R.drawable.ic_github_logo)?.mutate()?.let { icon ->
            icon.setTint(Color.parseColor("#39FF88"))
            icon.setBounds(112, 112, 152, 152)
            icon.draw(canvas)
        }

        val brandTitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 36f
            typeface = spaceGroteskBold
        }
        val brandSubPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#39FF88")
            textSize = 20f
            typeface = jetbrainsMono
        }
        canvas.drawText("GitTrack", 188f, 130f, brandTitlePaint)
        canvas.drawText("CONSISTENCY REPORT", 188f, 160f, brandSubPaint)

        val handleText = "@${stats.username}"
        val handleTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E5E7EB")
            textSize = 24f
            typeface = jetbrainsMonoBold
        }
        val handleTextWidth = handleTextPaint.measureText(handleText)
        val pillRect = RectF(
            CARD_WIDTH - 96f - handleTextWidth - 48f,
            104f,
            CARD_WIDTH - 96f,
            160f
        )
        val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#1B222D") }
        val pillStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = Color.parseColor("#24FFFFFF")
        }
        canvas.drawRoundRect(pillRect, 28f, 28f, pillBgPaint)
        canvas.drawRoundRect(pillRect, 28f, 28f, pillStrokePaint)
        canvas.drawText(handleText, pillRect.left + 24f, pillRect.top + 36f, handleTextPaint)

        // 4. Hero Streak & KPI Row
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#9CA3AF")
            textSize = 20f
            typeface = jetbrainsMono
            letterSpacing = 0.08f
        }
        canvas.drawText("CURRENT STREAK", 96f, 240f, labelPaint)

        val heroNumberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#39FF88")
            textSize = 112f
            typeface = spaceGroteskBold
        }
        val streakStr = stats.currentStreak.toString()
        canvas.drawText(streakStr, 92f, 344f, heroNumberPaint)

        val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#9CA3AF")
            textSize = 40f
            typeface = spaceGrotesk
        }
        val streakWidth = heroNumberPaint.measureText(streakStr)
        val unitLabel = if (stats.currentStreak == 1) "day" else "days"
        canvas.drawText(unitLabel, 108f + streakWidth, 344f, unitPaint)

        drawKpiBlock(
            canvas,
            x = 560f,
            y = 240f,
            label = "BEST RUN",
            value = "${stats.bestStreak}d",
            labelPaint = labelPaint,
            valueTypeface = spaceGroteskBold
        )
        drawKpiBlock(
            canvas,
            x = 760f,
            y = 240f,
            label = "16 WEEKS",
            value = numberFmt.format(stats.commits16Weeks),
            labelPaint = labelPaint,
            valueTypeface = spaceGroteskBold
        )
        drawKpiBlock(
            canvas,
            x = 960f,
            y = 240f,
            label = "YEAR TOTAL",
            value = numberFmt.format(stats.commitsYear),
            labelPaint = labelPaint,
            valueTypeface = spaceGroteskBold
        )

        // 5. 16-Week Contribution Heatmap Container
        val heatmapPanel = RectF(96f, 396f, CARD_WIDTH - 96f, 686f)
        val heatmapBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#0D1117") }
        val heatmapBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = Color.parseColor("#18FFFFFF")
        }
        canvas.drawRoundRect(heatmapPanel, 24f, 24f, heatmapBgPaint)
        canvas.drawRoundRect(heatmapPanel, 24f, 24f, heatmapBorderPaint)

        val last112 = stats.contributions.takeLast(112)
        val padded = if (last112.size < 112) {
            List(112 - last112.size) { ContributionDay("", 0, 0) } + last112
        } else {
            last112
        }

        val cols = 16
        val rows = 7
        val cellGap = 10f
        val cellSize = 26f
        val totalGridW = cols * cellSize + (cols - 1) * cellGap
        val totalGridH = rows * cellSize + (rows - 1) * cellGap
        val startX = heatmapPanel.centerX() - totalGridW / 2f
        val startY = heatmapPanel.centerY() - totalGridH / 2f

        val cellPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        for (i in padded.indices) {
            val col = i / 7
            val row = i % 7
            val left = startX + col * (cellSize + cellGap)
            val top = startY + row * (cellSize + cellGap)
            cellPaint.color = HEATMAP_PALETTE[padded[i].level.coerceIn(0, 4)]
            canvas.drawRoundRect(
                RectF(left, top, left + cellSize, top + cellSize),
                6f,
                6f,
                cellPaint
            )
        }

        // 6. Footer caption + Legend
        val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#6B7280")
            textSize = 20f
            typeface = jetbrainsMono
        }
        canvas.drawText("16-week activity • tracked with GitTrack", 96f, 732f, footerPaint)

        var legendX = CARD_WIDTH - 96f - (5 * 22f + 4 * 8f)
        val legendY = 714f
        HEATMAP_PALETTE.forEach { swatchColor ->
            cellPaint.color = swatchColor
            canvas.drawRoundRect(
                RectF(legendX, legendY, legendX + 20f, legendY + 20f),
                5f,
                5f,
                cellPaint
            )
            legendX += 28f
        }

        return bitmap
    }

    private fun drawKpiBlock(
        canvas: Canvas,
        x: Float,
        y: Float,
        label: String,
        value: String,
        labelPaint: Paint,
        valueTypeface: Typeface
    ) {
        canvas.drawText(label, x, y, labelPaint)
        val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 46f
            typeface = valueTypeface
        }
        canvas.drawText(value, x, y + 66f, valuePaint)
    }

    private fun saveBitmapToCache(context: Context, bitmap: Bitmap, username: String): File {
        val dir = File(context.cacheDir, "shared_cards").apply { mkdirs() }
        val safeName = username.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val outFile = File(dir, "gittrack_streak_$safeName.png")
        FileOutputStream(outFile).use { stream ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
        }
        return outFile
    }
}