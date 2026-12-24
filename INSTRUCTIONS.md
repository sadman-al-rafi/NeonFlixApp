NeonFlix Android — Project Instructions

1. Project Overview

Build a native Android application named NeonFlix that acts as a lightweight, polished WebView wrapper for the existing NeonFlix website.

The website is the primary application. Do not rebuild its functionality natively.

Preferred technology:

- Kotlin
- Android Studio / Gradle
- AndroidX
- AndroidX WebKit
- Native Android WebView
- Material 3 components where appropriate

Keep the Android project independent of the website's source code.

2. Ask for Required Information

Before implementing the website integration, ask me for:

1. The hosted NeonFlix website URL.
2. Any additional configuration genuinely required for the Android implementation.

App logo:

- Do not generate, invent, or use a temporary logo as the final app icon.
- When reaching the launcher icon and splash-screen implementation stage, explicitly ask me to provide the NeonFlix logo/icon file.
- Accept a suitable image file and generate the required Android launcher icon assets from it.
- Do not block unrelated development while waiting for the logo.
- Use a temporary neutral placeholder during development if necessary.

3. Local Ad-Blocking Proxy

The application must automatically start a local filtering proxy when it launches.

Requirements

- Use AdGuard DNS: "dns.adguard-dns.com".
- No DNS provider selection or configuration interface is needed.
- The proxy must run locally and bind exclusively to "127.0.0.1".
- Configure the NeonFlix WebView to use this proxy.
- Stop the proxy when the application is shutting down.
- Do not expose the proxy to the LAN or public internet.
- Do not decrypt, intercept, or MITM HTTPS connections.
- Support HTTPS through HTTP CONNECT tunnelling.
- Apply domain filtering using AdGuard DNS filtering.
- Avoid blocking legitimate website, player, subtitle, and streaming resources unnecessarily.

Technical considerations

- Investigate AndroidX WebKit "ProxyController" and its compatibility with supported Android System WebView versions.
- Verify that WebView traffic actually uses the local proxy.
- The proxy must perform hostname resolution through the AdGuard filtering resolver, not accidentally bypass filtering through ordinary system DNS.
- Do not assume that simply configuring a DNS address automatically filters proxy traffic.
- Do not silently fall back to an unfiltered connection if the proxy fails.
- Show a clear error if the filtering proxy cannot start.
- Handle proxy startup and shutdown cleanly, including activity recreation and process lifecycle considerations.

DNS filtering cannot reliably remove same-domain advertisements or advertisements embedded directly into media streams. Do not promise complete ad removal.

4. WebView and Fullscreen Experience

Load the hosted NeonFlix website inside a native Android WebView.

Requirements

- Fullscreen app experience without browser address bars or browser controls.
- Use edge-to-edge layout.
- Blend the Android status bar with the website's dark/light appearance.
- Apply appropriate system-bar insets so content does not overlap the status bar, navigation area, or camera cutout.
- Support Android back navigation:
  - Navigate backward in WebView history when possible.
  - Otherwise follow normal Android back behavior.
- Enable JavaScript.
- Enable DOM storage.
- Preserve normal website navigation and functionality.
- Handle WebView lifecycle correctly.

Theme

NeonFlix uses a premium, minimal design:

- Dark backgrounds.
- Royal-blue accent.
- No neon glow effects.
- No unnecessary decorative elements.

Keep the native app visually consistent with the website.

5. Persistent Website Data

NeonFlix stores the user's collection locally, so website data must survive application restarts.

Requirements:

- Enable persistent cookies.
- Enable DOM storage.
- Preserve localStorage.
- Preserve IndexedDB.
- Preserve other necessary website storage.
- Preserve cookies and website data between sessions.
- Do not clear cache, cookies, or application website data during normal shutdown.
- Do not clear website data during application updates.

Third-party cookies should be enabled where required for legitimate embedded media playback.

6. New-Tab and Redirect Handling

Implement a simple default navigation policy.

- Normal same-tab links should open in the existing WebView.
- Links with "target="_blank"" or "target="_new"" should not create another WebView or browser window by default.
- Handle JavaScript "window.open()" consistently.
- Do not allow unwanted external browser windows to appear.
- Keep the implementation modular so an optional setting to change this behavior can be added later.

Do not break legitimate same-tab redirects or media playback navigation.

7. Pull-to-Refresh

Implement native swipe-down-to-refresh functionality.

Requirements:

- Use an appropriate Android refresh container.
- Pulling down should reload the current WebView page.
- Show a refresh indicator during loading.
- Hide the indicator when loading completes or fails.
- Do not interfere with ordinary WebView scrolling.
- Avoid interfering with fullscreen video playback and media controls.

8. Custom No Internet Screen

Never show the default WebView internet error page to the user.

On application startup

- Check network connectivity before attempting to load NeonFlix.
- If internet access is unavailable, show a custom native No Internet screen.

No Internet screen design

Use the NeonFlix visual identity:

- Dark background.
- Royal-blue accent.
- Simple offline icon.
- Heading: No Internet Connection
- Message: "Please check your internet connection and try again."
- Button: Retry

Retry behavior

- Retry should check connectivity again.
- If internet becomes available, automatically load the NeonFlix website.
- Do not require the user to restart the app.

Connectivity monitoring

