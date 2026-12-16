package app.deft.registry

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WebsiteDeftTest {
    private fun deft(json: String): WebManifest.Deft =
        WebManifest.parseDeft(Json.parseToJsonElement(json) as JsonObject)

    @Test
    fun triggersFromObjectsAndStrings() {
        val d = deft(
            """{"triggers":[{"type":"push"},{"type":"periodic","every":"1h"},"alarms","boot",{"type":"push"}]}""",
        )
        assertEquals(listOf("push", "periodic:60", "alarms", "boot"), WebsiteDeft.triggers(d))
    }

    @Test
    fun periodicUnitsAndLimits() {
        assertEquals(listOf("periodic:15"), WebsiteDeft.triggers(deft("""{"triggers":[{"type":"periodic","every":15}]}""")))
        assertEquals(listOf("periodic:1440"), WebsiteDeft.triggers(deft("""{"triggers":[{"type":"periodic","every":"1d"}]}""")))
        assertEquals(listOf("periodic:30"), WebsiteDeft.triggers(deft("""{"triggers":[{"type":"periodic","every":"30m"}]}""")))
        // Under 15 minutes, over 7 days, missing or unreadable: dropped.
        assertEquals(
            emptyList<String>(),
            WebsiteDeft.triggers(
                deft(
                    """{"triggers":[{"type":"periodic","every":"5m"},{"type":"periodic","every":"8d"},""" +
                        """{"type":"periodic"},{"type":"periodic","every":"soon"}]}""",
                ),
            ),
        )
        // One periodic entry: the first valid one.
        assertEquals(
            listOf("periodic:60"),
            WebsiteDeft.triggers(deft("""{"triggers":[{"type":"periodic","every":"1h"},{"type":"periodic","every":"2h"}]}""")),
        )
    }

    @Test
    fun unknownEntriesAreDropped() {
        val d = deft("""{"triggers":[{"type":"anytime"},42,null,{"every":"1h"},"periodic","network"]}""")
        assertEquals(listOf("network"), WebsiteDeft.triggers(d))
        assertEquals(emptyList<String>(), WebsiteDeft.triggers(null))
    }

    @Test
    fun backgroundPageStaysOnTheOrigin() {
        val origin = "https://notes.example.com"
        val start = "$origin/app/"
        val manifest = "$origin/app/manifest.json"
        assertEquals(
            "$origin/app/bg.html",
            WebsiteDeft.backgroundPage(deft("""{"background":{"page":"./bg.html"}}"""), manifest, origin, start),
        )
        assertEquals(start, WebsiteDeft.backgroundPage(deft("""{"background":{"page":"https://evil.example/bg.html"}}"""), manifest, origin, start))
        assertEquals(start, WebsiteDeft.backgroundPage(deft("""{"triggers":[]}"""), manifest, origin, start))
        assertEquals(start, WebsiteDeft.backgroundPage(null, null, origin, start))
    }

    @Test
    fun handlesUseTheAppRules() {
        val h = WebsiteDeft.handles(deft("""{"handles":{"mimeTypes":["image/*"]}}"""))
        assertEquals(listOf("image/*"), h?.mimeTypes)
        assertNull(WebsiteDeft.handles(deft("""{"handles":{"mimeTypes":"image/*"}}""")))
        assertNull(WebsiteDeft.handles(deft("""{"handles":{}}""")))
        assertNull(WebsiteDeft.handles(null))
    }
}
