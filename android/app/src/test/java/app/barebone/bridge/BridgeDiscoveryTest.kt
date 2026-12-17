package app.barebone.bridge

import app.barebone.TestProviders
import app.barebone.catalog.BridgeCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeDiscoveryTest {
    init {
        TestProviders.install()
    }

    @Test
    fun everyErrorCodeHasOneOfTheNeutralNames() {
        val names = setOf(
            "NotSupportedError", "NotAllowedError", "UnavailableError", "InvalidArgumentError", "AbortError", "OperationError",
        )
        val codes = listOf(
            BridgeErrors.NOT_GRANTED, BridgeErrors.OS_PERMISSION_MISSING, BridgeErrors.ROLE_MISSING, BridgeErrors.INVALID_ARGS,
            BridgeErrors.ORIGIN_MISMATCH, BridgeErrors.UNSUPPORTED, BridgeErrors.CANCELLED, BridgeErrors.BRIDGE_NOT_READY,
            BridgeErrors.IN_USE, BridgeErrors.RATE_LIMITED, BridgeErrors.NETWORK_ERROR, BridgeErrors.NEEDS_FOREGROUND,
            BridgeErrors.UNAVAILABLE, BridgeErrors.FAILED, BridgeErrors.DENIED, "something_new",
        )
        for (c in codes) assertTrue(c, BridgeErrors.nameFor(c) in names)
        assertEquals("NotAllowedError", BridgeErrors.nameFor(BridgeErrors.DENIED))
        assertEquals("AbortError", BridgeErrors.nameFor(BridgeErrors.CANCELLED))
        assertEquals("UnavailableError", BridgeOutcome.Err(BridgeErrors.UNAVAILABLE, "off").name)
        assertEquals("OperationError", BridgeErrors.nameFor("something_new"))
    }

    @Test
    fun grantStatesFollowTheGates() {
        val gates = GrantedPrefixes.Gates(granted = setOf("a"), askable = setOf("a", "b"), declared = setOf("a", "b", "c"))
        assertEquals("granted", BareboneJsBridge.grantState("a", gates.granted, gates))
        assertEquals("prompt", BareboneJsBridge.grantState("b", gates.granted, gates))
        assertEquals("denied", BareboneJsBridge.grantState("c", gates.granted, gates))
        assertEquals("undeclared", BareboneJsBridge.grantState("d", gates.granted, gates))
        assertEquals("denied", BareboneJsBridge.grantState("b", gates.granted, null))
    }

    @Test
    fun undecidedDeclaredCapabilityIsPromptNotGranted() {
        val declared = listOf(app.barebone.catalog.Capability.LOCATION, app.barebone.catalog.Capability.ALARMS)
        val rows = listOf(app.barebone.data.GrantEntity("w", "alarms", app.barebone.catalog.GrantLevel.WHILE_USING.name))
        val gates = GrantedPrefixes.gatesOf(declared, rows)
        assertTrue("location" in gates.granted) // the page may call it; BridgeService asks
        assertEquals("prompt", BareboneJsBridge.grantState("location", gates.granted, gates))
        assertEquals("granted", BareboneJsBridge.grantState("alarms", gates.granted, gates))
    }

    @Test
    fun backgroundPagesReportOnlyHeldCapabilitiesAsGranted() {
        val declared = listOf(app.barebone.catalog.Capability.LOCATION, app.barebone.catalog.Capability.ALARMS)
        val rows = listOf(app.barebone.data.GrantEntity("w", "alarms", app.barebone.catalog.GrantLevel.WHILE_USING.name))
        val gates = GrantedPrefixes.gatesOf(declared, rows)
        // Undecided: a background page never asks, so it is not granted and not prompt.
        assertEquals("denied", BareboneJsBridge.grantState("location", gates.granted, gates, background = true))
        assertEquals("granted", BareboneJsBridge.grantState("alarms", gates.granted, gates, background = true))
        assertEquals("undeclared", BareboneJsBridge.grantState("contacts.read", gates.granted, gates, background = true))
    }

    @Test
    fun buildListsComeFromTheCatalog() {
        assertTrue("contacts.read" in BridgeCatalog.buildCapabilities)
        assertTrue("net.fetch" in BridgeCatalog.buildMethods)
        assertTrue("contacts.list" in BridgeCatalog.buildMethods)
        assertTrue("alarms.fired" in BridgeCatalog.buildEvents)
    }

    @Test
    fun standardWebCapabilitiesAreReportedLikeBridgeOnes() {
        val declared = listOf(app.barebone.catalog.Capability.CAMERA, app.barebone.catalog.Capability.MICROPHONE, app.barebone.catalog.Capability.ALARMS)
        val rows = listOf(app.barebone.data.GrantEntity("w", "camera", app.barebone.catalog.GrantLevel.WHILE_USING.name))
        val gates = GrantedPrefixes.gatesOf(declared, rows)
        assertEquals("granted", BareboneJsBridge.grantState("camera", gates.granted, gates))
        assertEquals("prompt", BareboneJsBridge.grantState("microphone", gates.granted, gates))
        assertEquals("denied", BareboneJsBridge.grantState("microphone", gates.granted, gates, background = true))
        assertEquals("undeclared", BareboneJsBridge.grantState("contacts.read", gates.granted, gates))
    }
}
