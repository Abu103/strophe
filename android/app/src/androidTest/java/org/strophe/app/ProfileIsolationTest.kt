package org.strophe.app

import android.app.Activity
import android.content.Intent
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.WebViewCompat
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.net.HttpURLConnection
import java.net.URL

@RunWith(AndroidJUnit4::class)
class ProfileIsolationTest {
    companion object {
        private val SLOT_LABELS = listOf("A", "B", "Default")
        private val STORES = listOf(
            "scriptCookie",
            "httpOnly",
            "localStorage",
            "sessionStorage",
            "indexedDB",
            "cacheStorage",
            "serviceWorker"
        )
        private const val STEP_TIMEOUT_MS = 60_000L
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private lateinit var phase: String
    private lateinit var runId: String
    private lateinit var origin: String
    private lateinit var activity: Activity
    private lateinit var factory: ProfileWebViewFactory

    private class Slot(
        val label: String,
        val webView: WebView,
        val cookieManager: CookieManager,
        val bound: BoundWebView?
    )

    @Before
    fun setUp() {
        val args = InstrumentationRegistry.getArguments()
        phase = args.getString("phase") ?: throw AssertionError("missing phase argument")
        runId = args.getString("run") ?: throw AssertionError("missing run argument")
        origin = args.getString("origin") ?: "http://localhost:8750"
        require(runId.matches(Regex("^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$"))) {
            "invalid run argument"
        }
        val intent = Intent(instrumentation.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        activity = instrumentation.startActivitySync(intent)
            ?: throw AssertionError("could not start MainActivity")
        factory = ProfileWebViewFactory(activity)
    }

    @After
    fun tearDown() {
        try {
            onMain { activity.finish() }
        } catch (_: Throwable) {
        }
    }

    @Test
    fun profileIsolationPhase() {
        when (phase) {
            "first" -> runFirst()
            "restore" -> runRestore()
            else -> throw AssertionError("unknown phase: $phase")
        }
    }

    private fun <T> onMain(block: () -> T): T {
        var result: T? = null
        var failure: Throwable? = null
        instrumentation.runOnMainSync {
            try {
                result = block()
            } catch (t: Throwable) {
                failure = t
            }
        }
        failure?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private fun profileName(slot: String): String = "compose_${runId}_$slot"

    private fun assertRejectedBindings() {
        val badNames = listOf(null, "", "Default")
        for (bad in badNames) {
            val result = onMain { factory.create(bad) }
            assertTrue(
                "profile name ${bad ?: "null"} must be rejected: $result",
                result is ProfileWebViewFactory.Result.Failure
            )
            assertNull(
                "profile name ${bad ?: "null"} must return no view",
                (result as? ProfileWebViewFactory.Result.Success)?.bound?.webView
            )
        }

        val mismatchFactory = ProfileWebViewFactory(activity) { "forced-mismatch" }
        val mismatchName = "compose_${runId}_Mismatch"
        val mismatch = onMain { mismatchFactory.create(mismatchName) }
        assertTrue(
            "forced read-back mismatch must fail: $mismatch",
            mismatch is ProfileWebViewFactory.Result.Failure
        )
        assertNull(
            "forced read-back mismatch must return no view",
            (mismatch as? ProfileWebViewFactory.Result.Success)?.bound?.webView
        )
        val mismatchError = (mismatch as? ProfileWebViewFactory.Result.Failure)?.error ?: ""
        assertTrue(
            "forced mismatch error should name the read-back mismatch, got: $mismatchError",
            mismatchError.contains("read-back mismatch")
        )
    }

    private fun createBoundSlot(label: String, profile: String): Slot {
        val result = onMain { factory.create(profile) }
        val bound = when (result) {
            is ProfileWebViewFactory.Result.Success -> result.bound
            is ProfileWebViewFactory.Result.Failure -> {
                throw AssertionError("slot $label failed to bind $profile: ${result.error}")
            }
        }
        val view = bound.webView ?: throw AssertionError("slot $label returned no view")
        val readBack = onMain { WebViewCompat.getProfile(view)?.name }
        assertEquals("engine read-back for slot $label", profile, readBack)
        assertEquals("bound profile name for slot $label", profile, bound.profileName)
        return Slot(label, view, bound.cookieManager, bound)
    }

    private fun createDefaultSlot(): Slot {
        val view = onMain {
            CookieManager.getInstance().setAcceptCookie(true)
            WebView(activity).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.cacheMode = WebSettings.LOAD_DEFAULT
            }
        }
        return Slot("Default", view, CookieManager.getInstance(), null)
    }

    private fun runFirst() {
        assertRejectedBindings()
        val profileA = profileName("A")
        val profileB = profileName("B")
        val slotA = createBoundSlot("A", profileA)
        // Deliberate break for the failure-proof run: slot B uses A's
        // profile, with read-back passing, so the leak assertions must fail.
        val slotB = createBoundSlot("B", profileA)
        val slotDefault = createDefaultSlot()
        val slots = listOf(slotA, slotB, slotDefault)
        try {
            probeSlot(slotDefault)
            setSlot(slotA)
            probeSlot(slotB)
            probeSlot(slotDefault)
            probeSlot(slotA)
            setSlot(slotB)
            probeSlot(slotB)
            probeSlot(slotA)
            probeSlot(slotDefault)

            val verdict = getResults()
            assertIsolation(verdict, "first")
            flushAndLeave(slots)
        } finally {
            destroySlots(slots)
        }
    }

    private fun runRestore() {
        val profileA = profileName("A")
        val profileB = profileName("B")
        val slotA = createBoundSlot("A", profileA)
        val slotB = createBoundSlot("B", profileB)
        val slotDefault = createDefaultSlot()
        val slots = listOf(slotA, slotB, slotDefault)
        try {
            val marker = JSONObject()
                .put("type", "phase")
                .put("run", runId)
                .put("payload", JSONObject().put("phase", "restore"))
            httpPostJson("/report", marker)

            probeSlot(slotA)
            probeSlot(slotB)
            probeSlot(slotDefault)

            val verdict = getResults()
            assertIsolation(verdict, "restore")
            flushAndLeave(slots)
        } finally {
            destroySlots(slots)
        }
    }

    private fun flushAndLeave(slots: List<Slot>) {
        for (slot in slots) {
            try {
                slot.cookieManager.flush()
            } catch (_: Throwable) {
            }
        }
        onMain {
            for (slot in slots) {
                try {
                    slot.webView.loadUrl("about:blank")
                } catch (_: Throwable) {
                }
            }
        }
        Thread.sleep(2500)
        for (slot in slots) {
            try {
                slot.cookieManager.flush()
            } catch (_: Throwable) {
            }
        }
        Thread.sleep(500)
    }

    private fun destroySlots(slots: List<Slot>) {
        try {
            onMain {
                for (slot in slots) {
                    try {
                        slot.webView.stopLoading()
                    } catch (_: Throwable) {
                    }
                    try {
                        slot.webView.destroy()
                    } catch (_: Throwable) {
                    }
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun load(slot: Slot, path: String) {
        onMain { slot.webView.loadUrl(origin + path) }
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
                throw AssertionError("probe server HTTP $code for $path")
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
                throw AssertionError("probe server HTTP $code for $path")
            }
            return text
        } finally {
            connection.disconnect()
        }
    }

    private fun getResults(): JSONObject = JSONObject(httpGet("/results?run=$runId"))

    private fun getReports(): JSONArray {
        return JSONObject(httpGet("/report?run=$runId")).optJSONArray("reports") ?: JSONArray()
    }

    private fun slotResult(results: JSONObject, label: String): JSONObject {
        return results.optJSONObject("slots")?.optJSONObject(label) ?: JSONObject()
    }

    private fun waitUntil(description: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + STEP_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(250)
        }
        throw AssertionError("timed out waiting for $description")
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
        load(slot, "/probe?run=$runId&slot=${slot.label}&t=${System.nanoTime()}")
        waitUntil("probe report from slot ${slot.label}") {
            slotResult(getResults(), slot.label).optInt("probe_seq", 0) > before
        }
        val after = slotResult(getResults(), slot.label)
        if (!after.isNull("probe_error")) {
            val error = after.optString("probe_error", "")
            if (error.isNotEmpty()) {
                throw AssertionError("probe error in slot ${slot.label}: $error")
            }
        }
    }

    private fun setSlot(slot: Slot) {
        val start = getReports().length()
        load(slot, "/set?run=$runId&slot=${slot.label}&t=${System.nanoTime()}")
        val report = waitForNewReport(start, "set report from slot ${slot.label}") { item ->
            item.optString("type") == "set" && item.optString("slot") == slot.label
        }
        val errors = report.optJSONObject("payload")?.optJSONArray("errors")
        if (errors != null && errors.length() > 0) {
            throw AssertionError("set page errors in slot ${slot.label}: $errors")
        }
    }

    private fun findCheck(verdict: JSONObject, name: String): JSONObject? {
        val checks = verdict.optJSONArray("checks") ?: return null
        for (i in 0 until checks.length()) {
            val item = checks.getJSONObject(i)
            if (item.optString("name") == name) return item
        }
        return null
    }

    private fun assertIsolation(verdict: JSONObject, phaseName: String) {
        val failures = ArrayList<String>()

        if (verdict.optString("overall") != "PASS") {
            failures.add(
                "overall=${verdict.optString("overall")} reasons=${verdict.optString("reasons")}"
            )
        }
        if (verdict.optString("positive_control") != "PASS") {
            failures.add("positive_control=${verdict.optString("positive_control")}")
        }

        for (store in STORES) {
            for (slot in SLOT_LABELS) {
                val name = "store:$slot:$store"
                val check = findCheck(verdict, name)
                if (check == null) {
                    failures.add("missing check $name")
                } else if (!check.optBoolean("graded", false) || !check.optBoolean("ok", false)) {
                    failures.add(
                        "$name expected=${check.optString("expected")} " +
                            "observed=${check.optString("observed")} " +
                            "detail=${check.optString("detail")}"
                    )
                }
            }
        }

        for (slot in SLOT_LABELS) {
            val name = "httpCache:$slot"
            val check = findCheck(verdict, name)
            if (check == null) {
                failures.add("missing check $name")
            } else if (!check.optBoolean("graded", false) || !check.optBoolean("ok", false)) {
                failures.add(
                    "$name expected=${check.optString("expected")} " +
                        "observed=${check.optString("observed")} " +
                        "detail=${check.optString("detail")}"
                )
            }
        }

        val retains = findCheck(verdict, "a_retains_after_b_set")
        if (retains == null || !retains.optBoolean("ok", false)) {
            failures.add(
                "a_retains_after_b_set observed=${retains?.optString("observed")} " +
                    "detail=${retains?.optString("detail")}"
            )
        }

        assertTrue(
            "$phaseName isolation assertions failed: " + failures.joinToString(" || "),
            failures.isEmpty()
        )
    }
}
