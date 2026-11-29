package com.subha.gittrack

import android.Manifest
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.IdRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.navigation.NavController
import androidx.navigation.NavOptions
import androidx.navigation.fragment.NavHostFragment
import com.google.firebase.messaging.FirebaseMessaging

class MainActivity : AppCompatActivity() {

    private lateinit var navController: NavController

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted: Boolean ->
        if (isGranted) {
            Toast.makeText(this, "Notification permission granted!", Toast.LENGTH_SHORT).show()
            getDeviceToken()
        } else {
            Toast.makeText(this, "Permission denied. Alerts won't show.", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        setupBottomNavigation()
        askNotificationPermission()
    }

    private fun setupBottomNavigation() {
        val navHostFragment = supportFragmentManager
            .findFragmentById(R.id.nav_host_fragment) as NavHostFragment
        navController = navHostFragment.navController

        val bottomNavContainer = findViewById<View>(R.id.bottomNavContainer)
        val fabCenterAction = findViewById<View>(R.id.fabCenterAction)

        val ivNavDashboard = findViewById<ImageView>(R.id.ivNavDashboard)
        val tvNavDashboard = findViewById<TextView>(R.id.tvNavDashboard)
        val ivNavStreaks = findViewById<ImageView>(R.id.ivNavStreaks)
        val tvNavStreaks = findViewById<TextView>(R.id.tvNavStreaks)
        val ivNavRanks = findViewById<ImageView>(R.id.ivNavRanks)
        val tvNavRanks = findViewById<TextView>(R.id.tvNavRanks)
        val ivNavProfile = findViewById<ImageView>(R.id.ivNavProfile)
        val tvNavProfile = findViewById<TextView>(R.id.tvNavProfile)

        val activeColor = Color.parseColor("#39FF88")
        val inactiveColor = Color.parseColor("#6B7280")

        fun setTabState(icon: ImageView, label: TextView, isActive: Boolean) {
            val color = if (isActive) activeColor else inactiveColor
            icon.imageTintList = ColorStateList.valueOf(color)
            label.setTextColor(color)
        }

        // Toggle visibility & active tab highlight automatically on navigation
        navController.addOnDestinationChangedListener { _, destination, _ ->
            val showNav = destination.id != R.id.authFragment
            val visibility = if (showNav) View.VISIBLE else View.GONE
            bottomNavContainer.visibility = visibility
            fabCenterAction.visibility = visibility

            if (showNav) {
                setTabState(ivNavDashboard, tvNavDashboard, destination.id == R.id.homeFragment)
                setTabState(ivNavStreaks, tvNavStreaks, false)
                setTabState(ivNavRanks, tvNavRanks, false)
                setTabState(ivNavProfile, tvNavProfile, destination.id == R.id.settingsFragment)
            }
        }

        // Tab click listeners
        findViewById<View>(R.id.navDashboard).setOnClickListener {
            if (navController.currentDestination?.id == R.id.homeFragment) {
                navHostFragment.childFragmentManager.primaryNavigationFragment
                    ?.view?.findViewById<ScrollView>(R.id.homeScrollView)
                    ?.smoothScrollTo(0, 0)
            } else {
                navigateToTab(R.id.homeFragment)
            }
        }

        findViewById<View>(R.id.navStreaks).setOnClickListener {
            Toast.makeText(this, "Streaks screen coming soon", Toast.LENGTH_SHORT).show()
        }

        fabCenterAction.setOnClickListener {
            navigateToTab(R.id.manageFragment)
        }

        findViewById<View>(R.id.navRanks).setOnClickListener {
            Toast.makeText(this, "Ranks screen coming soon", Toast.LENGTH_SHORT).show()
        }

        findViewById<View>(R.id.navProfile).setOnClickListener {
            navigateToTab(R.id.settingsFragment)
        }
    }

    private fun navigateToTab(@IdRes destinationId: Int) {
        if (navController.currentDestination?.id == destinationId) return

        if (destinationId == R.id.homeFragment) {
            navController.popBackStack(R.id.homeFragment, false)
            return
        }

        val navOptions = NavOptions.Builder()
            .setLaunchSingleTop(true)
            .setEnterAnim(android.R.anim.fade_in)
            .setExitAnim(android.R.anim.fade_out)
            .setPopEnterAnim(android.R.anim.fade_in)
            .setPopExitAnim(android.R.anim.fade_out)
            .setPopUpTo(R.id.homeFragment, inclusive = false)
            .build()

        navController.navigate(destinationId, null, navOptions)
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
            ) {
                getDeviceToken()
            } else {
                requestPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        } else {
            getDeviceToken()
        }
    }

    private fun getDeviceToken() {
        FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
            if (!task.isSuccessful) {
                Log.w("GITHUB_TRACKER", "Fetching FCM registration token failed", task.exception)
                return@addOnCompleteListener
            }

            val token = task.result
            Log.d("GITHUB_TRACKER", "====================================================")
            Log.d("GITHUB_TRACKER", "YOUR FCM DEVICE TOKEN IS:")
            Log.d("GITHUB_TRACKER", token)
            Log.d("GITHUB_TRACKER", "====================================================")
        }
    }
}