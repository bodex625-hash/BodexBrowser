package com.bodex.browser

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.text.style.URLSpan
import android.text.method.LinkMovementMethod
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.cefrium.CefriumBrowser
import com.cefrium.CefriumProfile
import org.json.JSONObject
import java.util.concurrent.Executors

class BrowserActivity : Activity() {
    private val gold = Color.rgb(212, 175, 55)
    private val black = Color.rgb(9, 10, 12)
    private val panel = Color.rgb(23, 25, 29)
    private val muted = Color.rgb(155, 160, 168)

    private lateinit var address: EditText
    private lateinit var webContainer: FrameLayout
    private lateinit var progress: ProgressBar
    private lateinit var tabStrip: LinearLayout
    private lateinit var profile: CefriumProfile
    private val tabs = mutableListOf<BrowserTab>()
    private var activeTab: BrowserTab? = null
    private var nextTabId = 1
    private val prefs by lazy { getSharedPreferences("hb_browser", Context.MODE_PRIVATE) }
    private val licenseExecutor = Executors.newSingleThreadExecutor()
    private val licenseHandler = Handler(Looper.getMainLooper())
    private val licenseCheck = object : Runnable {
        override fun run() {
            licenseExecutor.execute {
                val state = ActivationManager.check(this@BrowserActivity)
                if (state != ActivationManager.State.ACTIVE && state != ActivationManager.State.OFFLINE_GRACE) {
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            startActivity(android.content.Intent(this@BrowserActivity, ActivationActivity::class.java))
                            finish()
                        }
                    }
                }
            }
            licenseHandler.postDelayed(this, 6L * 60 * 60 * 1000)
        }
    }

    private data class BrowserTab(
        val id: Int,
        val browser: CefriumBrowser,
        var title: String = "تبويب جديد",
        var url: String = ""
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = black
        window.navigationBarColor = black
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = 0

        if (!isVpnActive()) {
            Toast.makeText(this, "فعّل H.B Proxy أولاً؛ سيتم فتح تطبيق البروكسي", Toast.LENGTH_LONG).show()
            packageManager.getLaunchIntentForPackage("com.bodex.browser")?.let { startActivity(it) }
            finish()
            return
        }

        profile = CefriumProfile.getDefault()
        // Remove the old persistent Chromium SOCKS proxy setting. Chromium
        // now opens ordinary TCP/UDP sockets, all captured by the full-route
        // Android VPN and forwarded by HEV through the upstream SOCKS5 UDP relay.
        if (!profile.clearProxy()) {
            Toast.makeText(this, "تعذر إزالة إعداد البروكسي القديم من المتصفح", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        // Keep WebRTC UDP available: it is protected by the full-device TUN,
        // rather than bypassing a browser-level SOCKS proxy.
        if (!profile.setWebRtcIpHandlingPolicy(CefriumProfile.WEBRTC_DEFAULT_PUBLIC_INTERFACE_ONLY)) {
            Toast.makeText(this, "تعذر ضبط سياسة WebRTC", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        buildInterface()
        createNewTab("https://whoer.net")
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, strokeColor: Int? = null, radius: Int = 14): GradientDrawable {
        return GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
            if (strokeColor != null) setStroke(dp(1), strokeColor)
        }
    }

    private fun buildInterface() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(black)
            setPadding(dp(8), dp(7), dp(8), dp(3))
        }

        val addressRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val brand = TextView(this).apply {
            text = "HB"
            textSize = 18f
            setTextColor(gold)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = rounded(panel, gold, 13)
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(46)).apply {
                marginEnd = dp(7)
            }
        }

        address = EditText(this).apply {
            setSingleLine(true)
            textSize = 14f
            setTextColor(Color.WHITE)
            setHintTextColor(muted)
            hint = "ابحث أو أدخل عنوان موقع"
            setSelectAllOnFocus(true)
            setPadding(dp(14), 0, dp(12), 0)
            background = rounded(panel, Color.rgb(75, 65, 39), 18)
            imeOptions = EditorInfo.IME_ACTION_GO
            textDirection = View.TEXT_DIRECTION_LTR
            layoutParams = LinearLayout.LayoutParams(0, dp(46), 1f).apply {
                marginEnd = dp(7)
            }
            setOnEditorActionListener { _, action, event ->
                if (action == EditorInfo.IME_ACTION_GO ||
                    event?.keyCode == KeyEvent.KEYCODE_ENTER
                ) {
                    loadAddress(text.toString())
                    true
                } else false
            }
        }

        addressRow.addView(brand)
        addressRow.addView(address)
        addressRow.addView(makeAction("⋮", 42) { showMenu() })
        root.addView(addressRow)

        val tabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(-1, dp(43)).apply {
                topMargin = dp(5)
                bottomMargin = dp(2)
            }
        }
        val tabScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            layoutParams = LinearLayout.LayoutParams(0, -1, 1f)
        }
        tabStrip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        tabScroll.addView(tabStrip)
        tabRow.addView(tabScroll)
        tabRow.addView(makeAction("+", 42, 23) { createNewTab() })
        root.addView(tabRow)

        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(3), dp(2), dp(5))
        }
        nav.addView(makeAction("‹", 40, 20) {
            activeTab?.browser?.let { if (it.canGoBack()) it.goBack() }
        })
        nav.addView(makeAction("›", 40, 20) {
            activeTab?.browser?.goForward()
        })
        nav.addView(makeAction("↻", 40, 18) { activeTab?.browser?.reload() })

        nav.addView(View(this), LinearLayout.LayoutParams(0, dp(38), 1f))
        root.addView(nav)

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            indeterminateTintList = android.content.res.ColorStateList.valueOf(gold)
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(-1, dp(2))
        }
        root.addView(progress)

        webContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.WHITE)
        }
        root.addView(webContainer, LinearLayout.LayoutParams(-1, 0, 1f))

        // Android 15 enforces edge-to-edge for targetSdk 35. Apply system-bar
        // insets only on that platform so older devices keep the original layout.
        if (Build.VERSION.SDK_INT >= 35) {
            val baseLeft = dp(8)
            val baseTop = dp(7)
            val baseRight = dp(8)
            val baseBottom = dp(3)
            ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
                val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
                view.setPadding(
                    baseLeft + bars.left,
                    baseTop + bars.top,
                    baseRight + bars.right,
                    baseBottom + bars.bottom
                )
                insets
            }
        }
        setContentView(root)
    }

    private fun makeAction(
        label: String,
        width: Int,
        textSize: Int = 19,
        action: () -> Unit
    ): TextView {
        return TextView(this).apply {
            text = label
            this.textSize = textSize.toFloat()
            setTextColor(gold)
            gravity = Gravity.CENTER
            background = rounded(panel, Color.rgb(48, 45, 36), 13)
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(dp(width), dp(38)).apply {
                marginEnd = dp(4)
            }
            setOnClickListener { action() }
        }
    }

    private fun createNewTab(initialUrl: String = "") {
        val instance = CefriumBrowser.createWithSurface(this, profile)
        instance.setJavaScriptEnabled(true)
        instance.setPinchToZoomEnabled(false)
        instance.setZoomLevel(zoomPercentToLevel(80))
        configureBritishEnglish(instance)
        configureDoNotTrack(instance)

        val tab = BrowserTab(nextTabId++, instance)
        instance.setOnUrlChangedListener { url ->
            runOnUiThread {
                tab.url = url
                if (url.startsWith("http")) {
                    val entries = prefs.getStringSet("history", emptySet())?.toMutableSet() ?: mutableSetOf()
                    entries.add("${System.currentTimeMillis()}|${url}")
                    while (entries.size > 100) {
                        val oldest = entries.minByOrNull { it.substringBefore("|").toLongOrNull() ?: 0L } ?: break
                        entries.remove(oldest)
                    }
                    prefs.edit().putStringSet("history", entries).apply()
                }
                if (activeTab?.id == tab.id && !isFinishing) address.setText(url)
                refreshTabStrip()
            }
        }
        instance.setOnTitleChangedListener { title ->
            runOnUiThread {
                if (title.isNotBlank()) tab.title = title
                refreshTabStrip()
            }
        }
        instance.setOnLoadingStateChangedListener { isLoading, _, _ ->
            runOnUiThread {
                if (!isLoading && !isFinishing && !isDestroyed) {
                    instance.setZoomLevel(zoomPercentToLevel(80))
                }
                if (activeTab?.id == tab.id && !isFinishing) {
                    progress.visibility = if (isLoading) View.VISIBLE else View.GONE
                }
            }
        }

        tabs.add(tab)
        webContainer.addView(
            instance.surfaceContainer,
            FrameLayout.LayoutParams(-1, -1)
        )
        selectTab(tab)
        if (initialUrl.isNotBlank()) {
            instance.loadUrl(initialUrl)
        }
    }

    private fun selectTab(tab: BrowserTab) {
        activeTab = tab
        tabs.forEach { item ->
            val selected = item.id == tab.id
            item.browser.surfaceContainer.visibility = if (selected) View.VISIBLE else View.GONE
            item.browser.setPageVisible(selected)
        }
        address.setText(tab.url)
        progress.visibility = View.GONE
        refreshTabStrip()
    }

    private fun refreshTabStrip() {
        if (!::tabStrip.isInitialized) return
        tabStrip.removeAllViews()
        tabs.forEach { tab ->
            val selected = activeTab?.id == tab.id
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = rounded(
                    if (selected) Color.rgb(48, 42, 25) else panel,
                    if (selected) gold else Color.rgb(48, 45, 36),
                    11
                )
                setPadding(dp(9), 0, dp(5), 0)
                layoutParams = LinearLayout.LayoutParams(dp(142), dp(34)).apply {
                    marginEnd = dp(5)
                }
                isClickable = true
                setOnClickListener { selectTab(tab) }
            }
            val label = TextView(this).apply {
                text = tab.title.ifBlank { "تبويب جديد" }
                textSize = 11f
                setTextColor(if (selected) gold else Color.WHITE)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, -1, 1f)
                isClickable = false
            }
            val close = TextView(this).apply {
                text = "×"
                textSize = 19f
                setTextColor(muted)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(dp(25), -1)
                setOnClickListener { closeTab(tab) }
            }
            chip.addView(label)
            chip.addView(close)
            tabStrip.addView(chip)
        }
    }

    private fun closeTab(tab: BrowserTab) {
        val index = tabs.indexOfFirst { it.id == tab.id }
        if (index < 0) return
        val wasActive = activeTab?.id == tab.id
        tab.browser.flushCookies()
        tab.browser.close()
        tabs.removeAt(index)

        if (tabs.isEmpty()) {
            activeTab = null
            createNewTab()
            return
        }
        if (wasActive) {
            val next = tabs[(index - 1).coerceAtLeast(0)]
            selectTab(next)
        } else {
            refreshTabStrip()
        }
    }

    private fun loadAddress(raw: String) {
        val value = raw.trim()
        if (value.isEmpty()) return
        val url = when {
            value.contains(" ") || (!value.contains(".") && !value.startsWith("http")) ->
                "https://www.google.com/search?q=" + Uri.encode(value)
            value.startsWith("http://") || value.startsWith("https://") -> value
            else -> "https://$value"
        }
        activeTab?.browser?.loadUrl(url)
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(address.windowToken, 0)
        address.clearFocus()
    }

    private fun showMenu() {
        val dntLabel = if (prefs.getBoolean("do_not_track", true)) "Do Not Track: مفعّل" else "Do Not Track: معطّل"
        val items = arrayOf(
            "إضافة للمفضلة",
            "عرض المفضلة",
            "سجل التصفح",
            dntLabel,
            "مسح جميع بيانات التصفح",
            "العودة إلى H.B Proxy",
            "حول التطبيق"
        )
        AlertDialog.Builder(this)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> saveBookmark()
                    1 -> showBookmarks()
                    2 -> showHistory()
                    3 -> setDoNotTrackEnabled(!prefs.getBoolean("do_not_track", true))
                    4 -> confirmClearAllData()
                    5 -> stopProxyAndReturn()
                    6 -> showAboutDialog()
                }
            }
            .show()
    }

    private fun configureDoNotTrack(browser: CefriumBrowser) {
        val enabled = prefs.getBoolean("do_not_track", true)

        // Apply DNT to outgoing HTTP requests for this browser target.
        val headers = JSONObject().apply {
            if (enabled) put("DNT", "1")
        }
        val params = JSONObject().put("headers", headers).toString()
        browser.executeDevToolsMethod("Network.enable", "{}", null)
        browser.executeDevToolsMethod("Network.setExtraHTTPHeaders", params, null)

        // Expose the same preference to sites that inspect navigator.doNotTrack.
        val value = if (enabled) "'1'" else "null"
        val script = "Object.defineProperty(Navigator.prototype, 'doNotTrack', {get: function() { return $value; }, configurable: true});"
        val scriptParams = JSONObject().put("source", script).toString()
        browser.executeDevToolsMethod("Page.addScriptToEvaluateOnNewDocument", scriptParams, null)
        browser.executeDevToolsMethod(
            "Runtime.evaluate",
            JSONObject().put("expression", script).toString(),
            null
        )
    }

    private fun setDoNotTrackEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("do_not_track", enabled).apply()
        tabs.forEach { configureDoNotTrack(it.browser) }
        Toast.makeText(
            this,
            if (enabled) "تم تفعيل Do Not Track" else "تم إيقاف Do Not Track",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun configureBritishEnglish(browser: CefriumBrowser) {
        // Fixed British English preference for every newly created tab.
        browser.executeDevToolsMethod(
            "Emulation.setLocaleOverride",
            JSONObject().put("locale", "en-GB").toString(),
            null
        )
        val evaluateParams = JSONObject()
            .put("expression", "navigator.userAgent")
            .put("returnByValue", true)
            .toString()
        browser.executeDevToolsMethod("Runtime.evaluate", evaluateParams) { success, resultJson ->
            if (!success) return@executeDevToolsMethod
            val userAgent = try {
                JSONObject(resultJson).optJSONObject("result")?.optString("value").orEmpty()
            } catch (_: Exception) { "" }
            if (userAgent.isBlank()) return@executeDevToolsMethod
            val params = JSONObject()
                .put("userAgent", userAgent)
                .put("acceptLanguage", "en-GB,en;q=0.9")
                .toString()
            browser.executeDevToolsMethod("Network.setUserAgentOverride", params, null)
        }
    }

    private fun showHistory() {
        val entries = prefs.getStringSet("history", emptySet())?.toList().orEmpty()
            .sortedByDescending { it.substringBefore("|").toLongOrNull() ?: 0L }
        if (entries.isEmpty()) {
            Toast.makeText(this, "لا يوجد سجل تصفح", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("سجل التصفح")
            .setItems(entries.map { it.substringAfter("|", "") }.toTypedArray()) { _, which ->
                val url = entries[which].substringAfter("|", "")
                if (url.startsWith("http")) activeTab?.browser?.loadUrl(url)
            }
            .setNegativeButton("إغلاق", null)
            .show()
    }

    private fun stopProxyAndReturn() {
        packageManager.getLaunchIntentForPackage("com.bodex.browser")?.let { startActivity(it) }
        finish()
    }

    private fun isVpnActive(): Boolean {
        val manager = getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val vpnTransport = android.net.NetworkCapabilities.TRANSPORT_VPN

        // activeNetwork can briefly point to the underlying Wi-Fi/mobile
        // network while Android is publishing a newly connected VPN.
        // Search all visible networks as well to avoid a false "VPN off".
        val active = manager.activeNetwork
        if (active != null) {
            val activeCapabilities = manager.getNetworkCapabilities(active)
            if (activeCapabilities?.hasTransport(vpnTransport) == true) return true
        }

        return manager.allNetworks.any { network ->
            manager.getNetworkCapabilities(network)?.hasTransport(vpnTransport) == true
        }
    }

    private fun confirmClearAllData() {
        AlertDialog.Builder(this)
            .setTitle("مسح جميع بيانات التصفح؟")
            .setMessage("سيتم إغلاق كل علامات التبويب ومسح الكاش والكوكيز وبيانات المواقع وسجل التنقل المفتوح. لا يمكن التراجع عن هذه العملية.")
            .setNegativeButton("إلغاء", null)
            .setPositiveButton("مسح الكل") { _, _ -> clearAllBrowsingData() }
            .show()
    }

    private fun clearAllBrowsingData() {
        progress.visibility = View.GONE
        tabs.toList().forEach { tab ->
            tab.browser.clearCache()
            tab.browser.flushCookies()
            tab.browser.close()
        }
        tabs.clear()
        activeTab = null
        prefs.edit().remove("history").apply()
        webContainer.removeAllViews()
        refreshTabStrip()

        profile.listSiteData { sites ->
            clearSiteDataSequentially(sites, 0)
        }
    }

    private fun clearSiteDataSequentially(
        sites: List<CefriumProfile.SiteData>,
        index: Int
    ) {
        if (index >= sites.size) {
            createNewTab()
            Toast.makeText(
                this,
                "تم مسح الكاش والكوكيز وبيانات المواقع وإغلاق كل التبويبات",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        profile.clearSiteData(sites[index].site) {
            clearSiteDataSequentially(sites, index + 1)
        }
    }

    private fun showAboutDialog() {
        val cyan = Color.rgb(45, 190, 220)
        val message = SpannableStringBuilder().apply {
            append("HB Browser\n")
            append("متصفح خاص وحصري\n\n")
            append("التطوير والبرمجة: ")
            val developersStart = length
            append("BODEX و HADI")
            setSpan(StyleSpan(Typeface.BOLD), developersStart, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            append("\n\n")
            append("الجهة المالكة: ")
            val ownerStart = length
            append("LifePoints in Syria")
            setSpan(StyleSpan(Typeface.BOLD), ownerStart, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            append("\n\n")
            append("هذا التطبيق مخصص وحصري لمجتمع قناة LifePoints in Syria، وتم تطويره ليكون جزءاً من منظومة خدماتها.\n\n")
            append("بوت الخدمات والدعم: ")
            val linkStart = length
            append("@lifepointbodexbot")
            setSpan(URLSpan("https://t.me/lifepointbodexbot"), linkStart, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(ForegroundColorSpan(cyan), linkStart, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(StyleSpan(Typeface.BOLD), linkStart, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

        val content = TextView(this).apply {
            text = message
            textSize = 15f
            setTextColor(Color.WHITE)
            setBackgroundColor(panel)
            setLineSpacing(dp(4).toFloat(), 1f)
            movementMethod = LinkMovementMethod.getInstance()
            setPadding(dp(22), dp(12), dp(22), dp(8))
            setLinkTextColor(cyan)
        }

        AlertDialog.Builder(this)
            .setTitle("حول HB Browser")
            .setView(content)
            .setPositiveButton("إغلاق", null)
            .show()
    }

    private fun zoomPercentToLevel(percent: Int): Double =
        kotlin.math.ln(percent / 100.0) / kotlin.math.ln(1.2)


    private fun saveBookmark() {
        val url = activeTab?.browser?.url ?: return
        val all = prefs.getStringSet("bookmarks", emptySet())?.toMutableSet() ?: mutableSetOf()
        all.add("$url|$url")
        prefs.edit().putStringSet("bookmarks", all).apply()
        Toast.makeText(this, "تمت الإضافة للمفضلة", Toast.LENGTH_SHORT).show()
    }

    private fun showBookmarks() {
        val all = prefs.getStringSet("bookmarks", emptySet())?.toList() ?: emptyList()
        if (all.isEmpty()) {
            Toast.makeText(this, "لا توجد صفحات محفوظة", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("المفضلة")
            .setItems(all.map { it.substringBefore("|") }.toTypedArray()) { _, which ->
                val url = all[which].substringAfter("|", "")
                if (url.isNotEmpty()) activeTab?.browser?.loadUrl(url)
            }
            .setNegativeButton("إغلاق", null)
            .show()
    }

    override fun onPause() {
        licenseHandler.removeCallbacks(licenseCheck)
        tabs.forEach { it.browser.onPause() }
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        licenseHandler.removeCallbacks(licenseCheck)
        licenseCheck.run()
        tabs.forEach { tab ->
            tab.browser.onResume()
            tab.browser.setPageVisible(activeTab?.id == tab.id)
        }
    }

    @Suppress("DEPRECATION")
    private val vpnStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == "com.bodex.browser.vpn.STATE" &&
                !intent.getBooleanExtra("connected", false)
            ) {
                if (!isFinishing) finish()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter("com.bodex.browser.vpn.STATE")
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(vpnStateReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(vpnStateReceiver, filter)
        }
    }

    override fun onStop() {
        try { unregisterReceiver(vpnStateReceiver) } catch (_: Exception) {}
        super.onStop()
    }

    override fun onBackPressed() {
        val current = activeTab?.browser
        if (current?.canGoBack() == true) current.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        tabs.toList().forEach {
            it.browser.flushCookies()
            it.browser.close()
        }
        tabs.clear()
        activeTab = null
        licenseHandler.removeCallbacks(licenseCheck)
        licenseExecutor.shutdownNow()
        super.onDestroy()
    }
}
