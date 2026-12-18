package app.barebone.ui.theme

import app.barebone.config.Palette
import app.barebone.config.ThemeSettings
import app.barebone.webview.BareboneRuntimeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeCssTest {
    private val resolved = Palette.resolve(ThemeSettings(BareboneTokens.DEFAULT_ACCENT, "dark"), null, true)

    @Test
    fun chromeInjectionDoesNotOverwriteThemeSheet() {
        Palette.publish(resolved)
        val published = BareboneRuntimeTheme.css()
        themeCssJs(Palette.colors(resolved), BareboneRuntimeTheme.version)
        assertEquals(published, BareboneRuntimeTheme.css())
    }

    @Test
    fun versionMovesOnlyWhenThePaletteChanges() {
        Palette.publish(resolved)
        val before = BareboneRuntimeTheme.version
        Palette.publish(resolved)
        assertEquals(before, BareboneRuntimeTheme.version)
        val other = Palette.resolve(ThemeSettings("oklch(0.6 0.2 250)", "dark"), null, true)
        Palette.publish(other)
        assertEquals(before + 1, BareboneRuntimeTheme.version)
    }

    @Test
    fun injectedScriptUsesTheVersionNotATimestamp() {
        val js = themeCssJs(Palette.colors(resolved), 7)
        assertTrue(js.contains("var v = '7';"))
        assertTrue(!js.contains("Date.now"))
    }

    @Test
    fun publishedSheetIsTheAccentAndAppearanceCss() {
        Palette.publish(resolved)
        assertEquals(Palette.css(resolved), BareboneRuntimeTheme.css())
        assertTrue(BareboneRuntimeTheme.css().contains("--bb-radius-box: var(--bb-radius-lg);"))
    }
}
