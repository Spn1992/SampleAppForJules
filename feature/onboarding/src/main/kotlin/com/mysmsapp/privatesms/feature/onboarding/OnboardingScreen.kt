package com.mysmsapp.privatesms.feature.onboarding

import android.Manifest
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mysmsapp.privatesms.core.designsystem.component.GuidedStepTopBar
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPrimaryButton
import com.mysmsapp.privatesms.core.designsystem.component.RestrictedSettingsUnlockScreen
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.OtpRetentionWindow

object OnboardingTestTags {
    const val REQUEST_SMS_ROLE_BUTTON = "onboarding_request_sms_role_button"
    const val NOTIFICATIONS_PRIMARY_BUTTON = "onboarding_notifications_primary_button"
    const val NOTIFICATIONS_SKIP_BUTTON = "onboarding_notifications_skip_button"
    const val CONTACTS_PRIMARY_BUTTON = "onboarding_contacts_primary_button"
    const val CONTACTS_SKIP_BUTTON = "onboarding_contacts_skip_button"
    const val BACKUP_RESTORE_PRIMARY_BUTTON = "onboarding_backup_restore_primary_button"
    const val BACKUP_RESTORE_SKIP_BUTTON = "onboarding_backup_restore_skip_button"
    const val QUICK_SETUP_FINISH_BUTTON = "onboarding_quick_setup_finish_button"
    const val QUICK_SETUP_SKIP_BUTTON = "onboarding_quick_setup_skip_button"
    const val SKIP_TO_INBOX_BUTTON = "onboarding_skip_to_inbox_button"
    const val EXPLANATION_STATUS = "onboarding_explanation_status"
    const val NOTIFICATIONS_STATUS = "onboarding_notifications_status"
    const val CONTACTS_STATUS = "onboarding_contacts_status"
    const val BACKUP_RESTORE_STATUS = "onboarding_backup_restore_status"
    const val QUICK_SETUP_STATUS = "onboarding_quick_setup_status"
    const val COMPLETED_STATUS = "onboarding_completed_status"
    const val COMPLETED_PROGRESS_INDICATOR = "onboarding_completed_progress_indicator"
    const val QUICK_SETUP_THEME_CARD = "onboarding_quick_setup_theme_card"
    const val QUICK_SETUP_DEFAULT_TAB_CARD = "onboarding_quick_setup_default_tab_card"
    const val QUICK_SETUP_OTP_RETENTION_CARD = "onboarding_quick_setup_otp_retention_card"
    const val QUICK_SETUP_PRIVACY_CARD = "onboarding_quick_setup_privacy_card"
    const val QUICK_SETUP_HIDE_NOTIFICATIONS_SWITCH = "onboarding_quick_setup_hide_notifications_switch"
    const val QUICK_SETUP_FLAG_SECURE_SWITCH = "onboarding_quick_setup_flag_secure_switch"
    const val QUICK_SETUP_HIDE_PASSBOOK_BALANCES_SWITCH = "onboarding_quick_setup_hide_passbook_balances_switch"
    const val QUICK_SETUP_SYSTEM_BLOCKLIST_CARD = "onboarding_quick_setup_system_blocklist_card"
    const val QUICK_SETUP_SYSTEM_BLOCKLIST_IMPORT_BUTTON = "onboarding_quick_setup_system_blocklist_import_button"
    const val QUICK_SETUP_SYSTEM_BLOCKLIST_SKIP_BUTTON = "onboarding_quick_setup_system_blocklist_skip_button"
    const val QUICK_SETUP_SYSTEM_BLOCKLIST_IMPORTED_STATUS = "onboarding_quick_setup_system_blocklist_imported_status"

    fun quickSetupThemeOption(preference: ThemePreference): String = "onboarding_quick_setup_theme_${preference.name.lowercase()}"

    fun quickSetupDefaultTabOption(tab: InboxFilterTab): String = "onboarding_quick_setup_default_tab_${tab.name.lowercase()}"

    fun quickSetupOtpRetentionOption(window: OtpRetentionWindow): String = "onboarding_quick_setup_otp_${window.name.lowercase()}"
}

