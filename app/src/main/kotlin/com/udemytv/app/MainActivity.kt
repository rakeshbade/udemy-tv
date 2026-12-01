package com.udemytv.app

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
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
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.io.ByteArrayInputStream
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * TV-optimized single-activity WebView shell for Roku Udemy Business & global-login.
 * Avoids direct references to API 23+/30+ framework classes so older Fire OS 5 (API 22)
 * devices verify and launch cleanly without VerifyError/NoClassDefFoundError.
 */
class MainActivity : Activity() {

    private data class QuickMenuItem(
        val label: String,
        val isToggle: Boolean = false,
        val checked: Boolean = false,
        val onSelect: () -> Unit
    )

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

    private var scriptsBlockerEnabled = true
    private var desktopFitViewport = true
    private var overscanSafeMargin = true
    private var castReceiverEnabled = true
    private var castChannelId = ""
    private var castServer: CastServer? = null
    private var castRelayClient: CastRelayClient? = null
    private var pendingCastAutoPlay = false
    private var pendingCastFullscreen = false
    private var pendingCastDeadlineMs = 0L
    private var lastBackPressMs = 0L
    private var pendingInstallApk: File? = null
    private var activeUpdateDialog: AlertDialog? = null

    // Cached video state polled every ~1.5 s via JS; used to intercept D-pad on lecture pages.
    // Values: "playing" | "paused" | "none"
    private var videoActiveState = "none"

    private val uiHandler = Handler(Looper.getMainLooper())

    /** Polls JS video state every 1.5 s when on a lecture URL so D-pad interception stays current. */
    private val videoStatePollRunnable = object : Runnable {
        override fun run() {
            val url = if (initialized) activeWebView().url else null
            if (NavigationPolicy.isLecturePage(url)) {
                activeWebView().evaluateJavascript(PageCleanupScript.buildVideoStateJs()) { result ->
                    videoActiveState = result?.trim('"') ?: "none"
                }
            } else {
                videoActiveState = "none"
            }
            uiHandler.postDelayed(this, 1500L)
        }
    }

    private val hidePillRunnable = Runnable {
        if (initialized) {
            menuPill.animate().alpha(0.18f).setDuration(300L).start()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            val prefs = getPreferences(MODE_PRIVATE)
            scriptsBlockerEnabled = prefs.getBoolean(
                "scriptsBlockerEnabled",
                prefs.getBoolean("cleanupEnabled", true)
            )
            desktopFitViewport = prefs.getBoolean("desktopFitViewport", true)
            overscanSafeMargin = prefs.getBoolean("overscanSafeMargin", true)
            castReceiverEnabled = prefs.getBoolean("castReceiverEnabled", true)
            castChannelId = prefs.getString("castChannelId", null)
                ?.takeIf { CastProtocol.isValidChannelId(it) }
                ?: CastProtocol.generateChannelId().also {
                    prefs.edit().putString("castChannelId", it).apply()
                }

            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            enterImmersiveMode()

            buildLayout()
            configureCookies(webView)
            configureWebView(webView, isPopup = false)
            initialized = true

            val incomingUrl = extractIncomingUrl(intent)
            if (incomingUrl != null) {
                scheduleCastAutoPlay(autoPlay = true, fullscreen = true)
            }
            webView.loadUrl(incomingUrl ?: NavigationPolicy.ROKU_HOME_URL)
            if (castReceiverEnabled) {
                startCastServices()
            }
            uiHandler.postDelayed(videoStatePollRunnable, 2000L)
            schedulePillFade()
        } catch (t: Throwable) {
            Log.e("UdemyTV", "Startup failure", t)
            showStartupError(t)
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!initialized) return
        val incomingUrl = extractIncomingUrl(intent) ?: return
        openCastUrl(incomingUrl, autoPlay = true, fullscreen = true)
    }

