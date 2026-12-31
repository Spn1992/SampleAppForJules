package com.mysmsapp.privatesms.core.designsystem.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.ZeroCornerSize
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

enum class ThemePreference {
    SYSTEM,
    LIGHT,
    DARK,
    AMOLED,
}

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

@Immutable
data class ColorPair(
    val container: Color,
    val content: Color,
)

@Immutable
data class MediaOverlayColors(
    val container: Color,
    val content: Color,
    val accent: ColorPair,
    val border: Color,
)

@Immutable
data class PrivateSmsExtendedColors(
    val primaryFixed: Color,
    val onPrimaryFixed: Color,
    /**
     * Filled container background paired with [onPrimaryContainerSolid] for solid action
     * buttons and banners. Must not be used to color foreground text on dark surfaces.
     */
    val primaryContainerSolid: Color,
    val onPrimaryContainerSolid: Color,
    val secondaryFixed: Color,
    val onSecondaryFixed: Color,
    val onSecondaryFixedVariant: Color,
    val autoPayBadgeContainer: Color,
    val onAutoPayBadgeContainer: Color,
    val avatarTealContainer: Color,
    val onAvatarTealContainer: Color,
    val avatarCoralContainer: Color,
    val onAvatarCoralContainer: Color,
    val surfaceLowest: Color,
    val surfaceContainerLow: Color,
    val cardBorder: Color,
    val primaryAction: ColorPair,
    val prominentContainer: ColorPair,
    val accentForeground: Color,
    val outboundAttachment: ColorPair,
    val controlBorder: Color,
    val starAccent: Color,
    val subtleText: Color,
    val outboundAttachmentBorder: Color =
        outboundAttachment.content.copy(alpha = 0.65f).compositeOver(outboundAttachment.container),
    val destructiveControlBorder: Color = LightColors.error,
    val activeNavIndicatorBorder: Color = primaryAction.container,
    val mediaOverlay: MediaOverlayColors = DefaultMediaOverlay,
    val onSolidBadge: ColorPair = DefaultOnSolidBadge,
    val selectedSurface: ColorPair =
        ColorPair(
            container = LightColors.secondaryContainer,
            content = LightColors.onSecondaryContainer,
        ),
)

