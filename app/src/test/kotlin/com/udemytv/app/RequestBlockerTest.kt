package com.udemytv.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RequestBlockerTest {

    @Test
    fun blocksThirdPartyAnalyticsAndAdsOnSubresources() {
        assertTrue(RequestBlocker.shouldBlock("https://www.google-analytics.com/analytics.js", false))
        assertTrue(RequestBlocker.shouldBlock("https://www.googletagmanager.com/gtm.js?id=GTM-123", false))
        assertTrue(RequestBlocker.shouldBlock("https://cdn.segment.com/analytics.js/v1/abc/analytics.min.js", false))
        assertTrue(RequestBlocker.shouldBlock("https://static.hotjar.com/c/hotjar-123.js", false))
        assertTrue(RequestBlocker.shouldBlock("https://cdn.cookielaw.org/scripttemplates/otSDKStub.js", false))
        assertTrue(RequestBlocker.shouldBlock("https://connect.facebook.net/en_US/fbevents.js", false))
        assertTrue(RequestBlocker.shouldBlock("https://www.facebook.com/tr/?id=123", false))
        assertTrue(RequestBlocker.shouldBlock("https://static.cloudflareinsights.com/beacon.min.js", false))
    }

    @Test
    fun neverBlocksMainFrameEvenIfHostMatches() {
        assertFalse(RequestBlocker.shouldBlock("https://www.google-analytics.com/some-page", true))
    }

    @Test
    fun preservesUdemyCdnVideoAndSsoProviders() {
        assertFalse(RequestBlocker.shouldBlock("https://roku.udemy.com/organization/home/", false))
        assertFalse(RequestBlocker.shouldBlock("https://www.udemy.com/organization/global-login/", false))
        assertFalse(RequestBlocker.shouldBlock("https://www.udemycdn.com/staticx/udemy/js/webpack/entry.js", false))
        assertFalse(RequestBlocker.shouldBlock("https://roku.okta.com/app/udemy/sso/saml", false))
        assertFalse(RequestBlocker.shouldBlock("https://login.microsoftonline.com/common/oauth2/authorize", false))
        assertFalse(RequestBlocker.shouldBlock("https://challenges.cloudflare.com/turnstile/v0/api.js", false))
        assertFalse(RequestBlocker.shouldBlock("https://d12345.cloudfront.net/video/segment.m4s", false))
    }

    @Test
    fun doesNotFalseMatchSuffixLookalikes() {
        assertFalse(RequestBlocker.shouldBlock("https://not-google-analytics.com/script.js", false))
        assertFalse(RequestBlocker.shouldBlock("https://mysegment.io.example.org/app.js", false))
    }
}
