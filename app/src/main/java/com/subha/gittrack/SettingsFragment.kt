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
import android.widget.ProgressBar
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import coil.load
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.material.switchmaterial.SwitchMaterial
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.messaging.FirebaseMessaging
import com.subha.gittrack.UiMotion.animateProgressSmooth
import com.subha.gittrack.UiMotion.applySpringPress
import com.subha.gittrack.UiMotion.applyTopStatusBarInset
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.util.Locale

class SettingsFragment : Fragment() {

    private companion object {
        const val PREFS_NAME = "gittrack_prefs"
        const val KEY_GITHUB_HANDLE = "connected_github_handle"
        const val KEY_FRIEND_ALERTS = "fcm_friend_alerts"
        const val KEY_STREAK_GUARD = "fcm_streak_guard"
        const val KEY_WEEKLY_DIGEST = "fcm_weekly_digest"
    }

    private lateinit var ivProfileAvatar: ImageView
    private lateinit var etOwnGithubHandle: EditText
    private lateinit var tvGithubConnectionStatus: TextView
    private lateinit var etGithubPat: EditText
    private lateinit var tvPatStatus: TextView
    private lateinit var btnClearGithubPat: TextView
    private var btnConnectGithub: View? = null
    private var tvConnectGithubLabel: TextView? = null
    private lateinit var layoutApiQuota: View
    private lateinit var tvQuotaCount: TextView
    private lateinit var tvQuotaReset: TextView
    private lateinit var pbApiQuota: ProgressBar
    private lateinit var tvAppVersionFooter: TextView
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
        view.findViewById<View>(R.id.scrollSettings)?.applyTopStatusBarInset()

        val prefs = requireContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        ivProfileAvatar = view.findViewById(R.id.ivProfileAvatar)
        etOwnGithubHandle = view.findViewById(R.id.etOwnGithubHandle)
        tvGithubConnectionStatus = view.findViewById(R.id.tvGithubConnectionStatus)
        etGithubPat = view.findViewById(R.id.etGithubPat)
        tvPatStatus = view.findViewById(R.id.tvPatStatus)
        btnClearGithubPat = view.findViewById(R.id.btnClearGithubPat)
        btnConnectGithub = view.findViewById(R.id.btnConnectGithub)
        tvConnectGithubLabel = view.findViewById(R.id.tvConnectGithubLabel)
        layoutApiQuota = view.findViewById(R.id.layoutApiQuota)
        tvQuotaCount = view.findViewById(R.id.tvQuotaCount)
        tvQuotaReset = view.findViewById(R.id.tvQuotaReset)
        pbApiQuota = view.findViewById(R.id.pbApiQuota)
        tvAppVersionFooter = view.findViewById(R.id.tvAppVersionFooter)
        btnSignOut = view.findViewById(R.id.btnSignOut)
        tvSignOutLabel = view.findViewById(R.id.tvSignOutLabel)

        val btnSaveHandle = view.findViewById<View>(R.id.btnSaveGithubHandle)
        val btnSavePat = view.findViewById<View>(R.id.btnSaveGithubPat)

        btnSaveHandle.applySpringPress(0.94f)
        btnSavePat.applySpringPress(0.94f)
        btnConnectGithub?.applySpringPress(0.96f)
        btnSignOut.applySpringPress(0.97f)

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

        // 1-Tap GitHub App OAuth launch
        btnConnectGithub?.setOnClickListener {
            GitHubOAuthManager.startLogin(requireContext())
        }

        // Live sync when Chrome Custom Tab returns to GitTrack
        viewLifecycleOwner.lifecycleScope.launch {
            GitHubOAuthManager.authEvents.collect { result ->
                if (!isAdded) return@collect
                if (result is OAuthResult.Success) {
                    if (result.login.isNotBlank()) {
                        etOwnGithubHandle.setText(result.login)
                        updateGithubStatusText(result.login)
                        ivProfileAvatar.load(
                            result.avatarUrl.ifBlank { "https://github.com/${result.login}.png" }
                        ) {
                            crossfade(true)
                            placeholder(R.drawable.avatar_1)
                            error(R.drawable.avatar_1)
                        }
                    }
                    refreshPatUiState()
                    refreshApiQuota(showFeedback = false)
                }
            }
        }

