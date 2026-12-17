package app.barebone.registry

import app.barebone.TestProviders
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BareboneManifestTest {
    init {
        TestProviders.install()
    }

    @Test
    fun parsesV1() {
        val parsed = BareboneManifestParser.parse(
            """
            {
              "barebone": 1,
              "id": "notes",
              "name": "Notes",
              "version": "1.0.0",
              "profile": "myapp",
              "start_url": "./index.html",
              "capabilities": [
                { "id": "files.read", "reason": "Open notes the user picked" }
              ]
            }
            """.trimIndent(),
        )
        assertEquals("notes", parsed.id)
        assertEquals(1, parsed.capabilities.size)
        assertEquals("files.read", parsed.capabilities[0].first.id)
    }

    @Test
    fun dropsRemovedCapabilities() {
        val parsed = BareboneManifestParser.parse(
            """
            {"barebone":1,"id":"old","name":"Old","version":"1.0.0","start_url":"./index.html",
             "capabilities":[
               {"id":"android.sms.send","reason":"Send a text message"},
               {"id":"location.background","reason":"Track runs in the background"},
               {"id":"files.read","reason":"Open notes the user picked"}]}
            """.trimIndent(),
        )
        val expected = listOf("android.sms.send", "location.background", "files.read")
        assertEquals(expected, parsed.capabilities.map { it.first.id })
    }

    @Test
    fun rejectsRequiredCapabilities() {
        val err = runCatching {
            BareboneManifestParser.parse(
                """{"barebone":1,"id":"x","name":"X","requiredCapabilities":["storage"]}""",
            )
        }.exceptionOrNull()
        assertTrue(err is IllegalArgumentException)
        assertTrue(err!!.message!!.contains("requiredCapabilities"))
    }

    @Test
    fun rejectsUnknownCapability() {
        val err = runCatching {
            BareboneManifestParser.parse(
                """
                {
                  "barebone": 1,
                  "id": "notes",
                  "name": "Notes",
                  "capabilities": [{ "id": "storage", "reason": "Old id that must fail now" }]
                }
                """.trimIndent(),
            )
        }.exceptionOrNull()
        assertTrue(err is IllegalArgumentException)
        assertTrue(err!!.message!!.contains("unknown capability"))
    }

    @Test
    fun linkOriginsArePublicHttpsOrigins() {
        val bad = listOf(
            "https://127.0.0.1", "https://10.0.0.5:8443", "https://localhost", "https://api.localhost",
            "https://x.app.barebone.internal", "https://router", "https://a..b.com", "https://.example.com",
            "http://example.com", "https://example.com/path", "https://*.example.com",
        )
        for (entry in bad) assertFalse(entry, BareboneManifestParser.validNetworkOrigin(entry))
        assertTrue(BareboneManifestParser.validNetworkOrigin("https://api.example.com"))
        assertTrue(BareboneManifestParser.validNetworkOrigin("https://feeds.example.org:8443"))
    }

    @Test
    fun shortcutsMatchLintFl708() {
        assertTrue(BareboneManifestParser.validShortcutUrl("./#new"))
        assertTrue(BareboneManifestParser.validShortcutUrl("/compose?to=me"))
        for (bad in listOf("https://evil.example/", "//evil.example", "./../x", "javascript:alert(1)", "/_barebone/v1/bridge.js", "./a b")) {
            assertFalse(bad, BareboneManifestParser.validShortcutUrl(bad))
        }
        val parsed = BareboneManifestParser.parseShortcuts(
            kotlinx.serialization.json.Json.parseToJsonElement("""[{"id":"new","name":"New note","url":"./#new"}]"""),
        )
        assertEquals("New note", parsed.single().name)
    }

    private fun withBackground(background: String, profile: String = "myapp") =
        """{"barebone":1,"id":"bg","name":"Bg","profile":"$profile","background":$background}"""

    @Test
    fun parsesBackground() {
        val parsed = BareboneManifestParser.parse(
            withBackground("""{"module":"./bg.js","triggers":["boot","periodic:30","boot","notifications.action"]}"""),
        )
        assertEquals("/bg.js", parsed.background?.module)
        assertEquals(listOf("boot", "periodic:30", "notifications.action"), parsed.background?.triggers)
        assertEquals(null, BareboneManifestParser.parse(withBackground("null")).background)
        assertEquals("/jobs/run.mjs", BareboneManifestParser.parse(withBackground("""{"module":"/jobs/run.mjs","triggers":[]}""")).background?.module)
    }

    @Test
    fun backgroundModuleRule() {
        for (good in listOf("./bg.js", "/bg.js", "./work/bg.mjs", "/a-b_c.d~e.js")) {
            assertTrue(good, BareboneManifestParser.validBackgroundModule(good))
        }
        val bad = listOf(
            "bg.js", "../bg.js", "./../bg.js", "//cdn.example.com/bg.js", "https://x.example.com/bg.js",
            "/_barebone/v1/bg.js", "./_BAREBONE/x.js", "/bg.ts", "/bg.js?x=1", "/bg.js#a", "/b g.js", "/bg\\x.js",
            "./a//b.js", "/\"x.js", "/<x>.js", "/bg.json", "/", "",
        )
        for (b in bad) assertFalse(b, BareboneManifestParser.validBackgroundModule(b))
    }

    @Test
    fun oldFlNamesAreNotSpecial() {
        // Only /_barebone/ is reserved; the old /_fl/ runtime is gone, so _fl is an ordinary folder name.
        assertTrue(BareboneManifestParser.validBackgroundModule("./_fl/bg.js"))
        assertTrue(BareboneManifestParser.validWallpaperPage("/_fl/w.html"))
        // The old "fl" version key no longer counts as "barebone".
        val old = runCatching { BareboneManifestParser.parse("""{"fl":1,"id":"notes","name":"Notes","version":"1.0.0","start_url":"./index.html","capabilities":[],"network":[]}""") }
        assertTrue(old.exceptionOrNull()?.message.orEmpty().contains("missing barebone"))
    }

    @Test
    fun backgroundTriggerRule() {
        for (good in listOf("alarms", "notifications.action", "boot", "network", "charging", "push", "sync", "periodic:15", "periodic:10080")) {
            assertTrue(good, BareboneManifestParser.validBackgroundTrigger(good))
        }
        for (bad in listOf("periodic:14", "periodic:0", "periodic:", "periodic", "periodic:10081", "periodic:-5", "periodic:1.5", "manual", "SMS", "")) {
            assertFalse(bad, BareboneManifestParser.validBackgroundTrigger(bad))
        }
        for (name in listOf("sms", "calls", "geofence", "notification", "screening")) {
            assertTrue(name, BareboneManifestParser.validBackgroundTrigger(name))
        }
    }

    @Test
    fun rejectsBadBackground() {
        fun error(raw: String) = runCatching { BareboneManifestParser.parse(raw) }.exceptionOrNull()?.message.orEmpty()
        assertTrue(error(withBackground("\"./bg.js\"")).contains("background must be"))
        assertTrue(error(withBackground("""{"triggers":["boot"]}""")).contains("background.module"))
        assertTrue(error(withBackground("""{"module":"../bg.js","triggers":["boot"]}""")).contains("background.module"))
        assertTrue(error(withBackground("""{"module":"./bg.js"}""")).contains("background.triggers"))
        assertTrue(error(withBackground("""{"module":"./bg.js","triggers":["periodic:5"]}""")).contains("periodic"))
        assertTrue(error(withBackground("""{"module":"./bg.js","triggers":[7]}""")).contains("background.triggers"))
        assertTrue(error(withBackground("""{"module":"./bg.js","triggers":["periodic:15","periodic:30"]}""")).contains("one periodic"))
        assertTrue(error(withBackground("""{"module":"./bg.js","triggers":["boot"]}""", profile = "canvas")).contains("profile must be myapp"))
    }

    // Manifest wallpaper {page}.
    private fun withWallpaper(wallpaper: String, profile: String = "myapp") =
        """{"barebone":1,"id":"wp","name":"Wp","profile":"$profile","wallpaper":$wallpaper}"""

    @Test
    fun parsesWallpaper() {
        assertEquals("/wallpaper.html", BareboneManifestParser.parse(withWallpaper("""{"page":"./wallpaper.html"}""")).wallpaper?.page)
        assertEquals("/wp/clock.htm", BareboneManifestParser.parse(withWallpaper("""{"page":"/wp/clock.htm"}""")).wallpaper?.page)
        assertEquals(null, BareboneManifestParser.parse(withWallpaper("null")).wallpaper)
        assertEquals(null, BareboneManifestParser.parse("""{"barebone":1,"id":"wp","name":"Wp"}""").wallpaper)
    }

    @Test
    fun wallpaperPageRule() {
        for (good in listOf("./wallpaper.html", "/wallpaper.html", "./a/b-c_d~e.htm", "/W.html")) {
            assertTrue(good, BareboneManifestParser.validWallpaperPage(good))
        }
        val bad = listOf(
            "wallpaper.html", "../w.html", "./../w.html", "//cdn.example.com/w.html", "https://x.example.com/w.html",
            "/_barebone/v1/w.html", "./_BAREBONE/w.html", "/w.js", "/w.html?x=1", "/w.html#a", "/w x.html", "./a//w.html",
            "/<x>.html", "", "/" + "a".repeat(260) + ".html",
        )
        for (b in bad) assertFalse(b, BareboneManifestParser.validWallpaperPage(b))
    }

    @Test
    fun rejectsBadWallpaper() {
        fun error(raw: String) = runCatching { BareboneManifestParser.parse(raw) }.exceptionOrNull()?.message.orEmpty()
        assertTrue(error(withWallpaper("\"./wallpaper.html\"")).contains("wallpaper must be"))
        assertTrue(error(withWallpaper("""{}""")).contains("wallpaper.page"))
        assertTrue(error(withWallpaper("""{"page":7}""")).contains("wallpaper.page"))
        assertTrue(error(withWallpaper("""{"page":"../w.html"}""")).contains("wallpaper.page"))
        assertTrue(error(withWallpaper("""{"page":"./w.html"}""", profile = "canvas")).contains("profile must be myapp"))
    }

    // W1: manifest widget {page, sizes}.
    private fun withWidget(widget: String, profile: String = "myapp") =
        """{"barebone":1,"id":"wg","name":"Wg","profile":"$profile","widget":$widget}"""

    @Test
    fun parsesWidget() {
        val parsed = BareboneManifestParser.parse(withWidget("""{"page":"./widget.html","sizes":["2x1","2x2","4x2"]}"""))
        assertEquals("/widget.html", parsed.widget?.page)
        assertEquals(listOf("2x1", "2x2", "4x2"), parsed.widget?.sizes)
        assertEquals(listOf("2x1"), BareboneManifestParser.parse(withWidget("""{"page":"/w.htm","sizes":["2x1","2x1"]}""")).widget?.sizes)
        assertEquals(null, BareboneManifestParser.parse(withWidget("null")).widget)
        assertEquals(null, BareboneManifestParser.parse("""{"barebone":1,"id":"wg","name":"Wg"}""").widget)
    }

    @Test
    fun rejectsBadWidget() {
        fun error(raw: String) = runCatching { BareboneManifestParser.parse(raw) }.exceptionOrNull()?.message.orEmpty()
        assertTrue(error(withWidget("\"./widget.html\"")).contains("widget must be"))
        assertTrue(error(withWidget("""{"sizes":["2x1"]}""")).contains("widget.page"))
        assertTrue(error(withWidget("""{"page":"../w.html","sizes":["2x1"]}""")).contains("widget.page"))
        assertTrue(error(withWidget("""{"page":"./w.html"}""")).contains("widget.sizes"))
        assertTrue(error(withWidget("""{"page":"./w.html","sizes":"2x1"}""")).contains("widget.sizes"))
        assertTrue(error(withWidget("""{"page":"./w.html","sizes":[]}""")).contains("must not be empty"))
        assertTrue(error(withWidget("""{"page":"./w.html","sizes":["3x3"]}""")).contains("unknown widget size"))
        assertTrue(error(withWidget("""{"page":"./w.html","sizes":[2]}""")).contains("array of strings"))
        assertTrue(error(withWidget("""{"page":"./w.html","sizes":["2x1"]}""", profile = "canvas")).contains("profile must be myapp"))
    }
}
