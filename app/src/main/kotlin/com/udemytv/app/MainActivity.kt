package com.udemytv.app

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.ByteArrayInputStream

/**
 * TV-optimized single-activity WebView shell for Roku Udemy Business & global-login.
 * Avoids direct references to API 23+/30+ framework classes so older Fire OS 5 (API 22)
 * devices verify and launch cleanly without VerifyError/NoClassDefFoundError.
 */
class MainActivity : Activity() {

    private lateinit var rootLayout: FrameLayout
    private lateinit var webView: WebView
    private lateinit var popupContainer: FrameLayout
    private lateinit var fullscreenContainer: FrameLayout
    private lateinit var loadingBar: ProgressBar
    private lateinit var menuPill: TextView
    private lateinit var cursorOverlay: CursorOverlayView

    private var initialized = false
    private var popupWebView: WebView? = null
    private var customVideoView: View? = null
    private var customVideoCallback: WebChromeClient.CustomViewCallback? = null

    private var cleanupEnabled = true
    private var desktopFitViewport = true
    private var overscanSafeMargin = true
    private var desktopUserAgent = true
    private var lastBackPressMs = 0L

    private val uiHandler = Handler(Looper.getMainLooper())
    private val hidePillRunnable = Runnable {
        if (initialized) {
            menuPill.animate().alpha(0.18f).setDuration(300L).start()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            val prefs = getPreferences(MODE_PRIVATE)
            cleanupEnabled = prefs.getBoolean("cleanupEnabled", true)
            desktopFitViewport = prefs.getBoolean("desktopFitViewport", true)
            overscanSafeMargin = prefs.getBoolean("overscanSafeMargin", true)
            desktopUserAgent = prefs.getBoolean("desktopUserAgent", true)

            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            enterImmersiveMode()

            buildLayout()
            configureCookies(webView)
            configureWebView(webView, isPopup = false)
            initialized = true

            val startUrl = intent?.dataString?.takeIf {
                NavigationPolicy.classifyUrl(it) == NavigationPolicy.UrlAction.LOAD_IN_WEBVIEW
            } ?: NavigationPolicy.ROKU_HOME_URL

            webView.loadUrl(startUrl)
            schedulePillFade()
        } catch (t: Throwable) {
            Log.e("UdemyTV", "Startup failure", t)
            showStartupError(t)
        }
    }

    override fun onResume() {
        super.onResume()
        if (!initialized) return
        enterImmersiveMode()
        webView.onResume()
        popupWebView?.onResume()
    }

    override fun onPause() {
        super.onPause()
        if (!initialized) return
        cursorOverlay.stopMoving()
        flushCookiesSafely()
        webView.onPause()
        popupWebView?.onPause()
    }

