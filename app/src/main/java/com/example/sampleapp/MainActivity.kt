package com.example.sampleapp

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var swipeRefresh: SwipeRefreshLayout
    private lateinit var gridBtn: Button
    private var isGridMode = true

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
        WebView.setWebContentsDebuggingEnabled(true)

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
            setPadding(4, 8, 4, 8)
        }

        fun makeNavButton(label: String, onClick: () -> Unit): Button {
            return Button(this).apply {
                text = label
                textSize = 11f
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.TRANSPARENT)
                isAllCaps = false
                setPadding(4, 0, 4, 0)
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1f
                )
                setOnClickListener { onClick() }
            }
        }

        val backBtn = makeNavButton("Back") {
            clearStuckOverlays(webView)
            if (webView.canGoBack()) webView.goBack()
        }
        val homeBtn = makeNavButton("Home") {
            clearStuckOverlays(webView)
            webView.loadUrl("https://www.reddit.com")
        }
        val sortBtn = makeNavButton("Sort") {
            val labels = arrayOf("Best", "Hot", "New", "Top (Today)", "Popular")
            val urls = arrayOf(
                "https://www.reddit.com/best/",
                "https://www.reddit.com/hot/",
                "https://www.reddit.com/new/",
                "https://www.reddit.com/top/?t=day",
                "https://www.reddit.com/r/popular/"
            )
            AlertDialog.Builder(this)
                .setTitle("Sort / Feed")
                .setItems(labels) { _, which ->
                    clearStuckOverlays(webView)
                    webView.loadUrl(urls[which])
                }
                .show()
        }
        val loginBtn = makeNavButton("Login") {
            clearStuckOverlays(webView)
            webView.loadUrl("https://www.reddit.com/login/")
        }
        gridBtn = makeNavButton("Grid") {
            isGridMode = !isGridMode
            gridBtn.setTextColor(if (isGridMode) Color.parseColor("#FF4500") else Color.WHITE)
            Toast.makeText(this, if (isGridMode) "Grid ON" else "Grid OFF", Toast.LENGTH_SHORT).show()
            clearStuckOverlays(webView)
            injectCustomCss(webView)
        }
        gridBtn.setTextColor(if (isGridMode) Color.parseColor("#FF4500") else Color.WHITE)

        bottomBar.addView(backBtn)
        bottomBar.addView(homeBtn)
        bottomBar.addView(sortBtn)
        bottomBar.addView(loginBtn)
        bottomBar.addView(gridBtn)

        rootLayout.addView(swipeRefresh)
        rootLayout.addView(bottomBar)
        setContentView(rootLayout)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowContentAccess = true
            allowFileAccess = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(false)
            userAgentString = userAgentString.replace("; wv", "")
        }

        webView.webChromeClient = WebChromeClient()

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
                clearStuckOverlays(webView)
                if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    finish()
                }
            }
        })
    }

    private fun clearStuckOverlays(view: WebView?) {
        val js = """
            (function() {
                document.body.style.removeProperty('overflow');
                document.documentElement.style.removeProperty('overflow');
                document.querySelectorAll('shreddit-overlay-display, .rpl-bottom-sheet-backdrop').forEach(function(el) {
                    if (!el.innerText || el.innerText.trim().length === 0) {
                        el.style.display = 'none';
                        el.style.pointerEvents = 'none';
                    }
                });
            })();
        """.trimIndent()
        view?.evaluateJavascript(js, null)
    }

    private fun injectCustomCss(view: WebView?) {
        val gridCss = if (isGridMode) {
            """
            shreddit-feed {
                display: block !important;
                column-count: 2 !important;
                column-gap: 6px !important;
                padding: 4px !important;
            }
            shreddit-feed > hr,
            shreddit-feed > shreddit-ad-post,
            shreddit-feed > shreddit-async-loader {
                display: none !important;
            }
            shreddit-feed > faceplate-partial:not(:last-of-type) {
                display: none !important;
            }
            shreddit-feed > article,
            shreddit-feed > shreddit-post {
                display: flex !important;
                flex-direction: column !important;
                break-inside: avoid !important;
                -webkit-column-break-inside: avoid !important;
                width: 100% !important;
                box-sizing: border-box !important;
                border-radius: 8px !important;
                margin: 0 0 6px 0 !important;
                padding: 4px !important;
                background: #131b1e !important;
            }
            shreddit-feed shreddit-post [slot="post-media-container"],
            shreddit-feed shreddit-post [slot="thumbnail"],
            shreddit-feed shreddit-post img,
            shreddit-feed shreddit-post video {
                order: -1 !important;
                width: 100% !important;
                max-height: 150px !important;
                object-fit: cover !important;
                border-radius: 6px !important;
            }
            shreddit-feed shreddit-post [slot="title"],
            shreddit-feed shreddit-post h1,
            shreddit-feed shreddit-post h2,
            shreddit-feed shreddit-post h3,
            shreddit-feed shreddit-post a[slot="title"] {
                font-size: 11px !important;
                line-height: 1.25 !important;
                display: -webkit-box !important;
                -webkit-line-clamp: 2 !important;
                -webkit-box-orient: vertical !important;
                overflow: hidden !important;
                margin: 4px 0 2px 0 !important;
            }
            shreddit-feed shreddit-post [slot="text-body"],
            shreddit-feed shreddit-post [slot="credit-bar"] shreddit-join-button {
                display: none !important;
            }
            shreddit-feed shreddit-post [slot="credit-bar"] {
                font-size: 9px !important;
                opacity: 0.8 !important;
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
            shreddit-async-loader[bundlename="get_app_button"],
            xpromo-bottom-bar,
            configured-xpromo-banner,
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

                function shrinkVoteBars() {
                    if (!${if (isGridMode) "true" else "false"}) return;
                    document.querySelectorAll('shreddit-feed shreddit-post').forEach(function(post) {
                        if (post.shadowRoot && !post.shadowRoot.getElementById('compact-vote-style')) {
                            var s = document.createElement('style');
                            s.id = 'compact-vote-style';
                            s.textContent = `
                                [data-testid="action-row"],
                                .action-row,
                                [slot="action-bar"],
                                div:has(> button[aria-label*="upvote"]),
                                div:has(> faceplate-number) {
                                    transform: scale(0.72) !important;
                                    transform-origin: left center !important;
                                    margin-top: -2px !important;
                                    margin-bottom: -6px !important;
                                }
                            `;
                            post.shadowRoot.appendChild(s);
                        }
                        post.querySelectorAll('[data-testid="action-row"], .action-row, [slot="action-bar"]').forEach(function(bar) {
                            bar.style.setProperty('transform', 'scale(0.72)', 'important');
                            bar.style.setProperty('transform-origin', 'left center', 'important');
                            bar.style.setProperty('margin-top', '-2px', 'important');
                            bar.style.setProperty('margin-bottom', '-6px', 'important');
                        });
                    });
                }

                function cleanSafe() {
                    document.querySelectorAll('button, a').forEach(function(el) {
                        var t = (el.innerText || '').trim();
                        if (t === 'View more comments' && !el.dataset.autoClicked) {
                            el.dataset.autoClicked = '1';
                            el.click();
                        }
                        if (t === 'Open App') {
                            el.style.setProperty('display', 'none', 'important');
                        }
                    });

                    document.querySelectorAll('section, aside').forEach(function(el) {
                        var t = (el.innerText || '').trim();
                        if (t.startsWith('People also ask about')) {
                            el.style.setProperty('display', 'none', 'important');
                        }
                    });

                    shrinkVoteBars();
                }

                applyStyle();
                cleanSafe();

                if (!window._redditSafeObserver) {
                    var timer = null;
                    window._redditSafeObserver = new MutationObserver(function() {
                        if (timer) return;
                        timer = setTimeout(function() {
                            timer = null;
                            cleanSafe();
                        }, 300);
                    });
                    window._redditSafeObserver.observe(document.documentElement, { childList: true, subtree: true });
                }
            })();
        """.trimIndent()

        view?.evaluateJavascript(js, null)
    }
}
