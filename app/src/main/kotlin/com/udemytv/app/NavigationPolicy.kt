package com.udemytv.app

import java.net.URI

/**
 * Pure URL routing and permission helpers shared by WebView callbacks and unit tests.
 */
object NavigationPolicy {
    const val ROKU_HOME_URL = "https://roku.udemy.com/organization/home/"
    const val GLOBAL_LOGIN_URL = "https://www.udemy.com/organization/global-login/"

    // Chrome on Android tablet: Udemy serves touch-friendly controls (always visible, tap-activated)
    // rather than hover-activated desktop controls that disappear without a real mouse.
    // This fixes flaky play/pause/seek on TV remotes which generate no mousemove events.
    const val DESKTOP_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 13; Pixel Tablet) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.6367.82 Safari/537.36"

    enum class UrlAction {
        LOAD_IN_WEBVIEW,
        IGNORE_CUSTOM_SCHEME
    }

    fun classifyUrl(url: String?): UrlAction {
        if (url.isNullOrBlank()) return UrlAction.IGNORE_CUSTOM_SCHEME
        val lower = url.trim().lowercase()
        return if (
            lower.startsWith("https://") ||
            lower.startsWith("http://") ||
            lower == "about:blank"
        ) {
            UrlAction.LOAD_IN_WEBVIEW
        } else {
            UrlAction.IGNORE_CUSTOM_SCHEME
        }
    }

    fun isUdemyHost(url: String?): Boolean {
        val host = extractHost(url) ?: return false
        return host == "udemy.com" || host.endsWith(".udemy.com")
    }

    enum class DpadKey {
        LEFT,
        RIGHT,
        CENTER,
        OTHER
    }

    /**
     * Returns true when the current URL is a Udemy lecture/course player page.
     */
    fun isLecturePage(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val lower = url.lowercase()
        return isUdemyHost(url) && (
            lower.contains("/learn/lecture/") ||
            lower.contains("/learn/quiz/") ||
            lower.contains("/learn/practice/")
        )
    }

    /**
     * Resolves a D-pad key to a video player action ("rw", "ff", "play_pause") only when
     * the video is in fullscreen mode. Outside fullscreen, returns null so D-pad keys
     * continue to drive the virtual cursor and click targets on the page.
     */
    fun resolveDpadPlayerAction(key: DpadKey, isFullscreen: Boolean): String? {
        if (!isFullscreen) return null
        return when (key) {
            DpadKey.LEFT -> "rw"
            DpadKey.RIGHT -> "ff"
            DpadKey.CENTER -> "play_pause"
            DpadKey.OTHER -> null
        }
    }

    fun isAllowedProtectedMediaOrigin(origin: String?): Boolean {
        val host = extractHost(origin) ?: return false
        return host == "udemy.com" ||
            host.endsWith(".udemy.com") ||
            host == "udemycdn.com" ||
            host.endsWith(".udemycdn.com")
    }

    fun extractHost(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return try {
            URI(url.trim()).host?.lowercase()?.trimEnd('.')
        } catch (_: Exception) {
            null
        }
    }
}
