package com.subha.gittrack

import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.IdRes
import androidx.core.content.res.ResourcesCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import coil.load
import com.google.android.material.card.MaterialCardView
import com.subha.gittrack.UiMotion.animateCountTo
import com.subha.gittrack.UiMotion.applySpringPress
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

class HomeFragment : Fragment() {

    private lateinit var swipeRefreshHome: SwipeRefreshLayout
    private lateinit var ivHeaderAvatar: ImageView
    private lateinit var tvStreakDays: TextView
    private lateinit var tvStreakGrowthText: TextView
    private lateinit var tvBestStreak: TextView
    private lateinit var layoutWeekStrip: LinearLayout
    private lateinit var tvStatCommits: TextView
    private lateinit var tvStatPrs: TextView
    private lateinit var tvStatStars: TextView
    private lateinit var clusterAvatars: List<ImageView>
    private lateinit var layoutFriendsFeedContainer: LinearLayout

    private var loadJob: Job? = null
    private var hasLoadedOnce = false
    private var lastBoundStats: GitHubUserStats? = null
    private var lastBoundFeed: List<FriendFeedEvent>? = null
    private var lastBoundNoFriends: Boolean? = null
    private var latestFeedEvents: List<FriendFeedEvent> = emptyList()
    private var hasNoTrackedFriends = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        return inflater.inflate(R.layout.fragment_home, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        swipeRefreshHome = view.findViewById(R.id.swipeRefreshHome)
        ivHeaderAvatar = view.findViewById(R.id.ivHeaderAvatar)
        tvStreakDays = view.findViewById(R.id.tvStreakDays)
        tvStreakGrowthText = view.findViewById(R.id.tvStreakGrowthText)
        tvBestStreak = view.findViewById(R.id.tvBestStreak)
        layoutWeekStrip = view.findViewById(R.id.layoutWeekStrip)
        tvStatCommits = view.findViewById(R.id.tvStatCommits)
        tvStatPrs = view.findViewById(R.id.tvStatPrs)
        tvStatStars = view.findViewById(R.id.tvStatStars)
        clusterAvatars = listOf(
            view.findViewById(R.id.ivClusterAvatar1),
            view.findViewById(R.id.ivClusterAvatar2),
            view.findViewById(R.id.ivClusterAvatar3)
        )
        layoutFriendsFeedContainer = view.findViewById(R.id.layoutFriendsFeedContainer)

        swipeRefreshHome.setColorSchemeColors(Color.parseColor("#39FF88"))
        swipeRefreshHome.setProgressBackgroundColorSchemeColor(Color.parseColor("#161B22"))
        swipeRefreshHome.setOnRefreshListener {
            loadDashboardData(forceRefresh = true)
        }

        view.findViewById<View>(R.id.btnNotifications).setOnClickListener {
            NotificationsBottomSheet.show(
                context = requireContext(),
                events = latestFeedEvents,
                noFriendsTracked = hasNoTrackedFriends,
                onOpenSettings = {
                    navigateSafely(R.id.action_homeFragment_to_settingsFragment)
                }
            )
        }

        view.findViewById<View>(R.id.btnHeaderProfile).setOnClickListener {
            navigateSafely(R.id.action_homeFragment_to_settingsFragment)
        }

        view.findViewById<View>(R.id.tvSeeAllFriends).setOnClickListener {
            navigateSafely(R.id.action_homeFragment_to_manageFragment)
        }

        view.findViewById<View>(R.id.cardStreakIcon).setOnClickListener {
            loadDashboardData(forceRefresh = true)
        }

        view.findViewById<View>(R.id.btnNotifications).applySpringPress(0.92f)
        view.findViewById<View>(R.id.btnHeaderProfile).applySpringPress(0.92f)
        view.findViewById<View>(R.id.cardStreakIcon).applySpringPress(0.92f)

        if (!bindCachedDashboard()) {
            showInitialLoadingState()
        }
        loadDashboardData(forceRefresh = false)
    }