        btnSaveHandle.setOnClickListener { saveGithubHandle() }
        etOwnGithubHandle.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                saveGithubHandle()
                true
            } else {
                false
            }
        }

        refreshPatUiState()

        layoutApiQuota.setOnClickListener { refreshApiQuota(showFeedback = true) }
        refreshApiQuota(showFeedback = false)

        val installedVer = GitTrackReleaseAndQuota.getInstalledVersionName(requireContext())
        tvAppVersionFooter.text = "GitTrack v$installedVer • Firebase Auth & FCM"
        tvAppVersionFooter.setOnClickListener { checkReleaseFromFooter() }
        refreshReleaseFooterSilently()

        btnSavePat.setOnClickListener { saveGithubPat() }
        etGithubPat.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                saveGithubPat()
                true
            } else {
                false
            }
        }

        btnClearGithubPat.setOnClickListener {
            val wasOAuth = GitTrackRepository.isOAuthConnected(requireContext())
            GitTrackRepository.clearGithubToken(requireContext())
            etGithubPat.text.clear()
            refreshPatUiState()
            refreshApiQuota(showFeedback = false)
            GitTrackSnackbar.show(
                activity = requireActivity(),
                message = if (wasOAuth) "GitHub disconnected" else "GitHub token removed",
                type = GitTrackSnackbar.Type.INFO
            )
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

    override fun onResume() {
        super.onResume()
        if (view != null) {
            refreshPatUiState()
        }
    }

    private fun saveGithubHandle() {
        val cleaned = etOwnGithubHandle.text.toString().trim().removePrefix("@")

        if (cleaned.isEmpty()) {
            viewLifecycleOwner.lifecycleScope.launch {
                GitTrackRepository.saveConnectedGithubHandle(requireContext(), "")
                if (!isAdded) return@launch
                updateGithubStatusText("")
                hideKeyboard(etOwnGithubHandle)
                GitTrackSnackbar.show(
                    activity = requireActivity(),
                    message = "GitHub handle disconnected",
                    type = GitTrackSnackbar.Type.INFO
                )
            }
            return
        }

        val validGithubHandle = Regex("^[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,37}[a-zA-Z0-9])?$")
        if (!validGithubHandle.matches(cleaned)) {
            GitTrackSnackbar.show(
                activity = requireActivity(),
                message = "Invalid GitHub username format",
                type = GitTrackSnackbar.Type.ERROR
            )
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
                GitTrackSnackbar.show(
                    activity = requireActivity(),
                    message = "GitHub user @$cleaned not found",
                    type = GitTrackSnackbar.Type.ERROR
                )
                return@launch
            }

            GitTrackRepository.saveConnectedGithubHandle(requireContext(), stats.username)
            GitTrackWidgetProvider.refreshAllFromCache(requireContext())
            etOwnGithubHandle.setText(stats.username)
            updateGithubStatusText(stats.username)
            ivProfileAvatar.load(stats.avatarUrl) {
                crossfade(true)
                placeholder(R.drawable.avatar_1)
                error(R.drawable.avatar_1)
            }
            hideKeyboard(etOwnGithubHandle)
            GitTrackSnackbar.show(
                activity = requireActivity(),
                message = "Connected @${stats.username}",
                type = GitTrackSnackbar.Type.SUCCESS
            )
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
            GitTrackSnackbar.show(
                activity = requireActivity(),
                message = "$label $state",
                type = if (isChecked) GitTrackSnackbar.Type.SUCCESS else GitTrackSnackbar.Type.INFO
            )
        }
    }

    private fun performSignOut() {
        btnSignOut.isEnabled = false
        tvSignOutLabel.text = "Signing out..."

        requireContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_GITHUB_HANDLE)
            .apply()
        GitTrackRepository.clearCache()
        GitTrackWidgetProvider.refreshAllFromCache(requireContext())
        GitTrackRepository.clearGithubToken(requireContext())
        FirebaseAuth.getInstance().signOut()

        val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestIdToken(getString(R.string.my_web_client_id))
            .requestEmail()
            .build()

        GoogleSignIn.getClient(requireActivity(), gso).signOut().addOnCompleteListener {
            if (!isAdded) return@addOnCompleteListener
            GitTrackSnackbar.show(
                activity = requireActivity(),
                message = "Signed out successfully",
                type = GitTrackSnackbar.Type.INFO
            )
            val navController = findNavController()
            if (navController.currentDestination?.id == R.id.settingsFragment) {
                navController.navigate(R.id.action_settingsFragment_to_authFragment)
            }
        }
    }

    private fun hideKeyboard(target: View) {
        val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(target.windowToken, 0)
    }

    private fun saveGithubPat() {
        val token = etGithubPat.text.toString().trim()
        if (token.isEmpty()) {
            GitTrackSnackbar.show(
                activity = requireActivity(),
                message = "Paste a GitHub Personal Access Token first",
                type = GitTrackSnackbar.Type.INFO
            )
            return
        }

        tvPatStatus.text = "Verifying token with GitHub..."
        tvPatStatus.setTextColor(Color.parseColor("#9CA3AF"))

        viewLifecycleOwner.lifecycleScope.launch {
            val (valid, message) = GitTrackRepository.verifyGithubToken(token)
            if (!isAdded) return@launch

            if (valid) {
                val saved = GitTrackRepository.saveGithubToken(requireContext(), token)
                if (!saved) {
                    tvPatStatus.text = "Failed to store token securely on device"
                    tvPatStatus.setTextColor(Color.parseColor("#F87171"))
                    GitTrackSnackbar.show(
                        activity = requireActivity(),
                        message = "Could not save token to Android Keystore",
                        type = GitTrackSnackbar.Type.ERROR
                    )
                    return@launch
                }
                etGithubPat.text.clear()
                tvPatStatus.text = message
                tvPatStatus.setTextColor(Color.parseColor("#39FF88"))
                btnClearGithubPat.text = "Remove"
                btnClearGithubPat.visibility = View.VISIBLE
                tvConnectGithubLabel?.text = "Connect GitHub (1-Tap)"
                hideKeyboard(etGithubPat)
                refreshApiQuota(showFeedback = false)
                GitTrackSnackbar.show(
                    activity = requireActivity(),
                    message = "5,000 req/hr API limit unlocked",
                    type = GitTrackSnackbar.Type.SUCCESS
                )
            } else {
                tvPatStatus.text = message
                tvPatStatus.setTextColor(Color.parseColor("#F87171"))
            }
        }
    }

    private fun refreshPatUiState() {
        val ctx = requireContext()
        val hasToken = GitTrackRepository.hasGithubToken(ctx)
        val isOAuth = GitTrackRepository.isOAuthConnected(ctx)
        if (hasToken) {
            if (isOAuth) {
                val sessionLogin = SecureTokenStorage.getSession(ctx)?.login.orEmpty()
                val handleSuffix = if (sessionLogin.isNotBlank()) " (@$sessionLogin)" else ""
                tvPatStatus.text = "● Connected via GitHub App$handleSuffix • Auto-refreshing 5,000 req/hr"
                btnClearGithubPat.text = "Disconnect"
                tvConnectGithubLabel?.text = "Reconnect GitHub"
            } else {
                tvPatStatus.text = "● Encrypted on device • 5,000 req/hr active"
                btnClearGithubPat.text = "Remove"
                tvConnectGithubLabel?.text = "Connect GitHub (1-Tap)"
            }
            tvPatStatus.setTextColor(Color.parseColor("#39FF88"))
            btnClearGithubPat.visibility = View.VISIBLE
        } else {
            tvPatStatus.text = "60 req/hr limit • Connect GitHub for auto-refreshing 5,000 req/hr"
            tvPatStatus.setTextColor(Color.parseColor("#9CA3AF"))
            btnClearGithubPat.visibility = View.GONE
            tvConnectGithubLabel?.text = "Connect GitHub (1-Tap)"
        }
    }

    private fun refreshApiQuota(showFeedback: Boolean) {
        tvQuotaCount.text = "Checking API quota..."
        tvQuotaReset.text = ""

        val appCtx = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val token = GitTrackRepository.getFreshGithubToken(appCtx)
            val quota = GitTrackReleaseAndQuota.fetchApiQuota(token)
            if (!isAdded || view == null) return@launch

            if (quota == null) {
                tvQuotaCount.text = "API quota unavailable (offline)"
                tvQuotaReset.text = "tap to retry"
                pbApiQuota.progress = 0
                return@launch
            }

            val fmt = NumberFormat.getIntegerInstance(Locale.US)
            val tier = when {
                !quota.isAuthenticated -> "Public"
                GitTrackRepository.isOAuthConnected(appCtx) -> "GitHub App"
                else -> "PAT"
            }
            tvQuotaCount.text =
                "${fmt.format(quota.remaining)} / ${fmt.format(quota.limit)} left ($tier)"
            tvQuotaReset.text = quota.formatResetCountdown()

            val barColor = when {
                quota.remainingPercent <= 10 -> "#F87171"
                quota.remainingPercent <= 30 -> "#FBBF24"
                else -> "#39FF88"
            }
            pbApiQuota.progressTintList = ColorStateList.valueOf(Color.parseColor(barColor))
            pbApiQuota.animateProgressSmooth(quota.remaining, quota.limit, durationMs = 450L)

            if (showFeedback) {
                GitTrackSnackbar.show(
                    activity = requireActivity(),
                    message = "Quota synced: ${fmt.format(quota.remaining)} requests remaining",
                    type = GitTrackSnackbar.Type.INFO
                )
            }
        }
    }

    private fun refreshReleaseFooterSilently() {
        val appCtx = requireContext().applicationContext
        val installedVer = GitTrackReleaseAndQuota.getInstalledVersionName(appCtx)
        viewLifecycleOwner.lifecycleScope.launch {
            val token = GitTrackRepository.getFreshGithubToken(appCtx)
            val update = GitTrackReleaseAndQuota.checkForUpdate(appCtx, token, forceCheck = false)
            if (!isAdded || view == null) return@launch

            if (update != null) {
                tvAppVersionFooter.text =
                    "● Update available: ${update.latestTag} (installed v$installedVer) • Tap to download"
                tvAppVersionFooter.setTextColor(Color.parseColor("#39FF88"))
                tvAppVersionFooter.setOnClickListener {
                    GitHubUrlOpener.openUrl(requireContext(), update.targetUrl)
                }
            }
        }
    }

    private fun checkReleaseFromFooter() {
        val appCtx = requireContext().applicationContext
        val installedVer = GitTrackReleaseAndQuota.getInstalledVersionName(appCtx)
        tvAppVersionFooter.text = "Checking GitHub Releases..."

        viewLifecycleOwner.lifecycleScope.launch {
            val token = GitTrackRepository.getFreshGithubToken(appCtx)
            val update = GitTrackReleaseAndQuota.checkForUpdate(appCtx, token, forceCheck = true)
            if (!isAdded || view == null) return@launch

            if (update != null) {
                tvAppVersionFooter.text = "● Update available: ${update.latestTag} • Tap to download"
                tvAppVersionFooter.setTextColor(Color.parseColor("#39FF88"))
                tvAppVersionFooter.setOnClickListener {
                    GitHubUrlOpener.openUrl(requireContext(), update.targetUrl)
                }
                GitTrackSnackbar.show(
                    activity = requireActivity(),
                    message = "GitTrack ${update.latestTag} is available",
                    type = GitTrackSnackbar.Type.SUCCESS,
                    actionLabel = "Update"
                ) {
                    GitHubUrlOpener.openUrl(requireContext(), update.targetUrl)
                }
            } else {
                tvAppVersionFooter.text = "GitTrack v$installedVer • Up to date"
                tvAppVersionFooter.setTextColor(Color.parseColor("#6B7280"))
                GitTrackSnackbar.show(
                    activity = requireActivity(),
                    message = "You're on the latest version (v$installedVer)",
                    type = GitTrackSnackbar.Type.INFO
                )
            }
        }
    }
}