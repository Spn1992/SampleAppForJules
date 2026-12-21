package com.mysmsapp.privatesms.feature.inbox

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors

/**
 * Per-conversation bubble color theme presets persisted on device in encrypted `AppMetadataDao`.
 */
@Suppress("LongParameterList")
enum class ChatThemeColor(
    val storageValue: String,
    @StringRes val labelRes: Int,
    val lightOutboundContainer: Color,
    val lightOutboundContent: Color,
    val darkOutboundContainer: Color,
    val darkOutboundContent: Color,
    val lightIncomingAccent: Color,
    val darkIncomingAccent: Color,
    val swatchColor: Color,
) {
    DEFAULT(
        storageValue = "DEFAULT",
        labelRes = R.string.inbox_chat_theme_default,
        lightOutboundContainer = Color.Unspecified,
        lightOutboundContent = Color.Unspecified,
        darkOutboundContainer = Color.Unspecified,
        darkOutboundContent = Color.Unspecified,
        lightIncomingAccent = Color.Unspecified,
        darkIncomingAccent = Color.Unspecified,
        swatchColor = Color(0xFF1565C0),
    ),
    OCEAN(
        storageValue = "OCEAN",
        labelRes = R.string.inbox_chat_theme_ocean,
        lightOutboundContainer = Color(0xFF005B96),
        lightOutboundContent = Color(0xFFFFFFFF),
        darkOutboundContainer = Color(0xFF1A4B73),
        darkOutboundContent = Color(0xFFE6F4FF),
        lightIncomingAccent = Color(0xFFE7F3FC),
        darkIncomingAccent = Color(0xFF172836),
        swatchColor = Color(0xFF006BA6),
    ),
    FOREST(
        storageValue = "FOREST",
        labelRes = R.string.inbox_chat_theme_forest,
        lightOutboundContainer = Color(0xFF1B5E3A),
        lightOutboundContent = Color(0xFFFFFFFF),
        darkOutboundContainer = Color(0xFF1D4E35),
        darkOutboundContent = Color(0xFFE2F7EC),
        lightIncomingAccent = Color(0xFFE8F5EE),
        darkIncomingAccent = Color(0xFF16291F),
        swatchColor = Color(0xFF217A4B),
    ),
    PLUM(
        storageValue = "PLUM",
        labelRes = R.string.inbox_chat_theme_plum,
        lightOutboundContainer = Color(0xFF5E2B8A),
        lightOutboundContent = Color(0xFFFFFFFF),
        darkOutboundContainer = Color(0xFF4A2570),
        darkOutboundContent = Color(0xFFF3E8FF),
        lightIncomingAccent = Color(0xFFF2EBF9),
        darkIncomingAccent = Color(0xFF251A31),
        swatchColor = Color(0xFF6F35A3),
    ),
    SUNSET(
        storageValue = "SUNSET",
        labelRes = R.string.inbox_chat_theme_sunset,
        lightOutboundContainer = Color(0xFF9E3B00),
        lightOutboundContent = Color(0xFFFFFFFF),
        darkOutboundContainer = Color(0xFF7A310A),
        darkOutboundContent = Color(0xFFFFEFE5),
        lightIncomingAccent = Color(0xFFFDF0E7),
        darkIncomingAccent = Color(0xFF301E15),
        swatchColor = Color(0xFFC24A08),
    ),
    BERRY(
        storageValue = "BERRY",
        labelRes = R.string.inbox_chat_theme_berry,
        lightOutboundContainer = Color(0xFF8E1D4F),
        lightOutboundContent = Color(0xFFFFFFFF),
        darkOutboundContainer = Color(0xFF6E1A40),
        darkOutboundContent = Color(0xFFFFE9F2),
        lightIncomingAccent = Color(0xFFFBEBF2),
        darkIncomingAccent = Color(0xFF2E1722),
        swatchColor = Color(0xFFAD2460),
    ),
    SLATE(
        storageValue = "SLATE",
        labelRes = R.string.inbox_chat_theme_slate,
        lightOutboundContainer = Color(0xFF37474F),
        lightOutboundContent = Color(0xFFFFFFFF),
        darkOutboundContainer = Color(0xFF34434A),
        darkOutboundContent = Color(0xFFECEFF1),
        lightIncomingAccent = Color(0xFFECEFF1),
        darkIncomingAccent = Color(0xFF1E262A),
        swatchColor = Color(0xFF455A64),
    ),
    ;

    companion object {
        fun fromStorageValue(raw: String?): ChatThemeColor =
            entries.firstOrNull { it.storageValue.equals(raw?.trim(), ignoreCase = true) }
                ?: DEFAULT
    }
}

