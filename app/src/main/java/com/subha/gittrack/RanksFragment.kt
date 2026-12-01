package com.subha.gittrack

import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import coil.load
import com.google.android.material.card.MaterialCardView
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch

data class RankedDeveloper(
    val username: String,
    val avatarUrl: String,
    val streakDays: Int,
    val weeklyCommits: Int,
    val monthlyCommits: Int,
    val allTimeCommits: Int,
    val isCurrentUser: Boolean = false
)

class RanksFragment : Fragment() {

    private enum class Timeframe { WEEKLY, MONTHLY, ALL_TIME }

    private var activeTimeframe = Timeframe.WEEKLY
    private var developers: List<RankedDeveloper> = emptyList()
    private var loadJob: Job? = null

    private lateinit var swipeRefreshRanks: SwipeRefreshLayout
    private lateinit var tvRanksSubtitle: TextView
    private lateinit var tvYourRankBadge: TextView

    private lateinit var tabWeekly: MaterialCardView
    private lateinit var tvTabWeekly: TextView
    private lateinit var tabMonthly: MaterialCardView
    private lateinit var tvTabMonthly: TextView
    private lateinit var tabAllTime: MaterialCardView
    private lateinit var tvTabAllTime: TextView

    private lateinit var ivPodium1Avatar: ImageView
    private lateinit var tvPodium1Name: TextView
    private lateinit var tvPodium1Score: TextView
    private lateinit var ivPodium2Avatar: ImageView
    private lateinit var tvPodium2Name: TextView
    private lateinit var tvPodium2Score: TextView
    private lateinit var ivPodium3Avatar: ImageView
    private lateinit var tvPodium3Name: TextView
    private lateinit var tvPodium3Score: TextView

    private lateinit var adapter: LeaderboardAdapter

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        return inflater.inflate(R.layout.fragment_ranks, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        swipeRefreshRanks = view.findViewById(R.id.swipeRefreshRanks)
        tvRanksSubtitle = view.findViewById(R.id.tvRanksSubtitle)
        tvYourRankBadge = view.findViewById(R.id.tvYourRankBadge)

        tabWeekly = view.findViewById(R.id.tabWeekly)
        tvTabWeekly = view.findViewById(R.id.tvTabWeekly)
        tabMonthly = view.findViewById(R.id.tabMonthly)
        tvTabMonthly = view.findViewById(R.id.tvTabMonthly)
        tabAllTime = view.findViewById(R.id.tabAllTime)
        tvTabAllTime = view.findViewById(R.id.tvTabAllTime)

        ivPodium1Avatar = view.findViewById(R.id.ivPodium1Avatar)
        tvPodium1Name = view.findViewById(R.id.tvPodium1Name)
        tvPodium1Score = view.findViewById(R.id.tvPodium1Score)
        ivPodium2Avatar = view.findViewById(R.id.ivPodium2Avatar)
        tvPodium2Name = view.findViewById(R.id.tvPodium2Name)
        tvPodium2Score = view.findViewById(R.id.tvPodium2Score)
        ivPodium3Avatar = view.findViewById(R.id.ivPodium3Avatar)
        tvPodium3Name = view.findViewById(R.id.tvPodium3Name)
        tvPodium3Score = view.findViewById(R.id.tvPodium3Score)

        val rvLeaderboard = view.findViewById<RecyclerView>(R.id.rvLeaderboard)
        adapter = LeaderboardAdapter()
        rvLeaderboard.layoutManager = LinearLayoutManager(requireContext())
        rvLeaderboard.adapter = adapter

        swipeRefreshRanks.setColorSchemeColors(Color.parseColor("#39FF88"))
        swipeRefreshRanks.setProgressBackgroundColorSchemeColor(Color.parseColor("#161B22"))
        swipeRefreshRanks.setOnRefreshListener {
            loadLiveLeaderboard(forceRefresh = true)
        }

        tabWeekly.setOnClickListener { selectTimeframe(Timeframe.WEEKLY) }
        tabMonthly.setOnClickListener { selectTimeframe(Timeframe.MONTHLY) }
        tabAllTime.setOnClickListener { selectTimeframe(Timeframe.ALL_TIME) }

        if (!bindCachedLeaderboard()) {
            showInitialLoadingState()
        }
        loadLiveLeaderboard(forceRefresh = false)
    }

    private fun showInitialLoadingState() {
        tvRanksSubtitle.text = "Syncing live leaderboard..."
        tvYourRankBadge.text = "SYNCING"
        bindPodiumSlot(null, ivPodium1Avatar, tvPodium1Name, tvPodium1Score, activeTimeframe)
        bindPodiumSlot(null, ivPodium2Avatar, tvPodium2Name, tvPodium2Score, activeTimeframe)
        bindPodiumSlot(null, ivPodium3Avatar, tvPodium3Name, tvPodium3Score, activeTimeframe)
    }

