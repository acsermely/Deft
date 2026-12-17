package app.barebone.bridge

import app.barebone.catalog.BridgeCatalog
import app.barebone.catalog.Capability
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationSpecTest {
    init {
        BridgeModules.install(listOf(app.barebone.bridge.location.LocationProvider()))
    }

    private fun obj(json: String): JsonObject = BridgeJson.parseToJsonElement(json).jsonObject

    private fun <T> ok(p: LocationSpec.Parsed<T>): T {
        assertTrue("expected Ok, got $p", p is LocationSpec.Parsed.Ok)
        return (p as LocationSpec.Parsed.Ok).value
    }

    private fun bad(p: LocationSpec.Parsed<*>) {
        assertTrue("expected Bad, got $p", p is LocationSpec.Parsed.Bad)
    }

    @Test
    fun watchAcceptsTenSecondsAndUp() {
        assertEquals(LocationSpec.Watch(10_000, 0f), ok(LocationSpec.parseWatch(obj("""{"intervalMs":10000}"""))))
        assertEquals(LocationSpec.Watch(60_000, 25f), ok(LocationSpec.parseWatch(obj("""{"intervalMs":60000,"minDistanceM":25}"""))))
        assertEquals(LocationSpec.Watch(3_600_000, 0f), ok(LocationSpec.parseWatch(obj("""{"intervalMs":3600000}"""))))
    }

    @Test
    fun watchRejectsShortIntervalsStringsAndBadDistances() {
        for (json in listOf(
            """{}""",
            """{"intervalMs":9999}""",
            """{"intervalMs":3600001}""",
            """{"intervalMs":"10000"}""",
            """{"intervalMs":10000,"minDistanceM":-1}""",
            """{"intervalMs":10000,"minDistanceM":100001}""",
            """{"intervalMs":10000,"minDistanceM":"5"}""",
        )) {
            bad(LocationSpec.parseWatch(obj(json)))
        }
    }

    @Test
    fun payloadsHaveTheDocumentedShape() {
        val fix = LocationSpec.Fix(47.5, 19.0, 4.5f, null, 2.5f, null, 1_700_000_000_000, "gps")
        val p = BridgeJson.parseToJsonElement(LocationSpec.fixPayload("w1", fix)).jsonObject
        assertEquals(setOf("watchId", "lat", "lng", "accuracy", "speed", "time", "provider"), p.keys)
        assertEquals("w1", p["watchId"]!!.jsonPrimitive.content)
        assertEquals("gps", p["provider"]!!.jsonPrimitive.content)
        val noAcc = BridgeJson.parseToJsonElement(LocationSpec.fixPayload("w1", fix.copy(accuracy = null))).jsonObject
        assertEquals("null", noAcc["accuracy"].toString())
    }

    @Test
    fun networkFixesOnlyWhileGpsIsSilent() {
        assertTrue(LocationSpec.acceptFix("gps", now = 100, lastGpsAt = 90, intervalMs = 10_000))
        assertTrue(LocationSpec.acceptFix("network", now = 100, lastGpsAt = 0, intervalMs = 10_000))
        assertFalse(LocationSpec.acceptFix("network", now = 15_000, lastGpsAt = 1_000, intervalMs = 10_000))
        assertTrue(LocationSpec.acceptFix("network", now = 21_000, lastGpsAt = 1_000, intervalMs = 10_000))
    }

    @Test
    fun methodsBelongToLocationAndArgsAreBounded() {
        for (m in listOf("location.watchBackground", "location.watchStop")) {
            assertEquals(m, Capability.LOCATION, BridgeCatalog.capabilityFor(m))
        }
        assertEquals(setOf(Capability.LOCATION), BridgeCatalog.capabilitiesForEvent("location.fix"))
        // Geofences are `location.background`.
        val background = Capability.LOCATION_BACKGROUND
        assertEquals(background, Capability.fromId("location.background"))
        for (m in listOf("location.geofenceAdd", "location.geofenceRemove", "location.geofenceList")) {
            assertEquals(m, background, BridgeCatalog.capabilityFor(m))
        }
        assertNotNull(BridgeArgs.validate("location.watchBackground", obj("""{}""")))
        assertNull(BridgeArgs.validate("location.watchBackground", obj("""{"intervalMs":10000}""")))
    }

    @Test
    fun aWatchNeedsARunningLocationForegroundSession() {
        assertNull(LocationSpec.sessionError(running = true, isLocationType = true))
        // No session, a session Android has not accepted yet, or one of another type.
        assertEquals(LocationSpec.NO_FGS, LocationSpec.sessionError(running = false, isLocationType = false))
        assertEquals(LocationSpec.NO_FGS, LocationSpec.sessionError(running = false, isLocationType = true))
        assertEquals(LocationSpec.NO_FGS, LocationSpec.sessionError(running = true, isLocationType = false))
        assertTrue("foreground.start type location" in LocationSpec.NO_FGS)
    }
}
