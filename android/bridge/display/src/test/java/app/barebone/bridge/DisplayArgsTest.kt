package app.barebone.bridge

import app.barebone.bridge.BridgeModules
import app.barebone.bridge.display.DisplayProvider

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DisplayArgsTest {
    init {
        BridgeModules.install(listOf(DisplayProvider()))
    }

    @Test
    fun secureAndHideOverlaysRequireOn() {
        assertNotNull(BridgeArgs.validate("android.display.secure", buildJsonObject {}))
        assertNotNull(BridgeArgs.validate("android.display.hideOverlays", buildJsonObject {}))
        assertNull(BridgeArgs.validate("android.display.secure", buildJsonObject { put("on", JsonPrimitive("true")) }))
        assertNull(BridgeArgs.validate("android.display.hideOverlays", buildJsonObject { put("on", JsonPrimitive("false")) }))
    }

    @Test
    fun onIsLengthLimited() {
        assertNotNull(BridgeArgs.validate("android.display.secure", buildJsonObject { put("on", JsonPrimitive("x".repeat(9))) }))
    }
}