@Composable
fun OnboardingRoute(
    viewModel: OnboardingViewModel,
    onOnboardingCompleted: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenBackupRestore: () -> Unit = {},
    cloudBackupEnabled: Boolean = false,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    val roleRequestLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.StartActivityForResult(),
        ) {
            viewModel.onSmsRoleRequestResult()
        }

    val notificationsPermissionLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission(),
        ) { granted ->
            viewModel.onNotificationsPermissionResult(granted)
        }

    val contactsPermissionLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission(),
        ) { granted ->
            viewModel.onContactsPermissionResult(granted)
        }

    LifecycleResumeEffect(viewModel) {
        viewModel.onForegroundResume()
        onPauseOrDispose { }
    }

    LaunchedEffect(viewModel) {
        viewModel.effects.collect { effect ->
            when (effect) {
                OnboardingEffect.LaunchSmsRoleRequest -> {
                    runCatching {
                        roleRequestLauncher.launch(viewModel.buildRequestSmsRoleIntent())
                    }.onFailure {
                        viewModel.onSmsRoleRequestResult()
                    }
                }

                OnboardingEffect.OpenAppInfoSettings -> {
                    runCatching {
                        context.startActivity(viewModel.buildAppInfoSettingsIntent())
                    }.onFailure {
                        viewModel.onOpenAppInfoFailed()
                    }
                }

                OnboardingEffect.RequestNotificationsPermission -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        notificationsPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        viewModel.onNotificationsPermissionResult(true)
                    }
                }

                OnboardingEffect.RequestContactsPermission -> {
                    contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                }

                OnboardingEffect.OpenBackupRestore -> {
                    onOpenBackupRestore()
                }

                OnboardingEffect.NavigateToInbox -> {
                    onOnboardingCompleted()
                }
            }
        }
    }

    OnboardingScreen(
        uiState = uiState.copy(cloudBackupEnabled = cloudBackupEnabled || uiState.cloudBackupEnabled),
        onRequestInitialSmsRoleClick = viewModel::onRequestInitialSmsRoleClicked,
        onOpenAppInfoClick = viewModel::onOpenAppInfoClicked,
        onRetryRolePromptClick = viewModel::onManualRetryRoleClicked,
        onToggleOemGuide = viewModel::onToggleOemGuide,
        onSelectOemSkin = viewModel::onSelectOemSkin,
        onBackFromUnlockClick = viewModel::onBackFromUnlockClicked,
        onPrimaryNotificationsClick = viewModel::onPrimaryNotificationsActionClicked,
        onSkipNotificationsClick = viewModel::onSkipNotificationsClicked,
        onPrimaryContactsClick = viewModel::onPrimaryContactsActionClicked,
        onSkipContactsClick = viewModel::onSkipContactsClicked,
        onBackFromContactsClick = viewModel::onBackFromContactsClicked,
        onPrimaryBackupRestoreClick = viewModel::onPrimaryBackupRestoreActionClicked,
        onSkipBackupRestoreClick = viewModel::onSkipBackupRestoreClicked,
        onBackFromBackupRestoreClick = viewModel::onBackFromBackupRestoreClicked,
        onFinishQuickSetupClick = viewModel::onFinishQuickSetupClicked,
        onSkipQuickSetupClick = viewModel::onSkipQuickSetupClicked,
        onBackFromQuickSetupClick = viewModel::onBackFromQuickSetupClicked,
        onSelectThemePreference = viewModel::onSelectThemePreference,
        onSelectDefaultInboxTab = viewModel::onSelectDefaultInboxTab,
        onSelectOtpRetentionWindow = viewModel::onSelectOtpRetentionWindow,
        onToggleHideNotificationPreviews = viewModel::onToggleHideNotificationPreviews,
        onToggleWholeAppFlagSecure = viewModel::onToggleWholeAppFlagSecure,
        onToggleHidePassbookBalances = viewModel::onToggleHidePassbookBalances,
        onImportSystemBlocklistClick = viewModel::onImportSystemBlocklistClicked,
        onDismissSystemBlocklistImportClick = viewModel::onDismissSystemBlocklistImportClicked,
        onSkipToInboxClick = viewModel::onSkipToInboxClicked,
        cloudBackupEnabled = cloudBackupEnabled || uiState.cloudBackupEnabled,
        modifier = modifier,
    )
}

