package org.strophe.app

import android.content.Context
import android.graphics.Bitmap
import android.os.Looper
import android.os.Message
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ServiceWorkerController
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.Profile
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.net.HttpURLConnection
import java.net.URL

data class ProfileFetchResult(
    val statusCode: Int,
    val finalUrl: String,
    val body: String,
    val cookieHeaderSent: Boolean
)

/**
 * The only class in src/main allowed to construct a WebView.
 *
 * Every view is bound to a named engine profile at construction, read back
 * before any other use, and fails closed: invalid names, unsupported
 * providers, binding exceptions and read-back mismatches return no view.
 */
class ProfileWebViewFactory(
    private val context: Context,
    private val readBackName: (WebView) -> String? = { WebViewCompat.getProfile(it)?.name },
    internal val permissionHandler: ProfilePermissionHandler =
        AlertDialogProfilePermissionHandler(context),
    internal val permissionStore: ProfilePermissionStore = ProfilePermissionStore(context)
) {
    sealed class Result {
        data class Success(val bound: BoundWebView) : Result()
        data class Failure(val error: String) : Result()
    }

    internal data class RawBinding(
        val view: WebView,
        val profile: Profile,
        val profileName: String
    )

    internal sealed class BindResult {
        data class Ok(val raw: RawBinding) : BindResult()
        data class Error(val message: String) : BindResult()
    }

    fun validateProfileName(profileName: String?): String? {
        if (profileName == null) return "profile name is required"
        if (profileName.isEmpty()) return "profile name is empty"
        if (profileName != profileName.trim()) return "profile name has surrounding whitespace"
        if (profileName == DEFAULT_PROFILE_NAME) return "the engine Default profile is not allowed"
        return null
    }

    fun create(profileName: String?): Result {
        return when (val result = bind(profileName)) {
            is BindResult.Ok -> Result.Success(BoundWebView(this, result.raw))
            is BindResult.Error -> Result.Failure(result.message)
        }
    }

    internal fun bind(profileName: String?): BindResult {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            return BindResult.Error("profile binding must run on the main thread")
        }
        if (!isMultiProfileSupported()) {
            return BindResult.Error("MULTI_PROFILE is not supported by this WebView provider")
        }
        val invalid = validateProfileName(profileName)
        if (invalid != null) {
            return BindResult.Error(invalid)
        }
        val name = profileName!!

        var created: WebView? = null
        try {
            val view = WebView(context)
            created = view
            val profile = ProfileStore.getInstance().getOrCreateProfile(name)
            if (profile == null) {
                destroyQuietly(view)
                return BindResult.Error("ProfileStore returned null for $name")
            }
            if (profile.name != name) {
                destroyQuietly(view)
                return BindResult.Error("ProfileStore name mismatch: expected $name got ${profile.name}")
            }

            WebViewCompat.setProfile(view, name)
            val actualName = readBackName(view)
            if (actualName != name) {
                destroyQuietly(view)
                return BindResult.Error(
                    "profile read-back mismatch: expected $name got ${actualName ?: "null"}"
                )
            }

            configure(view, profile)
            return BindResult.Ok(RawBinding(view, profile, name))
        } catch (t: Throwable) {
            destroyQuietly(created)
            return BindResult.Error(
                "profile binding threw: ${t.javaClass.simpleName}: ${t.message ?: ""}"
            )
        }
    }

    private fun configure(view: WebView, profile: Profile) {
        view.settings.javaScriptEnabled = true
        view.settings.domStorageEnabled = true
        view.settings.cacheMode = WebSettings.LOAD_DEFAULT
        view.settings.setSupportMultipleWindows(true)
        view.settings.javaScriptCanOpenWindowsAutomatically = true
        view.settings.mediaPlaybackRequiresUserGesture = false
        @Suppress("DEPRECATION")
        view.settings.setGeolocationEnabled(false)
        profile.cookieManager.setAcceptCookie(true)
    }

    private fun destroyQuietly(view: WebView?) {
        if (view == null) return
        try {
            view.stopLoading()
        } catch (_: Throwable) {
        }
        try {
            view.destroy()
        } catch (_: Throwable) {
        }
    }

    companion object {
        const val DEFAULT_PROFILE_NAME = "Default"

        fun isMultiProfileSupported(): Boolean {
            return try {
                WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
            } catch (_: Throwable) {
                false
            }
        }
    }
}

