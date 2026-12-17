package app.barebone.ui.auth

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import app.barebone.bridge.AuthNonces
import app.barebone.bridge.AuthSpec
import app.barebone.bridge.BridgePicks
import app.barebone.bridge.HostRuntime

// DEVICE-UNCHECKED (auth session (Custom Tab + redirect)): built and unit-tested, but the developer
// has not checked it on a real device yet. Check: an OAuth login against a test IdP completes.
// Remove this note once checked.
/**
 * Receives the sign-in redirect `<scheme>:/cb/<nonce>`. It has no screen: it hands the
 * full URL to the app that started the sign-in, brings that app back in front of the Custom Tab,
 * then finishes. An unknown, used or expired nonce
 * is dropped without a word. The URL carries the sign-in code, so it is never logged.
 */
class AuthRedirectActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val data: Uri? = intent?.data
        if (data != null && data.scheme == AuthSpec.scheme(packageName)) {
            val nonce = AuthSpec.nonceFromPath(data.path)
            val url = data.toString()
            val webAppId = if (nonce != null && url.length <= AuthSpec.MAX_URL) AuthNonces.shared.complete(nonce) else null
            if (nonce != null && webAppId != null) {
                BridgePicks.completeAuth(nonce, url)
                // The Custom Tab would otherwise stay on top of the app.
                startActivity(HostRuntime.ui.appIntent(this, webAppId).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            }
        }
        finish()
    }
}
