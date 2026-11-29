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
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.material.switchmaterial.SwitchMaterial
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.messaging.FirebaseMessaging

class SettingsFragment : Fragment() {

    private companion object {
        const val PREFS_NAME = "gittrack_prefs"
        const val KEY_GITHUB_HANDLE = "connected_github_handle"
        const val KEY_FRIEND_ALERTS = "fcm_friend_alerts"
        const val KEY_STREAK_GUARD = "fcm_streak_guard"
        const val KEY_WEEKLY_DIGEST = "fcm_weekly_digest"
    }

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

        // 1. Populate Firebase Auth user profile
        val currentUser = FirebaseAuth.getInstance().currentUser
        view.findViewById<TextView>(R.id.tvProfileName).text =
            currentUser?.displayName?.takeIf { it.isNotBlank() } ?: "GitTrack Developer"
        view.findViewById<TextView>(R.id.tvProfileEmail).text =
            currentUser?.email ?: "Not signed in"

        // 2. Connected GitHub Account
        etOwnGithubHandle = view.findViewById(R.id.etOwnGithubHandle)
        tvGithubConnectionStatus = view.findViewById(R.id.tvGithubConnectionStatus)

        val savedHandle = prefs.getString(KEY_GITHUB_HANDLE, "").orEmpty()
        etOwnGithubHandle.setText(savedHandle)
        updateGithubStatusText(savedHandle)

        view.findViewById<View>(R.id.btnSaveGithubHandle).setOnClickListener {
            saveGithubHandle(prefs)
        }

        etOwnGithubHandle.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                saveGithubHandle(prefs)
                true
            } else {
                false
            }
        }

        // 3. FCM Notification Toggles
        val switchFriendAlerts = view.findViewById<SwitchMaterial>(R.id.switchFriendAlerts)
        val switchStreakGuard = view.findViewById<SwitchMaterial>(R.id.switchStreakGuard)
        val switchWeeklyDigest = view.findViewById<SwitchMaterial>(R.id.switchWeeklyDigest)

        setupFcmToggle(
            switch = switchFriendAlerts,
            prefKey = KEY_FRIEND_ALERTS,
            fcmTopic = "friend_alerts",
            defaultEnabled = true,
            label = "Friend alerts",
            prefs = prefs
        )
        setupFcmToggle(
            switch = switchStreakGuard,
            prefKey = KEY_STREAK_GUARD,
            fcmTopic = "streak_guard",
            defaultEnabled = true,
            label = "Daily Streak Guard",
            prefs = prefs
        )
        setupFcmToggle(
            switch = switchWeeklyDigest,
            prefKey = KEY_WEEKLY_DIGEST,
            fcmTopic = "weekly_digest",
            defaultEnabled = false,
            label = "Weekly digest",
            prefs = prefs
        )

        // 4. Sign Out (Firebase Auth + GoogleSignInClient)
        btnSignOut = view.findViewById(R.id.btnSignOut)
        tvSignOutLabel = view.findViewById(R.id.tvSignOutLabel)

        btnSignOut.setOnClickListener {
            performSignOut()
        }
    }

    private fun saveGithubHandle(prefs: android.content.SharedPreferences) {
        val cleaned = etOwnGithubHandle.text.toString().trim().removePrefix("@")

        if (cleaned.isEmpty()) {
            prefs.edit().remove(KEY_GITHUB_HANDLE).apply()
            updateGithubStatusText("")
            hideKeyboard()
            Toast.makeText(requireContext(), "GitHub handle disconnected", Toast.LENGTH_SHORT).show()
            return
        }

        val validGithubHandle = Regex("^[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,37}[a-zA-Z0-9])?$")
        if (!validGithubHandle.matches(cleaned)) {
            Toast.makeText(requireContext(), "Invalid GitHub username format", Toast.LENGTH_SHORT).show()
            return
        }

        prefs.edit().putString(KEY_GITHUB_HANDLE, cleaned).apply()
        etOwnGithubHandle.setText(cleaned)
        updateGithubStatusText(cleaned)
        hideKeyboard()
        Toast.makeText(requireContext(), "Connected @$cleaned", Toast.LENGTH_SHORT).show()
    }

    private fun updateGithubStatusText(handle: String) {
        if (handle.isNotBlank()) {
            tvGithubConnectionStatus.text = "● Connected as @$handle"
            tvGithubConnectionStatus.setTextColor(Color.parseColor("#39FF88"))
        } else {
            tvGithubConnectionStatus.text = "Not linked yet • Add your handle to sync personal stats"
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
        styleSwitch(switch)
        switch.isChecked = prefs.getBoolean(prefKey, defaultEnabled)

        switch.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean(prefKey, isChecked).apply()

            val messaging = FirebaseMessaging.getInstance()
            if (isChecked) {
                messaging.subscribeToTopic(fcmTopic)
            } else {
                messaging.unsubscribeFromTopic(fcmTopic)
            }

            val state = if (isChecked) "enabled" else "paused"
            Toast.makeText(requireContext(), "$label $state", Toast.LENGTH_SHORT).show()
        }
    }

    private fun styleSwitch(switch: SwitchMaterial) {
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
    }

    private fun performSignOut() {
        btnSignOut.isEnabled = false
        tvSignOutLabel.text = "Signing out..."

        // 1. Clear Firebase Auth session
        FirebaseAuth.getInstance().signOut()

        // 2. Clear Google Sign-In cached account so account picker appears on next login
        val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestIdToken(getString(R.string.my_web_client_id))
            .requestEmail()
            .build()

        val googleSignInClient = GoogleSignIn.getClient(requireActivity(), gso)
        googleSignInClient.signOut().addOnCompleteListener {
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
}