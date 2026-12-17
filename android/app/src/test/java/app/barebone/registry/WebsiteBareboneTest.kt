package app.barebone.registry

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WebsiteBareboneTest {
    private fun barebone(json: String): WebManifest.Barebone =
        WebManifest.parseBarebone(Json.parseToJsonElement(json) as JsonObject)

    @Test
    fun triggersFromObjectsAndStrings() {
        val d = barebone(
            """{"triggers":[{"type":"push"},{"type":"periodic","every":"1h"},"alarms","boot",{"type":"push"}]}""",
        )
        assertEquals(listOf("push", "periodic:60", "alarms", "boot"), WebsiteBarebone.triggers(d))
    }

    @Test
    fun periodicUnitsAndLimits() {
        assertEquals(listOf("periodic:15"), WebsiteBarebone.triggers(barebone("""{"triggers":[{"type":"periodic","every":15}]}""")))
        assertEquals(listOf("periodic:1440"), WebsiteBarebone.triggers(barebone("""{"triggers":[{"type":"periodic","every":"1d"}]}""")))
        assertEquals(listOf("periodic:30"), WebsiteBarebone.triggers(barebone("""{"triggers":[{"type":"periodic","every":"30m"}]}""")))
        // Under 15 minutes, over 7 days, missing or unreadable: dropped.
        assertEquals(
            emptyList<String>(),
            WebsiteBarebone.triggers(
                barebone(
                    """{"triggers":[{"type":"periodic","every":"5m"},{"type":"periodic","every":"8d"},""" +
                        """{"type":"periodic"},{"type":"periodic","every":"soon"}]}""",
                ),
            ),
        )
        // One periodic entry: the first valid one.
        assertEquals(
            listOf("periodic:60"),
            WebsiteBarebone.triggers(barebone("""{"triggers":[{"type":"periodic","every":"1h"},{"type":"periodic","every":"2h"}]}""")),
        )
    }

    @Test
    fun unknownEntriesAreDropped() {
        val d = barebone("""{"triggers":[{"type":"anytime"},42,null,{"every":"1h"},"periodic","network"]}""")
        assertEquals(listOf("network"), WebsiteBarebone.triggers(d))
        assertEquals(emptyList<String>(), WebsiteBarebone.triggers(null))
    }

    @Test
    fun backgroundPageStaysOnTheOrigin() {
        val origin = "https://notes.example.com"
        val start = "$origin/app/"
        val manifest = "$origin/app/manifest.json"
        assertEquals(
            "$origin/app/bg.html",
            WebsiteBarebone.backgroundPage(barebone("""{"background":{"page":"./bg.html"}}"""), manifest, origin, start),
        )
        assertEquals(start, WebsiteBarebone.backgroundPage(barebone("""{"background":{"page":"https://evil.example/bg.html"}}"""), manifest, origin, start))
        assertEquals(start, WebsiteBarebone.backgroundPage(barebone("""{"triggers":[]}"""), manifest, origin, start))
        assertEquals(start, WebsiteBarebone.backgroundPage(null, null, origin, start))
    }

    @Test
    fun handlesUseTheAppRules() {
        val h = WebsiteBarebone.handles(barebone("""{"handles":{"mimeTypes":["image/*"]}}"""))
        assertEquals(listOf("image/*"), h?.mimeTypes)
        assertNull(WebsiteBarebone.handles(barebone("""{"handles":{"mimeTypes":"image/*"}}""")))
        assertNull(WebsiteBarebone.handles(barebone("""{"handles":{}}""")))
        assertNull(WebsiteBarebone.handles(null))
    }
}
