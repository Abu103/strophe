package org.strophe.spike4;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import com.longbridge.nsh.ProfileBinding;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Spike 4 packaged-APK probe activity.
 *
 * Runs inside an NSH Rust app packaged with the fork's patched Android
 * runtime classes.dex (ProfileBinding, WebBox, Mounter, WebDownloads,
 * ProfilePermissions) plus androidx.webkit classes. It checks fail-closed
 * binding (Default, empty, null, forced read-back mismatch), valid binding
 * read-back, and profile storage isolation through the local probe server.
 * Every failure is logged as a FAIL verdict; CI fails closed on any missing
 * or failed line.
 */
public class ProbeActivity extends Activity {
    private static final String TAG = "Spike4Probe";
    private static final String HARNESS = "spike4-packaged-probe";
    private static final String DEFAULT_ORIGIN = "http://localhost:8750";
    private static final long STEP_TIMEOUT_MS = 45000L;

    private static final class Slot {
        final String label;
        final String profileName;
        final WebView webView;
        final String readBack;
        final CookieManager cookieManager;

        Slot(String label, String profileName, WebView webView, String readBack, CookieManager cookieManager) {
            this.label = label;
            this.profileName = profileName;
            this.webView = webView;
            this.readBack = readBack;
            this.cookieManager = cookieManager;
        }
    }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Map<String, Slot> slots = new LinkedHashMap<>();
    private final String[] slotLabels = {"A", "B", "Default"};

