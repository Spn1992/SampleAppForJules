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
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SectionHeader(
            title = sectionTitle,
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
            if (nullOptionLabel != null) {
                val nullChipModifier =
                    if (nullOptionTestTag != null) {
                        Modifier.testTag(nullOptionTestTag)
                    } else {
                        Modifier
                    }
                PrivateSmsFilterChip(
                    selected = selectedCategoryKey == null,
                    onClick = { onSelectCategoryKey(null) },
                    label = { Text(nullOptionLabel) },
                    role = Role.RadioButton,
                    modifier = nullChipModifier,
                )
            }
            PassbookExpenseCategory.entries.forEach { category ->
                val builtInKey = PassbookCategoryKey.of(category)
                PrivateSmsFilterChip(
                    selected = selectedCategoryKey == builtInKey,
                    onClick = { onSelectCategoryKey(builtInKey) },
                    label = { Text(stringResource(category.labelResId)) },
                    role = Role.RadioButton,
                    modifier = Modifier.testTag(builtInCategoryTestTag(category)),
                )
            }
            customCategories.forEach { custom ->
                PrivateSmsFilterChip(
                    selected = selectedCategoryKey == custom.key,
                    onClick = { onSelectCategoryKey(custom.key) },
                    label = { Text(custom.label) },
                    role = Role.RadioButton,
                    modifier = Modifier.testTag(customCategoryTestTag(custom.key)),
                )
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
