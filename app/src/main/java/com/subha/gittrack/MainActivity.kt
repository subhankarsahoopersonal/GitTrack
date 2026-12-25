package com.subha.gittrack

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.IdRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavController
import androidx.navigation.NavOptions
import androidx.navigation.fragment.NavHostFragment
import com.google.android.material.card.MaterialCardView
import com.google.firebase.messaging.FirebaseMessaging
import com.subha.gittrack.UiMotion.applySpringPress
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var navController: NavController
    private var pendingTargetTab: String? = null

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted: Boolean ->
        if (isGranted) {
            GitTrackSnackbar.show(
                activity = this,
                message = "Notification alerts enabled",
                type = GitTrackSnackbar.Type.SUCCESS
            )
            getDeviceToken()
        } else {
            GitTrackSnackbar.show(
                activity = this,
                message = "Notifications paused — enable in App Info anytime",
                type = GitTrackSnackbar.Type.ERROR
            )
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)

        GitTrackRepository.loadSavedToken(applicationContext)

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }

        setContentView(R.layout.activity_main)
        setupSystemBars()

        setupBottomNavigation()
        GitTrackMessagingService.createNotificationChannels(this)
        handleNotificationIntent(intent)
        askNotificationPermission()

        runSilentReleaseCheck()
        handleOAuthIntent(intent)
    }

    private fun runSilentReleaseCheck() {
        lifecycleScope.launch {
            val token = GitTrackRepository.getActiveGithubToken(applicationContext)
            val update = GitTrackReleaseAndQuota.checkForUpdate(
                context = applicationContext,
                token = token,
                forceCheck = false
            ) ?: return@launch

            if (isFinishing || isDestroyed) return@launch

            GitTrackSnackbar.show(
                activity = this@MainActivity,
                message = "GitTrack ${update.latestTag} is available",
                type = GitTrackSnackbar.Type.SUCCESS,
                actionLabel = "Update"
            ) {
                GitHubUrlOpener.openUrl(this@MainActivity, update.targetUrl)
            }
        }
    }

    private fun setupBottomNavigation() {
        val navHostFragment = supportFragmentManager
            .findFragmentById(R.id.nav_host_fragment) as NavHostFragment
        navController = navHostFragment.navController

        val bottomNavScrim = findViewById<View>(R.id.bottomNavScrim)
        val bottomNavContainer = findViewById<View>(R.id.bottomNavContainer)
        val fabCenterAction = findViewById<MaterialCardView>(R.id.fabCenterAction)
        fabCenterAction.applySpringPress(0.92f)
        val ivFabCenterIcon = findViewById<ImageView>(R.id.ivFabCenterIcon)

        val pillNavDashboard = findViewById<View>(R.id.pillNavDashboard)
        val ivNavDashboard = findViewById<ImageView>(R.id.ivNavDashboard)
        val tvNavDashboard = findViewById<TextView>(R.id.tvNavDashboard)

        val pillNavStreaks = findViewById<View>(R.id.pillNavStreaks)
        val ivNavStreaks = findViewById<ImageView>(R.id.ivNavStreaks)
        val tvNavStreaks = findViewById<TextView>(R.id.tvNavStreaks)

        val pillNavRanks = findViewById<View>(R.id.pillNavRanks)
        val ivNavRanks = findViewById<ImageView>(R.id.ivNavRanks)
        val tvNavRanks = findViewById<TextView>(R.id.tvNavRanks)

        val pillNavProfile = findViewById<View>(R.id.pillNavProfile)
        val ivNavProfile = findViewById<ImageView>(R.id.ivNavProfile)
        val tvNavProfile = findViewById<TextView>(R.id.tvNavProfile)

        val activeColor = Color.parseColor("#39FF88")
        val inactiveColor = Color.parseColor("#6B7280")
        val darkIconColor = Color.parseColor("#0B0D12")
        val centerTintBg = Color.parseColor("#1F39FF88")
        val centerTintStroke = Color.parseColor("#5939FF88")

        fun setTabState(pill: View, icon: ImageView, label: TextView, isActive: Boolean) {
            val color = if (isActive) activeColor else inactiveColor
            icon.imageTintList = ColorStateList.valueOf(color)
            label.setTextColor(color)
            if (isActive) {
                pill.setBackgroundResource(R.drawable.bg_nav_pill_active)
                pill.scaleX = 0.88f
                pill.scaleY = 0.88f
                pill.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(120)
                    .start()
            } else {
                pill.animate().cancel()
                pill.scaleX = 1f
                pill.scaleY = 1f
                pill.background = null
            }
        }

        fun setCenterSquircleState(isActive: Boolean) {
            if (isActive) {
                fabCenterAction.setCardBackgroundColor(activeColor)
                fabCenterAction.strokeColor = activeColor
                ivFabCenterIcon.imageTintList = ColorStateList.valueOf(darkIconColor)
                fabCenterAction.animate().scaleX(1.06f).scaleY(1.06f).setDuration(140).start()
            } else {
                fabCenterAction.setCardBackgroundColor(centerTintBg)
                fabCenterAction.strokeColor = centerTintStroke
                ivFabCenterIcon.imageTintList = ColorStateList.valueOf(activeColor)
                fabCenterAction.animate().scaleX(1f).scaleY(1f).setDuration(140).start()
            }
        }

        navController.addOnDestinationChangedListener { _, destination, _ ->
            val showNav = destination.id != R.id.authFragment
            val visibility = if (showNav) View.VISIBLE else View.GONE
            bottomNavScrim.visibility = visibility
            bottomNavContainer.visibility = visibility

            if (showNav) {
                setTabState(pillNavDashboard, ivNavDashboard, tvNavDashboard, destination.id == R.id.homeFragment)
                setTabState(pillNavStreaks, ivNavStreaks, tvNavStreaks, destination.id == R.id.streaksFragment)
                setCenterSquircleState(destination.id == R.id.manageFragment)
                setTabState(pillNavRanks, ivNavRanks, tvNavRanks, destination.id == R.id.ranksFragment)
                setTabState(pillNavProfile, ivNavProfile, tvNavProfile, destination.id == R.id.settingsFragment)
                consumePendingNotificationTab()
            }
        }

        findViewById<View>(R.id.navDashboard).setOnClickListener {
            if (navController.currentDestination?.id == R.id.homeFragment) {
                navHostFragment.childFragmentManager.primaryNavigationFragment
                    ?.view?.findViewById<ScrollView>(R.id.scrollHome)
                    ?.smoothScrollTo(0, 0)
            } else {
                openTab(R.id.homeFragment)
            }
        }

        findViewById<View>(R.id.navStreaks).setOnClickListener {
            openTab(R.id.streaksFragment)
        }

        fabCenterAction.setOnClickListener {
            openTab(R.id.manageFragment)
        }

        findViewById<View>(R.id.navRanks).setOnClickListener {
            openTab(R.id.ranksFragment)
        }

        findViewById<View>(R.id.navProfile).setOnClickListener {
            openTab(R.id.settingsFragment)
        }
    }

    /**
     * Single source of truth for switching between all 5 primary tabs
     * (used by the bottom dock, in-screen shortcuts like "See all", notifications, and app shortcuts).
     */
    fun openTab(@IdRes destinationId: Int) {
        if (!::navController.isInitialized) return
        if (navController.currentDestination?.id == destinationId) return

        window.decorView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)

        // Returning to Home simply pops cleanly back to the root HomeFragment
        if (destinationId == R.id.homeFragment) {
            val popped = navController.popBackStack(R.id.homeFragment, false)
            if (popped) return
        }

        val navOptions = NavOptions.Builder()
            .setLaunchSingleTop(true)
            .setEnterAnim(R.anim.nav_tab_enter)
            .setExitAnim(R.anim.nav_tab_exit)
            .setPopEnterAnim(R.anim.nav_tab_enter)
            .setPopExitAnim(R.anim.nav_tab_exit)
            .setPopUpTo(
                R.id.homeFragment,
                inclusive = false,
                saveState = false
            )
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
            GitTrackRepository.saveFcmTokenToFirestore(token)
            Log.d("GITHUB_TRACKER", "====================================================")
            Log.d("GITHUB_TRACKER", "YOUR FCM DEVICE TOKEN IS:")
            Log.d("GITHUB_TRACKER", token)
            Log.d("GITHUB_TRACKER", "====================================================")
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleNotificationIntent(intent)
        handleOAuthIntent(intent)
    }

    private fun handleNotificationIntent(intent: Intent?) {
        val targetTab = intent?.getStringExtra(GitTrackMessagingService.EXTRA_TARGET_TAB)
            ?: intent?.getStringExtra("target_tab")
            ?: return

        intent?.removeExtra(GitTrackMessagingService.EXTRA_TARGET_TAB)
        intent?.removeExtra("target_tab")

        pendingTargetTab = targetTab
        consumePendingNotificationTab()
    }

    private fun consumePendingNotificationTab() {
        val tab = pendingTargetTab ?: return
        val currentId = navController.currentDestination?.id ?: return
        if (currentId == R.id.authFragment) return

        pendingTargetTab = null
        window.decorView.post {
            when (tab) {
                "streaks" -> openTab(R.id.streaksFragment)
                "manage" -> openTab(R.id.manageFragment)
                "ranks" -> openTab(R.id.ranksFragment)
                "profile" -> openTab(R.id.settingsFragment)
                else -> openTab(R.id.homeFragment)
            }
        }
    }

    private fun setupSystemBars() {
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false

        val bottomDock = findViewById<View>(R.id.bottomNavContainer)
        val baseDockMarginBottom =
            (bottomDock.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin

        ViewCompat.setOnApplyWindowInsetsListener(bottomDock) { v, windowInsets ->
            val navBarBottom = windowInsets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            v.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                bottomMargin = baseDockMarginBottom + navBarBottom
            }
            windowInsets
        }
        ViewCompat.requestApplyInsets(bottomDock)
    }

    private fun handleOAuthIntent(intent: Intent?) {
        val data = intent?.data ?: return
        if (!GitHubOAuthManager.isOAuthCallback(data)) return
        intent.data = null

        lifecycleScope.launch {
            when (val result = GitHubOAuthManager.handleCallbackUri(applicationContext, data)) {
                is OAuthResult.Success -> {
                    val handleMsg = if (result.login.isNotBlank()) "Connected @${result.login}" else "GitHub connected"
                    GitTrackSnackbar.show(
                        activity = this@MainActivity,
                        message = "$handleMsg • 5,000 req/hr active",
                        type = GitTrackSnackbar.Type.SUCCESS
                    )
                }
                is OAuthResult.Error -> {
                    GitTrackSnackbar.show(
                        activity = this@MainActivity,
                        message = result.message,
                        type = GitTrackSnackbar.Type.ERROR
                    )
                }
            }
        }
    }
}