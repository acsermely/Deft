package app.barebone.bridge

import app.barebone.TestProviders
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The parts of BridgeArgsTest about capabilities only the full build has. */
class BridgeArgsFullTest {
    init {
        TestProviders.install()
    }

    private fun obj(json: String) = kotlinx.serialization.json.Json.parseToJsonElement(json) as kotlinx.serialization.json.JsonObject

    @Test
    fun smsSendRequiresToAndBody() {
        val missing = BridgeArgs.validate("android.sms.send", buildJsonObject { put("to", JsonPrimitive("+1")) })
        assertNotNull(missing)
        val ok = BridgeArgs.validate(
            "android.sms.send",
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
            "android.sms.listMessages",
            buildJsonObject {
                put("limit", JsonPrimitive(50_000))
                put("offset", JsonPrimitive(1_000))
            },
        )
        assertNull(ok)
        val tooLong = BridgeArgs.validate(
            "android.calllog.list",
            buildJsonObject { put("limit", JsonPrimitive("1234567890")) },
        )
        assertNotNull(tooLong)
    }
}
