package com.neonflix.app.webview

import android.net.Uri

/**
 * Central navigation policy so default new-window behavior can be changed later.
 */
class NavigationPolicy(
    val newWindowBehavior: NewWindowBehavior = NewWindowBehavior.OPEN_IN_SAME_TAB
) {

    enum class NewWindowBehavior {
        OPEN_IN_SAME_TAB,
        BLOCK
    }

    fun isAllowedInApp(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase()
        return scheme == "http" || scheme == "https"
    }

    /**
     * Returns true when WebView should not load the URL itself.
     */
    fun shouldOverrideUrlLoading(uri: Uri): Boolean = !isAllowedInApp(uri)

    /**
     * Resolves a target=_blank / window.open() URL to a same-tab URL, or null to block it.
     */
    fun resolveNewWindowUrl(url: String?): String? {
        if (newWindowBehavior != NewWindowBehavior.OPEN_IN_SAME_TAB) return null
        if (url.isNullOrBlank()) return null
        val uri = Uri.parse(url)
        return if (isAllowedInApp(uri)) url else null
    }
}
