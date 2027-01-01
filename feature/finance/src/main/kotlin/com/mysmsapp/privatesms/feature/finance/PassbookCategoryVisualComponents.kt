@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.finance

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.automirrored.outlined.TrendingUp
import androidx.compose.material.icons.outlined.AccountBalance
import androidx.compose.material.icons.outlined.Autorenew
import androidx.compose.material.icons.outlined.CardGiftcard
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FitnessCenter
import androidx.compose.material.icons.outlined.Flight
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LocalCafe
import androidx.compose.material.icons.outlined.MedicalServices
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Pets
import androidx.compose.material.icons.outlined.Restaurant
import androidx.compose.material.icons.outlined.Savings
import androidx.compose.material.icons.outlined.School
import androidx.compose.material.icons.outlined.ShoppingBag
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.Weekend
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusText
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveActionRow
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsTonalButton
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveMaxLines
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveTextOverflow
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import java.util.Locale

object PassbookCategoryVisualTestTags {
    const val GROUP_MANAGER_TOGGLE_CHIP = "passbook_category_group_manager_toggle"
    const val GROUP_MANAGER_SECTION = "passbook_category_group_manager_section"
    const val GROUP_NAME_INPUT = "passbook_category_group_name_input"
    const val GROUP_NAME_ERROR = "passbook_category_group_name_error"
    const val GROUP_ADD_BUTTON = "passbook_category_group_add_button"
    const val GROUP_DELETE_CONFIRM_DIALOG = "passbook_category_group_delete_dialog"
    const val GROUP_DELETE_CONFIRM_BUTTON = "passbook_category_group_delete_confirm"
    const val GROUP_DELETE_CANCEL_BUTTON = "passbook_category_group_delete_cancel"

    fun groupHeader(groupId: String): String = "passbook_category_group_header_$groupId"

    fun groupPickerChip(groupId: String): String = "passbook_category_group_pick_$groupId"

    fun iconPickerOption(iconKey: String): String = "passbook_category_icon_pick_$iconKey"

    fun colorPickerOption(colorToken: String): String = "passbook_category_color_pick_$colorToken"

    fun groupManageRow(groupId: String): String = "passbook_category_group_row_$groupId"

    fun groupRenameButton(groupId: String): String = "passbook_category_group_rename_$groupId"

    fun groupRenameInput(groupId: String): String = "passbook_category_group_rename_input_$groupId"

    fun groupRenameSaveButton(groupId: String): String = "passbook_category_group_rename_save_$groupId"

    fun groupRenameCancelButton(groupId: String): String = "passbook_category_group_rename_cancel_$groupId"

    fun groupIconPickerOption(iconKey: String): String = "passbook_category_group_icon_pick_$iconKey"

    fun groupRenameColorPickerOption(
        groupId: String,
        colorToken: String,
    ): String = "passbook_category_group_rename_color_pick_${groupId}_$colorToken"

    fun groupRenameIconPickerOption(
        groupId: String,
        iconKey: String,
    ): String = "passbook_category_group_rename_icon_pick_${groupId}_$iconKey"

    fun groupDeleteButton(groupId: String): String = "passbook_category_group_delete_$groupId"
}

/**
 * Theme-aware WCAG AA contrast-safe color pair for a Passbook category badge or swatch.
 */
data class PassbookCategoryColorSwatchColors(
    val container: Color,
    val content: Color,
    val accent: Color,
)

data class PassbookCategoryColorOption(
    val token: String,
    @StringRes val labelResId: Int,
    val lightContainer: Color,
    val lightContent: Color,
    val lightAccent: Color,
    val darkContainer: Color,
    val darkContent: Color,
    val darkAccent: Color,
) {
    fun resolve(isDarkTheme: Boolean): PassbookCategoryColorSwatchColors =
        if (isDarkTheme) {
            PassbookCategoryColorSwatchColors(
                container = darkContainer,
                content = darkContent,
                accent = darkAccent,
            )
        } else {
            PassbookCategoryColorSwatchColors(
                container = lightContainer,
                content = lightContent,
                accent = lightAccent,
            )
        }
}