    override fun onResume() {
        super.onResume()
        if (!initialized) return
        enterImmersiveMode()
        webView.onResume()
        popupWebView?.onResume()
        val pending = pendingInstallApk
        if (pending != null && pending.exists() && canInstallUnknownApps()) {
            pendingInstallApk = null
            launchApkInstaller(pending)
        }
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
        stopCastServices()
        activeUpdateDialog?.dismiss()
        activeUpdateDialog = null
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

        if (handleDpadPlayerKey(event)) {
            return true
        }

        if (cursorOverlay.handleKeyEvent(event)) {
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
            userAgentString = NavigationPolicy.DESKTOP_USER_AGENT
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
                if (!scriptsBlockerEnabled) return null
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
                cursorOverlay.stopMoving()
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
        target.evaluateJavascript(PageCleanupScript.buildFooterCleanupJs(), null)
        if (scriptsBlockerEnabled) {
            target.evaluateJavascript(PageCleanupScript.buildScriptBlockerJs(), null)
        }
        if (pendingCastAutoPlay) {
            attemptCastAutoPlay(target)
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

    private fun isVideoFullscreen(): Boolean {
        return customVideoView != null && fullscreenContainer.visibility == View.VISIBLE
    }

    /**
     * Intercepts D-pad center/left/right as video player controls only when video is in
     * fullscreen mode so cursor navigation and clicking remain unobstructed on normal pages.
     *
     * Key mapping (fullscreen only):
     *  - Center / OK  → play / pause toggle
     *  - D-pad Left   → rewind 10 s
     *  - D-pad Right  → fast-forward 10 s
     *  - D-pad Up/Down → not intercepted (passed to cursor overlay)
     *
     * Both ACTION_DOWN and ACTION_UP are consumed for the mapped keys so the cursor
     * overlay and WebView focus system do not also process them.
     */
    private fun handleDpadPlayerKey(event: KeyEvent): Boolean {
        val dpadKey = when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> NavigationPolicy.DpadKey.CENTER
            KeyEvent.KEYCODE_DPAD_LEFT -> NavigationPolicy.DpadKey.LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> NavigationPolicy.DpadKey.RIGHT
            else -> NavigationPolicy.DpadKey.OTHER
        }
        val action = NavigationPolicy.resolveDpadPlayerAction(dpadKey, isVideoFullscreen())
            ?: return false

        if (event.action == KeyEvent.ACTION_UP && event.repeatCount == 0) {
            val previousState = videoActiveState
            activeWebView().evaluateJavascript(PageCleanupScript.buildMediaKeyJs(action)) { raw ->
                val state = raw?.trim()?.removeSurrounding("\"")
                if (state == "playing" || state == "paused") {
                    videoActiveState = state
                }
            }
            val label = when (action) {
                "play_pause" -> if (previousState == "playing") "⏸ Pause" else "▶ Play"
                "rw" -> "⏪ −10 s"
                "ff" -> "⏩ +10 s"
                else -> action
            }
            Toast.makeText(this, label, Toast.LENGTH_SHORT).show()
        }
        return true // consume both DOWN and UP to prevent cursor / focus side-effects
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
        val items = listOf(
            QuickMenuItem(
                label = if (customVideoView != null) "Exit Fullscreen Video" else "Fullscreen Video",
                onSelect = { triggerVideoFullscreen() }
            ),
            QuickMenuItem(
                label = "Go to Roku Udemy Home",
                onSelect = {
                    closePopupWebView()
                    webView.loadUrl(NavigationPolicy.ROKU_HOME_URL)
                }
            ),
            QuickMenuItem(
                label = "Go to Global Login",
                onSelect = {
                    closePopupWebView()
                    webView.loadUrl(NavigationPolicy.GLOBAL_LOGIN_URL)
                }
            ),
            QuickMenuItem(
                label = "Scripts Blocker",
                isToggle = true,
                checked = scriptsBlockerEnabled,
                onSelect = {
                    scriptsBlockerEnabled = !scriptsBlockerEnabled
                    savePref("scriptsBlockerEnabled", scriptsBlockerEnabled)
                    activeWebView().reload()
                }
            ),
            QuickMenuItem(
                label = if (desktopFitViewport) "Layout: Desktop Fit (1280px)" else "Layout: Large TV Zoom",
                onSelect = {
                    desktopFitViewport = !desktopFitViewport
                    savePref("desktopFitViewport", desktopFitViewport)
                    applyPageOptimizations(activeWebView(), activeWebView().url)
                }
            ),
            QuickMenuItem(
                label = "TV Safe Margin (Overscan)",
                isToggle = true,
                checked = overscanSafeMargin,
                onSelect = {
                    overscanSafeMargin = !overscanSafeMargin
                    savePref("overscanSafeMargin", overscanSafeMargin)
                    applyOverscanPadding()
                    rootLayout.post {
                        applyPageOptimizations(activeWebView(), activeWebView().url)
                    }
                }
            ),
            QuickMenuItem(
                label = "Cast Receiver",
                isToggle = true,
                checked = castReceiverEnabled,
                onSelect = {
                    castReceiverEnabled = !castReceiverEnabled
                    savePref("castReceiverEnabled", castReceiverEnabled)
                    if (castReceiverEnabled) {
                        startCastServices()
                        Toast.makeText(this, "Cast Receiver enabled", Toast.LENGTH_SHORT).show()
                    } else {
                        stopCastServices()
                        Toast.makeText(this, "Cast Receiver disabled", Toast.LENGTH_SHORT).show()
                    }
                }
            ),
            QuickMenuItem(
                label = "Cast from Phone (QR / URL)",
                onSelect = { showCastDialog() }
            ),
            QuickMenuItem(
                label = "Enter URL",
                onSelect = { showEnterUrlDialog() }
            ),
            QuickMenuItem(
                label = "Reload Page",
                onSelect = { activeWebView().reload() }
            ),
            QuickMenuItem(
                label = "Clear Cache & Reload",
                onSelect = {
                    webView.clearCache(true)
                    webView.reload()
                }
            ),
            QuickMenuItem(
                label = "Check for Updates",
                onSelect = { checkForUpdates() }
            )
        )

        val themedContext = tvDialogContext()
        val density = themedContext.resources.displayMetrics.density
        val padH = (20 * density).toInt()
        val padV = (12 * density).toInt()
        val minRowHeight = (48 * density).toInt()
        val switchGap = (12 * density).toInt()
        val textColor = resolveDialogTextColor(themedContext)

        val adapter = object : ArrayAdapter<QuickMenuItem>(themedContext, 0, items) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val item = getItem(position)!!
                val row = (convertView as? LinearLayout) ?: LinearLayout(themedContext).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = minRowHeight
                    setPadding(padH, padV, padH, padV)
                    descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS

                    val labelView = TextView(themedContext).apply {
                        textSize = 16f
                        setTextColor(textColor)
                    }
                    addView(
                        labelView,
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    )

                    val toggle = object : Switch(themedContext) {
                        override fun onTouchEvent(ev: MotionEvent): Boolean = false
                    }.apply {
                        isFocusable = false
                        isFocusableInTouchMode = false
                        isClickable = false
                    }
                    val toggleParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        marginStart = switchGap
                    }
                    addView(toggle, toggleParams)
                }

                val labelView = row.getChildAt(0) as TextView
                val toggle = row.getChildAt(1) as Switch
                labelView.text = item.label
                if (item.isToggle) {
                    toggle.visibility = View.VISIBLE
                    toggle.isChecked = item.checked
                    toggle.jumpDrawablesToCurrentState()
                } else {
                    toggle.visibility = View.GONE
                }
                return row
            }
        }

        AlertDialog.Builder(themedContext)
            .setTitle("Udemy TV Controls")
            .setAdapter(adapter) { _, which ->
                items.getOrNull(which)?.onSelect?.invoke()
            }
            .show()
    }

    private fun startCastServices() {
        if (castServer == null) {
            castServer = CastServer { cmd ->
                runOnUiThread { handleCastCommand(cmd) }
            }.also { server ->
                try {
                    server.start()
                } catch (t: Throwable) {
                    Log.w("UdemyTV", "CastServer failed to start", t)
                }
            }
        }
        if (castRelayClient == null) {
            castRelayClient = CastRelayClient { cmd ->
                runOnUiThread { handleCastCommand(cmd) }
            }
        }
        castRelayClient?.start(castChannelId)
    }

    private fun stopCastServices() {
        castServer?.stop()
        castServer = null
        castRelayClient?.stop()
        castRelayClient = null
    }

    private fun handleCastCommand(cmd: CastProtocol.CastCommand) {
        if (!initialized || isFinishing || isDestroyed) return
        when (cmd) {
            is CastProtocol.CastCommand.OpenUrl -> {
                activeUpdateDialog?.dismiss()
                openCastUrl(cmd.url, cmd.autoPlay, cmd.fullscreen)
            }
            is CastProtocol.CastCommand.RemoteAction -> {
                when (cmd.action) {
                    "fullscreen" -> triggerVideoFullscreen()
                    "reload" -> activeWebView().reload()
                    else -> activeWebView().evaluateJavascript(
                        PageCleanupScript.buildMediaKeyJs(cmd.action),
                        null
                    )
                }
            }
        }
    }

    private fun openCastUrl(url: String, autoPlay: Boolean, fullscreen: Boolean) {
        if (NavigationPolicy.classifyUrl(url) != NavigationPolicy.UrlAction.LOAD_IN_WEBVIEW) return
        if (customVideoView != null) {
            exitFullscreenVideo()
        }
        closePopupWebView()
        scheduleCastAutoPlay(autoPlay, fullscreen)
        webView.loadUrl(url)
    }

    private fun scheduleCastAutoPlay(autoPlay: Boolean, fullscreen: Boolean) {
        pendingCastAutoPlay = autoPlay
        pendingCastFullscreen = fullscreen
        pendingCastDeadlineMs = if (autoPlay) SystemClock.uptimeMillis() + 20_000L else 0L
    }

    private fun attemptCastAutoPlay(target: WebView) {
        if (!pendingCastAutoPlay || isFinishing || isDestroyed) return
        if (SystemClock.uptimeMillis() > pendingCastDeadlineMs) {
            pendingCastAutoPlay = false
            return
        }
        target.evaluateJavascript(PageCleanupScript.buildAutoPlayVideoJs()) { raw ->
            val result = raw?.trim()?.removeSurrounding("\"") ?: "none"
            if (result == "playing") {
                val wantFullscreen = pendingCastFullscreen
                pendingCastAutoPlay = false
                if (wantFullscreen && customVideoView == null) {
                    uiHandler.postDelayed({
                        if (!isFinishing && !isDestroyed && customVideoView == null) {
                            triggerVideoFullscreen()
                        }
                    }, 900L)
                }
            } else if (pendingCastAutoPlay && SystemClock.uptimeMillis() < pendingCastDeadlineMs) {
                uiHandler.postDelayed({
                    if (pendingCastAutoPlay && !isFinishing && !isDestroyed) {
                        attemptCastAutoPlay(activeWebView())
                    }
                }, 700L)
            }
        }
    }

    private fun extractIncomingUrl(intent: Intent?): String? {
        if (intent == null) return null
        val dataUrl = intent.dataString?.takeIf {
            NavigationPolicy.classifyUrl(it) == NavigationPolicy.UrlAction.LOAD_IN_WEBVIEW
        }
        if (dataUrl != null) return dataUrl
        if (intent.action == Intent.ACTION_SEND) {
            return CastProtocol.extractFirstWebUrl(intent.getStringExtra(Intent.EXTRA_TEXT))
        }
        return null
    }

    private fun showCastDialog() {
        if (isFinishing || isDestroyed) return
        val themedContext = tvDialogContext()

        if (!castReceiverEnabled) {
            showUpdateDialog(
                AlertDialog.Builder(themedContext)
                    .setTitle("Cast from Phone")
                    .setMessage(
                        "Cast Receiver is currently OFF.\n\nTurn it ON to cast from your phone over Wi-Fi or cellular, or enter a URL directly on the TV."
                    )
                    .setPositiveButton("Turn On & Show QR") { _, _ ->
                        castReceiverEnabled = true
                        savePref("castReceiverEnabled", true)
                        startCastServices()
                        showCastDialog()
                    }
                    .setNeutralButton("Enter URL on TV") { _, _ -> showEnterUrlDialog() }
                    .setNegativeButton("Close", null)
                    .create()
            )
            return
        }

        val remoteUrl = CastProtocol.buildRemoteCastUrl(castChannelId)
        val localUrl = castServer?.localUrl() ?: "Unavailable (connect TV to Wi-Fi)"
        val density = themedContext.resources.displayMetrics.density
        val pad = (18 * density).toInt()
        val qrPx = (220 * density).toInt()
        val textColor = resolveDialogTextColor(themedContext)

        val qrView = ImageView(themedContext).apply {
            setImageBitmap(QrCodeGenerator.encodeToBitmap(remoteUrl, qrPx))
            setBackgroundColor(Color.WHITE)
            val qrPad = (8 * density).toInt()
            setPadding(qrPad, qrPad, qrPad, qrPad)
        }
        val infoView = TextView(themedContext).apply {
            textSize = 14f
            setTextColor(textColor)
            text = "Scan QR to cast from any network (Wi-Fi or 5G/LTE):\n$remoteUrl\n\n" +
                "Same Wi-Fi direct URL:\n$localUrl\n\n" +
                "Channel code: $castChannelId"
        }

        val content = LinearLayout(themedContext).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(pad, pad / 2, pad, pad / 2)
            addView(qrView, LinearLayout.LayoutParams(qrPx, qrPx))
            addView(
                infoView,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = (14 * density).toInt()
                }
            )
        }
        val scroll = ScrollView(themedContext).apply { addView(content) }

        showUpdateDialog(
            AlertDialog.Builder(themedContext)
                .setTitle("Cast from Phone")
                .setView(scroll)
                .setPositiveButton("Enter URL on TV") { _, _ -> showEnterUrlDialog() }
                .setNeutralButton("New Code") { _, _ ->
                    castChannelId = CastProtocol.generateChannelId()
                    getPreferences(MODE_PRIVATE).edit().putString("castChannelId", castChannelId).apply()
                    if (castReceiverEnabled) {
                        castRelayClient?.start(castChannelId)
                    }
                    showCastDialog()
                }
                .setNegativeButton("Close", null)
                .create()
        )
    }

    private fun showEnterUrlDialog() {
        if (isFinishing || isDestroyed) return
        val themedContext = tvDialogContext()
        val density = themedContext.resources.displayMetrics.density
        val pad = (20 * density).toInt()
        val input = EditText(themedContext).apply {
            hint = "https://roku.udemy.com/course/..."
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            isSingleLine = true
            setTextColor(resolveDialogTextColor(themedContext))
            setHintTextColor(Color.GRAY)
        }
        val container = FrameLayout(themedContext).apply {
            setPadding(pad, pad / 2, pad, pad / 2)
            addView(
                input,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }

        showUpdateDialog(
            AlertDialog.Builder(themedContext)
                .setTitle("Open Course / Video URL")
                .setView(container)
                .setPositiveButton("Play on TV") { _, _ ->
                    val raw = input.text?.toString()?.trim()
                    if (NavigationPolicy.classifyUrl(raw) == NavigationPolicy.UrlAction.LOAD_IN_WEBVIEW) {
                        openCastUrl(raw!!, autoPlay = true, fullscreen = true)
                    } else {
                        Toast.makeText(
                            this,
                            "Enter a valid http:// or https:// URL",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                .setNegativeButton("Cancel", null)
                .create()
        )
    }

    private fun checkForUpdates() {
        if (isFinishing || isDestroyed) return
        val currentVersion = currentInstalledVersion()
        val cancelled = AtomicBoolean(false)
        val themedContext = tvDialogContext()

        val progressDialog = AlertDialog.Builder(themedContext)
            .setTitle("Check for Updates")
            .setMessage("Checking GitHub Releases (current: v$currentVersion)...")
            .setNegativeButton("Cancel") { _, _ -> cancelled.set(true) }
            .setOnCancelListener { cancelled.set(true) }
            .show()
        activeUpdateDialog = progressDialog

        Thread {
            try {
                val result = AppUpdater.checkLatestRelease(currentVersion)
                runOnUiThread {
                    if (cancelled.get() || isFinishing || isDestroyed) return@runOnUiThread
                    progressDialog.dismiss()
                    if (activeUpdateDialog === progressDialog) activeUpdateDialog = null
                    handleUpdateCheckResult(result)
                }
            } catch (t: Throwable) {
                Log.w("UdemyTV", "Update check failed", t)
                runOnUiThread {
                    if (cancelled.get() || isFinishing || isDestroyed) return@runOnUiThread
                    progressDialog.dismiss()
                    if (activeUpdateDialog === progressDialog) activeUpdateDialog = null
                    showUpdateDialog(
                        AlertDialog.Builder(tvDialogContext())
                            .setTitle("Update Check Failed")
                            .setMessage("Could not check GitHub Releases:\n${t.message ?: "Network error"}")
                            .setPositiveButton("Retry") { _, _ -> checkForUpdates() }
                            .setNegativeButton("Close", null)
                            .create()
                    )
                }
            }
        }.start()
    }

    private fun handleUpdateCheckResult(result: AppUpdater.CheckResult) {
        when (result) {
            is AppUpdater.CheckResult.UpToDate -> {
                val msg = if (result.latestVersion == null) {
                    "No published releases were found on GitHub yet.\n\nInstalled version: v${result.currentVersion}"
                } else {
                    "You are already on the latest version (v${result.currentVersion})."
                }
                showUpdateDialog(
                    AlertDialog.Builder(tvDialogContext())
                        .setTitle("Up to Date")
                        .setMessage(msg)
                        .setPositiveButton("OK", null)
                        .create()
                )
            }
            is AppUpdater.CheckResult.UpdateAvailable -> {
                val release = result.release
                val sizeLabel = if (release.apkSizeBytes > 0L) {
                    String.format(Locale.US, "\nPackage size: %.2f MB", release.apkSizeBytes / (1024.0 * 1024.0))
                } else {
                    ""
                }
                val notesPreview = release.releaseNotes
                    .takeIf { it.isNotBlank() }
                    ?.let { notes ->
                        val trimmed = if (notes.length > 300) notes.take(300) + "..." else notes
                        "\n\nRelease notes:\n$trimmed"
                    } ?: ""
                val message = "Installed: v${result.currentVersion}\n" +
                    "Latest: v${release.versionName}$sizeLabel$notesPreview"

                showUpdateDialog(
                    AlertDialog.Builder(tvDialogContext())
                        .setTitle("Update Available")
                        .setMessage(message)
                        .setPositiveButton("Install Update") { _, _ ->
                            downloadAndInstallUpdate(release)
                        }
                        .setNegativeButton("Later", null)
                        .create()
                )
            }
        }
    }

    private fun downloadAndInstallUpdate(release: AppUpdater.ReleaseInfo) {
        if (isFinishing || isDestroyed) return
        val themedContext = tvDialogContext()
        val density = themedContext.resources.displayMetrics.density
        val pad = (20 * density).toInt()
        val cancelled = AtomicBoolean(false)

        val statusView = TextView(themedContext).apply {
            text = "Downloading v${release.versionName}..."
            textSize = 15f
            setTextColor(resolveDialogTextColor(themedContext))
        }
        val progressBar = ProgressBar(
            themedContext,
            null,
            android.R.attr.progressBarStyleHorizontal
        ).apply {
            max = 100
            isIndeterminate = release.apkSizeBytes <= 0L
            progress = 0
        }
        val container = LinearLayout(themedContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad / 2)
            addView(statusView)
            addView(
                progressBar,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = (12 * density).toInt()
                }
            )
        }

        val downloadDialog = AlertDialog.Builder(themedContext)
            .setTitle("Downloading Update")
            .setView(container)
            .setCancelable(false)
            .setNegativeButton("Cancel") { _, _ -> cancelled.set(true) }
            .show()
        activeUpdateDialog = downloadDialog

        Thread {
            try {
                val updatesDir = ApkFileProvider.updatesDir(applicationContext)
                var lastUiUpdateMs = 0L
                val apkFile = AppUpdater.downloadApk(
                    release = release,
                    updatesDir = updatesDir,
                    isCancelled = { cancelled.get() },
                    onProgress = { downloaded, total ->
                        val now = SystemClock.uptimeMillis()
                        if (now - lastUiUpdateMs < 120L && downloaded < total) return@downloadApk
                        lastUiUpdateMs = now
                        runOnUiThread {
                            if (cancelled.get() || isFinishing || isDestroyed) return@runOnUiThread
                            val downloadedMb = downloaded / (1024.0 * 1024.0)
                            if (total > 0L) {
                                val pct = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                                val totalMb = total / (1024.0 * 1024.0)
                                progressBar.isIndeterminate = false
                                progressBar.progress = pct
                                statusView.text = String.format(
                                    Locale.US,
                                    "Downloading v%s... %d%% (%.2f / %.2f MB)",
                                    release.versionName,
                                    pct,
                                    downloadedMb,
                                    totalMb
                                )
                            } else {
                                progressBar.isIndeterminate = true
                                statusView.text = String.format(
                                    Locale.US,
                                    "Downloading v%s... %.2f MB",
                                    release.versionName,
                                    downloadedMb
                                )
                            }
                        }
                    }
                )
                runOnUiThread {
                    if (cancelled.get() || isFinishing || isDestroyed) return@runOnUiThread
                    downloadDialog.dismiss()
                    if (activeUpdateDialog === downloadDialog) activeUpdateDialog = null
                    installApk(apkFile)
                }
            } catch (t: Throwable) {
                Log.w("UdemyTV", "Update download failed", t)
                runOnUiThread {
                    downloadDialog.dismiss()
                    if (activeUpdateDialog === downloadDialog) activeUpdateDialog = null
                    if (cancelled.get() || isFinishing || isDestroyed) return@runOnUiThread
                    showUpdateDialog(
                        AlertDialog.Builder(tvDialogContext())
                            .setTitle("Download Failed")
                            .setMessage("Could not download v${release.versionName}:\n${t.message ?: "Network error"}")
                            .setPositiveButton("Retry") { _, _ -> downloadAndInstallUpdate(release) }
                            .setNegativeButton("Close", null)
                            .create()
                    )
                }
            }
        }.start()
    }

    private fun installApk(apkFile: File) {
        if (!apkFile.exists()) {
            Toast.makeText(this, "Update APK file missing", Toast.LENGTH_LONG).show()
            return
        }
        if (!canInstallUnknownApps()) {
            pendingInstallApk = apkFile
            showUpdateDialog(
                AlertDialog.Builder(tvDialogContext())
                    .setTitle("Permission Required")
                    .setMessage(
                        "To install the update, allow \"Install unknown apps\" for Udemy TV in Settings, then return to this screen."
                    )
                    .setPositiveButton("Open Settings") { _, _ ->
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            try {
                                startActivity(OreoInstallHelper.createUnknownSourcesIntent(packageName))
                            } catch (_: ActivityNotFoundException) {
                                Toast.makeText(
                                    this,
                                    "Enable 'Install unknown apps' for Udemy TV in device Settings.",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    }
                    .setNegativeButton("Cancel") { _, _ ->
                        pendingInstallApk = null
                    }
                    .create()
            )
            return
        }
        launchApkInstaller(apkFile)
    }

    private fun launchApkInstaller(apkFile: File) {
        val apkUri: Uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            ApkFileProvider.uriFor(this, apkFile)
        } else {
            apkFile.parentFile?.setExecutable(true, false)
            apkFile.setReadable(true, false)
            Uri.fromFile(apkFile)
        }

        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, ApkFileProvider.APK_MIME_TYPE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        try {
            startActivity(intent)
        } catch (t: Throwable) {
            Log.e("UdemyTV", "Failed to launch APK installer", t)
            Toast.makeText(
                this,
                "Unable to launch installer: ${t.message ?: "No installer found"}",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun canInstallUnknownApps(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            OreoInstallHelper.canRequestPackageInstalls(this)
        } else {
            true
        }
    }

    @Suppress("DEPRECATION")
    private fun currentInstalledVersion(): String {
        return try {
            packageManager.getPackageInfo(packageName, 0).versionName?.takeIf { it.isNotBlank() } ?: "1.0.0"
        } catch (_: Throwable) {
            "1.0.0"
        }
    }

    private fun tvDialogContext(): Context {
        return ContextThemeWrapper(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
    }

    private fun showUpdateDialog(dialog: AlertDialog) {
        if (isFinishing || isDestroyed) return
        activeUpdateDialog?.dismiss()
        activeUpdateDialog = dialog
        dialog.setOnDismissListener {
            if (activeUpdateDialog === dialog) activeUpdateDialog = null
        }
        dialog.show()
    }

    private fun resolveDialogTextColor(context: Context): Int {
        val attrs = context.obtainStyledAttributes(
            intArrayOf(android.R.attr.textColorAlertDialogListItem)
        )
        return try {
            attrs.getColor(0, Color.WHITE)
        } finally {
            attrs.recycle()
        }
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

    /**
     * Isolated helper for API 26+ unknown-sources install APIs so older Fire OS 5 (API 22)
     * devices never verify API 26 symbols when loading MainActivity.
     */
    private object OreoInstallHelper {
        fun canRequestPackageInstalls(context: Context): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.packageManager.canRequestPackageInstalls()
            } else {
                true
            }
        }

        fun createUnknownSourcesIntent(packageName: String): Intent {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))
            } else {
                Intent(Settings.ACTION_SECURITY_SETTINGS)
            }
        }
    }
}
