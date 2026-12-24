package com.neonflix.app.webview

import android.graphics.Bitmap
import android.os.Message
import android.view.View
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient

class WebChromeHandler(
    private val navigationPolicy: NavigationPolicy,
    private val onShowFullscreen: (View) -> Unit,
    private val onHideFullscreen: () -> Unit
) : WebChromeClient() {

    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    val isFullscreen: Boolean
        get() = customView != null

    override fun onCreateWindow(
        view: WebView,
        isDialog: Boolean,
        isUserGesture: Boolean,
        resultMsg: Message
    ): Boolean {
        if (navigationPolicy.newWindowBehavior == NavigationPolicy.NewWindowBehavior.BLOCK) {
            return false
        }

        val popup = WebView(view.context)
        var handled = false

        fun finishWithUrl(url: String?) {
            if (handled) return
            handled = true
            val target = navigationPolicy.resolveNewWindowUrl(url)
            if (target != null) {
                view.loadUrl(target)
            }
            view.post { popup.destroy() }
        }

        popup.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                v: WebView,
                request: WebResourceRequest
            ): Boolean {
                finishWithUrl(request.url.toString())
                return true
            }

            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(v: WebView, url: String): Boolean {
                finishWithUrl(url)
                return true
            }

            override fun onPageStarted(v: WebView, url: String, favicon: Bitmap?) {
                if (!url.isNullOrBlank() && url != "about:blank") {
                    finishWithUrl(url)
                }
            }
        }

        val transport = resultMsg.obj as? WebView.WebViewTransport
        if (transport == null) {
            popup.destroy()
            return false
        }
        transport.webView = popup
        resultMsg.sendToTarget()
        return true
    }

    override fun onShowCustomView(view: View, callback: WebChromeClient.CustomViewCallback) {
        if (customView != null) {
            callback.onCustomViewHidden()
            return
        }
        customView = view
        customViewCallback = callback
        onShowFullscreen(view)
    }

    override fun onHideCustomView() {
        val callback = customViewCallback ?: return
        customView = null
        customViewCallback = null
        callback.onCustomViewHidden()
        onHideFullscreen()
    }

    /**
     * Exits fullscreen if active. Returns true when fullscreen was active.
     */
    fun exitFullscreen(): Boolean {
        val callback = customViewCallback ?: return false
        customView = null
        customViewCallback = null
        callback.onCustomViewHidden()
        onHideFullscreen()
        return true
    }
}