data class PassbookCategoryIconOption(
    val key: String,
    @StringRes val labelResId: Int,
    val vector: ImageVector,
)

/**
 * Curated offline Material vector icon and WCAG AA theme-aware color token registry for Passbook
 * categories and parent category groups. Zero network assets or remote icon packs are used.
 */
object PassbookCategoryVisualPalette {
    val colorOptions: List<PassbookCategoryColorOption> =
        listOf(
            PassbookCategoryColorOption(
                token = "teal",
                labelResId = R.string.passbook_category_color_teal,
                lightContainer = Color(0xFFCCF2EC),
                lightContent = Color(0xFF00574B),
                lightAccent = Color(0xFF006D5B),
                darkContainer = Color(0xFF103F38),
                darkContent = Color(0xFF9DEAE0),
                darkAccent = Color(0xFF56CBB9),
            ),
            PassbookCategoryColorOption(
                token = "blue",
                labelResId = R.string.passbook_category_color_blue,
                lightContainer = Color(0xFFD4E6FF),
                lightContent = Color(0xFF0B4691),
                lightAccent = Color(0xFF1565C0),
                darkContainer = Color(0xFF14355C),
                darkContent = Color(0xFFA9CCFF),
                darkAccent = Color(0xFF70ACFF),
            ),
            PassbookCategoryColorOption(
                token = "indigo",
                labelResId = R.string.passbook_category_color_indigo,
                lightContainer = Color(0xFFDFDFFF),
                lightContent = Color(0xFF33308F),
                lightAccent = Color(0xFF3F51B5),
                darkContainer = Color(0xFF28275E),
                darkContent = Color(0xFFC4C3FF),
                darkAccent = Color(0xFF9594FF),
            ),
            PassbookCategoryColorOption(
                token = "purple",
                labelResId = R.string.passbook_category_color_purple,
                lightContainer = Color(0xFFF1DAFF),
                lightContent = Color(0xFF621B8A),
                lightAccent = Color(0xFF7B1FA2),
                darkContainer = Color(0xFF421E5C),
                darkContent = Color(0xFFE4B9FF),
                darkAccent = Color(0xFFC98AFF),
            ),
            PassbookCategoryColorOption(
                token = "rose",
                labelResId = R.string.passbook_category_color_rose,
                lightContainer = Color(0xFFFFD9E3),
                lightContent = Color(0xFF8C1438),
                lightAccent = Color(0xFFC2185B),
                darkContainer = Color(0xFF59192D),
                darkContent = Color(0xFFFFB2C7),
                darkAccent = Color(0xFFFF7A9F),
            ),
            PassbookCategoryColorOption(
                token = "amber",
                labelResId = R.string.passbook_category_color_amber,
                lightContainer = Color(0xFFFFE7B8),
                lightContent = Color(0xFF7A4400),
                lightAccent = Color(0xFFB26A00),
                darkContainer = Color(0xFF4D3208),
                darkContent = Color(0xFFFFCE7A),
                darkAccent = Color(0xFFFFB443),
            ),
            PassbookCategoryColorOption(
                token = "green",
                labelResId = R.string.passbook_category_color_green,
                lightContainer = Color(0xFFD4F2D9),
                lightContent = Color(0xFF145C24),
                lightAccent = Color(0xFF2E7D32),
                darkContainer = Color(0xFF153D1F),
                darkContent = Color(0xFFA3E8B0),
                darkAccent = Color(0xFF68CE7D),
            ),
            PassbookCategoryColorOption(
                token = "slate",
                labelResId = R.string.passbook_category_color_slate,
                lightContainer = Color(0xFFDFE6EE),
                lightContent = Color(0xFF334155),
                lightAccent = Color(0xFF475569),
                darkContainer = Color(0xFF2B3440),
                darkContent = Color(0xFFCBD5E1),
                darkAccent = Color(0xFF94A3B8),
            ),
        )

