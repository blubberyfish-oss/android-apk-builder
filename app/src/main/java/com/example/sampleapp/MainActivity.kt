package com.example.sampleapp

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var swipeRefresh: SwipeRefreshLayout
    private lateinit var sortBtn: Button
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

    inner class AndroidBridge {
        @JavascriptInterface
        fun setSwipeRefreshEnabled(enabled: Boolean) {
            runOnUiThread {
                if (::swipeRefresh.isInitialized) {
                    swipeRefresh.isEnabled = enabled
                }
            }
        }

        @JavascriptInterface
        fun copyDomDump(text: String) {
            runOnUiThread {
                val cb = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cb.setPrimaryClip(ClipData.newPlainText("RedditDOM", text))
                Toast.makeText(this@MainActivity, "DOM copied (${text.length} chars) — paste it in chat", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun dumpCurrentDom() {
        val js = """
            (function() {
                try {
                    var info = {
                        url: window.location.href,
                        scrollY: window.scrollY,
                        gridOn: document.documentElement.classList.contains('rw-grid-on'),
                        postCount: document.querySelectorAll('shreddit-post').length
                    };

                    var post = document.querySelector('shreddit-post');
                    if (post) {
                        info.postAttrs = {};
                        ['id', 'permalink', 'content-href', 'post-type', 'subreddit-prefixed-name'].forEach(function(a) {
                            info.postAttrs[a] = post.getAttribute(a);
                        });

                        info.lightChildren = Array.from(post.children).map(function(el) {
                            return el.tagName.toLowerCase() +
                                (el.getAttribute('slot') ? '[slot="' + el.getAttribute('slot') + '"]' : '') +
                                (el.id ? '#' + el.id : '');
                        });

                        var lightDiv = post.querySelector(':scope > div');
                        if (lightDiv) {
                            info.lightDivChildren = Array.from(lightDiv.children).map(function(el) {
                                return el.tagName.toLowerCase() +
                                    (el.className && typeof el.className === 'string' ? '.' + el.className.trim().split(/\s+/).slice(0, 3).join('.') : '') +
                                    (el.getAttribute('slot') ? '[slot="' + el.getAttribute('slot') + '"]' : '');
                            });
                        }

                        if (post.shadowRoot) {
                            info.shadowChildren = Array.from(post.shadowRoot.children).map(function(el) {
                                return el.tagName.toLowerCase() +
                                    (el.className && typeof el.className === 'string' ? '.' + el.className.trim().split(/\s+/).slice(0, 3).join('.') : '') +
                                    (el.getAttribute('data-testid') ? '[data-testid="' + el.getAttribute('data-testid') + '"]' : '');
                            });
                        } else {
                            info.shadowChildren = 'NO_SHADOW_ROOT';
                        }

                        var imgs = [];
                        function scanImgs(root) {
                            if (!root || !root.querySelectorAll) return;
                            root.querySelectorAll('img').forEach(function(img) {
                                var r = img.getBoundingClientRect();
                                imgs.push({
                                    src: (img.currentSrc || img.src || '').slice(0, 120),
                                    w: Math.round(r.width),
                                    h: Math.round(r.height),
                                    top: Math.round(r.top)
                                });
                            });
                            root.querySelectorAll('*').forEach(function(el) {
                                if (el.shadowRoot) scanImgs(el.shadowRoot);
                            });
                        }
                        scanImgs(post);
                        info.images = imgs.slice(0, 6);

                        var gallery = post.querySelector('gallery-carousel, shreddit-gallery');
                        info.hasGallery = !!gallery;
                    } else {
                        info.error = 'NO shreddit-post found';
                    }

                    window.AndroidBridge.copyDomDump(JSON.stringify(info, null, 2));
                } catch (err) {
                    window.AndroidBridge.copyDomDump('DUMP_ERROR: ' + (err && err.stack ? err.stack : err));
                }
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    private fun saveSubredditSort(subreddit: String, sortSuffix: String) {
        prefs.edit().putString("sort_sub_${subreddit.lowercase()}", sortSuffix).apply()
    }

    private fun getSubredditSortUrl(subreddit: String): String {
        val saved = prefs.getString("sort_sub_${subreddit.lowercase()}", "") ?: ""
        return if (saved.isNotEmpty()) {
            "https://www.reddit.com/r/$subreddit/$saved"
        } else {
            "https://www.reddit.com/r/$subreddit/"
        }
    }

    private fun sortSuffixToLabel(suffix: String): String {
        return when {
            suffix.startsWith("new") -> "New"
            suffix.startsWith("top/?t=day") -> "Top·D"
            suffix.startsWith("top/?t=week") -> "Top·W"
            suffix.startsWith("rising") -> "Rising"
            suffix.startsWith("hot") -> "Hot"
            suffix.startsWith("best") -> "Best"
            else -> ""
        }
    }

    private fun getActiveSortLabel(url: String?): String {
        val currentUrl = url ?: ""
        val subMatch = Regex("reddit\\.com/r/([^/?#]+)").find(currentUrl)
        val sub = subMatch?.groupValues?.get(1)
        val isSub = sub != null && !sub.equals("popular", true) && !sub.equals("all", true)

        return when {
            currentUrl.contains("/top/") && currentUrl.contains("t=week") -> "Top·W"
            currentUrl.contains("/top/") -> "Top·D"
            currentUrl.contains("/new/") || currentUrl.endsWith("/new") -> "New"
            currentUrl.contains("/rising/") || currentUrl.endsWith("/rising") -> "Rising"
            currentUrl.contains("/hot/") || currentUrl.endsWith("/hot") -> "Hot"
            currentUrl.contains("/best/") || currentUrl.endsWith("/best") -> "Best"
            isSub -> {
                val saved = prefs.getString("sort_sub_${sub!!.lowercase()}", "") ?: ""
                sortSuffixToLabel(saved)
            }
            else -> ""
        }
    }

    private fun updateSortButtonLabel(url: String?) {
        if (!::sortBtn.isInitialized) return
        val label = getActiveSortLabel(url)
        runOnUiThread {
            sortBtn.text = if (label.isNotEmpty()) "Sort: $label" else "Sort"
        }
    }

    private fun maybeRedirectBareSubreddit(view: WebView?, url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val uri = Uri.parse(url)
        val host = uri.host ?: return false
        if (!host.contains("reddit.com")) return false

        val path = uri.path ?: ""
        val bareSubMatch = Regex("^/r/([^/?#]+)/?$").find(path) ?: return false
        val sub = bareSubMatch.groupValues[1]
        if (sub.equals("popular", true) || sub.equals("all", true)) return false

        val hasSortQuery = uri.getQueryParameter("t") != null || uri.getQueryParameter("sort") != null
        if (hasSortQuery) return false

        val savedSort = prefs.getString("sort_sub_${sub.lowercase()}", "") ?: ""
        if (savedSort.isNotEmpty()) {
            view?.loadUrl("https://www.reddit.com/r/$sub/$savedSort")
            return true
        }
        return false
    }

    private fun normalizeUrlForHistory(url: String?): String {
        if (url.isNullOrBlank()) return ""
        return url.substringBefore("#").substringBefore("?").trimEnd('/')
    }

    private fun goBackCleanly() {
        clearStuckOverlays(webView)
        val list = webView.copyBackForwardList()
        val currentIdx = list.currentIndex
        if (currentIdx <= 0) {
            finish()
            return
        }
        val currentNorm = normalizeUrlForHistory(list.getItemAtIndex(currentIdx)?.url)
        var targetIdx = currentIdx - 1

        while (targetIdx >= 0) {
            val candidateUrl = list.getItemAtIndex(targetIdx)?.url
            val candidateNorm = normalizeUrlForHistory(candidateUrl)
            if (candidateNorm.isNotEmpty() && candidateNorm != currentNorm) {
                break
            }
            targetIdx--
        }

        if (targetIdx >= 0) {
            webView.goBackOrForward(targetIdx - currentIdx)
        } else {
            finish()
        }
    }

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
        webView.addJavascriptInterface(AndroidBridge(), "AndroidBridge")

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
                webView.scrollY > 0 || webView.canScrollVertically(-1)
            }
        }

        val divider = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                1
            )
            setBackgroundColor(Color.parseColor("#1E2C32"))
        }

        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setBackgroundColor(Color.parseColor("#0F171A"))
            gravity = Gravity.CENTER_VERTICAL
            setPadding(8, 10, 8, 10)
            elevation = 12f
        }

        fun makeNavButton(label: String, onClick: () -> Unit): Button {
            val bgShape = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 999f
                setColor(Color.TRANSPARENT)
            }
            val mask = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 999f
                setColor(Color.WHITE)
            }
            val ripple = RippleDrawable(
                ColorStateList.valueOf(Color.parseColor("#33FFFFFF")),
                bgShape,
                mask
            )
            return Button(this).apply {
                text = label
                textSize = 11f
                letterSpacing = 0.01f
                setTextColor(Color.parseColor("#E3ECEF"))
                background = ripple
                stateListAnimator = null
                isAllCaps = false
                minHeight = 0
                minimumHeight = 0
                setPadding(4, 18, 4, 18)
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1f
                ).apply {
                    setMargins(2, 0, 2, 0)
                }
                setOnClickListener { onClick() }
            }
        }

        val backBtn = makeNavButton("Back") {
            goBackCleanly()
        }
        backBtn.setOnLongClickListener {
            clearStuckOverlays(webView)
            Toast.makeText(this, "Cleared overlays", Toast.LENGTH_SHORT).show()
            true
        }

        val subsBtn = makeNavButton("Subs") {
            showSubsDialog()
        }

        sortBtn = makeNavButton("Sort") {
            val currentUrl = webView.url ?: ""
            val subMatch = Regex("reddit\\.com/r/([^/?#]+)").find(currentUrl)
            val currentSub = subMatch?.groupValues?.get(1)
            val isSubreddit = currentSub != null && !currentSub.equals("popular", true) && !currentSub.equals("all", true)
            val activeLabel = getActiveSortLabel(currentUrl)

            val rawLabels = if (isSubreddit) {
                listOf("Hot", "New", "Top (Today)", "Top (Week)", "Rising")
            } else {
                listOf("Best", "Hot", "New", "Top (Today)", "Popular")
            }

            val shortKeys = if (isSubreddit) {
                listOf("Hot", "New", "Top·D", "Top·W", "Rising")
            } else {
                listOf("Best", "Hot", "New", "Top·D", "Popular")
            }

            val labels = rawLabels.mapIndexed { i, text ->
                if (activeLabel.isNotEmpty() && shortKeys[i] == activeLabel) "$text  • Active" else text
            }

            val subSuffixes = listOf(
                "hot/",
                "new/",
                "top/?t=day",
                "top/?t=week",
                "rising/"
            )

            val urls = if (isSubreddit) {
                subSuffixes.map { "https://www.reddit.com/r/$currentSub/$it" }
            } else {
                listOf(
                    "https://www.reddit.com/best/",
                    "https://www.reddit.com/hot/",
                    "https://www.reddit.com/new/",
                    "https://www.reddit.com/top/?t=day",
                    "https://www.reddit.com/r/popular/"
                )
            }

            showStyledMenu(
                if (isSubreddit) "Sort r/$currentSub" else "Sort / Feed",
                labels
            ) { which ->
                clearStuckOverlays(webView)
                clearDesktopCookies(CookieManager.getInstance())
                if (isSubreddit && currentSub != null) {
                    saveSubredditSort(currentSub, subSuffixes[which])
                }
                updateSortButtonLabel(urls[which])
                webView.loadUrl(urls[which])
            }
        }

        val searchBtn = makeNavButton("Search") {
            showSearchDialog()
        }

        val dumpBtn = makeNavButton("Dump") {
            dumpCurrentDom()
        }

        acctBtn = makeNavButton("Acct $currentAccount") {
            showAccountDialog()
        }

        bottomBar.addView(backBtn)
        bottomBar.addView(subsBtn)
        bottomBar.addView(sortBtn)
        bottomBar.addView(searchBtn)
        bottomBar.addView(dumpBtn)
        bottomBar.addView(acctBtn)

        rootLayout.addView(swipeRefresh)
        rootLayout.addView(divider)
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
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            userAgentString = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
        }

        webView.webChromeClient = WebChromeClient()

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(webView, true)
        clearDesktopCookies(cm)

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url ?: return false
                val host = url.host ?: return false

                if (url.path == "/media") {
                    val rawImg = url.getQueryParameter("url")
                    if (!rawImg.isNullOrBlank()) {
                        view?.loadUrl(rawImg)
                        return true
                    }
                }

                if (host.contains("reddit.com")) {
                    if (maybeRedirectBareSubreddit(view, url.toString())) {
                        return true
                    }
                    return false
                }

                if (host.contains("redd.it") || host.contains("redgifs.com")) {
                    return false
                }

                return try {
                    startActivity(Intent(Intent.ACTION_VIEW, url))
                    true
                } catch (e: Exception) {
                    false
                }
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                if (!isReload && !url.isNullOrBlank() && url != view?.url) {
                    if (maybeRedirectBareSubreddit(view, url)) {
                        return
                    }
                }
                updateSortButtonLabel(url)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (url != null && url.contains("reddit.com/media?")) {
                    val rawImg = Uri.parse(url).getQueryParameter("url")
                    if (!rawImg.isNullOrBlank()) {
                        view?.loadUrl(rawImg)
                        return
                    }
                }
                super.onPageFinished(view, url)
                swipeRefresh.isRefreshing = false
                swipeRefresh.isEnabled = true
                clearDesktopCookies(CookieManager.getInstance())
                saveCookiesForAccount(currentAccount)
                recordHistoryIfPost(url, view?.title)
                updateSortButtonLabel(url)
                injectCustomCss(view)
            }
        }

        webView.loadUrl("https://www.reddit.com/best/")
        updateSortButtonLabel("https://www.reddit.com/best/")

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                goBackCleanly()
            }
        })
    }

    private fun makePillRipple(fillHex: String, cornerRadiusPx: Float = 28f): RippleDrawable {
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = cornerRadiusPx
            setColor(Color.parseColor(fillHex))
        }
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = cornerRadiusPx
            setColor(Color.WHITE)
        }
        return RippleDrawable(
            ColorStateList.valueOf(Color.parseColor("#33FFFFFF")),
            bg,
            mask
        )
    }

    private fun showStyledMenu(
        title: String,
        items: List<String>,
        footerText: String? = null,
        onFooterClick: (() -> Unit)? = null,
        onSelect: (Int) -> Unit
    ) {
        val containerBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 48f
            setColor(Color.parseColor("#131D22"))
            setStroke(2, Color.parseColor("#24363E"))
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = containerBg
            setPadding(24, 30, 24, 24)
        }

        val titleView = TextView(this).apply {
            text = title
            textSize = 16f
            setTextColor(Color.parseColor("#F0F6F8"))
            setPadding(16, 4, 16, 18)
            paint.isFakeBoldText = true
        }
        container.addView(titleView)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        val listLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        val dialog = AlertDialog.Builder(this)
            .setView(container)
            .create()

        items.forEachIndexed { index, label ->
            val row = TextView(this).apply {
                text = label
                textSize = 14f
                setTextColor(Color.parseColor("#E3ECEF"))
                background = makePillRipple("#1A272D", 28f)
                setPadding(28, 26, 28, 26)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    setMargins(0, 6, 0, 6)
                }
                setOnClickListener {
                    dialog.dismiss()
                    onSelect(index)
                }
            }
            listLayout.addView(row)
        }

        scroll.addView(listLayout)
        container.addView(scroll)

        if (!footerText.isNullOrEmpty() && onFooterClick != null) {
            val footerBtn = TextView(this).apply {
                text = footerText
                textSize = 13f
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#F28B82"))
                background = makePillRipple("#231A1D", 28f)
                setPadding(24, 22, 24, 22)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    setMargins(0, 14, 0, 0)
                }
                setOnClickListener {
                    dialog.dismiss()
                    onFooterClick()
                }
            }
            container.addView(footerBtn)
        }

        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
        }
        dialog.show()
    }

    private fun showStyledInputDialog(
        title: String,
        hint: String,
        confirmLabel: String,
        onConfirm: (String) -> Unit
    ) {
        val containerBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 48f
            setColor(Color.parseColor("#131D22"))
            setStroke(2, Color.parseColor("#24363E"))
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = containerBg
            setPadding(28, 30, 28, 24)
        }

        val titleView = TextView(this).apply {
            text = title
            textSize = 16f
            setTextColor(Color.parseColor("#F0F6F8"))
            setPadding(8, 4, 8, 18)
            paint.isFakeBoldText = true
        }
        container.addView(titleView)

        val inputBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 24f
            setColor(Color.parseColor("#1A272D"))
            setStroke(2, Color.parseColor("#2E434D"))
        }

        val input = EditText(this).apply {
            this.hint = hint
            setHintTextColor(Color.parseColor("#7D949E"))
            setTextColor(Color.parseColor("#F0F6F8"))
            textSize = 14f
            setSingleLine(true)
            background = inputBg
            setPadding(28, 24, 28, 24)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(0, 0, 0, 20)
            }
        }
        container.addView(input)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }

        val dialog = AlertDialog.Builder(this)
            .setView(container)
            .create()

        val cancelBtn = TextView(this).apply {
            text = "Cancel"
            textSize = 13f
            setTextColor(Color.parseColor("#A5B8C0"))
            background = makePillRipple("#1A272D", 24f)
            setPadding(32, 20, 32, 20)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(0, 0, 12, 0)
            }
            setOnClickListener { dialog.dismiss() }
        }

        val confirmBtn = TextView(this).apply {
            text = confirmLabel
            textSize = 13f
            paint.isFakeBoldText = true
            setTextColor(Color.parseColor("#0B1416"))
            background = makePillRipple("#D7E8EE", 24f)
            setPadding(36, 20, 36, 20)
            setOnClickListener {
                val text = input.text.toString().trim()
                dialog.dismiss()
                if (text.isNotEmpty()) {
                    onConfirm(text)
                }
            }
        }

        btnRow.addView(cancelBtn)
        btnRow.addView(confirmBtn)
        container.addView(btnRow)

        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.CENTER)
        }
        dialog.show()
    }

    private fun recordHistoryIfPost(url: String?, rawTitle: String?) {
        if (url.isNullOrBlank() || !url.contains("/comments/")) return
        val cleanUrl = url.substringBefore("#")
        val cleanTitle = rawTitle
            ?.replace(Regex("\\s*:\\s*r/[^\\s]+$"), "")
            ?.replace(Regex("\\s*-\\s*Reddit$"), "")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: cleanUrl

        val historyStr = prefs.getString("viewed_history", "[]") ?: "[]"
        val oldArr = try { JSONArray(historyStr) } catch (e: Exception) { JSONArray() }
        val newArr = JSONArray()

        val entry = JSONObject().apply {
            put("title", cleanTitle)
            put("url", cleanUrl)
            put("time", System.currentTimeMillis())
        }
        newArr.put(entry)

        for (i in 0 until oldArr.length()) {
            if (newArr.length() >= 100) break
            val item = oldArr.optJSONObject(i) ?: continue
            if (item.optString("url") != cleanUrl) {
                newArr.put(item)
            }
        }

        prefs.edit().putString("viewed_history", newArr.toString()).apply()
    }

    private fun showHistoryDialog() {
        val historyStr = prefs.getString("viewed_history", "[]") ?: "[]"
        val arr = try { JSONArray(historyStr) } catch (e: Exception) { JSONArray() }

        if (arr.length() == 0) {
            Toast.makeText(this, "No viewed posts yet", Toast.LENGTH_SHORT).show()
            return
        }

        val labels = List(arr.length()) { i ->
            val item = arr.optJSONObject(i)
            val title = item?.optString("title", "Post") ?: "Post"
            if (title.length > 70) title.take(67) + "..." else title
        }

        showStyledMenu(
            title = "History (${arr.length()} posts)",
            items = labels,
            footerText = "Clear History",
            onFooterClick = {
                prefs.edit().remove("viewed_history").apply()
                Toast.makeText(this, "History cleared", Toast.LENGTH_SHORT).show()
            }
        ) { which ->
            val url = arr.optJSONObject(which)?.optString("url")
            if (!url.isNullOrEmpty()) {
                clearStuckOverlays(webView)
                webView.loadUrl(url)
            }
        }
    }

    private fun clearDesktopCookies(cm: CookieManager) {
        blockedDesktopCookies.forEach { name ->
            cm.setCookie("https://www.reddit.com", "$name=; Max-Age=0; Domain=.reddit.com; Path=/")
        }
        cm.flush()
    }

    private fun showSearchDialog() {
        showStyledInputDialog(
            title = "Search Reddit",
            hint = "Search Reddit...",
            confirmLabel = "Search"
        ) { query ->
            clearStuckOverlays(webView)
            webView.loadUrl("https://www.reddit.com/search/?q=${Uri.encode(query)}")
        }
    }

    private fun showSubsDialog() {
        val cacheKey = "synced_subs_acct_$currentAccount"
        val synced = prefs.getStringSet(cacheKey, emptySet())
            ?.toMutableList()
            ?.sortedBy { it.lowercase() }
            ?: emptyList()

        val menuItems = mutableListOf(
            "Home",
            "Popular",
            "All",
            "History (Viewed Posts)",
            "↻ Sync My Subscriptions (Acct $currentAccount)",
            "Go to r/..."
        )
        synced.forEach { menuItems.add("r/$it") }

        showStyledMenu("Subreddits (${synced.size} synced)", menuItems) { which ->
            clearStuckOverlays(webView)
            when (which) {
                0 -> webView.loadUrl("https://www.reddit.com/best/")
                1 -> webView.loadUrl("https://www.reddit.com/r/popular/")
                2 -> webView.loadUrl("https://www.reddit.com/r/all/")
                3 -> showHistoryDialog()
                4 -> syncMySubreddits()
                5 -> showGoToSubredditDialog()
                else -> {
                    val sub = menuItems[which].removePrefix("r/")
                    clearDesktopCookies(CookieManager.getInstance())
                    webView.loadUrl(getSubredditSortUrl(sub))
                }
            }
        }
    }

    private fun syncMySubreddits() {
        Toast.makeText(this, "Syncing subscriptions...", Toast.LENGTH_SHORT).show()
        val js = """
            (function() {
                window._syncedSubsResult = 'PENDING';
                fetch('https://www.reddit.com/subreddits/mine/subscriber.json?limit=100', {
                    credentials: 'include',
                    headers: { 'Accept': 'application/json' }
                })
                    .then(function(r) {
                        if (!r.ok) throw new Error('HTTP ' + r.status);
                        return r.json();
                    })
                    .then(function(data) {
                        var list = (data && data.data && data.data.children) ? data.data.children : [];
                        return list.map(function(c) { return c.data.display_name; });
                    })
                    .then(function(names) {
                        window._syncedSubsResult = JSON.stringify(names);
                    })
                    .catch(function(err) {
                        window._syncedSubsResult = 'ERROR:' + (err && err.message ? err.message : 'unknown');
                    });
                return 'STARTED';
            })();
        """.trimIndent()

        webView.evaluateJavascript(js) {
            pollSyncedSubs(attemptsLeft = 10)
        }
    }

    private fun pollSyncedSubs(attemptsLeft: Int) {
        if (attemptsLeft <= 0) {
            Toast.makeText(this, "Sync timed out. Try again on the Home feed.", Toast.LENGTH_SHORT).show()
            return
        }
        webView.postDelayed({
            webView.evaluateJavascript("window._syncedSubsResult || ''") { raw ->
                val cleaned = raw?.trim()?.removeSurrounding("\"")?.replace("\\\"", "\"") ?: ""
                if (cleaned == "PENDING" || cleaned.isEmpty()) {
                    pollSyncedSubs(attemptsLeft - 1)
                    return@evaluateJavascript
                }
                if (cleaned.startsWith("ERROR:")) {
                    Toast.makeText(this, "Sync failed (${cleaned.removePrefix("ERROR:")})", Toast.LENGTH_LONG).show()
                    return@evaluateJavascript
                }
                try {
                    val arr = JSONArray(cleaned)
                    val set = mutableSetOf<String>()
                    for (i in 0 until arr.length()) {
                        set.add(arr.getString(i))
                    }
                    prefs.edit().putStringSet("synced_subs_acct_$currentAccount", set).apply()
                    clearDesktopCookies(CookieManager.getInstance())
                    Toast.makeText(this, "Synced ${set.size} subreddits!", Toast.LENGTH_SHORT).show()
                    showSubsDialog()
                } catch (e: Exception) {
                    Toast.makeText(this, "Sync parse failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }, 500)
    }

    private fun showGoToSubredditDialog() {
        showStyledInputDialog(
            title = "Go to subreddit",
            hint = "e.g. AskReddit",
            confirmLabel = "Go"
        ) { raw ->
            val sub = raw.removePrefix("r/").removePrefix("/")
            if (sub.isNotEmpty()) {
                clearDesktopCookies(CookieManager.getInstance())
                webView.loadUrl(getSubredditSortUrl(sub))
            }
        }
    }

    private fun saveCookiesForAccount(accountNum: Int) {
        val cm = CookieManager.getInstance()
        val cookies = cm.getCookie("https://www.reddit.com") ?: ""
        prefs.edit().putString("cookies_acct_$accountNum", cookies).apply()
        cm.flush()
    }

    private fun switchToAccount(targetAccount: Int) {
        if (targetAccount == currentAccount) {
            Toast.makeText(this, "Already on Account $targetAccount", Toast.LENGTH_SHORT).show()
            return
        }
        saveCookiesForAccount(currentAccount)

        val cm = CookieManager.getInstance()
        val savedTargetCookies = prefs.getString("cookies_acct_$targetAccount", "") ?: ""

        cm.removeAllCookies {
            if (savedTargetCookies.isNotEmpty()) {
                savedTargetCookies.split(";").forEach { cookie ->
                    val trimmed = cookie.trim()
                    if (trimmed.isNotEmpty() && blockedDesktopCookies.none { trimmed.startsWith("$it=") }) {
                        cm.setCookie("https://www.reddit.com", "$trimmed; Domain=.reddit.com; Path=/")
                    }
                }
            }
            clearDesktopCookies(cm)
            currentAccount = targetAccount
            runOnUiThread {
                acctBtn.text = "Acct $currentAccount"
                Toast.makeText(this, "Switched to Account $targetAccount", Toast.LENGTH_SHORT).show()
                if (savedTargetCookies.isEmpty()) {
                    webView.loadUrl("https://www.reddit.com/login/")
                } else {
                    webView.loadUrl("https://www.reddit.com/best/")
                }
            }
        }
    }

    private fun showAccountDialog() {
        val gridLabel = if (isGridMode) "Grid Mode: ON  (Tap to turn OFF)" else "Grid Mode: OFF  (Tap to turn ON)"
        val labels = listOf(
            "Account 1${if (currentAccount == 1) "  • Active" else ""}",
            "Account 2${if (currentAccount == 2) "  • Active" else ""}",
            gridLabel,
            "History (Viewed Posts)",
            "Settings (Preferences)",
            "Login Page (Current Account)"
        )
        showStyledMenu("Accounts & Settings", labels) { which ->
            clearStuckOverlays(webView)
            when (which) {
                0 -> switchToAccount(1)
                1 -> switchToAccount(2)
                2 -> {
                    isGridMode = !isGridMode
                    Toast.makeText(this, if (isGridMode) "Grid ON" else "Grid OFF", Toast.LENGTH_SHORT).show()
                    injectCustomCss(webView)
                }
                3 -> showHistoryDialog()
                4 -> webView.loadUrl("https://www.reddit.com/settings/preferences")
                5 -> webView.loadUrl("https://www.reddit.com/login/")
            }
        }
    }

    private fun clearStuckOverlays(view: WebView?) {
        val js = """
            (function() {
                var bodyTop = parseInt(document.body.style.top || '0', 10) || 0;
                var restoreY = (document.body.style.position === 'fixed' && bodyTop < 0)
                    ? Math.abs(bodyTop)
                    : (window.scrollY || 0);

                try {
                    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', code: 'Escape', keyCode: 27, bubbles: true, cancelable: true }));
                    window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', code: 'Escape', keyCode: 27, bubbles: true, cancelable: true }));
                } catch (e) {}

                var s = document.getElementById('rw-scroll-unlock');
                if (!s && document.head) {
                    s = document.createElement('style');
                    s.id = 'rw-scroll-unlock';
                    s.textContent =
                        'html, body { ' +
                        '  touch-action: pan-y !important; ' +
                        '  pointer-events: auto !important; ' +
                        '}';
                    document.head.appendChild(s);
                }

                [document.documentElement, document.body, document.querySelector('shreddit-app')].forEach(function(node) {
                    if (!node || !node.style) return;
                    node.classList.remove('overflow-hidden', 'no-scroll', 'modal-open', 'rpl-bottom-sheet-open');
                    node.style.removeProperty('top');
                    node.style.removeProperty('overflow');
                    node.style.removeProperty('overflow-y');
                    node.style.removeProperty('position');
                    node.removeAttribute('inert');
                    node.removeAttribute('aria-hidden');
                });

                function nukeInRoot(root) {
                    if (!root || !root.querySelectorAll) return;

                    root.querySelectorAll('[inert]').forEach(function(el) {
                        el.removeAttribute('inert');
                    });

                    root.querySelectorAll('dialog[open]').forEach(function(d) {
                        try { d.close(); } catch (e) { d.removeAttribute('open'); }
                    });

                    root.querySelectorAll('button[aria-label*="close" i], button[aria-label*="dismiss" i]').forEach(function(btn) {
                        var r = btn.getBoundingClientRect();
                        if (r.width > 0 && r.height > 0 && btn.closest('shreddit-overlay-display, dialog, [role="dialog"], xpromo-bottom-bar, auth-flow-modal')) {
                            try { btn.click(); } catch (e) {}
                        }
                    });

                    root.querySelectorAll(
                        'shreddit-overlay-display, .rpl-bottom-sheet-backdrop, xpromo-bottom-bar, ' +
                        'shreddit-async-loader[bundlename*="xpromo"], auth-flow-modal, ' +
                        '[data-testid*="overlay"], [data-testid*="backdrop"], [data-testid*="modal"]'
                    ).forEach(function(el) {
                        if (el.querySelector && el.querySelector('shreddit-post, shreddit-feed, shreddit-comment-tree, main')) return;
                        el.style.setProperty('display', 'none', 'important');
                        el.style.setProperty('pointer-events', 'none', 'important');
                    });

                    var vh = window.innerHeight || 800;
                    var vw = window.innerWidth || 400;
                    root.querySelectorAll('*').forEach(function(el) {
                        var tag = (el.tagName || '').toLowerCase();
                        if (tag === 'html' || tag === 'body' || tag === 'main' ||
                            tag === 'shreddit-app' || tag === 'shreddit-feed' ||
                            tag === 'shreddit-post' || tag === 'shreddit-comment-tree') return;

                        if (el.querySelector && el.querySelector('shreddit-post, shreddit-feed, shreddit-comment-tree, main')) return;

                        var cs = window.getComputedStyle(el);
                        if (!cs) return;
                        if (cs.position === 'fixed') {
                            var r = el.getBoundingClientRect();
                            var z = parseInt(cs.zIndex, 10) || 0;
                            var coversBottom = (r.bottom >= vh - 20 && r.height >= vh * 0.25 && r.width >= vw * 0.7);
                            var coversScreen = (r.width >= vw * 0.8 && r.height >= vh * 0.8);
                            if ((coversBottom || coversScreen) && z >= 1) {
                                el.style.setProperty('display', 'none', 'important');
                                el.style.setProperty('pointer-events', 'none', 'important');
                            }
                        }
                        if (el.shadowRoot) {
                            nukeInRoot(el.shadowRoot);
                        }
                    });
                }

                nukeInRoot(document);

                if (restoreY > 0) {
                    setTimeout(function() { window.scrollTo(0, restoreY); }, 50);
                }
            })();
        """.trimIndent()
        view?.evaluateJavascript(js, null)
    }

    private fun injectCustomCss(view: WebView?) {
        val gridCss = if (isGridMode) {
            """
            html.rw-grid-on shreddit-feed {
                display: block !important;
                column-count: 2 !important;
                column-gap: 6px !important;
                padding: 4px !important;
                margin-top: 0px !important;
                overflow-anchor: none !important;
            }
            html.rw-grid-on shreddit-feed > faceplate-batch {
                display: contents !important;
            }
            html.rw-grid-on shreddit-feed > *:empty,
            html.rw-grid-on shreddit-feed > hr,
            html.rw-grid-on shreddit-feed > shreddit-ad-post,
            html.rw-grid-on shreddit-feed > shreddit-async-loader {
                display: none !important;
            }
            html.rw-grid-on shreddit-feed > article,
            html.rw-grid-on shreddit-feed > shreddit-post,
            html.rw-grid-on shreddit-feed > faceplate-batch > article,
            html.rw-grid-on shreddit-feed > faceplate-batch > shreddit-post {
                display: flex !important;
                flex-direction: column !important;
                break-inside: avoid !important;
                -webkit-column-break-inside: avoid !important;
                page-break-inside: avoid !important;
                min-width: 0 !important;
                width: 100% !important;
                box-sizing: border-box !important;
                border-radius: 10px !important;
                border: 1px solid #243036 !important;
                margin: 0 0 6px 0 !important;
                padding: 5px !important;
                background: #131b1e !important;
                overflow: hidden !important;
                position: relative !important;
            }
            /* Reorder inside the light-DOM wrapper div that holds credit bar, title, and media */
            html.rw-grid-on shreddit-feed shreddit-post > div {
                display: flex !important;
                flex-direction: column !important;
                width: 100% !important;
                min-width: 0 !important;
            }
            /* Stack link-post title + thumbnail vertically so text doesn't squeeze into a narrow column */
            html.rw-grid-on shreddit-feed shreddit-post[post-type="link"] > div > div,
            html.rw-grid-on shreddit-feed shreddit-post[post-type="link"] .flex-row {
                flex-direction: column !important;
                align-items: stretch !important;
            }
            html.rw-grid-on shreddit-feed shreddit-post [slot="post-media-container"],
            html.rw-grid-on shreddit-feed shreddit-post shreddit-blurred-container,
            html.rw-grid-on shreddit-feed shreddit-post [slot="thumbnail"],
            html.rw-grid-on shreddit-feed shreddit-post a[slot="thumbnail"],
            html.rw-grid-on shreddit-feed shreddit-post .post-media-container {
                order: 1 !important;
                width: 100% !important;
                max-width: 100% !important;
                max-height: 220px !important;
                overflow: hidden !important;
                border-radius: 8px !important;
                display: block !important;
                margin: 0 0 4px 0 !important;
                flex-shrink: 0 !important;
            }
            html.rw-grid-on shreddit-feed shreddit-post img:not([src*="profileIcon"]):not([src*="avatar"]):not([src*="communityIcon"]),
            html.rw-grid-on shreddit-feed shreddit-post video {
                width: 100% !important;
                height: auto !important;
                max-height: 220px !important;
                object-fit: cover !important;
                border-radius: 8px !important;
                display: block !important;
            }
            html.rw-grid-on shreddit-feed shreddit-post [slot="credit-bar"],
            html.rw-grid-on shreddit-feed shreddit-post .credit-bar {
                order: 2 !important;
                width: 100% !important;
                margin-top: 2px !important;
                font-size: 10px !important;
            }
            html.rw-grid-on shreddit-feed shreddit-post [slot="title"],
            html.rw-grid-on shreddit-feed shreddit-post a[slot="title"],
            html.rw-grid-on shreddit-feed shreddit-post h1,
            html.rw-grid-on shreddit-feed shreddit-post h2,
            html.rw-grid-on shreddit-feed shreddit-post h3 {
                order: 3 !important;
                width: 100% !important;
                min-width: 0 !important;
                font-size: 11px !important;
                line-height: 1.25 !important;
                display: -webkit-box !important;
                -webkit-line-clamp: 2 !important;
                -webkit-box-orient: vertical !important;
                overflow: hidden !important;
                margin: 3px 0 2px 0 !important;
                word-break: normal !important;
                overflow-wrap: break-word !important;
            }
            html.rw-grid-on shreddit-feed shreddit-post [slot="text-body"],
            html.rw-grid-on shreddit-feed shreddit-post shreddit-join-button {
                display: none !important;
            }
            """
        } else {
            ""
        }

        val css = """
            html, body, shreddit-app, shreddit-feed {
                overflow-anchor: none !important;
            }
            shreddit-app,
            shreddit-app > *,
            #subgrid-container,
            main#main-content,
            [data-testid="main-content"],
            shreddit-feed {
                padding-top: 0px !important;
                margin-top: 0px !important;
                --shreddit-header-height: 0px !important;
                --shreddit-header-large-height: 0px !important;
            }
            gallery-carousel, shreddit-gallery {
                touch-action: pan-x pan-y pinch-zoom !important;
            }
            shreddit-app-header,
            reddit-header-large,
            reddit-header-small,
            header.v2,
            [data-testid="frontpage-sidebar"],
            shreddit-sort-dropdown,
            #subgrid-container > .masthead,
            shreddit-ad-post,
            shreddit-dynamic-ad-link,
            shreddit-comments-page-ad,
            shreddit-async-loader[bundlename="bottom_bar_xpromo"],
            shreddit-async-loader[bundlename="get_app_button"],
            shreddit-async-loader[bundlename="xpromo_bottom_bar"],
            shreddit-async-loader[bundlename="xpromo_nsfw_blocking_modal"],
            xpromo-bottom-bar,
            configured-xpromo-banner,
            a[href="#main-content"],
            [data-testid="skip-to-main-content"],
            .skip-to-main-content {
                display: none !important;
                pointer-events: none !important;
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

                function updateGridClass() {
                    var path = window.location.pathname || '/';
                    var isProfile = (path.indexOf('/user/') === 0 || path.indexOf('/u/') === 0);
                    var shouldGrid = ${if (isGridMode) "true" else "false"} && !isProfile;
                    document.documentElement.classList.toggle('rw-grid-on', shouldGrid);
                }

                function selectFollowingTab() {
                    var path = window.location.pathname || '/';
                    if (path !== '/' && path !== '/best/' && path !== '/best') return;
                    if (window._followingTabClicked) return;

                    document.querySelectorAll('a, button, [role="tab"]').forEach(function(el) {
                        var t = (el.innerText || '').trim();
                        if (t === 'Following' && !window._followingTabClicked) {
                            window._followingTabClicked = true;
                            el.click();
                        }
                    });
                }

                function setSwipeRefresh(enabled) {
                    try {
                        if (window.AndroidBridge && window.AndroidBridge.setSwipeRefreshEnabled) {
                            window.AndroidBridge.setSwipeRefreshEnabled(enabled);
                        }
                    } catch (e) {}
                }

                function enableNativeGalleryTouch() {
                    if (window._galleryTouchAdded) return;
                    window._galleryTouchAdded = true;

                    document.addEventListener('touchstart', function(e) {
                        var path = e.composedPath ? e.composedPath() : [];
                        var inGallery = path.some(function(el) {
                            var tag = (el.tagName || '').toLowerCase();
                            return tag === 'gallery-carousel' || tag === 'shreddit-gallery';
                        });
                        if (inGallery) {
                            setSwipeRefresh(false);
                        }
                    }, { passive: true });

                    document.addEventListener('touchend', function() {
                        setSwipeRefresh(true);
                    }, { passive: true });

                    document.addEventListener('touchcancel', function() {
                        setSwipeRefresh(true);
                    }, { passive: true });
                }

                function isRealControl(el) {
                    if (!el || !el.tagName) return false;
                    var tag = el.tagName.toLowerCase();
                    var role = el.getAttribute ? (el.getAttribute('role') || '') : '';
                    if (tag !== 'button' && role !== 'button') return false;

                    var label = ((el.getAttribute && el.getAttribute('aria-label')) || '').toLowerCase();
                    var text = (el.innerText || '').trim().toLowerCase();
                    var testid = ((el.getAttribute && el.getAttribute('data-testid')) || '').toLowerCase();

                    if (
                        label.includes('next') || label.includes('prev') ||
                        label.includes('right') || label.includes('left') ||
                        label.includes('upvote') || label.includes('downvote') ||
                        label.includes('comment') || label.includes('share') ||
                        label.includes('spoiler') || label.includes('nsfw') ||
                        text.includes('view spoiler') || text.includes('view nsfw') ||
                        testid.includes('spoiler') || testid.includes('nsfw')
                    ) {
                        return true;
                    }
                    return false;
                }

                function getFullResUrl(img, post) {
                    var src = img ? (img.currentSrc || img.src || '') : '';

                    if (src) {
                        try {
                            var u = new URL(src, window.location.href);
                            if (u.pathname === '/media' && u.searchParams.get('url')) {
                                return u.searchParams.get('url');
                            }
                            if (u.hostname === 'preview.redd.it' && u.pathname.match(/\.(jpe?g|png|gif|webp)$/i)) {
                                return 'https://i.redd.it' + u.pathname;
                            }
                        } catch (err) {}
                    }

                    if (post && !src) {
                        var contentHref = post.getAttribute('content-href') || '';
                        if (/\.(jpe?g|png|gif|webp)(\?|$)/i.test(contentHref) || contentHref.includes('i.redd.it')) {
                            return contentHref;
                        }
                    }

                    return src;
                }

                function collectImgsDeep(root, out) {
                    if (!root || !root.querySelectorAll) return;
                    root.querySelectorAll('img').forEach(function(img) {
                        if (img.currentSrc || img.src) out.push(img);
                    });
                    root.querySelectorAll('*').forEach(function(el) {
                        if (el.shadowRoot) collectImgsDeep(el.shadowRoot, out);
                    });
                }

                function findImgAtPoint(root, x, y) {
                    var imgs = [];
                    collectImgsDeep(root, imgs);
                    for (var i = 0; i < imgs.length; i++) {
                        var img = imgs[i];
                        var src = img.currentSrc || img.src || '';
                        if (src.indexOf('avatar') !== -1 || src.indexOf('communityIcon') !== -1 || src.indexOf('emoji') !== -1) continue;
                        var r = img.getBoundingClientRect();
                        if (r.width >= 100 && r.height >= 100 && x >= r.left && x <= r.right && y >= r.top && y <= r.bottom) {
                            return img;
                        }
                    }
                    return null;
                }

                function openPostFullResFromEvent(e, x, y) {
                    if ((window.location.pathname || '').indexOf('/comments/') === -1) return false;

                    var path = e.composedPath ? e.composedPath() : [];
                    if (path.some(isRealControl)) return false;

                    var inCommentsOrActions = path.some(function(el) {
                        var tag = (el.tagName || '').toLowerCase();
                        return tag === 'shreddit-comment-tree' || tag === 'shreddit-comment' || tag === 'shreddit-comments-page-tools';
                    });
                    if (inCommentsOrActions) return false;

                    var post = path.find(function(el) {
                        return el.tagName && el.tagName.toLowerCase() === 'shreddit-post';
                    }) || document.querySelector('shreddit-post');
                    if (!post) return false;

                    var img = findImgAtPoint(post, x, y);
                    if (!img) return false;

                    var fullRes = getFullResUrl(img, post);
                    if (!fullRes || fullRes.indexOf('http') !== 0) return false;

                    e.preventDefault();
                    e.stopPropagation();
                    e.stopImmediatePropagation();
                    window.location.assign(fullRes);
                    return true;
                }

                function interceptGridImageClicks() {
                    if (window._gridClickAdded) return;
                    window._gridClickAdded = true;

                    document.addEventListener('click', function(e) {
                        var path = e.composedPath ? e.composedPath() : [];
                        var post = path.find(function(el) {
                            return el.tagName && el.tagName.toLowerCase() === 'shreddit-post';
                        });
                        if (!post) return;

                        var inFeed = !!post.closest('shreddit-feed');
                        if (!inFeed) return;

                        if (path.some(isRealControl)) return;

                        var hitMedia = path.some(function(el) {
                            var tag = (el.tagName || '').toLowerCase();
                            if (tag === 'img' || tag === 'zoomable-img' || tag === 'shreddit-media-lightbox-listener' || tag === 'gallery-carousel' || tag === 'shreddit-gallery') {
                                return true;
                            }
                            if (el.getAttribute) {
                                var slot = el.getAttribute('slot');
                                if (slot === 'post-media-container' || slot === 'thumbnail') return true;
                            }
                            return false;
                        });
                        if (!hitMedia) return;

                        var linkEl = post.querySelector('a[slot="title"], a[href*="/comments/"]');
                        var permalink = post.getAttribute('permalink') || (linkEl ? linkEl.getAttribute('href') : '');
                        if (permalink) {
                            e.preventDefault();
                            e.stopPropagation();
                            e.stopImmediatePropagation();
                            window.location.href = new URL(permalink, window.location.origin).href;
                        }
                    }, true);
                }

                function interceptPostImageZoom() {
                    if (window._postImgZoomAdded) return;
                    window._postImgZoomAdded = true;

                    document.addEventListener('click', function(e) {
                        openPostFullResFromEvent(e, e.clientX, e.clientY);
                    }, true);

                    var tapX = 0;
                    var tapY = 0;
                    document.addEventListener('touchstart', function(e) {
                        if (e.touches.length === 1) {
                            tapX = e.touches[0].clientX;
                            tapY = e.touches[0].clientY;
                        }
                    }, { passive: true });

                    document.addEventListener('touchend', function(e) {
                        if (e.changedTouches.length !== 1) return;
                        var endX = e.changedTouches[0].clientX;
                        var endY = e.changedTouches[0].clientY;
                        if (Math.abs(endX - tapX) < 12 && Math.abs(endY - tapY) < 12) {
                            openPostFullResFromEvent(e, endX, endY);
                        }
                    }, true);
                }

                function shrinkVoteBars() {
                    if (!${if (isGridMode) "true" else "false"}) return;
                    var path = window.location.pathname || '/';
                    if (path.indexOf('/user/') === 0 || path.indexOf('/u/') === 0) return;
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
                                    transform: scale(0.55) !important;
                                    transform-origin: left center !important;
                                    margin-top: -4px !important;
                                    margin-bottom: -8px !important;
                                }
                            `;
                            post.shadowRoot.appendChild(s);
                        }
                        post.querySelectorAll('[data-testid="action-row"], .action-row, [slot="action-bar"]').forEach(function(bar) {
                            bar.style.setProperty('transform', 'scale(0.55)', 'important');
                            bar.style.setProperty('transform-origin', 'left center', 'important');
                            bar.style.setProperty('margin-top', '-4px', 'important');
                            bar.style.setProperty('margin-bottom', '-8px', 'important');
                        });
                    });
                }

                function cleanSafe() {
                    var vp = document.querySelector('meta[name="viewport"]');
                    if (vp && vp.content.indexOf('user-scalable=yes') === -1) {
                        vp.content = 'width=device-width, initial-scale=1, maximum-scale=5, user-scalable=yes';
                    }

                    updateGridClass();
                    document.body.style.removeProperty('overflow');
                    document.documentElement.style.removeProperty('overflow');

                    var isPostPage = (window.location.pathname || '').indexOf('/comments/') !== -1;
                    document.querySelectorAll('button, a').forEach(function(el) {
                        var t = (el.innerText || '').trim();
                        if (isPostPage && t === 'View more comments' && !el.dataset.autoClicked) {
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

                    selectFollowingTab();
                    shrinkVoteBars();
                }

                try { applyStyle(); } catch (e) {}
                try { enableNativeGalleryTouch(); } catch (e) {}
                try { interceptGridImageClicks(); } catch (e) {}
                try { interceptPostImageZoom(); } catch (e) {}
                try { cleanSafe(); } catch (e) {}

                if (!window._redditSafeObserver) {
                    var timer = null;
                    window._redditSafeObserver = new MutationObserver(function() {
                        if (timer) return;
                        timer = setTimeout(function() {
                            timer = null;
                            try { cleanSafe(); } catch (e) {}
                        }, 600);
                    });
                    window._redditSafeObserver.observe(document.documentElement, { childList: true, subtree: true });
                }
            })();
        """.trimIndent()

        view?.evaluateJavascript(js, null)
    }
}
