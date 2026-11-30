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
import androidx.navigation.fragment.findNavController
import coil.load
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.material.switchmaterial.SwitchMaterial
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.launch

class SettingsFragment : Fragment() {

    private companion object {
        const val PREFS_NAME = "gittrack_prefs"
        const val KEY_FRIEND_ALERTS = "fcm_friend_alerts"
        const val KEY_STREAK_GUARD = "fcm_streak_guard"
        const val KEY_WEEKLY_DIGEST = "fcm_weekly_digest"
    }

    private lateinit var ivProfileAvatar: ImageView
    private lateinit var etOwnGithubHandle: EditText
    private lateinit var tvGithubConnectionStatus: TextView
    private lateinit var btnSignOut: View
    private lateinit var tvSignOutLabel: TextView

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        return inflater.inflate(R.layout.fragment_settings, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val prefs = requireContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        ivProfileAvatar = view.findViewById(R.id.ivProfileAvatar)
        etOwnGithubHandle = view.findViewById(R.id.etOwnGithubHandle)
        tvGithubConnectionStatus = view.findViewById(R.id.tvGithubConnectionStatus)
        btnSignOut = view.findViewById(R.id.btnSignOut)
        tvSignOutLabel = view.findViewById(R.id.tvSignOutLabel)

        val currentUser = FirebaseAuth.getInstance().currentUser
        view.findViewById<TextView>(R.id.tvProfileName).text =
            currentUser?.displayName?.takeIf { it.isNotBlank() } ?: "GitTrack Developer"
        view.findViewById<TextView>(R.id.tvProfileEmail).text =
            currentUser?.email ?: "Not signed in"

        currentUser?.photoUrl?.let { uri ->
            ivProfileAvatar.load(uri) {
                crossfade(true)
                placeholder(R.drawable.avatar_1)
                error(R.drawable.avatar_1)
            }
        }

        // Load connected GitHub handle from Firestore / cache
        viewLifecycleOwner.lifecycleScope.launch {
            val savedHandle = GitTrackRepository.getConnectedGithubHandle(requireContext())
            if (!isAdded) return@launch
            etOwnGithubHandle.setText(savedHandle)
            updateGithubStatusText(savedHandle)
            if (savedHandle.isNotBlank()) {
                ivProfileAvatar.load("https://github.com/$savedHandle.png") {
                    crossfade(true)
                    placeholder(R.drawable.avatar_1)
                    error(R.drawable.avatar_1)
                }
            }
        }

        view.findViewById<View>(R.id.btnSaveGithubHandle).setOnClickListener {
            saveGithubHandle()
        }

        etGithubPat = view.findViewById(R.id.etGithubPat)
        tvPatStatus = view.findViewById(R.id.tvPatStatus)
        btnClearGithubPat = view.findViewById(R.id.btnClearGithubPat)

        refreshPatUiState()

        view.findViewById<View>(R.id.btnSaveGithubPat).setOnClickListener {
            saveGithubPat()
        }

        btnClearGithubPat.setOnClickListener {
            GitTrackRepository.clearGithubToken(requireContext())
            etGithubPat.text.clear()
            refreshPatUiState()
            Toast.makeText(requireContext(), "GitHub token removed", Toast.LENGTH_SHORT).show()
        }

        setupFcmToggle(
            view.findViewById(R.id.switchFriendAlerts),
            KEY_FRIEND_ALERTS, "friend_alerts", true, "Friend alerts", prefs
        )
        setupFcmToggle(
            view.findViewById(R.id.switchStreakGuard),
            KEY_STREAK_GUARD, "streak_guard", true, "Daily Streak Guard", prefs
        )
        setupFcmToggle(
            view.findViewById(R.id.switchWeeklyDigest),
            KEY_WEEKLY_DIGEST, "weekly_digest", false, "Weekly digest", prefs
        )

        btnSignOut.setOnClickListener { performSignOut() }
    }

