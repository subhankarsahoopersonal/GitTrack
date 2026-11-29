package com.subha.gittrack

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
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

        view.findViewById<View>(R.id.btnNotifications).setOnClickListener {
            Toast.makeText(requireContext(), "Notifications coming soon", Toast.LENGTH_SHORT).show()
        }

        view.findViewById<View>(R.id.btnHeaderProfile).setOnClickListener {
            navigateSafely(R.id.action_homeFragment_to_settingsFragment)
        }

        view.findViewById<View>(R.id.tvSeeAllFriends).setOnClickListener {
            navigateSafely(R.id.action_homeFragment_to_manageFragment)
        }
    }

    private fun navigateSafely(@IdRes actionId: Int) {
        val navController = findNavController()
        if (navController.currentDestination?.id == R.id.homeFragment) {
            navController.navigate(actionId)
        }
    }
}