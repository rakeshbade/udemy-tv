package com.udemytv.app

import org.junit.Assert.assertEquals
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
    fun footerCleanupAlwaysRemovesFooterAndUsesEs5Syntax() {
        val footerJs = PageCleanupScript.buildFooterCleanupJs()
        assertTrue(footerJs.contains("footer"))
        assertTrue(footerJs.contains("display: none !important"))
        assertTrue(footerJs.contains("__udemyTvFooterObserver"))
        assertTrue(footerJs.contains("MutationObserver"))
        assertFalse(footerJs.contains("onetrust"))
        assertFalse(footerJs.contains("gtag"))
        assertFalse(footerJs.contains("?."))
        assertFalse(footerJs.contains("??"))
        assertFalse(footerJs.contains(".inert"))
    }

    @Test
    fun scriptBlockerTargetsTrackingAndConsentWidgetsWithEs5Syntax() {
        val blockerJs = PageCleanupScript.buildScriptBlockerJs()
        assertTrue(blockerJs.contains("onetrust"))
        assertTrue(blockerJs.contains("gtag"))
        assertTrue(blockerJs.contains("__udemyTvBlockerObserver"))
        assertTrue(blockerJs.contains("MutationObserver"))
        assertFalse(blockerJs.contains("footer"))
        assertFalse(blockerJs.contains("?."))
        assertFalse(blockerJs.contains("??"))
    }

    @Test
    fun cleanupJsCombinesFooterAndScriptBlockerWithEs5Syntax() {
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
        val fit960 = PageCleanupScript.buildViewportScaleJs(true, 960f)
        assertTrue(fit960.contains("width=1280"))
        assertTrue(fit960.contains("initial-scale=0.7500"))
        assertTrue(fit960.contains("maximum-scale=0.7500"))
        val fit640 = PageCleanupScript.buildViewportScaleJs(true, 640f)
        assertTrue(fit640.contains("initial-scale=0.5000"))
        assertTrue(PageCleanupScript.buildViewportScaleJs(false).contains("width=device-width"))
        assertTrue(PageCleanupScript.buildScrollAtPointJs(100f, 200f, 120, 1920, 1080).contains("scrollBy"))
        val fsJs = PageCleanupScript.buildFullscreenTargetJs()
        assertTrue(fsJs.contains("fullscreen"))
        assertTrue(fsJs.contains("btn:"))
        assertFalse(fsJs.contains("?."))
        assertFalse(fsJs.contains("??"))
        val autoPlayJs = PageCleanupScript.buildAutoPlayVideoJs()
        assertTrue(autoPlayJs.contains("v.play()"))
        assertFalse(autoPlayJs.contains("?."))
        assertFalse(autoPlayJs.contains("??"))
    }

    @Test
    fun desktopScaleClampsBoundsAndFallsBackForInvalidWidth() {
        assertEquals(0.75f, PageCleanupScript.computeDesktopScale(0f), 0.0001f)
        assertEquals(0.35f, PageCleanupScript.computeDesktopScale(200f), 0.0001f)
        assertEquals(1.5f, PageCleanupScript.computeDesktopScale(3000f), 0.0001f)
    }
}