    private LinearLayout slotColumn;
    private TextView statusText;
    private String runId;
    private boolean started;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        runId = "s4p" + System.currentTimeMillis();
        buildUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (started) return;
        started = true;
        thread("spike4-probe").start();
    }

    private Thread thread(String name) {
        return new Thread(() -> {
            try {
                runAll();
            } catch (Throwable thrown) {
                logVerdictFailure(ProfileBinding.messageOf(thrown));
            }
        }, name);
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        TextView banner = new TextView(this);
        banner.setText("Strophe Spike 4 packaged probe " + runId);
        banner.setTextSize(12f);
        banner.setTextColor(Color.WHITE);
        banner.setBackgroundColor(Color.rgb(17, 24, 39));
        banner.setPadding(16, 8, 16, 8);
        banner.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(banner);
        statusText = new TextView(this);
        statusText.setText("starting");
        statusText.setTextSize(11f);
        statusText.setTextColor(Color.rgb(55, 65, 81));
        statusText.setBackgroundColor(Color.rgb(243, 244, 246));
        statusText.setPadding(16, 4, 16, 4);
        root.addView(statusText);
        slotColumn = new LinearLayout(this);
        slotColumn.setOrientation(LinearLayout.VERTICAL);
        root.addView(slotColumn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
    }

    private void setStatus(String text) {
        mainHandler.post(() -> {
            if (statusText != null) statusText.setText(text);
        });
        Log.i(TAG, "status " + text);
    }

    private void logLine(String text) {
        Log.i(TAG, text);
    }

    private <T> T onMain(Callable<T> block) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return block.call();
        }
        CountDownLatch latch = new CountDownLatch(1);
        final Object[] result = new Object[1];
        final Throwable[] error = new Throwable[1];
        mainHandler.post(() -> {
            try {
                result[0] = block.call();
            } catch (Throwable thrown) {
                error[0] = thrown;
            } finally {
                latch.countDown();
            }
        });
        if (!latch.await(20, TimeUnit.SECONDS)) {
            throw new IllegalStateException("main thread timeout");
        }
        if (error[0] != null) {
            if (error[0] instanceof Exception) throw (Exception) error[0];
            throw new RuntimeException(error[0]);
        }
        @SuppressWarnings("UNCHECKED_CAST")
        T value = (T) result[0];
        return value;
    }

    private String namedProfile(String label) {
        return "S4P_" + runId + "_" + label;
    }

    private void configureView(WebView view) {
        WebSettings settings = view.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setSupportMultipleWindows(false);
        settings.setMediaPlaybackRequiresUserGesture(false);
        view.setWebViewClient(new WebViewClient());
    }

    private void addSlotView(WebView view) {
        slotColumn.addView(view, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    }

    private Slot bindSlot(String label) throws Exception {
        if (label.equals("Default")) {
            WebView view = onMain(() -> new WebView(this));
            String readBack = onMain(() -> ProfileBinding.readBackProfileName(view));
            if (!ProfileBinding.DEFAULT_PROFILE_NAME.equals(readBack)) {
                onMain(() -> {
                    view.stopLoading();
                    view.destroy();
                    return null;
                });
                throw new IllegalStateException(
                        "slot Default is not the engine Default profile: actual=" + readBack);
            }
            final CookieManager[] manager = new CookieManager[1];
            onMain(() -> {
                configureView(view);
                addSlotView(view);
                manager[0] = ProfileBinding.cookieManager(view);
                return null;
            });
            Slot slot = new Slot(label, null, view, readBack, manager[0]);
            slots.put(label, slot);
            return slot;
        }
        final String profileName = namedProfile(label);
        ProfileBinding.Result result = onMain(
                () -> ProfileBinding.createBoundWebView(this, profileName));
        if (!result.ok || result.webView == null) {
            throw new IllegalStateException(
                    "slot " + label + " profile bind failed closed: " + result.error);
        }
        final WebView view = result.webView;
        String readBack = onMain(() -> ProfileBinding.readBackProfileName(view));
        if (readBack == null || !readBack.equals(profileName)) {
            onMain(() -> {
                view.stopLoading();
                view.destroy();
                return null;
            });
            throw new IllegalStateException(
                    "slot " + label + " profile read-back mismatch expected=" + profileName
                            + " actual=" + readBack);
        }
        final CookieManager[] manager = new CookieManager[1];
        onMain(() -> {
            configureView(view);
            addSlotView(view);
            manager[0] = ProfileBinding.cookieManager(view);
            return null;
        });
        Slot slot = new Slot(label, profileName, view, readBack, manager[0]);
        slots.put(label, slot);
        return slot;
    }

    private String httpGet(String path) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(
                DEFAULT_ORIGIN + path).openConnection();
        try {
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(15000);
            connection.setRequestMethod("GET");
            int code = connection.getResponseCode();
            java.io.InputStream stream = code >= 200 && code < 300
                    ? connection.getInputStream() : connection.getErrorStream();
            String text = "";
            if (stream != null) {
                try (java.io.BufferedReader reader = new java.io.BufferedReader(
                        new java.io.InputStreamReader(stream, java.nio.charset.StandardCharsets.UTF_8))) {
                    StringBuilder builder = new StringBuilder();
                    String line;
                    while ((line = reader.readLine()) != null) builder.append(line);
                    text = builder.toString();
                }
            }
            if (code < 200 || code >= 300) {
                throw new IllegalStateException("probe server HTTP " + code + " for " + path);
            }
            return text;
        } finally {
            connection.disconnect();
        }
    }

    private JSONObject getResults() throws Exception {
        return new JSONObject(httpGet("/results?run=" + runId));
    }

    private JSONArray getReports() throws Exception {
        JSONObject response = new JSONObject(httpGet("/report?run=" + runId));
        JSONArray reports = response.optJSONArray("reports");
        return reports == null ? new JSONArray() : reports;
    }

    private JSONObject slotResult(JSONObject results, String label) {
        JSONObject slotsObject = results.optJSONObject("slots");
        if (slotsObject == null) return new JSONObject();
        JSONObject item = slotsObject.optJSONObject(label);
        return item == null ? new JSONObject() : item;
    }

    private void waitUntil(String description, Condition condition) throws Exception {
        long deadline = System.currentTimeMillis() + STEP_TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            if (condition.ok()) return;
            Thread.sleep(250);
        }
        throw new IllegalStateException("timed out waiting for " + description);
    }

    private interface Condition {
        boolean ok() throws Exception;
    }

    private void loadSlot(Slot slot, String url) throws Exception {
        onMain(() -> {
            slot.webView.loadUrl(url);
            return null;
        });
    }

    private void probeSlot(Slot slot) throws Exception {
        int before = slotResult(getResults(), slot.label).optInt("probe_seq", 0);
        loadSlot(slot, DEFAULT_ORIGIN + "/probe?run=" + runId + "&slot=" + slot.label
                + "&t=" + System.nanoTime());
        waitUntil("probe report from slot " + slot.label, () ->
                slotResult(getResults(), slot.label).optInt("probe_seq", 0) > before);
        JSONObject after = slotResult(getResults(), slot.label);
        String error = after.optString("probe_error", "");
        if (!after.isNull("probe_error") && !error.isEmpty()) {
            throw new IllegalStateException("probe error in slot " + slot.label + ": " + error);
        }
    }

    private void setSlot(Slot slot) throws Exception {
        int start = getReports().length();
        loadSlot(slot, DEFAULT_ORIGIN + "/set?run=" + runId + "&slot=" + slot.label
                + "&t=" + System.nanoTime());
        final JSONObject[] found = new JSONObject[1];
        waitUntil("set report from slot " + slot.label, () -> {
            JSONArray reports = getReports();
            for (int i = start; i < reports.length(); i++) {
                JSONObject report = reports.getJSONObject(i);
                if ("set".equals(report.optString("type"))
                        && slot.label.equals(report.optString("slot"))) {
                    found[0] = report;
                    return true;
                }
            }
            return false;
        });
        JSONObject payload = found[0].optJSONObject("payload");
        JSONArray errors = payload == null ? null : payload.optJSONArray("errors");
        if (errors != null && errors.length() > 0) {
            throw new IllegalStateException(
                    "set page errors in slot " + slot.label + ": " + errors);
        }
    }

    private JSONObject engineInfo(JSONObject checks) throws Exception {
        JSONObject info = new JSONObject();
        List<String> names = onMain(() -> ProfileBinding.profileNames());
        info.put("multi_profile_supported", ProfileBinding.isMultiProfileSupported());
        boolean multiProcess = false;
        try {
            multiProcess = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROCESS)
                    && WebViewCompat.isMultiProcessEnabled();
        } catch (Throwable ignored) {
            multiProcess = false;
        }
        info.put("multi_process_enabled", multiProcess);
        info.put("profile_store_names", new JSONArray(names));
        String version = "unknown";
        try {
            android.content.pm.PackageInfo packageInfo = WebView.getCurrentWebViewPackage();
            if (packageInfo != null && packageInfo.versionName != null) {
                version = packageInfo.versionName;
            }
        } catch (Throwable ignored) {
            // Leave unknown.
        }
        info.put("webview_version", version);

        JSONObject slotInfo = new JSONObject();
        boolean allMatch = true;
        for (String label : slotLabels) {
            Slot slot = slots.get(label);
            if (slot == null) throw new IllegalStateException("slot " + label + " missing");
            String actual = onMain(() -> ProfileBinding.readBackProfileName(slot.webView));
            String expected = label.equals("Default")
                    ? ProfileBinding.DEFAULT_PROFILE_NAME : slot.profileName;
            boolean match = expected != null && expected.equals(actual);
            if (!match) allMatch = false;
            slotInfo.put(label, new JSONObject()
                    .put("expected", expected == null ? JSONObject.NULL : expected)
                    .put("read_back", actual == null ? JSONObject.NULL : actual)
                    .put("match", match));
        }
        info.put("slots", slotInfo);
        boolean listsBoth = names.contains(namedProfile("A"))
                && names.contains(namedProfile("B"))
                && names.contains(ProfileBinding.DEFAULT_PROFILE_NAME);
        info.put("profile_store_lists_both", listsBoth);
        info.put("ok", allMatch && listsBoth
                && info.optBoolean("multi_profile_supported", false)
                && info.optBoolean("multi_process_enabled", false));
        checks.put("slot_readback_ok", allMatch);
        checks.put("profile_store_lists_both", listsBoth);
        return info;
    }

    private void runAll() throws Exception {
        setStatus("waiting for activity");
        Thread.sleep(800);
        setStatus("fail-closed profile checks");
        JSONObject checks = new JSONObject();

        checks.put("default_name_rejected",
                ProfileBinding.validateProfileName("Default") != null);
        ProfileBinding.Result defaultResult = onMain(
                () -> ProfileBinding.createBoundWebView(this, "Default"));
        checks.put("default_name_has_no_view",
                !defaultResult.ok && defaultResult.webView == null);
        ProfileBinding.Result emptyResult = onMain(
                () -> ProfileBinding.createBoundWebView(this, ""));
        checks.put("empty_name_rejected",
                !emptyResult.ok && emptyResult.webView == null);
        ProfileBinding.Result nullResult = onMain(
                () -> ProfileBinding.createBoundWebView(this, (String) null));
        checks.put("null_name_rejected",
                !nullResult.ok && nullResult.webView == null);

        String mismatchName = "S4P_" + runId + "_Forced";
        String mismatchExpected = "S4P_" + runId + "_Mismatch";
        ProfileBinding.Result mismatchResult = onMain(
                () -> ProfileBinding.createBoundWebViewForForcedMismatchTest(
                        this, mismatchName, mismatchExpected));
        checks.put("forced_readback_mismatch_rejected",
                !mismatchResult.ok && mismatchResult.webView == null
                        && mismatchResult.error != null
                        && mismatchResult.error.contains("read-back mismatch"));
        checks.put("forced_readback_mismatch_has_no_view",
                mismatchResult.webView == null);

        String validName = "S4P_" + runId + "_FailClosed";
        ProfileBinding.Result validResult = onMain(
                () -> ProfileBinding.createBoundWebView(this, validName));
        String validReadBack = null;
        if (validResult.ok && validResult.webView != null) {
            final WebView validView = validResult.webView;
            validReadBack = onMain(() -> ProfileBinding.readBackProfileName(validView));
            onMain(() -> {
                validView.stopLoading();
                validView.destroy();
                return null;
            });
        }
        checks.put("valid_binding_readback_ok",
                validResult.ok && validName.equals(validReadBack));
        checks.put("profile_store_lists_valid",
                onMain(() -> ProfileBinding.profileNames().contains(validName)));

        setStatus("binding A, B and harness Default");
        Slot slotA = bindSlot("A");
        Slot slotB = bindSlot("B");
        Slot slotDefault = bindSlot("Default");
        JSONObject engine = engineInfo(checks);
        if (!engine.optBoolean("ok", false)) {
            throw new IllegalStateException("engine profile check failed: " + engine);
        }

        setStatus("probing Default (empty)");
        probeSlot(slotDefault);
        setStatus("setting A");
        setSlot(slotA);
        setStatus("probing B and Default (absent)");
        probeSlot(slotB);
        probeSlot(slotDefault);
        setStatus("probing A (positive control)");
        probeSlot(slotA);
        setStatus("setting B");
        setSlot(slotB);
        setStatus("probing A (retains after B set) and B");
        probeSlot(slotA);
        probeSlot(slotB);

        JSONObject results = getResults();
        String overall = results.optString("overall");
        String positive = results.optString("positive_control");
        JSONArray reasons = results.optJSONArray("reasons");
        boolean noReasons = reasons == null || reasons.length() == 0;

        JSONObject serverSlots = new JSONObject();
        boolean slotsPass = true;
        boolean probeErrorsEmpty = true;
        for (String label : slotLabels) {
            JSONObject slot = slotResult(results, label);
            String status = slot.optString("status");
            serverSlots.put(label, status);
            if (!"PASS".equals(status)) slotsPass = false;
            if (!slot.isNull("probe_error") && !slot.optString("probe_error", "").isEmpty()) {
                probeErrorsEmpty = false;
            }
        }
        boolean allChecks = true;
        for (String key : new String[] {
                "default_name_rejected", "default_name_has_no_view", "empty_name_rejected",
                "null_name_rejected", "forced_readback_mismatch_rejected",
                "forced_readback_mismatch_has_no_view", "valid_binding_readback_ok",
                "profile_store_lists_valid", "slot_readback_ok", "profile_store_lists_both"
        }) {
            if (!checks.optBoolean(key, false)) allChecks = false;
        }
        boolean serverOk = "PASS".equals(overall) && "PASS".equals(positive)
                && noReasons && slotsPass && probeErrorsEmpty;
        boolean ok = allChecks && engine.optBoolean("ok", false) && serverOk;

        JSONObject verdict = new JSONObject()
                .put("run", runId)
                .put("harness", HARNESS)
                .put("overall", ok ? "PASS" : "FAIL")
                .put("checks", checks)
                .put("engine", engine)
                .put("server", new JSONObject()
                        .put("overall", overall)
                        .put("positive_control", positive)
                        .put("slots", serverSlots)
                        .put("reasons", reasons == null ? new JSONArray() : reasons)
                        .put("slots_pass", slotsPass)
                        .put("probe_errors_empty", probeErrorsEmpty));
        if (!ok) verdict.put("fatal", "packaged probe checks failed");
        for (Slot slot : new Slot[] {slotA, slotB, slotDefault}) {
            try {
                slot.cookieManager.flush();
            } catch (Throwable ignored) {
                // Best effort flush before force-stop.
            }
        }
        logLine("SPIKE4_PROBE_VERDICT " + verdict.toString());
        setStatus("done overall=" + verdict.optString("overall"));
    }

    private void logVerdictFailure(String message) {
        try {
            JSONObject verdict = new JSONObject()
                    .put("run", runId == null ? "" : runId)
                    .put("harness", HARNESS)
                    .put("overall", "FAIL")
                    .put("fatal", message);
            logLine("SPIKE4_PROBE_VERDICT " + verdict.toString());
        } catch (Throwable ignored) {
            logLine("SPIKE4_PROBE_VERDICT FAIL " + message);
        }
    }
}