    private val colorOptionsByToken: Map<String, PassbookCategoryColorOption> =
        colorOptions.associateBy { it.token }

    val iconOptions: List<PassbookCategoryIconOption> =
        listOf(
            PassbookCategoryIconOption("restaurant", R.string.passbook_category_icon_restaurant, Icons.Outlined.Restaurant),
            PassbookCategoryIconOption(
                "receipt_long",
                R.string.passbook_category_icon_receipt_long,
                Icons.AutoMirrored.Outlined.ReceiptLong,
            ),
            PassbookCategoryIconOption("shopping_bag", R.string.passbook_category_icon_shopping_bag, Icons.Outlined.ShoppingBag),
            PassbookCategoryIconOption("flight", R.string.passbook_category_icon_flight, Icons.Outlined.Flight),
            PassbookCategoryIconOption("autorenew", R.string.passbook_category_icon_autorenew, Icons.Outlined.Autorenew),
            PassbookCategoryIconOption(
                "account_balance",
                R.string.passbook_category_icon_account_balance,
                Icons.Outlined.AccountBalance,
            ),
            PassbookCategoryIconOption(
                "trending_up",
                R.string.passbook_category_icon_trending_up,
                Icons.AutoMirrored.Outlined.TrendingUp,
            ),
            PassbookCategoryIconOption("swap_horiz", R.string.passbook_category_icon_swap_horiz, Icons.Outlined.SwapHoriz),
            PassbookCategoryIconOption("home", R.string.passbook_category_icon_home, Icons.Outlined.Home),
            PassbookCategoryIconOption("local_cafe", R.string.passbook_category_icon_local_cafe, Icons.Outlined.LocalCafe),
            PassbookCategoryIconOption("directions_car", R.string.passbook_category_icon_directions_car, Icons.Outlined.DirectionsCar),
            PassbookCategoryIconOption(
                "medical_services",
                R.string.passbook_category_icon_medical_services,
                Icons.Outlined.MedicalServices,
            ),
            PassbookCategoryIconOption("school", R.string.passbook_category_icon_school, Icons.Outlined.School),
            PassbookCategoryIconOption("fitness_center", R.string.passbook_category_icon_fitness_center, Icons.Outlined.FitnessCenter),
            PassbookCategoryIconOption("pets", R.string.passbook_category_icon_pets, Icons.Outlined.Pets),
            PassbookCategoryIconOption("card_giftcard", R.string.passbook_category_icon_card_giftcard, Icons.Outlined.CardGiftcard),
            PassbookCategoryIconOption("savings", R.string.passbook_category_icon_savings, Icons.Outlined.Savings),
            PassbookCategoryIconOption("weekend", R.string.passbook_category_icon_weekend, Icons.Outlined.Weekend),
            PassbookCategoryIconOption("category", R.string.passbook_category_icon_category, Icons.Outlined.Category),
            PassbookCategoryIconOption("more_horiz", R.string.passbook_category_icon_more_horiz, Icons.Outlined.MoreHoriz),
        )

    private val iconsByKey: Map<String, ImageVector> = iconOptions.associate { it.key to it.vector }

    fun resolveIcon(iconKey: String?): ImageVector {
        val normalized = iconKey?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return iconsByKey[normalized] ?: Icons.Outlined.Category
    }

    fun resolveColorOption(colorToken: String?): PassbookCategoryColorOption {
        val normalized = colorToken?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return colorOptionsByToken[normalized] ?: colorOptionsByToken.getValue(DEFAULT_CUSTOM_CATEGORY_COLOR_TOKEN)
    }

    @Composable
    fun resolveColors(colorToken: String?): PassbookCategoryColorSwatchColors {
        val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
        return resolveColorOption(colorToken).resolve(isDark)
    }
}

