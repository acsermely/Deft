package app.barebone.webview

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.util.Log
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import app.barebone.catalog.BridgeCatalog

object BareboneWebViewConfig {
    const val MIN_WEBVIEW_MAJOR = BridgeCatalog.MIN_WEBVIEW_MAJOR

    fun webViewMajor(context: Context): Int {
        val pkg = WebViewCompat.getCurrentWebViewPackage(context) ?: return -1
        return pkg.versionName?.substringBefore('.')?.toIntOrNull() ?: -1
    }

    fun isTooOld(context: Context): Boolean {
        if (!BareboneJsBridgeCompat.supported()) return true
        val major = webViewMajor(context)
        return major in 1 until MIN_WEBVIEW_MAJOR
    }

    @SuppressLint("SetJavaScriptEnabled")
    /**
     * [remote] is an installed website on its own origin: it uses the HTTP cache and its service workers like in a
     * browser (offline PWAs need both). Local-origin apps are served fresh from disk; their service workers work only
     * where a host has called [serveLocalServiceWorkers] for the app's profile (the app window, the agent preview, a
     * background run, the keyboard and the live wallpaper all do, with the same files).
     * A WebView with no profile (or without multi-profile support) gets none.
     */
    fun apply(view: WebView, geolocation: Boolean, profileName: String? = null, remote: Boolean = false) {
        view.settings.javaScriptEnabled = true
        view.settings.domStorageEnabled = true
        view.settings.cacheMode = if (remote) WebSettings.LOAD_DEFAULT else WebSettings.LOAD_NO_CACHE
        view.settings.allowFileAccess = false
        view.settings.allowContentAccess = false
        view.settings.setSupportMultipleWindows(false)
        view.settings.javaScriptCanOpenWindowsAutomatically = false
        view.settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        view.settings.setGeolocationEnabled(geolocation)
        view.settings.mediaPlaybackRequiresUserGesture = true
        view.settings.textZoom = (view.resources.configuration.fontScale * 100).toInt().coerceAtLeast(1)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.SAFE_BROWSING_ENABLE)) {
            // Websites get Google's warning page for known phishing and malware, as in a browser.
            androidx.webkit.WebSettingsCompat.setSafeBrowsingEnabled(view.settings, remote)
        }
        view.setDownloadListener { _, _, _, _, _ -> }
        blockServiceWorkers(android.webkit.ServiceWorkerController.getInstance())
        applyProfile(view, profileName, allowServiceWorkers = remote)
    }

    // DEVICE-UNCHECKED (Web Payment Request): built, but the developer has not checked it on
    // a real device yet. Check: a sample pays through a test payment app on the device.
    // Remove this note once checked.
    /** Payment Request reaches installed payment apps only with the payments.request grant. */
    fun applyPaymentRequest(view: WebView, granted: Boolean) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PAYMENT_REQUEST)) return
        androidx.webkit.WebSettingsCompat.setPaymentRequestEnabled(view.settings, granted)
    }

    fun profileName(originId: String?, origin: String): String {
        val raw = originId?.takeIf { it.isNotBlank() }
            ?: origin.removePrefix("https://").substringBefore('.')
        return raw.replace(Regex("[^A-Za-z0-9_-]"), "_").take(64).ifBlank { "app" }
    }

    /**
     * Drops a deleted app's cookies, storage and cache. WebView refuses to delete a profile that this process has
     * loaded ("Cannot delete in-use profile"), and all app pages run in one process, so any app opened since the
     * launcher started hits that. Then its data is cleared in place and the delete is retried at the next start.
     * Clearing matters because a reinstalled package gets the same origin id, so the same profile.
     */
    fun deleteProfile(profileName: String) {
        if (profileName == androidx.webkit.Profile.DEFAULT_PROFILE_NAME) return
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            runCatching { ProfileStore.getInstance().deleteProfile(profileName) }
                .onFailure {
                    Log.w(TAG, "profile $profileName in use; clearing its data and deleting it at next start", it)
                    clearProfileData(profileName)
                    setPendingDelete(profileName, true)
                }
        }
    }

    /**
     * Clears only the HTTP/disk cache (and its in-memory copy) of one app's profile. WebView.clearCache(true) clears
     * the network cache of the profile the WebView is bound to; it does not touch cookies, localStorage, IndexedDB,
     * Cache Storage or service workers (those are WebStorage / CookieManager data, left alone). The cache belongs to
     * the profile, not to a page, so a short-lived WebView bound to the profile clears it even while the app is open
     * in its own task: the open page keeps what it already loaded, and its next request goes to the network.
     * Call on the main thread. Returns false when profiles are unsupported (the cache is then shared, so nothing is
     * cleared).
     * DEVICE-UNCHECKED (cache): on a phone, open an installed website, note its cache use (DevTools Network, "from
     * disk cache"), clear the cache in Settings, reload and check the files are fetched again while the login stays.
     */
    fun clearAppCache(context: Context, profileName: String): Boolean {
        if (profileName == androidx.webkit.Profile.DEFAULT_PROFILE_NAME) return false
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return false
        val view = WebView(context.applicationContext)
        return try {
            ProfileStore.getInstance().getOrCreateProfile(profileName)
            WebViewCompat.setProfile(view, profileName)
            view.clearCache(true)
            true
        } catch (e: Exception) {
            Log.w(TAG, "cache of $profileName not cleared", e)
            false
        } finally {
            view.destroy()
        }
    }

    // Checked on an SM-A165F: a site uninstalled while open and installed again before a restart starts with no
    // localStorage or cookies, and the next start logs "deleted profile" for the old one.
    private fun clearProfileData(profileName: String) {
        runCatching {
            val profile = ProfileStore.getInstance().getProfile(profileName) ?: return
            profile.webStorage.deleteAllData()
            profile.cookieManager.removeAllCookies(null)
            profile.cookieManager.flush()
            profile.geolocationPermissions.clearAll()
        }.onFailure { Log.w(TAG, "profile $profileName data not cleared", it) }
    }

    /** Profiles left by deleted apps. Call once at process start, before any WebView loads a profile. */
    fun deletePendingProfiles(context: Context) {
        val file = pendingFile(context)
        if (!file.isFile) return
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return
        val left = file.readLines().map { it.trim() }.filter { it.isNotEmpty() }.filterNot { name ->
            runCatching { ProfileStore.getInstance().deleteProfile(name) }
                .onSuccess { Log.i(TAG, "deleted profile $name") }
                .isSuccess
        }
        if (left.isEmpty()) file.delete() else file.writeText(left.joinToString("\n"))
    }

    private val pendingLock = Any()

    private fun pendingFile(context: Context) = java.io.File(context.filesDir, "barebone/profiles-to-delete")

    private fun setPendingDelete(profileName: String, pending: Boolean) {
        val context = runCatching { app.barebone.BareboneApp.instance }.getOrNull() ?: return
        synchronized(pendingLock) {
            val file = pendingFile(context)
            if (!pending && !file.isFile) return
            val names = if (file.isFile) file.readLines().map { it.trim() }.filter { it.isNotEmpty() }.toMutableSet() else mutableSetOf()
            val changed = if (pending) names.add(profileName) else names.remove(profileName)
            if (!changed) return
            file.parentFile?.mkdirs()
            if (names.isEmpty()) file.delete() else file.writeText(names.joinToString("\n"))
        }
    }

    // Without multi-profile support the default profile blocks service workers. Checked on an SM-A165F (WebView with
    // multi-profile): squoosh.app installed as a website registers its worker, the worker controls the page, and a
    // reload with DevTools network emulation offline still renders.
    // DEVICE-UNCHECKED (website-sw): with the phone really offline (airplane mode), reopen an installed PWA after a
    // force stop and check it still loads.
    private fun applyProfile(view: WebView, profileName: String?, allowServiceWorkers: Boolean = false) {
        val name = profileName?.takeIf { it.isNotBlank() } ?: return
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return
        // A reinstalled app uses its profile again: it must not be deleted at the next start.
        setPendingDelete(name, false)
        runCatching {
            val profile = ProfileStore.getInstance().getOrCreateProfile(name)
            // A local-origin app's profile is left as the last host set it ([serveLocalServiceWorkers]); every local
            // page kind sets it from the app's own files when it starts, so a headless run never switches off the
            // worker of its open window. A fresh profile has no client, so until then a worker script for the
            // internal host goes to the network and fails to load.
            if (allowServiceWorkers) runCatching { profile.serviceWorkerController.setServiceWorkerClient(null) }
            WebViewCompat.setProfile(view, name)
        }.onFailure { Log.w(TAG, "profile $name not applied", it) }
    }

    /**
     * Service workers for a local-origin app (one the agent made). Worker requests do not pass
     * through the WebView's client, so the profile's service-worker client serves the app's own host from [assets]
     * (same files, CSP and overlay as the page; the worker script carries the app's CSP, which limits what it can
     * fetch). Requests to other hosts go to the network under that CSP. Call again with a new loader when the policy changes; the last call wins.
     *
     * DEVICE-UNCHECKED (local-sw): in an agent-made app register `./sw.js` that caches index.html, open it once,
     * switch on airplane mode, reopen it and check it loads; then edit a file and check the preview shows the edit
     * when the worker fetches network-first.
     */
    fun serveLocalServiceWorkers(profileName: String, host: String, assets: androidx.webkit.WebViewAssetLoader) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return
        runCatching {
            val profile = ProfileStore.getInstance().getOrCreateProfile(profileName)
            profile.serviceWorkerController.setServiceWorkerClient(object : android.webkit.ServiceWorkerClient() {
                override fun shouldInterceptRequest(request: android.webkit.WebResourceRequest): android.webkit.WebResourceResponse? {
                    if (request.url.host.equals(host, ignoreCase = true)) {
                        return assets.shouldInterceptRequest(request.url) ?: forbidden(404, "Not Found")
                    }
                    return null
                }
            })
        }.onFailure { Log.w(TAG, "service workers for $profileName not served", it) }
    }

    private fun forbidden(code: Int, reason: String) = android.webkit.WebResourceResponse(
        "text/plain", "utf-8", code, reason, emptyMap(), java.io.ByteArrayInputStream(ByteArray(0)),
    )

    private fun blockServiceWorkers(controller: android.webkit.ServiceWorkerController) {
        runCatching {
            controller.setServiceWorkerClient(object : android.webkit.ServiceWorkerClient() {
                override fun shouldInterceptRequest(
                    request: android.webkit.WebResourceRequest,
                ): android.webkit.WebResourceResponse =
                    android.webkit.WebResourceResponse(
                        "text/plain",
                        "utf-8",
                        403,
                        "Forbidden",
                        emptyMap(),
                        java.io.ByteArrayInputStream(ByteArray(0)),
                    )
            })
        }
    }

    fun blockingChrome(onDialog: ((String) -> Unit)? = null): WebChromeClient =
        object : WebChromeClient() {
            override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                onDialog?.invoke("alert")
                result?.cancel()
                return true
            }

            override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                onDialog?.invoke("confirm")
                result?.cancel()
                return true
            }

            override fun onJsPrompt(
                view: WebView?,
                url: String?,
                message: String?,
                defaultValue: String?,
                result: android.webkit.JsPromptResult?,
            ): Boolean {
                onDialog?.invoke("prompt")
                result?.cancel()
                return true
            }
        }

    private const val TAG = "BareboneWebView"
}

object BareboneJsBridgeCompat {
    fun supported(): Boolean =
        WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) &&
            WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
}
