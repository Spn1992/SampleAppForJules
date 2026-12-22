package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import com.mysmsapp.privatesms.core.designsystem.theme.AmoledExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.DarkExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.LightExtendedColors
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

class OutboundQuoteContrastTest {
    @Test
    fun `outbound QuotedMessageCard reaches at least 4_5 contrast across Light, Dark, AMOLED, and all custom chat themes`() {
        val defaultPairs =
            listOf(
                "DEFAULT Light" to (LightExtendedColors.prominentContainer.content to LightExtendedColors.prominentContainer.container),
                "DEFAULT Dark" to (DarkExtendedColors.prominentContainer.content to DarkExtendedColors.prominentContainer.container),
                "DEFAULT AMOLED" to (AmoledExtendedColors.prominentContainer.content to AmoledExtendedColors.prominentContainer.container),
            )
        val customPairs =
            ChatThemeColor.entries
                .filter { it != ChatThemeColor.DEFAULT }
                .flatMap { theme ->
                    listOf(
                        "${theme.name} Light" to (theme.lightOutboundContent to theme.lightOutboundContainer),
                        "${theme.name} Dark/AMOLED" to (theme.darkOutboundContent to theme.darkOutboundContainer),
                    )
                }

        (defaultPairs + customPairs).forEach { (label, pair) ->
            val (contentColor, bubbleContainer) = pair
            val quoteContainer = contentColor.copy(alpha = 0.10f).compositeOver(bubbleContainer)
            val ratio = contrastRatio(contentColor, quoteContainer)
            assertTrue(
                "Expected outbound QuotedMessageCard contrast >= 4.5:1 for $label, got ${"%.2f".format(ratio)}:1",
                ratio >= 4.5,
            )
        }
    }

    private fun contrastRatio(
        foreground: Color,
        background: Color,
    ): Double {
        val l1 = luminance(foreground)
        val l2 = luminance(background)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    private fun luminance(color: Color): Double =
        0.2126 * linearize(color.red.toDouble()) +
            0.7152 * linearize(color.green.toDouble()) +
            0.0722 * linearize(color.blue.toDouble())

    private fun linearize(channel: Double): Double = if (channel <= 0.04045) channel / 12.92 else ((channel + 0.055) / 1.055).pow(2.4)
}
