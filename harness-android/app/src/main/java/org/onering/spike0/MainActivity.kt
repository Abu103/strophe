package org.onering.spike0

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Message
import android.util.Log
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.io.File

/**
 * Spike 0 Android bare harness (Spike-0-only Kotlin fallback; see README.md).
 *
 * One WebView, default user agent (setUserAgentString is never called),
 * JavaScript and DOM storage enabled, cookies enabled. No page scripts are
 * injected and no JavaScript bridge is installed.
 */
@SuppressLint("SetJavaScriptEnabled")
class MainActivity : Activity() {
    companion object {
        private const val TAG = "Spike0Harness"
        private const val PLACEHOLDER_ORIGIN = "https://REPLACE.invalid"
        private const val CONFIG_NAME = "spike.local.json"
    }

    private data class Site(val id: String, val origin: String)

    private var secondViewMode: Boolean = false
    private var activeLabel: String = "not-configured"
    private var mainWebView: WebView? = null
    private val overlays = ArrayList<FrameLayout>()
    private val overlayWebViews = HashMap<FrameLayout, WebView>()

    private lateinit var root: FrameLayout
    private lateinit var contentContainer: FrameLayout
    private lateinit var siteRow: LinearLayout
    private lateinit var statusView: TextView
    private lateinit var popupToggle: Button
    private lateinit var featureBanner: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        secondViewMode = intent?.getBooleanExtra("second_view", false) ?: false

        val multiProfile = detectMultiProfile()
        val webViewVersion = detectWebViewVersion()
        recordFeatureCheck(multiProfile, webViewVersion)

        buildUi(multiProfile, webViewVersion)

        val probeUrl = intent?.getStringExtra("probe_url")
        if (probeUrl != null) {
            val uri = Uri.parse(probeUrl)
            val host = uri.host
            val local = (uri.scheme == "http" || uri.scheme == "https") &&
                (host == "localhost" || host == "127.0.0.1")
            if (!local) {
                showError("PROBE ERROR: probe_url must use localhost or 127.0.0.1")
                return
            }
            startLoadedSite(label = "probe-local", origin = probeUrl, isProbe = true)
            return
        }

