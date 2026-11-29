package com.subha.gittrack

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Locale

class StreaksFragment : Fragment() {

    private val heatmapPalette = intArrayOf(
        Color.parseColor("#1B2028"),
        Color.parseColor("#0E4429"),
        Color.parseColor("#006D32"),
        Color.parseColor("#26A641"),
        Color.parseColor("#39FF88")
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

        val tvStreaksSubtitle = view.findViewById<TextView>(R.id.tvStreaksSubtitle)
        val tvStreaksBadge = view.findViewById<TextView>(R.id.tvStreaksBadge)
        val heatmapContainer = view.findViewById<LinearLayout>(R.id.heatmapContainer)
        val hsvHeatmap = view.findViewById<HorizontalScrollView>(R.id.hsvHeatmap)
        val tvSelectedDayInfo = view.findViewById<TextView>(R.id.tvSelectedDayInfo)

        val tvBreakdownCurrent = view.findViewById<TextView>(R.id.tvBreakdownCurrent)
        val tvBreakdownBest = view.findViewById<TextView>(R.id.tvBreakdownBest)
        val tvBreakdown16w = view.findViewById<TextView>(R.id.tvBreakdown16w)
        val tvBreakdownDailyAvg = view.findViewById<TextView>(R.id.tvBreakdownDailyAvg)

        val tvMilestoneTitle = view.findViewById<TextView>(R.id.tvMilestoneTitle)
        val tvMilestoneCount = view.findViewById<TextView>(R.id.tvMilestoneCount)
        val pbMilestone = view.findViewById<ProgressBar>(R.id.pbMilestone)
        val tvMilestoneSub = view.findViewById<TextView>(R.id.tvMilestoneSub)

        viewLifecycleOwner.lifecycleScope.launch {
            val handle = GitTrackRepository.getConnectedGithubHandle(requireContext())
            if (handle.isBlank()) {
                if (!isAdded) return@launch
                tvStreaksSubtitle.text = "Link your GitHub handle in Profile"
                tvSelectedDayInfo.text = "Not linked"
                return@launch
            }

            val stats = GitTrackRepository.fetchUserStats(handle)
            if (!isAdded || stats == null) return@launch

            val formatter = NumberFormat.getIntegerInstance(Locale.US)
            tvStreaksSubtitle.text = "@${stats.username} • 16-week heatmap"
            tvStreaksBadge.text = "${stats.currentStreak} DAYS"

            tvBreakdownCurrent.text = "${stats.currentStreak} days"
            tvBreakdownBest.text = "${stats.bestStreak} days"
            tvBreakdown16w.text = formatter.format(stats.commits16Weeks)
            tvBreakdownDailyAvg.text = String.format(Locale.US, "%.1f / d", stats.commits16Weeks / 112.0)

            // Dynamic milestone tier
            val target = listOf(7, 14, 30, 50, 100, 365).firstOrNull { it > stats.currentStreak } ?: 365
            val remaining = (target - stats.currentStreak).coerceAtLeast(0)
            tvMilestoneTitle.text = "$target-Day Consistency Badge"
            tvMilestoneCount.text = "${stats.currentStreak} / ${target}d"
            pbMilestone.max = target
            pbMilestone.progress = stats.currentStreak.coerceAtMost(target)
            tvMilestoneSub.text = "$remaining days left to unlock • Best run: ${stats.bestStreak}d"

            buildLiveHeatmap(heatmapContainer, tvSelectedDayInfo, stats.contributions.takeLast(112))
            hsvHeatmap.post { hsvHeatmap.fullScroll(HorizontalScrollView.FOCUS_RIGHT) }
        }
    }

    private fun buildLiveHeatmap(
        container: LinearLayout,
        tvSelectedDayInfo: TextView,
        days: List<ContributionDay>
    ) {
        container.removeAllViews()
        if (days.isEmpty()) return

        val cellSize = dpToPx(14)
        val cellMargin = dpToPx(2)
        val cornerRadius = dpToPx(3).toFloat()
        val inputFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val outputFmt = SimpleDateFormat("MMM d", Locale.getDefault())

        val weeks = days.chunked(7)
        for (week in weeks) {
            val weekColumn = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }

            for (day in week) {
                val formattedDate = try {
                    inputFmt.parse(day.date)?.let { outputFmt.format(it) } ?: day.date
                } catch (_: Exception) {
                    day.date
                }

                val cell = View(requireContext()).apply {
                    layoutParams = LinearLayout.LayoutParams(cellSize, cellSize).apply {
                        setMargins(cellMargin, cellMargin, cellMargin, cellMargin)
                    }
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        this.cornerRadius = cornerRadius
                        setColor(heatmapPalette[day.level.coerceIn(0, 4)])
                    }
                    setOnClickListener {
                        val suffix = if (day.count == 1) "commit" else "commits"
                        tvSelectedDayInfo.text = "$formattedDate • ${day.count} $suffix"
                    }
                }
                weekColumn.addView(cell)
            }
            container.addView(weekColumn)
        }
    }

    private fun dpToPx(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()
}