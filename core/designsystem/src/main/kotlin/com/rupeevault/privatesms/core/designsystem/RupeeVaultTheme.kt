package com.rupeevault.privatesms.core.designsystem

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object PassbookColors {
    val Primary = Color(0xFF005C55)
    val OnPrimary = Color(0xFFFFFFFF)
    val PrimaryContainer = Color(0xFF0F766E)
    val OnPrimaryContainer = Color(0xFFA3FAEF)
    val PrimaryFixed = Color(0xFF9CF2E8)
    val OnPrimaryFixedVariant = Color(0xFF00504A)

    val Secondary = Color(0xFF4B41E1)
    val SecondaryFixed = Color(0xFFE2DFFF)
    val OnSecondaryFixedVariant = Color(0xFF3323CC)

    val Tertiary = Color(0xFF6E5E0D)
    val TertiaryFixed = Color(0xFFF9E287)
    val TertiaryFixedBannerBg = Color(0xFFFBF1CA)
    val TertiaryFixedDim = Color(0xFFDCC66E)
    val OnTertiaryFixedVariant = Color(0xFF534600)

    val Surface = Color(0xFFF8F9FF)
    val SurfaceContainerLowest = Color(0xFFFFFFFF)
    val SurfaceContainerLow = Color(0xFFEFF4FF)
    val SurfaceContainer = Color(0xFFE5EEFF)
    val OnSurface = Color(0xFF0B1C30)
    val OnSurfaceVariant = Color(0xFF3E4947)
    val Outline = Color(0xFF6E7977)
    val OutlineVariant = Color(0xFFBDC9C6)
    val Error = Color(0xFFBA1A1A)
}

private val LightColors = lightColorScheme(
    primary = PassbookColors.Primary,
    onPrimary = PassbookColors.OnPrimary,
    primaryContainer = PassbookColors.PrimaryContainer,
    onPrimaryContainer = PassbookColors.OnPrimaryContainer,
    secondary = PassbookColors.Secondary,
    secondaryContainer = PassbookColors.SecondaryFixed,
    onSecondaryContainer = PassbookColors.OnSecondaryFixedVariant,
    tertiary = PassbookColors.Tertiary,
    tertiaryContainer = PassbookColors.TertiaryFixed,
    onTertiaryContainer = PassbookColors.OnTertiaryFixedVariant,
    background = PassbookColors.Surface,
    onBackground = PassbookColors.OnSurface,
    surface = PassbookColors.Surface,
    onSurface = PassbookColors.OnSurface,
    surfaceVariant = PassbookColors.SurfaceContainer,
    onSurfaceVariant = PassbookColors.OnSurfaceVariant,
    outline = PassbookColors.Outline,
    outlineVariant = PassbookColors.OutlineVariant,
    error = PassbookColors.Error
)

val TabularDisplayStyle = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontWeight = FontWeight.Bold,
    fontSize = 28.sp,
    lineHeight = 36.sp,
    letterSpacing = (-0.5).sp,
    fontFeatureSettings = "tnum"
)

private val AppTypography = Typography(
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 18.sp,
        lineHeight = 24.sp
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.2.sp
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.2.sp
    )
)

@Composable
fun RupeeVaultTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = LightColors,
        typography = AppTypography,
        content = content
    )
}
