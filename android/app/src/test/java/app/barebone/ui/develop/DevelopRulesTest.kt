package app.barebone.ui.develop

import app.barebone.TestProviders
import app.barebone.registry.InstallGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The launcher's own rules behind `develop.*`: the install gate, the file rules and the capability list the Apply screen shows. */
class DevelopRulesTest {
    init {
        TestProviders.install()
    }

    private fun manifest(caps: String) =
        """{"barebone":1,"id":"notes","name":"Notes","version":"1.0.0","start_url":"./index.html","capabilities":[$caps]}"""

    private val camera = """{"id":"camera","reason":"Take photos of receipts"}"""

    @Test fun theInstallGateStillRefusesACapabilityThisBuildLacks() {
        DevelopRules.checkManifest(manifest(camera), "x")
        try {
            DevelopRules.checkManifest(manifest("""{"id":"teleport.now","reason":"Beam things around"}"""), "x")
            fail("expected a refusal")
        } catch (e: InstallGate.InstallRefusedException) {
            assertEquals(listOf("teleport.now"), e.ids)
        }
    }

    @Test fun theManifestParserStillRuns() {
        for (bad in listOf("not json", "[]", manifest("""{"id":"camera","reason":"short"}"""))) {
            try {
                DevelopRules.checkManifest(bad, "x")
                fail("expected invalid_args for $bad")
            } catch (_: IllegalArgumentException) {
            } catch (e: IllegalStateException) {
                fail("not an argument error: ${e.message}")
            }
        }
    }

    @Test fun capabilitiesAndNameComeFromTheStagedManifest() {
        assertEquals(listOf("camera"), DevelopRules.declaredCapabilities(manifest(camera)))
        assertEquals(emptyList<String>(), DevelopRules.declaredCapabilities("nonsense"))
        assertEquals("Notes", DevelopRules.manifestName(manifest(camera)))
        assertNull(DevelopRules.manifestName("nonsense"))
    }

    @Test fun fileRulesAreTheLaunchersOwn() {
        DevelopRules.checkPath("js/app.js")
        for (bad in listOf("Js/App.js", "_barebone/v1/x.js", "a.exe", "a b.js", ".env")) {
            try {
                DevelopRules.checkPath(bad)
                fail("expected a refusal of $bad")
            } catch (_: IllegalArgumentException) {
            }
        }
        try {
            DevelopRules.checkSize("big.js", 600L * 1024)
            fail("over the text cap")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("exceeds"))
        }
        DevelopRules.checkSize("ok.js", 1024)
    }
}