internal val LightColors =
    lightColorScheme(
        primary = StitchTealPrimary,
        onPrimary = Color.White,
        primaryContainer = StitchTealPrimaryContainer,
        onPrimaryContainer = Color.White,
        secondary = StitchSecondary,
        onSecondary = Color.White,
        secondaryContainer = StitchSecondaryContainer,
        onSecondaryContainer = StitchOnSecondaryVariant,
        tertiary = Color(0xFF6E5E0D),
        onTertiary = Color.White,
        tertiaryContainer = Color(0xFFFBF1CA),
        onTertiaryContainer = Color(0xFF534600),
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

internal val DarkColors =
    darkColorScheme(
        primary = Color(0xFF84D4D3),
        onPrimary = Color(0xFF003737),
        primaryContainer = Color(0xFF005050),
        onPrimaryContainer = StitchOnPrimaryContainer,
        secondary = Color(0xFFB1CCCB),
        onSecondary = Color(0xFF1C3435),
        secondaryContainer = Color(0xFF324B4B),
        onSecondaryContainer = StitchSecondaryContainer,
        tertiary = Color(0xFFDCC66E),
        onTertiary = Color(0xFF3B2F00),
        tertiaryContainer = Color(0xFF534600),
        onTertiaryContainer = Color(0xFFF9E287),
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
        error = Color(0xFFFFB4AB),
        onError = Color(0xFF690005),
        errorContainer = Color(0xFF93000A),
        onErrorContainer = Color(0xFFFFDAD6),
    )

internal val AmoledColors =
    DarkColors.copy(
        background = Color.Black,
        surface = Color.Black,
        surfaceContainerLowest = Color.Black,
        surfaceContainerLow = Color(0xFF0C0E0D),
        surfaceContainer = Color(0xFF121413),
        surfaceContainerHigh = Color(0xFF1A1C1B),
        surfaceContainerHighest = Color(0xFF222524),
    )

private val StitchPrimaryContainerSolid = Color(0xFF0F766E)

private val DefaultMediaOverlay =
    MediaOverlayColors(
        container = Color.Black.copy(alpha = 0.72f),
        content = Color.White,
        accent =
            ColorPair(
                container = DarkColors.primary,
                content = DarkColors.onPrimary,
            ),
        border = StitchOutlineVariant,
    )

private val DefaultOnSolidBadge =
    ColorPair(
        container = Color.White,
        content = StitchTealPrimary,
    )

private val LightOutboundAttachment =
    ColorPair(
        container = Color(0xFF004F4F),
        content = Color.White,
    )

private val DarkOutboundAttachment =
    ColorPair(
        container = Color(0xFF003737),
        content = StitchOnPrimaryContainer,
    )

private fun opaqueOutboundAttachmentBorder(outboundAttachment: ColorPair): Color =
    outboundAttachment.content.copy(alpha = 0.65f).compositeOver(outboundAttachment.container)

val MySmsShapes =
    Shapes(
        extraSmall = RoundedCornerShape(6.dp),
        small = RoundedCornerShape(10.dp),
        medium = RoundedCornerShape(12.dp),
        large = RoundedCornerShape(16.dp),
        extraLarge = RoundedCornerShape(28.dp),
    )

/**
 * Returns a copy of this [CornerBasedShape] with [ZeroCornerSize] on both bottom corners,
 * intended for bottom sheets and bottom-docked reply bars.
 */
fun CornerBasedShape.topOnly(): CornerBasedShape =
    copy(
        bottomStart = ZeroCornerSize,
        bottomEnd = ZeroCornerSize,
    )

val LightExtendedColors =
    PrivateSmsExtendedColors(
        primaryFixed = Color(0xFF9CF2E8),
        onPrimaryFixed = Color(0xFF00201D),
        primaryContainerSolid = StitchPrimaryContainerSolid,
        onPrimaryContainerSolid = Color.White,
        secondaryFixed = Color(0xFFFFDBCA),
        onSecondaryFixed = Color(0xFF331200),
        onSecondaryFixedVariant = Color(0xFF763300),
        autoPayBadgeContainer = Color(0xFFFFDCC3),
        onAutoPayBadgeContainer = Color(0xFF6E3900),
        avatarTealContainer = Color(0xFFABF0E3),
        onAvatarTealContainer = Color(0xFF00201C),
        avatarCoralContainer = Color(0xFFFFDBD0),
        onAvatarCoralContainer = Color(0xFF370E02),
        surfaceLowest = Color(0xFFFFFFFF),
        surfaceContainerLow = Color(0xFFF5F4F0),
        cardBorder = Color(0xFFE3E2DF),
        primaryAction =
            ColorPair(
                container = LightColors.primary,
                content = LightColors.onPrimary,
            ),
        prominentContainer =
            ColorPair(
                container = LightColors.primaryContainer,
                content = LightColors.onPrimaryContainer,
            ),
        accentForeground = LightColors.primary,
        outboundAttachment = LightOutboundAttachment,
        controlBorder = LightColors.outline,
        starAccent = Color(0xFF9A5B00),
        subtleText = LightColors.onSurfaceVariant,
        outboundAttachmentBorder = opaqueOutboundAttachmentBorder(LightOutboundAttachment),
        destructiveControlBorder = LightColors.error,
        activeNavIndicatorBorder = LightColors.primary,
        mediaOverlay = DefaultMediaOverlay,
        onSolidBadge = DefaultOnSolidBadge,
        selectedSurface =
            ColorPair(
                container = LightColors.secondaryContainer,
                content = LightColors.onSecondaryContainer,
            ),
    )

val DarkExtendedColors =
    PrivateSmsExtendedColors(
        primaryFixed = Color(0xFF0B4F49),
        onPrimaryFixed = Color(0xFF9CF2E8),
        primaryContainerSolid = StitchPrimaryContainerSolid,
        onPrimaryContainerSolid = Color.White,
        secondaryFixed = Color(0xFF562500),
        onSecondaryFixed = Color(0xFFFFDBCA),
        onSecondaryFixedVariant = Color(0xFFFFB68E),
        autoPayBadgeContainer = Color(0xFF562500),
        onAutoPayBadgeContainer = Color(0xFFFFDCC3),
        avatarTealContainer = Color(0xFF0B4F49),
        onAvatarTealContainer = Color(0xFF9CF2E8),
        avatarCoralContainer = Color(0xFF5C2819),
        onAvatarCoralContainer = Color(0xFFFFDBD0),
        surfaceLowest = Color(0xFF1F211F),
        surfaceContainerLow = Color(0xFF191B19),
        cardBorder = Color(0xFF353A38),
        primaryAction =
            ColorPair(
                container = DarkColors.primary,
                content = DarkColors.onPrimary,
            ),
        prominentContainer =
            ColorPair(
                container = DarkColors.primaryContainer,
                content = DarkColors.onPrimaryContainer,
            ),
        accentForeground = DarkColors.primary,
        outboundAttachment = DarkOutboundAttachment,
        controlBorder = Color(0xFF8E9998),
        starAccent = Color(0xFFFFB95F),
        subtleText = DarkColors.onSurfaceVariant,
        outboundAttachmentBorder = opaqueOutboundAttachmentBorder(DarkOutboundAttachment),
        destructiveControlBorder = DarkColors.error,
        activeNavIndicatorBorder = DarkColors.primary,
        mediaOverlay = DefaultMediaOverlay,
        onSolidBadge = DefaultOnSolidBadge,
        selectedSurface =
            ColorPair(
                container = DarkColors.secondaryContainer,
                content = DarkColors.onSecondaryContainer,
            ),
    )

val AmoledExtendedColors =
    DarkExtendedColors.copy(
        surfaceLowest = Color.Black,
        surfaceContainerLow = Color(0xFF0C0E0D),
        cardBorder = Color(0xFF282C2A),
    )

val LocalPrivateSmsExtendedColors = staticCompositionLocalOf { LightExtendedColors }

val TabularDisplayStyle =
    TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 28.sp,
        lineHeight = 36.sp,
        letterSpacing = (-0.5).sp,
        fontFeatureSettings = "tnum",
    )

