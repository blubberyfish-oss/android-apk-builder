package com.example.sampleapp

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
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
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import org.json.JSONArray

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var swipeRefresh: SwipeRefreshLayout
    private lateinit var acctBtn: Button
    private var isGridMode = true

    private val prefs by lazy { getSharedPreferences("reddit_wrap_accounts", Context.MODE_PRIVATE) }
    private var currentAccount: Int
        get() = prefs.getInt("active_account", 1)
        set(value) = prefs.edit().putInt("active_account", value).apply()

    private val blockedDesktopCookies = listOf(
        "mweb-no-redirect",
        "desktop_site",
        "reddit_desktop",
        "no_mweb",
        "redesign_optout"
    )

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        supportActionBar?.hide()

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
            setPadding(4, 6, 4, 6)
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

        val subsBtn = makeNavButton("Subs") {
            showSubsDialog()
        }

        val sortBtn = makeNavButton("Sort") {
            val currentUrl = webView.url ?: ""
            val subMatch = Regex("reddit\\.com/r/([^/?#]+)").find(currentUrl)
            val currentSub = subMatch?.groupValues?.get(1)
            val isSubreddit = currentSub != null && !currentSub.equals("popular", true) && !currentSub.equals("all", true)

            val labels = if (isSubreddit) {
                arrayOf("Hot", "New", "Top (Today)", "Top (Week)", "Rising")
            } else {
                arrayOf("Best", "Hot", "New", "Top (Today)", "Popular")
            }

            val urls = if (isSubreddit) {
                arrayOf(
                    "https://www.reddit.com/r/$currentSub/hot/",
                    "https://www.reddit.com/r/$currentSub/new/",
                    "https://www.reddit.com/r/$currentSub/top/?t=day",
                    "https://www.reddit.com/r/$currentSub/top/?t=week",
                    "https://www.reddit.com/r/$currentSub/rising/"
                )
            } else {
                arrayOf(
                    "https://www.reddit.com/best/",
                    "https://www.reddit.com/hot/",
                    "https://www.reddit.com/new/",
                    "https://www.reddit.com/top/?t=day",
                    "https://www.reddit.com/r/popular/"
                )
            }

            AlertDialog.Builder(this)
                .setTitle(if (isSubreddit) "Sort r/$currentSub" else "Sort / Feed")
                .setItems(labels) { _, which ->
                    clearStuckOverlays(webView)
                    clearDesktopCookies(CookieManager.getInstance())
                    webView.loadUrl(urls[which])
                }
                .show()
        }

        val searchBtn = makeNavButton("Search") {
            showSearchDialog()
        }

        acctBtn = makeNavButton("Acct $currentAccount") {
            showAccountDialog()
        }

        bottomBar.addView(backBtn)
        bottomBar.addView(subsBtn)
        bottomBar.addView(sortBtn)
        bottomBar.addView(searchBtn)
        bottomBar.addView(acctBtn)

        rootLayout.addView(swipeRefresh)
        rootLayout.addView(bottomBar)
        setContentView(rootLayout)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowContentAccess = true
            allowFileAccess = true
            useWideViewPort = false
            loadWithOverviewMode = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(false)
            userAgentString = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
        }

        webView.webChromeClient = WebChromeClient()

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(webView, true)
        clearDesktopCookies(cm)

        webView.webViewClient = object :
