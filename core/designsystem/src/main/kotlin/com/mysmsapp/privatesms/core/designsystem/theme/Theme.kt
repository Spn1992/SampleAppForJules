package com.mysmsapp.privatesms.core.designsystem.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.mysmsapp.privatesms.core.designsystem.DarkExtendedColors
import com.mysmsapp.privatesms.core.designsystem.LightExtendedColors
import com.mysmsapp.privatesms.core.designsystem.LocalPrivateSmsExtendedColors

val StitchTealPrimary = Color(0xFF005050)
val StitchTealPrimaryContainer = Color(0xFF006A6A)
val StitchOnPrimaryContainer = Color(0xFF97E7E6)
val StitchSecondary = Color(0xFF4A6363)
val StitchSecondaryContainer = Color(0xFFCCE8E7)
val StitchOnSecondaryVariant = Color(0xFF324B4B)
val StitchSurface = Color(0xFFFAF9F6)
val StitchSurfaceLow = Color(0xFFF4F3F1)
val StitchSurfaceContainer = Color(0xFFEFEEEB)
val StitchSurfaceHigh = Color(0xFFE9E8E5)
val StitchSurfaceHighest = Color(0xFFE3E2E0)
val StitchSurfaceLowest = Color(0xFFFFFFFF)
val StitchOnSurface = Color(0xFF1A1C1A)
val StitchOnSurfaceVariant = Color(0xFF3E4948)
val StitchOutline = Color(0xFF6E7979)
val StitchOutlineVariant = Color(0xFFBEC9C8)

private val LightColors = lightColorScheme(
    primary = StitchTealPrimary,
    onPrimary = Color.White,
    primaryContainer = StitchTealPrimaryContainer,
    onPrimaryContainer = Color.White,
    secondary = StitchSecondary,
    onSecondary = Color.White,
    secondaryContainer = StitchSecondaryContainer,
    onSecondaryContainer = StitchOnSecondaryVariant,
    tertiary = Color(0xFF334863),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFD2E4FF),
    onTertiaryContainer = Color(0xFF031C35),
    background = StitchSurface,
    onBackground = StitchOnSurface,
    surface = StitchSurface,
    onSurface = StitchOnSurface,
    surfaceVariant = StitchSurfaceHighest,
    onSurfaceVariant = StitchOnSurfaceVariant,
    surfaceContainerLowest = StitchSurfaceLowest,
    surfaceContainerLow = StitchSurfaceLow,
    surfaceContainer = StitchSurfaceContainer,
    surfaceContainerHigh = StitchSurfaceHigh,
    surfaceContainerHighest = StitchSurfaceHighest,
    outline = StitchOutline,
    outlineVariant = StitchOutlineVariant,
    error = Color(0xFFBA1A1A),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF93000A),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF84D4D3),
    onPrimary = Color(0xFF003737),
    primaryContainer = Color(0xFF005050),
    onPrimaryContainer = StitchOnPrimaryContainer,
    secondary = Color(0xFFB1CCCB),
    onSecondary = Color(0xFF1C3435),
    secondaryContainer = Color(0xFF324B4B),
    onSecondaryContainer = StitchSecondaryContainer,
    background = Color(0xFF121413),
    onBackground = Color(0xFFE2E3E0),
    surface = Color(0xFF121413),
    onSurface = Color(0xFFE2E3E0),
    surfaceVariant = Color(0xFF3F4948),
    onSurfaceVariant = Color(0xFFBEC9C8),
    surfaceContainerLowest = Color(0xFF0D0F0E),
    surfaceContainerLow = Color(0xFF1A1C1B),
    surfaceContainer = Color(0xFF1E201F),
    surfaceContainerHigh = Color(0xFF282B29),
    surfaceContainerHighest = Color(0xFF333634),
    outline = Color(0xFF889392),
    outlineVariant = Color(0xFF3F4948),
)

private val MySmsTypography = Typography(
    headlineMedium = TextStyle(
        fontSize = 24.sp,
        lineHeight = 32.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.2).sp,
    ),
    headlineSmall = TextStyle(
        fontSize = 20.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    titleLarge = TextStyle(
        fontSize = 18.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    bodyLarge = TextStyle(
        fontSize = 16.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.Normal,
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal,
    ),
    bodySmall = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Normal,
    ),
    labelLarge = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Medium,
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.Medium,
    ),
)

@Composable
fun MySmsTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val extended = if (darkTheme) DarkExtendedColors else LightExtendedColors
    CompositionLocalProvider(LocalPrivateSmsExtendedColors provides extended) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkColors else LightColors,
            typography = MySmsTypography,
            content = content,
        )
    }
}
