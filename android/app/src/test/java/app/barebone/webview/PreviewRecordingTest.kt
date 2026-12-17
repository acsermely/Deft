package app.barebone.webview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewRecordingTest {
    @Test
    fun summarisesCallsSubscriptionsEventsAndConsole() {
        val r = PreviewRecording()
        r.call("sensors.list", "{}"); r.result("sensors.list", true, null, "[]", null)
        r.call("clipboard.readText", "{}"); r.result("clipboard.readText", false, "not_granted", null, "Not granted")
        r.call("clipboard.readText", "{}"); r.result("clipboard.readText", false, "not_granted", null, "Not granted")
        r.call("sensors.subscribe", "{}")
        r.subscribe("sensors.reading")
        for (i in 0..19) r.event("sensors.reading", """{"id":"s1","values":[${i * 0.1},-1.5,${i % 2}]}""")
        r.event("clipboard.changed", "{}")
        r.console("ERROR", "[uncaught] boom @main.js:3")
        r.console("WARN", "slow")
        r.console("INFO", "ignored")
        assertEquals(
            """
            bridge calls: sensors.list ok, clipboard.readText error not_granted ×2, sensors.subscribe pending
            subscriptions: sensors.reading
            events: sensors.reading ×20 values [0] 0..1.9 [1] {-1.5} [2] {0,1}; clipboard.changed ×1
            console: 1 errors, 1 warnings
            ERROR [uncaught] boom @main.js:3
            WARN slow
            other console lines: 1 (in the recording)
            """.trimIndent(),
            r.format(),
        )
    }

    @Test
    fun emptyAndCapped() {
        assertEquals(
            "bridge calls: none\nsubscriptions: none\nevents: none\nconsole: no errors or warnings",
            PreviewRecording().format(),
        )
        val r = PreviewRecording()
        repeat(200) { r.console("ERROR", "e".repeat(300)) }
        val text = r.format()
        assertTrue(text.length <= PreviewRecording.MAX_TEXT)
        assertTrue(text, text.contains("+188 more"))
    }

    @Test
    fun traceKeepsEverythingInOrderWithHex() {
        var now = 1000L
        val r = PreviewRecording { now }
        now = 1250L
        r.call("ble.write", """{"deviceId":"A","data":{"${'$'}bytes":"AQID"}}""")
        r.result("ble.write", false, "invalid_args", null, "deviceId required")
        r.subscribe("ble.characteristic")
        now = 2000L
        r.event("ble.characteristic", """{"deviceId":"A","data":{"${'$'}bytes":"/wA="}}""")
        r.console("LOG", "[ble] in=1\nsecond line")
        assertEquals(
            """
            +0.250s CALL ble.write {"deviceId":"A","data":{"${'$'}bytes":"AQID"}}
                hex 010203
            +0.250s ERR ble.write invalid_args deviceId required
            +0.250s SUB ble.characteristic
            +1.000s EVENT ble.characteristic {"deviceId":"A","data":{"${'$'}bytes":"/wA="}}
                hex ff00
            +1.000s CONSOLE LOG [ble] in=1
                second line

            """.trimIndent(),
            r.trace(),
        )
        assertEquals(7, r.traceLines())
    }

    @Test
    fun hexOfBase64() {
        assertNull(PreviewRecording.hexOfBase64("""{"x":"AQID"}"""))
        assertEquals("010203", PreviewRecording.hexOfBase64("""{"data": {"${'$'}bytes": "AQID"}}"""))
    }

    @Test
    fun numericValuesAndNumbers() {
        assertNull(PreviewRecording.numericValues("""{"x":1}"""))
        assertEquals(listOf(1.0, null, 2.5), PreviewRecording.numericValues("""{"values":[1,"a",2.5]}"""))
        assertEquals("0.123", PreviewRecording.num(0.12345))
        assertEquals("-2", PreviewRecording.num(-2.0))
        assertEquals("0", PreviewRecording.num(-0.0001))
    }
}
