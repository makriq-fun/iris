package com.makriq.iris.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Semantic status colors that remain legible and harmonized in both themes,
 * even when Android 12+ dynamic color overrides the main M3 palette.
 */
@Immutable
data class IrisSemanticColors(
    val online: Color,
    val onOnline: Color,
    val onlineContainer: Color,
    val onOnlineContainer: Color,
    val live: Color,
    val onLive: Color,
    val liveContainer: Color,
    val onLiveContainer: Color,
    val warning: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
)

val LightSemanticColors = IrisSemanticColors(
    online = Color(0xFF0E7A5F),
    onOnline = Color(0xFFFFFFFF),
    onlineContainer = Color(0xFFD1F5E8),
    onOnlineContainer = Color(0xFF003829),
    live = Color(0xFFBA1A3C),
    onLive = Color(0xFFFFFFFF),
    liveContainer = Color(0xFFFFD9DF),
    onLiveContainer = Color(0xFF400010),
    warning = Color(0xFF9A5B00),
    warningContainer = Color(0xFFFFE4BE),
    onWarningContainer = Color(0xFF331C00),
)

val DarkSemanticColors = IrisSemanticColors(
    online = Color(0xFF6FE0BC),
    onOnline = Color(0xFF003829),
    onlineContainer = Color(0xFF00513D),
    onOnlineContainer = Color(0xFFB3F8DE),
    live = Color(0xFFFF899B),
    onLive = Color(0xFF5D0019),
    liveContainer = Color(0xFF7D112B),
    onLiveContainer = Color(0xFFFFD9DF),
    warning = Color(0xFFFFB961),
    warningContainer = Color(0xFF523000),
    onWarningContainer = Color(0xFFFFE4BE),
)

val LocalIrisSemantics = staticCompositionLocalOf { DarkSemanticColors }

/** Expressive Iris light scheme — crisp lavender-tinted paper with high-contrast indigo primary. */
val IrisLightColorScheme = lightColorScheme(
    primary = Color(0xFF4F3FD6),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE3DFFF),
    onPrimaryContainer = Color(0xFF150666),
    secondary = Color(0xFF595875),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDFDDFC),
    onSecondaryContainer = Color(0xFF16162E),
    tertiary = Color(0xFF006B5A),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFA7F2DF),
    onTertiaryContainer = Color(0xFF00201A),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Color(0xFFFBF8FF),
    onBackground = Color(0xFF1A1B23),
    surface = Color(0xFFFBF8FF),
    onSurface = Color(0xFF1A1B23),
    surfaceVariant = Color(0xFFE4E1F0),
    onSurfaceVariant = Color(0xFF464654),
    outline = Color(0xFF767585),
    outlineVariant = Color(0xFFC8C5D6),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF4F1FC),
    surfaceContainer = Color(0xFFEEEBF7),
    surfaceContainerHigh = Color(0xFFE8E4F2),
    surfaceContainerHighest = Color(0xFFE2DEEC),
    inverseSurface = Color(0xFF2F3039),
    inverseOnSurface = Color(0xFFF2EFFA),
    inversePrimary = Color(0xFFC4BFFF),
)

/** Expressive Iris dark scheme — deep obsidian-indigo tonal ladder with luminous periwinkle primary. */
val IrisDarkColorScheme = darkColorScheme(
    primary = Color(0xFFC4BFFF),
    onPrimary = Color(0xFF230E8C),
    primaryContainer = Color(0xFF3927B8),
    onPrimaryContainer = Color(0xFFE5E1FF),
    secondary = Color(0xFFC4C2DF),
    onSecondary = Color(0xFF2B2A44),
    secondaryContainer = Color(0xFF42415C),
    onSecondaryContainer = Color(0xFFE0DEFC),
    tertiary = Color(0xFF7ADBC6),
    onTertiary = Color(0xFF00382E),
    tertiaryContainer = Color(0xFF005144),
    onTertiaryContainer = Color(0xFFA7F2DF),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF11121A),
    onBackground = Color(0xFFE6E4F0),
    surface = Color(0xFF11121A),
    onSurface = Color(0xFFE6E4F0),
    surfaceVariant = Color(0xFF464654),
    onSurfaceVariant = Color(0xFFC7C5D6),
    outline = Color(0xFF908F9F),
    outlineVariant = Color(0xFF3A3A4A),
    surfaceContainerLowest = Color(0xFF0C0D14),
    surfaceContainerLow = Color(0xFF191A24),
    surfaceContainer = Color(0xFF1E202C),
    surfaceContainerHigh = Color(0xFF282A38),
    surfaceContainerHighest = Color(0xFF333545),
    inverseSurface = Color(0xFFE6E4F0),
    inverseOnSurface = Color(0xFF2E2F3A),
    inversePrimary = Color(0xFF4F3FD6),
)
