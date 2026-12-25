package com.neonflix.app.webview

import android.os.Message
import android.view.View
import android.webkit.WebChromeClient
import android.webkit.WebView

class WebChromeHandler(
    private val onShowFullscreen: (View) -> Unit,
    private val onHideFullscreen: () -> Unit
) : WebChromeClient() {

    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    val isFullscreen: Boolean
        get() = customView != null

    /**
     * Blocks all new-window requests from target="_blank", target="_new", and window.open().
     * Keeping multiple-window support enabled ensures WebView does not fall back to loading
     * these requests in the current WebView; returning false cancels them.
     */
    override fun onCreateWindow(
        view: WebView,
        isDialog: Boolean,
        isUserGesture: Boolean,
        resultMsg: Message
    ): Boolean = false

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