    override fun onDestroyView() {
        loadJob?.cancel()
        lastBoundStats = null
        lastBoundFeed = null
        lastBoundNoFriends = null
        super.onDestroyView()
    }

    private fun showInitialLoadingState() {
        tvStreakDays.text = "--"
        tvBestStreak.text = "Best: --"
        tvStreakGrowthText.text = "Syncing GitHub stats..."
        tvStatCommits.text = "--"
        tvStatPrs.text = "--"
        tvStatStars.text = "--"
        showFeedMessage("Syncing friend activity...")
    }

    private fun bindCachedDashboard(): Boolean {
        val handle = GitTrackRepository.getCachedHandle(requireContext())
        val trackedUsernames = GitTrackRepository.getCachedTrackedDevelopers(requireContext()).map { it.first }
        val cachedStats = if (handle.isNotBlank()) GitTrackRepository.getCachedUserStats(handle) else null
        val cachedFeed = GitTrackRepository.getCachedFriendsFeed(trackedUsernames)

        if (trackedUsernames.isNotEmpty()) {
            bindAvatarCluster(trackedUsernames)
        }
        if (cachedFeed.isNotEmpty()) {
            latestFeedEvents = cachedFeed
            hasNoTrackedFriends = false
            bindFriendsFeed(cachedFeed, false)
        }
        if (cachedStats != null) {
            hasLoadedOnce = true
            bindUserStats(cachedStats)
            return true
        }
        return false
    }

    private fun loadDashboardData(forceRefresh: Boolean) {
        loadJob?.cancel()
        val appContext = requireContext().applicationContext

        loadJob = viewLifecycleOwner.lifecycleScope.launch {
            if (forceRefresh || !hasLoadedOnce) {
                swipeRefreshHome.isRefreshing = true
            }
            try {
                val handle = GitTrackRepository.getConnectedGithubHandle(appContext)
                val trackedPairs = GitTrackRepository.getTrackedDevelopersFromFirestore()
                val trackedUsernames = trackedPairs.map { it.first }

                val myStatsDeferred = async {
                    if (handle.isNotBlank()) GitTrackRepository.fetchUserStats(handle, forceRefresh) else null
                }
                val feedDeferred = async {
                    GitTrackRepository.fetchFriendsFeed(trackedUsernames, forceRefresh)
                }

                if (isAdded) {
                    bindAvatarCluster(trackedUsernames)
                }

                val stats = myStatsDeferred.await()
                if (isAdded) {
                    when {
                        stats != null -> {
                            hasLoadedOnce = true
                            bindUserStats(stats)
                        }
                        handle.isBlank() -> {
                            lastBoundStats = null
                            tvStreakDays.text = "--"
                            tvBestStreak.text = "Best: --"
                            tvStreakGrowthText.text = "Link GitHub in Profile"
                            tvStatCommits.text = "--"
                            tvStatPrs.text = "--"
                            tvStatStars.text = "--"
                        }
                        else -> {
                            if (!hasLoadedOnce) {
                                tvStreakGrowthText.text = "Offline or rate-limited • pull to retry"
                            } else if (forceRefresh) {
                                GitTrackSnackbar.show(
                                    activity = requireActivity(),
                                    message = "Could not refresh — check internet or PAT",
                                    type = GitTrackSnackbar.Type.ERROR,
                                    actionLabel = "Retry"
                                ) { loadDashboardData(forceRefresh = true) }
                            }
                        }
                    }
                }

                val feedEvents = feedDeferred.await()
                if (isAdded) {
                    latestFeedEvents = feedEvents
                    hasNoTrackedFriends = trackedUsernames.isEmpty()
                    bindFriendsFeed(feedEvents, hasNoTrackedFriends)
                }
            } finally {
                if (isAdded) {
                    swipeRefreshHome.isRefreshing = false
                }
            }
        }
    }

