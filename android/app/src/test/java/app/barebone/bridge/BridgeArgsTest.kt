package app.barebone.bridge

import app.barebone.TestProviders
import app.barebone.bridge.MediaSessionSpec.Action
import app.barebone.bridge.MediaSessionSpec.State
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeArgsTest {
    init {
        TestProviders.install()
    }

    @Test
    fun createRequiresAName() {
        assertNotNull(BridgeArgs.validate("contacts.create", buildJsonObject { put("phone", JsonPrimitive("+1")) }))
        assertNull(BridgeArgs.validate("contacts.create", buildJsonObject { put("name", JsonPrimitive("Ann")) }))
    }

    @Test
    fun unknownMethodHasNoRequiredFields() {
        assertNull(BridgeArgs.validate("ble.state", buildJsonObject {}))
    }

    private fun obj(json: String) = kotlinx.serialization.json.Json.parseToJsonElement(json) as kotlinx.serialization.json.JsonObject

    @Test
    fun unknownArgumentsAreRefusedNamingTheAcceptedOnes() {
        assertEquals(
            "ble.write has no argument \"response\"; it takes deviceId, service, characteristic, data, writeType",
            BridgeArgs.validate("ble.write", obj("""{"deviceId":"A","service":"s","characteristic":"c","data":{"${'$'}bytes":"AA=="},"response":true}""")),
        )
        assertEquals(
            "contacts.list has no argument \"q\"; it takes query, limit",
            BridgeArgs.validate("contacts.list", obj("""{"q":"x"}""")),
        )
        assertEquals("ble.scanStop takes no arguments, not \"all\"", BridgeArgs.validate("ble.scanStop", obj("""{"all":true}""")))
        assertNull(BridgeArgs.validate("ble.scanStart", obj("""{"serviceUuids":["180d"],"options":{"scanMode":"lowLatency"}}""")))
        // The size limits still apply after the key check.
        assertEquals("query exceeds 256 characters", BridgeArgs.validate("contacts.list", obj("""{"query":"${"x".repeat(257)}"}""")))
    }

    @Test
    fun requiredArgumentsComeFromTheCatalogShape() {
        // calendar.listEvents never worked without start and end; the old limits table did not say so.
        assertEquals("missing start", BridgeArgs.validate("calendar.listEvents", obj("""{"end":1}""")))
        assertEquals("missing name", BridgeArgs.validate("contacts.create", obj("""{"phone":"1"}""")))
        assertEquals("missing deviceId", BridgeArgs.validate("ble.connect", obj("{}")))
        assertNull(BridgeArgs.validate("files.rename", obj("""{"path":"a.txt","name":"b.txt"}""")))
        assertEquals("missing path", BridgeArgs.validate("files.rename", obj("""{"name":"b.txt"}""")))
        assertNull(BridgeArgs.validate("files.write", obj("""{"path":"a.txt","content":"hi"}""")))
    }

    @Test
    fun everyLimitedArgumentIsAnArgumentOfItsMethod() {
        for (method in BridgeArgs.limitedMethods()) {
            val shape = app.barebone.bridge.BridgeShapes.methods[method]
            assertNotNull("$method has limits but no shape in bridge-catalog.json", shape)
            val limits = BridgeArgs.limitsFor(method)!!
            for (key in limits.stringMax.keys + limits.arrayMax.keys) {
                assertTrue("$method limits $key, which is not one of its arguments ${shape!!.args}", key in shape.args)
            }
        }
    }

    @Test
    fun irreversibleMethodsAlwaysConfirm() {
        assertTrue("nfc.makeReadOnly" in BridgeArgs.ALWAYS_CONFIRM)
        assertTrue(BridgeArgs.confirmSummary("nfc.makeReadOnly", buildJsonObject { }).contains("cannot be undone"))
    }

    @Test
    fun argLimits() {
        fun args(vararg pairs: Pair<String, String>): JsonObject =
            buildJsonObject { for ((k, v) in pairs) put(k, JsonPrimitive(v)) }
        assertNull(BridgeArgs.validate("media.setMetadata", args("title" to "Episode 1", "artist" to "Me")))
        assertNotNull(BridgeArgs.validate("media.setMetadata", args("artist" to "Me")))
        assertNotNull(BridgeArgs.validate("media.setMetadata", args("title" to "x".repeat(257))))
        assertNotNull(
            BridgeArgs.validate("media.setMetadata", args("title" to "t", "artworkUrl" to "x".repeat(MediaSessionSpec.ARTWORK_URL_MAX + 1))),
        )
        assertNull(BridgeArgs.validate("media.setState", args("state" to "playing", "positionMs" to "1000")))
        assertNotNull(BridgeArgs.validate("media.setState", args("positionMs" to "1000")))
        val nine = buildJsonObject { put("actions", buildJsonArray { repeat(9) { add(JsonPrimitive("play")) } }) }
        assertNotNull(BridgeArgs.validate("media.setActions", nine))
        val ok = buildJsonObject { put("actions", buildJsonArray { add(JsonPrimitive("play")) }) }
        assertNull(BridgeArgs.validate("media.setActions", ok))
        assertNotNull(BridgeArgs.validate("media.setActions", args("actions" to "play")))
    }
}
