package org.strophe.app

import android.app.Activity
import android.content.Intent
import android.view.ViewGroup
import android.widget.FrameLayout
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.ProfileStore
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
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.Collections
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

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
    private lateinit var permissionHandler: RecordingPermissionHandler

    private class Slot(
        val label: String,
        val webView: WebView,
        val cookieManager: CookieManager,
        val bound: BoundWebView?
    )

    private data class PermissionPrompt(
        val profileName: String,
        val origin: String,
        val kinds: List<String>
    )

    private class RecordingPermissionHandler : ProfilePermissionHandler {
        val prompts: MutableList<PermissionPrompt> =
            Collections.synchronizedList(ArrayList())
        var allowProfile: (String) -> Boolean = { false }

        override fun ask(
            profileName: String,
            origin: String,
            kinds: List<String>,
            onResult: (Boolean) -> Unit
        ) {
            prompts.add(PermissionPrompt(profileName, origin, kinds.toList()))
            onResult(allowProfile(profileName))
        }
    }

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
        permissionHandler = RecordingPermissionHandler().apply {
            allowProfile = { profile -> profile.endsWith("_A") }
        }
        factory = ProfileWebViewFactory(activity, permissionHandler = permissionHandler)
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

        val mismatchFactory = ProfileWebViewFactory(
            activity,
            readBackName = { "forced-mismatch" }
        )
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
        val slotB = createBoundSlot("B", profileB)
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

            testPopupProfile(slotA, profileA)
            testPermissionAskedAgainInB(slotA, slotB, profileA, profileB)
            testDownloadCookieSeparation(slotA, slotB, slotDefault)
            testCrossOriginRedirectDropsCookies(slotA)
            testQueueDeleteForRestart()

            flushAndLeave(slots)
        } finally {
            destroySlots(slots)
        }
    }

    private fun runRestore() {
        assertQueuedDeleteProcessed()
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

    private fun testPopupProfile(slotA: Slot, profileA: String) {
        val host = FrameLayout(activity)
        onMain {
            activity.addContentView(
                host,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }
        val popupProfiles = Collections.synchronizedList(ArrayList<String>())
        slotA.bound!!.onPopupCreated = { child ->
            popupProfiles.add(child.profileName)
            val childView = child.webView
            if (childView != null) {
                (childView.parent as? ViewGroup)?.removeView(childView)
                host.addView(
                    childView,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
            }
        }
        val start = getReports().length()
        load(slotA, "/popup?run=$runId&slot=A&auto=1&t=${System.nanoTime()}")
        waitForNewReport(start, "popup report from slot A") { report ->
            report.optString("type") == "popup" &&
                report.optString("slot") == "A" &&
                report.optJSONObject("payload")?.optString("via") == "window.open"
        }
        assertTrue(
            "popup child should use opener profile $profileA, got $popupProfiles",
            popupProfiles.isNotEmpty() && popupProfiles.all { it == profileA }
        )
        val verdict = getResults()
        val check = findCheck(verdict, "popup:A:window.open")
        assertTrue(
            "popup:A:window.open should pass: $check",
            check?.optBoolean("ok", false) == true
        )
    }

    private fun testPermissionAskedAgainInB(
        slotA: Slot,
        slotB: Slot,
        profileA: String,
        profileB: String
    ) {
        permissionHandler.prompts.clear()
        permissionHandler.allowProfile = { profile -> profile.endsWith("_A") }

        val beforeA = getReports().length()
        load(slotA, "/perm?run=$runId&slot=A&auto=1&t=${System.nanoTime()}")
        val reportA = waitForNewReport(beforeA, "permission report from A") { report ->
            report.optString("type") == "perm" && report.optString("slot") == "A"
        }
        val outcomeA = reportA.optJSONObject("payload")?.optString("outcome")
        assertEquals("A permission outcome", "granted", outcomeA)
        val promptsA = permissionHandler.prompts.count { it.profileName == profileA }
        assertTrue("A should be prompted once, got $promptsA", promptsA >= 1)

        val beforeB = getReports().length()
        load(slotB, "/perm?run=$runId&slot=B&auto=1&t=${System.nanoTime()}")
        val reportB = waitForNewReport(beforeB, "permission report from B") { report ->
            report.optString("type") == "perm" && report.optString("slot") == "B"
        }
        val outcomeB = reportB.optJSONObject("payload")?.optString("outcome")
        assertEquals("B permission outcome", "denied", outcomeB)
        val promptsB = permissionHandler.prompts.count { it.profileName == profileB }
        assertTrue("B should be asked again, got $promptsB", promptsB >= 1)
    }

    private fun testDownloadCookieSeparation(slotA: Slot, slotB: Slot, slotDefault: Slot) {
        val responseA = slotA.bound!!.fetchWithProfileCookies(
            "$origin/download?run=$runId&slot=A&t=${System.nanoTime()}"
        )
        val responseB = slotB.bound!!.fetchWithProfileCookies(
            "$origin/download?run=$runId&slot=B&t=${System.nanoTime()}"
        )
        val defaultCookie = CookieManager.getInstance().getCookie("$origin/")
        val codeDefault = fetchStatusWithCookie(
            "$origin/download?run=$runId&slot=Default&t=${System.nanoTime()}",
            defaultCookie
        )
        assertEquals("A download status", 200, responseA.statusCode)
        assertEquals("B download status", 200, responseB.statusCode)
        assertEquals("Default download status", 401, codeDefault)

        val verdict = getResults()
        val downloads = verdict.optJSONArray("downloads") ?: JSONArray()
        val bySlot = HashMap<String, JSONObject>()
        for (i in 0 until downloads.length()) {
            val item = downloads.getJSONObject(i)
            val label = item.optString("slot")
            if (label in SLOT_LABELS) bySlot[label] = item
        }
        assertTrue(
            "A download must be authorized: ${bySlot["A"]}",
            bySlot["A"]?.optBoolean("authorized", false) == true
        )
        assertTrue(
            "B download must be authorized: ${bySlot["B"]}",
            bySlot["B"]?.optBoolean("authorized", false) == true
        )
        assertTrue(
            "Default download must be unauthorized: ${bySlot["Default"]}",
            bySlot["Default"]?.optBoolean("authorized", true) == false
        )
        val defaultNames = bySlot["Default"]?.optJSONArray("cookie_names_seen")?.length() ?: -1
        assertEquals("Default download must send no cookies", 0, defaultNames)
    }

    private fun fetchStatusWithCookie(urlString: String, cookie: String?): Int {
        val connection = URL(urlString).openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 10000
            connection.readTimeout = 15000
            connection.requestMethod = "GET"
            if (!cookie.isNullOrEmpty()) {
                connection.setRequestProperty("Cookie", cookie)
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            stream?.use { it.readBytes() }
            return code
        } finally {
            connection.disconnect()
        }
    }

    private fun testCrossOriginRedirectDropsCookies(slotA: Slot) {
        val server1 = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val server2 = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val port1 = server1.localPort
        val port2 = server2.localPort
        val cookie1 = AtomicReference("")
        val cookie2 = AtomicReference("")

        val thread1 = Thread {
            try {
                server1.soTimeout = 10000
                server1.accept().use { socket ->
                    cookie1.set(readCookieHeader(socket))
                    val body = ("HTTP/1.1 302 Found\r\n" +
                        "Location: http://127.0.0.1:$port2/final\r\n" +
                        "Content-Length: 0\r\n" +
                        "Connection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1)
                    socket.getOutputStream().write(body)
                    socket.getOutputStream().flush()
                }
            } catch (t: Throwable) {
                cookie1.set("ERROR:${t.javaClass.simpleName}")
            }
        }
        val thread2 = Thread {
            try {
                server2.soTimeout = 10000
                server2.accept().use { socket ->
                    cookie2.set(readCookieHeader(socket))
                    val bodyText = "final-ok"
                    val body = ("HTTP/1.1 200 OK\r\n" +
                        "Content-Type: text/plain\r\n" +
                        "Content-Length: ${bodyText.length}\r\n" +
                        "Connection: close\r\n\r\n" +
                        bodyText).toByteArray(Charsets.ISO_8859_1)
                    socket.getOutputStream().write(body)
                    socket.getOutputStream().flush()
                }
            } catch (t: Throwable) {
                cookie2.set("ERROR:${t.javaClass.simpleName}")
            }
        }
        thread1.start()
        thread2.start()
        try {
            onMain {
                slotA.bound!!.cookieManager.setCookie(
                    "http://127.0.0.1:$port1/",
                    "redirect_probe=secret; Path=/"
                )
            }
            val stored = onMain {
                slotA.bound!!.cookieManager.getCookie("http://127.0.0.1:$port1/") ?: ""
            }
            assertTrue(
                "profile cookie should be stored for redirect server, got: $stored",
                stored.contains("redirect_probe=secret")
            )
            val result = slotA.bound!!.fetchWithProfileCookies("http://127.0.0.1:$port1/start")
            thread1.join(5000)
            thread2.join(5000)
            assertTrue("server1 thread finished", !thread1.isAlive)
            assertTrue("server2 thread finished", !thread2.isAlive)
            assertEquals("final status", 200, result.statusCode)
            assertTrue(
                "first hop should send the profile cookie, got: ${cookie1.get()}",
                cookie1.get().contains("redirect_probe=secret")
            )
            assertTrue(
                "cross-origin redirect must not send cookies, got: ${cookie2.get()}",
                cookie2.get().isEmpty()
            )
        } finally {
            try {
                server1.close()
            } catch (_: Throwable) {
            }
            try {
                server2.close()
            } catch (_: Throwable) {
            }
        }
    }

    private fun readCookieHeader(socket: Socket): String {
        val reader = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        var cookie = ""
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) break
            if (line.lowercase(Locale.US).startsWith("cookie:")) {
                cookie = line.substringAfter(":").trim()
            }
        }
        return cookie
    }

    private fun testQueueDeleteForRestart() {
        val tempName = "compose_${runId}_Delete"
        val result = onMain { factory.create(tempName) }
        val bound = when (result) {
            is ProfileWebViewFactory.Result.Success -> result.bound
            is ProfileWebViewFactory.Result.Failure -> {
                throw AssertionError("delete test profile failed to bind: ${result.error}")
            }
        }
        onMain { bound.webView?.loadUrl("$origin/") }
        Thread.sleep(500)
        val error = ProfileDeletion.queue(activity, tempName)
        assertNull("queued delete should persist: $error", error)
        assertTrue(
            "temp profile should be pending delete",
            ProfileDeletion.pending(activity).contains(tempName)
        )
        bound.destroy()
    }

    private fun assertQueuedDeleteProcessed() {
        val tempName = "compose_${runId}_Delete"
        val pending = ProfileDeletion.pending(activity)
        assertTrue(
            "queued delete should be drained at startup, still pending: $pending",
            !pending.contains(tempName)
        )
        val names = onMain { ProfileStore.getInstance().getAllProfileNames().toList() }
        assertTrue(
            "deleted profile should be gone at startup: $names",
            !names.contains(tempName)
        )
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
                    val bound = slot.bound
                    if (bound != null) {
                        bound.destroy()
                    } else {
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
