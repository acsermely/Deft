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
        themeCssJs(Palette.colors(resolved))
        assertEquals(published, BareboneRuntimeTheme.css())
    }

    @Test
    fun publishedSheetIsTheAccentAndAppearanceCss() {
        Palette.publish(resolved)
        assertEquals(Palette.css(resolved), BareboneRuntimeTheme.css())
        assertTrue(BareboneRuntimeTheme.css().contains("--bb-radius-box: var(--bb-radius-lg);"))
    }
}
