package app.barebone.webview

import app.barebone.webview.LinkRouter.Handler
import app.barebone.webview.LinkRouter.Route
import app.barebone.webview.LinkRouter.ScopedApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkRouterTest {
    private val self = "app.barebone"
    private val browsers = setOf("com.android.chrome", "org.mozilla.firefox", self)
    private val apps = listOf(
        ScopedApp("site", "https://example.com/"),
        ScopedApp("app", "https://example.com/app/"),
        ScopedApp("other", "https://other.example/"),
    )

    private fun route(
        url: String,
        handlers: List<Handler> = emptyList(),
        current: String? = null,
        holder: String? = null,
        setting: String = "",
        tab: Boolean = true,
        installedBrowsers: Set<String> = browsers,
    ) = LinkRouter.route(url, handlers, installedBrowsers, self, apps, current, holder, setting, tab)

    @Test
    fun aNativeAppThatClaimsTheHostWinsFirst() {
        val handlers = listOf(
            Handler("com.android.chrome", "Main", declaresHost = false),
            Handler(self, "BrowserView", declaresHost = false),
            Handler("com.example.native", "LinkActivity", declaresHost = true),
        )
        assertEquals(Route.Native("com.example.native", "LinkActivity"), route("https://example.com/app/x", handlers))
    }

    @Test
    fun anAppIsOnlyApprovedForItsOwnHosts() {
        val hosts = setOf("github.com", "*.ghe.com")
        assertTrue(LinkRouter.coversHost(hosts, "GitHub.com"))
        assertTrue(LinkRouter.coversHost(hosts, "team.ghe.com"))
        assertFalse(LinkRouter.coversHost(hosts, "ghe.com"))
        assertFalse(LinkRouter.coversHost(hosts, "evilghe.com"))
        assertFalse(LinkRouter.coversHost(hosts, "github.com.example"))
        assertFalse(LinkRouter.coversHost(emptySet(), "maps.google.com"))
    }

    @Test
    fun browsersAndTheLauncherAreNeverTheNativeApp() {
        val handlers = listOf(
            Handler("org.mozilla.firefox", "Main", declaresHost = true),
            Handler(self, "BrowserView", declaresHost = true),
        )
        assertEquals(Route.App("app"), route("https://example.com/app/x", handlers))
    }

    @Test
    fun theMostSpecificScopeWins() {
        assertEquals(Route.App("app"), route("https://example.com/app/page"))
        assertEquals(Route.App("site"), route("https://example.com/blog"))
        assertEquals(Route.App("other"), route("https://other.example/"))
    }

    @Test
    fun theCurrentAppIsNeverItsOwnTarget() {
        assertEquals(Route.App("site"), route("https://example.com/app/page", current = "app"))
    }

    @Test
    fun theBrowserRoleHolderTakesWhatNoAppDoes() {
        assertEquals(Route.RoleHolder("holder"), route("https://unknown.example/", holder = "holder"))
        assertEquals(Route.App("app"), route("https://example.com/app/", holder = "holder"))
        // The holder's own outgoing links go to the browser, not back to itself.
        assertEquals(Route.Browser("com.android.chrome", true), route("https://unknown.example/", current = "holder", holder = "holder"))
    }

    @Test
    fun fallbackIsChromeByDefault() {
        assertEquals(Route.Browser("com.android.chrome", true), route("https://unknown.example/"))
        assertEquals(Route.Browser("com.android.chrome", false), route("https://unknown.example/", tab = false))
    }

    @Test
    fun fallbackFollowsTheSettingWhenInstalled() {
        assertEquals(Route.Browser("org.mozilla.firefox", true), route("https://unknown.example/", setting = "org.mozilla.firefox"))
        assertEquals(Route.Browser("com.android.chrome", true), route("https://unknown.example/", setting = "com.missing.browser"))
    }

    @Test
    fun withoutChromeTheFirstOtherBrowser() {
        assertEquals(
            Route.Browser("com.brave.browser", true),
            route("https://unknown.example/", installedBrowsers = setOf(self, "org.mozilla.firefox", "com.brave.browser")),
        )
        assertEquals(Route.Nowhere, route("https://unknown.example/", installedBrowsers = setOf(self)))
    }

    @Test
    fun theLauncherIsNeverTheFallbackBrowser() {
        assertNull(LinkRouter.pickBrowser(self, setOf(self), self))
    }

    @Test
    fun navigationStaysInScopeOrOnTheOwnOrigin() {
        assertTrue(LinkRouter.staysInApp("https://example.com/app/x", "https://example.com", "https://example.com/app/"))
        assertTrue(LinkRouter.staysInApp("https://example.com/login", "https://example.com", "https://example.com/app/"))
        assertFalse(LinkRouter.staysInApp("https://accounts.example.net/", "https://example.com", "https://example.com/app/"))
        assertFalse(LinkRouter.staysInApp("http://example.com/app/", "https://example.com", "https://example.com/app/"))
    }
}
