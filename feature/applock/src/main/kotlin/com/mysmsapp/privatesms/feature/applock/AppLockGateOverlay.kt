package com.mysmsapp.privatesms.feature.applock

import android.content.res.Resources
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPrimaryButton
import com.mysmsapp.privatesms.core.designsystem.component.SharedVaultPinModalSheet
import com.mysmsapp.privatesms.core.designsystem.component.defaultSharedVaultPinSheetStrings
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.core.security.VaultAuthOrchestrator
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricAvailability
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
import com.mysmsapp.privatesms.core.security.rememberVaultAuthOrchestrator
import kotlinx.coroutines.launch

/**
 * Full-screen whole-app lock gate rendered over the app navigation graph on cold start and
 * foreground resume whenever whole-app lock is enabled.
 */
@Composable
fun AppLockGateOverlay(
    authSessionManager: VaultAuthSessionManager,
    biometricAuthenticator: VaultBiometricAuthenticator,
    appName: String,
    modifier: Modifier = Modifier,
    viewModel: AppLockViewModel = viewModel(),
) {
    FlagSecureScreenEffect(enabled = true)

    val resources = LocalResources.current
    val coroutineScope = rememberCoroutineScope()
    val orchestrator =
        rememberVaultAuthOrchestrator(
            authSessionManager = authSessionManager,
            biometricAuthenticator = biometricAuthenticator,
            mainDispatcher = kotlin.coroutines.EmptyCoroutineContext,
        )
    val gateUiState by viewModel.gateUiState.collectAsStateWithLifecycle()
    val isPinConfigured by authSessionManager.isPinConfigured.collectAsStateWithLifecycle()
    val isBiometricUnlockEnabled by authSessionManager.isBiometricUnlockEnabled.collectAsStateWithLifecycle()
    val inactivityTimeoutMillis by authSessionManager.inactivityTimeoutMillis.collectAsStateWithLifecycle()
    val backgroundGraceTimeoutMillis by authSessionManager.backgroundGraceTimeoutMillis.collectAsStateWithLifecycle()
    val effectiveBackgroundGraceTimeoutMillis =
        VaultAuthSessionManager.effectiveBackgroundGraceTimeoutMillis(
            backgroundGraceTimeoutMillis = backgroundGraceTimeoutMillis,
            inactivityTimeoutMillis = inactivityTimeoutMillis,
        )
    val biometricAvailability = orchestrator.biometricAvailability
    val mode =
        resolveGateAuthMode(
            biometricAvailability = biometricAvailability,
            isPinConfigured = isPinConfigured,
            isBiometricUnlockEnabled = isBiometricUnlockEnabled,
        )
    val displayedFeedbackMessage =
        gateUiState.feedbackMessage
            ?: if (mode.isBiometricOnlyLockout) stringResource(R.string.applock_biometrics_unavailable_device) else null

    BackHandler(enabled = true) {
        if (gateUiState.showPinSheet) {
            viewModel.updateGateState { it.copy(showPinSheet = false, pinSheetPrompt = null, pinSheetError = null) }
        }
    }

    fun launchBiometricPrompt() {
        if (!isBiometricUnlockEnabled) return
        launchGateBiometricPrompt(
            appName = appName,
            orchestrator = orchestrator,
            authSessionManager = authSessionManager,
            viewModel = viewModel,
            resources = resources,
        )
    }

    LaunchedEffect(biometricAvailability, isPinConfigured, isBiometricUnlockEnabled) {
        if (biometricAvailability != null && !viewModel.gateUiState.value.hasAttemptedAutoPrompt) {
            viewModel.updateGateState { it.copy(hasAttemptedAutoPrompt = true) }
            triggerGateAutoPrompt(
                mode = mode,
                orchestrator = orchestrator,
                viewModel = viewModel,
                onLaunchBiometric = ::launchBiometricPrompt,
            )
        }
    }

    MySmsModalDialog(
        onDismissRequest = {},
        allowDismiss = false,
        fullScreen = true,
        securePolicy = SecureFlagPolicy.SecureOn,
        containerColor = MaterialTheme.colorScheme.surface,
        testTag = AppLockTestTags.GATE_OVERLAY,
        modifier = modifier,
    ) {
        AppLockGateCardContent(
            appName = appName,
            mode = mode,
            isPinConfigured = isPinConfigured,
            isBiometricUnlockEnabled = isBiometricUnlockEnabled,
            effectiveBackgroundGraceTimeoutMillis = effectiveBackgroundGraceTimeoutMillis,
            displayedFeedbackMessage = displayedFeedbackMessage,
            onLaunchBiometric = ::launchBiometricPrompt,
            onOpenPinSheet = {
                viewModel.updateGateState {
                    it.copy(feedbackMessage = null, pinSheetPrompt = null, pinSheetError = null, showPinSheet = true)
                }
            },
            onRetryAvailabilityCheck = {
                coroutineScope.launch {
                    retryGateBiometricAvailability(
                        orchestrator = orchestrator,
                        isBiometricUnlockEnabled = isBiometricUnlockEnabled,
                        viewModel = viewModel,
                        resources = resources,
                        onLaunchBiometric = ::launchBiometricPrompt,
                    )
                }
            },
        )
    }

    if (gateUiState.showPinSheet) {
        AppLockGatePinSheet(
            gateUiState = gateUiState,
            orchestrator = orchestrator,
            authSessionManager = authSessionManager,
            isBiometricUnlockActive = mode.isBiometricUnlockActive,
            resources = resources,
            viewModel = viewModel,
            onRequestBiometric = ::launchBiometricPrompt,
        )
    }
}

