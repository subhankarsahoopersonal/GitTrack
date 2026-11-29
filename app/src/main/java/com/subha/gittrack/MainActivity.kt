package com.subha.gittrack

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.firebase.messaging.FirebaseMessaging

class MainActivity : AppCompatActivity() {

    // A registerForActivityResult callback to handle the user's permission choice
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
        // Ensure this layout matches your XML file name
        setContentView(R.layout.activity_main)

        // --- NAVIGATION NOTE ---
        // The old bottom navigation logic has been removed to prevent crashes.
        // Your new sleek UI handles its own navigation inside the fragments!

        // --- PERMISSIONS & FCM SETUP ---
        askNotificationPermission()
    }

    private fun askNotificationPermission() {
        // Runtime permission is only required for Android 13 (API 33) +
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
            ) {
                // Permission is already granted, proceed to fetch token
                getDeviceToken()
            } else {
                // Directly ask for the permission
                requestPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        } else {
            // Older Android versions grant this permission automatically at install time
            getDeviceToken()
        }
    }

    private fun getDeviceToken() {
        FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
            if (!task.isSuccessful) {
                Log.w("GITHUB_TRACKER", "Fetching FCM registration token failed", task.exception)
                return@addOnCompleteListener
            }

            // Get the token string
            val token = task.result

            // Print it clearly to Logcat
            Log.d("GITHUB_TRACKER", "====================================================")
            Log.d("GITHUB_TRACKER", "YOUR FCM DEVICE TOKEN IS:")
            Log.d("GITHUB_TRACKER", token)
            Log.d("GITHUB_TRACKER", "====================================================")
        }
    }
}