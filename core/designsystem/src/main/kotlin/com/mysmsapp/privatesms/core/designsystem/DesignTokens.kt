package com.mysmsapp.privatesms.core.designsystem

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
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

/**
 * Semantic Passbook ledger accent & surface tokens used within [com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme].
 */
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

val TabularDisplayStyle = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontWeight = FontWeight.Bold,
    fontSize = 28.sp,
    lineHeight = 36.sp,
    letterSpacing = (-0.5).sp,
    fontFeatureSettings = "tnum",
)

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
