package com.udemytv.app

import java.net.URI

/**
 * Pure URL routing and permission helpers shared by WebView callbacks and unit tests.
 */
object NavigationPolicy {
    const val ROKU_HOME_URL = "https://roku.udemy.com/organization/home/"
    const val GLOBAL_LOGIN_URL = "https://www.udemy.com/organization/global-login/"

    const val DESKTOP_USER_AGENT =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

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
