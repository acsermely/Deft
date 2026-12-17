package app.barebone.bridge

import app.barebone.TestProviders
import app.barebone.catalog.BridgeCatalog
import app.barebone.catalog.Capability
import app.barebone.data.GrantEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BareboneJsBridgeAskableTest {
    init {
        TestProviders.install()
    }

    private val app = "app-1"
    private val special = Capability.APPS_LIST
    private val methods = BridgeCatalog.methodsFor(special).toSet()

    private fun gates(byUser: Boolean) = GrantedPrefixes.gatesOf(
        listOf(special),
        listOf(GrantEntity(app, special.id, "DENIED", deniedByUser = byUser)),
    )

    private fun names(ids: Collection<String>) = BareboneJsBridge.methodsJson(ids).map { it.toString().trim('"') }.toSet()

    @Test
    fun undecidedSpecialIsAskableButNotGranted() {
        val g = gates(byUser = false)
        // allowed (granted now) stays strict: the default-denied grant is not in it.
        assertFalse(special.id in g.granted)
        assertTrue(methods.isNotEmpty())
        assertFalse(names(g.granted).any { it in methods })
        // askable carries the method, so the shim lets the call reach native code, which asks.
        assertTrue(methods.all { it in names(BareboneJsBridge.askableFor(false, g)) })
    }

    @Test
    fun backgroundRunGetsNoAskableMethods() {
        assertEquals(emptySet<String>(), BareboneJsBridge.askableFor(true, gates(byUser = false)))
    }

    @Test
    fun foregroundWithoutGatesSendsNothing() {
        assertEquals(emptySet<String>(), BareboneJsBridge.askableFor(false, null))
    }

    @Test
    fun userDeniedIsNotAskable() {
        assertEquals(emptySet<String>(), BareboneJsBridge.askableFor(false, gates(byUser = true)))
    }

    @Test
    fun methodsJsonExpandsCapabilitiesToMethodNames() {
        assertEquals(methods, names(setOf(special.id)))
    }
}
