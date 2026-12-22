package com.example.sampleapp

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var swipeRefresh: SwipeRefreshLayout
    private lateinit var gridBtn: Button
    private var isGridMode = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.parseColor("#0B1416"))
        }

        webView = WebView(this)

        swipeRefresh = SwipeRefreshLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            addView(webView)
            setOnRefreshListener {
                webView.reload()
            }
            setOnChildScrollUpCallback { _, _ ->
                webView.scrollY > 0
            }
        }

        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setBackgroundColor(Color.parseColor("#111A1E"))
            gravity = Gravity.CENTER_VERTICAL
            setPadding(8, 8, 8, 8)
        }

        fun makeNavButton(label: String, onClick: () -> Unit): Button {
            return Button(this).apply {
                text = label
                textSize = 12f
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.TRANSPARENT)
                isAllCaps = false
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1f
                )
                setOnClickListener { onClick() }
            }
        }

        val backBtn = makeNavButton("Back") {
            if (webView.canGoBack()) webView.goBack()
        }
        val homeBtn = makeNavButton("Home") {
            webView.loadUrl("https://www.reddit.com")
        }
        val subsBtn = makeNavButton("Popular") {
            webView.loadUrl("https://www.reddit.com/r/popular/")
        }
        gridBtn = makeNavButton("Grid") {
            isGridMode = !isGridMode
            gridBtn.setTextColor(if (isGridMode) Color.parseColor("#FF4500") else Color.WHITE)
            injectCustomCss(webView)
        }

        bottomBar.addView(backBtn)
        bottomBar.addView(homeBtn)
        bottomBar.addView(subsBtn)
        bottomBar.addView(gridBtn)

        rootLayout.addView(swipeRefresh)
        rootLayout.addView(bottomBar)
        setContentView(rootLayout)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
        }

        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url ?: return false
                val host = url.host ?: return false

                if (host.contains("reddit.com") || host.contains("redd.it")) {
                    return false
                }

                return try {
                    startActivity(Intent(Intent.ACTION_VIEW, url))
                    true
                } catch (e: Exception) {
                    false
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                swipeRefresh.isRefreshing = false
                injectCustomCss(view)
            }
        }

        webView.loadUrl("https://www.reddit.com")

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    finish()
                }
            }
        })
    }

    private fun injectCustomCss(view: WebView?) {
        val gridFlag = if (isGridMode) "true" else "false"
        val css = """
            shreddit-ad-post,
            shreddit-dynamic-ad-link,
            shreddit-comments-page-ad,
            shreddit-async-loader[bundlename="bottom_bar_xpromo"],
            shreddit-async-loader[bundlename*="xpromo"],
            shreddit-async-loader[bundlename*="pdp_right_rail"],
            shreddit-experience-tree,
            configured-xpromo-banner,
            xpromo-bottom-bar,
            .configured-xpromo-bottom-sheet,
            a[href="#main-content"],
            [data-testid="skip-to-main-content"],
            .skip-to-main-content {
                display: none !important;
            }
        """.trimIndent().replace("\n", " ")

        val js = """
            (function() {
                window._gridMode = $gridFlag;
                var cssText = `$css`;

                function applyStyle() {
                    var style = document.getElementById('custom-reddit-style');
                    if (!style && document.head) {
                        style = document.createElement('style');
                        style.id = 'custom-reddit-style';
                        document.head.appendChild(style);
                    }
                    if (style && style.textContent !== cssText) {
                        style.textContent = cssText;
                    }
                }

                function applyGridLayout() {
                    var posts = document.querySelectorAll('shreddit-post, #siteTable > .thing');
                    var parents = new Set();
                    posts.forEach(function(p) {
                        if (p.parentElement) parents.add(p.parentElement);
                    });

                    parents.forEach(function(container) {
                        if (window._gridMode && container.querySelectorAll(':scope > shreddit-post, :scope > article, :scope > .thing').length >= 2) {
                            container.style.setProperty('display', 'grid', 'important');
                            container.style.setProperty('grid-template-columns', '1fr 1fr', 'important');
                            container.style.setProperty('gap', '6px', 'important');
                            container.style.setProperty('padding', '4px', 'important');
                            container.style.setProperty('align-items', 'start', 'important');
                            Array.from(container.children).forEach(function(child) {
                                child.style.setProperty('min-width', '0', 'important');
                                child.style.setProperty('overflow', 'hidden', 'important');
                                child.style.setProperty('border-radius', '8px', 'important');
                                child.style.setProperty('font-size', '11px', 'important');
                            });
                        } else if (!window._gridMode && container.style.gridTemplateColumns) {
                            container.style.removeProperty('display');
                            container.style.removeProperty('grid-template-columns');
                            container.style.removeProperty('gap');
                            container.style.removeProperty('padding');
                            container.style.removeProperty('align-items');
                        }
                    });
                }

                function cleanPage() {
                    // 1. Hide "Skip to main content" pill if rendered with any tag
                    document.querySelectorAll('a, button').forEach(function(el) {
                        var t = (el.innerText || '').trim();
                        if (t === 'Skip to main content') {
                            el.style.setProperty('display', 'none', 'important');
                        }
                        // 2. Auto-click "View more comments" once
                        if (t === 'View more comments' && !el.dataset.autoClicked) {
                            el.dataset.autoClicked = '1';
                            el.click();
                        }
                    });

                    // 3. Remove known ad web components
                    document.querySelectorAll(
                        'shreddit-ad-post, shreddit-comments-page-ad, shreddit-dynamic-ad-link, xpromo-bottom-bar, configured-xpromo-banner'
                    ).forEach(function(el) {
                        el.style.setProperty('display', 'none', 'important');
                    });

                    // 4. Hide "People also ask about" section and ad posts below it
                    document.querySelectorAll('section, aside, div').forEach(function(el) {
                        var t = (el.innerText || '').trim();
                        if (t.startsWith('People also ask about') && el.children.length <= 10) {
                            el.style.setProperty('display', 'none', 'important');
                        }
                    });

                    // 5. Catch rotated ad cards labeled "• Ad"
                    document.querySelectorAll('article, shreddit-post, [data-testid="post-container"], shreddit-async-loader, div').forEach(function(el) {
                        if (el.getAttribute('data-is-ad') === 'true' || el.hasAttribute('is-promoted')) {
                            el.style.setProperty('display', 'none', 'important');
                            return;
                        }
                        if (el.children.length > 0 && el.children.length <= 8) {
                            var text = (el.innerText || '').slice(0, 120);
                            if (/\u2022\s*Ad\b/i.test(text) && !el.querySelector('shreddit-comment')) {
                                el.style.setProperty('display', 'none', 'important');
                            }
                        }
                    });

                    // 6. Hide the bottom "View in Reddit App" bar
                    document.querySelectorAll('div, section, aside').forEach(function(el) {
                        if (el.children.length > 0 && el.children.length <= 5) {
                            var t = (el.innerText || '').trim();
                            if (t.includes('View in Reddit App') && t.length < 60) {
                                var style = window.getComputedStyle(el);
                                if (style.position === 'fixed' || style.position === 'sticky' || el.closest('[style*="fixed"]')) {
                                    el.style.setProperty('display', 'none', 'important');
                                }
                            }
                        }
                    });

                    applyGridLayout();
                }

                applyStyle();
                cleanPage();

                if (!window._redditCleanupObserver) {
                    window._redditCleanupObserver = new MutationObserver(function() {
                        applyStyle();
                        cleanPage();
                    });
                    window._redditCleanupObserver.observe(document.documentElement, { childList: true, subtree: true });
                }
            })();
        """.trimIndent()

        view?.evaluateJavascript(js, null)
    }
}