    private fun saveGithubHandle() {
        val cleaned = etOwnGithubHandle.text.toString().trim().removePrefix("@")

        if (cleaned.isEmpty()) {
            viewLifecycleOwner.lifecycleScope.launch {
                GitTrackRepository.saveConnectedGithubHandle(requireContext(), "")
                if (!isAdded) return@launch
                updateGithubStatusText("")
                hideKeyboard()
                Toast.makeText(requireContext(), "GitHub handle disconnected", Toast.LENGTH_SHORT).show()
            }
            return
        }

        val validGithubHandle = Regex("^[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,37}[a-zA-Z0-9])?$")
        if (!validGithubHandle.matches(cleaned)) {
            Toast.makeText(requireContext(), "Invalid GitHub username format", Toast.LENGTH_SHORT).show()
            return
        }

        tvGithubConnectionStatus.text = "Verifying @$cleaned on GitHub..."
        tvGithubConnectionStatus.setTextColor(Color.parseColor("#9CA3AF"))

        viewLifecycleOwner.lifecycleScope.launch {
            val stats = GitTrackRepository.fetchUserStats(cleaned, forceRefresh = true)
            if (!isAdded) return@launch

            if (stats == null) {
                tvGithubConnectionStatus.text = "Could not find @$cleaned on GitHub"
                tvGithubConnectionStatus.setTextColor(Color.parseColor("#F87171"))
                Toast.makeText(requireContext(), "GitHub user @$cleaned not found", Toast.LENGTH_SHORT).show()
                return@launch
            }

            GitTrackRepository.saveConnectedGithubHandle(requireContext(), stats.username)
            etOwnGithubHandle.setText(stats.username)
            updateGithubStatusText(stats.username)
            ivProfileAvatar.load(stats.avatarUrl) {
                crossfade(true)
                placeholder(R.drawable.avatar_1)
                error(R.drawable.avatar_1)
            }
            hideKeyboard()
            Toast.makeText(requireContext(), "Connected @${stats.username}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateGithubStatusText(handle: String) {
        if (handle.isNotBlank()) {
            tvGithubConnectionStatus.text = "● Connected as @$handle (synced with Firestore)"
            tvGithubConnectionStatus.setTextColor(Color.parseColor("#39FF88"))
        } else {
            tvGithubConnectionStatus.text = "Not linked yet • Add your handle to sync live stats"
            tvGithubConnectionStatus.setTextColor(Color.parseColor("#9CA3AF"))
        }
    }

    private fun setupFcmToggle(
        switch: SwitchMaterial,
        prefKey: String,
        fcmTopic: String,
        defaultEnabled: Boolean,
        label: String,
        prefs: android.content.SharedPreferences
    ) {
        val states = arrayOf(
            intArrayOf(android.R.attr.state_checked),
            intArrayOf(-android.R.attr.state_checked)
        )
        switch.thumbTintList = ColorStateList(
            states,
            intArrayOf(Color.parseColor("#0B0D12"), Color.parseColor("#9CA3AF"))
        )
        switch.trackTintList = ColorStateList(
            states,
            intArrayOf(Color.parseColor("#39FF88"), Color.parseColor("#1F2937"))
        )

        switch.isChecked = prefs.getBoolean(prefKey, defaultEnabled)

        switch.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean(prefKey, isChecked).apply()
            val messaging = FirebaseMessaging.getInstance()
            if (isChecked) messaging.subscribeToTopic(fcmTopic) else messaging.unsubscribeFromTopic(fcmTopic)

            viewLifecycleOwner.lifecycleScope.launch {
                GitTrackRepository.saveNotificationPreference(prefKey, isChecked)
            }

            val state = if (isChecked) "enabled" else "paused"
            Toast.makeText(requireContext(), "$label $state", Toast.LENGTH_SHORT).show()
        }
    }

    private fun performSignOut() {
        btnSignOut.isEnabled = false
        tvSignOutLabel.text = "Signing out..."

        GitTrackRepository.clearCache()
        GitTrackRepository.clearGithubToken(requireContext())
        FirebaseAuth.getInstance().signOut()

        val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestIdToken(getString(R.string.my_web_client_id))
            .requestEmail()
            .build()

        GoogleSignIn.getClient(requireActivity(), gso).signOut().addOnCompleteListener {
            if (!isAdded) return@addOnCompleteListener
            Toast.makeText(requireContext(), "Signed out successfully", Toast.LENGTH_SHORT).show()
            val navController = findNavController()
            if (navController.currentDestination?.id == R.id.settingsFragment) {
                navController.navigate(R.id.action_settingsFragment_to_authFragment)
            }
        }
    }

    private fun hideKeyboard() {
        val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(etOwnGithubHandle.windowToken, 0)
    }

    private lateinit var etGithubPat: EditText
    private lateinit var tvPatStatus: TextView
    private lateinit var btnClearGithubPat: TextView

    private fun saveGithubPat() {
        val token = etGithubPat.text.toString().trim()
        if (token.isEmpty()) {
            Toast.makeText(requireContext(), "Paste a GitHub Personal Access Token first", Toast.LENGTH_SHORT).show()
            return
        }

        tvPatStatus.text = "Verifying token with GitHub..."
        tvPatStatus.setTextColor(Color.parseColor("#9CA3AF"))

        viewLifecycleOwner.lifecycleScope.launch {
            val (valid, message) = GitTrackRepository.verifyGithubToken(token)
            if (!isAdded) return@launch

            if (valid) {
                GitTrackRepository.saveGithubToken(requireContext(), token)
                etGithubPat.text.clear()
                tvPatStatus.text = message
                tvPatStatus.setTextColor(Color.parseColor("#39FF88"))
                btnClearGithubPat.visibility = View.VISIBLE
                hideKeyboard()
                Toast.makeText(requireContext(), "5,000 req/hr API limit unlocked", Toast.LENGTH_SHORT).show()
            } else {
                tvPatStatus.text = message
                tvPatStatus.setTextColor(Color.parseColor("#F87171"))
            }
        }
    }

    private fun refreshPatUiState() {
        val hasToken = GitTrackRepository.hasGithubToken(requireContext())
        if (hasToken) {
            tvPatStatus.text = "● Encrypted on device • 5,000 req/hr active"
            tvPatStatus.setTextColor(Color.parseColor("#39FF88"))
            btnClearGithubPat.visibility = View.VISIBLE
        } else {
            tvPatStatus.text = "60 req/hr limit • Add read-only PAT for 5,000 req/hr"
            tvPatStatus.setTextColor(Color.parseColor("#9CA3AF"))
            btnClearGithubPat.visibility = View.GONE
        }
    }
}