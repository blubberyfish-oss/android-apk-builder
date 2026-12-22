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
        val gridCss = if (isGridMode) {
            """
            shreddit-feed {
                display: grid !important;
                grid-template-columns: 1fr 1fr !important;
                gap: 6px !important;
                padding: 4px !important;
            }
            shreddit-feed > article,
            shreddit-feed > shreddit-post,
            shreddit-feed > div {
                width: 100% !important;
                min-width: 0 !important;
                overflow: hidden !important;
                border-radius: 8px !important;
                font-size: 11px !important;
            }
            """
        } else {
            ""
        }

        val css = """
            shreddit-ad-post,
            shreddit-dynamic-ad-link,
            shreddit-comments-page-ad,
            shreddit-async-loader[bundlename="bottom_bar_xpromo"],
            configured-xpromo-banner,
            xpromo-bottom-bar,
            .configured-xpromo-bottom-sheet,
            a[href="#main-content"],
            [data-testid="skip-to-main-content"],
            .skip-to-main-content {
                display: none !important;
            }
            $gridCss
        """.trimIndent().replace("\n", " ")

        val js = """
            (function() {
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

                function cleanPage() {
                    // 1. Hide "Skip to main content" & auto-click "View more comments"
                    document.querySelectorAll('a, button').forEach(function(el) {
                        var t = (el.innerText || '').trim();
                        if (t === 'Skip to main content') {
                            el.style.setProperty('display', 'none', 'important');
                        }
                        if (t === 'View more comments' && !el.dataset.autoClicked) {
                            el.dataset.autoClicked = '1';
                            el.click();
                        }
                    });

                    // 2. Remove explicit ad & promo web components only
                    document.querySelectorAll(
                        'shreddit-ad-post, shreddit-comments-page-ad, shreddit-dynamic-ad-link, xpromo-bottom-bar, configured-xpromo-banner'
                    ).forEach(function(el) {
                        el.style.setProperty('display', 'none', 'important');
                    });

                    // 3. Hide "People also ask about" section safely
                    document.querySelectorAll('section, aside').forEach(function(el) {
                        var t = (el.innerText || '').trim();
                        if (t.startsWith('People also ask about') && t.length < 600) {
                            el.style.setProperty('display', 'none', 'important');
                        }
                    });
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
