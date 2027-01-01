package org.strophe.spike0

import android.annotation.SuppressLint
import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Message
import android.text.InputType
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.roundToInt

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
        private const val PROBE_LABEL = "probe-local"

        private val COLOR_BG = Color.parseColor("#F5F5F0")
        private val COLOR_SURFACE = Color.parseColor("#FFFFFF")
        private val COLOR_INK = Color.parseColor("#0F172A")
        private val COLOR_MUTED = Color.parseColor("#475569")
        private val COLOR_BORDER = Color.parseColor("#E2E8F0")
        private val COLOR_ACCENT = Color.parseColor("#0F766E")
        private val COLOR_ACCENT_SOFT = Color.parseColor("#E6F4F2")
        private val COLOR_SUCCESS = Color.parseColor("#15803D")
        private val COLOR_DANGER = Color.parseColor("#DC2626")
        private val COLOR_DANGER_SOFT = Color.parseColor("#FEF2F2")
        private val COLOR_HINT = Color.parseColor("#94A3B8")
    }

    private data class Site(val id: String, val origin: String)

    private var secondViewMode: Boolean = false
    private var activeLabel: String = "not-configured"
    private var mainWebView: WebView? = null
    private val overlays = ArrayList<FrameLayout>()
    private val overlayWebViews = HashMap<FrameLayout, WebView>()
    private val siteChips = ArrayList<Pair<String, Button>>()

    private lateinit var root: FrameLayout
    private lateinit var contentContainer: FrameLayout
    private lateinit var siteRow: LinearLayout
    private lateinit var siteScroller: HorizontalScrollView
    private lateinit var statusRow: LinearLayout
    private lateinit var statusView: TextView
    private lateinit var popupToggle: Button
    private lateinit var featureBanner: TextView
    private var editSitesButton: Button? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        styleSystemBars()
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
            startLoadedSite(label = PROBE_LABEL, origin = probeUrl, isProbe = true)
            return
        }

        val configFile = File(filesDir, CONFIG_NAME)
        val parsed = loadConfig(configFile)
        val sites = parsed.first
        val error = parsed.second
        if (sites == null || error != null) {
            showConfigEditor(error ?: "could not load config", hasExistingSites = false)
            return
        }
        buildSiteButtons(sites)
        startLoadedSite(label = sites[0].id, origin = sites[0].origin, isProbe = false)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private fun mediumTypeface(): Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    private fun boldTypeface(): Typeface = Typeface.create("sans-serif", Typeface.BOLD)

    private fun rounded(
        color: Int,
        radiusDp: Int,
        strokeColor: Int? = null,
        strokeDp: Int = 1
    ): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(color)
            if (strokeColor != null) {
                setStroke(dp(strokeDp), strokeColor)
            }
        }
    }

    private fun ripple(normal: Drawable, rippleColor: Int): RippleDrawable {
        return RippleDrawable(ColorStateList.valueOf(rippleColor), normal, null)
    }

    private fun stylePillButton(button: Button, label: String, filled: Boolean) {
        button.text = label
        button.isAllCaps = false
        button.textSize = 13f
        button.typeface = mediumTypeface()
        button.minHeight = dp(48)
        button.minWidth = 0
        button.setPadding(dp(16), 0, dp(16), 0)
        button.stateListAnimator = null
        button.gravity = Gravity.CENTER
        button.includeFontPadding = false
        button.setTextColor(ColorStateList.valueOf(if (filled) COLOR_SURFACE else COLOR_INK))
        button.background = if (filled) {
            ripple(rounded(COLOR_ACCENT, 12), 0x40FFFFFF)
        } else {
            ripple(rounded(COLOR_SURFACE, 12, COLOR_BORDER, 1), 0x1F0F172A)
        }
    }

    private fun styleSiteChip(chip: Button, selected: Boolean) {
        chip.setTextColor(ColorStateList.valueOf(if (selected) COLOR_SURFACE else COLOR_INK))
        chip.background = if (selected) {
            ripple(rounded(COLOR_ACCENT, 12), 0x40FFFFFF)
        } else {
            ripple(rounded(COLOR_SURFACE, 12, COLOR_BORDER, 1), 0x1F0F172A)
        }
    }

    private fun updateSiteChipStyles() {
        for ((id, chip) in siteChips) {
            styleSiteChip(chip, id == activeLabel)
        }
    }

    @Suppress("DEPRECATION")
    private fun styleSystemBars() {
        window.statusBarColor = COLOR_BG
        window.navigationBarColor = COLOR_BG
        var flags = window.decorView.systemUiVisibility
        flags = flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        window.decorView.systemUiVisibility = flags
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
        root = FrameLayout(this).apply {
            setBackgroundColor(COLOR_BG)
            fitsSystemWindows = true
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(COLOR_SURFACE)
        }

        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(14), dp(16), 0)
        }
        val titleBlock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val kicker = TextView(this).apply {
            text = "STROPHE  ·  STEP 1"
            textSize = 11f
            typeface = boldTypeface()
            letterSpacing = 0.12f
            setTextColor(COLOR_ACCENT)
            includeFontPadding = false
        }
        val title = TextView(this).apply {
            text = "Sign-in check"
            textSize = 22f
            typeface = boldTypeface()
            setTextColor(COLOR_INK)
            includeFontPadding = false
            setPadding(0, dp(4), 0, 0)
        }
        titleBlock.addView(kicker)
        titleBlock.addView(title)
        titleRow.addView(titleBlock)

        val editSites = Button(this).apply {
            stylePillButton(this, "Edit sites", filled = false)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(48)
            )
            contentDescription = "Edit site list"
            setOnClickListener {
                showConfigEditor(null, hasExistingSites = currentSites().isNotEmpty())
            }
        }
        editSitesButton = editSites
        titleRow.addView(editSites)
        header.addView(titleRow)

        val featureRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(10))
        }
        val statusDot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (multiProfile) COLOR_SUCCESS else COLOR_DANGER)
            }
            layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply {
                marginEnd = dp(8)
            }
        }
        featureRow.addView(statusDot)
        featureBanner = TextView(this).apply {
            val featureState = if (multiProfile) "available" else "unavailable"
            text = "WebView $webViewVersion  ·  MULTI_PROFILE $featureState"
            textSize = 12f
            setTextColor(if (multiProfile) COLOR_MUTED else COLOR_DANGER)
            includeFontPadding = false
        }
        featureRow.addView(featureBanner)
        header.addView(featureRow)

        siteRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), 0, dp(20), 0)
        }
        siteScroller = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(siteRow)
        }
        header.addView(
            siteScroller,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(8), dp(16), dp(12))
        }
        statusView = TextView(this).apply {
            text = "Starting"
            textSize = 13f
            setTextColor(COLOR_MUTED)
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        statusRow.addView(statusView)

        popupToggle = Button(this).apply {
            isAllCaps = false
            textSize = 12f
            typeface = mediumTypeface()
            minHeight = dp(48)
            minWidth = 0
            setPadding(dp(14), 0, dp(14), 0)
            stateListAnimator = null
            gravity = Gravity.CENTER
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(48)
            )
            setOnClickListener {
                secondViewMode = !secondViewMode
                mainWebView?.webChromeClient = makeChromeClient()
                updatePopupToggle()
                Log.i(TAG, "popup mode switched to ${popupModeName()}")
                statusView.text = "${activeDisplayLabel()} · Popups ${popupModeName()}"
            }
        }
        statusRow.addView(popupToggle)
        updatePopupToggle()
        header.addView(statusRow)

        val divider = View(this).apply { setBackgroundColor(COLOR_BORDER) }
        header.addView(
            divider,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(1)
            )
        )
        column.addView(header)

        contentContainer = FrameLayout(this).apply {
            setBackgroundColor(COLOR_SURFACE)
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
        popupToggle.text = if (secondViewMode) "Popups: second view" else "Popups: blocked"
        popupToggle.contentDescription = "Popup mode ${popupModeName()}. Tap to switch."
        popupToggle.setTextColor(if (secondViewMode) COLOR_ACCENT else COLOR_INK)
        popupToggle.background = if (secondViewMode) {
            ripple(rounded(COLOR_ACCENT_SOFT, 12, COLOR_ACCENT, 1), 0x1F0F172A)
        } else {
            ripple(rounded(COLOR_SURFACE, 12, COLOR_BORDER, 1), 0x1F0F172A)
        }
    }

    private fun loadConfig(file: File): Pair<List<Site>?, String?> {
        if (!file.isFile) {
            return Pair(
                null,
                "missing config $CONFIG_NAME in app-private files/; add sites below or push it with adb (never commit it)"
            )
        }
        return try {
            parseConfigJson(file.readText(Charsets.UTF_8))
        } catch (e: Throwable) {
            Pair(null, "invalid config (${e.javaClass.simpleName})")
        }
    }

    private fun validateSite(id: String, origin: String): String? {
        if (id.isEmpty() || origin.isEmpty()) {
            return "site is missing id or origin"
        }
        if (!Regex("^Site-\\d+$").matches(id)) {
            return "site id must look like Site-1, Site-2, ... (got \"$id\")"
        }
        if (origin == PLACEHOLDER_ORIGIN) {
            return "$id still uses the placeholder origin REPLACE.invalid"
        }
        val uri = Uri.parse(origin)
        if (uri.scheme != "https" || uri.host.isNullOrEmpty()) {
            return "$id origin must be an https:// URL"
        }
        return null
    }

    private fun parseConfigJson(text: String): Pair<List<Site>?, String?> {
        val rootJson = JSONObject(text)
        val array = rootJson.optJSONArray("sites") ?: return Pair(null, "config has no sites array")
        val sites = ArrayList<Site>()
        for (i in 0 until array.length()) {
            val entry = array.getJSONObject(i)
            val id = entry.optString("id", "").trim()
            val origin = entry.optString("origin", "").trim()
            val error = validateSite(id, origin)
            if (error != null) {
                return Pair(null, "site #${i + 1}: $error")
            }
            if (sites.any { it.id == id }) {
                return Pair(null, "duplicate site id $id")
            }
            sites.add(Site(id, origin))
        }
        if (sites.isEmpty()) {
            return Pair(null, "config has no sites[] entries")
        }
        return Pair(sites, null)
    }

    /**
     * Accepts either the JSON config format or one site per line:
     * `https://site.example` (auto-labeled Site-1, Site-2, ...) or
     * `Site-2 https://site.example`. Only Site-N labels are kept.
     */
    private fun parseConfigText(text: String): Pair<List<Site>?, String?> {
        val trimmed = text.trim()
        if (trimmed.startsWith("{")) {
            return try {
                parseConfigJson(trimmed)
            } catch (e: Throwable) {
                Pair(null, "invalid JSON config (${e.javaClass.simpleName})")
            }
        }
        val sites = ArrayList<Site>()
        var index = 0
        for (raw in trimmed.lines()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            index += 1
            val parts = line.split(Regex("\\s+"), limit = 2)
            val id: String
            val origin: String
            if (parts[0].startsWith("https://", ignoreCase = true)) {
                id = "Site-$index"
                origin = parts[0]
            } else if (parts.size >= 2) {
                id = parts[0]
                origin = parts[1].trim()
            } else {
                return Pair(null, "line $index: use Site-$index https://... or just an https:// URL")
            }
            val error = validateSite(id, origin)
            if (error != null) {
                return Pair(null, "line $index: $error")
            }
            if (sites.any { it.id == id }) {
                return Pair(null, "duplicate site id $id on line $index")
            }
            sites.add(Site(id, origin))
        }
        if (sites.isEmpty()) {
            return Pair(null, "enter at least one https:// site URL")
        }
        return Pair(sites, null)
    }

    private fun currentSites(): List<Site> {
        val file = File(filesDir, CONFIG_NAME)
        if (!file.isFile) return emptyList()
        return try {
            parseConfigJson(file.readText(Charsets.UTF_8)).first ?: emptyList()
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun currentConfigText(): String {
        val file = File(filesDir, CONFIG_NAME)
        if (!file.isFile) return ""
        val text = try {
            file.readText(Charsets.UTF_8)
        } catch (_: Throwable) {
            return ""
        }
        val parsed = try {
            parseConfigJson(text).first
        } catch (_: Throwable) {
            null
        }
        if (parsed != null) {
            return parsed.joinToString("\n") { "${it.id} ${it.origin}" }
        }
        return text
    }

    private fun writeConfig(sites: List<Site>) {
        val array = JSONArray()
        for (site in sites) {
            array.put(
                JSONObject()
                    .put("id", site.id)
                    .put("origin", site.origin)
            )
        }
        val rootJson = JSONObject().put("sites", array)
        File(filesDir, CONFIG_NAME).writeText(rootJson.toString(2) + "\n", Charsets.UTF_8)
    }

    private fun stopWebViews() {
        try {
            CookieManager.getInstance().flush()
        } catch (_: Throwable) {
        }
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
        contentContainer.removeAllViews()
        siteChips.clear()
        siteRow.removeAllViews()
    }

    private fun showConfigEditor(error: String?, hasExistingSites: Boolean) {
        stopWebViews()
        siteScroller.visibility = View.GONE
        statusRow.visibility = View.GONE
        editSitesButton?.visibility = View.GONE

        val scroll = ScrollView(this).apply {
            setBackgroundColor(COLOR_BG)
        }
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(32))
        }
        scroll.addView(form)

        val heading = TextView(this).apply {
            text = "Add your sites"
            textSize = 22f
            typeface = boldTypeface()
            setTextColor(COLOR_INK)
            includeFontPadding = false
        }
        form.addView(heading)

        val instructions = TextView(this).apply {
            text = "Enter 5 to 8 real sites, including Google, one per line. " +
                "Just a URL becomes Site-1, Site-2, and so on. You can write " +
                "Site-2 https://site.example to set the label.\n\n" +
                "Sites stay on this phone in app-private storage and are never logged or committed. " +
                "Default user agent, no injected scripts. Sign in by hand, then force-stop and relaunch to check persistence."
            textSize = 14f
            setTextColor(COLOR_MUTED)
            setLineSpacing(0f, 1.25f)
            setPadding(0, dp(10), 0, 0)
        }
        form.addView(instructions)

        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_VARIATION_URI or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE
            gravity = Gravity.TOP or Gravity.START
            minLines = 7
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(COLOR_INK)
            setHintTextColor(COLOR_HINT)
            hint = "https://...\nhttps://..."
            setLineSpacing(0f, 1.25f)
            background = rounded(COLOR_SURFACE, 14, COLOR_BORDER, 1)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
            setText(currentConfigText())
            setOnFocusChangeListener { _, hasFocus ->
                background = if (hasFocus) {
                    rounded(COLOR_SURFACE, 14, COLOR_ACCENT, 2)
                } else {
                    rounded(COLOR_SURFACE, 14, COLOR_BORDER, 1)
                }
            }
        }
        form.addView(input)

        val errorView = TextView(this).apply {
            text = error ?: ""
            textSize = 13f
            setTextColor(COLOR_DANGER)
            background = rounded(COLOR_DANGER_SOFT, 10)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
            visibility = if (error == null) View.GONE else View.VISIBLE
        }
        form.addView(errorView)

        val save = Button(this).apply {
            stylePillButton(this, "Save and start", filled = true)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(52)
            ).apply { topMargin = dp(20) }
            setOnClickListener {
                val result = parseConfigText(input.text.toString())
                val sites = result.first
                val parseError = result.second
                if (sites == null || parseError != null) {
                    errorView.text = parseError ?: "could not parse sites"
                    errorView.visibility = View.VISIBLE
                    return@setOnClickListener
                }
                try {
                    writeConfig(sites)
                    Log.i(TAG, "local site config saved; count=${sites.size}")
                    recreate()
                } catch (e: Throwable) {
                    errorView.text = "could not save config (${e.javaClass.simpleName})"
                    errorView.visibility = View.VISIBLE
                }
            }
        }
        form.addView(save)

        if (hasExistingSites) {
            val cancel = Button(this).apply {
                stylePillButton(this, "Cancel", filled = false)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(52)
                ).apply { topMargin = dp(10) }
                setOnClickListener { recreate() }
            }
            form.addView(cancel)
        }

        contentContainer.addView(
            scroll,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
    }

    private fun buildSiteButtons(sites: List<Site>) {
        siteChips.clear()
        for (site in sites) {
            val chip = Button(this).apply {
                isAllCaps = false
                text = site.id
                textSize = 14f
                typeface = mediumTypeface()
                minHeight = dp(48)
                minWidth = 0
                setPadding(dp(18), 0, dp(18), 0)
                stateListAnimator = null
                gravity = Gravity.CENTER
                includeFontPadding = false
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    dp(48)
                ).apply { marginEnd = dp(8) }
                contentDescription = "Open ${site.id}"
                setOnClickListener {
                    activeLabel = site.id
                    updateSiteChipStyles()
                    statusView.text = "${site.id} · Loading"
                    Log.i(TAG, "selected ${site.id}; loading with popup=${popupModeName()}")
                    mainWebView?.loadUrl(site.origin)
                }
            }
            siteChips.add(site.id to chip)
            siteRow.addView(chip)
        }
        updateSiteChipStyles()
    }

    private fun activeDisplayLabel(): String {
        return if (activeLabel == PROBE_LABEL) "Local probe" else activeLabel
    }

    private fun startLoadedSite(label: String, origin: String, isProbe: Boolean) {
        activeLabel = label
        updateSiteChipStyles()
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
            "Local probe · Loading"
        } else {
            "$label · Loading"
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
            setTextColor(COLOR_DANGER)
            setBackgroundColor(COLOR_SURFACE)
            setLineSpacing(0f, 1.3f)
            setPadding(dp(24), dp(24), dp(24), dp(24))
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
            setBackgroundColor(COLOR_SURFACE)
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
            setBackgroundColor(COLOR_SURFACE)
            setPadding(dp(20), dp(8), dp(12), dp(8))
        }
        val labelBlock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val label = TextView(this).apply {
            text = "Popup"
            setTextColor(COLOR_INK)
            textSize = 15f
            typeface = boldTypeface()
            includeFontPadding = false
        }
        val subtitle = TextView(this).apply {
            text = "Same profile store"
            setTextColor(COLOR_MUTED)
            textSize = 12f
            includeFontPadding = false
            setPadding(0, dp(2), 0, 0)
        }
        labelBlock.addView(label)
        labelBlock.addView(subtitle)
        header.addView(labelBlock)
        val close = Button(this).apply {
            stylePillButton(this, "Close", filled = false)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(48)
            )
            setOnClickListener { closeOverlay(overlay) }
        }
        header.addView(close)
        column.addView(header)
        val divider = View(this).apply { setBackgroundColor(COLOR_BORDER) }
        column.addView(
            divider,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(1)
            )
        )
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
            statusView.text = "${activeDisplayLabel()} · Loaded"
            Log.i(TAG, "page finished for $activeLabel; popup=${popupModeName()}")
        }

        override fun onReceivedError(
            view: WebView?,
            request: WebResourceRequest?,
            error: WebResourceError?
        ) {
            super.onReceivedError(view, request, error)
            if (request?.isForMainFrame == true) {
                statusView.text = "${activeDisplayLabel()} · Load failed (details redacted)"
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
