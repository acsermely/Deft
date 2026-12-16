package app.deft.bridge

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import app.deft.bridge.net.NetProvider

class NetArgsTest {
    init {
        BridgeModules.install(listOf(NetProvider()))
    }

    @Test
    fun argSchemaRejectsMissingSocketAndOversizeBase64() {
        assertNotNull(BridgeArgs.validate("net.tcpSend", buildJsonObject { put("base64", JsonPrimitive("AA==")) }))
        assertNotNull(
            BridgeArgs.validate(
                "net.tcpSend",
                buildJsonObject {
                    put("socketId", JsonPrimitive("s1"))
                    put("base64", JsonPrimitive("A".repeat(88_001)))
                },
            ),
        )
        assertNull(
            BridgeArgs.validate(
                "net.tcpSend",
                buildJsonObject {
                    put("socketId", JsonPrimitive("s1"))
                    put("base64", JsonPrimitive("AA=="))
                },
            ),
        )
        assertNotNull(BridgeArgs.validate("net.tcpConnect", buildJsonObject { put("host", JsonPrimitive("a")) }))
        assertNull(
            BridgeArgs.validate(
                "net.tcpConnect",
                buildJsonObject {
                    put("host", JsonPrimitive("10.0.0.5"))
                    put("port", JsonPrimitive("80"))
                },
            ),
        )
    }
}
