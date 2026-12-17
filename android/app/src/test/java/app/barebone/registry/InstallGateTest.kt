package app.barebone.registry

import app.barebone.TestProviders
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InstallGateTest {
    init {
        TestProviders.install()
    }

    private fun manifest(extra: String) =
        """{"barebone":1,"id":"x","name":"Texter","version":"1.0.0","start_url":"./index.html"$extra}"""

    private val plain = manifest(""","capabilities":[{"id":"files.read","reason":"Open notes the user picked"}]""")
    private val sms = manifest(
        ""","capabilities":[{"id":"files.read","reason":"Open notes"},{"id":"android.sms.send","reason":"Send a text"},""" +
            """{"id":"location.background","reason":"Geofences"}]""",
    )
    private val unknown = manifest(
        ""","capabilities":[{"id":"files.read","reason":"Open notes"},{"id":"teleport.now","reason":"Beam"},""" +
            """{"id":"mind.read","reason":"Read minds"},{"id":"teleport.now","reason":"Again"}]""",
    )

    @Test
    fun refusesOnlyCapabilitiesTheCatalogLacks() {
        assertNull(InstallGate.refusal(plain))
        assertNull(InstallGate.refusal(sms))
        assertEquals(listOf("teleport.now", "mind.read"), InstallGate.refusal(unknown)?.ids)
        assertEquals(listOf("teleport.now", "mind.read"), InstallGate.unknownIds(Json.parseToJsonElement(unknown).jsonObject))
    }

    @Test
    fun brokenManifestIsLeftToTheParser() {
        assertNull(InstallGate.refusal("not json"))
        assertNull(InstallGate.refusal("[]"))
    }

    @Test
    fun messageNamesTheAppAndIds() {
        assertEquals("Texter uses teleport.now, which this build does not have.", InstallGate.message("Texter", listOf("teleport.now")))
        assertEquals(
            "Texter uses a.b and c.d, which this build does not have.",
            InstallGate.message("Texter", listOf("a.b", "c.d")),
        )
        assertTrue(InstallGate.message("", listOf("x.y")).startsWith("This app uses x.y,"))
    }

    @Test
    fun requireThrowsWithTheManifestNameOnlyWhenRefused() {
        InstallGate.require(plain, "fallback")
        InstallGate.require(sms, "fallback")
        val e = runCatching { InstallGate.require(unknown, "fallback") }.exceptionOrNull()
        assertTrue(e is InstallGate.InstallRefusedException)
        e as InstallGate.InstallRefusedException
        assertEquals("Texter", e.appName)
        val nameless = manifest(""","capabilities":[{"id":"x.y","reason":"Type"}]""").replace(""""name":"Texter",""", "")
        val n = runCatching { InstallGate.require(nameless, "kb-folder") }.exceptionOrNull() as InstallGate.InstallRefusedException
        assertEquals("kb-folder", n.appName)
    }
}