/**
 * Handle for one bound profile. The view and its profile-bound stores are
 * replaced through the factory when the renderer dies, keeping the profile.
 */
class BoundWebView internal constructor(
    private val factory: ProfileWebViewFactory,
    initial: ProfileWebViewFactory.RawBinding
) {
    private var current: ProfileWebViewFactory.RawBinding = initial
    private var clientDelegate: WebViewClient? = null
    private var chromeDelegate: WebChromeClient? = null
    private val popups = ArrayList<BoundWebView>()
    private var destroyed = false

    var onRendererRebuilt: ((BoundWebView) -> Unit)? = null
    var onRendererRebuildFailed: ((String) -> Unit)? = null
    var onPopupCreated: ((BoundWebView) -> Unit)? = null

    val profileName: String get() = current.profileName
    val webView: WebView? get() = if (destroyed) null else current.view
    val cookieManager: CookieManager get() = current.profile.cookieManager
    val webStorage: WebStorage get() = current.profile.webStorage
    val serviceWorkerController: ServiceWorkerController get() = current.profile.serviceWorkerController
    val geolocationPermissions: GeolocationPermissions get() = current.profile.geolocationPermissions

    init {
        installView(current.view)
    }

    fun setWebViewClient(client: WebViewClient) {
        clientDelegate = client
        if (!destroyed) installView(current.view)
    }

    fun setWebChromeClient(client: WebChromeClient) {
        chromeDelegate = client
        if (!destroyed) installView(current.view)
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true
        for (popup in popups.toList()) {
            popup.destroy()
        }
        popups.clear()
        try {
            current.view.stopLoading()
        } catch (_: Throwable) {
        }
        try {
            current.view.destroy()
        } catch (_: Throwable) {
        }
    }

    /**
     * Fetches a URL in-app with this profile's cookies. Redirects are followed
     * manually. A redirect to another origin drops the Cookie header.
     */
    fun fetchWithProfileCookies(urlString: String): ProfileFetchResult {
        var currentUrl = URL(urlString)
        val initialOrigin = originOf(currentUrl)
        var redirects = 0
        while (true) {
            var sentCookie = false
            var nextUrl: URL? = null
            var result: ProfileFetchResult? = null
            val connection = currentUrl.openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 10000
                connection.readTimeout = 15000
                connection.requestMethod = "GET"
                if (originOf(currentUrl) == initialOrigin) {
                    val header = try {
                        cookieManager.getCookie(currentUrl.toString())
                    } catch (_: Throwable) {
                        null
                    }
                    if (!header.isNullOrEmpty()) {
                        connection.setRequestProperty("Cookie", header)
                        sentCookie = true
                    }
                }
                val code = connection.responseCode
                val location = if (code in 300..399) connection.getHeaderField("Location") else null
                if (code in 300..399 && !location.isNullOrEmpty()) {
                    if (redirects >= 5) {
                        result = ProfileFetchResult(code, currentUrl.toString(), "", sentCookie)
                    } else {
                        nextUrl = URL(currentUrl, location)
                    }
                } else {
                    val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                    val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                    result = ProfileFetchResult(code, currentUrl.toString(), body, sentCookie)
                }
            } finally {
                connection.disconnect()
            }
            result?.let { return it }
            currentUrl = nextUrl ?: return ProfileFetchResult(0, currentUrl.toString(), "", sentCookie)
            redirects++
        }
    }

    internal fun onRendererGone(view: WebView) {
        if (view !== current.view || destroyed) return
        try {
            view.stopLoading()
        } catch (_: Throwable) {
        }
        try {
            view.destroy()
        } catch (_: Throwable) {
        }
        when (val rebuilt = factory.bind(current.profileName)) {
            is ProfileWebViewFactory.BindResult.Ok -> {
                current = rebuilt.raw
                installView(current.view)
                onRendererRebuilt?.invoke(this)
            }
            is ProfileWebViewFactory.BindResult.Error -> onRendererRebuildFailed?.invoke(rebuilt.message)
        }
    }

    private fun installView(view: WebView) {
        view.webViewClient = RendererAwareClient(clientDelegate)
        view.webChromeClient = ProfileChromeClient(chromeDelegate)
        view.setDownloadListener { url, _, _, _, _ ->
            Thread {
                try {
                    fetchWithProfileCookies(url)
                } catch (_: Throwable) {
                }
            }.start()
        }
    }

    private fun originOf(url: URL): String {
        val port = if (url.port == -1) url.defaultPort else url.port
        return "${url.protocol}://${url.host}:$port"
    }

    private inner class RendererAwareClient(
        private val delegate: WebViewClient?
    ) : WebViewClient() {
        override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
            if (view != null) onRendererGone(view)
            return true
        }

        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
            delegate?.onPageStarted(view, url, favicon)
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            delegate?.onPageFinished(view, url)
        }

        override fun onReceivedError(
            view: WebView?,
            request: WebResourceRequest?,
            error: WebResourceError?
        ) {
            delegate?.onReceivedError(view, request, error)
        }

        override fun shouldOverrideUrlLoading(
            view: WebView?,
            request: WebResourceRequest?
        ): Boolean {
            return delegate?.shouldOverrideUrlLoading(view, request) ?: false
        }
    }

    private inner class ProfileChromeClient(
        private val delegate: WebChromeClient?
    ) : WebChromeClient() {
        override fun onCreateWindow(
            view: WebView?,
            isDialog: Boolean,
            isUserGesture: Boolean,
            resultMsg: Message?
        ): Boolean {
            if (resultMsg == null) return false
            val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
            return when (val result = factory.bind(current.profileName)) {
                is ProfileWebViewFactory.BindResult.Ok -> {
                    val child = BoundWebView(factory, result.raw)
                    popups.add(child)
                    onPopupCreated?.invoke(child)
                    transport.webView = result.raw.view
                    resultMsg.sendToTarget()
                    true
                }
                is ProfileWebViewFactory.BindResult.Error -> false
            }
        }

        override fun onPermissionRequest(request: PermissionRequest?) {
            if (request == null) {
                return
            }
            val kinds = ArrayList<String>()
            val resources = ArrayList<String>()
            for (resource in request.resources) {
                when (resource) {
                    PermissionRequest.RESOURCE_VIDEO_CAPTURE -> {
                        kinds.add("camera")
                        resources.add(resource)
                    }
                    PermissionRequest.RESOURCE_AUDIO_CAPTURE -> {
                        kinds.add("microphone")
                        resources.add(resource)
                    }
                }
            }
            if (resources.isEmpty() || kinds.isEmpty()) {
                request.deny()
                return
            }
            val origin = request.origin?.toString() ?: ""
            if (origin.isEmpty()) {
                request.deny()
                return
            }
            val store = factory.permissionStore
            val undecided = kinds.filter { !store.decided(current.profileName, origin, it) }
            if (undecided.isEmpty()) {
                if (kinds.all { store.allowed(current.profileName, origin, it) }) {
                    request.grant(resources.toTypedArray())
                } else {
                    request.deny()
                }
                return
            }
            try {
                factory.permissionHandler.ask(current.profileName, origin, undecided) { allowed ->
                    if (allowed) {
                        store.remember(current.profileName, origin, undecided, true)
                        request.grant(resources.toTypedArray())
                    } else {
                        store.remember(current.profileName, origin, undecided, false)
                        request.deny()
                    }
                }
            } catch (_: Throwable) {
                request.deny()
            }
        }

        override fun onGeolocationPermissionsShowPrompt(
            origin: String?,
            callback: GeolocationPermissions.Callback?
        ) {
            callback?.invoke(origin, false, false)
        }
    }
}
