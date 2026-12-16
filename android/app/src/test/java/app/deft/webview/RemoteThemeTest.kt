package app.deft.webview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteThemeTest {
    @Test
    fun onlyDeftVariablesOnTheRoot() {
        val css = RemoteTheme.css(
            listOf(
                "--deft-accent" to "oklch(0.6 0.15 250)",
                "--deft-bg" to "#101010",
                "color" to "red",
                "--deft-evil" to "red;}body{display:none",
                "--deft-x" to "</style><script>",
            ),
        )
        assertEquals(":root{--deft-accent:oklch(0.6 0.15 250);--deft-bg:#101010;}", css)
    }

    @Test
    fun scriptNeverClosesItsOwnScriptElement() {
        val js = RemoteTheme.js(listOf("--deft-bg" to "#101010"))
        assertTrue(js.contains(RemoteTheme.STYLE_ID))
        assertFalse(js.contains("</"))
        assertEquals("\"a\\u003c/script>\\\"\"", RemoteTheme.quote("a</script>\""))
    }
}
