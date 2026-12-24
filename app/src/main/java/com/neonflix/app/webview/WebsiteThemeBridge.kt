package com.neonflix.app.webview

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView

/**
 * Reports the website's active dark/light theme so native system bars can blend with it.
 */
class WebsiteThemeBridge(
    private val onThemeChanged: (themeColor: String, isDark: Boolean) -> Unit
) {

    private val mainHandler = Handler(Looper.getMainLooper())

    @SuppressLint("JavascriptInterface")
    fun attach(webView: WebView) {
        webView.addJavascriptInterface(this, JS_INTERFACE_NAME)
    }

    fun sync(webView: WebView) {
        webView.evaluateJavascript(OBSERVER_SCRIPT, null)
    }

    @JavascriptInterface
    fun onThemeChanged(themeColor: String?, isDark: Boolean) {
        val safeColor = themeColor.orEmpty().take(16)
        mainHandler.post { onThemeChanged(safeColor, isDark) }
    }

    companion object {
        const val JS_INTERFACE_NAME = "NeonFlixNative"

        private val OBSERVER_SCRIPT = """
            (function() {
              function send() {
                try {
                  var meta = document.querySelector('meta[name="theme-color"]');
                  var color = meta && meta.getAttribute('content') ? meta.getAttribute('content') : '';
                  var root = document.documentElement;
                  var isDark = (root.classList && root.classList.contains('dark')) ||
                    ((root.style && root.style.colorScheme || '').toLowerCase() === 'dark') ||
                    (window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches);
                  if (window.NeonFlixNative && window.NeonFlixNative.onThemeChanged) {
                    window.NeonFlixNative.onThemeChanged(color, !!isDark);
                  }
                } catch (e) {}
              }
              if (!window.__neonflixThemeBridgeInstalled) {
                window.__neonflixThemeBridgeInstalled = true;
                var meta = document.querySelector('meta[name="theme-color"]');
                if (meta && window.MutationObserver) {
                  new MutationObserver(send).observe(meta, { attributes: true, attributeFilter: ['content'] });
                }
                if (window.MutationObserver) {
                  new MutationObserver(send).observe(document.documentElement, {
                    attributes: true,
                    attributeFilter: ['class', 'style']
                  });
                }
                if (window.matchMedia) {
                  var mq = window.matchMedia('(prefers-color-scheme: dark)');
                  if (mq.addEventListener) mq.addEventListener('change', send);
                  else if (mq.addListener) mq.addListener(send);
                }
              }
              send();
            })();
        """.trimIndent()
    }
}
