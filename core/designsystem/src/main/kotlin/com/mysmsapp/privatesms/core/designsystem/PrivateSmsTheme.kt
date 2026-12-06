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

private val PrivateSmsLightColorScheme = lightColorScheme(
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

private val DarkColors = darkColorScheme()
private val AmoledColors = darkColorScheme(
    background = Color.Black,
    surface = Color.Black,
)

val PrivateSmsTypography = Typography(
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 18.sp,
        lineHeight = 24.sp,
        letterSpacing = (-0.2).sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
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
        lineHeight = 16.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.2.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.2.sp,
    ),
)

@Composable
fun PrivateSmsTheme(
    themePreference: ThemePreference = ThemePreference.LIGHT,
    dynamicColor: Boolean = false,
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
        else -> PrivateSmsLightColorScheme
    }

    MaterialTheme(
        colorScheme = baseScheme,
        typography = PrivateSmsTypography,
        content = content,
    )
}