private data class GateAuthMode(
    val isBiometricAvailable: Boolean,
    val isBiometricUnlockActive: Boolean,
    val isPinOnlyMode: Boolean,
    val isBiometricOnlyLockout: Boolean,
)

private fun resolveGateAuthMode(
    biometricAvailability: VaultBiometricAvailability?,
    isPinConfigured: Boolean,
    isBiometricUnlockEnabled: Boolean,
): GateAuthMode {
    val isBiometricAvailable = biometricAvailability == VaultBiometricAvailability.AVAILABLE
    val isBiometricUnlockActive = isBiometricAvailable && isBiometricUnlockEnabled
    val isResolved = biometricAvailability != null
    return GateAuthMode(
        isBiometricAvailable = isBiometricAvailable,
        isBiometricUnlockActive = isBiometricUnlockActive,
        isPinOnlyMode = isResolved && !isBiometricUnlockActive && isPinConfigured,
        isBiometricOnlyLockout = isResolved && !isBiometricAvailable && !isPinConfigured,
    )
}

private fun triggerGateAutoPrompt(
    mode: GateAuthMode,
    orchestrator: VaultAuthOrchestrator,
    viewModel: AppLockViewModel,
    onLaunchBiometric: () -> Unit,
) {
    if (mode.isPinOnlyMode) {
        viewModel.updateGateState { it.copy(showPinSheet = true) }
    } else if (mode.isBiometricUnlockActive && orchestrator.resolveHostActivity() is FragmentActivity) {
        onLaunchBiometric()
    }
}

private suspend fun retryGateBiometricAvailability(
    orchestrator: VaultAuthOrchestrator,
    isBiometricUnlockEnabled: Boolean,
    viewModel: AppLockViewModel,
    resources: Resources,
    onLaunchBiometric: () -> Unit,
) {
    val resolved = orchestrator.refreshBiometricAvailability()
    if (resolved == VaultBiometricAvailability.AVAILABLE) {
        viewModel.updateGateState { it.copy(feedbackMessage = null) }
        if (isBiometricUnlockEnabled && orchestrator.resolveHostActivity() is FragmentActivity) {
            onLaunchBiometric()
        }
    } else {
        viewModel.updateGateState {
            it.copy(feedbackMessage = resources.getString(R.string.applock_biometrics_unavailable_device))
        }
    }
}

