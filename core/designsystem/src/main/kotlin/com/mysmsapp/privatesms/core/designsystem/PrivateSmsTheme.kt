package com.mysmsapp.privatesms.core.designsystem

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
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

private val LightSmsColorScheme = lightColorScheme(
    primary = SmsDesignTokens.Primary,
    onPrimary = SmsDesignTokens.OnPrimary,
    primaryContainer = SmsDesignTokens.PrimaryContainer,
    onPrimaryContainer = SmsDesignTokens.OnPrimaryContainer,
    secondary = SmsDesignTokens.Secondary,
    onSecondary = SmsDesignTokens.OnSecondary,
    secondaryContainer = SmsDesignTokens.SecondaryContainer,
    onSecondaryContainer = SmsDesignTokens.OnSecondaryContainer,
    tertiary = SmsDesignTokens.Tertiary,
    tertiaryContainer = SmsDesignTokens.TertiaryContainer,
    background = SmsDesignTokens.Surface,
    onBackground = SmsDesignTokens.OnSurface,
    surface = SmsDesignTokens.Surface,
    onSurface = SmsDesignTokens.OnSurface,
    surfaceVariant = SmsDesignTokens.SurfaceVariant,
    onSurfaceVariant = SmsDesignTokens.OnSurfaceVariant,
    surfaceContainerLowest = SmsDesignTokens.SurfaceContainerLowest,
    surfaceContainerLow = SmsDesignTokens.SurfaceContainerLow,
    surfaceContainer = SmsDesignTokens.SurfaceContainer,
    surfaceContainerHigh = SmsDesignTokens.SurfaceContainerHigh,
    outline = SmsDesignTokens.Outline,
    outlineVariant = SmsDesignTokens.OutlineVariant,
    error = SmsDesignTokens.Error,
    onError = SmsDesignTokens.OnError,
    errorContainer = SmsDesignTokens.ErrorContainer,
    onErrorContainer = SmsDesignTokens.OnErrorContainer,
)

private val DarkColors = darkColorScheme()
private val AmoledColors = darkColorScheme(
    background = Color.Black,
    surface = Color.Black,
)

val PrivateSmsTypography = Typography(
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 21.sp,
        lineHeight = 27.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 24.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.5.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 16.sp,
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
fun PrivateSmsTheme(
    themePreference: ThemePreference = ThemePreference.SYSTEM,
    dynamicColor: Boolean = false,
    useBackupPalette: Boolean = false,
    useSchedulerPalette: Boolean = false,
    content: @Composable () -> Unit,
) {
    val systemDark = isSystemInDarkTheme()
    val useDark = when (themePreference) {
        ThemePreference.SYSTEM -> systemDark
        ThemePreference.LIGHT -> false
        ThemePreference.DARK, ThemePreference.AMOLED -> true
    }

    val context = LocalContext.current
    val baseScheme = when {
        themePreference == ThemePreference.AMOLED -> AmoledColors
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (useDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        useDark -> DarkColors
        useBackupPalette -> BackupLightColorScheme
        useSchedulerPalette -> SchedulerLightColorScheme
        else -> LightSmsColorScheme
    }

    MaterialTheme(
        colorScheme = baseScheme,
        typography = PrivateSmsTypography,
        content = content,
    )
}
