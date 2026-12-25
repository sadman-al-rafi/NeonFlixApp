package com.neonflix.app.webview

import android.net.Uri

/**
 * Central navigation policy for main-frame URLs.
 */
class NavigationPolicy {

    fun isAllowedInApp(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase()
        return scheme == "http" || scheme == "https"
    }

    /**
     * Returns true when WebView should not load the URL itself.
     */
    fun shouldOverrideUrlLoading(uri: Uri): Boolean = !isAllowedInApp(uri)
}
