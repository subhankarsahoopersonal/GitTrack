package com.subha.gittrack

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.google.android.material.card.MaterialCardView
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch

class ManageFragment : Fragment() {

    private lateinit var etGithubUsername: EditText
    private lateinit var btnAddDeveloper: View
    private lateinit var tvTrackedSubtitle: TextView
    private lateinit var tvTrackedCountBadge: TextView
    private lateinit var rvTrackedDevelopers: RecyclerView
    private lateinit var layoutEmptyState: View
    private lateinit var adapter: TrackedDeveloperAdapter

    private val trackedDevelopers = mutableListOf<TrackedDeveloper>()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        return inflater.inflate(R.layout.fragment_manage, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        etGithubUsername = view.findViewById(R.id.etGithubUsername)
        btnAddDeveloper = view.findViewById(R.id.btnAddDeveloper)
        tvTrackedSubtitle = view.findViewById(R.id.tvTrackedSubtitle)
        tvTrackedCountBadge = view.findViewById(R.id.tvTrackedCountBadge)
        rvTrackedDevelopers = view.findViewById(R.id.rvTrackedDevelopers)
        layoutEmptyState = view.findViewById(R.id.layoutEmptyState)

        adapter = TrackedDeveloperAdapter(
            items = trackedDevelopers,
            onToggleMute = { dev, position ->
                dev.isMuted = !dev.isMuted
                adapter.notifyItemChanged(position)
                updateHeaderCounts()
                viewLifecycleOwner.lifecycleScope.launch {
                    GitTrackRepository.updateDeveloperMuteInFirestore(dev.username, dev.isMuted)
                }
                val status = if (dev.isMuted) "Muted alerts for @${dev.username}" else "Alerts enabled for @${dev.username}"
                Toast.makeText(requireContext(), status, Toast.LENGTH_SHORT).show()
            },
            onRemove = { dev, position ->
                trackedDevelopers.removeAt(position)
                adapter.notifyItemRemoved(position)
                updateHeaderCounts()
                viewLifecycleOwner.lifecycleScope.launch {
                    GitTrackRepository.removeTrackedDeveloperFromFirestore(dev.username)
                }
                Toast.makeText(requireContext(), "Removed @${dev.username}", Toast.LENGTH_SHORT).show()
            }
        )

        rvTrackedDevelopers.layoutManager = LinearLayoutManager(requireContext())
        rvTrackedDevelopers.adapter = adapter

        btnAddDeveloper.setOnClickListener { addDeveloperFromInput() }

        etGithubUsername.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                addDeveloperFromInput()
                true
            } else {
                false
            }
        }

        loadTrackedDevelopers()
    }

    private fun loadTrackedDevelopers() {
        tvTrackedSubtitle.text = "Syncing tracked network..."

        viewLifecycleOwner.lifecycleScope.launch {
            val savedList = GitTrackRepository.getTrackedDevelopersFromFirestore()
            if (!isAdded) return@launch

            val hydrated = savedList.map { (username, isMuted) ->
                async {
                    val stats = GitTrackRepository.fetchUserStats(username)
                    TrackedDeveloper(
                        username = stats?.username ?: username,
                        streakDays = stats?.currentStreak ?: 0,
                        latestRepo = stats?.latestRepo ?: "GitHub profile",
                        avatarUrl = stats?.avatarUrl ?: "https://github.com/$username.png",
                        isMuted = isMuted
                    )
                }
            }.awaitAll()

            if (!isAdded) return@launch
            trackedDevelopers.clear()
            trackedDevelopers.addAll(hydrated)
            adapter.notifyDataSetChanged()
            updateHeaderCounts()
        }
    }

    private fun addDeveloperFromInput() {
        val rawInput = etGithubUsername.text.toString().trim().removePrefix("@")

        if (rawInput.isEmpty()) {
            Toast.makeText(requireContext(), "Enter a GitHub username", Toast.LENGTH_SHORT).show()
            return
        }

        val validGithubHandle = Regex("^[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,37}[a-zA-Z0-9])?$")
        if (!validGithubHandle.matches(rawInput)) {
            Toast.makeText(requireContext(), "Invalid GitHub username format", Toast.LENGTH_SHORT).show()
            return
        }

        if (trackedDevelopers.any { it.username.equals(rawInput, ignoreCase = true) }) {
            Toast.makeText(requireContext(), "@$rawInput is already tracked", Toast.LENGTH_SHORT).show()
            return
        }

        btnAddDeveloper.isEnabled = false
        tvTrackedSubtitle.text = "Verifying @$rawInput on GitHub..."

        viewLifecycleOwner.lifecycleScope.launch {
            val stats = GitTrackRepository.fetchUserStats(rawInput, forceRefresh = true)
            if (!isAdded) return@launch
            btnAddDeveloper.isEnabled = true

            if (stats == null) {
                updateHeaderCounts()
                Toast.makeText(requireContext(), "GitHub user @$rawInput not found", Toast.LENGTH_SHORT).show()
                return@launch
            }

            GitTrackRepository.addTrackedDeveloperToFirestore(stats.username)

            val newDev = TrackedDeveloper(
                username = stats.username,
                streakDays = stats.currentStreak,
                latestRepo = stats.latestRepo,
                avatarUrl = stats.avatarUrl,
                isMuted = false
            )

            trackedDevelopers.add(0, newDev)
            adapter.notifyItemInserted(0)
            rvTrackedDevelopers.scrollToPosition(0)
            etGithubUsername.text.clear()
            hideKeyboard()
            updateHeaderCounts()
            Toast.makeText(requireContext(), "Now tracking @${stats.username}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateHeaderCounts() {
        val total = trackedDevelopers.size
        val muted = trackedDevelopers.count { it.isMuted }
        val active = total - muted

        tvTrackedSubtitle.text = "$active active • $muted muted"
        tvTrackedCountBadge.text = "$total TRACKED"

        val isEmpty = total == 0
        layoutEmptyState.visibility = if (isEmpty) View.VISIBLE else View.GONE
        rvTrackedDevelopers.visibility = if (isEmpty) View.GONE else View.VISIBLE
    }

    private fun hideKeyboard() {
        val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(etGithubUsername.windowToken, 0)
    }

    private class TrackedDeveloperAdapter(
        private val items: MutableList<TrackedDeveloper>,
        private val onToggleMute: (TrackedDeveloper, Int) -> Unit,
        private val onRemove: (TrackedDeveloper, Int) -> Unit
    ) : RecyclerView.Adapter<TrackedDeveloperAdapter.DevViewHolder>() {

        class DevViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val cardDevRoot: MaterialCardView = view.findViewById(R.id.cardDevRoot)
            val ivDevAvatar: ImageView = view.findViewById(R.id.ivDevAvatar)
            val tvDevUsername: TextView = view.findViewById(R.id.tvDevUsername)
            val tvMutedBadge: TextView = view.findViewById(R.id.tvMutedBadge)
            val tvDevMeta: TextView = view.findViewById(R.id.tvDevMeta)
            val btnToggleMute: MaterialCardView = view.findViewById(R.id.btnToggleMute)
            val ivMuteIcon: ImageView = view.findViewById(R.id.ivMuteIcon)
            val btnRemoveDev: MaterialCardView = view.findViewById(R.id.btnRemoveDev)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): DevViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_tracked_dev, parent, false)
            return DevViewHolder(view)
        }

        override fun onBindViewHolder(holder: DevViewHolder, position: Int) {
            val dev = items[position]

            holder.cardDevRoot.setOnClickListener {
                GitHubUrlOpener.openProfile(holder.itemView.context, dev.username)
            }

            holder.ivDevAvatar.load(dev.avatarUrl) {
                crossfade(true)
                placeholder(R.drawable.avatar_2)
                error(R.drawable.avatar_2)
            }
            holder.tvDevUsername.text = dev.username
            holder.tvDevMeta.text = "${dev.streakDays}d • ${dev.latestRepo}"

            if (dev.isMuted) {
                holder.cardDevRoot.alpha = 0.7f
                holder.tvMutedBadge.visibility = View.VISIBLE
                holder.btnToggleMute.setCardBackgroundColor(Color.parseColor("#161B22"))
                holder.btnToggleMute.strokeColor = Color.parseColor("#1AFFFFFF")
                holder.ivMuteIcon.setImageResource(R.drawable.ic_bell_off)
                holder.ivMuteIcon.imageTintList = ColorStateList.valueOf(Color.parseColor("#6B7280"))
            } else {
                holder.cardDevRoot.alpha = 1.0f
                holder.tvMutedBadge.visibility = View.GONE
                holder.btnToggleMute.setCardBackgroundColor(Color.parseColor("#1A39FF88"))
                holder.btnToggleMute.strokeColor = Color.parseColor("#3339FF88")
                holder.ivMuteIcon.setImageResource(R.drawable.ic_bell)
                holder.ivMuteIcon.imageTintList = ColorStateList.valueOf(Color.parseColor("#39FF88"))
            }

            holder.btnToggleMute.setOnClickListener {
                val adapterPos = holder.bindingAdapterPosition
                if (adapterPos != RecyclerView.NO_POSITION) {
                    onToggleMute(items[adapterPos], adapterPos)
                }
            }

            holder.btnRemoveDev.setOnClickListener {
                val adapterPos = holder.bindingAdapterPosition
                if (adapterPos != RecyclerView.NO_POSITION) {
                    onRemove(items[adapterPos], adapterPos)
                }
            }
        }

        override fun getItemCount(): Int = items.size
    }
}