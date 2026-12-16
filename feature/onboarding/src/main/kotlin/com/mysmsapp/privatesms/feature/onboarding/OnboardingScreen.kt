package com.mysmsapp.privatesms.feature.onboarding

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mysmsapp.privatesms.core.designsystem.component.GuidedStepTopBar
import com.mysmsapp.privatesms.core.designsystem.component.RestrictedSettingsUnlockScreen

object OnboardingTestTags {
    const val REQUEST_SMS_ROLE_BUTTON = "onboarding_request_sms_role_button"
    const val NOTIFICATIONS_PRIMARY_BUTTON = "onboarding_notifications_primary_button"
    const val NOTIFICATIONS_SKIP_BUTTON = "onboarding_notifications_skip_button"
    const val CONTACTS_PRIMARY_BUTTON = "onboarding_contacts_primary_button"
    const val CONTACTS_SKIP_BUTTON = "onboarding_contacts_skip_button"
    const val EXPLANATION_STATUS = "onboarding_explanation_status"
}

@Composable
fun OnboardingRoute(
    viewModel: OnboardingViewModel,
    onOnboardingCompleted: () -> Unit,
    modifier: Modifier = Modifier,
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

                OnboardingEffect.NavigateToInbox -> {
                    onOnboardingCompleted()
                }
            }
        }
    }

    OnboardingScreen(
        uiState = uiState,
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
        modifier = modifier,
    )
}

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
) {
    when (uiState.step) {
        OnboardingStep.EXPLANATION,
        OnboardingStep.ROLE_TRIGGER,
        -> {
            RoleExplanationScreen(
                uiState = uiState,
                onRequestSmsRoleClick = onRequestInitialSmsRoleClick,
                modifier = modifier,
            )
        }

        OnboardingStep.APP_INFO_UNLOCK,
        OnboardingStep.FINAL_GRANT,
        -> {
            RestrictedSettingsUnlockScreen(
                appName = uiState.appName,
                stepLabel = uiState.stepLabel,
                phase = uiState.unlockChecklistPhase,
                selectedOemSkin = uiState.selectedOemSkin,
                isOemGuideExpanded = uiState.isOemGuideExpanded,
                statusAnnouncement = uiState.statusAnnouncement,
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
                modifier = modifier,
            )
        }

        OnboardingStep.NOTIFICATIONS,
        OnboardingStep.COMPLETED,
        -> {
            NotificationsStepScreen(
                uiState = uiState,
                onPrimaryClick = onPrimaryNotificationsClick,
                onSkipClick = onSkipNotificationsClick,
                modifier = modifier,
            )
        }
    }
}

@Composable
private fun RoleExplanationScreen(
    uiState: OnboardingUiState,
    onRequestSmsRoleClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            GuidedStepTopBar(
                stepLabel = uiState.stepLabel,
                onBackClick = null,
            )
        },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surface) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                ) {
                    Button(
                        onClick = onRequestSmsRoleClick,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag(OnboardingTestTags.REQUEST_SMS_ROLE_BUTTON),
                        shape = CircleShape,
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                    ) {
                        Text(
                            text = "Set ${uiState.appName} as default SMS",
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
        },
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
                    text = "Make ${uiState.appName} your default SMS app",
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text =
                        "Android requires your default SMS handler to receive, send, " +
                            "and organize messages on-device before any SMS permissions are used.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (!uiState.statusAnnouncement.isNullOrBlank()) {
                Surface(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(OnboardingTestTags.EXPLANATION_STATUS)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Text(
                        text = uiState.statusAnnouncement,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }

            PromiseFeatureCard(
                icon = Icons.Filled.Lock,
                title = "100% On-device & Offline",
                description =
                    "Zero cloud servers, zero ads, and zero network permissions. " +
                        "OTPs, bank alerts, and personal chats stay on your phone.",
            )

            PromiseFeatureCard(
                icon = Icons.Filled.Sms,
                title = "Existing messages stay untouched",
                description =
                    "Your Android SMS history is never read, modified, or deleted during setup. " +
                        "Categorization runs locally after setup completes.",
            )

            if (uiState.installSource.isRestrictedSettingsGuarded) {
                PromiseFeatureCard(
                    icon = Icons.Filled.Security,
                    title = "Extra unlock step needed (${uiState.installSource.androidVersionLabel})",
                    description =
                        "Because ${uiState.appName} was installed outside an app store, tap below first " +
                            "so Android makes 'Allow restricted settings' available in App Info.",
                )
            }
        }
    }
}

@Composable
private fun NotificationsStepScreen(
    uiState: OnboardingUiState,
    onPrimaryClick: () -> Unit,
    onSkipClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            GuidedStepTopBar(
                stepLabel = uiState.stepLabel,
                onBackClick = null,
            )
        },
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
                    Button(
                        onClick = onPrimaryClick,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag(OnboardingTestTags.NOTIFICATIONS_PRIMARY_BUTTON),
                        shape = CircleShape,
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ),
                    ) {
                        Text(
                            text =
                                if (uiState.requiresRuntimeNotificationPrompt) {
                                    "Allow notifications"
                                } else {
                                    "Finish setup & sort inbox"
                                },
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }

                    if (uiState.requiresRuntimeNotificationPrompt) {
                        TextButton(
                            onClick = onSkipClick,
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag(OnboardingTestTags.NOTIFICATIONS_SKIP_BUTTON),
                            shape = CircleShape,
                        ) {
                            Text(
                                text = "Skip for now",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        },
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
                    text = "Instant OTP & personal alerts",
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text =
                        "Default SMS access is active. Enable notifications so personal chats and " +
                            "one-tap OTP cards alert you immediately while promotions stay silent.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            PromiseFeatureCard(
                icon = Icons.Filled.CheckCircle,
                title = "Default SMS role active",
                description = "${uiState.appName} is ready to organize Personal, Transactions, and Promotions offline.",
            )

            PromiseFeatureCard(
                icon = Icons.Filled.NotificationsActive,
                title = "Lock-screen OTP privacy",
                description = "Verification codes stay hidden on your lock screen by default and promotions never ring.",
            )

            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@Composable
private fun ContactsStepScreen(
    uiState: OnboardingUiState,
    onPrimaryClick: () -> Unit,
    onSkipClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            GuidedStepTopBar(
                stepLabel = uiState.stepLabel,
                onBackClick = null,
            )
        },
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
                    Button(
                        onClick = onPrimaryClick,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag(OnboardingTestTags.CONTACTS_PRIMARY_BUTTON),
                        shape = CircleShape,
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ),
                    ) {
                        Text(
                            text = "Allow contacts",
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }

                    TextButton(
                        onClick = onSkipClick,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag(OnboardingTestTags.CONTACTS_SKIP_BUTTON),
                        shape = CircleShape,
                    ) {
                        Text(
                            text = "Skip for now",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        },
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
                    text = "See names instead of numbers",
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text =
                        "Allow contacts access to display saved contact names across your inbox, " +
                            "notifications, offline search, and new messages.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            PromiseFeatureCard(
                icon = Icons.Filled.Person,
                title = "Search & compose by name",
                description = "Find messages and pick recipients by contact name without memorizing phone numbers.",
            )

            PromiseFeatureCard(
                icon = Icons.Filled.Lock,
                title = "100% private & on-device",
                description = "Contacts are read locally only to match numbers and never leave your phone.",
            )

            Spacer(modifier = Modifier.height(8.dp))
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
        shape = RoundedCornerShape(12.dp),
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