@Suppress("LongParameterList")
@Composable
fun OnboardingScreen(
    uiState: OnboardingUiState,
    onRequestInitialSmsRoleClick: () -> Unit,
    onOpenAppInfoClick: () -> Unit,
    onRetryRolePromptClick: () -> Unit,
    onToggleOemGuide: () -> Unit,
    onSelectOemSkin: (com.mysmsapp.privatesms.core.model.OemSkin) -> Unit,
    onBackFromUnlockClick: () -> Unit,
    onPrimaryNotificationsClick: () -> Unit,
    onSkipNotificationsClick: () -> Unit,
    modifier: Modifier = Modifier,
    onPrimaryContactsClick: () -> Unit = {},
    onSkipContactsClick: () -> Unit = {},
    onBackFromContactsClick: () -> Unit = {},
    onPrimaryBackupRestoreClick: () -> Unit = {},
    onSkipBackupRestoreClick: () -> Unit = {},
    onBackFromBackupRestoreClick: () -> Unit = {},
    onFinishQuickSetupClick: () -> Unit = {},
    onSkipQuickSetupClick: () -> Unit = {},
    onBackFromQuickSetupClick: () -> Unit = {},
    onSelectThemePreference: (ThemePreference) -> Unit = {},
    onSelectDefaultInboxTab: (InboxFilterTab) -> Unit = {},
    onSelectOtpRetentionWindow: (OtpRetentionWindow) -> Unit = {},
    onToggleHideNotificationPreviews: (Boolean) -> Unit = {},
    onToggleWholeAppFlagSecure: (Boolean) -> Unit = {},
    onToggleHidePassbookBalances: (Boolean) -> Unit = {},
    onImportSystemBlocklistClick: () -> Unit = {},
    onDismissSystemBlocklistImportClick: () -> Unit = {},
    onSkipToInboxClick: () -> Unit = {},
    cloudBackupEnabled: Boolean = uiState.cloudBackupEnabled,
) {
    val effectiveUiState =
        if (uiState.cloudBackupEnabled == cloudBackupEnabled) {
            uiState
        } else {
            uiState.copy(cloudBackupEnabled = cloudBackupEnabled)
        }
    when (effectiveUiState.step) {
        OnboardingStep.EXPLANATION,
        OnboardingStep.ROLE_TRIGGER,
        -> {
            RoleExplanationScreen(
                uiState = effectiveUiState,
                onRequestSmsRoleClick = onRequestInitialSmsRoleClick,
                modifier = modifier,
            )
        }

        OnboardingStep.APP_INFO_UNLOCK,
        OnboardingStep.FINAL_GRANT,
        -> {
            BackHandler(onBack = onBackFromUnlockClick)
            RestrictedSettingsUnlockScreen(
                appName = uiState.appName,
                stepLabel = uiState.stepLabel.asString(),
                phase = uiState.unlockChecklistPhase,
                selectedOemSkin = uiState.selectedOemSkin,
                isOemGuideExpanded = uiState.isOemGuideExpanded,
                statusAnnouncement = uiState.statusAnnouncement?.asString(),
                onBackClick = onBackFromUnlockClick,
                onOpenAppInfoClick = onOpenAppInfoClick,
                onRetryRolePromptClick = onRetryRolePromptClick,
                onToggleOemGuide = onToggleOemGuide,
                onSelectOemSkin = onSelectOemSkin,
                modifier = modifier,
            )
        }

        OnboardingStep.CONTACTS -> {
            ContactsStepScreen(
                uiState = uiState,
                onPrimaryClick = onPrimaryContactsClick,
                onSkipClick = onSkipContactsClick,
                onBackClick = onBackFromContactsClick,
                onSkipToInboxClick = onSkipToInboxClick,
                modifier = modifier,
            )
        }

        OnboardingStep.BACKUP_RESTORE -> {
            BackupRestoreStepScreen(
                uiState = uiState,
                cloudBackupEnabled = cloudBackupEnabled,
                onPrimaryClick = onPrimaryBackupRestoreClick,
                onSkipClick = onSkipBackupRestoreClick,
                onBackClick = onBackFromBackupRestoreClick,
                onSkipToInboxClick = onSkipToInboxClick,
                modifier = modifier,
            )
        }

        OnboardingStep.QUICK_SETUP -> {
            QuickSetupStepScreen(
                uiState = effectiveUiState,
                callbacks =
                    QuickSetupCallbacks(
                        onFinishClick = onFinishQuickSetupClick,
                        onSkipClick = onSkipQuickSetupClick,
                        onBackClick = onBackFromQuickSetupClick,
                        onSelectThemePreference = onSelectThemePreference,
                        onSelectDefaultInboxTab = onSelectDefaultInboxTab,
                        onSelectOtpRetentionWindow = onSelectOtpRetentionWindow,
                        onToggleHideNotificationPreviews = onToggleHideNotificationPreviews,
                        onToggleWholeAppFlagSecure = onToggleWholeAppFlagSecure,
                        onToggleHidePassbookBalances = onToggleHidePassbookBalances,
                        onImportSystemBlocklistClick = onImportSystemBlocklistClick,
                        onDismissSystemBlocklistImportClick = onDismissSystemBlocklistImportClick,
                    ),
                modifier = modifier,
            )
        }

        OnboardingStep.NOTIFICATIONS -> {
            NotificationsStepScreen(
                uiState = uiState,
                onPrimaryClick = onPrimaryNotificationsClick,
                onSkipClick = onSkipNotificationsClick,
                onSkipToInboxClick = onSkipToInboxClick,
                modifier = modifier,
            )
        }

        OnboardingStep.COMPLETED -> {
            OnboardingCompletedStepScreen(
                statusAnnouncement = uiState.statusAnnouncement,
                modifier = modifier,
            )
        }
    }
}

