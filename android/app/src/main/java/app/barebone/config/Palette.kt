package app.barebone.config

import android.content.Context
import android.os.Build
import androidx.compose.ui.graphics.Color
import app.barebone.device.DeviceTier
import app.barebone.ui.theme.BareboneTokens
import app.barebone.ui.theme.Neutrals
import app.barebone.ui.theme.Oklch
import app.barebone.ui.theme.OklchMath
import app.barebone.webview.BareboneRuntimeTheme
import kotlin.math.abs

/**
 * Accent x appearance (proposal 3.1, 3.2, 8.1). [resolve] turns the user's [ThemeSettings] into an
 * accent with a contrast-checked on-accent colour, and [css] writes theme.css: the accent, the
 * appearance neutrals and status colours.
 */
object Palette {
    const val MIN_ON_ACCENT_CONTRAST = 4.5
    private const val ERROR_HUE_GAP = 30.0

    /** The resolved theme. [effective] is light or dark, with auto resolved from the system. */
    data class Resolved(
        val settings: ThemeSettings,
        val effective: String,
        val accent: Oklch,
        val onAccent: Oklch,
        val tier: DeviceTier = DeviceTier.MID,
    ) {
        /** Opaque material (8.4): low tier, or the user's Reduce transparency switch. */
        val opaqueMaterial: Boolean get() = tier == DeviceTier.LOW || settings.reduceTransparency
    }

    /**
     * [wallpaper] is the Material You accent (hex) when accent is `wallpaper`; null falls back to the default accent.
     * [systemDark] decides auto.
     */
    fun resolve(settings: ThemeSettings, wallpaper: String?, systemDark: Boolean, tier: DeviceTier = DeviceTier.MID): Resolved {
        val source = if (settings.accent == ThemeSettings.WALLPAPER) {
            wallpaper?.let { OklchMath.parse(it) } ?: BareboneTokens.defaultAccent
        } else {
            OklchMath.parse(settings.accent) ?: BareboneTokens.defaultAccent
        }
        val (accent, onAccent) = fitAccent(source.copy(alpha = 1.0))
        val effective = when (settings.appearance) {
            "light", "dark" -> settings.appearance
            else -> if (systemDark) "dark" else "light"
        }
        return Resolved(settings, effective, accent, onAccent, tier)
    }

    /**
     * Picks white or black for the text on the accent, then nudges the accent lightness until the
     * pair reaches 4.5:1. Returns the adjusted accent and its on-accent colour.
     */
    fun fitAccent(accent: Oklch): Pair<Oklch, Oklch> {
        var current = accent
        repeat(100) {
            val on = pickOn(current)
            if (OklchMath.contrast(on.toArgb(), current.toArgb()) >= MIN_ON_ACCENT_CONTRAST) return current to on
            val step = if (on.l > 0.5) -0.01 else 0.01  // white text needs a darker accent, black text a lighter one
            current = current.copy(l = (current.l + step).coerceIn(0.0, 1.0))
        }
        return current to pickOn(current)
    }

    private fun pickOn(accent: Oklch): Oklch {
        val a = accent.toArgb()
        return if (OklchMath.contrast(Oklch.WHITE.toArgb(), a) >= OklchMath.contrast(Oklch.BLACK.toArgb(), a)) Oklch.WHITE else Oklch.BLACK
    }

    /**
     * Status red/orange must not read as the accent. If the error hue is within 30 degrees of the
     * accent hue it moves to 30 degrees away on the same side.
     */
    fun shiftedError(error: Oklch, accentHue: Double): Oklch {
        var d = (error.h - accentHue) % 360
        if (d > 180) d -= 360
        if (d < -180) d += 360
        if (abs(d) >= ERROR_HUE_GAP) return error
        val shifted = accentHue + if (d >= 0) ERROR_HUE_GAP else -ERROR_HUE_GAP
        return error.copy(h = ((shifted % 360) + 360) % 360)
    }

    /** The theme.css the launcher publishes. Appearance pairs use light-dark() when appearance is auto. */
    fun css(r: Resolved): String {
        val appearance = r.settings.appearance
        // auto always declares both schemes so light-dark() follows the OS in the WebView between reloads.
        val scheme = when {
            appearance == "auto" -> "light dark"
            r.effective == "light" -> "light"
            else -> "dark"
        }
        val body = (varLines(r, auto = appearance == "auto") + listOf(
            "--bb-border: 1px;",
            "--bb-density: 1;",
            "--bb-radius-box: var(--bb-radius-lg);",
            "--bb-radius-field: var(--bb-radius-md);",
            "--bb-radius-selector: 999px;",
        )).joinToString("\n") { "    $it" }
        return """
            @layer bb.theme {
              :root, [data-theme] {
                color-scheme: $scheme;
            $body
              }
              [data-theme="light"] { color-scheme: light; }
              [data-theme="dark"] { color-scheme: dark; }
            }
        """.trimIndent() + "\n"
    }

