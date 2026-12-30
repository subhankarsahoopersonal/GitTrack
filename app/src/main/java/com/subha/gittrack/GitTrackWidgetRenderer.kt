package com.subha.gittrack

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

object GitTrackWidgetRenderer {

    private const val WEEKS = 16
    private const val DAYS_PER_WEEK = 7
    private const val TOTAL_CELLS = WEEKS * DAYS_PER_WEEK

    // Exact palette matched to StreaksFragment.kt
    private val HEATMAP_PALETTE = intArrayOf(
        Color.parseColor("#1B2028"),
        Color.parseColor("#0E4429"),
        Color.parseColor("#006D32"),
        Color.parseColor("#26A641"),
        Color.parseColor("#39FF88")
    )

    fun getTodayCommitCount(contributions: List<ContributionDay>): Int {
        if (contributions.isEmpty()) return 0
        val now = Date()
        val localToday = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(now)
        val utcToday = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(now)

        val todayEntry = contributions.lastOrNull { it.date == localToday }
            ?: contributions.lastOrNull { it.date == utcToday }
        return todayEntry?.count ?: 0
    }

    /**
     * Renders a crisp 16x7 rounded-square heatmap (~550 KB, safely under RemoteViews Binder limits).
     */
    fun renderHeatmapBitmap(contributions: List<ContributionDay>): Bitmap {
        val cellPx = 28f
        val gapPx = 8f
        val cornerRadius = 7f
        val padPx = 4f

        val width = (padPx * 2 + WEEKS * cellPx + (WEEKS - 1) * gapPx).toInt()
        val height = (padPx * 2 + DAYS_PER_WEEK * cellPx + (DAYS_PER_WEEK - 1) * gapPx).toInt()

        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        val todayBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.2f
            color = Color.parseColor("#8039FF88")
        }

        val last112 = contributions.takeLast(TOTAL_CELLS)
        val leadingPad = (TOTAL_CELLS - last112.size).coerceAtLeast(0)
        val rect = RectF()

        for (index in 0 until TOTAL_CELLS) {
            val col = index / DAYS_PER_WEEK
            val row = index % DAYS_PER_WEEK
            val left = padPx + col * (cellPx + gapPx)
            val top = padPx + row * (cellPx + gapPx)
            rect.set(left, top, left + cellPx, top + cellPx)

            val dataIndex = index - leadingPad
            val day = if (dataIndex in last112.indices) last112[dataIndex] else null
            val level = day?.level?.coerceIn(0, 4) ?: 0

            fillPaint.color = HEATMAP_PALETTE[level]
            canvas.drawRoundRect(rect, cornerRadius, cornerRadius, fillPaint)

            // Subtle neon outline on today's cell when 0 commits so it echoes HomeFragment's today box
            if (index == TOTAL_CELLS - 1 && (day == null || day.count == 0)) {
                rect.inset(1.2f, 1.2f)
                canvas.drawRoundRect(rect, cornerRadius - 1f, cornerRadius - 1f, todayBorderPaint)
            }
        }

        return bitmap
    }
}