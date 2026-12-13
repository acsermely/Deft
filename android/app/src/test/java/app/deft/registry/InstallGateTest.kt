package app.deft.registry

import app.deft.flavor.FlavorFeatures
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InstallGateTest {
    private fun manifest(extra: String) =
        """{"deft":1,"id":"x","name":"Texter","version":"1.0.0","start_url":"./index.html"$extra}"""

    private val plain = manifest(""","capabilities":[{"id":"files.read","reason":"Open notes the user picked"}]""")
    private val sms = manifest(
        ""","capabilities":[{"id":"files.read","reason":"Open notes"},{"id":"sms.send","reason":"Send a text"},""" +
            """{"id":"location.background","reason":"Geofences"}]""",
    )

    @Test
    fun playRefusesFullOnlyCapabilitiesAndFullLetsThemThrough() {
        assertNull(InstallGate.refusal(plain, full = false))
        assertEquals(listOf("sms.send", "location.background"), InstallGate.refusal(sms, full = false)?.ids)
        assertNull(InstallGate.refusal(sms, full = true))
        // This build's own gate follows its flavor.
        val expected = if (FlavorFeatures.FULL) null else listOf("sms.send", "location.background")
        assertEquals(expected, InstallGate.refusal(sms)?.ids)
    }

    @Test
    fun triggersKeyboardAndRepeats() {
        val trigger = manifest(""","capabilities":[{"id":"background","reason":"Run on a trigger"}],"background":{"module":"./bg.js","triggers":["boot","geofence","sms"]}""")
        assertEquals(listOf("location.background", "sms.read"), InstallGate.refusal(trigger, full = false)?.ids)
        val keyboard = manifest(""","keyboard":{"page":"./k.html"}""")
        assertEquals(listOf("ime"), InstallGate.refusal(keyboard, full = false)?.ids)
        // No repeats: the id and its trigger name the same capability once.
        val both = manifest(""","capabilities":[{"id":"sms.read","reason":"Read texts"}],"background":{"module":"./bg.js","triggers":["sms"]}""")
        assertEquals(listOf("sms.read"), InstallGate.fullOnlyIds(Json.parseToJsonElement(both).jsonObject))
    }

    @Test
    fun brokenManifestIsLeftToTheParser() {
        assertNull(InstallGate.refusal("not json", full = false))
        assertNull(InstallGate.refusal("[]", full = false))
    }

    @Test
    fun messageNamesTheAppAndCapabilitiesInPlainWords() {
        assertEquals(
            "Texter uses Send SMS, which only the full version of Deft supports. Download Deft Full from deft.fyi.",
            InstallGate.message("Texter", listOf("sms.send")),
        )
        assertEquals(
            "Texter uses Send SMS, Your location all the time and Be your keyboard, which only the full version of Deft supports. " +
                "Download Deft Full from deft.fyi.",
            InstallGate.message("Texter", listOf("sms.send", "location.background", "ime")),
        )
        assertTrue(InstallGate.message("", listOf("ime")).startsWith("This app uses Be your keyboard, which"))
        assertEquals("Needs Deft Full", InstallGate.TITLE)
        assertEquals("https://deft.fyi", InstallGate.DOWNLOAD_URL)
    }

    @Test
    fun requireThrowsWithTheManifestNameOnlyWhenBlocked() {
        if (FlavorFeatures.FULL) {
            InstallGate.require(sms, "fallback")
            return
        }
        InstallGate.require(plain, "fallback")
        val e = runCatching { InstallGate.require(sms, "fallback") }.exceptionOrNull()
        assertTrue(e is InstallGate.NeedsFullException)
        e as InstallGate.NeedsFullException
        assertEquals("Texter", e.appName)
        assertTrue(e.message!!.startsWith("Texter uses Send SMS and Your location all the time,"))
        val nameless = manifest(""","capabilities":[{"id":"ime","reason":"Type"}]""").replace(""""name":"Texter",""", "")
        val n = runCatching { InstallGate.require(nameless, "kb-folder") }.exceptionOrNull() as InstallGate.NeedsFullException
        assertEquals("kb-folder", n.appName)
    }
}
