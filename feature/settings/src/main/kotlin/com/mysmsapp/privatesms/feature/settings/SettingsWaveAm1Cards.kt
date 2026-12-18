package com.mysmsapp.privatesms.feature.settings

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.core.security.VaultAuthOrchestrator
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object SettingsWaveAm1TestTags {
    const val MMS_AUTO_DOWNLOAD_CARD = "settings_mms_auto_download_card"
    const val MMS_AUTO_DOWNLOAD_SWITCH = "settings_mms_auto_download_switch"
    const val MMS_AUTO_DOWNLOAD_ROAMING_SWITCH = "settings_mms_auto_download_roaming_switch"
    const val ADD_KEYWORD_RULE_BUTTON = "settings_add_keyword_rule_button"
    const val KEYWORD_RULE_EDITOR_SHEET = "settings_keyword_rule_editor_sheet"
    const val KEYWORD_RULE_INPUT = "settings_keyword_rule_input"
    const val KEYWORD_RULE_VALIDATION_ERROR = "settings_keyword_rule_validation_error"
    const val KEYWORD_RULE_SAVE_BUTTON = "settings_keyword_rule_save_button"
    const val EDIT_MOVE_RULE_SHEET = "settings_edit_move_rule_sheet"
    const val EDIT_MOVE_RULE_SAVE_BUTTON = "settings_edit_move_rule_save_button"
    const val ERASE_ALL_PIN_SHEET_OVERLAY = "settings_erase_all_pin_sheet_overlay"

    fun editMoveRuleButton(ruleId: String): String = "settings_edit_move_rule_$ruleId"

    fun editKeywordRuleButton(ruleId: String): String = "settings_edit_keyword_rule_$ruleId"

    fun toggleKeywordRuleSwitch(ruleId: String): String = "settings_toggle_keyword_rule_$ruleId"

    fun deleteKeywordRuleButton(ruleId: String): String = "settings_delete_keyword_rule_$ruleId"

    fun keywordMatchModeOption(strategy: KeywordRuleMatchStrategy): String = "settings_keyword_match_mode_${strategy.name.lowercase()}"

    fun ruleDestinationOption(category: SmsCategory): String = "settings_rule_destination_${category.name.lowercase()}"

    fun ruleScopeOption(scope: RuleScope): String = "settings_rule_scope_${scope.name.lowercase()}"
}

private val EDITABLE_RULE_CATEGORIES =
    listOf(
        SmsCategory.PERSONAL,
        SmsCategory.TRANSACTIONS,
        SmsCategory.PROMOTIONS,
    )

private val EDITABLE_MOVE_RULE_SCOPES =
    listOf(
        RuleScope.SIMILAR_MESSAGES,
        RuleScope.ALL_NON_OTP,
    )

