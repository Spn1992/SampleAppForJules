package com.mysmsapp.privatesms.core.designsystem.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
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

/**
 * Approved Stitch Backup & Restore Material 3 design tokens
 * (Reference Node ID: 133cd9e6c41a42fea1a6f81e181bab8f).
 */
object BackupDesignTokens {
    val Primary = Color(0xFF252C50)
    val OnPrimary = Color(0xFFFFFFFF)
    val PrimaryContainer = Color(0xFF3B4268)
    val OnPrimaryContainer = Color(0xFFA9AFDC)

    val Secondary = Color(0xFF176B4B)
    val OnSecondary = Color(0xFFFFFFFF)
    val SecondaryContainer = Color(0xFFA1F0C7)
    val OnSecondaryContainer = Color(0xFF1D704F)

    val Tertiary = Color(0xFF492500)
    val OnTertiary = Color(0xFFFFFFFF)
    val TertiaryFixed = Color(0xFFFFDCC1)
    val OnTertiaryFixed = Color(0xFF2E1500)
    val OnTertiaryFixedVariant = Color(0xFF6C3A00)

    val Error = Color(0xFFBA1A1A)
    val ErrorContainer = Color(0xFFFFDAD6)
    val OnErrorContainer = Color(0xFF93000A)

    val Background = Color(0xFFFBF9F4)
    val Surface = Color(0xFFFBF9F4)
    val SurfaceContainerLow = Color(0xFFF5F3EE)
    val SurfaceContainer = Color(0xFFF0EEE9)
    val SurfaceContainerHigh = Color(0xFFEAE8E3)
    val SurfaceContainerHighest = Color(0xFFE4E2DD)
    val OnSurface = Color(0xFF1B1C19)
    val OnSurfaceVariant = Color(0xFF46464E)
    val Outline = Color(0xFF76767F)
    val OutlineVariant = Color(0xFFC7C5CF)
}

val BackupLightColorScheme = lightColorScheme(
    primary = BackupDesignTokens.Primary,
    onPrimary = BackupDesignTokens.OnPrimary,
    primaryContainer = BackupDesignTokens.PrimaryContainer,
    onPrimaryContainer = BackupDesignTokens.OnPrimaryContainer,
    secondary = BackupDesignTokens.Secondary,
    onSecondary = BackupDesignTokens.OnSecondary,
    secondaryContainer = BackupDesignTokens.SecondaryContainer,
    onSecondaryContainer = BackupDesignTokens.OnSecondaryContainer,
    tertiary = BackupDesignTokens.Tertiary,
    onTertiary = BackupDesignTokens.OnTertiary,
    tertiaryContainer = BackupDesignTokens.TertiaryFixed,
    onTertiaryContainer = BackupDesignTokens.OnTertiaryFixed,
    error = BackupDesignTokens.Error,
    errorContainer = BackupDesignTokens.ErrorContainer,
    onErrorContainer = BackupDesignTokens.OnErrorContainer,
    background = BackupDesignTokens.Background,
    onBackground = BackupDesignTokens.OnSurface,
    surface = BackupDesignTokens.Surface,
    onSurface = BackupDesignTokens.OnSurface,
    surfaceVariant = BackupDesignTokens.SurfaceContainerHighest,
    onSurfaceVariant = BackupDesignTokens.OnSurfaceVariant,
    surfaceContainerLow = BackupDesignTokens.SurfaceContainerLow,
    surfaceContainer = BackupDesignTokens.SurfaceContainer,
    surfaceContainerHigh = BackupDesignTokens.SurfaceContainerHigh,
    surfaceContainerHighest = BackupDesignTokens.SurfaceContainerHighest,
    outline = BackupDesignTokens.Outline,
    outlineVariant = BackupDesignTokens.OutlineVariant,
)

/**
 * Approved Stitch Teal & Soft-Slate Material 3 design tokens
 * (Reference Node ID: 4ad8edad544e48678085d389db61edc0).
 */
object SmsDesignTokens {
    val Primary = Color(0xFF005C55)
    val OnPrimary = Color(0xFFFFFFFF)
    val PrimaryContainer = Color(0xFF0F766E)
    val OnPrimaryContainer = Color(0xFFA3FAEF)