fun TextStyle.withTabularNumbers(): TextStyle = copy(fontFeatureSettings = "tnum")

private val MySmsTypography =
    Typography(
        headlineMedium =
            TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontSize = 24.sp,
                lineHeight = 32.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.2).sp,
            ),
        headlineSmall =
            TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontSize = 20.sp,
                lineHeight = 28.sp,
                fontWeight = FontWeight.SemiBold,
            ),
        titleLarge =
            TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontSize = 18.sp,
                lineHeight = 24.sp,
                fontWeight = FontWeight.SemiBold,
            ),
        titleMedium =
            TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontSize = 16.sp,
                lineHeight = 22.sp,
                fontWeight = FontWeight.SemiBold,
            ),
        titleSmall =
            TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.SemiBold,
            ),
        bodyLarge =
            TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontSize = 16.sp,
                lineHeight = 24.sp,
                fontWeight = FontWeight.Normal,
            ),
        bodyMedium =
            TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.Normal,
            ),
        bodySmall =
            TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.Normal,
            ),
        labelLarge =
            TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.Medium,
            ),
        labelMedium =
            TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.Medium,
            ),
        labelSmall =
            TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontSize = 11.sp,
                lineHeight = 14.sp,
                fontWeight = FontWeight.Medium,
            ),
    )

fun resolveUseDarkTheme(
    themePreference: ThemePreference?,
    systemDark: Boolean,
    fallbackDark: Boolean = systemDark,
): Boolean =
    when (themePreference) {
        ThemePreference.SYSTEM -> systemDark
        ThemePreference.LIGHT -> false
        ThemePreference.DARK, ThemePreference.AMOLED -> true
        null -> fallbackDark
    }

