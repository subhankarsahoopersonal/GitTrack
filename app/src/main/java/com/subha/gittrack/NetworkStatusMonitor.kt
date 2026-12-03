package com.subha.gittrack

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper

class NetworkStatusMonitor(context: Context) {

    private val connectivityManager =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var callback: ConnectivityManager.NetworkCallback? = null
    private var lastKnownOnline: Boolean? = null

    fun isCurrentlyOnline(): Boolean {
        val activeNetwork = connectivityManager.activeNetwork ?: return false
        val caps = connectivityManager.getNetworkCapabilities(activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    fun start(onStatusChanged: (isOnline: Boolean) -> Unit) {
        stop()

        val initial = isCurrentlyOnline()
        lastKnownOnline = initial
        onStatusChanged(initial)

        val networkCallback = object : ConnectivityManager.NetworkCallback() {
            private fun dispatchCurrentState() {
                mainHandler.post {
                    val online = isCurrentlyOnline()
                    if (online != lastKnownOnline) {
                        lastKnownOnline = online
                        onStatusChanged(online)
                    }
                }
            }

            override fun onAvailable(network: Network) = dispatchCurrentState()
            override fun onLost(network: Network) = dispatchCurrentState()
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) =
                dispatchCurrentState()
        }

        callback = networkCallback
        runCatching {
            connectivityManager.registerDefaultNetworkCallback(networkCallback)
        }
    }

    fun stop() {
        callback?.let { cb ->
            runCatching { connectivityManager.unregisterNetworkCallback(cb) }
        }
        callback = null
        mainHandler.removeCallbacksAndMessages(null)
    }
}