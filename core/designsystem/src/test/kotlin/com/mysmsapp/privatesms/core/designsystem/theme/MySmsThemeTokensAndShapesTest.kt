package com.mysmsapp.privatesms.core.designsystem.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.ZeroCornerSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MySmsThemeTokensAndShapesTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `resolveDynamicExtendedColors propagates dynamic light scheme tokens`() {
        val dynamicLight =
            lightColorScheme(
                primary = Color(0xFF1B6B50),
                onPrimary = Color.White,
                primaryContainer = Color(0xFFA6F2D1),
                onPrimaryContainer = Color(0xFF002116),
                secondaryContainer = Color(0xFFCFE9DC),
                onSecondaryContainer = Color(0xFF092017),
                surfaceContainerLowest = Color(0xFFFEFFFD),
                surfaceContainerLow = Color(0xFFF3F7F4),
                outline = Color(0xFF6F7974),
                outlineVariant = Color(0xFFBFC9C3),
                onSurfaceVariant = Color(0xFF3F4944),
                error = Color(0xFFB3261E),
            )

        val resolved =
            resolveDynamicExtendedColors(
                baseExtended = LightExtendedColors,
                colorScheme = dynamicLight,
                isAmoled = false,
            )

        assertEquals(dynamicLight.surfaceContainerLowest, resolved.surfaceLowest)
        assertEquals(dynamicLight.surfaceContainerLow, resolved.surfaceContainerLow)
        assertEquals(dynamicLight.outlineVariant, resolved.cardBorder)
        assertEquals(dynamicLight.primaryContainer, resolved.primaryFixed)
        assertEquals(dynamicLight.onPrimaryContainer, resolved.onPrimaryFixed)
        assertEquals(dynamicLight.secondaryContainer, resolved.secondaryFixed)
        assertEquals(dynamicLight.onSecondaryContainer, resolved.onSecondaryFixed)
        assertEquals(dynamicLight.onSecondaryContainer, resolved.onSecondaryFixedVariant)
        assertEquals(dynamicLight.primary, resolved.primaryAction.container)
        assertEquals(dynamicLight.onPrimary, resolved.primaryAction.content)
        assertEquals(dynamicLight.error, resolved.destructiveControlBorder)
        assertEquals(dynamicLight.primary, resolved.activeNavIndicatorBorder)
        assertEquals(
            dynamicLight.onSecondaryContainer.copy(alpha = 0.65f).compositeOver(dynamicLight.secondaryContainer),
            resolved.outboundAttachmentBorder,
        )
        assertEquals(Color.Black.copy(alpha = 0.72f), resolved.mediaOverlay.container)
        assertEquals(Color.White, resolved.mediaOverlay.content)
        assertEquals(
            ColorPair(container = DarkColors.primary, content = DarkColors.onPrimary),
            resolved.mediaOverlay.accent,
        )
        assertEquals(StitchOutlineVariant, resolved.mediaOverlay.border)
    }

    @Test
    fun `resolveDynamicExtendedColors propagates dynamic dark scheme tokens`() {
        val dynamicDark =
            darkColorScheme(
                primary = Color(0xFF8AD6B5),
                onPrimary = Color(0xFF003827),
                primaryContainer = Color(0xFF00513B),
                onPrimaryContainer = Color(0xFFA6F2D1),
                secondaryContainer = Color(0xFF344C41),
                onSecondaryContainer = Color(0xFFCFE9DC),
                surfaceContainerLowest = Color(0xFF0A0F0D),
                surfaceContainerLow = Color(0xFF171D1A),
                outline = Color(0xFF89938D),
                outlineVariant = Color(0xFF3F4944),
                onSurfaceVariant = Color(0xFFBFC9C3),
                error = Color(0xFFF2B8B5),
            )

        val resolved =
            resolveDynamicExtendedColors(
                baseExtended = DarkExtendedColors,
                colorScheme = dynamicDark,
                isAmoled = false,
            )

        assertEquals(dynamicDark.surfaceContainerLowest, resolved.surfaceLowest)
        assertEquals(dynamicDark.surfaceContainerLow, resolved.surfaceContainerLow)
        assertEquals(dynamicDark.outlineVariant, resolved.cardBorder)
        assertEquals(dynamicDark.primaryContainer, resolved.primaryFixed)
        assertEquals(dynamicDark.onPrimaryContainer, resolved.onPrimaryFixed)
        assertEquals(dynamicDark.secondaryContainer, resolved.secondaryFixed)
        assertEquals(dynamicDark.onSecondaryContainer, resolved.onSecondaryFixed)
        assertEquals(dynamicDark.error, resolved.destructiveControlBorder)
        assertEquals(dynamicDark.primary, resolved.activeNavIndicatorBorder)
    }

    @Test
    fun `resolveAmoledColorScheme and resolveDynamicExtendedColors preserve pure black AMOLED surfaces`() {
        val dynamicDark =
            darkColorScheme(
                primary = Color(0xFF8AD6B5),
                onPrimary = Color(0xFF003827),
                primaryContainer = Color(0xFF00513B),
                onPrimaryContainer = Color(0xFFA6F2D1),
                secondaryContainer = Color(0xFF344C41),
                onSecondaryContainer = Color(0xFFCFE9DC),
                surface = Color(0xFF141816),
                background = Color(0xFF141816),
                surfaceContainerLowest = Color(0xFF0F1311),
                surfaceContainerLow = Color(0xFF1C201E),
                outline = Color(0xFF89938D),
                outlineVariant = Color(0xFF3F4944),
                error = Color(0xFFF2B8B5),
            )

        val amoledScheme = resolveAmoledColorScheme(dynamicDark)
        val amoledExtended =
            resolveDynamicExtendedColors(
                baseExtended = AmoledExtendedColors,
                colorScheme = amoledScheme,
                isAmoled = true,
            )

        assertEquals(Color.Black, amoledScheme.background)
        assertEquals(Color.Black, amoledScheme.surface)
        assertEquals(Color.Black, amoledScheme.surfaceContainerLowest)
        assertEquals(Color(0xFF0C0E0D), amoledScheme.surfaceContainerLow)
        assertEquals(Color.Black, amoledExtended.surfaceLowest)
        assertEquals(Color(0xFF0C0E0D), amoledExtended.surfaceContainerLow)
        assertEquals(dynamicDark.primary, amoledExtended.activeNavIndicatorBorder)
        assertEquals(dynamicDark.error, amoledExtended.destructiveControlBorder)
        assertEquals(dynamicDark.primaryContainer, amoledExtended.primaryFixed)
    }

    @Test
    fun `MySmsTheme provides MySmsShapes scale and preserves AMOLED pure black with dynamicColor`() {
        var capturedShapes: Shapes? = null
        var capturedSurfaceLowest: Color? = null
        var capturedSchemeSurface: Color? = null

        composeRule.setContent {
            MySmsTheme(
                themePreference = ThemePreference.AMOLED,
                dynamicColor = true,
            ) {
                capturedShapes = MaterialTheme.shapes
                capturedSurfaceLowest = LocalPrivateSmsExtendedColors.current.surfaceLowest
                capturedSchemeSurface = MaterialTheme.colorScheme.surface
            }
        }
        composeRule.waitForIdle()

        assertEquals(MySmsShapes, capturedShapes)
        assertEquals(RoundedCornerShape(6.dp), capturedShapes?.extraSmall)
        assertEquals(RoundedCornerShape(10.dp), capturedShapes?.small)
        assertEquals(RoundedCornerShape(12.dp), capturedShapes?.medium)
        assertEquals(RoundedCornerShape(16.dp), capturedShapes?.large)
        assertEquals(RoundedCornerShape(28.dp), capturedShapes?.extraLarge)
        assertEquals(Color.Black, capturedSurfaceLowest)
        assertEquals(Color.Black, capturedSchemeSurface)
    }

    @Test
    fun `topOnly preserves top corners and zeroes bottom corners`() {
        val topOnlyExtraLarge = MySmsShapes.extraLarge.topOnly()
        assertEquals(MySmsShapes.extraLarge.topStart, topOnlyExtraLarge.topStart)
        assertEquals(MySmsShapes.extraLarge.topEnd, topOnlyExtraLarge.topEnd)
        assertEquals(ZeroCornerSize, topOnlyExtraLarge.bottomStart)
        assertEquals(ZeroCornerSize, topOnlyExtraLarge.bottomEnd)

        val topOnlyLarge = MySmsShapes.large.topOnly()
        assertEquals(MySmsShapes.large.topStart, topOnlyLarge.topStart)
        assertEquals(MySmsShapes.large.topEnd, topOnlyLarge.topEnd)
        assertEquals(ZeroCornerSize, topOnlyLarge.bottomStart)
        assertEquals(ZeroCornerSize, topOnlyLarge.bottomEnd)
    }

    @Test
    fun `withTabularNumbers enables tnum while preserving receiver typography metrics`() {
        var labelSmallStyle: androidx.compose.ui.text.TextStyle? = null
        var labelMediumStyle: androidx.compose.ui.text.TextStyle? = null
        var titleSmallStyle: androidx.compose.ui.text.TextStyle? = null

        composeRule.setContent {
            MySmsTheme {
                labelSmallStyle = MaterialTheme.typography.labelSmall.withTabularNumbers()
                labelMediumStyle = MaterialTheme.typography.labelMedium.withTabularNumbers()
                titleSmallStyle = MaterialTheme.typography.titleSmall.withTabularNumbers()
            }
        }
        composeRule.waitForIdle()

        assertEquals("tnum", labelSmallStyle?.fontFeatureSettings)
        assertEquals(11.sp, labelSmallStyle?.fontSize)
        assertEquals(14.sp, labelSmallStyle?.lineHeight)
        assertEquals(FontWeight.Medium, labelSmallStyle?.fontWeight)

        assertEquals("tnum", labelMediumStyle?.fontFeatureSettings)
        assertEquals(12.sp, labelMediumStyle?.fontSize)
        assertEquals(16.sp, labelMediumStyle?.lineHeight)
        assertEquals(FontWeight.Medium, labelMediumStyle?.fontWeight)

        assertEquals("tnum", titleSmallStyle?.fontFeatureSettings)
        assertEquals(14.sp, titleSmallStyle?.fontSize)
        assertEquals(20.sp, titleSmallStyle?.lineHeight)
        assertEquals(FontWeight.SemiBold, titleSmallStyle?.fontWeight)
    }
}