internal fun resolveAmoledColorScheme(baseDark: ColorScheme): ColorScheme =
    baseDark.copy(
        background = Color.Black,
        surface = Color.Black,
        surfaceContainerLowest = Color.Black,
        surfaceContainerLow = Color(0xFF0C0E0D),
        surfaceContainer = Color(0xFF121413),
        surfaceContainerHigh = Color(0xFF1A1C1B),
        surfaceContainerHighest = Color(0xFF222524),
    )

internal fun resolveDynamicExtendedColors(
    baseExtended: PrivateSmsExtendedColors,
    colorScheme: ColorScheme,
    isAmoled: Boolean,
): PrivateSmsExtendedColors {
    val dynamicOutboundAttachment =
        ColorPair(
            container = colorScheme.secondaryContainer,
            content = colorScheme.onSecondaryContainer,
        )
    return baseExtended.copy(
        primaryFixed = colorScheme.primaryContainer,
        onPrimaryFixed = colorScheme.onPrimaryContainer,
        secondaryFixed = colorScheme.secondaryContainer,
        onSecondaryFixed = colorScheme.onSecondaryContainer,
        onSecondaryFixedVariant = colorScheme.onSecondaryContainer,
        surfaceLowest = if (isAmoled) Color.Black else colorScheme.surfaceContainerLowest,
        surfaceContainerLow = if (isAmoled) Color(0xFF0C0E0D) else colorScheme.surfaceContainerLow,
        cardBorder = colorScheme.outlineVariant,
        primaryAction =
            ColorPair(
                container = colorScheme.primary,
                content = colorScheme.onPrimary,
            ),
        prominentContainer =
            ColorPair(
                container = colorScheme.primaryContainer,
                content = colorScheme.onPrimaryContainer,
            ),
        accentForeground = colorScheme.primary,
        outboundAttachment = dynamicOutboundAttachment,
        outboundAttachmentBorder = opaqueOutboundAttachmentBorder(dynamicOutboundAttachment),
        controlBorder = colorScheme.outline,
        destructiveControlBorder = colorScheme.error,
        activeNavIndicatorBorder = colorScheme.primary,
        mediaOverlay = DefaultMediaOverlay,
        onSolidBadge = DefaultOnSolidBadge,
        selectedSurface =
            ColorPair(
                container = colorScheme.secondaryContainer,
                content = colorScheme.onSecondaryContainer,
            ),
        subtleText = colorScheme.onSurfaceVariant,
    )
}

@Composable
fun MySmsTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    themePreference: ThemePreference? = null,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val systemDark = isSystemInDarkTheme()
    val useDark =
        resolveUseDarkTheme(
            themePreference = themePreference,
            systemDark = systemDark,
            fallbackDark = darkTheme,
        )
    val isAmoled = themePreference == ThemePreference.AMOLED
    val useDynamicColor = dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    val context = LocalContext.current
    val colorScheme =
        when {
            isAmoled -> {
                if (useDynamicColor) {
                    resolveAmoledColorScheme(dynamicDarkColorScheme(context))
                } else {
                    AmoledColors
                }
            }
            useDynamicColor -> {
                if (useDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            }
            useDark -> DarkColors
            else -> LightColors
        }

    val baseExtended =
        when {
            isAmoled -> AmoledExtendedColors
            useDark -> DarkExtendedColors
            else -> LightExtendedColors
        }
    val extended =
        if (useDynamicColor) {
            resolveDynamicExtendedColors(
                baseExtended = baseExtended,
                colorScheme = colorScheme,
                isAmoled = isAmoled,
            )
        } else {
            baseExtended
        }

    CompositionLocalProvider(LocalPrivateSmsExtendedColors provides extended) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = MySmsTypography,
            shapes = MySmsShapes,
            content = content,
        )
    }
}
