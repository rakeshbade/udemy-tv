package com.udemytv.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageCleanupScriptTest {

    @Test
    fun cleanupTargetsOnlyUdemyDomains() {
        assertTrue(PageCleanupScript.shouldInjectCleanup("https://roku.udemy.com/organization/home/"))
        assertTrue(PageCleanupScript.shouldInjectCleanup("https://www.udemy.com/organization/global-login/"))
        assertTrue(PageCleanupScript.shouldInjectCleanup("https://udemy.com/course/foo/"))

        assertFalse(PageCleanupScript.shouldInjectCleanup("https://roku.okta.com/login/"))
        assertFalse(PageCleanupScript.shouldInjectCleanup("https://login.microsoftonline.com/"))
        assertFalse(PageCleanupScript.shouldInjectCleanup("https://accounts.google.com/"))
        assertFalse(PageCleanupScript.shouldInjectCleanup(null))
    }

    @Test
    fun cleanupJsRemovesFooterAndUsesEs5Syntax() {
        val js = PageCleanupScript.buildCleanupJs()
        assertTrue(js.contains("footer"))
        assertTrue(js.contains("display: none !important"))
        assertTrue(js.contains("onetrust"))
        assertTrue(js.contains("MutationObserver"))
        // Keep ES5 compatibility for older Fire Stick WebViews
        assertFalse(js.contains("?."))
        assertFalse(js.contains("??"))
        assertFalse(js.contains(".inert"))
    }

    @Test
    fun mediaAndViewportScriptsCoverExpectedActions() {
        assertTrue(PageCleanupScript.buildMediaKeyJs("play_pause").contains("v.paused"))
        assertTrue(PageCleanupScript.buildMediaKeyJs("ff").contains("+ 10"))
        assertTrue(PageCleanupScript.buildMediaKeyJs("rw").contains("- 10"))
        assertTrue(PageCleanupScript.buildViewportScaleJs(true).contains("width=1280"))
        assertTrue(PageCleanupScript.buildViewportScaleJs(false).contains("width=device-width"))
        assertTrue(PageCleanupScript.buildScrollAtPointJs(100f, 200f, 120).contains("scrollBy"))
    }
}