    /**
     * The `--bb-*` colour variables alone, for a website on its own origin: name to value, resolved for the current
     * appearance (no light-dark(), since the site's color-scheme is its own), and nothing that refers to
     * `/_barebone/v1/` tokens the site does not load.
     */
    fun vars(r: Resolved): List<Pair<String, String>> =
        varLines(r, auto = false).map { line ->
            line.substringBefore(':').trim() to line.substringAfter(':').trim().removeSuffix(";").trim()
        }

    private fun varLines(r: Resolved, auto: Boolean): List<String> {
        val appearance = r.settings.appearance
        fun neutral(pick: (Neutrals) -> Long): String = if (auto) {
            "light-dark(${hex(pick(BareboneTokens.appearanceLight))}, ${hex(pick(BareboneTokens.appearanceDark))})"
        } else {
            hex(pick(BareboneTokens.appearance(r.effective)))
        }
        fun status(pick: (Neutrals) -> Oklch): String {
            fun shifted(n: Neutrals) = shiftedError(pick(n), r.accent.h).css()
            return if (auto) {
                "light-dark(${shifted(BareboneTokens.appearanceLight)}, ${shifted(BareboneTokens.appearanceDark)})"
            } else {
                shifted(BareboneTokens.appearance(r.effective))
            }
        }
        return listOf(
            "--bb-appearance: $appearance;",
            "--bb-accent: ${r.accent.css()};",
            "--bb-on-accent: ${r.onAccent.css()};",
            "--bb-bg: ${neutral { it.bg }};",
            "--bb-bg-grouped: ${neutral { it.bgGrouped }};",
            "--bb-bg-elevated: ${neutral { it.bgElevated }};",
            "--bb-label: ${neutral { it.label }};",
            "--bb-label-2: ${neutral { it.label2 }};",
            "--bb-label-3: ${neutral { it.label3 }};",
            "--bb-label-4: ${neutral { it.label4 }};",
            "--bb-fill: ${neutral { it.fill }};",
            "--bb-fill-2: ${neutral { it.fill2 }};",
            "--bb-fill-3: ${neutral { it.fill3 }};",
            "--bb-fill-4: ${neutral { it.fill4 }};",
            "--bb-separator: ${neutral { it.separator }};",
            "--bb-error: ${status { it.error }};",
            "--bb-warning: ${status { it.warning }};",
            "--bb-success: ${status { it.success }};",
            "--bb-info: ${neutral { it.info }};",
            "--bb-tier: ${r.tier.cssName};",
        ) + materialLines(r)
    }

    /**
     * Glass material (3.3, 8.4). Mid and high tier blur; low tier or Reduce transparency is opaque at 92%
     * with no blur. Apps never branch on the tier.
     */
    private fun materialLines(r: Resolved): List<String> {
        val alpha = if (r.opaqueMaterial) BareboneTokens.barAlphaReduced else BareboneTokens.barAlpha
        val pct = Math.round(alpha * 100)
        val blur = if (r.opaqueMaterial) "none" else "blur(${BareboneTokens.blurDp.toInt()}px) saturate(${BareboneTokens.blurSaturate})"
        return listOf(
            "--bb-material-bar: color-mix(in oklch, var(--bb-bg-elevated) $pct%, transparent);",
            "--bb-material-blur: $blur;",
        )
    }

    /** Compose colours for the resolved theme. Muted text is the label-2 alpha composited over the background. */
    fun colors(r: Resolved): ColorTokens {
        val n = BareboneTokens.appearance(r.effective)
        return ColorTokens(
            mode = if (r.effective == "light") "light" else "dark",
            background = Color(n.bg),
            surface = Color(n.bgGrouped),
            foreground = Color(n.label),
            muted = Color(OklchMath.composite(n.label2, n.bg)),
            accent = Color(r.accent.toArgb()),
            red = Color(shiftedError(n.error, r.accent.h).toArgb()),
        )
    }

    fun publish(r: Resolved) {
        BareboneRuntimeTheme.sheet = css(r)
        BareboneRuntimeTheme.vars = vars(r)
    }

    /** The Material You accent from the wallpaper (Android 12+), as hex; null when unavailable. */
    fun wallpaperAccent(context: Context, dark: Boolean): String? {
        if (Build.VERSION.SDK_INT < 31) return null
        val id = context.resources.getIdentifier(
            if (dark) "system_accent1_200" else "system_accent1_600",
            "color",
            "android",
        )
        if (id == 0) return null
        return String.format("#%06X", context.getColor(id) and 0xFFFFFF)
    }

    /** #RRGGBBAA (or #RRGGBB when opaque) from an ARGB long. */
    fun hex(argb: Long): String {
        val a = (argb shr 24) and 0xFF
        val rgb = argb and 0xFFFFFF
        return if (a == 0xFFL) String.format("#%06X", rgb) else String.format("#%06X%02X", rgb, a)
    }
}
