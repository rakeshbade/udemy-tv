package com.udemytv.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationPolicyTest {

    @Test
    fun classifiesWebAndCustomSchemesProperly() {
        assertEquals(
            NavigationPolicy.UrlAction.LOAD_IN_WEBVIEW,
            NavigationPolicy.classifyUrl("https://roku.udemy.com/organization/home/")
        )
        assertEquals(
            NavigationPolicy.UrlAction.LOAD_IN_WEBVIEW,
            NavigationPolicy.classifyUrl("https://www.udemy.com/organization/global-login/")
        )
        assertEquals(
            NavigationPolicy.UrlAction.IGNORE_CUSTOM_SCHEME,
            NavigationPolicy.classifyUrl("udemy://course/1234")
        )
        assertEquals(
            NavigationPolicy.UrlAction.IGNORE_CUSTOM_SCHEME,
            NavigationPolicy.classifyUrl("intent://open#Intent;end")
        )
        assertEquals(
            NavigationPolicy.UrlAction.IGNORE_CUSTOM_SCHEME,
            NavigationPolicy.classifyUrl(null)
        )
    }

    @Test
    fun protectedMediaGrantedOnlyForUdemyOrigins() {
        assertTrue(NavigationPolicy.isAllowedProtectedMediaOrigin("https://roku.udemy.com"))
        assertTrue(NavigationPolicy.isAllowedProtectedMediaOrigin("https://www.udemy.com"))
        assertTrue(NavigationPolicy.isAllowedProtectedMediaOrigin("https://v.udemycdn.com"))
        assertFalse(NavigationPolicy.isAllowedProtectedMediaOrigin("https://evil-udemy.com"))
        assertFalse(NavigationPolicy.isAllowedProtectedMediaOrigin("https://okta.com"))
        assertFalse(NavigationPolicy.isAllowedProtectedMediaOrigin(null))
    }

    @Test
    fun dpadPlayerControlsActivateOnlyInFullscreen() {
        assertEquals(null, NavigationPolicy.resolveDpadPlayerAction(NavigationPolicy.DpadKey.LEFT, false))
        assertEquals(null, NavigationPolicy.resolveDpadPlayerAction(NavigationPolicy.DpadKey.RIGHT, false))
        assertEquals(null, NavigationPolicy.resolveDpadPlayerAction(NavigationPolicy.DpadKey.CENTER, false))
        assertEquals(null, NavigationPolicy.resolveDpadPlayerAction(NavigationPolicy.DpadKey.OTHER, false))

        assertEquals("rw", NavigationPolicy.resolveDpadPlayerAction(NavigationPolicy.DpadKey.LEFT, true))
        assertEquals("ff", NavigationPolicy.resolveDpadPlayerAction(NavigationPolicy.DpadKey.RIGHT, true))
        assertEquals("play_pause", NavigationPolicy.resolveDpadPlayerAction(NavigationPolicy.DpadKey.CENTER, true))
        assertEquals(null, NavigationPolicy.resolveDpadPlayerAction(NavigationPolicy.DpadKey.OTHER, true))
    }
}
