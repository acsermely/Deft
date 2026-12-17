package app.barebone.webview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteThemeTest {
    @Test
    fun onlyBareboneVariablesOnTheRoot() {
        val css = RemoteTheme.css(
            listOf(
                "--bb-accent" to "oklch(0.6 0.15 250)",
                "--bb-bg" to "#101010",
                "color" to "red",
                "--bb-evil" to "red;}body{display:none",
                "--bb-x" to "</style><script>",
            ),
        )
        assertEquals(":root{--bb-accent:oklch(0.6 0.15 250);--bb-bg:#101010;}", css)
    }

    @Test
    fun scriptNeverClosesItsOwnScriptElement() {
        val js = RemoteTheme.js(listOf("--bb-bg" to "#101010"))
        assertTrue(js.contains(RemoteTheme.STYLE_ID))
        assertFalse(js.contains("</"))
        assertEquals("\"a\\u003c/script>\\\"\"", RemoteTheme.quote("a</script>\""))
    }
}
