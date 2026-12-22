package com.mysmsapp.privatesms.feature.onboarding

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.localizedLabel
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.OtpRetentionWindow

private val QUICK_SETUP_INBOX_TAB_OPTIONS =
    listOf(
        InboxFilterTab.ALL_MESSAGES,
        InboxFilterTab.PERSONAL,
        InboxFilterTab.TRANSACTIONS,
        InboxFilterTab.PROMOTIONS,
        InboxFilterTab.STARRED,
    )

internal data class QuickSetupCallbacks(
    val onFinishClick: () -> Unit = {},
    val onSkipClick: () -> Unit = {},
    val onBackClick: () -> Unit = {},
    val onSelectThemePreference: (ThemePreference) -> Unit = {},
    val onSelectDefaultInboxTab: (InboxFilterTab) -> Unit = {},
    val onSelectOtpRetentionWindow: (OtpRetentionWindow) -> Unit = {},
    val onToggleHideNotificationPreviews: (Boolean) -> Unit = {},
    val onToggleWholeAppFlagSecure: (Boolean) -> Unit = {},
    val onToggleHidePassbookBalances: (Boolean) -> Unit = {},
)

@Composable
internal fun QuickSetupStepScreen(
    uiState: OnboardingUiState,
    callbacks: QuickSetupCallbacks,
    modifier: Modifier = Modifier,
) {
    val prefs = uiState.quickSetup
    MySmsTheme(themePreference = prefs.themePreference) {
        OnboardingStepScaffold(
            stepLabel = uiState.stepLabel.asString(),
            headline = stringResource(R.string.onboarding_quick_setup_headline),
            body = stringResource(R.string.onboarding_quick_setup_body),
            statusAnnouncement = uiState.statusAnnouncement?.asString(),
            statusTestTag = OnboardingTestTags.QUICK_SETUP_STATUS,
            onBackClick = callbacks.onBackClick,
            modifier = modifier,
            bottomBar = {
                QuickSetupBottomBar(
                    hasUnsavedChanges = uiState.hasUnsavedQuickSetupChanges,
                    onFinishClick = callbacks.onFinishClick,
                    onSkipClick = callbacks.onSkipClick,
                )
            },
        ) {
            QuickSetupChoiceCard(
                title = stringResource(R.string.onboarding_quick_setup_theme_title),
                subtitle = stringResource(R.string.onboarding_quick_setup_theme_subtitle),
                groupContentDescription = stringResource(R.string.onboarding_quick_setup_theme_group_cd),
                options = ThemePreference.entries,
                selectedOption = prefs.themePreference,
                optionLabel = { it.localizedThemeLabel() },
                optionTestTag = { OnboardingTestTags.quickSetupThemeOption(it) },
                onSelectOption = callbacks.onSelectThemePreference,
                cardTestTag = OnboardingTestTags.QUICK_SETUP_THEME_CARD,
            )

            QuickSetupChoiceCard(
                title = stringResource(R.string.onboarding_quick_setup_default_tab_title),
                subtitle = stringResource(R.string.onboarding_quick_setup_default_tab_subtitle),
                groupContentDescription = stringResource(R.string.onboarding_quick_setup_default_tab_group_cd),
                options = QUICK_SETUP_INBOX_TAB_OPTIONS,
                selectedOption = prefs.defaultInboxTab,
                optionLabel = { it.localizedLabel() },
                optionTestTag = { OnboardingTestTags.quickSetupDefaultTabOption(it) },
                onSelectOption = callbacks.onSelectDefaultInboxTab,
                cardTestTag = OnboardingTestTags.QUICK_SETUP_DEFAULT_TAB_CARD,
            )

            QuickSetupChoiceCard(
                title = stringResource(R.string.onboarding_quick_setup_otp_title),
                subtitle = stringResource(R.string.onboarding_quick_setup_otp_subtitle),
                groupContentDescription = stringResource(R.string.onboarding_quick_setup_otp_group_cd),
                options = OtpRetentionWindow.entries,
                selectedOption = prefs.otpRetentionWindow,
                optionLabel = { it.localizedOtpRetentionLabel() },
                optionTestTag = { OnboardingTestTags.quickSetupOtpRetentionOption(it) },
                onSelectOption = callbacks.onSelectOtpRetentionWindow,
                cardTestTag = OnboardingTestTags.QUICK_SETUP_OTP_RETENTION_CARD,
            )

            QuickSetupSectionCard(
                title = stringResource(R.string.onboarding_quick_setup_privacy_title),
                subtitle = stringResource(R.string.onboarding_quick_setup_privacy_subtitle),
                modifier = Modifier.testTag(OnboardingTestTags.QUICK_SETUP_PRIVACY_CARD),
            ) {
                QuickSetupToggleRow(
                    title = stringResource(R.string.onboarding_quick_setup_hide_notifications_title),
                    subtitle = stringResource(R.string.onboarding_quick_setup_hide_notifications_body),
                    checked = prefs.hideNotificationPreviews,
                    onCheckedChange = callbacks.onToggleHideNotificationPreviews,
                    testTag = OnboardingTestTags.QUICK_SETUP_HIDE_NOTIFICATIONS_SWITCH,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                QuickSetupToggleRow(
                    title = stringResource(R.string.onboarding_quick_setup_flag_secure_title),
                    subtitle = stringResource(R.string.onboarding_quick_setup_flag_secure_body),
                    checked = prefs.wholeAppFlagSecureEnabled,
                    onCheckedChange = callbacks.onToggleWholeAppFlagSecure,
                    testTag = OnboardingTestTags.QUICK_SETUP_FLAG_SECURE_SWITCH,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                QuickSetupToggleRow(
                    title = stringResource(R.string.onboarding_quick_setup_hide_passbook_balances_title),
                    subtitle = stringResource(R.string.onboarding_quick_setup_hide_passbook_balances_body),
                    checked = prefs.hidePassbookBalances,
                    onCheckedChange = callbacks.onToggleHidePassbookBalances,
                    testTag = OnboardingTestTags.QUICK_SETUP_HIDE_PASSBOOK_BALANCES_SWITCH,
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@Composable
private fun QuickSetupBottomBar(
    hasUnsavedChanges: Boolean,
    onFinishClick: () -> Unit,
    onSkipClick: () -> Unit,
) {
    val finishLabelRes =
        if (hasUnsavedChanges) {
            R.string.onboarding_quick_setup_save_and_finish_cta
        } else {
            R.string.onboarding_quick_setup_finish_cta
        }
    val skipLabelRes =
        if (hasUnsavedChanges) {
            R.string.onboarding_quick_setup_skip_without_saving_cta
        } else {
            R.string.onboarding_quick_setup_skip_cta
        }

    Surface(color = MaterialTheme.colorScheme.surface) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = onFinishClick,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(OnboardingTestTags.QUICK_SETUP_FINISH_BUTTON),
                shape = CircleShape,
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
            ) {
                Text(
                    text = stringResource(finishLabelRes),
                    style = MaterialTheme.typography.labelLarge,
                )
            }

            TextButton(
                onClick = onSkipClick,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(OnboardingTestTags.QUICK_SETUP_SKIP_BUTTON),
                shape = CircleShape,
            ) {
                Text(
                    text = stringResource(skipLabelRes),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
private fun <T> QuickSetupChoiceCard(
    title: String,
    subtitle: String,
    groupContentDescription: String,
    options: List<T>,
    selectedOption: T,
    optionLabel: @Composable (T) -> String,
    optionTestTag: (T) -> String,
    onSelectOption: (T) -> Unit,
    cardTestTag: String,
) {
    QuickSetupSectionCard(
        title = title,
        subtitle = subtitle,
        modifier = Modifier.testTag(cardTestTag),
    ) {
        FlowRow(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .selectableGroup()
                    .semantics { contentDescription = groupContentDescription },
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            options.forEach { option ->
                QuickSetupSelectablePill(
                    label = optionLabel(option),
                    selected = option == selectedOption,
                    onClick = { onSelectOption(option) },
                    testTag = optionTestTag(option),
                )
            }
        }
    }
}

@Composable
private fun QuickSetupSectionCard(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = title,
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            content()
        }
    }
}

@Composable
private fun QuickSetupSelectablePill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String,
) {
    val containerColor =
        if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        }
    val contentColor =
        if (selected) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        }
    val borderColor =
        if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.outlineVariant
        }

    Surface(
        modifier =
            Modifier
                .heightIn(min = 48.dp)
                .clip(CircleShape)
                .selectable(
                    selected = selected,
                    role = Role.RadioButton,
                    onClick = onClick,
                ).testTag(testTag),
        shape = CircleShape,
        color = containerColor,
        border = BorderStroke(width = 1.dp, color = borderColor),
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = contentColor,
            )
        }
    }
}

@Composable
private fun QuickSetupToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(MaterialTheme.shapes.small)
                .toggleable(
                    value = checked,
                    role = Role.Switch,
                    onValueChange = onCheckedChange,
                ).padding(vertical = 4.dp)
                .testTag(testTag),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            colors =
                SwitchDefaults.colors(
                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                    checkedTrackColor = MaterialTheme.colorScheme.primary,
                ),
        )
    }
}

@Composable
private fun ThemePreference.localizedThemeLabel(): String =
    when (this) {
        ThemePreference.SYSTEM -> stringResource(R.string.onboarding_quick_setup_theme_system)
        ThemePreference.LIGHT -> stringResource(R.string.onboarding_quick_setup_theme_light)
        ThemePreference.DARK -> stringResource(R.string.onboarding_quick_setup_theme_dark)
        ThemePreference.AMOLED -> stringResource(R.string.onboarding_quick_setup_theme_amoled)
    }

@Composable
private fun OtpRetentionWindow.localizedOtpRetentionLabel(): String {
    val count = days ?: return stringResource(R.string.onboarding_quick_setup_otp_off)
    return pluralStringResource(R.plurals.onboarding_quick_setup_otp_days, count, count)
}
