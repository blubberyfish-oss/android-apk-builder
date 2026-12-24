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
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var swipeRefresh: SwipeRefreshLayout
    private lateinit var sortBtn: Button
    private lateinit var acctBtn: Button
    private var isGridMode = true

    private val baseHost = "https://old.reddit.com"

    private val prefs by lazy { getSharedPreferences("reddit_wrap_accounts", Context.MODE_PRIVATE) }
    private var currentAccount: Int
        get() = prefs.getInt("active_account", 1)
        set(value) = prefs.edit().putInt("active_account", value).apply()

    // Raw Gist URL (you can also override this anytime in Acct -> Edit Gist JS URL)
    private var gistJsUrl: String
        get() = prefs.getString("gist_js_url", "") ?: ""
        set(value) = prefs.edit().putString("gist_js_url", value.trim()).apply()

    @Volatile
    private var cachedRemoteJs: String? = null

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
                Toast.makeText(this@MainActivity, "DOM copied (${text.length} chars)", Toast.LENGTH_LONG).show()
            }
        }

        @JavascriptInterface
        fun isGridModeEnabled(): Boolean = isGridMode
    }

    private fun fetchAndInjectRemoteJs(view: WebView?, forceRefresh: Boolean = false) {
        val urlStr = gistJsUrl
        if (urlStr.isBlank()) {
            injectBuiltInJs(view)
            return
        }

        if (!forceRefresh && !cachedRemoteJs.isNullOrBlank()) {
            view?.evaluateJavascript(cachedRemoteJs!!, null)
            return
        }

        thread {
            try {
                val sep = if (urlStr.contains("?")) "&" else "?"
                val conn = URL("$urlStr${sep}_cb=${System.currentTimeMillis()}").openConnection() as HttpURLConnection
                conn.connectTimeout = 5000
                conn.readTimeout = 5000
                conn.setRequestProperty("Cache-Control", "no-cache")
                val code = conn.responseCode
                if (code in 200..299) {
                    val script = conn.inputStream.bufferedReader().use { it.readText() }
                    if (script.isNotBlank()) {
                        cachedRemoteJs = script
                        runOnUiThread {
                            view?.evaluateJavascript(script, null)
                        }
                        return@thread
                    }
                }
                runOnUiThread {
                    Toast.makeText(this, "Gist fetch HTTP $code — using fallback", Toast.LENGTH_SHORT).show()
                    injectBuiltInJs(view)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "Gist fetch failed — using fallback", Toast.LENGTH_SHORT).show()
                    injectBuiltInJs(view)
                }
            }
        }
    }

    private fun dumpCurrentDom() {
        val js = """
            (function() {
                try {
                    var posts = document.querySelectorAll('#siteTable > .thing.link');
                    var info = {
                        url: window.location.href,
                        scrollY: window.scrollY,
                        gridOn: document.documentElement.classList.contains('rw-old-grid'),
                        postCount: posts.length
                    };
                    if (posts.length > 0) {
                        var p = posts[0];
                        info.firstPost = {
                            id: p.getAttribute('data-fullname'),
                            subreddit: p.getAttribute('data-subreddit'),
                            domain: p.getAttribute('data-domain'),
                            dataUrl: (p.getAttribute('data-url') || '').slice(0, 120),
                            permalink: p.getAttribute('data-permalink'),
                            thumbSrc: (p.querySelector('a.thumbnail img') || {}).src || null
                        };
                    }
                    window.AndroidBridge.copyDomDump(JSON.stringify(info, null, 2));
                } catch (err) {
                    window.AndroidBridge.copyDomDump('DUMP_ERROR: ' + (err && err.stack ? err.stack : err));
                }
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    // --- Sort Persistence Helpers ---
    private fun getSortPrefKey(url: String?): String {
        val currentUrl = url ?: ""
        val subMatch = Regex("reddit\\.com/r/([^/?#]+)").find(currentUrl)
        val sub = subMatch?.groupValues?.get(1)
        return if (sub != null) "sort_sub_${sub.lowercase()}" else "sort_home"
    }

    private fun saveCurrentSort(url: String?, sortSuffix: String) {
        prefs.edit().putString(getSortPrefKey(url), sortSuffix).apply()
    }

    private fun getHomeSortUrl(): String {
        val saved = prefs.getString("sort_home", "") ?: ""
        return if (saved.isBlank() || saved == "hot/" || saved == "best/") {
            "$baseHost/"
        } else {
            "$baseHost/$saved"
        }
    }

    private fun getSubredditSortUrl(subreddit: String): String {
        val saved = prefs.getString("sort_sub_${subreddit.lowercase()}", "") ?: ""
        return if (saved.isNotEmpty()) {
            "$baseHost/r/$subreddit/$saved"
        } else if (subreddit.equals("all", true)) {
            "$baseHost/r/all/hot/"
        } else {
            "$baseHost/r/$subreddit/"
        }
    }

    private fun sortSuffixToLabel(suffix: String): String {
        return when {
            suffix.startsWith("new") -> "New"
            suffix.startsWith("top/?t=day") || suffix.startsWith("top/?sort=top&t=day") -> "Top·D"
            suffix.startsWith("top/?t=week") || suffix.startsWith("top/?sort=top&t=week") -> "Top·W"
            suffix.startsWith("rising") -> "Rising"
            suffix.startsWith("hot") -> "Hot"
            suffix.startsWith("best") -> "Best"
            suffix.startsWith("r/popular") -> "Popular"
            else -> ""
        }
    }

    private fun getActiveSortLabel(url: String?): String {
        val currentUrl = url ?: ""
        val subMatch = Regex("reddit\\.com/r/([^/?#]+)").find(currentUrl)
        val sub = subMatch?.groupValues?.get(1)

        return when {
            currentUrl.contains("/top/") && currentUrl.contains("t=week") -> "Top·W"
            currentUrl.contains("/top/") -> "Top·D"
            currentUrl.contains("/new/") || currentUrl.endsWith("/new") -> "New"
            currentUrl.contains("/rising/") || currentUrl.endsWith("/rising") -> "Rising"
            currentUrl.contains("/hot/") || currentUrl.endsWith("/hot") -> "Hot"
            currentUrl.contains("/best/") || currentUrl.endsWith("/best") -> "Best"
            sub != null -> {
                val saved = prefs.getString("sort_sub_${sub.lowercase()}", "") ?: ""
                sortSuffixToLabel(saved)
            }
            else -> {
                val saved = prefs.getString("sort_home", "") ?: ""
                sortSuffixToLabel(saved)
            }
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

        val hasSortQuery = uri.getQueryParameter("t") != null || uri.getQueryParameter("sort") != null
        if (hasSortQuery) return false

        val savedSort = prefs.getString("sort_sub_${sub.lowercase()}", "") ?: ""
        if (savedSort.isNotEmpty()) {
            view?.loadUrl("$baseHost/r/$sub/$savedSort")
            return true
        }
        return false
    }

    private fun normalizeUrlForHistory(url: String?): String {
        if (url.isNullOrBlank()) return ""
        return url.substringBefore("#").substringBefore("?").trimEnd('/')
    }

    private fun goBackCleanly() {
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
            if (candidateNorm.isNotEmpty() && candidateNorm != currentNorm && !candidateNorm.startsWith("chrome-error://")) {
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
                cachedRemoteJs = null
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
                textSize = 11.5f
                letterSpacing = 0.01f
                setTextColor(Color.parseColor("#E3ECEF"))
                background = ripple
                stateListAnimator = null
                isAllCaps = false
                minHeight = 0
                minimumHeight = 0
                setPadding(6, 18, 6, 18)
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

        val subsBtn = makeNavButton("Subs") {
            showSubsDialog()
        }

        sortBtn = makeNavButton("Sort") {
            val currentUrl = webView.url ?: ""
            val subMatch = Regex("reddit\\.com/r/([^/?#]+)").find(currentUrl)
            val currentSub = subMatch?.groupValues?.get(1)
            val isSubreddit = currentSub != null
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
                "top/?sort=top&t=day",
                "top/?sort=top&t=week",
                "rising/"
            )

            val feedSuffixes = listOf(
                "best/",
                "hot/",
                "new/",
                "top/?sort=top&t=day",
                "r/popular/"
            )

            val urls = if (isSubreddit) {
                subSuffixes.map { "$baseHost/r/$currentSub/$it" }
            } else {
                feedSuffixes.map { "$baseHost/$it" }
            }

            showStyledMenu(
                if (isSubreddit) "Sort r/$currentSub" else "Sort / Feed",
                labels
            ) { which ->
                val suffix = if (isSubreddit) subSuffixes[which] else feedSuffixes[which]
                saveCurrentSort(currentUrl, suffix)
                updateSortButtonLabel(urls[which])
                webView.loadUrl(urls[which])
            }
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

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url ?: return false
                val host = url.host ?: return false

                // Rewrite www.reddit.com / new.reddit.com links to old.reddit.com
                if (host.equals("www.reddit.com", true) || host.equals("reddit.com", true) || host.equals("new.reddit.com", true)) {
                    val oldUrl = url.buildUpon().authority("old.reddit.com").build().toString()
                    view?.loadUrl(oldUrl)
                    return true
                }

                if (host.contains("old.reddit.com")) {
                    if (maybeRedirectBareSubreddit(view, url.toString())) {
                        return true
                    }
                    return false
                }

                if (host.contains("redd.it") || host.contains("redgifs.com") || host.contains("imgur.com")) {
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
                super.onPageFinished(view, url)
                swipeRefresh.isRefreshing = false
                swipeRefresh.isEnabled = true

                if (url == null || url.startsWith("chrome-error://")) {
                    Toast.makeText(this@MainActivity, "Page failed to load — tap Subs -> Popular or Home", Toast.LENGTH_SHORT).show()
                    return
                }

                saveCookiesForAccount(currentAccount)
                recordHistoryIfPost(url, view?.title)
                updateSortButtonLabel(url)
                fetchAndInjectRemoteJs(view)
            }
        }

        val startUrl = "$baseHost/"
        webView.loadUrl(startUrl)
        updateSortButtonLabel(startUrl)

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
        initialText: String = "",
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
            if (initialText.isNotEmpty()) setText(initialText)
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
                onConfirm(text)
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
                webView.loadUrl(url)
            }
        }
    }

    private fun showSearchDialog() {
        showStyledInputDialog(
            title = "Search Reddit",
            hint = "Search Reddit...",
            confirmLabel = "Search"
        ) { query ->
            if (query.isNotEmpty()) {
                webView.loadUrl("$baseHost/search?q=${Uri.encode(query)}")
            }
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
            when (which) {
                0 -> webView.loadUrl("$baseHost/")
                1 -> webView.loadUrl("$baseHost/r/popular/")
                2 -> webView.loadUrl("$baseHost/r/all/hot/")
                3 -> showHistoryDialog()
                4 -> syncMySubreddits()
                5 -> showGoToSubredditDialog()
                else -> {
                    val sub = menuItems[which].removePrefix("r/")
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
                fetch('$baseHost/subreddits/mine/subscriber.json?limit=100', {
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
                webView.loadUrl(getSubredditSortUrl(sub))
            }
        }
    }

    private fun saveCookiesForAccount(accountNum: Int) {
        val cm = CookieManager.getInstance()
        val cookies = cm.getCookie(baseHost) ?: ""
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
                    if (trimmed.isNotEmpty()) {
                        cm.setCookie(baseHost, "$trimmed; Domain=.reddit.com; Path=/")
                    }
                }
            }
            cm.flush()
            currentAccount = targetAccount
            runOnUiThread {
                acctBtn.text = "Acct $currentAccount"
                Toast.makeText(this, "Switched to Account $targetAccount", Toast.LENGTH_SHORT).show()
                if (savedTargetCookies.isEmpty()) {
                    webView.loadUrl("$baseHost/login/")
                } else {
                    webView.loadUrl("$baseHost/")
                }
            }
        }
    }

    private fun showAccountDialog() {
        val gridLabel = if (isGridMode) "Grid Mode: ON  (Tap to turn OFF)" else "Grid Mode: OFF  (Tap to turn ON)"
        val gistLabel = if (gistJsUrl.isNotBlank()) "↻ Reload Gist JS" else "Set Gist JS URL"
        val labels = listOf(
            "Account 1${if (currentAccount == 1) "  • Active" else ""}",
            "Account 2${if (currentAccount == 2) "  • Active" else ""}",
            gridLabel,
            gistLabel,
            "Edit Gist JS URL",
            "History (Viewed Posts)",
            "Settings (Preferences)",
            "Login Page (Current Account)",
            "Dump DOM (Debug)"
        )
        showStyledMenu("Accounts & Settings", labels) { which ->
            when (which) {
                0 -> switchToAccount(1)
                1 -> switchToAccount(2)
                2 -> {
                    isGridMode = !isGridMode
                    Toast.makeText(this, if (isGridMode) "Grid ON" else "Grid OFF", Toast.LENGTH_SHORT).show()
                    fetchAndInjectRemoteJs(webView)
                }
                3 -> {
                    if (gistJsUrl.isNotBlank()) {
                        cachedRemoteJs = null
                        fetchAndInjectRemoteJs(webView, forceRefresh = true)
                        Toast.makeText(this, "Reloading Gist JS...", Toast.LENGTH_SHORT).show()
                    } else {
                        showGistUrlDialog()
                    }
                }
                4 -> showGistUrlDialog()
                5 -> showHistoryDialog()
                6 -> webView.loadUrl("$baseHost/prefs/")
                7 -> webView.loadUrl("$baseHost/login/")
                8 -> dumpCurrentDom()
            }
        }
    }

    private fun showGistUrlDialog() {
        showStyledInputDialog(
            title = "Raw GitHub Gist JS URL",
            hint = "https://gist.githubusercontent.com/...",
            confirmLabel = "Save",
            initialText = gistJsUrl
        ) { url ->
            gistJsUrl = url
            cachedRemoteJs = null
            if (url.isNotEmpty()) {
                Toast.makeText(this, "Saved! Reloading Gist JS...", Toast.LENGTH_SHORT).show()
                fetchAndInjectRemoteJs(webView, forceRefresh = true)
            } else {
                Toast.makeText(this, "Cleared — using built-in JS", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun injectBuiltInJs(view: WebView?) {
        val gridFlag = if (isGridMode) "true" else "false"
        val js = """
            (function() {
                var isGrid = (window.AndroidBridge && window.AndroidBridge.isGridModeEnabled)
                    ? window.AndroidBridge.isGridModeEnabled()
                    : $gridFlag;
                var isComments = (window.location.pathname || '').indexOf('/comments/') !== -1;
                document.documentElement.classList.toggle('rw-old-grid', isGrid && !isComments);
            })();
        """.trimIndent()
        view?.evaluateJavascript(js, null)
    }
}