@Composable
internal fun localizedCategoryGroupLabel(group: PassbookCategoryGroup): String =
    when (group.id) {
        PassbookDefaultCategoryGroups.ESSENTIALS_ID -> stringResource(R.string.passbook_category_group_essentials)
        PassbookDefaultCategoryGroups.LIFESTYLE_ID -> stringResource(R.string.passbook_category_group_lifestyle)
        PassbookDefaultCategoryGroups.FINANCIAL_ID -> stringResource(R.string.passbook_category_group_financial)
        PassbookDefaultCategoryGroups.OTHER_ID -> stringResource(R.string.passbook_category_group_other)
        else -> group.label
    }

/**
 * Circular category icon badge with theme-aware WCAG AA container and foreground colors.
 */
@Composable
internal fun PassbookCategoryIconBadge(
    iconKey: String?,
    colorToken: String?,
    modifier: Modifier = Modifier,
    badgeSize: Dp = 24.dp,
    iconSize: Dp = 14.dp,
    contentDescription: String? = null,
) {
    val colors = PassbookCategoryVisualPalette.resolveColors(colorToken)
    Box(
        modifier =
            modifier
                .size(badgeSize)
                .clip(CircleShape)
                .background(colors.container),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = PassbookCategoryVisualPalette.resolveIcon(iconKey),
            contentDescription = contentDescription,
            tint = colors.content,
            modifier = Modifier.size(iconSize),
        )
    }
}

/**
 * Compact pill badge displaying a category's curated icon and label in its theme-aware palette.
 */
@Composable
internal fun PassbookCategoryPillBadge(
    label: String,
    iconKey: String,
    colorToken: String,
    modifier: Modifier = Modifier,
) {
    val colors = PassbookCategoryVisualPalette.resolveColors(colorToken)
    Surface(
        shape = CircleShape,
        color = colors.container,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = PassbookCategoryVisualPalette.resolveIcon(iconKey),
                contentDescription = null,
                tint = colors.content,
                modifier = Modifier.size(12.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = colors.content,
                maxLines = adaptiveMaxLines(standardMaxLines = 1),
                overflow = adaptiveTextOverflow(),
            )
        }
    }
}

/**
 * Grouped section header displaying a parent group's color swatch, icon, and accessible heading.
 */
@Composable
internal fun PassbookCategoryGroupSectionHeader(
    group: PassbookCategoryGroup,
    modifier: Modifier = Modifier,
) {
    val groupLabel = localizedCategoryGroupLabel(group)
    val colors = PassbookCategoryVisualPalette.resolveColors(group.colorToken)
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .semantics { heading() }
                .testTag(PassbookCategoryVisualTestTags.groupHeader(group.id)),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(colors.accent),
        )
        Icon(
            imageVector = PassbookCategoryVisualPalette.resolveIcon(group.iconKey),
            contentDescription = null,
            tint = colors.content,
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = groupLabel,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = adaptiveMaxLines(standardMaxLines = 1),
            overflow = adaptiveTextOverflow(),
        )
    }
}

/**
 * Inline picker for choosing a curated offline Material icon key.
 */