@Composable
internal fun SettingsMmsAutoDownloadCard(
    autoDownloadMms: Boolean,
    autoDownloadMmsWhenRoaming: Boolean,
    onToggleAutoDownloadMms: (Boolean) -> Unit,
    onToggleAutoDownloadMmsWhenRoaming: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val autoDownloadSwitchCd = stringResource(R.string.settings_mms_auto_download_switch_cd)
    val roamingSwitchCd = stringResource(R.string.settings_mms_auto_download_roaming_switch_cd)
    val switchColors =
        SwitchDefaults.colors(
            checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
            checkedTrackColor = MaterialTheme.colorScheme.primary,
            uncheckedThumbColor = MaterialTheme.colorScheme.outline,
            uncheckedTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        )

    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(SettingsWaveAm1TestTags.MMS_AUTO_DOWNLOAD_CARD),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.settings_mms_card_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.settings_mms_card_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(
                    modifier =
                        Modifier
                            .weight(1f)
                            .padding(end = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.settings_mms_auto_download_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.settings_mms_auto_download_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = autoDownloadMms,
                    onCheckedChange = onToggleAutoDownloadMms,
                    colors = switchColors,
                    modifier =
                        Modifier
                            .testTag(SettingsWaveAm1TestTags.MMS_AUTO_DOWNLOAD_SWITCH)
                            .semantics { contentDescription = autoDownloadSwitchCd },
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(
                    modifier =
                        Modifier
                            .weight(1f)
                            .padding(end = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.settings_mms_auto_download_roaming_title),
                        style = MaterialTheme.typography.titleSmall,
                        color =
                            if (autoDownloadMms) {
                                MaterialTheme.colorScheme.onSurface
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                    )
                    Text(
                        text =
                            if (autoDownloadMms) {
                                stringResource(R.string.settings_mms_auto_download_roaming_subtitle)
                            } else {
                                stringResource(R.string.settings_mms_auto_download_roaming_disabled_hint)
                            },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = autoDownloadMms && autoDownloadMmsWhenRoaming,
                    onCheckedChange = onToggleAutoDownloadMmsWhenRoaming,
                    enabled = autoDownloadMms,
                    colors = switchColors,
                    modifier =
                        Modifier
                            .testTag(SettingsWaveAm1TestTags.MMS_AUTO_DOWNLOAD_ROAMING_SWITCH)
                            .semantics { contentDescription = roamingSwitchCd },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
@Suppress("LongParameterList")
internal fun KeywordRuleEditorSheet(
    editingRule: SavedKeywordRuleSummary?,
    customFolders: List<CustomFolderSummary>,
    onDismiss: () -> Unit,
    onSave: (
        ruleId: String?,
        keyword: String,
        matchStrategy: KeywordRuleMatchStrategy,
        destinationCategory: SmsCategory,
        customFolderName: String?,
    ) -> Unit,
) {
    var keywordInput by remember(editingRule) { mutableStateOf(editingRule?.keyword.orEmpty()) }
    var selectedStrategy by remember(editingRule) {
        mutableStateOf(editingRule?.matchStrategy ?: KeywordRuleMatchStrategy.CONTAINS)
    }
    var selectedCategory by remember(editingRule) {
        mutableStateOf(editingRule?.destinationCategory ?: SmsCategory.PROMOTIONS)
    }
    var selectedCustomFolder by remember(editingRule) {
        mutableStateOf(editingRule?.customFolderName)
    }
    var showValidationError by remember(editingRule) { mutableStateOf(false) }

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 8.dp)
                    .testTag(SettingsWaveAm1TestTags.KEYWORD_RULE_EDITOR_SHEET),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text =
                    if (editingRule == null) {
                        stringResource(R.string.settings_keyword_rule_create_title)
                    } else {
                        stringResource(R.string.settings_keyword_rule_edit_title)
                    },
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface,
            )

            PrivateSmsLabeledTextField(
                value = keywordInput,
                onValueChange = {
                    keywordInput = it
                    if (showValidationError && KeywordSortingRulesStore.isValidKeyword(it)) {
                        showValidationError = false
                    }
                },
                label = stringResource(R.string.settings_keyword_rule_input_label),
                placeholder = stringResource(R.string.settings_keyword_rule_input_placeholder),
                isError = showValidationError,
                supportingText =
                    if (showValidationError) {
                        stringResource(R.string.settings_keyword_rule_min_length_error)
                    } else {
                        null
                    },
                singleLine = true,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(SettingsWaveAm1TestTags.KEYWORD_RULE_INPUT),
            )

            if (showValidationError) {
                Text(
                    text = stringResource(R.string.settings_keyword_rule_min_length_error),
                    modifier =
                        Modifier
                            .testTag(SettingsWaveAm1TestTags.KEYWORD_RULE_VALIDATION_ERROR)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Text(
                text = stringResource(R.string.settings_keyword_rule_match_mode_label),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            FlowRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                KeywordRuleMatchStrategy.entries.forEach { strategy ->
                    val label =
                        when (strategy) {
                            KeywordRuleMatchStrategy.CONTAINS ->
                                stringResource(R.string.settings_keyword_match_contains)
                            KeywordRuleMatchStrategy.WHOLE_WORD ->
                                stringResource(R.string.settings_keyword_match_whole_word)
                        }
                    RuleEditorPill(
                        label = label,
                        isSelected = selectedStrategy == strategy,
                        onClick = { selectedStrategy = strategy },
                        testTag = SettingsWaveAm1TestTags.keywordMatchModeOption(strategy),
                    )
                }
            }

            RuleDestinationSelector(
                selectedCategory = selectedCategory,
                selectedCustomFolder = selectedCustomFolder,
                customFolders = customFolders,
                onSelectCategory = { category ->
                    selectedCategory = category
                    selectedCustomFolder = null
                },
                onSelectCustomFolder = { folderName ->
                    selectedCustomFolder = folderName
                },
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TextButton(
                    onClick = onDismiss,
                    modifier =
                        Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                ) {
                    Text(text = stringResource(R.string.settings_smart_sorting_rename_cancel))
                }
                Button(
                    onClick = {
                        if (!KeywordSortingRulesStore.isValidKeyword(keywordInput)) {
                            showValidationError = true
                            return@Button
                        }
                        onSave(
                            editingRule?.ruleId,
                            keywordInput.trim(),
                            selectedStrategy,
                            selectedCategory,
                            selectedCustomFolder,
                        )
                    },
                    modifier =
                        Modifier
                            .weight(1.4f)
                            .heightIn(min = 48.dp)
                            .testTag(SettingsWaveAm1TestTags.KEYWORD_RULE_SAVE_BUTTON),
                    shape = CircleShape,
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ),
                ) {
                    Text(text = stringResource(R.string.settings_rule_save_cta))
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditMoveRuleSheet(
    rule: SavedMoveRuleSummary,
    customFolders: List<CustomFolderSummary>,
    onDismiss: () -> Unit,
    onSave: (
        ruleId: String,
        destinationCategory: SmsCategory,
        scope: RuleScope,
        customFolderName: String?,
    ) -> Unit,
) {
    var selectedCategory by remember(rule) { mutableStateOf(rule.destinationCategory) }
    var selectedScope by remember(rule) { mutableStateOf(rule.scope) }
    var selectedCustomFolder by remember(rule) { mutableStateOf(rule.customFolderName) }

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 8.dp)
                    .testTag(SettingsWaveAm1TestTags.EDIT_MOVE_RULE_SHEET),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_move_rule_edit_title, rule.sender),
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface,
            )

            RuleDestinationSelector(
                selectedCategory = selectedCategory,
                selectedCustomFolder = selectedCustomFolder,
                customFolders = customFolders,
                onSelectCategory = { category ->
                    selectedCategory = category
                    selectedCustomFolder = null
                },
                onSelectCustomFolder = { folderName ->
                    selectedCustomFolder = folderName
                },
            )

            Text(
                text = stringResource(R.string.settings_move_rule_scope_label),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            FlowRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                EDITABLE_MOVE_RULE_SCOPES.forEach { scope ->
                    val label =
                        when (scope) {
                            RuleScope.SIMILAR_MESSAGES -> stringResource(R.string.settings_rule_scope_similar)
                            RuleScope.ALL_NON_OTP -> stringResource(R.string.settings_rule_scope_all_non_otp)
                            RuleScope.JUST_THIS_MESSAGE -> stringResource(R.string.settings_rule_scope_just_this)
                        }
                    RuleEditorPill(
                        label = label,
                        isSelected = selectedScope == scope,
                        onClick = { selectedScope = scope },
                        testTag = SettingsWaveAm1TestTags.ruleScopeOption(scope),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TextButton(
                    onClick = onDismiss,
                    modifier =
                        Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                ) {
                    Text(text = stringResource(R.string.settings_smart_sorting_rename_cancel))
                }
                Button(
                    onClick = {
                        onSave(rule.ruleId, selectedCategory, selectedScope, selectedCustomFolder)
                    },
                    modifier =
                        Modifier
                            .weight(1.4f)
                            .heightIn(min = 48.dp)
                            .testTag(SettingsWaveAm1TestTags.EDIT_MOVE_RULE_SAVE_BUTTON),
                    shape = CircleShape,
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ),
                ) {
                    Text(text = stringResource(R.string.settings_rule_save_cta))
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@Composable
private fun RuleDestinationSelector(
    selectedCategory: SmsCategory,
    selectedCustomFolder: String?,
    customFolders: List<CustomFolderSummary>,
    onSelectCategory: (SmsCategory) -> Unit,
    onSelectCustomFolder: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.settings_rule_destination_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        FlowRow(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            EDITABLE_RULE_CATEGORIES.forEach { category ->
                val isSelected = selectedCustomFolder == null && selectedCategory == category
                RuleEditorPill(
                    label = category.displayName,
                    isSelected = isSelected,
                    onClick = { onSelectCategory(category) },
                    testTag = SettingsWaveAm1TestTags.ruleDestinationOption(category),
                )
            }
            customFolders.forEach { folder ->
                val isSelected = selectedCustomFolder.equals(folder.displayName, ignoreCase = true)
                RuleEditorPill(
                    label = folder.displayName,
                    isSelected = isSelected,
                    onClick = { onSelectCustomFolder(folder.displayName) },
                    testTag = "settings_rule_folder_${folder.folderId}",
                )
            }
        }
    }
}

@Composable
private fun RuleEditorPill(
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    testTag: String,
) {
    SettingsSelectablePill(
        label = label,
        selected = isSelected,
        onClick = onClick,
        testTag = testTag,
    )
}

@Suppress("LongParameterList")
internal fun handleEraseAllBiometricResult(
    result: VaultBiometricAuthResult,
    isPinConfigured: Boolean,
    unavailableMessage: String,
    failedMessage: String,
    onOpenPinSheet: (String?) -> Unit,
    onAuthenticated: () -> Unit,
    onCancelled: () -> Unit,
    onFailed: (String?) -> Unit,
) {
    when (result) {
        VaultBiometricAuthResult.Succeeded -> onAuthenticated()
        VaultBiometricAuthResult.Cancelled -> onCancelled()
        VaultBiometricAuthResult.Unavailable -> {
            if (isPinConfigured) {
                onOpenPinSheet(unavailableMessage)
            } else {
                onFailed(failedMessage)
            }
        }
        is VaultBiometricAuthResult.Failed -> {
            if (isPinConfigured) {
                onOpenPinSheet(result.message.ifBlank { failedMessage })
            } else {
                onFailed(result.message.ifBlank { failedMessage })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
@Suppress("LongParameterList")
internal fun SettingsEraseAllPinOverlay(
    authSessionManager: VaultAuthSessionManager? = null,
    authOrchestrator: VaultAuthOrchestrator? = null,
    isBiometricAvailable: Boolean,
    errorMessage: String?,
    failedMessage: String,
    onDismiss: () -> Unit,
    onRetryBiometric: () -> Unit,
    onAuthenticated: () -> Unit,
    onPinError: (String) -> Unit,
    remainingThrottleSeconds: Long = authOrchestrator?.remainingThrottleSeconds ?: 0L,
    verifyPin: (CharArray) -> Boolean = { candidate -> authSessionManager?.verifyPinForAction(candidate) ?: false },
) {
    val coroutineScope = rememberCoroutineScope()
    var localIsBusy by remember { mutableStateOf(false) }
    val effectiveIsBusy = authOrchestrator?.isBusy ?: localIsBusy

    FlagSecureScreenEffect(enabled = true)
    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        securePolicy = SecureFlagPolicy.SecureOn,
        containerColor = MaterialTheme.colorScheme.surface,
        testTag = SettingsWaveAm1TestTags.ERASE_ALL_PIN_SHEET_OVERLAY,
    ) {
        VaultPinSheet(
            isPinConfigured = true,
            remainingThrottleSeconds = remainingThrottleSeconds,
            errorMessage = errorMessage,
            isBusy = effectiveIsBusy,
            isBiometricAvailable = isBiometricAvailable,
            onClose = onDismiss,
            onRequestBiometricUnlock = onRetryBiometric,
            onRequestDeviceLockRecovery = onRetryBiometric,
            onSubmitPinForUnlock = { pin ->
                if (authOrchestrator != null) {
                    authOrchestrator.submitPin(
                        pin = pin,
                        verify = verifyPin,
                        onSuccess = onAuthenticated,
                        onFailure = { onPinError(failedMessage) },
                    )
                } else {
                    if (localIsBusy) {
                        SecretMemory.zeroize(pin)
                        return@VaultPinSheet
                    }
                    localIsBusy = true
                    coroutineScope.launch(Dispatchers.Main.immediate) {
                        try {
                            val matched =
                                withContext(Dispatchers.Default) {
                                    verifyPin(pin)
                                }
                            if (matched) {
                                onAuthenticated()
                            } else {
                                onPinError(failedMessage)
                            }
                        } finally {
                            SecretMemory.zeroize(pin)
                            localIsBusy = false
                        }
                    }
                }
            },
            onConfigureNewPin = { /* Only existing PIN verification is allowed for erasure */ },
        )
    }
}

internal tailrec fun Context.findSettingsHostActivity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findSettingsHostActivity()
        else -> null
    }
