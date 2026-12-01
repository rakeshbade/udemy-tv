package com.udemytv.app

/**
 * Generates ES5-compatible CSS/JS cleanup snippets so both older Fire OS 5/6 WebViews
 * and modern Android TV WebViews run cleanly without syntax or React DOM unmount errors.
 */
object PageCleanupScript {

    fun shouldInjectCleanup(url: String?): Boolean {
        return NavigationPolicy.isUdemyHost(url)
    }

    fun buildCleanupJs(): String {
        return buildFooterCleanupJs() + "\n" + buildScriptBlockerJs()
    }

    fun buildFooterCleanupJs(): String {
        val observerJs = buildDomObserverJs("__udemyTvFooterObserver", "cleanFooters")
        return """
            (function() {
              try {
                var styleId = 'udemy-tv-footer-style';
                if (!document.getElementById(styleId)) {
                  var style = document.createElement('style');
                  style.id = styleId;
                  style.type = 'text/css';
                  style.appendChild(document.createTextNode(
                    'footer, [role="contentinfo"], [data-purpose="footer"], [class*="footer--"], [class*="ud-footer"], #footer {' +
                    '  display: none !important; visibility: hidden !important; height: 0 !important;' +
                    '  min-height: 0 !important; max-height: 0 !important; margin: 0 !important;' +
                    '  padding: 0 !important; border: 0 !important; overflow: hidden !important;' +
                    '}' +
                    ':focus { outline: 3px solid #a435f0 !important; outline-offset: 2px !important; }'
                  ));
                  (document.head || document.documentElement).appendChild(style);
                }

                function cleanFooters() {
                  var i, j, el, children;
                  var footers = document.querySelectorAll(
                    'footer, [role="contentinfo"], [data-purpose="footer"], [class*="ud-footer"], #footer'
                  );
                  for (i = 0; i < footers.length; i++) {
                    el = footers[i];
                    el.style.setProperty('display', 'none', 'important');
                    el.setAttribute('aria-hidden', 'true');
                    children = el.querySelectorAll('a, button, input, select, [tabindex]');
                    for (j = 0; j < children.length; j++) {
                      children[j].setAttribute('tabindex', '-1');
                    }
                    var heavy = el.querySelectorAll('iframe, img');
                    for (j = 0; j < heavy.length; j++) {
                      if (heavy[j].parentNode) heavy[j].parentNode.removeChild(heavy[j]);
                    }
                  }
                }

                cleanFooters();
                $observerJs
              } catch (e) {}
            })();
        """.trimIndent()
    }

    fun buildScriptBlockerJs(): String {
        val observerJs = buildDomObserverJs("__udemyTvBlockerObserver", "cleanBlockedNodes")
        return """
            (function() {
              try {
                if (typeof window.gtag !== 'function') window.gtag = function() {};
                if (typeof window.ga !== 'function') window.ga = function() {};
                if (typeof window.fbq !== 'function') window.fbq = function() {};

                var styleId = 'udemy-tv-blocker-style';
                if (!document.getElementById(styleId)) {
                  var style = document.createElement('style');
                  style.id = styleId;
                  style.type = 'text/css';
                  style.appendChild(document.createTextNode(
                    '#onetrust-consent-sdk, [id^="onetrust"], [class*="onetrust"], [data-purpose="cookie-consent"],' +
                    '[data-purpose="smart-bar"], [class*="smart-bar--"], [data-purpose="app-download"],' +
                    '#launcher, .intercom-lightweight-app {' +
                    '  display: none !important; visibility: hidden !important;' +
                    '}'
                  ));
                  (document.head || document.documentElement).appendChild(style);
                }

                function cleanBlockedNodes() {
                  var i, el, parent;
                  var removable = document.querySelectorAll(
                    '#onetrust-consent-sdk, [id^="onetrust"], #launcher, .intercom-lightweight-app'
                  );
                  for (i = 0; i < removable.length; i++) {
                    el = removable[i];
                    parent = el.parentNode;
                    if (parent) parent.removeChild(el);
                  }
                }

                cleanBlockedNodes();
                $observerJs
              } catch (e) {}
            })();
        """.trimIndent()
    }