@Composable
internal fun OnboardingStepScaffold(
    stepLabel: String,
    headline: String,
    body: String,
    statusAnnouncement: String?,
    statusTestTag: String,
    onBackClick: (() -> Unit)?,
    bottomBar: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (onBackClick != null) {
        BackHandler(onBack = onBackClick)
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            GuidedStepTopBar(
                stepLabel = stepLabel,
                onBackClick = onBackClick,
            )
        },
        bottomBar = bottomBar,
    ) { innerPadding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = headline,
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = body,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (!statusAnnouncement.isNullOrBlank()) {
                Surface(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(statusTestTag)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Text(
                        text = statusAnnouncement,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }

            content()
        }
    }
}

@Composable
private fun RoleExplanationScreen(
    uiState: OnboardingUiState,
    onRequestSmsRoleClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    OnboardingStepScaffold(
        stepLabel = uiState.stepLabel.asString(),
        headline = stringResource(R.string.onboarding_role_headline, uiState.appName),
        body = stringResource(R.string.onboarding_role_body),
        statusAnnouncement = uiState.statusAnnouncement?.asString(),
        statusTestTag = OnboardingTestTags.EXPLANATION_STATUS,
        onBackClick = null,
        modifier = modifier,
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surface) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                ) {
                    PrivateSmsPrimaryButton(
                        onClick = onRequestSmsRoleClick,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag(OnboardingTestTags.REQUEST_SMS_ROLE_BUTTON),
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.onboarding_set_default_sms_cta, uiState.appName),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
        },
    ) {
        val promiseTitleRes =
            if (uiState.cloudBackupEnabled) {
                R.string.onboarding_promise_standard_title
            } else {
                R.string.onboarding_promise_offline_title
            }
        val promiseBodyRes =
            if (uiState.cloudBackupEnabled) {
                R.string.onboarding_promise_standard_body
            } else {
                R.string.onboarding_promise_offline_body
            }
        PromiseFeatureCard(
            icon = Icons.Filled.Lock,
            title = stringResource(promiseTitleRes),
            description = stringResource(promiseBodyRes),
        )

        PromiseFeatureCard(
            icon = Icons.Filled.Sms,
            title = stringResource(R.string.onboarding_promise_untouched_title),
            description = stringResource(R.string.onboarding_promise_untouched_body),
        )

        if (uiState.installSource.isRestrictedSettingsGuarded) {
            PromiseFeatureCard(
                icon = Icons.Filled.Security,
                title =
                    stringResource(
                        R.string.onboarding_promise_extra_unlock_title,
                        uiState.installSource.androidVersionLabel,
                    ),
                description = stringResource(R.string.onboarding_promise_extra_unlock_body, uiState.appName),
            )
        }
    }
}