    val Secondary = Color(0xFF006A61)
    val OnSecondary = Color(0xFFFFFFFF)
    val SecondaryContainer = Color(0xFF86F2E4)
    val OnSecondaryContainer = Color(0xFF006F66)

    val Tertiary = Color(0xFF7F4025)
    val TertiaryContainer = Color(0xFF9C573A)

    val Surface = Color(0xFFF8F9FF)
    val SurfaceContainerLowest = Color(0xFFFFFFFF)
    val SurfaceContainerLow = Color(0xFFEFF4FF)
    val SurfaceContainer = Color(0xFFE6EEFF)
    val SurfaceContainerHigh = Color(0xFFDCE9FF)
    val SurfaceVariant = Color(0xFFD5E3FC)

    val OnSurface = Color(0xFF0D1C2E)
    val OnSurfaceVariant = Color(0xFF3E4947)
    val Outline = Color(0xFF6E7977)
    val OutlineVariant = Color(0xFFBDC9C6)

    val Error = Color(0xFFBA1A1A)
    val OnError = Color(0xFFFFFFFF)
    val ErrorContainer = Color(0xFFFFDAD6)
    val OnErrorContainer = Color(0xFF93000A)
}

/**
 * Extended palette tokens derived from the approved Stitch design (`0e20fc6b46954d77b442ac4857ad4ac1`).
 */
@Immutable
data class PrivateSmsExtendedColors(
    val primaryFixed: Color,
    val onPrimaryFixed: Color,
    val primaryContainerSolid: Color,
    val secondaryFixed: Color,
    val onSecondaryFixed: Color,
    val onSecondaryFixedVariant: Color,
    val surfaceLowest: Color,
    val surfaceContainerLow: Color,
    val cardBorder: Color,
)

val LightExtendedColors = PrivateSmsExtendedColors(
    primaryFixed = Color(0xFF9CF2E8),
    onPrimaryFixed = Color(0xFF00201D),
    primaryContainerSolid = Color(0xFF0F766E),
    secondaryFixed = Color(0xFFFFDBCA),
    onSecondaryFixed = Color(0xFF331200),
    onSecondaryFixedVariant = Color(0xFF763300),
    surfaceLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF5F4F0),
    cardBorder = Color(0xFFE3E2DF),
)

val DarkExtendedColors = PrivateSmsExtendedColors(
    primaryFixed = Color(0xFF0B4F49),
    onPrimaryFixed = Color(0xFF9CF2E8),
    primaryContainerSolid = Color(0xFF0F766E),
    secondaryFixed = Color(0xFF562500),
    onSecondaryFixed = Color(0xFFFFDBCA),
    onSecondaryFixedVariant = Color(0xFFFFB68E),
    surfaceLowest = Color(0xFF1F211F),
    surfaceContainerLow = Color(0xFF191B19),
    cardBorder = Color(0xFF353A38),
)

val LocalPrivateSmsExtendedColors = staticCompositionLocalOf { LightExtendedColors }

val TabularDisplayStyle = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontWeight = FontWeight.Bold,
    fontSize = 28.sp,
    lineHeight = 36.sp,
    letterSpacing = (-0.5).sp,
    fontFeatureSettings = "tnum",
)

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

