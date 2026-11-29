package com.subha.gittrack

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

class StreaksFragment : Fragment() {

    private val heatmapPalette = intArrayOf(
        Color.parseColor("#1B2028"), // 0 commits
        Color.parseColor("#0E4429"), // 1-2 commits
        Color.parseColor("#006D32"), // 3-5 commits
        Color.parseColor("#26A641"), // 6-8 commits
        Color.parseColor("#39FF88")  // 9+ commits
    )

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        return inflater.inflate(R.layout.fragment_streaks, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val heatmapContainer = view.findViewById<LinearLayout>(R.id.heatmapContainer)
        val hsvHeatmap = view.findViewById<HorizontalScrollView>(R.id.hsvHeatmap)
        val tvSelectedDayInfo = view.findViewById<TextView>(R.id.tvSelectedDayInfo)

        buildContributionHeatmap(heatmapContainer, tvSelectedDayInfo)

        // Scroll to the latest week on the right edge
        hsvHeatmap.post {
            hsvHeatmap.fullScroll(HorizontalScrollView.FOCUS_RIGHT)
        }
    }

    private fun buildContributionHeatmap(
        container: LinearLayout,
        tvSelectedDayInfo: TextView
    ) {
        container.removeAllViews()

        val weeks = 16
        val daysPerWeek = 7
        val totalDays = weeks * daysPerWeek
        val cellSize = dpToPx(14)
        val cellMargin = dpToPx(2)
        val cornerRadius = dpToPx(3).toFloat()

        val dateFormat = SimpleDateFormat("MMM d", Locale.getDefault())
        val baseCalendar = Calendar.getInstance().apply {
            add(Calendar.DAY_OF_YEAR, -(totalDays - 1))
        }

        // Deterministic sample commits (keeps last 47 days active to match the 47d streak)
        for (week in 0 until weeks) {
            val weekColumn = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }

            for (day in 0 until daysPerWeek) {
                val dayIndex = week * daysPerWeek + day
                val daysAgo = (totalDays - 1) - dayIndex

                val commits = when {
                    daysAgo == 0 -> 2
                    daysAgo < 47 -> ((dayIndex * 7 + week * 3) % 10) + 1
                    (dayIndex * 5 + week) % 4 == 0 -> 0
                    else -> ((dayIndex * 3 + week) % 7) + 1
                }

                val level = when {
                    commits == 0 -> 0
                    commits <= 2 -> 1
                    commits <= 5 -> 2
                    commits <= 8 -> 3
                    else -> 4
                }

                val labelDate = dateFormat.format(baseCalendar.time)
                baseCalendar.add(Calendar.DAY_OF_YEAR, 1)

                val cell = View(requireContext()).apply {
                    layoutParams = LinearLayout.LayoutParams(cellSize, cellSize).apply {
                        setMargins(cellMargin, cellMargin, cellMargin, cellMargin)
                    }
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        this.cornerRadius = cornerRadius
                        setColor(heatmapPalette[level])
                    }
                    setOnClickListener {
                        val suffix = if (commits == 1) "commit" else "commits"
                        tvSelectedDayInfo.text = "$labelDate • $commits $suffix"
                    }
                }

                weekColumn.addView(cell)
            }

            container.addView(weekColumn)
        }
    }

    private fun dpToPx(dp: Int): Int {
        return (dp * resources.displayMetrics.density).toInt()
    }
}