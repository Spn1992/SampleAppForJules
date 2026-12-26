package com.mysmsapp.privatesms.feature.inbox

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveEqualButtonRow
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveLayoutDefaults
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsTonalButton
import com.mysmsapp.privatesms.core.designsystem.component.decorativeSemantics
import com.mysmsapp.privatesms.core.designsystem.component.shouldReflowAdaptiveLayout
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import kotlin.math.roundToInt

private val SHEET_HORIZONTAL_PADDING = 20.dp
private val SHEET_CONTENT_MIN_INLINE_WIDTH =
    AdaptiveLayoutDefaults.REFLOW_MIN_WIDTH - (SHEET_HORIZONTAL_PADDING * 2)
private val DIM_HEADER_MIN_INLINE_WIDTH = 280.dp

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

internal enum class ChatAppearanceSection {
    BUBBLE_COLOR,
    WALLPAPER,
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatThemeColorPickerSheet(
    selectedThemeColor: ChatThemeColor,
    onSelectThemeColor: (ChatThemeColor) -> Unit,
    onDismiss: () -> Unit,
    selectedWallpaper: ChatWallpaperConfig = ChatWallpaperConfig.DEFAULT,
    onSelectWallpaper: (ChatWallpaperConfig) -> Unit = {},
    onChooseWallpaperPhoto: (() -> Unit)? = null,
    onResetWallpaper: () -> Unit = {},
    isImportingWallpaperPhoto: Boolean = false,
    initialSection: ChatAppearanceSection = ChatAppearanceSection.BUBBLE_COLOR,
) {
    val colors = MaterialTheme.colorScheme
    val controlBorder = LocalPrivateSmsExtendedColors.current.controlBorder
    var activeSection by rememberSaveable(initialSection) { mutableStateOf(initialSection) }

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        allowScrimDismiss = true,
        testTag = "chat_theme_color_sheet",
        containerColor = colors.surfaceContainerLowest,
        scrollable = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = SHEET_HORIZONTAL_PADDING)
                    .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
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
            ChatAppearanceSectionTabs(
                activeSection = activeSection,
                onSelectSection = { activeSection = it },
                controlBorder = controlBorder,
            )

            when (activeSection) {
                ChatAppearanceSection.BUBBLE_COLOR -> {
                    ChatBubbleColorOptionsList(
                        selectedThemeColor = selectedThemeColor,
                        onSelectThemeColor = { preset ->
                            onSelectThemeColor(preset)
                            onDismiss()
                        },
                        controlBorder = controlBorder,
                    )
                }

                ChatAppearanceSection.WALLPAPER -> {
                    ChatWallpaperPickerSection(
                        selectedThemeColor = selectedThemeColor,
                        selectedWallpaper = selectedWallpaper,
                        onSelectWallpaper = onSelectWallpaper,
                        onChooseWallpaperPhoto = onChooseWallpaperPhoto,
                        onResetWallpaper = onResetWallpaper,
                        isImportingWallpaperPhoto = isImportingWallpaperPhoto,
                        controlBorder = controlBorder,
                    )
                }
            }
        }
    }
}

@Composable
private fun ChatAppearanceSectionTabs(
    activeSection: ChatAppearanceSection,
    onSelectSection: (ChatAppearanceSection) -> Unit,
    controlBorder: Color,
) {
    AdaptiveEqualButtonRow(
        modifier = Modifier.selectableGroup(),
        horizontalSpacing = 8.dp,
        verticalSpacing = 8.dp,
        minWidthForInline = SHEET_CONTENT_MIN_INLINE_WIDTH,
        maxFontScaleForInline = AdaptiveLayoutDefaults.REFLOW_FONT_SCALE,
        firstButton = { buttonModifier, _ ->
            ChatAppearanceSectionTab(
                label = stringResource(R.string.inbox_chat_appearance_tab_bubble_color),
                isSelected = activeSection == ChatAppearanceSection.BUBBLE_COLOR,
                controlBorder = controlBorder,
                onClick = { onSelectSection(ChatAppearanceSection.BUBBLE_COLOR) },
                modifier = buttonModifier.testTag("chat_appearance_tab_bubble_color"),
            )
        },
        secondButton = { buttonModifier, _ ->
            ChatAppearanceSectionTab(
                label = stringResource(R.string.inbox_chat_appearance_tab_wallpaper),
                isSelected = activeSection == ChatAppearanceSection.WALLPAPER,
                controlBorder = controlBorder,
                onClick = { onSelectSection(ChatAppearanceSection.WALLPAPER) },
                modifier = buttonModifier.testTag("chat_appearance_tab_wallpaper"),
            )
        },
    )
}