    private fun bindUserStats(stats: GitHubUserStats) {
        if (stats == lastBoundStats) return
        lastBoundStats = stats

        ivHeaderAvatar.load(stats.avatarUrl) {
            crossfade(true)
            placeholder(R.drawable.avatar_1)
            error(R.drawable.avatar_1)
        }

        tvStreakDays.animateCountTo(stats.currentStreak, durationMs = 340L) { it.toString() }
        tvBestStreak.text = "Best: ${stats.bestStreak}d"

        val sign = if (stats.growthPercent >= 0) "+" else ""
        tvStreakGrowthText.text = "$sign${stats.growthPercent}% vs last month"

        tvStatCommits.animateCountTo(stats.commitsYear, durationMs = 360L)
        tvStatPrs.animateCountTo(stats.prsMerged, durationMs = 320L)
        tvStatStars.animateCountTo(stats.starsEarned, durationMs = 320L)

        if (stats.contributions.size >= 7) {
            renderWeekStrip(stats.contributions.takeLast(7))
        }
    }

    private fun renderWeekStrip(lastSevenDays: List<ContributionDay>) {
        layoutWeekStrip.removeAllViews()
        val monoFont = ResourcesCompat.getFont(requireContext(), R.font.jetbrains_mono)
        val groteskFont = ResourcesCompat.getFont(requireContext(), R.font.space_grotesk)
        val boxSize = dpToPx(28)
        val iconSize = dpToPx(16)
        val marginTop = dpToPx(6)
        val cornerRadius = dpToPx(8).toFloat()

        lastSevenDays.forEachIndexed { index, day ->
            val isToday = index == lastSevenDays.lastIndex
            val col = LinearLayout(requireContext()).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                gravity = Gravity.CENTER
                orientation = LinearLayout.VERTICAL
            }

            val dayLabel = TextView(requireContext()).apply {
                text = GitTrackRepository.getDayInitial(day.date)
                textSize = 11f
                typeface = monoFont
                setTextColor(Color.parseColor(if (isToday) "#39FF88" else "#6B7280"))
            }
            col.addView(dayLabel)

            if (isToday && day.count == 0) {
                val dashedBox = FrameLayout(requireContext()).apply {
                    layoutParams = LinearLayout.LayoutParams(boxSize, boxSize).apply { topMargin = marginTop }
                    setBackgroundResource(R.drawable.bg_dashed_sunday)
                }
                val qMark = TextView(requireContext()).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                    gravity = Gravity.CENTER
                    includeFontPadding = false
                    typeface = groteskFont
                    text = "?"
                    textSize = 14f
                    setTextColor(Color.parseColor("#39FF88"))
                }
                dashedBox.addView(qMark)
                col.addView(dashedBox)
            } else {
                val card = MaterialCardView(requireContext()).apply {
                    layoutParams = LinearLayout.LayoutParams(boxSize, boxSize).apply { topMargin = marginTop }
                    radius = cornerRadius
                    strokeWidth = if (day.count > 0) 0 else dpToPx(1)
                    strokeColor = Color.parseColor("#1AFFFFFF")
                    setCardBackgroundColor(
                        Color.parseColor(if (day.count > 0) "#39FF88" else "#161B22")
                    )
                }
                if (day.count > 0) {
                    val check = ImageView(requireContext()).apply {
                        layoutParams = FrameLayout.LayoutParams(iconSize, iconSize, Gravity.CENTER)
                        setImageResource(R.drawable.ic_check)
                    }
                    card.addView(check)
                }
                col.addView(card)
            }