        val configFile = File(filesDir, CONFIG_NAME)
        val parsed = loadConfig(configFile)
        val sites = parsed.first
        val error = parsed.second
        if (sites == null || error != null) {
            showError("CONFIG ERROR: ${error ?: "could not load config"}")
            return
        }
        buildSiteButtons(sites)
        startLoadedSite(label = sites[0].id, origin = sites[0].origin, isProbe = false)
    }

    private fun detectMultiProfile(): Boolean {
        return try {
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
        } catch (e: Throwable) {
            Log.w(TAG, "MULTI_PROFILE check threw ${e.javaClass.simpleName}; treating as false")
            false
        }
    }

    private fun detectWebViewVersion(): String {
        return try {
            WebView.getCurrentWebViewPackage()?.versionName ?: "unknown"
        } catch (e: Throwable) {
            Log.w(TAG, "WebView version lookup threw ${e.javaClass.simpleName}")
            "unknown"
        }
    }

    private fun recordFeatureCheck(multiProfile: Boolean, webViewVersion: String) {
        val line = "SPIKE0_FEATURE MULTI_PROFILE=$multiProfile WEBVIEW_VERSION=$webViewVersion"
        Log.i(TAG, line)
        val report = buildString {
            appendLine("MULTI_PROFILE=$multiProfile")
            appendLine("WEBVIEW_VERSION=$webViewVersion")
            appendLine("FEATURE_RESULT=${if (multiProfile) "PASS" else "FAIL"}")
        }
        try {
            File(filesDir, "spike0-feature.txt").writeText(report)
        } catch (e: Throwable) {
            Log.w(TAG, "could not write feature report: ${e.javaClass.simpleName}")
        }
    }

    private fun buildUi(multiProfile: Boolean, webViewVersion: String) {
        root = FrameLayout(this)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        featureBanner = TextView(this).apply {
            text = "MULTI_PROFILE=$multiProfile | WebView=$webViewVersion"
            textSize = 14f
            setTextColor(Color.WHITE)
            setBackgroundColor(if (multiProfile) Color.rgb(22, 101, 52) else Color.rgb(185, 28, 28))
            setPadding(24, 16, 24, 16)
        }
        column.addView(featureBanner)

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.rgb(17, 24, 39))
            setPadding(16, 8, 16, 8)
        }
        val title = TextView(this).apply {
            text = "Spike 0 | one view | default UA"
            setTextColor(Color.WHITE)
            textSize = 13f
        }
        bar.addView(title)

        val scroller = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        siteRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        scroller.addView(siteRow)
        bar.addView(scroller)

        popupToggle = Button(this).apply {
            isAllCaps = false
            textSize = 12f
            setOnClickListener {
                secondViewMode = !secondViewMode
                mainWebView?.webChromeClient = makeChromeClient()
                updatePopupToggle()
                Log.i(TAG, "popup mode switched to ${popupModeName()}")
                statusView.text = "popup mode: ${popupModeName()}"
            }
        }
        bar.addView(popupToggle)
        updatePopupToggle()

        column.addView(bar)

        statusView = TextView(this).apply {
            text = "starting"
            textSize = 13f
            setTextColor(Color.rgb(55, 65, 81))
            setBackgroundColor(Color.rgb(243, 244, 246))
            setPadding(24, 10, 24, 10)
        }
        column.addView(statusView)

        contentContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        column.addView(contentContainer)

        root.addView(column)
        setContentView(root)
    }

    private fun popupModeName(): String = if (secondViewMode) "second-view" else "blocked"

    private fun updatePopupToggle() {
        popupToggle.text = "Popup: ${popupModeName()} (tap to switch)"
    }

    private fun loadConfig(file: File): Pair<List<Site>?, String?> {
        if (!file.isFile) {
            return Pair(
                null,
                "missing config $CONFIG_NAME in app-private files/; push it with adb (never commit it)"
            )
        }
        return try {
            val rootJson = JSONObject(file.readText(Charsets.UTF_8))
            val array = rootJson.optJSONArray("sites") ?: return Pair(null, "config has no sites array")
            val sites = ArrayList<Site>()
            for (i in 0 until array.length()) {
                val entry = array.getJSONObject(i)
                val id = entry.optString("id", "").trim()
                val origin = entry.optString("origin", "").trim()
                if (id.isEmpty() || origin.isEmpty()) {
                    return Pair(null, "site #${i + 1} is missing id or origin")
                }
                if (origin == PLACEHOLDER_ORIGIN) {
                    return Pair(null, "$id still uses the placeholder origin REPLACE.invalid")
                }
                val uri = Uri.parse(origin)
                if (uri.scheme != "https" || uri.host.isNullOrEmpty()) {
                    return Pair(null, "$id origin must be an https:// URL")
                }
                sites.add(Site(id, origin))
            }
            if (sites.isEmpty()) {
                return Pair(null, "config has no sites[] entries")
            }
            Pair(sites, null)
        } catch (e: Throwable) {
            Pair(null, "invalid config (${e.javaClass.simpleName})")
        }
    }

    private fun buildSiteButtons(sites: List<Site>) {
        for (site in sites) {
            val button = Button(this).apply {
                isAllCaps = false
                text = site.id
                textSize = 13f
                setOnClickListener {
                    activeLabel = site.id
                    statusView.text = "${site.id} | popup=${popupModeName()}"
                    Log.i(TAG, "selected ${site.id}; loading with popup=${popupModeName()}")
                    mainWebView?.loadUrl(site.origin)
                }
            }
            siteRow.addView(button)
        }
    }

    private fun startLoadedSite(label: String, origin: String, isProbe: Boolean) {
        activeLabel = label
        val web = createWebView()
        mainWebView = web
        contentContainer.addView(
            web,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        statusView.text = if (isProbe) {
            "probe mode | popup=${popupModeName()}"
        } else {
            "$label | popup=${popupModeName()}"
        }
        Log.i(TAG, "${if (isProbe) "probe page" else label} load started; popup=${popupModeName()}")
        web.loadUrl(origin)
    }

    private fun showError(message: String) {
        statusView.text = message
        Log.w(TAG, "config/probe error shown; no site opened")
        val errorView = TextView(this).apply {
            text = "$message\n\nNo site was opened. Only Site-N labels are logged; origins stay in local config."
            textSize = 16f
            setTextColor(Color.rgb(153, 27, 27))
            setBackgroundColor(Color.WHITE)
            setPadding(32, 32, 32, 32)
            gravity = Gravity.TOP or Gravity.START
        }
        contentContainer.addView(
            errorView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
    }

    private fun makeChromeClient(): WebChromeClient {
        return if (secondViewMode) SecondViewChromeClient() else BlockedChromeClient()
    }

    /** Default mode: onCreateWindow is not implemented, so new windows are blocked. */
    private inner class BlockedChromeClient : WebChromeClient()

    /** Spike 0 retry mode: open popups in a second WebView sharing the app store. */
    private inner class SecondViewChromeClient : WebChromeClient() {
        override fun onCreateWindow(
            view: WebView?,
            isDialog: Boolean,
            isUserGesture: Boolean,
            resultMsg: Message?
        ): Boolean {
            if (resultMsg == null) return false
            val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
            val second = createWebView()
            showSecondView(second)
            transport.webView = second
            resultMsg.sendToTarget()
            Log.i(TAG, "popup opened in second view; popup=second-view")
            return true
        }
    }

    private fun showSecondView(second: WebView) {
        val overlay = FrameLayout(this).apply {
            setBackgroundColor(Color.WHITE)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.rgb(31, 41, 55))
            setPadding(16, 8, 16, 8)
        }
        val label = TextView(this).apply {
            text = "Second view (popup retry, same store)"
            setTextColor(Color.WHITE)
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        header.addView(label)
        val close = Button(this).apply {
            text = "Close"
            isAllCaps = false
            setOnClickListener { closeOverlay(overlay) }
        }
        header.addView(close)
        column.addView(header)
        column.addView(
            second,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )
        overlay.addView(column)
        overlays.add(overlay)
        overlayWebViews[overlay] = second
        root.addView(overlay)
    }

    private fun closeOverlay(overlay: FrameLayout) {
        root.removeView(overlay)
        overlays.remove(overlay)
        overlayWebViews.remove(overlay)?.let { web ->
            try {
                web.stopLoading()
                web.destroy()
            } catch (_: Throwable) {
            }
        }
    }

    private fun createWebView(): WebView {
        val web = WebView(this)
        val settings = web.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        // Never call setUserAgentString: the system default user agent is used.
        // Cookies and DOM storage stay in the app's default WebView store (not incognito).
        CookieManager.getInstance().setAcceptCookie(true)
        web.webViewClient = HarnessWebViewClient()
        web.webChromeClient = makeChromeClient()
        return web
    }

    private inner class HarnessWebViewClient : WebViewClient() {
        override fun onPageFinished(view: WebView?, url: String?) {
            super.onPageFinished(view, url)
            statusView.text = "${activeLabel} | loaded | popup=${popupModeName()}"
            Log.i(TAG, "page finished for $activeLabel; popup=${popupModeName()}")
        }

        override fun onReceivedError(
            view: WebView?,
            request: WebResourceRequest?,
            error: WebResourceError?
        ) {
            super.onReceivedError(view, request, error)
            if (request?.isForMainFrame == true) {
                statusView.text = "${activeLabel} | load failed (details redacted)"
                Log.w(TAG, "page load failed for $activeLabel (details redacted)")
            }
        }
    }

    override fun onPause() {
        super.onPause()
        try {
            CookieManager.getInstance().flush()
        } catch (_: Throwable) {
        }
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (overlays.isNotEmpty()) {
            val top = overlays.removeAt(overlays.size - 1)
            closeOverlay(top)
            return
        }
        super.onBackPressed()
    }

    override fun onDestroy() {
        for (overlay in overlays.toList()) {
            closeOverlay(overlay)
        }
        mainWebView?.let {
            try {
                it.stopLoading()
                it.destroy()
            } catch (_: Throwable) {
            }
        }
        mainWebView = null
        super.onDestroy()
    }
}