    private fun buildDomObserverJs(observerVar: String, callbackName: String): String {
        return """
                if (!window.$observerVar && typeof MutationObserver !== 'undefined' && document.body) {
                  var timer = null;
                  window.$observerVar = new MutationObserver(function(mutations) {
                    var hasAdded = false;
                    for (var i = 0; i < mutations.length; i++) {
                      if (mutations[i].addedNodes && mutations[i].addedNodes.length > 0) {
                        hasAdded = true;
                        break;
                      }
                    }
                    if (!hasAdded) return;
                    if (timer) clearTimeout(timer);
                    timer = setTimeout($callbackName, 150);
                  });
                  window.$observerVar.observe(document.body, { childList: true, subtree: true });
                }
        """.trimIndent()
    }

    fun buildViewportScaleJs(desktopFit: Boolean, viewWidthDp: Float = 960f): String {
        val content = if (desktopFit) {
            val scale = computeDesktopScale(viewWidthDp)
            val scaleStr = String.format(java.util.Locale.US, "%.4f", scale)
            "width=1280, initial-scale=$scaleStr, minimum-scale=$scaleStr, maximum-scale=$scaleStr"
        } else {
            "width=device-width, initial-scale=1.0, minimum-scale=1.0, maximum-scale=1.0"
        }
        return """
            (function() {
              try {
                var metas = document.querySelectorAll('meta[name="viewport"]');
                var meta = metas.length > 0 ? metas[0] : null;
                for (var i = 1; i < metas.length; i++) {
                  if (metas[i].parentNode) metas[i].parentNode.removeChild(metas[i]);
                }
                if (!meta) {
                  meta = document.createElement('meta');
                  meta.name = 'viewport';
                  (document.head || document.documentElement).appendChild(meta);
                }
                if (meta.getAttribute('content') !== '$content') {
                  meta.setAttribute('content', '$content');
                }
              } catch (e) {}
            })();
        """.trimIndent()
    }

    fun computeDesktopScale(viewWidthDp: Float): Float {
        val safeWidth = if (viewWidthDp > 0f) viewWidthDp else 960f
        return (safeWidth / 1280f).coerceIn(0.35f, 1.5f)
    }

    fun buildScrollAtPointJs(
        rawX: Float,
        rawY: Float,
        deltaY: Int,
        viewWidthPx: Int = 0,
        viewHeightPx: Int = 0
    ): String {
        return """
            (function() {
              try {
                var dpr = window.devicePixelRatio || 1;
                var vw = $viewWidthPx;
                var vh = $viewHeightPx;
                var x = vw > 0 ? ($rawX / vw) * (window.innerWidth || (vw / dpr)) : ($rawX / dpr);
                var y = vh > 0 ? ($rawY / vh) * (window.innerHeight || (vh / dpr)) : ($rawY / dpr);
                var el = document.elementFromPoint(x, y);
                while (el && el !== document.body && el !== document.documentElement) {
                  var style = window.getComputedStyle(el);
                  var overflowY = style ? style.overflowY : '';
                  if ((overflowY === 'auto' || overflowY === 'scroll') && el.scrollHeight > el.clientHeight + 4) {
                    var before = el.scrollTop;
                    el.scrollTop += $deltaY;
                    if (el.scrollTop !== before) return;
                  }
                  el = el.parentElement;
                }
                window.scrollBy(0, $deltaY);
              } catch (e) {}
            })();
        """.trimIndent()
    }

    fun buildMediaKeyJs(action: String): String {
        val op = when (action) {
            "play_pause" -> "if (v.paused) { v.play(); } else { v.pause(); }"
            "play" -> "v.play();"
            "pause" -> "v.pause();"
            "ff" -> "v.currentTime = Math.min(v.duration || v.currentTime + 10, v.currentTime + 10);"
            "rw" -> "v.currentTime = Math.max(0, v.currentTime - 10);"
            else -> ""
        }
        return """
            (function() {
              try {
                var videos = document.querySelectorAll('video');
                if (!videos || videos.length === 0) return 'none';
                var v = videos[0];
                for (var i = 0; i < videos.length; i++) {
                  if (!videos[i].paused) { v = videos[i]; break; }
                }
                $op
                return v.paused ? 'paused' : 'playing';
              } catch (e) {
                return 'none';
              }
            })();
        """.trimIndent()
    }