@Composable
internal fun PassbookCategoryIconPicker(
    selectedIconKey: String,
    colorToken: String,
    onSelectIconKey: (String) -> Unit,
    modifier: Modifier = Modifier,
    optionTestTag: (String) -> String = PassbookCategoryVisualTestTags::iconPickerOption,
) {
    val colors = PassbookCategoryVisualPalette.resolveColors(colorToken)
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = stringResource(R.string.passbook_category_icon_picker_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PassbookCategoryVisualPalette.iconOptions.forEach { option ->
                val isSelected = selectedIconKey.equals(option.key, ignoreCase = true)
                val optionLabel = stringResource(option.labelResId)
                val optionCd = stringResource(R.string.passbook_category_icon_option_cd, optionLabel)
                Box(
                    modifier =
                        Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(CircleShape)
                            .clickable(
                                role = Role.RadioButton,
                                onClick = { onSelectIconKey(option.key) },
                            ).semantics {
                                contentDescription = optionCd
                                selected = isSelected
                                role = Role.RadioButton
                            }.testTag(optionTestTag(option.key)),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier =
                            Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(
                                    if (isSelected) {
                                        colors.container
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainer
                                    },
                                ).border(
                                    width = if (isSelected) 2.dp else 1.dp,
                                    color =
                                        if (isSelected) {
                                            colors.accent
                                        } else {
                                            LocalPrivateSmsExtendedColors.current.controlBorder
                                        },
                                    shape = CircleShape,
                                ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = option.vector,
                            contentDescription = null,
                            tint = if (isSelected) colors.content else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Inline picker for choosing a WCAG AA contrast-safe category color token.
 */
@Composable
internal fun PassbookCategoryColorPicker(
    selectedColorToken: String,
    onSelectColorToken: (String) -> Unit,
    modifier: Modifier = Modifier,
    optionTestTag: (String) -> String = PassbookCategoryVisualTestTags::colorPickerOption,
) {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = stringResource(R.string.passbook_category_color_picker_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PassbookCategoryVisualPalette.colorOptions.forEach { option ->
                val isSelected = selectedColorToken.equals(option.token, ignoreCase = true)
                val resolved = option.resolve(isDark)
                val optionLabel = stringResource(option.labelResId)
                val optionCd = stringResource(R.string.passbook_category_color_option_cd, optionLabel)
                Box(
                    modifier =
                        Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(CircleShape)
                            .clickable(
                                role = Role.RadioButton,
                                onClick = { onSelectColorToken(option.token) },
                            ).semantics {
                                contentDescription = optionCd
                                selected = isSelected
                                role = Role.RadioButton
                            }.testTag(optionTestTag(option.token)),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier =
                            Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(resolved.container)
                                .border(
                                    width = if (isSelected) 2.5.dp else 1.dp,
                                    color =
                                        if (isSelected) {
                                            resolved.accent
                                        } else {
                                            LocalPrivateSmsExtendedColors.current.controlBorder
                                        },
                                    shape = CircleShape,
                                ),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Outlined.Check,
                                contentDescription = null,
                                tint = resolved.content,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Inline panel for creating a custom category with parent group, curated icon, and color swatch.
 */
@Suppress("LongMethod", "LongParameterList")
@Composable
internal fun PassbookCustomCategoryCreatorPanel(
    name: String,
    onNameChange: (String) -> Unit,
    selectedGroupId: String,
    onSelectGroupId: (String) -> Unit,
    selectedIconKey: String,
    onSelectIconKey: (String) -> Unit,
    selectedColorToken: String,
    onSelectColorToken: (String) -> Unit,
    availableGroups: List<PassbookCategoryGroup>,
    error: PassbookCustomCategoryValidationError?,
    onCreateClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val errorText =
        when (error) {
            PassbookCustomCategoryValidationError.EMPTY ->
                stringResource(R.string.passbook_custom_category_error_empty)
            PassbookCustomCategoryValidationError.DUPLICATE ->
                stringResource(R.string.passbook_custom_category_error_duplicate)
            PassbookCustomCategoryValidationError.LIMIT_REACHED ->
                stringResource(R.string.passbook_custom_category_error_limit)
            null -> null
        }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            AdaptiveActionRow(
                primaryAction = { primaryModifier ->
                    Row(
                        modifier = primaryModifier,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PassbookCategoryIconBadge(
                            iconKey = selectedIconKey,
                            colorToken = selectedColorToken,
                            badgeSize = 36.dp,
                            iconSize = 20.dp,
                        )
                        PrivateSmsLabeledTextField(
                            value = name,
                            onValueChange = onNameChange,
                            label = stringResource(R.string.passbook_custom_category_name_label),
                            placeholder = stringResource(R.string.passbook_custom_category_name_placeholder),
                            errorMessage = errorText,
                            errorTestTag = "custom_category_name_error",
                            singleLine = true,
                            modifier =
                                Modifier
                                    .weight(1f)
                                    .testTag("custom_category_name_input"),
                        )
                    }
                },
                secondaryAction = { secondaryModifier ->
                    PrivateSmsTonalButton(
                        onClick = onCreateClick,
                        modifier =
                            secondaryModifier
                                .heightIn(min = 48.dp)
                                .testTag("custom_category_create_button"),
                    ) {
                        Text(stringResource(R.string.passbook_custom_category_create_action))
                    }
                },
            )

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(R.string.passbook_category_group_picker_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    availableGroups.forEach { group ->
                        val isSelected = selectedGroupId == group.id
                        PrivateSmsFilterChip(
                            selected = isSelected,
                            onClick = { onSelectGroupId(group.id) },
                            label = { Text(localizedCategoryGroupLabel(group)) },
                            leadingIcon = {
                                PassbookCategoryIconBadge(
                                    iconKey = group.iconKey,
                                    colorToken = group.colorToken,
                                    badgeSize = 18.dp,
                                    iconSize = 12.dp,
                                )
                            },
                            role = Role.RadioButton,
                            modifier = Modifier.testTag(PassbookCategoryVisualTestTags.groupPickerChip(group.id)),
                        )
                    }
                }
            }

            PassbookCategoryColorPicker(
                selectedColorToken = selectedColorToken,
                onSelectColorToken = onSelectColorToken,
            )

            PassbookCategoryIconPicker(
                selectedIconKey = selectedIconKey,
                colorToken = selectedColorToken,
                onSelectIconKey = onSelectIconKey,
            )
        }
    }
}

private const val DEFAULT_CATEGORY_GROUP_COLOR_TOKEN: String = "teal"

/**
 * Inline manager for creating, renaming, and deleting custom parent category groups.
 * Deleting a custom group safely reassigns its child categories to [PassbookDefaultCategoryGroups.OTHER].
 */
@Suppress("LongMethod")
@Composable
internal fun PassbookCategoryGroupManagerSection(
    customGroups: List<PassbookCategoryGroup>,
    onAddCategoryGroup: (label: String, iconKey: String, colorToken: String) -> PassbookCategoryGroupSaveResult,
    onRenameCategoryGroup: (
        groupId: String,
        label: String,
        iconKey: String?,
        colorToken: String?,
    ) -> PassbookCategoryGroupSaveResult,
    onDeleteCategoryGroup: (groupId: String) -> Boolean,
    modifier: Modifier = Modifier,
) {
    var newGroupName by rememberSaveable { mutableStateOf("") }
    var newGroupIconKey by rememberSaveable { mutableStateOf(DEFAULT_CUSTOM_CATEGORY_ICON_KEY) }
    var newGroupColorToken by rememberSaveable { mutableStateOf(DEFAULT_CATEGORY_GROUP_COLOR_TOKEN) }
    var newGroupError by rememberSaveable { mutableStateOf<PassbookCategoryGroupValidationError?>(null) }
    var editingGroupId by rememberSaveable { mutableStateOf<String?>(null) }
    var editingGroupName by rememberSaveable { mutableStateOf("") }
    var editingGroupIconKey by rememberSaveable { mutableStateOf(DEFAULT_CUSTOM_CATEGORY_ICON_KEY) }
    var editingGroupColorToken by rememberSaveable { mutableStateOf(DEFAULT_CATEGORY_GROUP_COLOR_TOKEN) }
    var editingGroupError by rememberSaveable { mutableStateOf<PassbookCategoryGroupValidationError?>(null) }
    var pendingDeleteGroupId by rememberSaveable { mutableStateOf<String?>(null) }

    val resetEditingState = {
        editingGroupId = null
        editingGroupName = ""
        editingGroupIconKey = DEFAULT_CUSTOM_CATEGORY_ICON_KEY
        editingGroupColorToken = DEFAULT_CATEGORY_GROUP_COLOR_TOKEN
        editingGroupError = null
    }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(PassbookCategoryVisualTestTags.GROUP_MANAGER_SECTION),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.passbook_category_group_manage_title),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )

            AdaptiveActionRow(
                primaryAction = { primaryModifier ->
                    PrivateSmsLabeledTextField(
                        value = newGroupName,
                        onValueChange = {
                            newGroupName = it
                            newGroupError = null
                        },
                        label = stringResource(R.string.passbook_category_group_name_label),
                        placeholder = stringResource(R.string.passbook_category_group_name_placeholder),
                        errorMessage = newGroupError?.let { groupValidationErrorMessage(it) },
                        errorTestTag = PassbookCategoryVisualTestTags.GROUP_NAME_ERROR,
                        singleLine = true,
                        modifier =
                            primaryModifier
                                .testTag(PassbookCategoryVisualTestTags.GROUP_NAME_INPUT),
                    )
                },
                secondaryAction = { secondaryModifier ->
                    PrivateSmsTonalButton(
                        onClick = {
                            when (val result = onAddCategoryGroup(newGroupName, newGroupIconKey, newGroupColorToken)) {
                                is PassbookCategoryGroupSaveResult.Saved -> {
                                    newGroupName = ""
                                    newGroupIconKey = DEFAULT_CUSTOM_CATEGORY_ICON_KEY
                                    newGroupColorToken = DEFAULT_CATEGORY_GROUP_COLOR_TOKEN
                                    newGroupError = null
                                }

                                is PassbookCategoryGroupSaveResult.Invalid -> {
                                    newGroupError = result.error
                                }
                            }
                        },
                        modifier =
                            secondaryModifier
                                .heightIn(min = 48.dp)
                                .testTag(PassbookCategoryVisualTestTags.GROUP_ADD_BUTTON),
                    ) {
                        Text(stringResource(R.string.passbook_category_group_add_action))
                    }
                },
            )

            PassbookCategoryColorPicker(
                selectedColorToken = newGroupColorToken,
                onSelectColorToken = { newGroupColorToken = it },
            )

            PassbookCategoryIconPicker(
                selectedIconKey = newGroupIconKey,
                colorToken = newGroupColorToken,
                onSelectIconKey = { newGroupIconKey = it },
                optionTestTag = PassbookCategoryVisualTestTags::groupIconPickerOption,
            )

            if (customGroups.isEmpty()) {
                AccessibleInlineStatusText(
                    text = stringResource(R.string.passbook_category_group_empty_custom),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                customGroups.forEach { group ->
                    val isEditing = editingGroupId == group.id
                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .testTag(PassbookCategoryVisualTestTags.groupManageRow(group.id)),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (isEditing) {
                            PrivateSmsLabeledTextField(
                                value = editingGroupName,
                                onValueChange = {
                                    editingGroupName = it
                                    editingGroupError = null
                                },
                                label = stringResource(R.string.passbook_category_group_name_label),
                                errorMessage = editingGroupError?.let { groupValidationErrorMessage(it) },
                                singleLine = true,
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .testTag(PassbookCategoryVisualTestTags.groupRenameInput(group.id)),
                            )
                            PassbookCategoryColorPicker(
                                selectedColorToken = editingGroupColorToken,
                                onSelectColorToken = { editingGroupColorToken = it },
                                optionTestTag = { token ->
                                    PassbookCategoryVisualTestTags.groupRenameColorPickerOption(group.id, token)
                                },
                            )
                            PassbookCategoryIconPicker(
                                selectedIconKey = editingGroupIconKey,
                                colorToken = editingGroupColorToken,
                                onSelectIconKey = { editingGroupIconKey = it },
                                optionTestTag = { iconKey ->
                                    PassbookCategoryVisualTestTags.groupRenameIconPickerOption(group.id, iconKey)
                                },
                            )
                            AdaptiveActionRow {
                                TextButton(
                                    onClick = resetEditingState,
                                    modifier =
                                        Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag(PassbookCategoryVisualTestTags.groupRenameCancelButton(group.id)),
                                ) {
                                    Text(stringResource(R.string.passbook_cancel))
                                }
                                TextButton(
                                    onClick = {
                                        when (
                                            val result =
                                                onRenameCategoryGroup(
                                                    group.id,
                                                    editingGroupName,
                                                    editingGroupIconKey,
                                                    editingGroupColorToken,
                                                )
                                        ) {
                                            is PassbookCategoryGroupSaveResult.Saved -> {
                                                resetEditingState()
                                            }

                                            is PassbookCategoryGroupSaveResult.Invalid -> {
                                                editingGroupError = result.error
                                            }
                                        }
                                    },
                                    modifier =
                                        Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag(PassbookCategoryVisualTestTags.groupRenameSaveButton(group.id)),
                                ) {
                                    Text(stringResource(R.string.passbook_category_group_rename_save_action))
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    PassbookCategoryIconBadge(
                                        iconKey = group.iconKey,
                                        colorToken = group.colorToken,
                                        badgeSize = 24.dp,
                                        iconSize = 14.dp,
                                    )
                                    Text(
                                        text = group.label,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = adaptiveMaxLines(standardMaxLines = 1),
                                        overflow = adaptiveTextOverflow(),
                                    )
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    IconButton(
                                        onClick = {
                                            editingGroupId = group.id
                                            editingGroupName = group.label
                                            editingGroupIconKey = group.effectiveIconKey
                                            editingGroupColorToken = group.effectiveColorToken
                                            editingGroupError = null
                                        },
                                        modifier =
                                            Modifier
                                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                                .testTag(PassbookCategoryVisualTestTags.groupRenameButton(group.id)),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Edit,
                                            contentDescription =
                                                stringResource(
                                                    R.string.passbook_category_group_rename_cd,
                                                    group.label,
                                                ),
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                    IconButton(
                                        onClick = { pendingDeleteGroupId = group.id },
                                        modifier =
                                            Modifier
                                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                                .testTag(PassbookCategoryVisualTestTags.groupDeleteButton(group.id)),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.DeleteOutline,
                                            contentDescription =
                                                stringResource(
                                                    R.string.passbook_category_group_delete_cd,
                                                    group.label,
                                                ),
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val groupToDelete = pendingDeleteGroupId?.let { id -> customGroups.firstOrNull { it.id == id } }
    if (groupToDelete != null) {
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.passbook_category_group_delete_confirm_title, groupToDelete.label),
            impactSummary =
                stringResource(
                    R.string.passbook_category_group_delete_confirm_body,
                    groupToDelete.label,
                ),
            confirmLabel = stringResource(R.string.passbook_category_group_delete_confirm_action),
            cancelLabel = stringResource(R.string.passbook_cancel),
            onConfirm = {
                pendingDeleteGroupId = null
                if (editingGroupId == groupToDelete.id) {
                    resetEditingState()
                }
                onDeleteCategoryGroup(groupToDelete.id)
            },
            onDismiss = { pendingDeleteGroupId = null },
            dialogTestTag = PassbookCategoryVisualTestTags.GROUP_DELETE_CONFIRM_DIALOG,
            confirmTestTag = PassbookCategoryVisualTestTags.GROUP_DELETE_CONFIRM_BUTTON,
            dismissTestTag = PassbookCategoryVisualTestTags.GROUP_DELETE_CANCEL_BUTTON,
        )
    }
}

@Composable
private fun groupValidationErrorMessage(error: PassbookCategoryGroupValidationError): String =
    when (error) {
        PassbookCategoryGroupValidationError.EMPTY ->
            stringResource(R.string.passbook_category_group_error_empty)
        PassbookCategoryGroupValidationError.DUPLICATE ->
            stringResource(R.string.passbook_category_group_error_duplicate)
        PassbookCategoryGroupValidationError.LIMIT_REACHED ->
            stringResource(R.string.passbook_category_group_error_limit)
        PassbookCategoryGroupValidationError.BUILT_IN_IMMUTABLE ->
            stringResource(R.string.passbook_category_group_error_built_in)
        PassbookCategoryGroupValidationError.NOT_FOUND ->
            stringResource(R.string.passbook_category_group_error_not_found)
    }
