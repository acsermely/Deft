package app.barebone.webview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The CSP of agent-made apps: any https origin, same-origin workers, wasm only with its grant. */
class CspBuilderTest {
    private val plain =
        "default-src 'none'; script-src 'self' https:; style-src 'self' https:; " +
            "img-src 'self' data: blob: https:; font-src 'self' https:; media-src 'self' blob: mediastream: https:; " +
            "connect-src 'self' https: wss:; worker-src 'self'; " +
            "manifest-src 'none'; object-src 'none'; frame-src https:; child-src 'none'; " +
            "frame-ancestors 'none'; base-uri 'none'; form-action 'none'; " +
            "require-trusted-types-for 'script'; trusted-types barebone default"

    @Test
    fun defaultPolicy() {
        assertEquals(plain, CspBuilder.build(CspPolicy()))
    }

    @Test
    fun wasmOnlyWithTheFlag() {
        assertFalse(CspBuilder.build(CspPolicy()).contains("'wasm-unsafe-eval'"))
        assertEquals(
            plain.replace("script-src 'self' https:;", "script-src 'self' https: 'wasm-unsafe-eval';"),
            CspBuilder.build(CspPolicy(wasm = true)),
        )
    }

    @Test
    fun extraScriptHashGoesIntoScriptSrc() {
        val csp = CspBuilder.build(CspPolicy(wasm = true), " 'sha256-xyz='")
        assertTrue(csp.contains("script-src 'self' https: 'sha256-xyz=' 'wasm-unsafe-eval';"))
    }

    @Test
    fun noPlainHttpAndNoWildcard() {
        val csp = CspBuilder.build(CspPolicy(wasm = true))
        assertFalse(csp.contains("http:"))
        assertFalse(csp.contains(" * "))
        assertFalse(csp.contains("'unsafe-inline'"))
        assertFalse(csp.contains("'unsafe-eval'"))
    }

    @Test
    fun scriptUrlPolicyAllowsSameOriginAndHttpsOnly() {
        assertTrue(ScriptUrlPolicy.js.contains("x.origin === location.origin || x.protocol === 'https:'"))
        assertTrue(ScriptUrlPolicy.js.contains("createScriptURL"))
        assertFalse(ScriptUrlPolicy.js.contains("createHTML"))
    }

    @Test
    fun everyLocalPageGetsBothPoliciesAndTheDebugHookNeither() {
        assertTrue(LocalPagePolicies.js.contains("createPolicy('barebone'"))
        assertTrue(LocalPagePolicies.js.contains("__bareboneTT"))
        assertTrue(LocalPagePolicies.js.contains("createPolicy('default'"))
        assertFalse(WebViewFindings.HOOK_JS.contains("__bareboneTT"))
    }
}