private fun launchGateBiometricPrompt(
    appName: String,
    orchestrator: VaultAuthOrchestrator,
    authSessionManager: VaultAuthSessionManager,
    viewModel: AppLockViewModel,
    resources: Resources,
) {
    val isPinConfigured = authSessionManager.isPinConfigured.value
    orchestrator.authenticateWithBiometrics(
        request =
            VaultBiometricPromptRequest(
                title = resources.getString(R.string.applock_gate_biometric_title_format, appName),
                subtitle = resources.getString(R.string.applock_gate_biometric_subtitle),
                negativeButtonText = resources.getString(R.string.applock_gate_pin_cta),
                allowDeviceCredentialFallback = true,
            ),
        onActivityUnavailable = {
            handleGateBiometricUnavailable(
                viewModel = viewModel,
                isPinConfigured = isPinConfigured,
                pinPromptRes = R.string.applock_gate_biometrics_unavailable_use_pin,
                resources = resources,
            )
        },
        onResult = { result ->
            handleGateBiometricResult(
                result = result,
                viewModel = viewModel,
                authSessionManager = authSessionManager,
                isPinConfigured = isPinConfigured,
                resources = resources,
            )
        },
    )
}

private fun handleGateBiometricUnavailable(
    viewModel: AppLockViewModel,
    isPinConfigured: Boolean,
    pinPromptRes: Int,
    resources: Resources,
) {
    if (isPinConfigured) {
        viewModel.updateGateState {
            it.copy(
                pinSheetError = null,
                pinSheetPrompt = resources.getString(pinPromptRes),
                showPinSheet = true,
            )
        }
    } else {
        viewModel.updateGateState {
            it.copy(feedbackMessage = resources.getString(R.string.applock_biometrics_unavailable_device))
        }
    }
}

private fun handleGateBiometricResult(
    result: VaultBiometricAuthResult,
    viewModel: AppLockViewModel,
    authSessionManager: VaultAuthSessionManager,
    isPinConfigured: Boolean,
    resources: Resources,
) {
    when (result) {
        VaultBiometricAuthResult.Succeeded -> {
            viewModel.onGateUnlockSuccess()
            authSessionManager.unlockAppWithBiometricSuccess()
        }

        VaultBiometricAuthResult.Cancelled ->
            viewModel.updateGateState {
                it.copy(feedbackMessage = resources.getString(R.string.applock_gate_biometrics_cancelled))
            }

        VaultBiometricAuthResult.Unavailable ->
            handleGateBiometricUnavailable(
                viewModel = viewModel,
                isPinConfigured = isPinConfigured,
                pinPromptRes = R.string.applock_gate_biometrics_unavailable_enter_pin,
                resources = resources,
            )

        is VaultBiometricAuthResult.Failed ->
            viewModel.updateGateState {
                it.copy(feedbackMessage = resources.getString(R.string.applock_gate_biometrics_failed))
            }
    }
}

