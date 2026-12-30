package org.strophe.spike2

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.util.Log
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.longbridge.nsh.ProfileBinding
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Spike 2 Android isolation harness.
 *
 * Slots A and B bind to named profiles through the patched NSH
 * ProfileBinding. The Default slot is the engine Default profile and is only
 * reachable by this harness; product code rejects that name. Any bind
 * failure, read-back mismatch or probe error fails closed and writes a FAIL
 * verdict.
 */
class MainActivity : Activity() {
    companion object {
        private const val TAG = "Spike2Harness"
        private const val HARNESS = "spike2-harness-android"
        private const val NSH_TAG = "v0.11.0"
        private const val NSH_COMMIT = "02c8f4fbae450c705340178e1ce34e49a44961c8"
        private const val DEFAULT_ORIGIN = "http://localhost:8750"
        private const val STEP_TIMEOUT_MS = 30000L
        private val SLOT_LABELS = listOf("A", "B", "Default")
    }

    private data class Slot(
        val label: String,
        val profileName: String?,
        val webView: WebView,
        val readBack: String,
        val cookieManager: CookieManager
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val slots = linkedMapOf<String, Slot>()
    private val permissionPrompts = Collections.synchronizedList(ArrayList<String>())
    private val popupProfileChecks = Collections.synchronizedList(ArrayList<String>())
    private val downloadAttempts = Collections.synchronizedList(ArrayList<String>())

    private lateinit var origin: String
    private lateinit var runId: String
    private var phase: String = "first"
    private var statusText: TextView? = null
    private var slotColumn: LinearLayout? = null
    private var popupLayer: FrameLayout? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        phase = intent?.getStringExtra("phase") ?: "first"
        runId = intent?.getStringExtra("run") ?: ""
        origin = intent?.getStringExtra("origin") ?: DEFAULT_ORIGIN
        // Restart-mode suffix and queued deletes run before any WebView in this
        // process. Failure here fails closed.
        val startupError = ProfileBinding.prepareProcess(applicationContext)
        buildUi()
        if (startupError != null) {
            writeFailure(phase, "profile startup failed: $startupError")
            return
        }
        if (runId.isEmpty() || !Regex("^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$").matches(runId)) {
            writeFailure(phase, "invalid or missing run id")
            return
        }
        if (!origin.startsWith("http://localhost:") && !origin.startsWith("http://127.0.0.1:")) {
            writeFailure(phase, "origin must be localhost or 127.0.0.1")
            return
        }
        thread(name = "spike2-$phase") {
            try {
                when (phase) {
                    "fail-closed" -> runFailClosed()
                    "first" -> runFirst()
                    "restore" -> runRestore()
                    "queued-delete-queue" -> runQueuedDeleteQueue()
                    "queued-delete-apply" -> runQueuedDeleteApply()
                    "restart-suffix-late" -> runRestartSuffixLate()
                    "restart-suffix-configure" -> runRestartSuffixConfigure()
                    "restart-suffix-set" -> runRestartSuffixSet()
                    "restart-suffix-probe" -> runRestartSuffixProbe()
                    "ram-hold" -> runRamHold()
                    else -> writeFailure(phase, "unknown phase: $phase")
                }
            } catch (t: Throwable) {
                writeFailure(phase, ProfileBinding.messageOf(t))
            }
        }
    }

