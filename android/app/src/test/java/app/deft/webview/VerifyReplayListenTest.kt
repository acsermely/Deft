package app.deft.webview

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** apps.preview `listen` and apps.verify `replay` of an apps.preview recording. */
class VerifyReplayListenTest {
    private fun j(s: String) = Json.parseToJsonElement(s)

    private val recording = """
        +0.010s SUB bluetooth.bleServerWriteRequest
        +0.500s EVENT bluetooth.bleServerWriteRequest {"requestId":"r1","deviceId":"A","base64":"AQ=="}
            hex 01
        +0.600s CONSOLE LOG [ble] got 1
        +0.700s EVENT bluetooth.bleServerConnection {"deviceId":"A","connected":false}
        +0.800s EVENT bluetooth.bleServerWriteRequest {"requestId":"r2","deviceId":"A","base64":"Ag
        +0.900s EVENT bluetooth.bleServerWriteRequest {"requestId":"r3","deviceId":"A","base64":"Aw=="}
    """.trimIndent()

    private fun rejects(raw: String, mode: VerifyScript.Mode, part: String, rec: ((String) -> String)? = null) {
        try {
            VerifyScript.parseSteps(j(raw), mode, rec)
            fail("expected a rejection containing \"$part\"")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message, e.message!!.contains(part))
        }
    }

    @Test
    fun listenIsAPreviewStepInSeconds() {
        val s = VerifyScript.parseSteps(j("""[{"listen":60}]"""), VerifyScript.Mode.PREVIEW)!!.single()
        assertEquals("listen 60s", s.label)
        assertEquals(60_000L, s.listenMs)
        assertNull(s.ask)
        rejects("""[{"listen":0}]""", VerifyScript.Mode.PREVIEW, "1..600")
        rejects("""[{"listen":601}]""", VerifyScript.Mode.PREVIEW, "1..600")
        rejects("""[{"listen":5}]""", VerifyScript.Mode.VERIFY, "only in apps.preview")
    }

    @Test
    fun recordedEventsKeepOrderAndSkipCutPayloads() {
        val all = VerifyScript.recordedEvents(recording, null)
        assertEquals(listOf("r1", "connection", "r3"), all.map { (it["d"] as JsonObject)["requestId"]?.toString()?.trim('"') ?: "connection" })
        val writes = VerifyScript.recordedEvents(recording, setOf("bluetooth.bleServerWriteRequest"))
        assertEquals(2, writes.size)
    }

    @Test
    fun replayStepReadsTheRecording() {
        var asked: String? = null
        val s = VerifyScript.parseSteps(
            j("""[{"replay":"scratch/preview/run-1.txt","events":["bluetooth.bleServerWriteRequest"]}]"""),
            VerifyScript.Mode.VERIFY,
        ) { path -> asked = path; recording }!!.single()
        assertEquals("scratch/preview/run-1.txt", asked)
        assertEquals("replay 2 events (bluetooth.bleServerWriteRequest) from scratch/preview/run-1.txt", s.label)
        assertEquals(2, (s.json["items"] as JsonArray).size)
        assertEquals("0", s.json["ms"].toString())
    }

    @Test
    fun replayRejections() {
        rejects("""[{"replay":"scratch/preview/run-1.txt"}]""", VerifyScript.Mode.PREVIEW, "works only in apps.verify")
        rejects("""[{"replay":"scratch/preview/run-1.txt"}]""", VerifyScript.Mode.VERIFY, "not available")
        rejects(
            """[{"replay":"scratch/preview/run-1.txt","events":["sensors.reading"]}]""",
            VerifyScript.Mode.VERIFY,
            "no sensors.reading",
        ) { recording }
        rejects("""[{"replay":"x"}]""", VerifyScript.Mode.VERIFY, "missing file") { throw IllegalArgumentException("missing file") }
    }
}
