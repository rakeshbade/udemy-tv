package com.udemytv.app

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import java.io.ByteArrayInputStream

/**
 * TV-optimized single-activity WebView shell for Roku Udemy Business & global-login.
 */
class MainActivity : Activity() {

    private lateinit var rootLayout: FrameLayout
    private lateinit var webView: WebView
    private lateinit var popupContainer: FrameLayout
    private lateinit var fullscreenContainer: FrameLayout
    private lateinit var loadingBar: ProgressBar
    private lateinit var menuPill: TextView
    private lateinit var cursorOverlay: CursorOverlayView

    private var popupWebView: WebView? = null
    private var customVideoView: View? = null
    private var customVideoCallback: WebChromeClient.CustomViewCallback? = null

    private var cleanupEnabled = true
    private var desktopFitViewport = true
    private var desktopUserAgent = true
    private var lastBackPressMs = 0L

    private val uiHandler = Handler(Looper.getMainLooper())
    private val hidePillRunnable = Runnable {
        menuPill.animate().alpha(0.18f).setDuration(300L).start()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        enterImmersiveMode()

        buildLayout()
        configureCookies(webView)
        configureWebView(webView, isPopup = false)

        val startUrl = intent?.dataString?.takeIf {
            NavigationPolicy.classifyUrl(it) == NavigationPolicy.UrlAction.LOAD_IN_WEBVIEW
        } ?: NavigationPolicy.ROKU_HOME_URL

        webView.loadUrl(startUrl)
        schedulePillFade()
    }

    override fun onResume() {
        super.onResume()
        enterImmersiveMode()
        webView.onResume()
        popupWebView?.onResume()
    }

    override fun onPause() {
        super.onPause()
        cursorOverlay.stopMoving()
        CookieManager.getInstance().flush()
        webView.onPause()
        popupWebView?.onPause()
    }

    override fun onDestroy() {
        cursorOverlay.stopMoving()
        uiHandler.removeCallbacksAndMessages(null)
        destroyWebView(popupWebView)
        destroyWebView(webView)
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) enterImmersiveMode()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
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

    private fun buildLayout() {
        val density = resources.displayMetrics.density

        rootLayout = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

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
        val manager = CookieManager.getInstance()
        manager.setAcceptCookie(true)
        manager.setAcceptThirdPartyCookies(target, true)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView(target: WebView, isPopup: Boolean) {
        target.setBackgroundColor(Color.BLACK)
        target.setLayerType(View.LAYER_TYPE_HARDWARE, null)

        target.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            useWideViewPort = true
            loadWithOverviewMode = true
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

            override fun onPageCommitVisible(view: WebView, url: String?) {
                super.onPageCommitVisible(view, url)
                applyPageOptimizations(view, url)
            }

            override fun onPageFinished(view: WebView, url: String?) {
                super.onPageFinished(view, url)
                loadingBar.visibility = View.GONE
                applyPageOptimizations(view, url)
                CookieManager.getInstance().flush()
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                applyPageOptimizations(view, url)
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError
            ) {
                super.onReceivedError(view, request, error)
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
                val code = error.errorCode
                val isNetworkFailure = code == ERROR_HOST_LOOKUP ||
                    code == ERROR_CONNECT ||
                    code == ERROR_TIMEOUT
                if (request.isForMainFrame && isNetworkFailure) {
                    Toast.makeText(
                        this@MainActivity,
                        "Network error. Press Menu to reload or switch URL.",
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
        target.evaluateJavascript(PageCleanupScript.buildViewportScaleJs(desktopFitViewport), null)
        if (cleanupEnabled) {
            target.evaluateJavascript(PageCleanupScript.buildCleanupJs(), null)
        }
    }

    private fun scrollActivePage(deltaY: Int, cursorX: Float, cursorY: Float) {
        if (customVideoView != null) return
        val target = activeWebView()
        target.evaluateJavascript(
            PageCleanupScript.buildScrollAtPointJs(cursorX, cursorY, deltaY),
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

    private fun showQuickMenu() {
        val items = arrayOf(
            if (cursorOverlay.cursorEnabled) "Switch to Native D-Pad Mode" else "Switch to Cursor Mode",
            "Go to Roku Udemy Home",
            "Go to Global Login",
            if (cleanupEnabled) "Footer & Script Blocker: ON" else "Footer & Script Blocker: OFF",
            if (desktopFitViewport) "Layout: Desktop Fit (1280px)" else "Layout: Large TV Zoom",
            if (desktopUserAgent) "User-Agent: Desktop Chrome" else "User-Agent: Device Default",
            "Reload Page",
            "Clear Cache & Reload"
        )

        AlertDialog.Builder(this)
            .setTitle("Udemy TV Controls")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> cursorOverlay.cursorEnabled = !cursorOverlay.cursorEnabled
                    1 -> {
                        closePopupWebView()
                        webView.loadUrl(NavigationPolicy.ROKU_HOME_URL)
                    }
                    2 -> {
                        closePopupWebView()
                        webView.loadUrl(NavigationPolicy.GLOBAL_LOGIN_URL)
                    }
                    3 -> {
                        cleanupEnabled = !cleanupEnabled
                        activeWebView().reload()
                    }
                    4 -> {
                        desktopFitViewport = !desktopFitViewport
                        applyPageOptimizations(activeWebView(), activeWebView().url)
                    }
                    5 -> {
                        desktopUserAgent = !desktopUserAgent
                        webView.settings.userAgentString = if (desktopUserAgent) {
                            NavigationPolicy.DESKTOP_USER_AGENT
                        } else {
                            WebSettings.getDefaultUserAgent(this)
                        }
                        webView.reload()
                    }
                    6 -> activeWebView().reload()
                    7 -> {
                        webView.clearCache(true)
                        webView.reload()
                    }
                }
            }
            .show()
    }

    private fun schedulePillFade() {
        menuPill.animate().cancel()
        menuPill.alpha = 1f
        uiHandler.removeCallbacks(hidePillRunnable)
        uiHandler.postDelayed(hidePillRunnable, 4000L)
    }

    @Suppress("DEPRECATION")
    private fun enterImmersiveMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.hide(
                android.view.WindowInsets.Type.statusBars() or
                    android.view.WindowInsets.Type.navigationBars()
            )
        } else {
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                )
        }
    }

    private fun destroyWebView(target: WebView?) {
        target ?: return
        target.stopLoading()
        (target.parent as? ViewGroup)?.removeView(target)
        target.destroy()
    }
}
