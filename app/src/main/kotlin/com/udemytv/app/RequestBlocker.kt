package com.udemytv.app

import java.net.URI

/**
 * Blocks third-party analytics, ad pixels, session replay, RUM, chat widgets, and
 * cookie-consent scripts at the WebView network layer while preserving Udemy, CDNs, and SSO.
 */
object RequestBlocker {

    private val PROTECTED_HOSTS = setOf(
        "udemy.com",
        "udemycdn.com",
        "okta.com",
        "oktacdn.com",
        "microsoftonline.com",
        "msauth.net",
        "msftauth.net",
        "duosecurity.com",
        "onelogin.com",
        "accounts.google.com",
        "challenges.cloudflare.com",
        "cloudfront.net",
        "akamaized.net",
        "fastly.net",
        "vimeocdn.com"
    )

    private val BLOCKED_HOSTS = setOf(
        // Google analytics, tags, ads
        "google-analytics.com",
        "analytics.google.com",
        "googletagmanager.com",
        "googletagservices.com",
        "doubleclick.net",
        "googleadservices.com",
        "googlesyndication.com",
        "adservice.google.com",
        // Product analytics, session replay, A/B experimentation
        "segment.com",
        "segment.io",
        "mixpanel.com",
        "amplitude.com",
        "heapanalytics.com",
        "heap.io",
        "pendo.io",
        "hotjar.com",
        "fullstory.com",
        "clarity.ms",
        "mouseflow.com",
        "logrocket.com",
        "crazyegg.com",
        "optimizely.com",
        "braze.com",
        "branch.io",
        "app.link",
        "appsflyer.com",
        "adjust.com",
        // Social & ad pixels
        "connect.facebook.net",
        "ads.linkedin.com",
        "snap.licdn.com",
        "analytics.tiktok.com",
        "ads-twitter.com",
        "bat.bing.com",
        "criteo.com",
        "taboola.com",
        "outbrain.com",
        "scorecardresearch.com",
        "quantserve.com",
        "adsrvr.org",
        "demdex.net",
        // RUM, error collectors, chat widgets, cookie-consent bloat
        "sentry.io",
        "browser-intake-datadoghq.com",
        "newrelic.com",
        "nr-data.net",
        "bugsnag.com",
        "rollbar.com",
        "intercom.io",
        "intercomcdn.com",
        "zendesk.com",
        "zdassets.com",
        "qualtrics.com",
        "onetrust.com",
        "cookielaw.org",
        "cookiebot.com",
        "trustarc.com",
        "cloudflareinsights.com"
    )

    private val BLOCKED_URL_PREFIXES = listOf(
        "https://www.facebook.com/tr",
        "https://www.google.com/pagead/",
        "https://www.google.com/ccm/"
    )

    fun shouldBlock(url: String?, isMainFrame: Boolean): Boolean {
        if (isMainFrame || url.isNullOrBlank()) return false

        val normalized = url.trim()
        val lower = normalized.lowercase()
        for (prefix in BLOCKED_URL_PREFIXES) {
            if (lower.startsWith(prefix)) return true
        }

        val host = extractHost(normalized) ?: return false
        if (matchesAnyDomain(host, PROTECTED_HOSTS)) return false
        return matchesAnyDomain(host, BLOCKED_HOSTS)
    }

    private fun extractHost(url: String): String? {
        return try {
            URI(url).host?.lowercase()?.trimEnd('.')
        } catch (_: Exception) {
            null
        }
    }

    private fun matchesAnyDomain(host: String, domains: Set<String>): Boolean {
        if (host in domains) return true
        for (domain in domains) {
            if (host.endsWith(".$domain")) return true
        }
        return false
    }
}