    override fun onDestroy() {
        if (initialized) {
            cursorOverlay.stopMoving()
            destroyWebView(popupWebView)
            destroyWebView(webView)
        }
        uiHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) enterImmersiveMode()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!initialized) return
        applyOverscanPadding()
        rootLayout.post {
            applyPageOptimizations(activeWebView(), activeWebView().url)
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!initialized) return super.dispatchKeyEvent(event)

        val keyCode = event.keyCode
        if (keyCode == KeyEvent.KEYCODE_MENU && event.action == KeyEvent.ACTION_UP) {
            showQuickMenu()
            return true
        }

        if (handleMediaKey(event)) {
            return true
        }

        if (cursorOverlay.cursorEnabled && cursorOverlay.handleKeyEvent(event)) {
            return true
        }

        return super.dispatchKeyEvent(event)
    }

    @Deprecated("Deprecated in API 33, retained for API 21-32 Fire Stick and Android TV compatibility")
    override fun onBackPressed() {
        if (!initialized) {
            super.onBackPressed()
            return
        }

        if (customVideoView != null) {
            exitFullscreenVideo()
            return
        }

        val popup = popupWebView
        if (popup != null) {
            if (popup.canGoBack()) {
                popup.goBack()
            } else {
                closePopupWebView()
            }
            return
        }

        if (webView.canGoBack()) {
            webView.goBack()
            return
        }

        val now = System.currentTimeMillis()
        if (now - lastBackPressMs < 2000L) {
            super.onBackPressed()
        } else {
            lastBackPressMs = now
            Toast.makeText(this, "Press Back again to exit", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showStartupError(error: Throwable) {
        val padding = (24 * resources.displayMetrics.density).toInt()
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
        }
        val text = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            setPadding(padding, padding, padding, padding)
            text = "Udemy TV failed to initialize WebView:\n\n" + Log.getStackTraceString(error)
        }
        scroll.addView(text)
        setContentView(scroll)
    }

    private fun buildLayout() {
        val density = resources.displayMetrics.density

        rootLayout = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }
        applyOverscanPadding()

        webView = WebView(this).apply {
            isFocusable = true
            isFocusableInTouchMode = true
        }

        popupContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
        }

        fullscreenContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
        }

        loadingBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
        }

        menuPill = TextView(this).apply {
            text = "Menu"
            textSize = 12f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.argb(190, 28, 29, 31))
            val padH = (12 * density).toInt()
            val padV = (6 * density).toInt()
            setPadding(padH, padV, padH, padV)
            isFocusable = false
            setOnClickListener { showQuickMenu() }
        }

        cursorOverlay = CursorOverlayView(this).apply {
            tapDispatchViewProvider = { rootLayout }
            focusTargetProvider = { resolveTouchTarget() }
            onCursorActivity = { schedulePillFade() }
            onEdgeScroll = { deltaY, x, y -> scrollActivePage(deltaY, x, y) }
        }

        rootLayout.addView(
            webView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        rootLayout.addView(
            popupContainer,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        rootLayout.addView(
            fullscreenContainer,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        rootLayout.addView(
            loadingBar,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (4 * density).toInt(),
                Gravity.TOP
            )
        )

        val pillParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END
        ).apply {
            val margin = (14 * density).toInt()
            setMargins(margin, margin, margin, margin)
        }
        rootLayout.addView(menuPill, pillParams)
        rootLayout.addView(
            cursorOverlay,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        setContentView(rootLayout)
        webView.requestFocus()
    }

    private fun resolveTouchTarget(): View {
        val fullscreen = customVideoView
        if (fullscreen != null && fullscreenContainer.visibility == View.VISIBLE) {
            return fullscreen
        }
        val popup = popupWebView
        if (popup != null && popupContainer.visibility == View.VISIBLE) {
            return popup
        }
        return webView
    }

    private fun activeWebView(): WebView {
        val popup = popupWebView
        return if (popup != null && popupContainer.visibility == View.VISIBLE) popup else webView
    }

    private fun configureCookies(target: WebView) {
        try {
            val manager = CookieManager.getInstance()
            manager.setAcceptCookie(true)
            manager.setAcceptThirdPartyCookies(target, true)
        } catch (t: Throwable) {
            Log.w("UdemyTV", "Cookie configuration warning", t)
        }
    }

    private fun flushCookiesSafely() {
        try {
            CookieManager.getInstance().flush()
        } catch (_: Throwable) {
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView(target: WebView, isPopup: Boolean) {
        target.setBackgroundColor(Color.BLACK)
        target.setInitialScale(computeInitialScalePercent(target))

        target.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            useWideViewPort = true
            loadWithOverviewMode = true
            textZoom = 100
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            setSupportMultipleWindows(!isPopup)
            javaScriptCanOpenWindowsAutomatically = true
            cacheMode = WebSettings.LOAD_DEFAULT
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            if (desktopUserAgent) {
                userAgentString = NavigationPolicy.DESKTOP_USER_AGENT
            }
        }

        target.webViewClient = createWebViewClient()
        target.webChromeClient = createWebChromeClient(isPopup)
    }

    private fun createWebViewClient(): WebViewClient {
        return object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest
            ): WebResourceResponse? {
                if (!cleanupEnabled) return null
                val url = request.url?.toString()
                return if (RequestBlocker.shouldBlock(url, request.isForMainFrame)) {
                    WebResourceResponse(
                        "application/javascript",
                        "utf-8",
                        ByteArrayInputStream(ByteArray(0))
                    )
                } else {
                    null
                }
            }

            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest
            ): Boolean {
                return handleOverrideUrl(request.url?.toString())
            }

            @Deprecated("Retained for API 21-23 Fire Stick compatibility")
            override fun shouldOverrideUrlLoading(view: WebView, url: String?): Boolean {
                return handleOverrideUrl(url)
            }

            override fun onPageFinished(view: WebView, url: String?) {
                super.onPageFinished(view, url)
                loadingBar.visibility = View.GONE
                applyPageOptimizations(view, url)
                flushCookiesSafely()
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                applyPageOptimizations(view, url)
            }

            @Deprecated("Retained for API 21+ Fire Stick compatibility without API 23 WebResourceError")
            override fun onReceivedError(
                view: WebView,
                errorCode: Int,
                description: String?,
                failingUrl: String?
            ) {
                super.onReceivedError(view, errorCode, description, failingUrl)
                val isNetworkFailure = errorCode == ERROR_HOST_LOOKUP ||
                    errorCode == ERROR_CONNECT ||
                    errorCode == ERROR_TIMEOUT
                if (isNetworkFailure) {
                    Toast.makeText(
                        this@MainActivity,
                        "Network error ($errorCode). Press Menu to reload.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun createWebChromeClient(isPopup: Boolean): WebChromeClient {
        return object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (newProgress in 1..99) {
                    loadingBar.visibility = View.VISIBLE
                    loadingBar.progress = newProgress
                } else {
                    loadingBar.visibility = View.GONE
                }
            }

            override fun onPermissionRequest(request: PermissionRequest) {
                runOnUiThread {
                    val hasProtectedMedia = request.resources.contains(
                        PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID
                    )
                    val origin = request.origin?.toString()
                    if (hasProtectedMedia && NavigationPolicy.isAllowedProtectedMediaOrigin(origin)) {
                        request.grant(arrayOf(PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID))
                    } else {
                        request.deny()
                    }
                }
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (view == null) return
                if (customVideoView != null) {
                    callback?.onCustomViewHidden()
                    return
                }
                customVideoView = view
                customVideoCallback = callback
                fullscreenContainer.removeAllViews()
                fullscreenContainer.addView(
                    view,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
                fullscreenContainer.visibility = View.VISIBLE
                enterImmersiveMode()
            }

            override fun onHideCustomView() {
                exitFullscreenVideo()
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: android.os.Message?
            ): Boolean {
                if (isPopup || resultMsg == null) return false
                closePopupWebView()
                val child = WebView(this@MainActivity)
                configureCookies(child)
                configureWebView(child, isPopup = true)
                popupWebView = child
                popupContainer.removeAllViews()
                popupContainer.addView(
                    child,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
                popupContainer.visibility = View.VISIBLE
                val transport = resultMsg.obj as? WebView.WebViewTransport
                if (transport == null) {
                    closePopupWebView()
                    return false
                }
                transport.webView = child
                resultMsg.sendToTarget()
                return true
            }

            override fun onCloseWindow(window: WebView?) {
                if (window == popupWebView) {
                    closePopupWebView()
                }
            }
        }
    }

    private fun handleOverrideUrl(url: String?): Boolean {
        return NavigationPolicy.classifyUrl(url) != NavigationPolicy.UrlAction.LOAD_IN_WEBVIEW
    }

    private fun applyPageOptimizations(target: WebView, url: String?) {
        if (!PageCleanupScript.shouldInjectCleanup(url)) return
        target.setInitialScale(computeInitialScalePercent(target))
        target.evaluateJavascript(
            PageCleanupScript.buildViewportScaleJs(desktopFitViewport, currentViewportWidthDp(target)),
            null
        )
        if (cleanupEnabled) {
            target.evaluateJavascript(PageCleanupScript.buildCleanupJs(), null)
        }
    }

    private fun applyOverscanPadding() {
        val dm = resources.displayMetrics
        val padH = if (overscanSafeMargin) (dm.widthPixels * 0.03f).toInt() else 0
        val padV = if (overscanSafeMargin) (dm.heightPixels * 0.03f).toInt() else 0
        rootLayout.setPadding(padH, padV, padH, padV)
    }

    private fun currentViewportWidthDp(target: WebView): Float {
        val dm = resources.displayMetrics
        val padTotal = if (overscanSafeMargin) (dm.widthPixels * 0.03f).toInt() * 2 else 0
        val widthPx = target.width.takeIf { it > 0 } ?: (dm.widthPixels - padTotal)
        return widthPx / dm.density
    }

    private fun computeInitialScalePercent(target: WebView): Int {
        return if (desktopFitViewport) {
            (PageCleanupScript.computeDesktopScale(currentViewportWidthDp(target)) * 100f).toInt()
        } else {
            100
        }
    }

    private fun scrollActivePage(deltaY: Int, cursorX: Float, cursorY: Float) {
        if (customVideoView != null) return
        val target = activeWebView()
        target.evaluateJavascript(
            PageCleanupScript.buildScrollAtPointJs(
                cursorX,
                cursorY,
                deltaY,
                target.width,
                target.height
            ),
            null
        )
    }

    private fun handleMediaKey(event: KeyEvent): Boolean {
        val action = when (event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> "play_pause"
            KeyEvent.KEYCODE_MEDIA_PLAY -> "play"
            KeyEvent.KEYCODE_MEDIA_PAUSE -> "pause"
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> "ff"
            KeyEvent.KEYCODE_MEDIA_REWIND -> "rw"
            else -> return false
        }
        if (event.action == KeyEvent.ACTION_UP) {
            activeWebView().evaluateJavascript(PageCleanupScript.buildMediaKeyJs(action), null)
        }
        return true
    }

    private fun exitFullscreenVideo() {
        val callback = customVideoCallback
        customVideoView = null
        customVideoCallback = null
        fullscreenContainer.removeAllViews()
        fullscreenContainer.visibility = View.GONE
        callback?.onCustomViewHidden()
        enterImmersiveMode()
    }

    private fun closePopupWebView() {
        val popup = popupWebView ?: return
        popupWebView = null
        popupContainer.removeAllViews()
        popupContainer.visibility = View.GONE
        destroyWebView(popup)
        webView.requestFocus()
    }

    private fun triggerVideoFullscreen() {
        if (customVideoView != null) {
            exitFullscreenVideo()
            return
        }
        val target = activeWebView()
        uiHandler.postDelayed({
            requestFullscreenTap(target, allowHoverRetry = true)
        }, 150L)
    }

    private fun requestFullscreenTap(target: WebView, allowHoverRetry: Boolean) {
        target.evaluateJavascript(PageCleanupScript.buildFullscreenTargetJs()) { rawResult ->
            val result = rawResult?.trim()?.removeSurrounding("\"") ?: "none"
            val parts = result.substringAfter(':', "").split(',')
            val nx = parts.getOrNull(0)?.toFloatOrNull()
            val ny = parts.getOrNull(1)?.toFloatOrNull()
            val validCoords = nx != null && ny != null && target.width > 0 && target.height > 0

            if (result.startsWith("btn:") && validCoords) {
                val x = (nx!! * target.width).coerceIn(0f, target.width.toFloat())
                val y = (ny!! * target.height).coerceIn(0f, target.height.toFloat())
                target.requestFocus()
                CursorOverlayView.dispatchHover(target, x, y)
                CursorOverlayView.dispatchTap(target, x, y)
            } else if (result.startsWith("wake:") && validCoords && allowHoverRetry) {
                val x = (nx!! * target.width).coerceIn(0f, target.width.toFloat())
                val y = (ny!! * target.height).coerceIn(0f, target.height.toFloat())
                CursorOverlayView.dispatchHover(target, x, y)
                uiHandler.postDelayed({
                    requestFullscreenTap(target, allowHoverRetry = false)
                }, 220L)
            } else {
                dispatchKeyF(target)
            }
        }
    }

    private fun dispatchKeyF(target: WebView) {
        target.requestFocus()
        val now = SystemClock.uptimeMillis()
        target.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_F, 0))
        target.dispatchKeyEvent(KeyEvent(now, now + 20L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_F, 0))
    }

    private fun showQuickMenu() {
        val items = arrayOf(
            if (customVideoView != null) "Exit Fullscreen Video" else "Fullscreen Video",
            if (cursorOverlay.cursorEnabled) "Switch to Native D-Pad Mode" else "Switch to Cursor Mode",
            "Go to Roku Udemy Home",
            "Go to Global Login",
            if (cleanupEnabled) "Footer & Script Blocker: ON" else "Footer & Script Blocker: OFF",
            if (desktopFitViewport) "Layout: Desktop Fit (1280px)" else "Layout: Large TV Zoom",
            if (overscanSafeMargin) "TV Safe Margin (Overscan): ON" else "TV Safe Margin (Overscan): OFF",
            if (desktopUserAgent) "User-Agent: Desktop Chrome" else "User-Agent: Device Default",
            "Reload Page",
            "Clear Cache & Reload"
        )

        AlertDialog.Builder(this)
            .setTitle("Udemy TV Controls")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> triggerVideoFullscreen()
                    1 -> cursorOverlay.cursorEnabled = !cursorOverlay.cursorEnabled
                    2 -> {
                        closePopupWebView()
                        webView.loadUrl(NavigationPolicy.ROKU_HOME_URL)
                    }
                    3 -> {
                        closePopupWebView()
                        webView.loadUrl(NavigationPolicy.GLOBAL_LOGIN_URL)
                    }
                    4 -> {
                        cleanupEnabled = !cleanupEnabled
                        savePref("cleanupEnabled", cleanupEnabled)
                        activeWebView().reload()
                    }
                    5 -> {
                        desktopFitViewport = !desktopFitViewport
                        savePref("desktopFitViewport", desktopFitViewport)
                        applyPageOptimizations(activeWebView(), activeWebView().url)
                    }
                    6 -> {
                        overscanSafeMargin = !overscanSafeMargin
                        savePref("overscanSafeMargin", overscanSafeMargin)
                        applyOverscanPadding()
                        rootLayout.post {
                            applyPageOptimizations(activeWebView(), activeWebView().url)
                        }
                    }
                    7 -> {
                        desktopUserAgent = !desktopUserAgent
                        savePref("desktopUserAgent", desktopUserAgent)
                        webView.settings.userAgentString = if (desktopUserAgent) {
                            NavigationPolicy.DESKTOP_USER_AGENT
                        } else {
                            WebSettings.getDefaultUserAgent(this)
                        }
                        webView.reload()
                    }
                    8 -> activeWebView().reload()
                    9 -> {
                        webView.clearCache(true)
                        webView.reload()
                    }
                }
            }
            .show()
    }

    private fun savePref(key: String, value: Boolean) {
        getPreferences(MODE_PRIVATE).edit().putBoolean(key, value).apply()
    }

    private fun schedulePillFade() {
        menuPill.animate().cancel()
        menuPill.alpha = 1f
        uiHandler.removeCallbacks(hidePillRunnable)
        uiHandler.postDelayed(hidePillRunnable, 4000L)
    }

    @Suppress("DEPRECATION")
    private fun enterImmersiveMode() {
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            )
    }

    private fun destroyWebView(target: WebView?) {
        target ?: return
        target.stopLoading()
        (target.parent as? ViewGroup)?.removeView(target)
        target.destroy()
    }
}
