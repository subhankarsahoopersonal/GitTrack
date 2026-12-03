package com.subha.gittrack

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.google.android.material.card.MaterialCardView
import com.subha.gittrack.UiMotion.applySpringPress
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import java.util.Locale

class ManageFragment : Fragment() {

    private lateinit var etGithubUsername: EditText
    private lateinit var btnAddDeveloper: View
    private lateinit var tvTrackedSubtitle: TextView
    private lateinit var tvTrackedCountBadge: TextView
    private lateinit var rvTrackedDevelopers: RecyclerView
    private lateinit var layoutEmptyState: View
    private lateinit var adapter: TrackedDeveloperAdapter

    private val trackedDevelopers = mutableListOf<TrackedDeveloper>()
    private val pendingRemovalKeys = mutableSetOf<String>()
    private var loadJob: Job? = null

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

        btnAddDeveloper.applySpringPress(0.94f)

        adapter = TrackedDeveloperAdapter(
            items = trackedDevelopers,
            onToggleMute = { dev, position ->
                dev.isMuted = !dev.isMuted
                adapter.notifyItemChanged(position)
                updateHeaderCounts()
                viewLifecycleOwner.lifecycleScope.launch {
                    GitTrackRepository.updateDeveloperMuteInFirestore(dev.username, dev.isMuted)
                }
                val status = if (dev.isMuted) {
                    "Muted alerts for @${dev.username}"
                } else {
                    "Alerts enabled for @${dev.username}"
                }
                GitTrackSnackbar.show(
                    activity = requireActivity(),
                    message = status,
                    type = if (dev.isMuted) GitTrackSnackbar.Type.INFO else GitTrackSnackbar.Type.SUCCESS
                )
            },
            onRemove = { dev, _ ->
                handleOptimisticRemove(dev)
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

        if (!bindCachedDevelopers()) {
            tvTrackedSubtitle.text = "Syncing tracked network..."
        }
        loadTrackedDevelopers()
    }

    override fun onDestroyView() {
        loadJob?.cancel()
        super.onDestroyView()
    }

    private fun handleOptimisticRemove(dev: TrackedDeveloper) {
        val removedIndex = trackedDevelopers.indexOfFirst {
            it.username.equals(dev.username, ignoreCase = true)
        }
        if (removedIndex == -1) return

        val removedDev = trackedDevelopers.removeAt(removedIndex)
        val key = removedDev.username.lowercase(Locale.US)
        pendingRemovalKeys.add(key)

        adapter.notifyItemRemoved(removedIndex)
        updateHeaderCounts()

        // Capture Activity scope so Firestore deletion still commits if user switches tabs
        val hostActivity = requireActivity()
        hostActivity.window.decorView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)

        GitTrackSnackbar.show(
            activity = hostActivity,
            message = "Removed @${removedDev.username}",
            type = GitTrackSnackbar.Type.INFO,
            actionLabel = "Undo",
            onDismissedWithoutAction = {
                if (pendingRemovalKeys.remove(key)) {
                    hostActivity.lifecycleScope.launch {
                        GitTrackRepository.removeTrackedDeveloperFromFirestore(removedDev.username)
                    }
                }
            },
            onAction = {
                pendingRemovalKeys.remove(key)
                if (isAdded && view != null) {
                    val alreadyPresent = trackedDevelopers.any {
                        it.username.equals(removedDev.username, ignoreCase = true)
                    }
                    if (!alreadyPresent) {
                        val insertAt = removedIndex.coerceIn(0, trackedDevelopers.size)
                        trackedDevelopers.add(insertAt, removedDev)
                        adapter.notifyItemInserted(insertAt)
                        updateHeaderCounts()
                    }
                }
            }
        )
    }

    private fun bindCachedDevelopers(): Boolean {
        val cachedList = GitTrackRepository.getCachedTrackedDevelopers(requireContext())
            .filterNot { pendingRemovalKeys.contains(it.first.lowercase(Locale.US)) }

        if (cachedList.isEmpty()) return false

        val hydrated = cachedList.map { (username, isMuted) ->
            val stats = GitTrackRepository.getCachedUserStats(username)
            TrackedDeveloper(
                username = stats?.username ?: username,
                streakDays = stats?.currentStreak ?: 0,
                latestRepo = stats?.latestRepo ?: "GitHub profile",
                avatarUrl = stats?.avatarUrl ?: "https://github.com/$username.png",
                isMuted = isMuted
            )
        }

        trackedDevelopers.clear()
        trackedDevelopers.addAll(hydrated)
        adapter.notifyDataSetChanged()
        updateHeaderCounts()
        return true
    }

    private fun loadTrackedDevelopers() {
        loadJob?.cancel()
        loadJob = viewLifecycleOwner.lifecycleScope.launch {
            val savedList = GitTrackRepository.getTrackedDevelopersFromFirestore()
                .filterNot { pendingRemovalKeys.contains(it.first.lowercase(Locale.US)) }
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
            val finalFiltered = hydrated.filterNot {
                pendingRemovalKeys.contains(it.username.lowercase(Locale.US))
            }
            trackedDevelopers.clear()
            trackedDevelopers.addAll(finalFiltered)
            adapter.notifyDataSetChanged()
            updateHeaderCounts()
        }
    }

    private fun addDeveloperFromInput() {
        val rawInput = etGithubUsername.text.toString().trim().removePrefix("@")

        if (rawInput.isEmpty()) {
            GitTrackSnackbar.show(
                activity = requireActivity(),
                message = "Enter a GitHub username",
                type = GitTrackSnackbar.Type.INFO
            )
            return
        }

        val validGithubHandle = Regex("^[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,37}[a-zA-Z0-9])?$")
        if (!validGithubHandle.matches(rawInput)) {
            GitTrackSnackbar.show(
                activity = requireActivity(),
                message = "Invalid GitHub username format",
                type = GitTrackSnackbar.Type.ERROR
            )
            return
        }

        if (trackedDevelopers.any { it.username.equals(rawInput, ignoreCase = true) }) {
            GitTrackSnackbar.show(
                activity = requireActivity(),
                message = "@$rawInput is already tracked",
                type = GitTrackSnackbar.Type.INFO
            )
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
                GitTrackSnackbar.show(
                    activity = requireActivity(),
                    message = "GitHub user @$rawInput not found",
                    type = GitTrackSnackbar.Type.ERROR
                )
                return@launch
            }

            // Cancel any pending deletion if user immediately re-adds the same handle
            pendingRemovalKeys.remove(stats.username.lowercase(Locale.US))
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

            GitTrackSnackbar.show(
                activity = requireActivity(),
                message = "Now tracking @${stats.username}",
                type = GitTrackSnackbar.Type.SUCCESS
            )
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

            init {
                cardDevRoot.applySpringPress(0.98f)
                btnToggleMute.applySpringPress(0.90f)
                btnRemoveDev.applySpringPress(0.90f)
            }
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