    private fun buildUi() {
        val root = FrameLayout(this)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        val banner = TextView(this).apply {
            text = "Strophe Spike 2 | phase=$phase | run=$runId"
            textSize = 13f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.rgb(17, 24, 39))
            setPadding(20, 10, 20, 10)
            gravity = Gravity.CENTER_VERTICAL
        }
        column.addView(banner)
        statusText = TextView(this).apply {
            text = "starting"
            textSize = 12f
            setTextColor(Color.rgb(55, 65, 81))
            setBackgroundColor(Color.rgb(243, 244, 246))
            setPadding(20, 6, 20, 6)
        }
        column.addView(statusText)
        slotColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        column.addView(slotColumn)
        root.addView(column)
        popupLayer = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        root.addView(popupLayer)
        setContentView(root)
    }

    private fun setStatus(text: String) {
        mainHandler.post { statusText?.text = text }
        Log.i(TAG, text)
    }

    private fun <T> onMain(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val latch = CountDownLatch(1)
        var result: T? = null
        var error: Throwable? = null
        mainHandler.post {
            try {
                result = block()
            } catch (t: Throwable) {
                error = t
            } finally {
                latch.countDown()
            }
        }
        if (!latch.await(20, TimeUnit.SECONDS)) {
            throw IllegalStateException("main thread timeout")
        }
        error?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private fun expectedProfileName(label: String): String =
        if (label == "Default") ProfileBinding.DEFAULT_PROFILE_NAME else "S2_${runId}_$label"

    private fun bindSlot(label: String): Slot {
        val profileName = if (label == "Default") null else expectedProfileName(label)
        if (profileName != null) {
            val result = onMain { ProfileBinding.createBoundWebView(this, profileName) }
            if (!result.ok || result.webView == null) {
                throw IllegalStateException("slot $label profile bind failed closed: ${result.error}")
            }
            val view = result.webView!!
            val readBack = onMain { ProfileBinding.readBackProfileName(view) }
                ?: throw IllegalStateException("slot $label profile read-back returned null")
            if (readBack != profileName) {
                onMain { view.destroy() }
                throw IllegalStateException(
                    "slot $label profile read-back mismatch expected=$profileName actual=$readBack"
                )
            }
            val cookieManager = onMain {
                configureView(view, label)
                slotColumn?.addView(
                    view,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
                )
                ProfileBinding.cookieManager(view)
            }
            val slot = Slot(label, profileName, view, readBack, cookieManager)
            slots[label] = slot
            return slot
        }
        val view = onMain { WebView(this) }
        val readBack = onMain { ProfileBinding.readBackProfileName(view) }
            ?: throw IllegalStateException("slot Default profile read-back returned null")
        if (readBack != ProfileBinding.DEFAULT_PROFILE_NAME) {
            onMain { view.destroy() }
            throw IllegalStateException(
                "slot Default is not the engine Default profile: actual=$readBack"
            )
        }
        val cookieManager = onMain {
            configureView(view, label)
            slotColumn?.addView(
                view,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            )
            ProfileBinding.cookieManager(view)
        }
        val slot = Slot(label, null, view, readBack, cookieManager)
        slots[label] = slot
        return slot
    }

    private fun configureView(view: WebView, label: String) {
        val settings = view.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        settings.setSupportMultipleWindows(true)
        settings.javaScriptCanOpenWindowsAutomatically = true
        settings.mediaPlaybackRequiresUserGesture = false
        view.webViewClient = object : WebViewClient() {
            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true) {
                    Log.w(TAG, "main frame load error in slot $label")
                }
            }
        }
        view.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                val resources = request.resources.joinToString(",")
                permissionPrompts.add("$label:$resources")
                if (label == "A") {
                    request.grant(request.resources)
                } else {
                    request.deny()
                }
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                if (resultMsg == null) return false
                val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
                val popup = createPopup(label) ?: return false
                transport.webView = popup
                resultMsg.sendToTarget()
                return true
            }
        }
        view.setDownloadListener(DownloadListener { url, _, _, _, _ ->
            onDownload(label, url)
        })
    }

    private fun createPopup(label: String): WebView? {
        val slot = slots[label] ?: return null
        var popup: WebView? = null
        onMain {
            val view: WebView
            if (slot.profileName != null) {
                val result = ProfileBinding.createBoundWebView(this, slot.profileName)
                if (!result.ok || result.webView == null) {
                    Log.w(TAG, "popup bind failed closed in slot $label")
                    return@onMain
                }
                view = result.webView!!
                val readBack = ProfileBinding.readBackProfileName(view)
                popupProfileChecks.add("$label:${slot.profileName}:$readBack:${readBack == slot.profileName}")
                if (readBack != slot.profileName) {
                    view.destroy()
                    return@onMain
                }
            } else {
                view = WebView(this)
                val readBack = ProfileBinding.readBackProfileName(view)
                popupProfileChecks.add("$label:Default:$readBack:${readBack == ProfileBinding.DEFAULT_PROFILE_NAME}")
                if (readBack != ProfileBinding.DEFAULT_PROFILE_NAME) {
                    view.destroy()
                    return@onMain
                }
            }
            configureView(view, label)
            popupLayer?.addView(
                view,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            popup = view
        }
        return popup
    }

    private fun closePopups() {
        onMain {
            for (i in 0 until (popupLayer?.childCount ?: 0)) {
                val child = popupLayer?.getChildAt(i)
                if (child is WebView) {
                    try {
                        child.stopLoading()
                        child.destroy()
                    } catch (_: Throwable) {
                    }
                }
            }
            popupLayer?.removeAllViews()
        }
    }

    private fun onDownload(label: String, url: String) {
        thread(name = "spike2-dl-$label") {
            try {
                val slot = slots[label] ?: return@thread
                val code = fetchDownload(slot, url)
                downloadAttempts.add("$label:listener:$code")
            } catch (t: Throwable) {
                downloadAttempts.add("$label:listener:error:${t.javaClass.simpleName}")
            }
        }
    }

    private fun fetchDownload(slot: Slot, url: String): Int {
        val cookie = slot.cookieManager.getCookie(url) ?: ""
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 10000
            connection.readTimeout = 15000
            connection.requestMethod = "GET"
            if (cookie.isNotEmpty()) connection.setRequestProperty("Cookie", cookie)
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            stream?.use { it.readBytes() }
            return code
        } finally {
            connection.disconnect()
        }
    }

    private fun loadSlot(slot: Slot, url: String) {
        onMain { slot.webView.loadUrl(url) }
    }

    private fun httpGet(path: String): String {
        val connection = URL(origin + path).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 5000
            connection.readTimeout = 10000
            connection.requestMethod = "GET"
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                throw IllegalStateException("probe server HTTP $code for $path")
            }
            return text
        } finally {
            connection.disconnect()
        }
    }

    private fun httpPostJson(path: String, body: JSONObject): String {
        val bytes = body.toString().toByteArray(Charsets.UTF_8)
        val connection = URL(origin + path).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 5000
            connection.readTimeout = 10000
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                throw IllegalStateException("probe server HTTP $code for $path")
            }
            return text
        } finally {
            connection.disconnect()
        }
    }

    private fun getResults(): JSONObject = JSONObject(httpGet("/results?run=$runId"))

    private fun getReports(): JSONArray =
        JSONObject(httpGet("/report?run=$runId")).optJSONArray("reports") ?: JSONArray()

    private fun slotResult(results: JSONObject, label: String): JSONObject =
        results.optJSONObject("slots")?.optJSONObject(label) ?: JSONObject()

    private fun waitUntil(description: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + STEP_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(250)
        }
        throw IllegalStateException("timed out waiting for $description")
    }

    private fun waitForNewReport(
        startIndex: Int,
        description: String,
        predicate: (JSONObject) -> Boolean
    ): JSONObject {
        var found: JSONObject? = null
        waitUntil(description) {
            val reports = getReports()
            for (i in startIndex until reports.length()) {
                val report = reports.getJSONObject(i)
                if (predicate(report)) {
                    found = report
                    return@waitUntil true
                }
            }
            false
        }
        return found!!
    }

    private fun probeSlot(slot: Slot) {
        val before = slotResult(getResults(), slot.label).optInt("probe_seq", 0)
        loadSlot(slot, "$origin/probe?run=$runId&slot=${slot.label}&t=${System.nanoTime()}")
        waitUntil("probe report from slot ${slot.label}") {
            slotResult(getResults(), slot.label).optInt("probe_seq", 0) > before
        }
        val after = slotResult(getResults(), slot.label)
        if (!after.isNull("probe_error")) {
            val error = after.optString("probe_error", "")
            if (error.isNotEmpty()) {
                throw IllegalStateException("probe error in slot ${slot.label}: $error")
            }
        }
    }

    private fun setSlot(slot: Slot) {
        val start = getReports().length()
        loadSlot(slot, "$origin/set?run=$runId&slot=${slot.label}&t=${System.nanoTime()}")
        val report = waitForNewReport(start, "set report from slot ${slot.label}") { item ->
            item.optString("type") == "set" && item.optString("slot") == slot.label
        }
        val payload = report.optJSONObject("payload") ?: JSONObject()
        val errors = payload.optJSONArray("errors")
        if (errors != null && errors.length() > 0) {
            throw IllegalStateException("set page errors in slot ${slot.label}: $errors")
        }
    }

    private fun cookieHeader(slot: Slot): String {
        return try {
            slot.cookieManager.getCookie("$origin/") ?: ""
        } catch (t: Throwable) {
            throw IllegalStateException("cookie manager read failed in slot ${slot.label}: ${ProfileBinding.messageOf(t)}")
        }
    }

    private fun cookieNames(slot: Slot): List<String> {
        val header = cookieHeader(slot)
        if (header.isEmpty()) return emptyList()
        return header.split(';').map { it.trim().substringBefore('=') }.filter { it.isNotEmpty() }
    }

    private fun engineInfo(withSlots: Boolean): JSONObject {
        val info = JSONObject()
        val names = onMain { ProfileBinding.profileNames() }
        info.put("multi_profile_supported", ProfileBinding.isMultiProfileSupported())
        val multiProcess = try {
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROCESS) &&
                WebViewCompat.isMultiProcessEnabled()
        } catch (_: Throwable) {
            false
        }
        info.put("multi_process_enabled", multiProcess)
        info.put("profile_store_names", JSONArray(names))
        info.put(
            "webview_version",
            try {
                WebView.getCurrentWebViewPackage()?.versionName ?: "unknown"
            } catch (_: Throwable) {
                "unknown"
            }
        )
        if (withSlots) {
            val slotInfo = JSONObject()
            var allMatch = true
            for (label in SLOT_LABELS) {
                val slot = slots[label] ?: throw IllegalStateException("slot $label missing")
                val actual = onMain { ProfileBinding.readBackProfileName(slot.webView) }
                val expected = expectedProfileName(label)
                val match = actual == expected
                if (!match) allMatch = false
                slotInfo.put(
                    label,
                    JSONObject()
                        .put("expected", expected)
                        .put("read_back", actual ?: JSONObject.NULL)
                        .put("match", match)
                )
            }
            val namesList = names.toSet()
            val listsBoth = namesList.contains(expectedProfileName("A")) &&
                namesList.contains(expectedProfileName("B")) &&
                namesList.contains(ProfileBinding.DEFAULT_PROFILE_NAME)
            info.put("slots", slotInfo)
            info.put("profile_store_lists_both", listsBoth)
            info.put("ok", allMatch && listsBoth && info.optBoolean("multi_profile_supported", false))
        }
        return info
    }

    private fun check(slot: String, name: String, expected: String, observed: String, ok: Boolean, detail: String): JSONObject {
        return JSONObject()
            .put("name", name)
            .put("slot", slot)
            .put("expected", expected)
            .put("observed", observed)
            .put("ok", ok)
            .put("detail", detail)
    }

    private fun serverCheck(results: JSONObject, name: String): JSONObject? {
        val checks = results.optJSONArray("checks") ?: return null
        for (i in 0 until checks.length()) {
            val item = checks.getJSONObject(i)
            if (item.optString("name") == name) return item
        }
        return null
    }

    private fun storeStatus(results: JSONObject, store: String): String {
        for (slot in SLOT_LABELS) {
            val item = serverCheck(results, "store:$slot:$store") ?: return "MISSING"
            if (!item.optBoolean("graded", false)) return "UNGRADED"
            if (!item.optBoolean("ok", false)) return "FAIL"
        }
        return "PASS"
    }

    private fun cacheStatus(results: JSONObject): String {
        for (slot in SLOT_LABELS) {
            val item = serverCheck(results, "httpCache:$slot") ?: return "MISSING"
            if (!item.optBoolean("graded", false)) return "UNGRADED"
            if (!item.optBoolean("ok", false)) return "FAIL"
        }
        return "PASS"
    }

    private fun isolationSummary(results: JSONObject): JSONObject {
        val isolation = JSONObject()
        isolation.put("script_cookie", storeStatus(results, "scriptCookie"))
        isolation.put("http_only_cookie", storeStatus(results, "httpOnly"))
        isolation.put("local_storage", storeStatus(results, "localStorage"))
        isolation.put("session_storage", storeStatus(results, "sessionStorage"))
        isolation.put("indexed_db", storeStatus(results, "indexedDB"))
        isolation.put("cache_storage", storeStatus(results, "cacheStorage"))
        isolation.put("service_worker", storeStatus(results, "serviceWorker"))
        isolation.put("http_cache", cacheStatus(results))
        isolation.put(
            "ok",
            listOf(
                "script_cookie", "http_only_cookie", "local_storage", "session_storage",
                "indexed_db", "cache_storage", "service_worker", "http_cache"
            ).all { isolation.optString(it) == "PASS" }
        )
        return isolation
    }

    private fun downloadSummary(results: JSONObject): JSONObject {
        val raw = results.optJSONArray("downloads") ?: JSONArray()
        val slotsMap = JSONObject()
        for (i in 0 until raw.length()) {
            val entry = raw.getJSONObject(i)
            val slot = entry.optString("slot")
            slotsMap.put(slot, entry.optBoolean("authorized", false))
        }
        val checks = results.optJSONArray("checks") ?: JSONArray()
        var gradedCount = 0
        var allOk = true
        for (i in 0 until checks.length()) {
            val item = checks.getJSONObject(i)
            if (item.optString("name").startsWith("download:") && item.optBoolean("graded", false)) {
                gradedCount++
                if (!item.optBoolean("ok", false)) allOk = false
            }
        }
        val expectedOk = slotsMap.optBoolean("A", false) &&
            slotsMap.optBoolean("B", false) &&
            slotsMap.has("Default") && !slotsMap.optBoolean("Default", true)
        val ok = expectedOk && gradedCount > 0 && allOk
        return JSONObject()
            .put("status", if (ok) "PASS" else "FAIL")
            .put("A_authorized", slotsMap.opt("A"))
            .put("B_authorized", slotsMap.opt("B"))
            .put("Default_authorized", slotsMap.opt("Default"))
            .put("entries", raw)
            .put("local_attempts", JSONArray(downloadAttempts))
    }

    private fun bridgeSummary(reports: JSONArray): JSONObject {
        val values = JSONObject()
        for (slot in SLOT_LABELS) {
            var latest = ""
            for (i in reports.length() - 1 downTo 0) {
                val report = reports.getJSONObject(i)
                if (report.optString("type") == "bridge" && report.optString("slot") == slot) {
                    val payload = report.optJSONObject("payload") ?: JSONObject()
                    latest = payload.optString("typeof_nsh", "")
                    break
                }
            }
            values.put(slot, latest)
        }
        val ok = SLOT_LABELS.all { values.optString(it) == "undefined" }
        return JSONObject()
            .put("ok", ok)
            .put("status", if (ok) "PASS" else "FAIL")
            .put("slot_typeof_nsh", values)
    }

    private fun permissionSummary(reports: JSONArray, fallbackAsked: Boolean = false): JSONObject {
        fun outcome(slot: String): String? {
            for (i in reports.length() - 1 downTo 0) {
                val report = reports.getJSONObject(i)
                if (report.optString("type") == "perm" && report.optString("slot") == slot) {
                    return report.optJSONObject("payload")?.optString("outcome", "")
                }
            }
            return null
        }
        val aOutcome = outcome("A")
        val bOutcome = outcome("B")
        val bAsked = permissionPrompts.any { it.startsWith("B:") } || fallbackAsked ||
            (aOutcome != null && bOutcome != null)
        val prompts = if (permissionPrompts.isEmpty()) JSONArray() else JSONArray(permissionPrompts)
        val ok = aOutcome == "granted" && bOutcome == "denied" && bAsked
        return JSONObject()
            .put("status", if (ok) "PASS" else "FAIL")
            .put("A_outcome", aOutcome ?: JSONObject.NULL)
            .put("B_outcome", bOutcome ?: JSONObject.NULL)
            .put("B_was_asked", bAsked)
            .put("prompts", prompts)
    }

    private fun popupSummary(
        reports: JSONArray,
        results: JSONObject,
        fallbackProfileChecks: List<String> = emptyList()
    ): JSONObject {
        var open: JSONObject? = null
        var childReports = 0
        for (i in reports.length() - 1 downTo 0) {
            val report = reports.getJSONObject(i)
            if (report.optString("type") == "popup-open" &&
                report.optString("slot") == "A" &&
                report.optJSONObject("payload")?.optString("via") == "window.open"
            ) {
                open = report
                break
            }
        }
        for (i in 0 until reports.length()) {
            val report = reports.getJSONObject(i)
            if (report.optString("type") == "popup" && report.optString("slot") == "A") childReports++
        }
        if (open == null) {
            return JSONObject()
                .put("status", "MISSING")
                .put("blocked", JSONObject.NULL)
                .put("child_reports", 0)
        }
        val blocked = open.optJSONObject("payload")?.optBoolean("blocked", true) ?: true
        val checks = results.optJSONArray("checks") ?: JSONArray()
        var popupChecks = 0
        var popupChecksOk = true
        for (i in 0 until checks.length()) {
            val item = checks.getJSONObject(i)
            if (item.optString("name").startsWith("popup:A:") && item.optBoolean("graded", false)) {
                popupChecks++
                if (!item.optBoolean("ok", false)) popupChecksOk = false
            }
        }
        val profileChecks = if (popupProfileChecks.isNotEmpty()) {
            popupProfileChecks.toList()
        } else {
            fallbackProfileChecks
        }
        val profileChecksOk = profileChecks.isNotEmpty() && profileChecks.all { it.endsWith(":true") }
        val ok = !blocked && childReports > 0 && popupChecks > 0 && popupChecksOk && profileChecksOk
        return JSONObject()
            .put("status", if (ok) "PASS" else "FAIL")
            .put("blocked", blocked)
            .put("child_reports", childReports)
            .put("popup_profile_checks", JSONArray(profileChecks))
    }

    private fun probeErrors(results: JSONObject): JSONArray {
        val errors = JSONArray()
        val reasons = results.optJSONArray("reasons")
        if (reasons != null) {
            for (i in 0 until reasons.length()) {
                val reason = reasons.optString(i, "")
                if (reason.isNotEmpty()) errors.put(reason)
            }
        }
        val slotsObj = results.optJSONObject("slots")
        if (slotsObj != null) {
            for (slot in SLOT_LABELS) {
                val item = slotsObj.optJSONObject(slot) ?: continue
                if (!item.isNull("probe_error")) {
                    val error = item.optString("probe_error", "")
                    if (error.isNotEmpty()) errors.put("slot $slot probe error: $error")
                }
            }
        }
        return errors
    }

    private fun requireServerOk(results: JSONObject) {
        if (results.optString("overall") != "PASS") {
            throw IllegalStateException("probe server verdict ${results.optString("overall")}: ${results.optString("reasons")}")
        }
        if (results.optString("positive_control") != "PASS") {
            throw IllegalStateException("positive control in A is ${results.optString("positive_control")}")
        }
        val errors = probeErrors(results)
        if (errors.length() > 0) {
            throw IllegalStateException("probe errors: $errors")
        }
    }

    private fun runFailClosed() {
        setStatus("fail-closed: checking rejected names and read-back mismatch")
        val checks = JSONObject()
        val defaultRejected = ProfileBinding.validateProfileName("Default")
        checks.put("default_name_rejected", defaultRejected != null)
        val defaultResult = onMain { ProfileBinding.createBoundWebView(this, "Default") }
        checks.put("default_name_has_no_view", !defaultResult.ok && defaultResult.webView == null)
        val emptyResult = onMain { ProfileBinding.createBoundWebView(this, "") }
        checks.put("empty_name_rejected", !emptyResult.ok && emptyResult.webView == null)
        val nullResult = onMain { ProfileBinding.createBoundWebView(this, null) }
        checks.put("null_name_rejected", !nullResult.ok && nullResult.webView == null)
        val mismatchName = "S2_${runId}_Forced"
        val mismatchResult = onMain {
            ProfileBinding.createBoundWebViewForForcedMismatchTest(this, mismatchName, "S2_${runId}_Mismatch")
        }
        checks.put(
            "forced_readback_mismatch_rejected",
            !mismatchResult.ok && mismatchResult.webView == null &&
                (mismatchResult.error ?: "").contains("read-back mismatch")
        )
        checks.put("forced_readback_mismatch_has_no_view", mismatchResult.webView == null)
        val validName = "S2_${runId}_FailClosed"
        val validResult = onMain { ProfileBinding.createBoundWebView(this, validName) }
        var validReadBack: String? = null
        if (validResult.ok && validResult.webView != null) {
            validReadBack = onMain { ProfileBinding.readBackProfileName(validResult.webView) }
            onMain {
                try {
                    validResult.webView!!.stopLoading()
                    validResult.webView!!.destroy()
                } catch (_: Throwable) {
                }
            }
        }
        checks.put("valid_binding_readback_ok", validResult.ok && validReadBack == validName)
        checks.put("profile_store_lists_valid", onMain { ProfileBinding.profileNames().contains(validName) })
        val engine = engineInfo(withSlots = false)
        val ok = listOf(
            "default_name_rejected", "default_name_has_no_view", "empty_name_rejected",
            "null_name_rejected", "forced_readback_mismatch_rejected",
            "forced_readback_mismatch_has_no_view", "valid_binding_readback_ok",
            "profile_store_lists_valid"
        ).all { checks.optBoolean(it, false) } && engine.optBoolean("multi_profile_supported", false)
        val verdict = baseVerdict("fail-closed")
            .put("overall", if (ok) "PASS" else "FAIL")
            .put("checks", checks)
            .put("engine", engine)
        if (!ok) verdict.put("fatal", "fail-closed check failed: $checks")
        writeVerdict("fail-closed", verdict)
        setStatus("fail-closed verdict ${verdict.optString("overall")}")
    }

    private fun runFirst() {
        setStatus("first: binding slots A, B and harness Default")
        val slotA = bindSlot("A")
        val slotB = bindSlot("B")
        val slotDefault = bindSlot("Default")
        val engine = engineInfo(withSlots = true)
        if (!engine.optBoolean("ok", false)) {
            throw IllegalStateException("engine profile read-back failed: $engine")
        }
        probeSlot(slotDefault)
        setSlot(slotA)
        probeSlot(slotB)
        probeSlot(slotDefault)
        probeSlot(slotA)
        val cookieCheck = JSONObject()
        val expectedScript = "probe_script_$runId"
        val namesA = cookieNames(slotA)
        val namesB = cookieNames(slotB)
        val namesDefault = cookieNames(slotDefault)
        cookieCheck.put("A_has_script_cookie", namesA.contains(expectedScript))
        cookieCheck.put("B_has_script_cookie", namesB.contains(expectedScript))
        cookieCheck.put("Default_has_script_cookie", namesDefault.contains(expectedScript))
        cookieCheck.put("A_names", JSONArray(namesA))
        cookieCheck.put("B_names", JSONArray(namesB))
        cookieCheck.put("Default_names", JSONArray(namesDefault))
        cookieCheck.put(
            "ok",
            namesA.contains(expectedScript) &&
                !namesB.contains(expectedScript) &&
                !namesDefault.contains(expectedScript)
        )
        setSlot(slotB)
        probeSlot(slotB)
        probeSlot(slotA)
        probeSlot(slotDefault)

        val bridgeBaseline = getReports().length()
        for (slot in listOf(slotA, slotB, slotDefault)) {
            loadSlot(slot, "$origin/bridge?run=$runId&slot=${slot.label}&t=${System.nanoTime()}")
        }
        waitUntil("bridge reports from A, B and Default") {
            val reports = getReports()
            val seen = mutableSetOf<String>()
            for (i in bridgeBaseline until reports.length()) {
                val report = reports.getJSONObject(i)
                if (report.optString("type") == "bridge") seen.add(report.optString("slot"))
            }
            seen.containsAll(SLOT_LABELS)
        }

        val permBaselineA = getReports().length()
        loadSlot(slotA, "$origin/perm?run=$runId&slot=A&auto=1&t=${System.nanoTime()}")
        waitForNewReport(permBaselineA, "permission report from slot A") { report ->
            report.optString("type") == "perm" && report.optString("slot") == "A"
        }
        val permBaselineB = getReports().length()
        loadSlot(slotB, "$origin/perm?run=$runId&slot=B&auto=1&t=${System.nanoTime()}")
        waitForNewReport(permBaselineB, "permission report from slot B") { report ->
            report.optString("type") == "perm" && report.optString("slot") == "B"
        }

        val popupBaseline = getReports().length()
        loadSlot(slotA, "$origin/popup?run=$runId&slot=A&auto=1&t=${System.nanoTime()}")
        var popupOpen = false
        var popupChild = 0
        waitUntil("popup child report in slot A") {
            val reports = getReports()
            popupOpen = false
            popupChild = 0
            for (i in popupBaseline until reports.length()) {
                val report = reports.getJSONObject(i)
                if (report.optString("type") == "popup-open" &&
                    report.optString("slot") == "A" &&
                    report.optJSONObject("payload")?.optString("via") == "window.open" &&
                    report.optJSONObject("payload")?.optBoolean("blocked", true) == false
                ) {
                    popupOpen = true
                }
                if (report.optString("type") == "popup" && report.optString("slot") == "A") popupChild++
            }
            popupOpen && popupChild > 0
        }
        Thread.sleep(1500)
        closePopups()

        val downloadsBefore = getResults().optJSONArray("downloads")?.length() ?: 0
        for (slot in listOf(slotA, slotB, slotDefault)) {
            val url = "$origin/download?run=$runId&slot=${slot.label}&t=${System.nanoTime()}"
            val code = fetchDownload(slot, url)
            downloadAttempts.add("${slot.label}:direct:$code")
        }
        waitUntil("download records for A, B and Default") {
            val downloads = getResults().optJSONArray("downloads") ?: JSONArray()
            if (downloads.length() < downloadsBefore + 3) return@waitUntil false
            val seen = mutableSetOf<String>()
            for (i in downloadsBefore until downloads.length()) {
                seen.add(downloads.getJSONObject(i).optString("slot"))
            }
            seen.containsAll(SLOT_LABELS)
        }

        for (slot in listOf(slotA, slotB, slotDefault)) {
            try {
                slot.cookieManager.flush()
            } catch (_: Throwable) {
            }
        }
        // Leave the probe pages and let the engine commit Cache Storage and
        // the profile stores before CI kills the process.
        onMain {
            for (slot in listOf(slotA, slotB, slotDefault)) {
                try {
                    slot.webView.loadUrl("about:blank")
                } catch (_: Throwable) {
                }
            }
        }
        Thread.sleep(2500)
        for (slot in listOf(slotA, slotB, slotDefault)) {
            try {
                slot.cookieManager.flush()
            } catch (_: Throwable) {
            }
        }
        Thread.sleep(500)
        val results = getResults()
        val reports = getReports()
        val isolation = isolationSummary(results)
        val downloads = downloadSummary(results)
        val bridge = bridgeSummary(reports)
        val permissions = permissionSummary(reports)
        val popup = popupSummary(reports, results)
        val errors = probeErrors(results)
        val serverOk = results.optString("overall") == "PASS" &&
            results.optString("positive_control") == "PASS" && errors.length() == 0
        val checks = JSONObject()
            .put("engine_readback_ok", engine.optBoolean("ok", false))
            .put("probe_server_ok", serverOk)
            .put("positive_control_ok", results.optString("positive_control") == "PASS")
            .put("cookie_names_ok", cookieCheck.optBoolean("ok", false))
            .put("bridge_ok", bridge.optBoolean("ok", false))
            .put("permission_prompt_ok", permissions.optString("status") == "PASS")
            .put("popup_sharing_store_ok", popup.optString("status") == "PASS")
            .put("download_auth_ok", downloads.optString("status") == "PASS")
            .put("isolation_ok", isolation.optBoolean("ok", false))
        val ok = listOf(
            "engine_readback_ok", "probe_server_ok", "positive_control_ok", "cookie_names_ok",
            "bridge_ok", "permission_prompt_ok", "popup_sharing_store_ok",
            "download_auth_ok", "isolation_ok"
        ).all { checks.optBoolean(it, false) }
        val verdict = baseVerdict("first")
            .put("phase1_complete", true)
            .put("overall", if (ok) "PASS" else "FAIL")
            .put("engine", engine)
            .put("probe_server_overall", results.optString("overall"))
            .put("positive_control", results.optString("positive_control"))
            .put("probe_errors", errors)
            .put("server_verdict", results)
            .put("checks", checks)
            .put("cookie_names", cookieCheck)
            .put("permission_prompt", permissions)
            .put("popup_sharing_store", popup)
            .put("bridge", bridge)
            .put("download_auth", downloads)
            .put("isolation", isolation)
        if (!ok) verdict.put("fatal", "phase first checks failed: $checks")
        writeVerdict("first", verdict)
        setStatus("first verdict ${verdict.optString("overall")}")
    }

    private fun runRestore() {
        setStatus("restore: rebinding slots A, B and harness Default after kill")
        val slotA = bindSlot("A")
        val slotB = bindSlot("B")
        val slotDefault = bindSlot("Default")
        val engine = engineInfo(withSlots = true)
        if (!engine.optBoolean("ok", false)) {
            throw IllegalStateException("engine profile read-back failed after restart: $engine")
        }
        val phase1File = File(filesDir, "verdict-first.json")
        if (!phase1File.isFile) {
            throw IllegalStateException("phase1 verdict is missing in app files; cannot confirm restore")
        }
        val phase1 = JSONObject(phase1File.readText(Charsets.UTF_8))
        val phase1Engine = phase1.optJSONObject("engine") ?: JSONObject()
        val sameProfiles = SLOT_LABELS.all { label ->
            val oldName = phase1Engine.optJSONObject("slots")?.optJSONObject(label)?.optString("read_back")
            val newName = engine.optJSONObject("slots")?.optJSONObject(label)?.optString("read_back")
            oldName == newName
        }
        if (!sameProfiles) {
            throw IllegalStateException("profile read-back names changed across restart")
        }
        val marker = JSONObject()
            .put("type", "phase")
            .put("run", runId)
            .put("payload", JSONObject().put("phase", "restore"))
        httpPostJson("/report", marker)
        probeSlot(slotA)
        probeSlot(slotB)
        probeSlot(slotDefault)

        val fallbackAsked = phase1.optJSONObject("permission_prompt")?.optBoolean("B_was_asked", false) ?: false
        val fallbackPopupChecks = ArrayList<String>()
        val popupArray = phase1.optJSONObject("popup_sharing_store")?.optJSONArray("popup_profile_checks")
        if (popupArray != null) {
            for (i in 0 until popupArray.length()) fallbackPopupChecks.add(popupArray.optString(i, ""))
        }
        val results = getResults()
        val reports = getReports()
        val isolation = isolationSummary(results)
        val downloads = downloadSummary(results)
        val bridge = bridgeSummary(reports)
        val permissions = permissionSummary(reports, fallbackAsked)
        val popup = popupSummary(reports, results, fallbackPopupChecks)
        val errors = probeErrors(results)
        val serverOk = results.optString("overall") == "PASS" &&
            results.optString("positive_control") == "PASS" && errors.length() == 0
        val checks = JSONObject()
            .put("engine_readback_ok", engine.optBoolean("ok", false))
            .put("restart_same_profiles", sameProfiles)
            .put("probe_server_ok", serverOk)
            .put("positive_control_ok", results.optString("positive_control") == "PASS")
            .put("bridge_ok", bridge.optBoolean("ok", false))
            .put("permission_prompt_ok", permissions.optString("status") == "PASS")
            .put("popup_sharing_store_ok", popup.optString("status") == "PASS")
            .put("download_auth_ok", downloads.optString("status") == "PASS")
            .put("isolation_ok", isolation.optBoolean("ok", false))
        val ok = listOf(
            "engine_readback_ok", "restart_same_profiles", "probe_server_ok",
            "positive_control_ok", "bridge_ok", "permission_prompt_ok",
            "popup_sharing_store_ok", "download_auth_ok", "isolation_ok"
        ).all { checks.optBoolean(it, false) }
        val verdict = baseVerdict("restore")
            .put("overall", if (ok) "PASS" else "FAIL")
            .put("engine", engine)
            .put("restart_same_profiles", sameProfiles)
            .put("probe_server_overall", results.optString("overall"))
            .put("positive_control", results.optString("positive_control"))
            .put("probe_errors", errors)
            .put("server_verdict", results)
            .put("checks", checks)
            .put("permission_prompt", permissions)
            .put("popup_sharing_store", popup)
            .put("bridge", bridge)
            .put("download_auth", downloads)
            .put("isolation", isolation)
        if (!ok) verdict.put("fatal", "restore checks failed: $checks")
        writeVerdict("restore", verdict)
        setStatus("restore verdict ${verdict.optString("overall")}")
    }

    private fun configureDataView(view: WebView) {
        val settings = view.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        CookieManager.getInstance().setAcceptCookie(true)
    }

    private fun loadAndWait(view: WebView, url: String) {
        val latch = CountDownLatch(1)
        onMain {
            view.webViewClient = object : WebViewClient() {
                override fun onPageFinished(v: WebView?, u: String?) {
                    latch.countDown()
                }

                override fun onReceivedError(v: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                    if (request?.isForMainFrame == true) latch.countDown()
                }
            }
            view.loadUrl(url)
        }
        if (!latch.await(30, TimeUnit.SECONDS)) {
            throw IllegalStateException("timed out loading $url")
        }
    }

    private fun evaluateString(view: WebView, script: String): String {
        val latch = CountDownLatch(1)
        var result = ""
        onMain {
            view.evaluateJavascript(script) { value ->
                result = value ?: ""
                latch.countDown()
            }
        }
        if (!latch.await(20, TimeUnit.SECONDS)) {
            throw IllegalStateException("timed out evaluating script")
        }
        return result
    }

    private fun evaluateJson(view: WebView, script: String): JSONObject {
        val raw = evaluateString(view, script)
        val decoded = try {
            org.json.JSONTokener(raw).nextValue() as? String ?: raw
        } catch (_: Throwable) {
            raw
        }
        return JSONObject(decoded)
    }

    private fun runQueuedDeleteQueue() {
        setStatus("queued-delete-queue: writing data, then queueing delete")
        val profileName = "S2_${runId}_Queued"
        val result = onMain { ProfileBinding.createBoundWebView(this, profileName) }
        if (!result.ok || result.webView == null) {
            throw IllegalStateException("queued profile bind failed closed: ${result.error}")
        }
        val view = result.webView!!
        val checks = JSONObject()
        try {
            val readBack = onMain { ProfileBinding.readBackProfileName(view) }
            checks.put("bound_readback_ok", readBack == profileName)
            onMain { configureDataView(view) }
            loadAndWait(view, "$origin/")
            val key = "strophe_delete_$runId"
            val value = runId
            val script = "(function(){var k='${key}';var v='${value}';" +
                "document.cookie=k+'='+v+'; path=/';localStorage.setItem(k,v);" +
                "return JSON.stringify({cookie_ok:document.cookie.indexOf(k+'='+v)>=0,local_value:localStorage.getItem(k)||''});})()"
            val set = evaluateJson(view, script)
            val written = set.optBoolean("cookie_ok", false) && set.optString("local_value", "") == value
            checks.put("token_written", written)
            onMain { view.loadUrl("about:blank") }
            Thread.sleep(1200)
            try {
                onMain { ProfileBinding.cookieManager(view).flush() }
            } catch (_: Throwable) {
            }
            Thread.sleep(300)
        } finally {
            onMain {
                try {
                    view.stopLoading()
                    view.destroy()
                } catch (_: Throwable) {
                }
            }
        }
        val queueError = onMain { ProfileBinding.queueProfileDelete(applicationContext, profileName) }
        val pending = ProfileBinding.pendingProfileDeletes(applicationContext)
        val names = onMain { ProfileBinding.profileNames() }
        checks.put("queued_contains_profile", queueError == null && pending.contains(profileName))
        checks.put("profile_still_listed_before_restart", names.contains(profileName))
        val ok = listOf("bound_readback_ok", "token_written", "queued_contains_profile", "profile_still_listed_before_restart")
            .all { checks.optBoolean(it, false) }
        val verdict = baseVerdict("queued-delete-queue")
            .put("overall", if (ok) "PASS" else "FAIL")
            .put("profile_name", profileName)
            .put("checks", checks)
            .put("queue_error", queueError ?: "")
        if (!ok) verdict.put("fatal", "queued delete setup failed: $checks")
        writeVerdict("queued-delete-queue", verdict)
        setStatus("queued-delete-queue verdict ${verdict.optString("overall")}")
    }

    private fun runQueuedDeleteApply() {
        setStatus("queued-delete-apply: verifying the delete drained at process start")
        val profileName = "S2_${runId}_Queued"
        val processed = ProfileBinding.lastProcessedDeletes()
        val pending = ProfileBinding.pendingProfileDeletes(applicationContext)
        val names = onMain { ProfileBinding.profileNames() }
        val checks = JSONObject()
            .put("processed_contains_profile", processed.contains(profileName))
            .put("profile_absent_after_restart", !names.contains(profileName))
            .put("pending_queue_empty", pending.isEmpty())
        val ok = listOf("processed_contains_profile", "profile_absent_after_restart", "pending_queue_empty")
            .all { checks.optBoolean(it, false) }
        val verdict = baseVerdict("queued-delete-apply")
            .put("overall", if (ok) "PASS" else "FAIL")
            .put("profile_name", profileName)
            .put("checks", checks)
            .put("processed", JSONArray(processed))
            .put("pending", JSONArray(pending))
            .put("profile_store_names", JSONArray(names))
        if (!ok) verdict.put("fatal", "queued delete did not drain at startup: $checks")
        writeVerdict("queued-delete-apply", verdict)
        setStatus("queued-delete-apply verdict ${verdict.optString("overall")}")
    }

    private fun runRestartSuffixLate() {
        setStatus("restart-suffix-late: attempting a suffix after WebView creation")
        val view = onMain { WebView(this) }
        val checks = JSONObject()
        try {
            checks.put("webview_created_before_suffix", true)
            val error = ProfileBinding.applyDataDirectorySuffix("late-$runId")
            checks.put("late_suffix_rejected", error != null && error.isNotEmpty())
            checks.put("late_suffix_error", error ?: "")
        } finally {
            onMain {
                try {
                    view.destroy()
                } catch (_: Throwable) {
                }
            }
        }
        val ok = checks.optBoolean("webview_created_before_suffix", false) &&
            checks.optBoolean("late_suffix_rejected", false)
        val verdict = baseVerdict("restart-suffix-late")
            .put("overall", if (ok) "PASS" else "FAIL")
            .put("checks", checks)
        if (!ok) verdict.put("fatal", "late data directory suffix was not rejected: $checks")
        writeVerdict("restart-suffix-late", verdict)
        setStatus("restart-suffix-late verdict ${verdict.optString("overall")}")
    }

    private fun runRestartSuffixConfigure() {
        setStatus("restart-suffix-configure: storing next-start suffix")
        val suffix = intent?.getStringExtra("suffix") ?: ""
        val error = ProfileBinding.setRestartModeSuffix(applicationContext, suffix)
        val configured = ProfileBinding.configuredRestartModeSuffix(applicationContext)
        val checks = JSONObject()
            .put("suffix_persisted", error == null && configured == suffix && suffix.isNotEmpty())
            .put("suffix", suffix)
            .put("error", error ?: "")
        val ok = checks.optBoolean("suffix_persisted", false)
        val verdict = baseVerdict("restart-suffix-configure")
            .put("overall", if (ok) "PASS" else "FAIL")
            .put("checks", checks)
        if (!ok) verdict.put("fatal", "restart suffix was not persisted: $checks")
        writeVerdict("restart-suffix-configure", verdict)
        setStatus("restart-suffix-configure verdict ${verdict.optString("overall")}")
    }

    private fun runRestartSuffixSet() {
        setStatus("restart-suffix-set: writing storage under the applied suffix")
        val stored = ProfileBinding.configuredRestartModeSuffix(applicationContext) ?: ""
        val applied = ProfileBinding.appliedDataDirectorySuffix()
        val view = onMain { WebView(this).also { configureDataView(it) } }
        val checks = JSONObject()
        try {
            val key = tokenKey()
            val value = tokenValue()
            loadAndWait(view, "$origin/")
            val script = "(function(){var k='${key}';var v='${value}';" +
                "document.cookie=k+'='+v+'; path=/';localStorage.setItem(k,v);" +
                "return JSON.stringify({cookie_ok:document.cookie.indexOf(k+'='+v)>=0,local_value:localStorage.getItem(k)||''});})()"
            val set = evaluateJson(view, script)
            checks.put("suffix_applied", stored.isNotEmpty() && applied == stored)
            checks.put("applied_suffix", applied ?: "")
            checks.put("stored_suffix", stored)
            checks.put("token_written", set.optBoolean("cookie_ok", false) && set.optString("local_value", "") == value)
            onMain { view.loadUrl("about:blank") }
            Thread.sleep(1200)
            try {
                onMain { CookieManager.getInstance().flush() }
            } catch (_: Throwable) {
            }
            Thread.sleep(300)
        } finally {
            onMain {
                try {
                    view.stopLoading()
                    view.destroy()
                } catch (_: Throwable) {
                }
            }
        }
        val ok = listOf("suffix_applied", "token_written").all { checks.optBoolean(it, false) }
        val verdict = baseVerdict("restart-suffix-set")
            .put("overall", if (ok) "PASS" else "FAIL")
            .put("checks", checks)
        if (!ok) verdict.put("fatal", "restart suffix set phase failed: $checks")
        writeVerdict("restart-suffix-set", verdict)
        setStatus("restart-suffix-set verdict ${verdict.optString("overall")}")
    }

    private fun runRestartSuffixProbe() {
        val expect = intent?.getStringExtra("expect") ?: "present"
        val nextSuffix = intent?.getStringExtra("nextSuffix") ?: ""
        setStatus("restart-suffix-probe: expecting $expect")
        val stored = ProfileBinding.configuredRestartModeSuffix(applicationContext) ?: ""
        val applied = ProfileBinding.appliedDataDirectorySuffix()
        val view = onMain { WebView(this).also { configureDataView(it) } }
        val checks = JSONObject()
        try {
            val key = tokenKey()
            val value = tokenValue()
            loadAndWait(view, "$origin/")
            val script = "(function(){var k='${key}';var v='${value}';" +
                "return JSON.stringify({cookie_present:document.cookie.indexOf(k+'='+v)>=0," +
                "local_present:localStorage.getItem(k)===v});})()"
            val got = evaluateJson(view, script)
            val cookiePresent = got.optBoolean("cookie_present", false)
            val localPresent = got.optBoolean("local_present", false)
            val present = cookiePresent && localPresent
            val matches = when (expect) {
                "present" -> present
                "absent" -> !cookiePresent && !localPresent
                else -> false
            }
            checks.put("suffix_applied", stored.isNotEmpty() && applied == stored)
            checks.put("applied_suffix", applied ?: "")
            checks.put("stored_suffix", stored)
            checks.put("expect_present", expect == "present")
            checks.put("cookie_present", cookiePresent)
            checks.put("local_storage_present", localPresent)
            checks.put("matches_expected", matches)
        } finally {
            onMain {
                try {
                    view.stopLoading()
                    view.destroy()
                } catch (_: Throwable) {
                }
            }
        }
        if (expect == "present" && nextSuffix.isNotEmpty()) {
            val error = ProfileBinding.setRestartModeSuffix(applicationContext, nextSuffix)
            checks.put(
                "next_suffix_stored",
                error == null && ProfileBinding.configuredRestartModeSuffix(applicationContext) == nextSuffix
            )
        } else if (expect == "absent") {
            val error = ProfileBinding.clearRestartModeSuffix(applicationContext)
            checks.put(
                "suffix_cleared",
                error == null && ProfileBinding.configuredRestartModeSuffix(applicationContext) == null
            )
        }
        val ok = checks.optBoolean("suffix_applied", false) &&
            checks.optBoolean("matches_expected", false) &&
            (!checks.has("next_suffix_stored") || checks.optBoolean("next_suffix_stored", false)) &&
            (!checks.has("suffix_cleared") || checks.optBoolean("suffix_cleared", false))
        val verdict = baseVerdict("restart-suffix-probe")
            .put("overall", if (ok) "PASS" else "FAIL")
            .put("expect", expect)
            .put("checks", checks)
        if (!ok) verdict.put("fatal", "restart suffix probe failed: $checks")
        writeVerdict("restart-suffix-probe", verdict)
        setStatus("restart-suffix-probe verdict ${verdict.optString("overall")}")
    }

    private fun runRamHold() {
        val count = intent?.getStringExtra("count")?.toIntOrNull() ?: 1
        if (count !in 1..16) {
            throw IllegalStateException("count must be between 1 and 16")
        }
        setStatus("ram-hold: binding $count live profiles")
        val profiles = JSONArray()
        val readbacks = JSONArray()
        for (i in 0 until count) {
            val profileName = "S2_${runId}_V$i"
            val result = onMain { ProfileBinding.createBoundWebView(this, profileName) }
            if (!result.ok || result.webView == null) {
                throw IllegalStateException("ram view $i bind failed closed: ${result.error}")
            }
            val view = result.webView!!
            val readBack = onMain { ProfileBinding.readBackProfileName(view) }
            if (readBack != profileName) {
                onMain {
                    try {
                        view.stopLoading()
                        view.destroy()
                    } catch (_: Throwable) {
                    }
                }
                throw IllegalStateException("ram view $i read-back mismatch: $readBack")
            }
            val cookieManager = onMain {
                configureDataView(view)
                slotColumn?.addView(
                    view,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
                )
                ProfileBinding.cookieManager(view)
            }
            slots["V$i"] = Slot("V$i", profileName, view, readBack!!, cookieManager)
            profiles.put(profileName)
            readbacks.put(
                JSONObject()
                    .put("label", "V$i")
                    .put("profile_name", readBack)
                    .put("match", true)
            )
        }
        onMain {
            for (slot in slots.values) {
                try {
                    slot.webView.loadUrl("$origin/")
                } catch (_: Throwable) {
                }
            }
        }
        Thread.sleep(2000)
        val checks = JSONObject()
            .put("views_bound", readbacks.length() == count)
            .put("readbacks_match", readbacks.length() == count)
        val ok = checks.optBoolean("views_bound", false) && checks.optBoolean("readbacks_match", false)
        val verdict = baseVerdict("ram-hold")
            .put("overall", if (ok) "PASS" else "FAIL")
            .put("count", count)
            .put("profiles", profiles)
            .put("readbacks", readbacks)
            .put("checks", checks)
        if (!ok) verdict.put("fatal", "ram-hold views did not bind: $checks")
        writeVerdict("ram-hold", verdict)
        setStatus("ram-hold verdict ${verdict.optString("overall")} count=$count")
    }

    private fun tokenKey(): String = "strophe_suffix_$runId"

    private fun tokenValue(): String = runId

    private fun baseVerdict(phaseName: String): JSONObject {
        return JSONObject()
            .put("run", runId)
            .put("phase", phaseName)
            .put("harness", HARNESS)
            .put("nsh", JSONObject().put("tag", NSH_TAG).put("commit", NSH_COMMIT).put("patches", "patches/nsh-v0.11.0"))
            .put("generated_at_unix", System.currentTimeMillis() / 1000)
    }

    private fun writeVerdict(phaseName: String, verdict: JSONObject) {
        try {
            val file = File(filesDir, "verdict-$phaseName.json")
            file.writeText(verdict.toString(2), Charsets.UTF_8)
            if (phaseName == "first") {
                File(filesDir, "phase1.ready").writeText("ready\n", Charsets.UTF_8)
            }
            Log.i(TAG, "verdict $phaseName overall=${verdict.optString("overall")}")
        } catch (t: Throwable) {
            Log.e(TAG, "could not write verdict $phaseName: ${t.javaClass.simpleName}")
        }
    }

    private fun writeFailure(phaseName: String, message: String) {
        val verdict = baseVerdict(phaseName)
            .put("overall", "FAIL")
            .put("fatal", message)
        if (phaseName == "first") verdict.put("phase1_complete", false)
        writeVerdict(phaseName, verdict)
        setStatus("verdict $phaseName FAIL: $message")
    }

    override fun onDestroy() {
        closePopups()
        for (slot in slots.values) {
            try {
                slot.webView.stopLoading()
                slot.webView.destroy()
            } catch (_: Throwable) {
            }
        }
        slots.clear()
        super.onDestroy()
    }
}
