package com.subha.gittrack

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.Toast
import androidx.annotation.IdRes
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController

class HomeFragment : Fragment() {

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        return inflater.inflate(R.layout.fragment_home, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setupClickListeners(view)
    }

    private fun setupClickListeners(view: View) {
        val scrollView = view.findViewById<ScrollView>(R.id.homeScrollView)

        // Header Actions
        view.findViewById<View>(R.id.btnNotifications).setOnClickListener {
            showToast("Notifications coming soon")
        }

        view.findViewById<View>(R.id.btnHeaderProfile).setOnClickListener {
            navigateSafely(R.id.action_homeFragment_to_settingsFragment)
        }

        // Friends Feed -> Manage Tracking
        view.findViewById<View>(R.id.tvSeeAllFriends).setOnClickListener {
            navigateSafely(R.id.action_homeFragment_to_manageFragment)
        }

        // Bottom Navigation Bar
        view.findViewById<View>(R.id.navDashboard).setOnClickListener {
            scrollView.smoothScrollTo(0, 0)
        }

        view.findViewById<View>(R.id.navStreaks).setOnClickListener {
            showToast("Streaks screen coming soon")
        }

        view.findViewById<View>(R.id.fabCenterAction).setOnClickListener {
            navigateSafely(R.id.action_homeFragment_to_manageFragment)
        }

        view.findViewById<View>(R.id.navRanks).setOnClickListener {
            showToast("Ranks screen coming soon")
        }

        view.findViewById<View>(R.id.navProfile).setOnClickListener {
            navigateSafely(R.id.action_homeFragment_to_settingsFragment)
        }
    }

    private fun navigateSafely(@IdRes actionId: Int) {
        val navController = findNavController()
        if (navController.currentDestination?.id == R.id.homeFragment) {
            navController.navigate(actionId)
        }
    }

    private fun showToast(message: String) {
        Toast.makeText(requireContext(), message, Toast.LENGTH_SHORT).show()
    }
}