- Use Android "ConnectivityManager".
- Use "NetworkCallback" to observe connectivity changes.
- Do not rely only on Wi-Fi/mobile-data enabled status.
- Validate actual internet access because a connected network does not necessarily mean internet access.

Connection lost during browsing

- If internet connectivity disappears while browsing, show the custom No Internet screen.
- Preserve all existing WebView data and cookies.
- When connectivity returns, let the user retry or provide a sensible automatic recovery behavior.

Distinguish server errors

Do not confuse these situations:

1. No Internet Connection: The device has no usable internet connection.
2. Unable to Connect: Internet is available, but the NeonFlix website cannot be reached.

For the second case, show a separate native screen:

- Heading: Unable to Connect
- Message: "NeonFlix could not be reached. Please try again."
- Retry button.

Do not expose raw WebView error pages or technical error messages to users.

9. Media Playback Compatibility

NeonFlix uses external embedded media providers.

The WebView must support legitimate playback requirements:

- JavaScript.
- Appropriate third-party cookies.
- Media playback without unnecessary restrictions.
- Fullscreen video.
- Required popup/navigation behavior according to provider documentation.
- Proper handling of WebChromeClient fullscreen callbacks.
- Appropriate media permissions where needed.

Do not apply arbitrary iframe or WebView restrictions that break legitimate media embeds.

Do not disable security protections indiscriminately. Grant only the capabilities needed for documented playback behavior.

Test playback with the actual NeonFlix website and its supported providers.

10. Error Handling and App Lifecycle

- Handle proxy startup failures.
- Handle WebView initialization failures.
- Handle connectivity changes.
- Handle website loading failures.
- Handle activity recreation and configuration changes.
- Avoid starting multiple proxy instances.
- Avoid leaking WebView, network callback, or service resources.
- Ensure shutdown is safe and does not destroy persistent website data.
- Do not silently bypass the filtering proxy.

The proxy lifecycle must be coordinated with the WebView lifecycle. Avoid stopping it while the WebView is still expected to use it.

11. Suggested Project Structure

Keep the code modular. Suggested structure:

- "MainActivity.kt" — main activity and lifecycle.
- "webview/NeonFlixWebView.kt" — WebView configuration.
- "webview/WebViewClientHandler.kt" — navigation and loading errors.
- "webview/WebChromeHandler.kt" — fullscreen and browser chrome handling.
- "proxy/LocalProxyManager.kt" — proxy lifecycle.
- "proxy/FilteringProxyServer.kt" — local HTTP proxy implementation.
- "network/ConnectivityMonitor.kt" — internet connectivity monitoring.
- "ui/OfflineScreen.kt" — No Internet screen.
- "ui/ConnectionErrorScreen.kt" — website connection error screen.
- "ui/Theme.kt" — native theme.
- "ui/RefreshContainer.kt" — pull-to-refresh integration.

You may adjust this structure if a better architecture is justified.

12. Development and Testing

Implement in small, verifiable milestones.

Milestone 1 — Project foundation

- Initialize native Kotlin Android project.
- Configure Gradle and dependencies.
- Create the basic activity and theme.
- Ask me for the hosted NeonFlix website URL.

Milestone 2 — WebView integration

- Load NeonFlix in fullscreen.
- Configure JavaScript and persistent storage.
- Implement same-tab navigation.
- Implement Android back navigation.
- Verify the website works correctly.

Milestone 3 — Native navigation experience

- Implement pull-to-refresh.
- Implement fullscreen media playback.
- Handle "_blank", "_new", and "window.open()" behavior.

Milestone 4 — Local filtering proxy

- Implement the local proxy.
- Integrate AdGuard DNS filtering.
- Configure WebView proxy routing.
- Verify HTTPS CONNECT behavior.
- Test that legitimate playback resources continue working.
- Test startup failures and shutdown.

Milestone 5 — Connectivity and error screens

- Implement connectivity monitoring.
- Implement the No Internet screen.
- Implement the Unable to Connect screen.
- Implement retry and recovery behavior.

Milestone 6 — Branding

- Ask me for the NeonFlix logo/icon file.
- Generate launcher icon assets.
- Implement the splash screen.
- Apply the final branding.

Milestone 7 — Final testing

Test:

- Fresh installation.
- Normal startup.
- App restart and cookie persistence.
- My List persistence.
- Offline startup.
- Internet loss during browsing.
- Internet recovery.
- Website server unavailable.
- Proxy startup failure.
- Ad-filtering behavior.
- Movie and TV playback.
- Fullscreen playback.
- Pull-to-refresh.
- Back navigation.
- Android activity recreation.
- App shutdown and restart.

13. Important Development Rules

1. Do not invent the NeonFlix website URL or backend configuration.
2. Ask me when required information is missing.
3. Do not build a separate native media player.
4. Do not rebuild the website's existing features.
5. Do not remove persistent WebView data.
6. Do not expose the local proxy outside the device.
7. Do not silently disable ad filtering.
8. Do not sacrifice legitimate media playback for aggressive ad blocking.
9. Do not use a temporary logo as the final app icon.
10. Do not start unnecessary CI workflows or emulator builds without my approval.
11. Explain important technical limitations before choosing a workaround.
12. Build and test incrementally. Do not claim a milestone is complete without verifying it.

Final objective: A lightweight, reliable native Android application that feels like an actual NeonFlix app while keeping the website's existing functionality, local collections, media playback, and persistent user data intact.
