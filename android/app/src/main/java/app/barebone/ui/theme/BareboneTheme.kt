package app.barebone.ui.theme

import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.barebone.config.Palette

/**
 * The accent and its on-accent text (8.1). Only the primary button, the tab-bar dot, badges and live signals
 * use these. Everything else in Material takes neutrals from [MaterialTheme.colorScheme].
 */
data class BareboneColors(val accent: Color, val onAccent: Color)

private val LocalFlColors = staticCompositionLocalOf { BareboneColors(Color(BareboneTokens.defaultAccent.toArgb()), Color.White) }

/** Motion specs from the style tokens (3.6). Use as `animateFloatAsState(animationSpec = BareboneMotion.snappy())`. */
object BareboneMotion {
    fun <T> snappy(): SpringSpec<T> = spring(BareboneTokens.springSnappy.dampingRatio, BareboneTokens.springSnappy.stiffness)
    fun <T> smooth(): SpringSpec<T> = spring(BareboneTokens.springSmooth.dampingRatio, BareboneTokens.springSmooth.stiffness)
    fun <T> bouncy(): SpringSpec<T> = spring(BareboneTokens.springBouncy.dampingRatio, BareboneTokens.springBouncy.stiffness)
}

/**
 * Hybrid style (8.1), one theme for every Compose screen: `BareboneTheme(accent, appearance)`.
 * [appearance] is light or dark (auto is resolved by the caller). [typeScale] is the user's shell scale.
 *
 * ColorScheme: primary is the label colour, so stock switches, sliders and text buttons come out neutral.
 * Accent is read with `BareboneTheme.colors.accent`.
 */
@Composable
fun BareboneTheme(
    accent: Oklch,
    appearance: String,
    typeScale: Float = 1f,
    content: @Composable () -> Unit,
) {
    val fitted = remember(accent) { Palette.fitAccent(accent) }
    val accentOklch = fitted.first
    val n = BareboneTokens.appearance(appearance)
    val light = appearance == "light"
    val error = Color(Palette.shiftedError(n.error, accentOklch.h).toArgb())
    val label = Color(n.label)
    val label2 = Color(n.label2)
    val bg = Color(n.bg)
    val scheme: ColorScheme = if (light) {
        lightColorScheme(
            primary = label, onPrimary = bg,
            primaryContainer = Color(n.fill2), onPrimaryContainer = label,
            secondary = label2, onSecondary = bg,
            secondaryContainer = Color(n.fill), onSecondaryContainer = label,
            tertiary = label2, onTertiary = bg,
            background = bg, onBackground = label,
            surface = Color(n.bgGrouped), onSurface = label,
            surfaceVariant = Color(n.fill), onSurfaceVariant = label2,
            outline = Color(n.label3), outlineVariant = Color(n.separator),
            error = error, onError = bg,
        )
    } else {
        darkColorScheme(
            primary = label, onPrimary = bg,
            primaryContainer = Color(n.fill2), onPrimaryContainer = label,
            secondary = label2, onSecondary = bg,
            secondaryContainer = Color(n.fill), onSecondaryContainer = label,
            tertiary = label2, onTertiary = bg,
            background = bg, onBackground = label,
            surface = Color(n.bgGrouped), onSurface = label,
            surfaceVariant = Color(n.fill), onSurfaceVariant = label2,
            outline = Color(n.label3), outlineVariant = Color(n.separator),
            error = error, onError = bg,
        )
    }
    val bareboneColors = BareboneColors(accent = Color(accentOklch.toArgb()), onAccent = Color(fitted.second.toArgb()))
    CompositionLocalProvider(LocalFlColors provides bareboneColors) {
        MaterialTheme(colorScheme = scheme, typography = bareboneTypography(typeScale), shapes = bareboneShapes()) {
            content()
        }
    }
}

/** `BareboneTheme.colors.accent` and `BareboneTheme.colors.onAccent` for the current [BareboneTheme] composable. */
object BareboneTheme {
    val colors: BareboneColors
        @Composable get() = LocalFlColors.current
}

/** Shapes from the radius tokens. Squircle and capsule shapes are a component concern, not Material's. */
fun bareboneShapes(): Shapes = Shapes(
    extraSmall = RoundedCornerShape(BareboneTokens.radiusXs.dp),
    small = RoundedCornerShape(BareboneTokens.radiusSm.dp),
    medium = RoundedCornerShape(BareboneTokens.radiusMd.dp),
    large = RoundedCornerShape(BareboneTokens.radiusLg.dp),
    extraLarge = RoundedCornerShape(BareboneTokens.radiusXl.dp),
)

/**
 * Material text styles from the type scale. Display steps map onto the Material roles that fit them best.
 * labelMono has no Material role, so it is applied at call sites with `BareboneTypeStyles.labelMono`.
 */
fun bareboneTypography(scale: Float = 1f): Typography {
    fun style(step: TypeStep, family: FontFamily = BareboneFonts.text) = TextStyle(
        fontFamily = family,
        fontSize = (step.sizeSp * scale).sp,
        lineHeight = (step.leadingSp * scale).sp,
        fontWeight = FontWeight(step.weight),
        letterSpacing = step.trackingSp.sp,
    )
    return Typography(
        displayLarge = style(BareboneTokens.largeTitle),
        displayMedium = style(BareboneTokens.title1),
        displaySmall = style(BareboneTokens.title2),
        headlineLarge = style(BareboneTokens.title2),
        headlineMedium = style(BareboneTokens.title3),
        headlineSmall = style(BareboneTokens.headline),
        titleLarge = style(BareboneTokens.title2),
        titleMedium = style(BareboneTokens.headline),
        titleSmall = style(BareboneTokens.subhead),
        bodyLarge = style(BareboneTokens.body),
        bodyMedium = style(BareboneTokens.subhead),
        bodySmall = style(BareboneTokens.footnote),
        labelLarge = style(BareboneTokens.subhead),
        labelMedium = style(BareboneTokens.caption),
        labelSmall = style(BareboneTokens.labelMono, BareboneFonts.mono),
    )
}

/** Styles with no Material role: the labelMono micro-label and the Doto numeral. */
object BareboneTypeStyles {
    val labelMono: TextStyle
        get() = TextStyle(
            fontFamily = BareboneFonts.mono,
            fontSize = BareboneTokens.labelMono.sizeSp.sp,
            lineHeight = BareboneTokens.labelMono.leadingSp.sp,
            fontWeight = FontWeight(BareboneTokens.labelMono.weight),
            letterSpacing = BareboneTokens.labelMono.trackingSp.sp,
        )
}