            layoutWeekStrip.addView(col)
        }
    }

    private fun bindAvatarCluster(usernames: List<String>) {
        val fallbacks = listOf(R.drawable.avatar_4, R.drawable.avatar_3, R.drawable.avatar_2)
        clusterAvatars.forEachIndexed { idx, imageView ->
            val username = usernames.getOrNull(idx)
            if (username != null) {
                imageView.load("https://github.com/$username.png") {
                    crossfade(true)
                    placeholder(fallbacks[idx])
                    error(fallbacks[idx])
                }
            } else {
                imageView.setImageResource(fallbacks[idx])
            }
        }
    }

    private fun showFeedMessage(message: String) {
        layoutFriendsFeedContainer.removeAllViews()
        val monoFont = ResourcesCompat.getFont(requireContext(), R.font.jetbrains_mono)
        val tv = TextView(requireContext()).apply {
            text = message
            setTextColor(Color.parseColor("#9CA3AF"))
            textSize = 12f
            typeface = monoFont
        }
        layoutFriendsFeedContainer.addView(tv)
    }

    private fun bindFriendsFeed(events: List<FriendFeedEvent>, noFriendsTracked: Boolean) {
        if (events == lastBoundFeed && noFriendsTracked == lastBoundNoFriends) return
        lastBoundFeed = events
        lastBoundNoFriends = noFriendsTracked

        layoutFriendsFeedContainer.removeAllViews()
        val monoFont = ResourcesCompat.getFont(requireContext(), R.font.jetbrains_mono)

        if (events.isEmpty()) {
            showFeedMessage(
                if (noFriendsTracked) {
                    "No friends tracked yet. Tap 'See all' or the green button to add GitHub handles."
                } else {
                    "No recent public push or PR activity from tracked friends."
                }
            )
            return
        }

        val displayEvents = events.take(4)
        displayEvents.forEachIndexed { index, event ->
            val row = LinearLayout(requireContext()).apply {
                applySpringPress(0.98f)
                isClickable = true
                isFocusable = true
                val outValue = android.util.TypedValue()
                requireContext().theme.resolveAttribute(
                    android.R.attr.selectableItemBackground,
                    outValue,
                    true
                )
                setBackgroundResource(outValue.resourceId)
                setOnClickListener {
                    GitHubUrlOpener.openUrl(requireContext(), event.targetUrl)
                }

                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                gravity = Gravity.CENTER_VERTICAL
                orientation = LinearLayout.HORIZONTAL
            }

            val avatarCard = MaterialCardView(requireContext()).apply {
                layoutParams = LinearLayout.LayoutParams(dpToPx(44), dpToPx(44))
                radius = dpToPx(12).toFloat()
                strokeWidth = 0
            }
            val avatarImg = ImageView(requireContext()).apply {
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
                scaleType = ImageView.ScaleType.CENTER_CROP
                load(event.avatarUrl) {
                    crossfade(true)
                    placeholder(R.drawable.avatar_2)
                    error(R.drawable.avatar_2)
                }
            }
            avatarCard.addView(avatarImg)
            row.addView(avatarCard)

            val textCol = LinearLayout(requireContext()).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dpToPx(14)
                    marginEnd = dpToPx(8)
                }
                orientation = LinearLayout.VERTICAL
            }

            val tvAction = TextView(requireContext()).apply {
                text = event.actionText
                setTextColor(Color.parseColor("#E5E7EB"))
                textSize = 14f
            }
            val tvRepo = TextView(requireContext()).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dpToPx(2) }
                text = event.repoName
                setTextColor(Color.parseColor(event.repoColorHex))
                textSize = 12f
                typeface = monoFont
            }
            textCol.addView(tvAction)
            textCol.addView(tvRepo)
            row.addView(textCol)

            val tvTime = TextView(requireContext()).apply {
                text = event.timeAgo
                setTextColor(Color.parseColor("#9CA3AF"))
                textSize = 11f
                typeface = monoFont
            }
            row.addView(tvTime)

            layoutFriendsFeedContainer.addView(row)

            if (index < displayEvents.lastIndex) {
                val divider = View(requireContext()).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        dpToPx(1)
                    ).apply {
                        topMargin = dpToPx(16)
                        bottomMargin = dpToPx(16)
                    }
                    setBackgroundColor(Color.parseColor("#0FFFFFFF"))
                }
                layoutFriendsFeedContainer.addView(divider)
            }
        }
    }

    private fun navigateSafely(@IdRes actionId: Int) {
        val navController = findNavController()
        if (navController.currentDestination?.id == R.id.homeFragment) {
            navController.navigate(actionId)
        }
    }

    private fun dpToPx(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()
}