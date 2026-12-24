package com.neonflix.app.proxy

import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import com.neonflix.app.NeonFlixConfig
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Owns the single local filtering proxy instance and its WebView proxy override.
 * Callbacks are delivered on the main thread.
 */
object LocalProxyManager {

    private const val TAG = "LocalProxyManager"
    private const val PROXY_APPLY_TIMEOUT_SECONDS = 10L
    private const val PROXY_CLEAR_TIMEOUT_SECONDS = 2L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val directExecutor = Executor { command -> command.run() }
    private val controlExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "NeonFlixProxy-Control").apply { isDaemon = true }
    }

    private val lock = Any()
    private var state: State = State.Stopped
    private var server: FilteringProxyServer? = null
    private var desiredRunning = false
    private val startWaiters = mutableListOf<(Result<Int>) -> Unit>()

    private sealed interface State {
        data object Stopped : State
        data object Starting : State
        data class Running(val port: Int) : State
        data class Failed(val message: String) : State
    }

    fun start(callback: (Result<Int>) -> Unit) {
        mainHandler.post {
            var immediateResult: Result<Int>? = null
            var launchStart = false

            synchronized(lock) {
                when (val current = state) {
                    is State.Running -> immediateResult = Result.success(current.port)
                    is State.Starting -> startWaiters.add(callback)
                    is State.Stopped, is State.Failed -> {
                        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
                            val message = "WebView proxy override is not supported. Please update Android System WebView."
                            state = State.Failed(message)
                            immediateResult = Result.failure(IllegalStateException(message))
                        } else {
                            state = State.Starting
                            desiredRunning = true
                            startWaiters.add(callback)
                            launchStart = true
                        }
                    }
                }
            }

            immediateResult?.let { result -> callback(result) }
            if (launchStart) {
                launchStart()
            }
        }
    }

    fun stop() {
        mainHandler.post {
            var waiters: List<(Result<Int>) -> Unit>
            var needsCleanup = false

            synchronized(lock) {
                desiredRunning = false
                needsCleanup = state is State.Running || state is State.Starting
                if (needsCleanup) {
                    state = State.Stopped
                }
                waiters = drainWaitersLocked()
            }

            deliver(waiters, Result.failure(IllegalStateException("Filtering proxy stopped")))
            if (needsCleanup) {
                controlExecutor.execute {
                    clearProxyOverrideBestEffort()
                    val activeServer: FilteringProxyServer?
                    synchronized(lock) {
                        activeServer = server
                        server = null
                    }
                    activeServer?.stop()
                    Log.i(TAG, "Filtering proxy stopped")
                }
            }
        }
    }

    private fun launchStart() {
        controlExecutor.execute {
            var newServer: FilteringProxyServer? = null
            try {
                val proxyServer = FilteringProxyServer()
                newServer = proxyServer
                val port = proxyServer.start()

                val proxyConfig = ProxyConfig.Builder()
                    .addProxyRule("http://${NeonFlixConfig.PROXY_HOST}:$port")
                    .build()
                val applied = CountDownLatch(1)
                ProxyController.getInstance().setProxyOverride(proxyConfig, directExecutor) {
                    applied.countDown()
                }
                if (!applied.await(PROXY_APPLY_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                    throw IOException("Timed out while applying WebView proxy override")
                }

                var waiters: List<(Result<Int>) -> Unit>
                var cancelled = false
                synchronized(lock) {
                    if (desiredRunning) {
                        server = proxyServer
                        state = State.Running(port)
                    } else {
                        cancelled = true
                        state = State.Stopped
                    }
                    waiters = drainWaitersLocked()
                }

                if (cancelled) {
                    clearProxyOverrideBestEffort()
                    proxyServer.stop()
                    deliver(waiters, Result.failure(IllegalStateException("Proxy start cancelled")))
                } else {
                    Log.i(TAG, "Filtering proxy started on ${NeonFlixConfig.PROXY_HOST}:$port")
                    deliver(waiters, Result.success(port))
                }
            } catch (e: Exception) {
                Log.e(TAG, "Unable to start filtering proxy", e)
                runCatching { newServer?.stop() }
                val message = e.message?.takeIf { it.isNotBlank() }
                    ?: "Unable to start local filtering proxy"
                var waiters: List<(Result<Int>) -> Unit>
                synchronized(lock) {
                    if (state is State.Starting) {
                        state = State.Failed(message)
                    }
                    waiters = drainWaitersLocked()
                }
                clearProxyOverrideBestEffort()
                deliver(waiters, Result.failure(IOException(message, e)))
            }
        }
    }

    private fun clearProxyOverrideBestEffort() {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) return
        val cleared = CountDownLatch(1)
        try {
            ProxyController.getInstance().clearProxyOverride(directExecutor) {
                cleared.countDown()
            }
            cleared.await(PROXY_CLEAR_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to clear WebView proxy override", e)
        }
    }

    private fun drainWaitersLocked(): List<(Result<Int>) -> Unit> {
        if (startWaiters.isEmpty()) return emptyList()
        val waiters = startWaiters.toList()
        startWaiters.clear()
        return waiters
    }

    private fun deliver(waiters: List<(Result<Int>) -> Unit>, result: Result<Int>) {
        if (waiters.isEmpty()) return
        mainHandler.post {
            for (waiter in waiters) {
                waiter(result)
            }
        }
    }
}
