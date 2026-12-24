package com.neonflix.app

import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.webkit.CookieManager
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import com.neonflix.app.databinding.ActivityMainBinding
import com.neonflix.app.network.ConnectivityMonitor
import com.neonflix.app.proxy.LocalProxyManager
import com.neonflix.app.ui.ConnectionErrorScreen
import com.neonflix.app.ui.NeonFlixTheme
import com.neonflix.app.ui.OfflineScreen
import com.neonflix.app.webview.NavigationPolicy
import com.neonflix.app.webview.WebChromeHandler
import com.neonflix.app.webview.WebViewClientHandler
import com.neonflix.app.webview.WebsiteThemeBridge

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var connectivityMonitor: ConnectivityMonitor
    private lateinit var offlineScreen: OfflineScreen
    private lateinit var connectionErrorScreen: ConnectionErrorScreen
    private lateinit var webChromeHandler: WebChromeHandler
    private lateinit var websiteThemeBridge: WebsiteThemeBridge

    private val navigationPolicy = NavigationPolicy()

    private var pendingUrl: String = NeonFlixConfig.WEBSITE_URL
    private var hasLoadedWebsite = false
    private var proxyRequested = false
    private var webViewPaused = false
    private var webViewDestroyed = false
    private var fullscreenActive = false
    private var errorState: ErrorState = ErrorState.NONE
    private var websiteThemeColor: Int = Color.BLACK
    private var websiteIsDark: Boolean = true
    @Volatile
    private var splashReady = false

    private enum class ErrorState {
        NONE,
        OFFLINE,
        CONNECTION,
        PROXY
    }

    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (fullscreenActive && webChromeHandler.exitFullscreen()) {
                return
            }
            if (errorState != ErrorState.NONE) {
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
                return
            }
            if (binding.webView.canGoBack()) {
                binding.webView.goBack()
                return
            }
            isEnabled = false
            onBackPressedDispatcher.onBackPressed()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen().setKeepOnScreenCondition { !splashReady }
        super.onCreate(savedInstanceState)
        NeonFlixTheme.enableEdgeToEdge(this)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        pendingUrl = savedInstanceState?.getString(KEY_CURRENT_URL) ?: NeonFlixConfig.WEBSITE_URL
        connectivityMonitor = ConnectivityMonitor(this)
        offlineScreen = OfflineScreen(findViewById<View>(R.id.offlineScreen))
        connectionErrorScreen = ConnectionErrorScreen(findViewById<View>(R.id.connectionErrorScreen))
        offlineScreen.setOnRetryClickListener { onRetryClicked() }
        connectionErrorScreen.setOnRetryClickListener { onRetryClicked() }

        applyInsets()
        configureWebView()
        configureSwipeRefresh()

        // Keep the WebView paused until the filtering proxy has been applied.
        webViewPaused = false
        pauseWebView()

        onBackPressedDispatcher.addCallback(this, backCallback)
        backCallback.isEnabled = true
        applyWebsiteTheme()
    }

    override fun onStart() {
        super.onStart()
        proxyRequested = true
        connectivityMonitor.start { available -> onConnectivityChanged(available) }

        if (!ConnectivityMonitor.hasInternetAccess(this)) {
            showOfflineScreen()
            return
        }

        val hadError = errorState != ErrorState.NONE
        startProxyAndLoad(reloadWebsite = hadError || !hasLoadedWebsite)
    }

    override fun onStop() {
        pauseWebView()
        CookieManager.getInstance().flush()
        connectivityMonitor.stop()
        proxyRequested = false
        LocalProxyManager.stop()
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (::binding.isInitialized) {
            outState.putString(KEY_CURRENT_URL, currentWebsiteUrl())
        }
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        proxyRequested = false
        connectivityMonitor.stop()
        LocalProxyManager.stop()
        CookieManager.getInstance().flush()

        if (fullscreenActive) {
            webChromeHandler.exitFullscreen()
        }
        if (!webViewDestroyed) {
            webViewDestroyed = true
            binding.webView.stopLoading()
            (binding.webView.parent as? ViewGroup)?.removeView(binding.webView)
            binding.webView.destroy()
        }
        super.onDestroy()
    }

    private fun applyInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.swipeRefresh) { view, insets ->
            val systemBars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(
                systemBars.left,
                systemBars.top,
                systemBars.right,
                maxOf(systemBars.bottom, ime.bottom)
            )
            insets
        }
    }

    private fun configureWebView() {
        websiteThemeBridge = WebsiteThemeBridge { color, isDark ->
            onWebsiteThemeChanged(color, isDark)
        }
        websiteThemeBridge.attach(binding.webView)

        val client = WebViewClientHandler(
            navigationPolicy = navigationPolicy,
            onPageStarted = { url ->
                if (isHttpUrl(url)) pendingUrl = url
            },
            onPageFinished = {
                binding.swipeRefresh.isRefreshing = false
            },
            onMainFrameError = { _, _ -> handleMainFrameError() },
            onSyncTheme = { view -> websiteThemeBridge.sync(view) }
        )
        webChromeHandler = WebChromeHandler(
            navigationPolicy = navigationPolicy,
            onShowFullscreen = { view -> enterFullscreen(view) },
            onHideFullscreen = { exitFullscreen() }
        )
        binding.webView.webViewClient = client
        binding.webView.webChromeClient = webChromeHandler
    }

    private fun configureSwipeRefresh() {
        binding.swipeRefresh.setColorSchemeResources(R.color.neonflix_blue)
        binding.swipeRefresh.setProgressBackgroundColorSchemeResource(R.color.neonflix_surface)
        binding.swipeRefresh.setOnRefreshListener {
            if (!hasLoadedWebsite || webViewPaused || webChromeHandler.isFullscreen ||
                errorState != ErrorState.NONE
            ) {
                binding.swipeRefresh.isRefreshing = false
            } else {
                binding.swipeRefresh.isRefreshing = true
                binding.webView.reload()
            }
        }
    }

    private fun startProxyAndLoad(reloadWebsite: Boolean) {
        proxyRequested = true
        LocalProxyManager.start { result ->
            if (!proxyRequested || isFinishing || isDestroyed) return@start
            result.onSuccess {
                markContentReady()
                hideErrorScreens()
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    resumeWebView()
                }
                if (reloadWebsite || !hasLoadedWebsite) {
                    loadWebsite()
                }
            }.onFailure { error ->
                Log.e(TAG, "Filtering proxy failed to start", error)
                showConnectionErrorScreen(proxyError = true)
            }
        }
    }

    private fun loadWebsite() {
        hasLoadedWebsite = true
        binding.webView.loadUrl(pendingUrl)
    }

    private fun markContentReady() {
        splashReady = true
    }

    private fun onRetryClicked() {
        if (isFinishing || isDestroyed) return
        if (!ConnectivityMonitor.hasInternetAccess(this)) {
            showOfflineScreen()
            return
        }
        startProxyAndLoad(reloadWebsite = true)
    }

    private fun onConnectivityChanged(available: Boolean) {
        if (isFinishing || isDestroyed) return
        if (!available) {
            showOfflineScreen()
            return
        }
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
            (errorState == ErrorState.OFFLINE || errorState == ErrorState.CONNECTION)
        ) {
            startProxyAndLoad(reloadWebsite = true)
        }
    }

    private fun handleMainFrameError() {
        binding.swipeRefresh.isRefreshing = false
        if (isFinishing || isDestroyed) return
        if (!ConnectivityMonitor.hasInternetAccess(this)) {
            showOfflineScreen()
        } else {
            showConnectionErrorScreen(proxyError = false)
        }
    }

    private fun showOfflineScreen() {
        if (fullscreenActive) webChromeHandler.exitFullscreen()
        pendingUrl = currentWebsiteUrl()
        pauseWebView()
        markContentReady()
        binding.swipeRefresh.isRefreshing = false
        errorState = ErrorState.OFFLINE
        applyNativeErrorTheme()
        offlineScreen.root.visibility = View.VISIBLE
        connectionErrorScreen.root.visibility = View.GONE
    }

    private fun showConnectionErrorScreen(proxyError: Boolean) {
        if (fullscreenActive) webChromeHandler.exitFullscreen()
        pendingUrl = currentWebsiteUrl()
        pauseWebView()
        markContentReady()
        binding.swipeRefresh.isRefreshing = false
        errorState = if (proxyError) ErrorState.PROXY else ErrorState.CONNECTION
        applyNativeErrorTheme()
        if (proxyError) {
            connectionErrorScreen.showProxyFailure()
        } else {
            connectionErrorScreen.showUnableToConnect()
        }
        offlineScreen.root.visibility = View.GONE
        connectionErrorScreen.root.visibility = View.VISIBLE
    }

    private fun hideErrorScreens() {
        offlineScreen.root.visibility = View.GONE
        connectionErrorScreen.root.visibility = View.GONE
        errorState = ErrorState.NONE
        if (!fullscreenActive) applyWebsiteTheme()
    }

    private fun pauseWebView() {
        if (!webViewPaused && !webViewDestroyed) {
            binding.webView.onPause()
            webViewPaused = true
        }
    }

    private fun resumeWebView() {
        if (webViewPaused && !webViewDestroyed) {
            binding.webView.onResume()
            webViewPaused = false
        }
    }

    private fun onWebsiteThemeChanged(themeColor: String, isDark: Boolean) {
        if (isFinishing || isDestroyed) return
        websiteIsDark = isDark
        websiteThemeColor = NeonFlixTheme.parseThemeColor(themeColor)
            ?: if (isDark) Color.BLACK else Color.parseColor("#F5F5F7")
        if (!fullscreenActive && errorState == ErrorState.NONE) {
            applyWebsiteTheme()
        }
    }

    private fun applyWebsiteTheme() {
        NeonFlixTheme.applySystemBars(this, websiteThemeColor, websiteIsDark)
    }

    private fun applyNativeErrorTheme() {
        val background = ContextCompat.getColor(this, R.color.neonflix_background)
        NeonFlixTheme.applySystemBars(this, background, isDark = true)
    }

    private fun enterFullscreen(view: View) {
        if (fullscreenActive) return
        fullscreenActive = true
        (view.parent as? ViewGroup)?.removeView(view)
        view.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        binding.fullscreenContainer.removeAllViews()
        binding.fullscreenContainer.addView(view)
        binding.fullscreenContainer.visibility = View.VISIBLE
        binding.fullscreenContainer.bringToFront()
        binding.swipeRefresh.isEnabled = false
        binding.swipeRefresh.visibility = View.INVISIBLE
        binding.root.setBackgroundColor(Color.BLACK)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()
    }

    private fun exitFullscreen() {
        if (!fullscreenActive) return
        fullscreenActive = false
        binding.fullscreenContainer.removeAllViews()
        binding.fullscreenContainer.visibility = View.GONE
        binding.swipeRefresh.visibility = View.VISIBLE
        binding.swipeRefresh.isEnabled = true
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.show(WindowInsetsCompat.Type.systemBars())
        if (errorState == ErrorState.NONE) {
            applyWebsiteTheme()
        } else {
            applyNativeErrorTheme()
        }
    }

    private fun hideSystemBars() {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun currentWebsiteUrl(): String {
        val current = binding.webView.url
        return if (current != null && isHttpUrl(current)) current else pendingUrl
    }

    private fun isHttpUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        return url.startsWith("https://", ignoreCase = true) ||
            url.startsWith("http://", ignoreCase = true)
    }

    private companion object {
        const val TAG = "MainActivity"
        const val KEY_CURRENT_URL = "current_url"
    }
}
