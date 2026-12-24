package com.neonflix.app.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper

/**
 * Observes validated internet availability (not just Wi-Fi/mobile-data enabled state).
 */
class ConnectivityMonitor(context: Context) {

    private val appContext = context.applicationContext
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var listener: ((Boolean) -> Unit)? = null
    private var lastReportedState: Boolean? = null

    val isInternetAvailable: Boolean
        get() = hasValidatedInternet(connectivityManager)

    fun start(listener: (Boolean) -> Unit) {
        stop()
        this.listener = listener
        lastReportedState = isInternetAvailable

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                scheduleCheck()
            }

            override fun onLost(network: Network) {
                scheduleCheck()
            }

            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities
            ) {
                scheduleCheck()
            }

            override fun onUnavailable() {
                scheduleCheck()
            }
        }

        networkCallback = callback
        try {
            connectivityManager.registerDefaultNetworkCallback(callback)
        } catch (_: RuntimeException) {
            networkCallback = null
        }
    }

    fun stop() {
        val callback = networkCallback ?: return
        networkCallback = null
        listener = null
        lastReportedState = null
        try {
            connectivityManager.unregisterNetworkCallback(callback)
        } catch (_: IllegalArgumentException) {
            // Already unregistered.
        }
    }

    private fun scheduleCheck() {
        mainHandler.post {
            val currentListener = listener ?: return@post
            val available = isInternetAvailable
            if (lastReportedState != available) {
                lastReportedState = available
                currentListener(available)
            }
        }
    }

    companion object {
        fun hasInternetAccess(context: Context): Boolean {
            val manager = context.applicationContext
                .getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            return hasValidatedInternet(manager)
        }

        private fun hasValidatedInternet(connectivityManager: ConnectivityManager): Boolean {
            val network = connectivityManager.activeNetwork ?: return false
            val capabilities = connectivityManager.getNetworkCapabilities(network) ?: return false
            return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }
    }
}
