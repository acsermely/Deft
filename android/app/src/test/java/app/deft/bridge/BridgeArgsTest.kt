package app.deft.bridge

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeArgsTest {
    @Test
    fun smsSendRequiresToAndBody() {
        val missing = BridgeArgs.validate("sms.send", buildJsonObject { put("to", JsonPrimitive("+1")) })
        assertNotNull(missing)
        val ok = BridgeArgs.validate(
            "sms.send",
            buildJsonObject {
                put("to", JsonPrimitive("+15551212"))
                put("body", JsonPrimitive("hi"))
            },
        )
        assertNull(ok)
    }

    @Test
    fun bulkListLimitAndOffsetAreBounded() {
        val ok = BridgeArgs.validate(
            "sms.listMessages",
            buildJsonObject {
                put("limit", JsonPrimitive(50_000))
                put("offset", JsonPrimitive(1_000))
            },
        )
        assertNull(ok)
        val tooLong = BridgeArgs.validate(
            "telephony.listCalls",
            buildJsonObject { put("limit", JsonPrimitive("1234567890")) },
        )
        assertNotNull(tooLong)
    }

    @Test
    fun unknownMethodHasNoRequiredFields() {
        assertNull(BridgeArgs.validate("bluetooth.bleState", buildJsonObject {}))
    }

    private fun obj(json: String) = kotlinx.serialization.json.Json.parseToJsonElement(json) as kotlinx.serialization.json.JsonObject

    @Test
    fun unknownArgumentsAreRefusedNamingTheAcceptedOnes() {
        assertEquals(
            "bluetooth.bleWrite has no argument \"response\"; it takes deviceId, service, characteristic, base64, writeType",
            BridgeArgs.validate("bluetooth.bleWrite", obj("""{"deviceId":"A","service":"s","characteristic":"c","base64":"AA==","response":true}""")),
        )
        assertEquals(
            "contacts.list has no argument \"q\"; it takes query, limit",
            BridgeArgs.validate("contacts.list", obj("""{"q":"x"}""")),
        )
        assertEquals("bluetooth.bleScanStop takes no arguments, not \"all\"", BridgeArgs.validate("bluetooth.bleScanStop", obj("""{"all":true}""")))
        assertNull(BridgeArgs.validate("bluetooth.bleScanStart", obj("""{"serviceUuids":["180d"],"options":{"scanMode":"lowLatency"}}""")))
        // The size limits still apply after the key check.
        assertEquals("query exceeds 256 characters", BridgeArgs.validate("contacts.list", obj("""{"query":"${"x".repeat(257)}"}""")))
    }

    @Test
    fun requiredArgumentsComeFromTheCatalogShape() {
        // calendar.listEvents never worked without start and end; the old limits table did not say so.
        assertEquals("missing start", BridgeArgs.validate("calendar.listEvents", obj("""{"end":1}""")))
        assertEquals("missing hold", BridgeArgs.validate("telephony.hold", obj("{}")))
        assertEquals("missing deviceId", BridgeArgs.validate("bluetooth.bleConnect", obj("{}")))
        assertNull(BridgeArgs.validate("files.rename", obj("""{"path":"a.txt","name":"b.txt"}""")))
        assertEquals("missing path", BridgeArgs.validate("files.rename", obj("""{"name":"b.txt"}""")))
        assertNull(BridgeArgs.validate("files.write", obj("""{"path":"a.txt","content":"hi"}""")))
    }

    @Test
    fun everyLimitedArgumentIsAnArgumentOfItsMethod() {
        for (method in BridgeArgs.limitedMethods()) {
            val shape = app.deft.catalog.BridgeShapes.methods[method]
            assertNotNull("$method has limits but no shape in bridge-catalog.json", shape)
            val limits = BridgeArgs.limitsFor(method)!!
            for (key in limits.stringMax.keys + limits.arrayMax.keys) {
                assertTrue("$method limits $key, which is not one of its arguments ${shape!!.args}", key in shape.args)
            }
        }
    }
}
