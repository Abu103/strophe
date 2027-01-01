package org.strophe.app

import android.content.Context
import android.graphics.Bitmap
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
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

/**
 * The only class in src/main allowed to construct a WebView.
 *
 * Every view is bound to a named engine profile at construction, read back
 * before any other use, and fails closed: invalid names, unsupported
 * providers, binding exceptions and read-back mismatches return no view.
 */
class ProfileWebViewFactory(
    private val context: Context,
    private val readBackName: (WebView) -> String? = { WebViewCompat.getProfile(it)?.name }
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

    var onRendererRebuilt: ((BoundWebView) -> Unit)? = null
    var onRendererRebuildFailed: ((String) -> Unit)? = null

    val profileName: String get() = current.profileName
    val webView: WebView? get() = current.view
    val cookieManager: CookieManager get() = current.profile.cookieManager
    val webStorage: WebStorage get() = current.profile.webStorage
    val serviceWorkerController: ServiceWorkerController get() = current.profile.serviceWorkerController
    val geolocationPermissions: GeolocationPermissions get() = current.profile.geolocationPermissions

    init {
        installClient(current.view)
    }

    fun setWebViewClient(client: WebViewClient) {
        clientDelegate = client
        installClient(current.view)
    }

    fun setWebChromeClient(client: WebChromeClient) {
        current.view.webChromeClient = client
    }

    internal fun onRendererGone(view: WebView) {
        if (view !== current.view) return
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
                installClient(current.view)
                onRendererRebuilt?.invoke(this)
            }
            is ProfileWebViewFactory.BindResult.Error -> onRendererRebuildFailed?.invoke(rebuilt.message)
        }
    }

    private fun installClient(view: WebView) {
        view.webViewClient = RendererAwareClient(clientDelegate)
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
}
