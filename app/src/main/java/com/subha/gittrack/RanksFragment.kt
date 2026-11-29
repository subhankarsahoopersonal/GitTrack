package com.subha.gittrack

import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView

data class RankedDeveloper(
    val username: String,
    @DrawableRes val avatarRes: Int,
    val streakDays: Int,
    val weeklyCommits: Int,
    val monthlyCommits: Int,
    val allTimeCommits: Int,
    val isCurrentUser: Boolean = false
)

class RanksFragment : Fragment() {

    private enum class Timeframe { WEEKLY, MONTHLY, ALL_TIME }

    private var activeTimeframe = Timeframe.WEEKLY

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

    private val developers = listOf(
        RankedDeveloper("You", R.drawable.avatar_1, 47, 54, 198, 1284, isCurrentUser = true),
        RankedDeveloper("alex_rust", R.drawable.avatar_4, 31, 68, 184, 1140),
        RankedDeveloper("marcus_dev", R.drawable.avatar_2, 24, 41, 162, 982),
        RankedDeveloper("sarah.codes", R.drawable.avatar_3, 19, 36, 145, 876),
        RankedDeveloper("dev_kiran", R.drawable.avatar_1, 8, 22, 94, 540)
    )

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        return inflater.inflate(R.layout.fragment_ranks, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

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

        tabWeekly.setOnClickListener { selectTimeframe(Timeframe.WEEKLY) }
        tabMonthly.setOnClickListener { selectTimeframe(Timeframe.MONTHLY) }
        tabAllTime.setOnClickListener { selectTimeframe(Timeframe.ALL_TIME) }

        selectTimeframe(Timeframe.WEEKLY)
    }

    private fun selectTimeframe(timeframe: Timeframe) {
        activeTimeframe = timeframe

        styleTab(tabWeekly, tvTabWeekly, timeframe == Timeframe.WEEKLY)
        styleTab(tabMonthly, tvTabMonthly, timeframe == Timeframe.MONTHLY)
        styleTab(tabAllTime, tvTabAllTime, timeframe == Timeframe.ALL_TIME)

        tvRanksSubtitle.text = when (timeframe) {
            Timeframe.WEEKLY -> "Friends circle • weekly commits"
            Timeframe.MONTHLY -> "Friends circle • 30-day commits"
            Timeframe.ALL_TIME -> "Friends circle • yearly commits"
        }

        val sorted = developers.sortedByDescending { scoreFor(it, timeframe) }

        val userRank = sorted.indexOfFirst { it.isCurrentUser } + 1
        tvYourRankBadge.text = if (userRank > 0) "RANK #$userRank" else "UNRANKED"

        if (sorted.size >= 3) {
            ivPodium1Avatar.setImageResource(sorted[0].avatarRes)
            tvPodium1Name.text = sorted[0].username
            tvPodium1Score.text = "${scoreFor(sorted[0], timeframe)}"

            ivPodium2Avatar.setImageResource(sorted[1].avatarRes)
            tvPodium2Name.text = sorted[1].username
            tvPodium2Score.text = "${scoreFor(sorted[1], timeframe)}"

            ivPodium3Avatar.setImageResource(sorted[2].avatarRes)
            tvPodium3Name.text = sorted[2].username
            tvPodium3Score.text = "${scoreFor(sorted[2], timeframe)}"
        }

        adapter.submitData(sorted, timeframe)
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

            holder.tvRankPosition.text = "#$rank"
            holder.tvRankPosition.setTextColor(
                when (rank) {
                    1 -> Color.parseColor("#FBBF24")
                    2 -> Color.parseColor("#CBD5E1")
                    3 -> Color.parseColor("#FDBA74")
                    else -> Color.parseColor("#6B7280")
                }
            )

            holder.ivRankAvatar.setImageResource(dev.avatarRes)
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