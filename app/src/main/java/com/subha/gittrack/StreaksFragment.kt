package com.subha.gittrack

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.subha.gittrack.UiMotion.animateCountTo
import com.subha.gittrack.UiMotion.animateProgressSmooth
import com.subha.gittrack.UiMotion.applySpringPress
import com.subha.gittrack.UiMotion.applyTopStatusBarInset
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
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

    private lateinit var swipeRefreshStreaks: SwipeRefreshLayout
    private lateinit var tvStreaksSubtitle: TextView
    private lateinit var tvStreaksBadge: TextView
    private lateinit var heatmapContainer: LinearLayout
    private lateinit var hsvHeatmap: HorizontalScrollView
    private lateinit var tvSelectedDayInfo: TextView

    private lateinit var tvBreakdownCurrent: TextView
    private lateinit var tvBreakdownBest: TextView
    private lateinit var tvBreakdown16w: TextView
    private lateinit var tvBreakdownDailyAvg: TextView

    private lateinit var tvMilestoneTitle: TextView
    private lateinit var tvMilestoneCount: TextView
    private lateinit var pbMilestone: ProgressBar
    private lateinit var tvMilestoneSub: TextView

    private var loadJob: Job? = null
    private var hasLoadedOnce = false
    private var lastBoundStats: GitHubUserStats? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        return inflater.inflate(R.layout.fragment_streaks, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        view.findViewById<View>(R.id.streaksScrollView)?.applyTopStatusBarInset()

        swipeRefreshStreaks = view.findViewById(R.id.swipeRefreshStreaks)
        tvStreaksSubtitle = view.findViewById(R.id.tvStreaksSubtitle)
        tvStreaksBadge = view.findViewById(R.id.tvStreaksBadge)
        heatmapContainer = view.findViewById(R.id.heatmapContainer)
        hsvHeatmap = view.findViewById(R.id.hsvHeatmap)
        tvSelectedDayInfo = view.findViewById(R.id.tvSelectedDayInfo)

        tvBreakdownCurrent = view.findViewById(R.id.tvBreakdownCurrent)
        tvBreakdownBest = view.findViewById(R.id.tvBreakdownBest)
        tvBreakdown16w = view.findViewById(R.id.tvBreakdown16w)
        tvBreakdownDailyAvg = view.findViewById(R.id.tvBreakdownDailyAvg)

        tvMilestoneTitle = view.findViewById(R.id.tvMilestoneTitle)
        tvMilestoneCount = view.findViewById(R.id.tvMilestoneCount)
        pbMilestone = view.findViewById(R.id.pbMilestone)
        tvMilestoneSub = view.findViewById(R.id.tvMilestoneSub)

        swipeRefreshStreaks.setColorSchemeColors(Color.parseColor("#39FF88"))
        swipeRefreshStreaks.setProgressBackgroundColorSchemeColor(Color.parseColor("#161B22"))
        swipeRefreshStreaks.setOnRefreshListener {
            loadStreaks(forceRefresh = true)
        }

        view.findViewById<View>(R.id.btnShareStreak)?.let { btnShare ->
            btnShare.applySpringPress(0.90f)
            btnShare.setOnClickListener {
                val stats = lastBoundStats
                if (stats == null) {
                    GitTrackSnackbar.show(
                        activity = requireActivity(),
                        message = "Wait for streak stats to load first",
                        type = GitTrackSnackbar.Type.INFO
                    )
                    return@setOnClickListener
                }

                btnShare.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                btnShare.isEnabled = false
                viewLifecycleOwner.lifecycleScope.launch {
                    try {
                        StreakShareCardGenerator.shareStreakCard(requireContext(), stats)
                    } catch (_: Exception) {
                        if (isAdded) {
                            GitTrackSnackbar.show(
                                activity = requireActivity(),
                                message = "Could not generate streak card",
                                type = GitTrackSnackbar.Type.ERROR
                            )
                        }
                    } finally {
                        if (isAdded) btnShare.isEnabled = true
                    }
                }
            }
        }

        val cachedHandle = GitTrackRepository.getCachedHandle(requireContext())
        val cachedStats = if (cachedHandle.isNotBlank()) {
            GitTrackRepository.getCachedUserStats(cachedHandle)
        } else {
            null
        }

        if (cachedStats != null) {
            hasLoadedOnce = true
            bindStreakStats(cachedStats)
        } else {
            hasLoadedOnce = false
            showInitialLoadingState()
        }

        loadStreaks(forceRefresh = false)
    }

    override fun onDestroyView() {
        loadJob?.cancel()
        lastBoundStats = null
        super.onDestroyView()
    }

    private fun bindStreakStats(stats: GitHubUserStats) {
        if (stats == lastBoundStats) return
        lastBoundStats = stats
        GitTrackWidgetProvider.refreshAllFromCache(requireContext())

        tvStreaksSubtitle.text = "@${stats.username} • 16-week heatmap"
        tvStreaksBadge.text = "${stats.currentStreak} DAYS"
        tvSelectedDayInfo.text = "Tap a square"

        tvBreakdownCurrent.text = "${stats.currentStreak} days"
        tvBreakdownBest.text = "${stats.bestStreak} days"
        tvBreakdown16w.animateCountTo(stats.commits16Weeks, durationMs = 360L)
        tvBreakdownDailyAvg.text = String.format(Locale.US, "%.1f / d", stats.commits16Weeks / 112.0)

        val target = listOf(7, 14, 30, 50, 100, 365).firstOrNull { it > stats.currentStreak } ?: 365
        val remaining = (target - stats.currentStreak).coerceAtLeast(0)
        tvMilestoneTitle.text = "$target-Day Consistency Badge"
        tvMilestoneCount.text = "${stats.currentStreak} / ${target}d"
        pbMilestone.animateProgressSmooth(stats.currentStreak, target, durationMs = 520L)
        tvMilestoneSub.text = "$remaining days left to unlock • Best run: ${stats.bestStreak}d"

        val last112 = stats.contributions.takeLast(112)
        heatmapContainer.post {
            if (!isAdded || view == null) return@post
            buildLiveHeatmap(heatmapContainer, tvSelectedDayInfo, last112)
            hsvHeatmap.post {
                if (isAdded && view != null) {
                    hsvHeatmap.fullScroll(HorizontalScrollView.FOCUS_RIGHT)
                }
            }
        }
    }

    private fun showInitialLoadingState() {
        tvStreaksSubtitle.text = "Syncing 16-week heatmap..."
        tvStreaksBadge.text = "-- DAYS"
        tvSelectedDayInfo.text = "Syncing..."
        tvBreakdownCurrent.text = "--"
        tvBreakdownBest.text = "--"
        tvBreakdown16w.text = "--"
        tvBreakdownDailyAvg.text = "--"
        tvMilestoneTitle.text = "Consistency Badge"
        tvMilestoneCount.text = "-- / --"
        pbMilestone.progress = 0
        tvMilestoneSub.text = "Loading milestone progress..."
    }

    private fun loadStreaks(forceRefresh: Boolean) {
        val appContext = requireContext().applicationContext

        if (!forceRefresh && hasLoadedOnce) {
            val cachedHandle = GitTrackRepository.getCachedHandle(appContext)
            if (cachedHandle.isNotBlank() && GitTrackRepository.isUserStatsFresh(cachedHandle)) {
                return
            }
        }

        loadJob?.cancel()
        loadJob = viewLifecycleOwner.lifecycleScope.launch {
            if (forceRefresh || !hasLoadedOnce) {
                swipeRefreshStreaks.isRefreshing = true
            }
            try {
                val handle = GitTrackRepository.getConnectedGithubHandle(appContext)
                if (handle.isBlank()) {
                    if (!isAdded) return@launch
                    tvStreaksSubtitle.text = "Link your GitHub handle in Profile"
                    tvStreaksBadge.text = "UNLINKED"
                    tvSelectedDayInfo.text = "Not linked"
                    tvMilestoneSub.text = "Connect your GitHub username in Profile to track streaks"
                    return@launch
                }

                val stats = GitTrackRepository.fetchUserStats(handle, forceRefresh)
                if (!isAdded) return@launch

                if (stats == null) {
                    if (!hasLoadedOnce) {
                        tvStreaksSubtitle.text = "Offline or rate-limited • pull to retry"
                        tvSelectedDayInfo.text = "Unavailable"
                        tvMilestoneSub.text = "Add a read-only GitHub PAT in Profile for 5,000 req/hr"
                    } else if (forceRefresh) {
                        GitTrackSnackbar.show(
                            activity = requireActivity(),
                            message = "Could not refresh streaks",
                            type = GitTrackSnackbar.Type.ERROR,
                            actionLabel = "Retry"
                        ) { loadStreaks(forceRefresh = true) }
                    }
                    return@launch
                }

                hasLoadedOnce = true
                bindStreakStats(stats)
            } finally {
                if (isAdded) {
                    swipeRefreshStreaks.isRefreshing = false
                }
            }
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