@Composable
fun OnboardingUiText.asString(): String =
    when (this) {
        is OnboardingUiText.Plain -> text
        is OnboardingUiText.Resource ->
            if (formatArgs.isEmpty()) {
                stringResource(resId)
            } else {
                stringResource(resId, *formatArgs.toTypedArray())
            }
        is OnboardingUiText.PluralResource -> pluralStringResource(resId, quantity, quantity)
    }

@Composable
private fun NotificationsStepScreen(
    uiState: OnboardingUiState,
    onPrimaryClick: () -> Unit,
    onSkipClick: () -> Unit,
    onSkipToInboxClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    OnboardingStepScaffold(
        stepLabel = uiState.stepLabel.asString(),
        headline = stringResource(R.string.onboarding_notifications_headline),
        body = stringResource(R.string.onboarding_notifications_body),
        statusAnnouncement = uiState.statusAnnouncement?.asString(),
        statusTestTag = OnboardingTestTags.NOTIFICATIONS_STATUS,
        onBackClick = null,
        modifier = modifier,
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surface) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PrivateSmsPrimaryButton(
                        onClick = onPrimaryClick,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag(OnboardingTestTags.NOTIFICATIONS_PRIMARY_BUTTON),
                        shape = CircleShape,
                    ) {
                        Text(
                            text =
                                stringResource(
                                    if (uiState.requiresRuntimeNotificationPrompt) {
                                        R.string.onboarding_notifications_allow_cta
                                    } else {
                                        R.string.onboarding_notifications_continue_cta
                                    },
                                ),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }

                    if (uiState.requiresRuntimeNotificationPrompt) {
                        OnboardingSecondaryActionsRow(
                            skipLabel = stringResource(R.string.onboarding_skip_for_now_cta),
                            skipTestTag = OnboardingTestTags.NOTIFICATIONS_SKIP_BUTTON,
                            onSkipClick = onSkipClick,
                            onSkipToInboxClick = onSkipToInboxClick,
                        )
                    } else {
                        TextButton(
                            onClick = onSkipToInboxClick,
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag(OnboardingTestTags.SKIP_TO_INBOX_BUTTON),
                            shape = CircleShape,
                        ) {
                            Text(
                                text = stringResource(R.string.onboarding_skip_to_inbox_cta),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        },
    ) {
        PromiseFeatureCard(
            icon = Icons.Filled.CheckCircle,
            title = stringResource(R.string.onboarding_notifications_role_active_title),
            description = stringResource(R.string.onboarding_notifications_role_active_body, uiState.appName),
        )

        PromiseFeatureCard(
            icon = Icons.Filled.NotificationsActive,
            title = stringResource(R.string.onboarding_notifications_lockscreen_title),
            description = stringResource(R.string.onboarding_notifications_lockscreen_body),
        )

        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun ContactsStepScreen(
    uiState: OnboardingUiState,
    onPrimaryClick: () -> Unit,
    onSkipClick: () -> Unit,
    onBackClick: () -> Unit,
    onSkipToInboxClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    OnboardingStepScaffold(
        stepLabel = uiState.stepLabel.asString(),
        headline = stringResource(R.string.onboarding_contacts_headline),
        body = stringResource(R.string.onboarding_contacts_body),
        statusAnnouncement = uiState.statusAnnouncement?.asString(),
        statusTestTag = OnboardingTestTags.CONTACTS_STATUS,
        onBackClick = onBackClick,
        modifier = modifier,
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surface) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PrivateSmsPrimaryButton(
                        onClick = onPrimaryClick,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag(OnboardingTestTags.CONTACTS_PRIMARY_BUTTON),
                        shape = CircleShape,
                    ) {
                        Text(
                            text = stringResource(R.string.onboarding_contacts_allow_cta),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }

                    OnboardingSecondaryActionsRow(
                        skipLabel = stringResource(R.string.onboarding_skip_for_now_cta),
                        skipTestTag = OnboardingTestTags.CONTACTS_SKIP_BUTTON,
                        onSkipClick = onSkipClick,
                        onSkipToInboxClick = onSkipToInboxClick,
                    )
                }
            }
        },
    ) {
        PromiseFeatureCard(
            icon = Icons.Filled.Person,
            title = stringResource(R.string.onboarding_contacts_search_title),
            description = stringResource(R.string.onboarding_contacts_search_body),
        )

        PromiseFeatureCard(
            icon = Icons.Filled.Lock,
            title = stringResource(R.string.onboarding_contacts_private_title),
            description = stringResource(R.string.onboarding_contacts_private_body),
        )

        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun BackupRestoreStepScreen(
    uiState: OnboardingUiState,
    cloudBackupEnabled: Boolean,
    onPrimaryClick: () -> Unit,
    onSkipClick: () -> Unit,
    onBackClick: () -> Unit,
    onSkipToInboxClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    OnboardingStepScaffold(
        stepLabel = uiState.stepLabel.asString(),
        headline = stringResource(R.string.onboarding_backup_restore_headline),
        body = stringResource(R.string.onboarding_backup_restore_body),
        statusAnnouncement = uiState.statusAnnouncement?.asString(),
        statusTestTag = OnboardingTestTags.BACKUP_RESTORE_STATUS,
        onBackClick = onBackClick,
        modifier = modifier,
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surface) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PrivateSmsPrimaryButton(
                        onClick = onPrimaryClick,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag(OnboardingTestTags.BACKUP_RESTORE_PRIMARY_BUTTON),
                        shape = CircleShape,
                    ) {
                        Text(
                            text = stringResource(R.string.onboarding_backup_restore_primary_cta),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }

                    OnboardingSecondaryActionsRow(
                        skipLabel = stringResource(R.string.onboarding_skip_for_now_cta),
                        skipTestTag = OnboardingTestTags.BACKUP_RESTORE_SKIP_BUTTON,
                        onSkipClick = onSkipClick,
                        onSkipToInboxClick = onSkipToInboxClick,
                    )
                }
            }
        },
    ) {
        PromiseFeatureCard(
            icon = Icons.Filled.Lock,
            title = stringResource(R.string.onboarding_backup_restore_psmsbak_title),
            description = stringResource(R.string.onboarding_backup_restore_psmsbak_body, uiState.appName),
        )

        PromiseFeatureCard(
            icon = Icons.Filled.Sms,
            title = stringResource(R.string.onboarding_backup_restore_xml_title),
            description = stringResource(R.string.onboarding_backup_restore_xml_body),
        )

        if (cloudBackupEnabled) {
            PromiseFeatureCard(
                icon = Icons.Filled.Security,
                title = stringResource(R.string.onboarding_backup_restore_gdrive_title),
                description = stringResource(R.string.onboarding_backup_restore_gdrive_body),
            )
        }

        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun OnboardingSecondaryActionsRow(
    skipLabel: String,
    skipTestTag: String,
    onSkipClick: () -> Unit,
    onSkipToInboxClick: () -> Unit,
) {
    val stackVertically = LocalDensity.current.fontScale >= 1.5f
    if (stackVertically) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            TextButton(
                onClick = onSkipClick,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(skipTestTag),
                shape = CircleShape,
            ) {
                Text(
                    text = skipLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            TextButton(
                onClick = onSkipToInboxClick,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(OnboardingTestTags.SKIP_TO_INBOX_BUTTON),
                shape = CircleShape,
            ) {
                Text(
                    text = stringResource(R.string.onboarding_skip_to_inbox_cta),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    } else {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = onSkipClick,
                modifier =
                    Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag(skipTestTag),
                shape = CircleShape,
            ) {
                Text(
                    text = skipLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            TextButton(
                onClick = onSkipToInboxClick,
                modifier =
                    Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag(OnboardingTestTags.SKIP_TO_INBOX_BUTTON),
                shape = CircleShape,
            ) {
                Text(
                    text = stringResource(R.string.onboarding_skip_to_inbox_cta),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
private fun PromiseFeatureCard(
    icon: ImageVector,
    title: String,
    description: String,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
