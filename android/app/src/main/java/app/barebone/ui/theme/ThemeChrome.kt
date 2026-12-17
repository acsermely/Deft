package app.barebone.ui.theme

import android.app.Activity
import android.graphics.drawable.ColorDrawable
import android.webkit.WebView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import app.barebone.config.ColorTokens
import app.barebone.config.BareboneConfig

fun Color.toCssHex(): String = String.format("#%06X", toArgb() and 0xFFFFFF)

fun Activity.applyBareboneChrome(config: BareboneConfig) {
    val bg = config.colors.background.toArgb()
    window.statusBarColor = bg
    window.navigationBarColor = bg
    window.setBackgroundDrawable(ColorDrawable(bg))
    val light = config.colors.mode.equals("light", ignoreCase = true)
    WindowCompat.getInsetsController(window, window.decorView).apply {
        isAppearanceLightStatusBars = light
        isAppearanceLightNavigationBars = light
    }
}

fun WebView.applyBareboneTheme(tokens: ColorTokens) {
    setBackgroundColor(tokens.background.toArgb())
    evaluateJavascript(themeCssJs(tokens), null)
}

/**
 * Reloads /_barebone/v1/theme.css and sets the theme-color meta. It does not write the stylesheet:
 * `Palette.publish` (config load) is the single writer of `BareboneRuntimeTheme.sheet`.
 */
fun themeCssJs(tokens: ColorTokens): String {
    // bg is always "#RRGGBB" from toCssHex, so a single-quoted literal is safe.
    val bg = tokens.background.toCssHex()
    val bgLiteral = "'$bg'"
    return """
        (function() {
          var bg = $bgLiteral;
          var r = Date.now();
          var href = '/_barebone/v1/theme.css?r=' + r;
          var el = document.getElementById('bb-theme');
          if (!el) {
            el = document.createElement('link');
            el.id = 'bb-theme';
            el.rel = 'stylesheet';
            (document.head || document.documentElement).appendChild(el);
          }
          el.href = href;
          try { window.dispatchEvent(new Event('barebone:theme')); } catch (e) {}
          var meta = document.querySelector('meta[name="theme-color"]');
          if (!meta) {
            meta = document.createElement('meta');
            meta.setAttribute('name', 'theme-color');
            (document.head || document.documentElement).appendChild(meta);
          }
          meta.setAttribute('content', bg);
        })();
    """.trimIndent()
}

@Composable
fun ApplyBareboneWindowChrome(config: BareboneConfig) {
    val view = LocalView.current
    SideEffect {
        (view.context as? Activity)?.applyBareboneChrome(config)
    }
}