    fun buildFullscreenTargetJs(): String {
        return """
            (function() {
              try {
                var videos = document.querySelectorAll('video');
                var v = null;
                for (var i = 0; i < videos.length; i++) {
                  var vr = videos[i].getBoundingClientRect();
                  if (vr.width > 0 && vr.height > 0) {
                    v = videos[i];
                    if (!v.paused) break;
                  }
                }
                function wake(el) {
                  if (!el) return;
                  var rect = el.getBoundingClientRect();
                  var x = rect.left + rect.width / 2;
                  var y = rect.top + rect.height / 2;
                  var types = ['pointerover', 'pointermove', 'mouseover', 'mousemove'];
                  for (var t = 0; t < types.length; t++) {
                    try {
                      el.dispatchEvent(new MouseEvent(types[t], {
                        bubbles: true, cancelable: true, clientX: x, clientY: y
                      }));
                    } catch (e) {}
                  }
                }
                var p = v;
                for (var up = 0; up < 6 && p; up++) {
                  wake(p);
                  p = p.parentElement;
                }
                function isFsControl(el) {
                  var dp = (el.getAttribute('data-purpose') || '').toLowerCase();
                  var cls = (typeof el.className === 'string' ? el.className : '').toLowerCase();
                  var aria = (el.getAttribute('aria-label') || '').toLowerCase();
                  var title = (el.getAttribute('title') || '').toLowerCase();
                  var text = dp + ' ' + cls + ' ' + aria + ' ' + title;
                  return text.indexOf('fullscreen') !== -1 ||
                    text.indexOf('full screen') !== -1 ||
                    text.indexOf('full-screen') !== -1;
                }
                var btns = document.querySelectorAll('button, [role="button"]');
                var best = null;
                for (var j = 0; j < btns.length; j++) {
                  if (isFsControl(btns[j])) {
                    var r = btns[j].getBoundingClientRect();
                    if (r.width > 0 && r.height > 0) {
                      best = btns[j];
                      break;
                    }
                  }
                }
                var vpW = (window.visualViewport && window.visualViewport.width) ? window.visualViewport.width : window.innerWidth;
                var vpH = (window.visualViewport && window.visualViewport.height) ? window.visualViewport.height : window.innerHeight;
                var offX = (window.visualViewport && window.visualViewport.offsetLeft) ? window.visualViewport.offsetLeft : 0;
                var offY = (window.visualViewport && window.visualViewport.offsetTop) ? window.visualViewport.offsetTop : 0;
                if (!vpW || !vpH) return 'none';
                if (best) {
                  var br = best.getBoundingClientRect();
                  if (br.top < 0 || br.bottom > vpH) {
                    best.scrollIntoView(false);
                    br = best.getBoundingClientRect();
                  }
                  var nx = (br.left + br.width / 2 - offX) / vpW;
                  var ny = (br.top + br.height / 2 - offY) / vpH;
                  return 'btn:' + nx + ',' + ny;
                }
                if (v) {
                  var vr2 = v.getBoundingClientRect();
                  if (vr2.top < 0 || vr2.bottom > vpH) {
                    v.scrollIntoView(false);
                    vr2 = v.getBoundingClientRect();
                  }
                  var vx = (vr2.left + vr2.width / 2 - offX) / vpW;
                  var vy = (vr2.top + vr2.height * 0.85 - offY) / vpH;
                  return 'wake:' + vx + ',' + vy;
                }
                return 'none';
              } catch (e) {
                return 'none';
              }
            })();
        """.trimIndent()
    }

    fun buildAutoPlayVideoJs(): String {
        return """
            (function() {
              try {
                var videos = document.querySelectorAll('video');
                if (!videos || videos.length === 0) return 'none';
                for (var i = 0; i < videos.length; i++) {
                  var v = videos[i];
                  var r = v.getBoundingClientRect();
                  if (r.width > 0 && r.height > 0) {
                    if (v.paused) {
                      var p = v.play();
                      if (p && typeof p.catch === 'function') {
                        p.catch(function() {});
                      }
                    }
                    return 'playing';
                  }
                }
                return 'none';
              } catch (e) {
                return 'none';
              }
            })();
        """.trimIndent()
    }

    /**
     * Returns "playing", "paused", or "none" indicating whether a visible video element
     * is present on the page. Used to decide whether D-pad keys should control the player
     * instead of moving the virtual cursor.
     */
    fun buildVideoStateJs(): String {
        return """
            (function() {
              try {
                var videos = document.querySelectorAll('video');
                if (!videos || videos.length === 0) return 'none';
                for (var i = 0; i < videos.length; i++) {
                  var v = videos[i];
                  var r = v.getBoundingClientRect();
                  if (r.width > 0 && r.height > 0 && (v.readyState >= 2 || v.duration > 0)) {
                    return v.paused ? 'paused' : 'playing';
                  }
                }
                return 'none';
              } catch (e) {
                return 'none';
              }
            })();
        """.trimIndent()
    }
}
