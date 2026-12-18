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
import app.barebone.webview.BareboneRuntimeTheme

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
    evaluateJavascript(themeCssJs(tokens, BareboneRuntimeTheme.version), null)
}

/**
 * Points the page at the current theme.css and sets the theme-color meta. It does not write the stylesheet:
 * `Palette.publish` (config load) is the single writer of `BareboneRuntimeTheme.sheet`.
 *
 * The page's own `<link>` to theme.css (every app template has one) is adopted, so the first call does not fetch
 * it again. After that the URL carries [version] and only changes when the theme did; a repeat call for the same
 * version does nothing. [version] is a counter, not a timestamp, so the WebView's cache is not defeated on each call.
 *
 * DEVICE-UNCHECKED (theme): on a phone, open a local app and count theme.css requests (one per open), then change the
 * accent in Settings and check the open app repaints.
 */
fun themeCssJs(tokens: ColorTokens, version: Int): String {
    // bg is always "#RRGGBB" from toCssHex, so a single-quoted literal is safe.
    val bg = tokens.background.toCssHex()
    val bgLiteral = "'$bg'"
    return """
        (function() {
          var bg = $bgLiteral;
          var v = '$version';
          var href = '/_barebone/v1/theme.css?v=' + v;
          var el = document.getElementById('bb-theme');
          if (!el) {
            el = document.querySelector('link[rel="stylesheet"][href^="/_barebone/v1/theme.css"]');
            if (el) {
              // The page's own link: it fetched the current theme when the document loaded, so adopt it at this version.
              el.id = 'bb-theme';
              el.setAttribute('data-bb-version', v);
            } else {
              el = document.createElement('link');
              el.id = 'bb-theme';
              el.rel = 'stylesheet';
              (document.head || document.documentElement).appendChild(el);
            }
          }
          if (el.getAttribute('data-bb-version') !== v) {
            el.href = href;
            el.setAttribute('data-bb-version', v);
            try { window.dispatchEvent(new Event('barebone:theme')); } catch (e) {}
          }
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
