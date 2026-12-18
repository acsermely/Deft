package app.barebone.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppsSpecTest {
    @Test
    fun packageNamesAreDottedAndBounded() {
        assertTrue(AppsSpec.validPackage("com.example.app"))
        assertTrue(AppsSpec.validPackage("org.signal.app_2"))
        assertFalse(AppsSpec.validPackage("nodots"))
        assertFalse(AppsSpec.validPackage("com..example"))
        assertFalse(AppsSpec.validPackage("1com.example"))
        assertFalse(AppsSpec.validPackage("com.example/Main"))
        assertFalse(AppsSpec.validPackage(""))
        assertFalse(AppsSpec.validPackage(null))
        assertFalse(AppsSpec.validPackage("a." + "b".repeat(254)))
    }

    // A plain stand-in for canonicalOrigin (which needs android.net.Uri).
    private fun canon(url: String): String {
        val m = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*)://([^/:?#]+)(?::(\\d+))?").find(url) ?: return ""
        val scheme = m.groupValues[1].lowercase()
        val port = m.groupValues[3]
        val keep = port.isNotEmpty() && !(scheme == "https" && port == "443")
        return "$scheme://${m.groupValues[2].lowercase()}" + if (keep) ":$port" else ""
    }

    @Test
    fun webInstalledAnswersOnlyForAskedHttpsOrigins() {
        val installed = listOf("https://clock.app.acsermely.hu", "https://notes.app.barebone.internal", "http://10.0.2.2:8787")
        assertEquals(
            listOf("https://Clock.app.acsermely.hu/"),
            AppsSpec.installedOrigins(
                listOf("https://Clock.app.acsermely.hu/", "https://weather.app.acsermely.hu/", "http://10.0.2.2:8787", "nonsense"),
                installed,
                ::canon,
            ),
        )
        assertEquals(listOf("https://clock.app.acsermely.hu"), AppsSpec.installedOrigins(listOf("https://clock.app.acsermely.hu", "https://clock.app.acsermely.hu"), installed, ::canon))
    }
}