@Immutable
internal data class ResolvedChatBubblePalette(
    val outboundContainer: Color,
    val outboundContent: Color,
    val incomingContainer: Color,
)

@Composable
internal fun resolveChatBubblePalette(themeColor: ChatThemeColor): ResolvedChatBubblePalette {
    val colors = MaterialTheme.colorScheme
    val extended = LocalPrivateSmsExtendedColors.current
    if (themeColor == ChatThemeColor.DEFAULT) {
        return ResolvedChatBubblePalette(
            outboundContainer = extended.prominentContainer.container,
            outboundContent = extended.prominentContainer.content,
            incomingContainer = colors.surfaceContainerHigh,
        )
    }
    val isDark = colors.surface.luminance() < 0.5f
    return ResolvedChatBubblePalette(
        outboundContainer = if (isDark) themeColor.darkOutboundContainer else themeColor.lightOutboundContainer,
        outboundContent = if (isDark) themeColor.darkOutboundContent else themeColor.lightOutboundContent,
        incomingContainer = if (isDark) themeColor.darkIncomingAccent else themeColor.lightIncomingAccent,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatThemeColorPickerSheet(
    selectedThemeColor: ChatThemeColor,
    onSelectThemeColor: (ChatThemeColor) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val controlBorder = LocalPrivateSmsExtendedColors.current.controlBorder

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        allowScrimDismiss = true,
        testTag = "chat_theme_color_sheet",
        containerColor = colors.surfaceContainerLowest,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.inbox_chat_theme_sheet_title),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.inbox_chat_theme_sheet_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
            Column(
                modifier = Modifier.selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ChatThemeColor.entries.forEach { preset ->
                    val isSelected = preset == selectedThemeColor
                    val swatch =
                        if (preset == ChatThemeColor.DEFAULT) {
                            colors.primary
                        } else {
                            preset.swatchColor
                        }
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = if (isSelected) colors.secondaryContainer else colors.surfaceContainerLow,
                        border =
                            BorderStroke(
                                width = if (isSelected) 1.5.dp else 1.dp,
                                color = if (isSelected) colors.primary else controlBorder,
                            ),
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .selectable(
                                    selected = isSelected,
                                    role = Role.RadioButton,
                                    onClick = {
                                        onSelectThemeColor(preset)
                                        onDismiss()
                                    },
                                ).testTag("chat_theme_color_${preset.name}"),
                    ) {
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            val swatchBorderColor =
                                if (isSelected) {
                                    colors.onSecondaryContainer
                                } else {
                                    colors.outline
                                }
                            Box(
                                modifier =
                                    Modifier
                                        .size(28.dp)
                                        .background(color = swatch, shape = CircleShape)
                                        .border(
                                            width = if (isSelected) 2.dp else 1.5.dp,
                                            color = swatchBorderColor,
                                            shape = CircleShape,
                                        ),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Filled.Check,
                                        contentDescription = null,
                                        tint = if (preset == ChatThemeColor.DEFAULT) colors.onPrimary else Color.White,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                            Text(
                                text = stringResource(preset.labelRes),
                                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                                color = if (isSelected) colors.onSecondaryContainer else colors.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }
}