@Composable
private fun AppLockGateCardContent(
    appName: String,
    mode: GateAuthMode,
    isPinConfigured: Boolean,
    isBiometricUnlockEnabled: Boolean,
    effectiveBackgroundGraceTimeoutMillis: Long,
    displayedFeedbackMessage: String?,
    onLaunchBiometric: () -> Unit,
    onOpenPinSheet: () -> Unit,
    onRetryAvailabilityCheck: () -> Unit,
) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 16.dp),
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(64.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.secondaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(28.dp),
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))

                Text(
                    text = stringResource(R.string.applock_gate_locked_title_format, appName),
                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { heading() },
                )

                Text(
                    text =
                        stringResource(
                            if (mode.isPinOnlyMode) {
                                R.string.applock_gate_subtitle_pin_only
                            } else {
                                R.string.applock_gate_subtitle
                            },
                        ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )

                if (!displayedFeedbackMessage.isNullOrBlank()) {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .semantics { liveRegion = LiveRegionMode.Assertive }
                                .testTag(AppLockTestTags.GATE_FEEDBACK),
                    ) {
                        Text(
                            text = displayedFeedbackMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))

                if (!mode.isPinOnlyMode && isBiometricUnlockEnabled) {
                    PrivateSmsPrimaryButton(
                        onClick = onLaunchBiometric,
                        shape = CircleShape,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .testTag(AppLockTestTags.GATE_BIOMETRIC_BTN),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Fingerprint,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.applock_gate_biometric_cta),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }

                if (mode.isBiometricOnlyLockout) {
                    OutlinedButton(
                        onClick = onRetryAvailabilityCheck,
                        shape = CircleShape,
                        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
                        colors =
                            ButtonDefaults.outlinedButtonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                                contentColor = MaterialTheme.colorScheme.primary,
                            ),
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag(AppLockTestTags.GATE_RETRY_AVAILABILITY_BTN),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.applock_gate_retry_availability_cta),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }

                if (mode.isPinOnlyMode) {
                    PrivateSmsPrimaryButton(
                        onClick = onOpenPinSheet,
                        shape = CircleShape,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .testTag(AppLockTestTags.GATE_PIN_BTN),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Lock,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.applock_gate_pin_primary_cta),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                } else if (isPinConfigured) {
                    OutlinedButton(
                        onClick = onOpenPinSheet,
                        shape = CircleShape,
                        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
                        colors =
                            ButtonDefaults.outlinedButtonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                                contentColor = MaterialTheme.colorScheme.primary,
                            ),
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag(AppLockTestTags.GATE_PIN_BTN),
                    ) {
                        Text(
                            text = stringResource(R.string.applock_gate_pin_cta),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }

                val footerText =
                    if (effectiveBackgroundGraceTimeoutMillis <= VaultAuthSessionManager.BACKGROUND_GRACE_IMMEDIATE_MILLIS) {
                        stringResource(R.string.applock_gate_footer)
                    } else {
                        stringResource(
                            R.string.applock_gate_footer_with_grace_format,
                            formatBackgroundGraceLabel(effectiveBackgroundGraceTimeoutMillis),
                        )
                    }
                Text(
                    text = footerText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag(AppLockTestTags.GATE_FOOTER),
                )
            }
        }
    }
}

@Composable
private fun AppLockGatePinSheet(
    gateUiState: AppLockGateUiState,
    orchestrator: VaultAuthOrchestrator,
    authSessionManager: VaultAuthSessionManager,
    isBiometricUnlockActive: Boolean,
    resources: Resources,
    viewModel: AppLockViewModel,
    onRequestBiometric: () -> Unit,
) {
    val gatePinStrings =
        defaultSharedVaultPinSheetStrings().let { defaults ->
            val prompt = gateUiState.pinSheetPrompt
            if (!prompt.isNullOrBlank()) {
                defaults.copy(subtitleEnter = prompt)
            } else {
                defaults
            }
        }
    SharedVaultPinModalSheet(
        isPinConfigured = true,
        remainingThrottleSeconds = orchestrator.remainingThrottleSeconds,
        errorMessage = gateUiState.pinSheetError,
        isBusy = orchestrator.isBusy,
        isBiometricAvailable = isBiometricUnlockActive,
        strings = gatePinStrings,
        onClose = {
            viewModel.updateGateState {
                it.copy(showPinSheet = false, pinSheetPrompt = null, pinSheetError = null)
            }
        },
        onRequestBiometricUnlock = onRequestBiometric,
        onRequestDeviceLockRecovery = onRequestBiometric,
        onSubmitPinForUnlock = { pin ->
            orchestrator.submitPin(
                pin = pin,
                verify = authSessionManager::unlockAppWithPin,
                onSuccess = { viewModel.onGateUnlockSuccess() },
                onFailure = {
                    viewModel.updateGateState {
                        it.copy(pinSheetError = resources.getString(R.string.applock_pin_incorrect_error))
                    }
                },
            )
        },
        onConfigureNewPin = { pin -> SecretMemory.zeroize(pin) },
        securePolicy = SecureFlagPolicy.SecureOn,
    )
}
