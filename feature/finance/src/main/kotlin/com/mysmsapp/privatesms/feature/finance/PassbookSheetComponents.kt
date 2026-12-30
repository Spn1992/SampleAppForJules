package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader

@Suppress("LongParameterList")
@Composable
internal fun PassbookCategoryRadioSelector(
    sectionTitle: String,
    nullOptionLabel: String?,
    selectedCategoryKey: PassbookCategoryKey?,
    onSelectCategoryKey: (PassbookCategoryKey?) -> Unit,
    customCategories: List<PassbookCustomCategory>,
    nullOptionTestTag: String? = null,
    builtInCategoryTestTag: (PassbookExpenseCategory) -> String,
    customCategoryTestTag: (PassbookCategoryKey) -> String,
    modifier: Modifier = Modifier,
    customCategoryGroups: List<PassbookCategoryGroup> = emptyList(),
) {
    val groupedSections = groupPassbookCategoriesByParent(customCategories, customCategoryGroups)
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SectionHeader(
            title = sectionTitle,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (nullOptionLabel != null) {
            val nullChipModifier =
                if (nullOptionTestTag != null) {
                    Modifier.testTag(nullOptionTestTag)
                } else {
                    Modifier
                }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PrivateSmsFilterChip(
                    selected = selectedCategoryKey == null,
                    onClick = { onSelectCategoryKey(null) },
                    label = { Text(nullOptionLabel) },
                    role = Role.RadioButton,
                    modifier = nullChipModifier,
                )
            }
        }
        groupedSections.forEach { section ->
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PassbookCategoryGroupSectionHeader(group = section.group)
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    section.categories.forEach { resolved ->
                        val builtIn = resolved.builtIn
                        val chipLabel = builtIn?.let { stringResource(it.labelResId) } ?: resolved.label
                        val chipTag =
                            if (builtIn != null) {
                                builtInCategoryTestTag(builtIn)
                            } else {
                                customCategoryTestTag(resolved.key)
                            }
                        PrivateSmsFilterChip(
                            selected = selectedCategoryKey == resolved.key,
                            onClick = { onSelectCategoryKey(resolved.key) },
                            label = { Text(chipLabel) },
                            leadingIcon = {
                                PassbookCategoryIconBadge(
                                    iconKey = resolved.iconKey,
                                    colorToken = resolved.colorToken,
                                    badgeSize = 18.dp,
                                    iconSize = 12.dp,
                                )
                            },
                            role = Role.RadioButton,
                            modifier = Modifier.testTag(chipTag),
                        )
                    }
                }
            }
        }
    }
}

@Suppress("LongParameterList")
@Composable
internal fun PassbookSheetActionFooter(
    primaryLabel: String,
    onDismiss: () -> Unit,
    onPrimaryClick: () -> Unit,
    cancelButtonTestTag: String,
    primaryButtonTestTag: String,
    modifier: Modifier = Modifier,
    cancelLabel: String = stringResource(R.string.passbook_cancel),
    primaryEnabled: Boolean = true,
    leadingAction: (@Composable () -> Unit)? = null,
) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        leadingAction?.invoke()
        TextButton(
            onClick = onDismiss,
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag(cancelButtonTestTag),
        ) {
            Text(cancelLabel)
        }
        Button(
            onClick = onPrimaryClick,
            enabled = primaryEnabled,
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag(primaryButtonTestTag),
        ) {
            Text(primaryLabel)
        }
    }
}
