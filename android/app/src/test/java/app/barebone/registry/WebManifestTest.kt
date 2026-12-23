package app.barebone.registry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebManifestTest {
    private val doc = "https://example.com/app/index.html"
    private val manifestUrl = "https://example.com/app/manifest.webmanifest"

    @Test
    fun readsTheW3cMembersResolvedAgainstTheManifest() {
        val app = WebManifest.parse(
            """
            {"name":"Example","short_name":"Ex","start_url":"./?src=pwa","scope":"./",
             "display":"standalone","theme_color":"#112233","background_color":"#ffffff",
             "icons":[{"src":"icons/192.png","sizes":"192x192","type":"image/png"}]}
            """.trimIndent(),
            manifestUrl,
            doc,
        )
        assertEquals("Example", app.name)
        assertEquals("Ex", app.shortName)
        assertEquals("https://example.com/app/?src=pwa", app.startUrl)
        assertEquals("https://example.com/app/", app.scope)
        assertEquals("https://example.com", app.origin)
        assertEquals("standalone", app.display)
        assertEquals("#112233", app.themeColor)
        assertEquals("#ffffff", app.backgroundColor)
        assertEquals("https://example.com/app/icons/192.png", app.icons.single().src)
        assertNull(app.barebone)
    }

    @Test
    fun startUrlOnAnotherOriginFallsBackToTheDocument() {
        val app = WebManifest.parse("""{"start_url":"https://evil.example/"}""", manifestUrl, doc)
        assertEquals(doc, app.startUrl)
        assertEquals("https://example.com/app/", app.scope)
    }

    @Test
    fun scopeThatDoesNotContainTheStartUrlIsTheStartUrlsFolder() {
        val app = WebManifest.parse("""{"start_url":"/app/start","scope":"/other/"}""", manifestUrl, doc)
        assertEquals("https://example.com/app/", app.scope)
    }

    @Test
    fun nameFallsBackToShortNameThenHost() {
        assertEquals("S", WebManifest.parse("""{"short_name":"S"}""", manifestUrl, doc).name)
        assertEquals("example.com", WebManifest.parse("""{}""", manifestUrl, doc).name)
    }

    @Test
    fun unknownDisplayIsBrowser() {
        assertEquals("browser", WebManifest.parse("""{"display":"tabbed-ish"}""", manifestUrl, doc).display)
    }

    @Test(expected = IllegalArgumentException::class)
    fun notJsonIsRefused() {
        WebManifest.parse("<html>", manifestUrl, doc)
    }

    @Test
    fun readsTheBareboneMember() {
        val app = WebManifest.parse(
            """
            {"name":"X","barebone":{
              "capabilities":[{"id":"contacts.read","reason":"Pick a friend"},{"id":"contacts.read"},{"reason":"no id"},
                {"id":"notifications.show","reason":"Tell you when a friend replies"}],
              "triggers":[{"type":"push"},{"type":"periodic","every":"1h"}],
              "handles":{"mimeTypes":["image/*"]}}}
            """.trimIndent(),
            manifestUrl,
            doc,
        )
        val barebone = app.barebone!!
        assertEquals(listOf("contacts.read", "notifications.show"), barebone.capabilities.map { it.id })
        assertEquals("Pick a friend", barebone.capabilities[0].reason)
        assertEquals(2, barebone.triggers!!.size)
        assertTrue(barebone.handles!!.containsKey("mimeTypes"))
        // Stored and read back for the next launch's diff.
        assertEquals(barebone.capabilities, WebManifest.parseBareboneText(barebone.raw.toString())!!.capabilities)
    }

    @Test
    fun scansThePageHead() {
        val html = """
            <!doctype html><html><head>
            <base href="/static/">
            <title> My  &amp; Site </title>
            <meta name="theme-color" content="#abcdef">
            <link rel="icon" href="favicon-32.png" sizes="32x32">
            <link rel='apple-touch-icon' href='/touch.png'>
            <LINK REL="manifest" HREF="site.webmanifest">
            </head><body></body></html>
        """.trimIndent()
        val page = WebManifest.scanPage(html, "https://example.com/start")
        assertEquals("My & Site", page.title)
        assertEquals("https://example.com/static/site.webmanifest", page.manifestUrl)
        assertEquals("#abcdef", page.themeColor)
        assertEquals(
            listOf("https://example.com/static/favicon-32.png", "https://example.com/touch.png"),
            page.icons.map { it.src },
        )
    }

    @Test
    fun fallbackUsesTitleIconsAndTheOriginAsScope() {
        val page = WebManifest.Page("https://www.example.com/news/today", "News", null, emptyList(), null)
        val app = WebManifest.fallback(page)
        assertEquals("News", app.name)
        assertEquals("https://www.example.com/", app.scope)
        assertEquals("https://www.example.com/news/today", app.startUrl)
        assertEquals("https://www.example.com/favicon.ico", app.icons.single().src)
        assertNull(app.manifestUrl)
        assertNull(app.barebone)
    }

    @Test
    fun fallbackWithoutTitleIsTheHost() {
        assertEquals("example.com", WebManifest.fallback(WebManifest.Page("https://example.com/", null, null, emptyList(), null)).name)
    }

    @Test
    fun bestIconSkipsSvgAndPrefersAnyPurposeNear192() {
        val icons = listOf(
            WebManifest.Icon("https://e.com/a.svg", "any", "image/svg+xml"),
            WebManifest.Icon("https://e.com/m.png", "192x192", "image/png", "maskable"),
            WebManifest.Icon("https://e.com/48.png", "48x48", "image/png"),
            WebManifest.Icon("https://e.com/512.png", "512x512", "image/png"),
            WebManifest.Icon("https://e.com/256.png", "256x256", "image/png", "any maskable"),
        )
        assertEquals("https://e.com/256.png", WebManifest.bestIcon(icons)!!.src)
        assertNull(WebManifest.bestIcon(listOf(WebManifest.Icon("https://e.com/a.svg"))))
        assertFalse(WebManifest.bestIcon(icons)!!.src.endsWith(".svg"))
    }

    @Test
    fun capabilitiesNeedAReasonOfTenToHundredFortyCharacters() {
        val barebone = WebManifest.parse(
            """
            {"name":"X","barebone":{"capabilities":[
              {"id":"contacts.read","reason":"Short"},
              "notifications.show",
              {"id":"alarms","reason":"${"x".repeat(141)}"},
              {"id":"location","reason":"Show the weather where you are"}]}}
            """.trimIndent(),
            manifestUrl,
            doc,
        ).barebone!!
        assertEquals(listOf("location"), barebone.capabilities.map { it.id })
        assertEquals(listOf("contacts.read", "notifications.show", "alarms"), barebone.badReasons)
    }

    @Test
    fun siteNamesAreOneShortLineWithoutTurnedText() {
        assertEquals("Bank pdf.exe", WebManifest.cleanName("  Bank\n\t\u202Epdf.exe "))
        assertEquals(80, WebManifest.cleanName("x".repeat(500))!!.length)
        assertNull(WebManifest.cleanName(" \u202E\n"))
    }
}
