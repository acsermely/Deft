package app.barebone.bridge

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import app.barebone.bridge.net.NetProvider

class NetArgsTest {
    init {
        BridgeModules.install(listOf(NetProvider()))
    }

    @Test
    fun argSchemaRejectsMissingSocketAndOversizeData() {
        assertNotNull(BridgeArgs.validate("net.tcpSend", buildJsonObject { put("data", BridgeBytes.wrap("AA==")) }))
        assertNotNull(
            BridgeArgs.validate(
                "net.tcpSend",
                buildJsonObject {
                    put("socketId", JsonPrimitive("s1"))
                    put("data", BridgeBytes.wrap("A".repeat(88_001)))
                },
            ),
        )
        assertNull(
            BridgeArgs.validate(
                "net.tcpSend",
                buildJsonObject {
                    put("socketId", JsonPrimitive("s1"))
                    put("data", BridgeBytes.wrap("AA=="))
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