private val AmoledColors = DarkColors.copy(
    background = Color.Black,
    surface = Color.Black,
    surfaceContainerLowest = Color.Black,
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
    titleSmall = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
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

/**
 * Approved Stitch Scheduled Messages & Reminders Material 3 design tokens
 * (Reference Node ID: 1cb61b2633d94232adf242f3ee809dce).
 */
object SchedulerDesignTokens {
    val Primary = Color(0xFF00433C)
    val OnPrimary = Color(0xFFFFFFFF)
    val PrimaryContainer = Color(0xFF0F5C53)
    val OnPrimaryContainer = Color(0xFFFFFFFF)

    val Secondary = Color(0xFF4F625F)
    val OnSecondary = Color(0xFFFFFFFF)
    val SecondaryContainer = Color(0xFFD2E7E3)
    val OnSecondaryContainer = Color(0xFF0F5C53)

    val Tertiary = Color(0xFF7D0004)
    val OnTertiary = Color(0xFFFFFFFF)
    val TertiaryContainer = Color(0xFFA21814)
    val OnTertiaryContainer = Color(0xFFFFB2A8)

    val Error = Color(0xFFBA1A1A)
    val OnError = Color(0xFFFFFFFF)
    val ErrorContainer = Color(0xFFFFDAD6)
    val OnErrorContainer = Color(0xFF93000A)

    val Background = Color(0xFFFBF9F4)
    val Surface = Color(0xFFFBF9F4)
    val SurfaceContainerLowest = Color(0xFFFFFFFF)
    val SurfaceContainerLow = Color(0xFFF5F3EE)
    val SurfaceContainer = Color(0xFFF0EEE9)
    val SurfaceContainerHigh = Color(0xFFEAE8E3)
    val SurfaceContainerHighest = Color(0xFFE4E2DD)
    val OnSurface = Color(0xFF1B1C19)
    val OnSurfaceVariant = Color(0xFF3F4947)
    val Outline = Color(0xFF6F7977)
    val OutlineVariant = Color(0xFFBEC9C6)
}

val SchedulerLightColorScheme = lightColorScheme(
    primary = SchedulerDesignTokens.Primary,
    onPrimary = SchedulerDesignTokens.OnPrimary,
    primaryContainer = SchedulerDesignTokens.PrimaryContainer,
    onPrimaryContainer = SchedulerDesignTokens.OnPrimaryContainer,
    secondary = SchedulerDesignTokens.Secondary,
    onSecondary = SchedulerDesignTokens.OnSecondary,
    secondaryContainer = SchedulerDesignTokens.SecondaryContainer,
    onSecondaryContainer = SchedulerDesignTokens.OnSecondaryContainer,
    tertiary = SchedulerDesignTokens.Tertiary,
    onTertiary = SchedulerDesignTokens.OnTertiary,
    tertiaryContainer = SchedulerDesignTokens.TertiaryContainer,
    onTertiaryContainer = SchedulerDesignTokens.OnTertiaryContainer,
    error = SchedulerDesignTokens.Error,
    onError = SchedulerDesignTokens.OnError,
    errorContainer = SchedulerDesignTokens.ErrorContainer,
    onErrorContainer = SchedulerDesignTokens.OnErrorContainer,
    background = SchedulerDesignTokens.Background,
    onBackground = SchedulerDesignTokens.OnSurface,
    surface = SchedulerDesignTokens.Surface,
    onSurface = SchedulerDesignTokens.OnSurface,
    surfaceVariant = SchedulerDesignTokens.SurfaceContainerHighest,
    onSurfaceVariant = SchedulerDesignTokens.OnSurfaceVariant,
    surfaceContainerLowest = SchedulerDesignTokens.SurfaceContainerLowest,
    surfaceContainerLow = SchedulerDesignTokens.SurfaceContainerLow,
    surfaceContainer = SchedulerDesignTokens.SurfaceContainer,
    surfaceContainerHigh = SchedulerDesignTokens.SurfaceContainerHigh,
    surfaceContainerHighest = SchedulerDesignTokens.SurfaceContainerHighest,
    outline = SchedulerDesignTokens.Outline,
    outlineVariant = SchedulerDesignTokens.OutlineVariant,
)

@Composable
fun MySmsTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    themePreference: ThemePreference? = null,
    dynamicColor: Boolean = false,
    useBackupPalette: Boolean = false,
    useSchedulerPalette: Boolean = false,
    content: @Composable () -> Unit,
) {
    val useDark = when (themePreference) {
        null -> darkTheme
        ThemePreference.SYSTEM -> isSystemInDarkTheme()
        ThemePreference.LIGHT -> false
        ThemePreference.DARK, ThemePreference.AMOLED -> true
    }

    val context = LocalContext.current
    val colorScheme = when {
        themePreference == ThemePreference.AMOLED -> AmoledColors
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (useDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        useDark -> DarkColors
        useBackupPalette -> BackupLightColorScheme
        useSchedulerPalette -> SchedulerLightColorScheme
        else -> LightColors
    }

    val extended = if (useDark) DarkExtendedColors else LightExtendedColors

    CompositionLocalProvider(LocalPrivateSmsExtendedColors provides extended) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = MySmsTypography,
            content = content,
        )
    }
}