    private fun bindCachedLeaderboard(): Boolean {
        val ownHandle = GitTrackRepository.getCachedHandle(requireContext())
        val trackedHandles = GitTrackRepository.getCachedTrackedDevelopers(requireContext()).map { it.first }
        val allHandles = buildList {
            if (ownHandle.isNotBlank()) add(ownHandle)
            trackedHandles.forEach { friend ->
                if (none { it.equals(friend, ignoreCase = true) }) add(friend)
            }
        }
        val cached = allHandles.mapNotNull { handle ->
            val stats = GitTrackRepository.getCachedUserStats(handle) ?: return@mapNotNull null
            val isMe = ownHandle.isNotBlank() && stats.username.equals(ownHandle, ignoreCase = true)
            RankedDeveloper(
                username = stats.username,
                avatarUrl = stats.avatarUrl,
                streakDays = stats.currentStreak,
                weeklyCommits = stats.commitsWeek,
                monthlyCommits = stats.commitsMonth,
                allTimeCommits = stats.commitsYear,
                isCurrentUser = isMe
            )
        }
        if (cached.isNotEmpty()) {
            developers = cached
            selectTimeframe(activeTimeframe)
            return true
        }
        return false
    }

    private fun loadLiveLeaderboard(forceRefresh: Boolean) {
        loadJob?.cancel()
        val appContext = requireContext().applicationContext

        loadJob = viewLifecycleOwner.lifecycleScope.launch {
            if (forceRefresh || developers.isEmpty()) {
                swipeRefreshRanks.isRefreshing = true
            }
            try {
                val ownHandle = GitTrackRepository.getConnectedGithubHandle(appContext)
                val trackedHandles = GitTrackRepository.getTrackedDevelopersFromFirestore().map { it.first }

                val allHandles = buildList {
                    if (ownHandle.isNotBlank()) add(ownHandle)
                    trackedHandles.forEach { friend ->
                        if (none { it.equals(friend, ignoreCase = true) }) add(friend)
                    }
                }

                if (allHandles.isEmpty()) {
                    if (!isAdded) return@launch
                    developers = emptyList()
                    adapter.submitData(emptyList(), activeTimeframe)
                    tvRanksSubtitle.text = "Link GitHub in Profile & add friends in Manage"
                    tvYourRankBadge.text = "NO DATA"
                    return@launch
                }

                val loaded = allHandles.map { handle ->
                    async {
                        val stats = GitTrackRepository.fetchUserStats(handle, forceRefresh) ?: return@async null
                        val isMe = ownHandle.isNotBlank() && stats.username.equals(ownHandle, ignoreCase = true)
                        RankedDeveloper(
                            username = stats.username,
                            avatarUrl = stats.avatarUrl,
                            streakDays = stats.currentStreak,
                            weeklyCommits = stats.commitsWeek,
                            monthlyCommits = stats.commitsMonth,
                            allTimeCommits = stats.commitsYear,
                            isCurrentUser = isMe
                        )
                    }
                }.awaitAll().filterNotNull()

                if (!isAdded) return@launch

                if (loaded.isEmpty()) {
                    if (developers.isEmpty()) {
                        tvRanksSubtitle.text = "Offline or rate-limited • pull to retry"
                        tvYourRankBadge.text = "OFFLINE"
                    } else if (forceRefresh) {
                        Toast.makeText(
                            requireContext(),
                            "Could not refresh leaderboard — pull to retry",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    return@launch
                }

                developers = loaded
                selectTimeframe(activeTimeframe)
            } finally {
                if (isAdded) {
                    swipeRefreshRanks.isRefreshing = false
                }
            }
        }
    }

    private fun selectTimeframe(timeframe: Timeframe) {
        activeTimeframe = timeframe

        styleTab(tabWeekly, tvTabWeekly, timeframe == Timeframe.WEEKLY)
        styleTab(tabMonthly, tvTabMonthly, timeframe == Timeframe.MONTHLY)
        styleTab(tabAllTime, tvTabAllTime, timeframe == Timeframe.ALL_TIME)

        if (developers.isEmpty()) return

        tvRanksSubtitle.text = when (timeframe) {
            Timeframe.WEEKLY -> "Friends circle • weekly commits"
            Timeframe.MONTHLY -> "Friends circle • 30-day commits"
            Timeframe.ALL_TIME -> "Friends circle • yearly commits"
        }

        val sorted = developers.sortedByDescending { scoreFor(it, timeframe) }

        val userRank = sorted.indexOfFirst { it.isCurrentUser } + 1
        tvYourRankBadge.text = if (userRank > 0) "RANK #$userRank" else "UNRANKED"

        bindPodiumSlot(sorted.getOrNull(0), ivPodium1Avatar, tvPodium1Name, tvPodium1Score, timeframe)
        bindPodiumSlot(sorted.getOrNull(1), ivPodium2Avatar, tvPodium2Name, tvPodium2Score, timeframe)
        bindPodiumSlot(sorted.getOrNull(2), ivPodium3Avatar, tvPodium3Name, tvPodium3Score, timeframe)

        adapter.submitData(sorted, timeframe)
    }

    private fun bindPodiumSlot(
        dev: RankedDeveloper?,
        avatar: ImageView,
        name: TextView,
        score: TextView,
        timeframe: Timeframe
    ) {
        if (dev == null) {
            avatar.setImageResource(R.drawable.avatar_1)
            name.text = "—"
            score.text = "--"
            avatar.setOnClickListener(null)
            name.setOnClickListener(null)
            return
        }
        avatar.load(dev.avatarUrl) {
            crossfade(true)
            placeholder(R.drawable.avatar_1)
            error(R.drawable.avatar_1)
        }
        name.text = if (dev.isCurrentUser) "You" else dev.username
        score.text = "${scoreFor(dev, timeframe)}"

        val openProfile = View.OnClickListener {
            GitHubUrlOpener.openProfile(requireContext(), dev.username)
        }
        avatar.setOnClickListener(openProfile)
        name.setOnClickListener(openProfile)
        name.text = if (dev.isCurrentUser) "You" else dev.username
        score.text = "${scoreFor(dev, timeframe)}"
    }

    private fun scoreFor(dev: RankedDeveloper, timeframe: Timeframe): Int {
        return when (timeframe) {
            Timeframe.WEEKLY -> dev.weeklyCommits
            Timeframe.MONTHLY -> dev.monthlyCommits
            Timeframe.ALL_TIME -> dev.allTimeCommits
        }
    }

    private fun styleTab(card: MaterialCardView, label: TextView, isActive: Boolean) {
        if (isActive) {
            card.setCardBackgroundColor(Color.parseColor("#39FF88"))
            label.setTextColor(Color.parseColor("#0B0D12"))
        } else {
            card.setCardBackgroundColor(Color.TRANSPARENT)
            label.setTextColor(Color.parseColor("#9CA3AF"))
        }
    }

    private inner class LeaderboardAdapter :
        RecyclerView.Adapter<LeaderboardAdapter.RankViewHolder>() {

        private var items: List<RankedDeveloper> = emptyList()
        private var timeframe: Timeframe = Timeframe.WEEKLY

        fun submitData(newItems: List<RankedDeveloper>, newTimeframe: Timeframe) {
            items = newItems
            timeframe = newTimeframe
            notifyDataSetChanged()
        }

        inner class RankViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val cardRankRow: MaterialCardView = view.findViewById(R.id.cardRankRow)
            val tvRankPosition: TextView = view.findViewById(R.id.tvRankPosition)
            val ivRankAvatar: ImageView = view.findViewById(R.id.ivRankAvatar)
            val tvRankUsername: TextView = view.findViewById(R.id.tvRankUsername)
            val tvYouBadge: TextView = view.findViewById(R.id.tvYouBadge)
            val tvRankStreak: TextView = view.findViewById(R.id.tvRankStreak)
            val tvRankCommits: TextView = view.findViewById(R.id.tvRankCommits)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RankViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_rank_row, parent, false)
            return RankViewHolder(view)
        }

        override fun onBindViewHolder(holder: RankViewHolder, position: Int) {
            val dev = items[position]
            val rank = position + 1

            holder.cardRankRow.setOnClickListener {
                GitHubUrlOpener.openProfile(holder.itemView.context, dev.username)
            }

            holder.tvRankPosition.text = "#$rank"
            holder.tvRankPosition.setTextColor(
                when (rank) {
                    1 -> Color.parseColor("#FBBF24")
                    2 -> Color.parseColor("#CBD5E1")
                    3 -> Color.parseColor("#FDBA74")
                    else -> Color.parseColor("#6B7280")
                }
            )

            holder.ivRankAvatar.load(dev.avatarUrl) {
                crossfade(true)
                placeholder(R.drawable.avatar_1)
                error(R.drawable.avatar_1)
            }
            holder.tvRankUsername.text = dev.username
            holder.tvRankStreak.text = "${dev.streakDays}d streak"
            holder.tvRankCommits.text = "${scoreFor(dev, timeframe)}"

            if (dev.isCurrentUser) {
                holder.tvYouBadge.visibility = View.VISIBLE
                holder.cardRankRow.setCardBackgroundColor(Color.parseColor("#141F1B"))
                holder.cardRankRow.strokeColor = Color.parseColor("#3339FF88")
                holder.tvRankCommits.setTextColor(Color.parseColor("#39FF88"))
            } else {
                holder.tvYouBadge.visibility = View.GONE
                holder.cardRankRow.setCardBackgroundColor(Color.parseColor("#12161D"))
                holder.cardRankRow.strokeColor = Color.parseColor("#14FFFFFF")
                holder.tvRankCommits.setTextColor(Color.parseColor("#FFFFFF"))
            }
        }

        override fun getItemCount(): Int = items.size
    }
}