@Composable
private fun ChatAppearanceSectionTab(
    label: String,
    isSelected: Boolean,
    controlBorder: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (isSelected) colors.secondaryContainer else colors.surfaceContainerLow,
        border =
            BorderStroke(
                width = if (isSelected) 1.5.dp else 1.dp,
                color = if (isSelected) colors.primary else controlBorder,
            ),
        modifier =
            modifier
                .heightIn(min = 48.dp)
                .selectable(
                    selected = isSelected,
                    role = Role.Tab,
                    onClick = onClick,
                ),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = if (isSelected) colors.onSecondaryContainer else colors.onSurface,
            )
        }
    }
}

@Composable
private fun ChatBubbleColorOptionsList(
    selectedThemeColor: ChatThemeColor,
    onSelectThemeColor: (ChatThemeColor) -> Unit,
    controlBorder: Color,
) {
    val colors = MaterialTheme.colorScheme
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
                            onClick = { onSelectThemeColor(preset) },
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

@Composable
private fun ChatWallpaperPickerSection(
    selectedThemeColor: ChatThemeColor,
    selectedWallpaper: ChatWallpaperConfig,
    onSelectWallpaper: (ChatWallpaperConfig) -> Unit,
    onChooseWallpaperPhoto: (() -> Unit)?,
    onResetWallpaper: () -> Unit,
    isImportingWallpaperPhoto: Boolean,
    controlBorder: Color,
) {
    val colors = MaterialTheme.colorScheme
    val bubblePalette = resolveChatBubblePalette(selectedThemeColor)
    var draftDimAmount by remember(selectedWallpaper) { mutableStateOf<Float?>(null) }
    val previewWallpaper =
        if (draftDimAmount != null && !selectedWallpaper.isDefault) {
            selectedWallpaper.copy(dimAmount = ChatWallpaperConfig.sanitizeDimAmount(draftDimAmount!!))
        } else {
            selectedWallpaper
        }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ChatWallpaperLivePreview(
            wallpaper = previewWallpaper,
            bubblePalette = bubblePalette,
            controlBorder = controlBorder,
        )

        val choosePhotoCd =
            stringResource(
                if (isImportingWallpaperPhoto) {
                    R.string.inbox_wallpaper_importing_photo_cd
                } else {
                    R.string.inbox_wallpaper_choose_photo_cd
                },
            )
        val resetCd = stringResource(R.string.inbox_wallpaper_reset_default_cd)
        AdaptiveEqualButtonRow(
            horizontalSpacing = 8.dp,
            verticalSpacing = 8.dp,
            minWidthForInline = SHEET_CONTENT_MIN_INLINE_WIDTH,
            maxFontScaleForInline = AdaptiveLayoutDefaults.REFLOW_FONT_SCALE,
            firstButton = { buttonModifier, _ ->
                PrivateSmsTonalButton(
                    onClick = { onChooseWallpaperPhoto?.invoke() },
                    enabled = onChooseWallpaperPhoto != null && !isImportingWallpaperPhoto,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier =
                        buttonModifier
                            .heightIn(min = 48.dp)
                            .semantics {
                                contentDescription = choosePhotoCd
                                if (isImportingWallpaperPhoto) {
                                    liveRegion = LiveRegionMode.Polite
                                }
                            }.testTag("chat_wallpaper_choose_photo_button"),
                ) {
                    if (isImportingWallpaperPhoto) {
                        AccessibleProgressIndicator(
                            contentDescription = choosePhotoCd,
                            variant = AccessibleProgressIndicatorVariant.Circular,
                            strokeWidth = 2.dp,
                            modifier =
                                Modifier
                                    .size(18.dp)
                                    .testTag("chat_wallpaper_importing_photo_indicator")
                                    .decorativeSemantics(),
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.Image,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text =
                            stringResource(
                                if (isImportingWallpaperPhoto) {
                                    R.string.inbox_wallpaper_importing_photo
                                } else {
                                    R.string.inbox_wallpaper_choose_photo
                                },
                            ),
                    )
                }
            },
            secondButton = { buttonModifier, _ ->
                OutlinedButton(
                    onClick = onResetWallpaper,
                    enabled = !selectedWallpaper.isDefault,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier =
                        buttonModifier
                            .heightIn(min = 48.dp)
                            .semantics { contentDescription = resetCd }
                            .testTag("chat_wallpaper_reset_button"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.RestartAlt,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(text = stringResource(R.string.inbox_wallpaper_reset_default))
                }
            },
        )

        ChatWallpaperDarkDimControls(
            wallpaper = previewWallpaper,
            onUpdateWallpaper = { updated ->
                draftDimAmount = null
                onSelectWallpaper(updated)
            },
            controlBorder = controlBorder,
            onPreviewDimAmount = { next ->
                draftDimAmount = ChatWallpaperConfig.sanitizeDimAmount(next)
            },
            onCommitDimAmount = {
                val committed = ChatWallpaperConfig.sanitizeDimAmount(draftDimAmount ?: selectedWallpaper.sanitizedDimAmount)
                draftDimAmount = null
                onSelectWallpaper(selectedWallpaper.copy(dimAmount = committed))
            },
        )

        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val defaultCd = stringResource(R.string.inbox_wallpaper_default_cd)
            ChatWallpaperSwatchCard(
                label = stringResource(R.string.inbox_wallpaper_default),
                accessibilityLabel = defaultCd,
                isSelected = selectedWallpaper.isDefault,
                previewWallpaper = ChatWallpaperConfig.DEFAULT,
                controlBorder = controlBorder,
                onClick = onResetWallpaper,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("chat_wallpaper_default"),
            )

            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val reflow =
                    shouldReflowAdaptiveLayout(
                        maxWidth = maxWidth,
                        fontScale = LocalDensity.current.fontScale,
                        minWidthForInline = SHEET_CONTENT_MIN_INLINE_WIDTH,
                        maxFontScaleForInline = AdaptiveLayoutDefaults.REFLOW_FONT_SCALE,
                    )
                val solidColumns = if (reflow) 1 else 3
                val dualColumns = if (reflow) 1 else 2

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = stringResource(R.string.inbox_wallpaper_section_solids),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.onSurface,
                        modifier = Modifier.semantics { heading() },
                    )
                    ChatWallpaperSwatchGrid(
                        presets = ChatWallpaperSolidPreset.entries,
                        columns = solidColumns,
                        labelResProvider = { it.labelRes },
                        isSelectedProvider = { preset ->
                            selectedWallpaper.kind == ChatWallpaperKind.SOLID &&
                                selectedWallpaper.presetId == preset.storageId
                        },
                        previewWallpaperProvider = { preset ->
                            ChatWallpaperConfig.solid(preset, dimInDarkTheme = false)
                        },
                        testTagProvider = { preset -> "chat_wallpaper_solid_${preset.name}" },
                        controlBorder = controlBorder,
                        onSelectPreset = { preset ->
                            onSelectWallpaper(
                                ChatWallpaperConfig.solid(
                                    preset = preset,
                                    dimInDarkTheme = selectedWallpaper.dimInDarkTheme,
                                    dimAmount = selectedWallpaper.sanitizedDimAmount,
                                ),
                            )
                        },
                    )

                    Text(
                        text = stringResource(R.string.inbox_wallpaper_section_gradients),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.onSurface,
                        modifier = Modifier.semantics { heading() },
                    )
                    ChatWallpaperSwatchGrid(
                        presets = ChatWallpaperGradientPreset.entries,
                        columns = dualColumns,
                        labelResProvider = { it.labelRes },
                        isSelectedProvider = { preset ->
                            selectedWallpaper.kind == ChatWallpaperKind.GRADIENT &&
                                selectedWallpaper.presetId == preset.storageId
                        },
                        previewWallpaperProvider = { preset ->
                            ChatWallpaperConfig.gradient(preset, dimInDarkTheme = false)
                        },
                        testTagProvider = { preset -> "chat_wallpaper_gradient_${preset.name}" },
                        controlBorder = controlBorder,
                        onSelectPreset = { preset ->
                            onSelectWallpaper(
                                ChatWallpaperConfig.gradient(
                                    preset = preset,
                                    dimInDarkTheme = selectedWallpaper.dimInDarkTheme,
                                    dimAmount = selectedWallpaper.sanitizedDimAmount,
                                ),
                            )
                        },
                    )

                    Text(
                        text = stringResource(R.string.inbox_wallpaper_section_patterns),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.onSurface,
                        modifier = Modifier.semantics { heading() },
                    )
                    ChatWallpaperSwatchGrid(
                        presets = ChatWallpaperPatternPreset.entries,
                        columns = dualColumns,
                        labelResProvider = { it.labelRes },
                        isSelectedProvider = { preset ->
                            selectedWallpaper.kind == ChatWallpaperKind.PATTERN &&
                                selectedWallpaper.presetId == preset.storageId
                        },
                        previewWallpaperProvider = { preset ->
                            ChatWallpaperConfig.pattern(preset, dimInDarkTheme = false)
                        },
                        testTagProvider = { preset -> "chat_wallpaper_pattern_${preset.name}" },
                        controlBorder = controlBorder,
                        onSelectPreset = { preset ->
                            onSelectWallpaper(
                                ChatWallpaperConfig.pattern(
                                    preset = preset,
                                    dimInDarkTheme = selectedWallpaper.dimInDarkTheme,
                                    dimAmount = selectedWallpaper.sanitizedDimAmount,
                                ),
                            )
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun <T> ChatWallpaperSwatchGrid(
    presets: List<T>,
    columns: Int,
    labelResProvider: (T) -> Int,
    isSelectedProvider: (T) -> Boolean,
    previewWallpaperProvider: (T) -> ChatWallpaperConfig,
    testTagProvider: (T) -> String,
    controlBorder: Color,
    onSelectPreset: (T) -> Unit,
) {
    presets.chunked(columns).forEach { rowPresets ->
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            rowPresets.forEach { preset ->
                val label = stringResource(labelResProvider(preset))
                ChatWallpaperSwatchCard(
                    label = label,
                    accessibilityLabel = stringResource(R.string.inbox_wallpaper_swatch_cd_format, label),
                    isSelected = isSelectedProvider(preset),
                    previewWallpaper = previewWallpaperProvider(preset),
                    controlBorder = controlBorder,
                    onClick = { onSelectPreset(preset) },
                    modifier =
                        Modifier
                            .weight(1f)
                            .testTag(testTagProvider(preset)),
                )
            }
            repeat(columns - rowPresets.size) {
                Spacer(modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun ChatWallpaperLivePreview(
    wallpaper: ChatWallpaperConfig,
    bubblePalette: ResolvedChatBubblePalette,
    controlBorder: Color,
) {
    val colors = MaterialTheme.colorScheme
    val previewCd = stringResource(R.string.inbox_wallpaper_preview_cd)
    Surface(
        shape = MaterialTheme.shapes.large,
        color = colors.surface,
        border = BorderStroke(1.dp, controlBorder),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 148.dp)
                .semantics(mergeDescendants = true) { contentDescription = previewCd }
                .testTag("chat_wallpaper_preview"),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 148.dp),
            contentAlignment = Alignment.Center,
        ) {
            ConversationWallpaperLayer(
                wallpaper = wallpaper,
                modifier = Modifier.matchParentSize(),
            )
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
            ) {
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        color = colors.surfaceContainerHigh,
                        shape = CircleShape,
                        border = BorderStroke(1.dp, controlBorder),
                    ) {
                        Text(
                            text = stringResource(R.string.inbox_date_today),
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.onSurface,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp),
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Start,
                ) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = bubblePalette.incomingContainer,
                        border = BorderStroke(1.dp, controlBorder),
                    ) {
                        Text(
                            text = stringResource(R.string.inbox_wallpaper_preview_incoming),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurface,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = bubblePalette.outboundContainer,
                    ) {
                        Text(
                            text = stringResource(R.string.inbox_wallpaper_preview_outgoing),
                            style = MaterialTheme.typography.bodySmall,
                            color = bubblePalette.outboundContent,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun ChatWallpaperDarkDimControls(
    wallpaper: ChatWallpaperConfig,
    onUpdateWallpaper: (ChatWallpaperConfig) -> Unit,
    controlBorder: Color,
    onPreviewDimAmount: ((Float) -> Unit)? = null,
    onCommitDimAmount: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val isDarkTheme = colors.surface.luminance() < 0.5f
    var localDraftDimAmount by remember(wallpaper) { mutableStateOf<Float?>(null) }
    val effectiveDimAmount =
        if (onPreviewDimAmount != null) {
            wallpaper.sanitizedDimAmount
        } else {
            localDraftDimAmount ?: wallpaper.sanitizedDimAmount
        }
    val dimPercent = (effectiveDimAmount * 100f).roundToInt()
    val dimPercentText = stringResource(R.string.inbox_wallpaper_dim_percent_format, dimPercent)
    val dimSliderLabel = stringResource(R.string.inbox_wallpaper_dim_slider_label)

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = colors.surfaceContainerLow,
        border = BorderStroke(1.dp, controlBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .toggleable(
                            value = wallpaper.dimInDarkTheme,
                            enabled = !wallpaper.isDefault,
                            role = Role.Switch,
                            onValueChange = { enabled ->
                                localDraftDimAmount = null
                                onUpdateWallpaper(wallpaper.copy(dimInDarkTheme = enabled))
                            },
                        ).testTag("chat_wallpaper_dim_toggle"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.inbox_wallpaper_dim_dark_title),
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = colors.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.inbox_wallpaper_dim_dark_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = wallpaper.dimInDarkTheme,
                    onCheckedChange = null,
                    enabled = !wallpaper.isDefault,
                )
            }

            if (!wallpaper.isDefault) {
                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    val reflowDimHeader =
                        shouldReflowAdaptiveLayout(
                            maxWidth = maxWidth,
                            fontScale = LocalDensity.current.fontScale,
                            minWidthForInline = DIM_HEADER_MIN_INLINE_WIDTH,
                            maxFontScaleForInline = AdaptiveLayoutDefaults.REFLOW_FONT_SCALE,
                        )
                    if (reflowDimHeader) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = dimSliderLabel,
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.onSurfaceVariant,
                                modifier = Modifier.testTag("chat_wallpaper_dim_slider_label"),
                            )
                            Text(
                                text = dimPercentText,
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.onSurface,
                                modifier = Modifier.testTag("chat_wallpaper_dim_percent"),
                            )
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = dimSliderLabel,
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.onSurfaceVariant,
                                modifier =
                                    Modifier
                                        .weight(1f)
                                        .testTag("chat_wallpaper_dim_slider_label"),
                            )
                            Text(
                                text = dimPercentText,
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.onSurface,
                                modifier = Modifier.testTag("chat_wallpaper_dim_percent"),
                            )
                        }
                    }
                }
                Slider(
                    value = effectiveDimAmount,
                    onValueChange = { next ->
                        val sanitized = ChatWallpaperConfig.sanitizeDimAmount(next)
                        if (onPreviewDimAmount != null) {
                            onPreviewDimAmount(sanitized)
                        } else {
                            localDraftDimAmount = sanitized
                        }
                    },
                    onValueChangeFinished = {
                        if (onCommitDimAmount != null) {
                            onCommitDimAmount()
                        } else {
                            val committed =
                                ChatWallpaperConfig.sanitizeDimAmount(localDraftDimAmount ?: wallpaper.sanitizedDimAmount)
                            localDraftDimAmount = null
                            onUpdateWallpaper(wallpaper.copy(dimAmount = committed))
                        }
                    },
                    valueRange = ChatWallpaperConfig.MIN_DARK_DIM_AMOUNT..ChatWallpaperConfig.MAX_DARK_DIM_AMOUNT,
                    enabled = wallpaper.dimInDarkTheme,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .semantics {
                                contentDescription = dimSliderLabel
                                stateDescription = dimPercentText
                            }.testTag("chat_wallpaper_dim_slider"),
                )
                if (!isDarkTheme) {
                    Text(
                        text = stringResource(R.string.inbox_wallpaper_dim_light_theme_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.testTag("chat_wallpaper_dim_light_theme_caption"),
                    )
                }
            }
        }
    }
}

@Composable
private fun ChatWallpaperSwatchCard(
    label: String,
    accessibilityLabel: String,
    isSelected: Boolean,
    previewWallpaper: ChatWallpaperConfig,
    controlBorder: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = colors.surfaceContainerLow,
        border =
            BorderStroke(
                width = if (isSelected) 2.dp else 1.dp,
                color = if (isSelected) colors.primary else controlBorder,
            ),
        modifier =
            modifier
                .heightIn(min = 56.dp)
                .clip(MaterialTheme.shapes.medium)
                .selectable(
                    selected = isSelected,
                    role = Role.RadioButton,
                    onClick = onClick,
                ).semantics {
                    contentDescription = accessibilityLabel
                },
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (!previewWallpaper.isDefault) {
                ConversationWallpaperLayer(
                    wallpaper = previewWallpaper,
                    modifier = Modifier.matchParentSize(),
                )
            }
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = if (isSelected) colors.secondaryContainer else colors.surfaceContainerHigh,
                border = BorderStroke(1.dp, if (isSelected) colors.primary else controlBorder),
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (isSelected) {
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = null,
                            tint = colors.onSecondaryContainer,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = if (isSelected) colors.onSecondaryContainer else colors.onSurface,
                    )
                }
            }
        }
    }
}
