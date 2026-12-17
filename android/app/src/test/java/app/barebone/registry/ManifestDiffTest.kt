package app.barebone.registry

import app.barebone.TestProviders
import app.barebone.catalog.Capability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ManifestDiffTest {
    init {
        TestProviders.install()
    }

    private fun barebone(vararg ids: String): WebManifest.Barebone =
        WebManifest.parseBareboneText(
            ids.joinToString(",", "{\"capabilities\":[", "]}") { "{\"id\":\"$it\",\"reason\":\"A reason long enough\"}" },
        )!!

    @Test
    fun addedRemovedAndKept() {
        val d = ManifestDiff.capabilities(listOf("contacts.read", "calendar.read"), listOf("calendar.read", "notifications.show"))
        assertEquals(listOf("notifications.show"), d.added)
        assertEquals(listOf("contacts.read"), d.removed)
        assertEquals(listOf("calendar.read"), d.kept)
    }

    @Test
    fun noBareboneMemberBeforeOrAfter() {
        val first = ManifestDiff.capabilities(ManifestDiff.ids(null), ManifestDiff.ids(barebone("contacts.read")))
        assertEquals(listOf("contacts.read"), first.added)
        val gone = ManifestDiff.capabilities(ManifestDiff.ids(barebone("contacts.read")), ManifestDiff.ids(null))
        assertEquals(listOf("contacts.read"), gone.removed)
        val same = ManifestDiff.capabilities(ManifestDiff.ids(barebone("a.b")), ManifestDiff.ids(barebone("a.b")))
        assertTrue(same.added.isEmpty() && same.removed.isEmpty())
    }

    @Test
    fun orderAndRepeatsDoNotCount() {
        val d = ManifestDiff.capabilities(listOf("x", "y", "x"), listOf("y", "x"))
        assertTrue(d.added.isEmpty())
        assertTrue(d.removed.isEmpty())
    }

    @Test
    fun everyWebsiteDeclaresTheWebPlatformPrompts() {
        val (caps, unknown) = ManifestDiff.declared(null)
        assertEquals(ManifestDiff.WEB_PLATFORM, caps)
        assertTrue(unknown.isEmpty())
        assertTrue(Capability.CAMERA in caps && Capability.MICROPHONE in caps && Capability.LOCATION in caps)
    }

    @Test
    fun declaredAddsKnownBareboneCapabilitiesAndReportsUnknownOnes() {
        val (caps, unknown) = ManifestDiff.declared(barebone("contacts.read", "camera", "no.such.capability"))
        assertTrue(Capability.CONTACTS_READ in caps)
        assertEquals(1, caps.count { it == Capability.CAMERA })
        assertEquals(listOf("no.such.capability"), unknown)
    }

    @Test
    fun metaChange() {
        val a = ManifestDiff.Meta("A", "https://e.com/", "https://e.com/", null, null, null, "standalone")
        assertFalse(ManifestDiff.metaChanged(a, a.copy()))
        assertTrue(ManifestDiff.metaChanged(a, a.copy(name = "B")))
    }
}
