package com.example.sampleapp

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        webView = WebView(this)
        setContentView(webView)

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
        val css = """
            shreddit-ad-post,
            shreddit-dynamic-ad-link,
            shreddit-comments-page-ad,
            shreddit-async-loader[bundlename="bottom_bar_xpromo"],
            shreddit-async-loader[bundlename*="xpromo"],
            shreddit-experience-tree,
            configured-xpromo-banner,
            xpromo-bottom-bar,
            .configured-xpromo-bottom-sheet,
            .rpl-bottom-sheet {
                display: none !important;
            }
            html, body {
                overflow: auto !important;
                position: static !important;
            }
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

                function hideAdsAndPrompts() {
                    // Remove known ad web components
                    document.querySelectorAll(
                        'shreddit-ad-post, shreddit-comments-page-ad, shreddit-dynamic-ad-link, xpromo-bottom-bar, configured-xpromo-banner'
                    ).forEach(function(el) {
                        el.style.setProperty('display', 'none', 'important');
                    });

                    // Catch rotated ad cards labeled "Ad" or "Promoted"
                    document.querySelectorAll('article, shreddit-post, [data-testid="post-container"]').forEach(function(post) {
                        if (post.getAttribute('data-is-ad') === 'true' || post.hasAttribute('is-promoted')) {
                            post.style.setProperty('display', 'none', 'important');
                            return;
                        }
                        var text = (post.innerText || '').slice(0, 120);
                        if (/\u2022\s*Ad\b/i.test(text) || post.querySelector('[data-adclicklocation], a[href*="ad.doubleclick.net"]')) {
                            post.style.setProperty('display', 'none', 'important');
                        }
                    });

                    // Hide the bottom "View in Reddit App" bar even if rendered in a generic container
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
                }

                applyStyle();
                hideAdsAndPrompts();

                if (!window._redditCleanupObserver) {
                    window._redditCleanupObserver = new MutationObserver(function() {
                        applyStyle();
                        hideAdsAndPrompts();
                    });
                    window._redditCleanupObserver.observe(document.documentElement, { childList: true, subtree: true });
                }
            })();
        """.trimIndent()

        view?.evaluateJavascript(js, null)
    }
}