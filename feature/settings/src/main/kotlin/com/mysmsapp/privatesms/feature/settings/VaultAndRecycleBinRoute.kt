@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mysmsapp.privatesms.core.common.ConversationSignatureOverride
import com.mysmsapp.privatesms.core.common.SensitiveClipboardCopier
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.RetentionPreferencesStore
import com.mysmsapp.privatesms.core.database.VaultContactValidationError
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContact
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactSaveResult
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultTrashInventoryMetrics
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalDialog
import com.mysmsapp.privatesms.core.model.AppBrandConfig
import com.mysmsapp.privatesms.core.model.LauncherIconPreset
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.RecycleBinRetentionWindow
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.core.notifications.DiscreetVaultNotificationPreferences
import com.mysmsapp.privatesms.core.notifications.DiscreetVaultNotificationPreferencesStore
import com.mysmsapp.privatesms.core.security.AndroidXVaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.PinIntrusionAuditEntry
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricAvailability
import com.mysmsapp.privatesms.core.security.VaultSessionMode
import com.mysmsapp.privatesms.core.security.awaitAutoLockDeadline
import com.mysmsapp.privatesms.core.security.awaitThrottleCountdown
import com.mysmsapp.privatesms.core.security.rememberBiometricAvailability
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.DefaultSmsRoleController
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.HiddenThreadSelectionKey
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.custody.SmsSendFailureDetails
import com.mysmsapp.privatesms.core.telephony.custody.SmsSendFailureMapper
import com.mysmsapp.privatesms.core.telephony.custody.SmsSendFailureReason
import com.mysmsapp.privatesms.core.telephony.custody.VaultMmsUriContract
import com.mysmsapp.privatesms.core.telephony.custody.VaultSmsUriContract
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference

enum class VaultSettingsDestination {
    HUB,
    PRIVATE_VAULT,
    RECYCLE_BIN,
    DEFAULT_SMS_OFFBOARDING,
}

sealed interface VaultLoadState<out T> {
    data object Loading : VaultLoadState<Nothing>

    data class Ready<out T>(
        val data: T,
    ) : VaultLoadState<T>
}

/**
 * Stateful Compose route connecting [VaultTrashStateMachine], [VaultAuthSessionManager],
 * [VaultBiometricAuthenticator], and [DefaultSmsRoleController] across the Vault & Recycle Bin
 * hub, Private Vault, Recycle Bin review, and Guided Default-SMS Offboarding flow.
 */
@Composable
@Suppress("LongParameterList", "LongMethod")
fun VaultAndRecycleBinStatefulRoute(
    stateMachine: VaultTrashStateMachine,
    dao: VaultTrashDao,
    authSessionManager: VaultAuthSessionManager,
    roleController: DefaultSmsRoleController,
    onNavigateUpFromHub: () -> Unit,
    onLaunchSystemDefaultSmsPicker: () -> Boolean,
    onRequestEncryptedSafBackup: () -> Unit,
    biometricAuthenticator: VaultBiometricAuthenticator = remember { AndroidXVaultBiometricAuthenticator() },
    clockMillis: () -> Long = { authSessionManager.currentTimeMillis() },
    modifier: Modifier = Modifier,
    discreetVaultNotificationStore: DiscreetVaultNotificationPreferencesStore? = null,
    onClearDiscreetVaultNotification: (() -> Unit)? = null,
    selectedLauncherIconPreset: LauncherIconPreset = LauncherIconPreset.DEFAULT,
    onOpenAppIconDisguiseClick: () -> Unit = {},
    appName: String = AppBrandConfig.DEFAULT_APP_NAME,
    retentionPreferencesStore: RetentionPreferencesStore? = null,
    outboundSmsCustodyHandler: OutboundSmsCustodyHandler? = null,
    activeSimProvider: ActiveSimProvider = EmptyActiveSimProvider,
    enterKeySendsMessage: Boolean = false,
    attachmentUriLoader: MmsAttachmentUriLoader? = null,
    carrierConfigResolver: MmsCarrierConfigResolver? = null,
    attachmentPreparer: MmsAttachmentPreparer = remember { MmsAttachmentPreparer() },
    preRegisteredContactsStore: VaultPreRegisteredContactsStore? = null,
    contactsResolver: ContactsResolver? = null,
    appMetadataDao: AppMetadataDao? = null,
) {
    val context = LocalContext.current
    val hostActivity = LocalActivity.current
    val resources = LocalResources.current
    val accessibilityManager = LocalAccessibilityManager.current
    val scope = rememberCoroutineScope()
    val strings = rememberVaultRouteStrings()
    val discreetEnabledStatusMsg = stringResource(R.string.vault_discreet_alerts_status_enabled)
    val discreetDisabledStatusMsg = stringResource(R.string.vault_discreet_alerts_status_disabled)
    val discreetLabelSavedStatusMsg = stringResource(R.string.vault_discreet_alerts_status_label_saved)
    val recycleBinRetentionSaveErrorMsg = stringResource(R.string.recycle_bin_retention_save_error)
    val privateContactRemovedStatusMsg = stringResource(R.string.private_vault_contact_removed_status)
    val privateContactRestoredStatusMsg = stringResource(R.string.private_vault_contact_restored_status)
    val privateContactSaveFailedMsg = stringResource(R.string.private_vault_contact_save_failed)
    val privateContactRemoveFailedMsg = stringResource(R.string.private_vault_contact_remove_failed)
    val feedback =
        remember(scope, accessibilityManager) {
            VaultRouteFeedbackCoordinator(
                scope = scope,
                accessibilityManager = accessibilityManager,
            )
        }
    val authCoordinator =
        remember(hostActivity, dao, authSessionManager, biometricAuthenticator, feedback, strings) {
            VaultRouteAuthCoordinator(
                hostActivity = hostActivity,
                dao = dao,
                authSessionManager = authSessionManager,
                biometricAuthenticator = biometricAuthenticator,
                feedback = feedback,
                strings = strings,
                clockMillis = clockMillis,
            )
        }

    var destination by rememberSaveable { mutableStateOf(VaultSettingsDestination.HUB) }

    val vaultSessionMode by authSessionManager.vaultSessionMode.collectAsStateWithLifecycle()
    val isVaultUnlocked = vaultSessionMode == VaultSessionMode.UNLOCKED_REAL
    val isDecoyUnlocked = vaultSessionMode == VaultSessionMode.UNLOCKED_DECOY
    val isAuthStateHydrated by authSessionManager.isAuthStateHydrated.collectAsStateWithLifecycle()
    val isAppLockEnabled by authSessionManager.isAppLockEnabled.collectAsStateWithLifecycle()
    val isPinConfigured by authSessionManager.isPinConfigured.collectAsStateWithLifecycle()
    val isDecoyPinConfigured by authSessionManager.isDecoyPinConfigured.collectAsStateWithLifecycle()
    val isHideVaultEntryPointsEnabled by authSessionManager.isHideVaultEntryPointsEnabled.collectAsStateWithLifecycle()
    val hasPinStorageReadError by authSessionManager.hasPinStorageReadError.collectAsStateWithLifecycle()
    val throttledUntilMillis by authSessionManager.throttledUntilMillis.collectAsStateWithLifecycle()
    val inactivityTimeoutMillis by authSessionManager.inactivityTimeoutMillis.collectAsStateWithLifecycle()
    val unacknowledgedFailedAttempts by authSessionManager.unacknowledgedFailedAttempts.collectAsStateWithLifecycle()
    val intrusionAuditEntries by authSessionManager.intrusionAuditEntries.collectAsStateWithLifecycle()

    val pickerHandoffGuard = remember { VaultExternalPickerHandoffGuard() }

    VaultSessionLifecycleEffects(
        authSessionManager = authSessionManager,
        vaultSessionMode = vaultSessionMode,
        inactivityTimeoutMillis = inactivityTimeoutMillis,
        throttledUntilMillis = throttledUntilMillis,
        clockMillis = clockMillis,
        pickerHandoffGuard = pickerHandoffGuard,
        onThrottleSecondsChanged = { authCoordinator.remainingThrottleSeconds = it },
    )

    val observedData =
        rememberVaultObservedData(
            stateMachine = stateMachine,
            authSessionManager = authSessionManager,
            destination = destination,
            vaultSessionMode = vaultSessionMode,
        )
    val discreetControls =
        rememberDiscreetVaultNotificationControls(
            discreetVaultNotificationStore = discreetVaultNotificationStore,
            onClearDiscreetVaultNotification = onClearDiscreetVaultNotification,
            destination = destination,
            vaultSessionMode = vaultSessionMode,
        )
    val effectiveDiscreetStore = discreetControls.store
    val discreetPreferences = discreetControls.preferences
    val clearDiscreetNotificationAction = discreetControls.clearNotificationAction
    val retentionControls =
        rememberRecycleBinRetentionControls(
            retentionPreferencesStore = retentionPreferencesStore,
        )
    val effectiveRetentionStore = retentionControls.store
    val recycleBinRetentionWindow = retentionControls.selectedWindow
    val directChatControls =
        rememberVaultDirectChatControls(
            preRegisteredContactsStore = preRegisteredContactsStore,
            contactsResolver = contactsResolver,
            destination = destination,
            vaultSessionMode = vaultSessionMode,
        )

    val biometricAvailability by rememberBiometricAvailability(
        biometricAuthenticator = biometricAuthenticator,
        allowDeviceCredentialFallback = true,
    )
    val isBiometricAvailable = biometricAvailability == VaultBiometricAvailability.AVAILABLE

    val hasExistingProtectedVaultItems = observedData.metrics?.hasProtectedVaultItems ?: true
    val canBootstrapInitialPin =
        isAuthStateHydrated &&
            !isAppLockEnabled &&
            authSessionManager.canBootstrapInitialPin(
                hasExistingProtectedVaultItems = hasExistingProtectedVaultItems,
            )

    val authUi =
        VaultAuthUiSnapshot(
            isVaultUnlocked = isVaultUnlocked,
            isDecoyUnlocked = isDecoyUnlocked,
            vaultSessionMode = vaultSessionMode,
            isAuthStateHydrated = isAuthStateHydrated,
            isAppLockEnabled = isAppLockEnabled,
            isPinConfigured = isPinConfigured,
            isDecoyPinConfigured = isDecoyPinConfigured,
            isHideVaultEntryPointsEnabled = isHideVaultEntryPointsEnabled,
            hasPinStorageReadError = hasPinStorageReadError,
            isBiometricAvailable = isBiometricAvailable,
            showPinSheet = authCoordinator.showPinSheet,
            showDecoyPinSheet = authCoordinator.showDecoyPinSheet,
            remainingThrottleSeconds = authCoordinator.remainingThrottleSeconds,
            isVerifyingPin = authCoordinator.isVerifyingPin,
        )

    LaunchedEffect(context) {
        VaultPhotoThumbnailCache.registerMemoryTrimCallbackIfNeeded(context)
    }

    LaunchedEffect(isVaultUnlocked) {
        if (!isVaultUnlocked) {
            VaultPhotoThumbnailCache.evictAll()
            authCoordinator.onVaultLocked(
                hasPinStorageReadError = hasPinStorageReadError,
                isPinConfigured = isPinConfigured,
                canBootstrapInitialPin = canBootstrapInitialPin,
            )
        }
    }

    LaunchedEffect(isPinConfigured) {
        if (isPinConfigured) {
            authCoordinator.setPinSheetVisible(false)
        }
    }

    LaunchedEffect(destination) {
        authCoordinator.onDestinationChanged()
        feedback.dismissTransientFeedback()
    }

    LaunchedEffect(destination, isVaultUnlocked) {
        if (destination == VaultSettingsDestination.PRIVATE_VAULT || isVaultUnlocked) {
            clearDiscreetNotificationAction()
        }
    }

    val launchBiometric = {
        authCoordinator.launchBiometricPrompt(
            allowDeviceCredentialFallback = true,
            openPinSetupOnSuccess = false,
            destination = destination,
            authUi = authUi,
            canBootstrapInitialPin = canBootstrapInitialPin,
        )
    }

    BackHandler(enabled = destination != VaultSettingsDestination.HUB) {
        authSessionManager.onVaultUserInteraction()
        authCoordinator.setPinSheetVisible(false)
        feedback.dismissAuthFeedback()
        feedback.dismissTransientFeedback()
        feedback.dismissStatusBanner()
        destination = VaultSettingsDestination.HUB
    }

    VaultDestinationContent(
        destination = destination,
        observedData = observedData,
        authUi = authUi,
        canBootstrapInitialPin = canBootstrapInitialPin,
        feedback = feedback,
        strings = strings,
        dao = dao,
        stateMachine = stateMachine,
        authSessionManager = authSessionManager,
        roleController = roleController,
        clockMillis = clockMillis,
        scope = scope,
        context = context,
        onNavigateUpFromHub = onNavigateUpFromHub,
        onNavigateTo = { next ->
            authSessionManager.onVaultUserInteraction()
            authCoordinator.setPinSheetVisible(false)
            authCoordinator.setDecoyPinSheetVisible(false)
            feedback.dismissAuthFeedback()
            feedback.dismissTransientFeedback()
            feedback.dismissStatusBanner()
            destination = next
        },
        onEmptyRecycleBinRequest = { source ->
            authCoordinator.requestEmptyRecycleBin(
                source = source,
                observedData = observedData,
            )
        },
        onLaunchBiometric = launchBiometric,
        onOpenPinSheet = {
            authCoordinator.openPinSheet(
                destination = destination,
                authUi = authUi,
                canBootstrapInitialPin = canBootstrapInitialPin,
            )
        },
        onClosePinSheet = authCoordinator::closePinSheet,
        onSubmitPinForUnlock = authCoordinator::submitPinForUnlock,
        onConfigureNewPin = { pin ->
            authCoordinator.configureNewPin(pin, hasExistingProtectedVaultItems)
        },
        onToggleHideVaultEntryPoints = authCoordinator::toggleHideVaultEntryPoints,
        onOpenDecoyPinSheet = { authCoordinator.setDecoyPinSheetVisible(true) },
        onCloseDecoyPinSheet = { authCoordinator.setDecoyPinSheetVisible(false) },
        onConfigureDecoyPin = authCoordinator::configureDecoyPin,
        onRemoveDecoyPin = authCoordinator::requestRemoveDecoyPin,
        selectedLauncherIconPreset = selectedLauncherIconPreset,
        onOpenAppIconDisguiseClick = {
            authSessionManager.onVaultUserInteraction()
            onOpenAppIconDisguiseClick()
        },
        appName = appName,
        onLaunchSystemDefaultSmsPicker = onLaunchSystemDefaultSmsPicker,
        onRequestEncryptedSafBackup = onRequestEncryptedSafBackup,
        discreetPreferences = discreetPreferences,
        onToggleDiscreetVaultNotifications = { enabled ->
            authSessionManager.onVaultUserInteraction()
            if (authSessionManager.isUnlocked.value) {
                toggleDiscreetVaultNotifications(
                    enabled = enabled,
                    store = effectiveDiscreetStore,
                    clearDiscreetNotificationAction = clearDiscreetNotificationAction,
                    scope = scope,
                    feedback = feedback,
                    enabledStatusMsg = discreetEnabledStatusMsg,
                    disabledStatusMsg = discreetDisabledStatusMsg,
                    unavailableErrorMsg = strings.discreetUnavailableErrorMsg,
                    saveErrorMsg = strings.discreetSaveErrorMsg,
                    retryLabel = strings.retryActionLabel,
                    isUnlocked = { authSessionManager.isUnlocked.value },
                )
            }
        },
        onSaveDiscreetVaultNotificationLabel = { label ->
            authSessionManager.onVaultUserInteraction()
            if (authSessionManager.isUnlocked.value) {
                saveDiscreetVaultNotificationLabel(
                    label = label,
                    store = effectiveDiscreetStore,
                    scope = scope,
                    feedback = feedback,
                    savedStatusMsg = discreetLabelSavedStatusMsg,
                    unavailableErrorMsg = strings.discreetUnavailableErrorMsg,
                    saveErrorMsg = strings.discreetSaveErrorMsg,
                    retryLabel = strings.retryActionLabel,
                    isUnlocked = { authSessionManager.isUnlocked.value },
                )
            }
        },
        unacknowledgedIntrusionCount = unacknowledgedFailedAttempts,
        intrusionAuditEntries = intrusionAuditEntries,
        onDismissIntrusionAlert = {
            authSessionManager.runIfRealVaultUnlocked { acknowledgeIntrusionAlerts() }
        },
        onClearIntrusionHistory = {
            authSessionManager.runIfRealVaultUnlocked { clearIntrusionAuditLog() }
        },
        recycleBinRetentionWindow = recycleBinRetentionWindow,
        onSelectRecycleBinRetention =
            buildRecycleBinRetentionSelectionCallback(
                store = effectiveRetentionStore,
                scope = scope,
                feedback = feedback,
                formatUpdatedStatusMessage = { selectedWindow ->
                    resources.getString(
                        R.string.recycle_bin_retention_updated_status_format,
                        selectedWindow.days,
                    )
                },
                saveErrorMessage = recycleBinRetentionSaveErrorMsg,
                retryLabel = strings.retryActionLabel,
                onUserInteraction = authSessionManager::onVaultUserInteraction,
            ),
        outboundSmsCustodyHandler = outboundSmsCustodyHandler,
        activeSimProvider = activeSimProvider,
        enterKeySendsMessage = enterKeySendsMessage,
        attachmentUriLoader = attachmentUriLoader,
        carrierConfigResolver = carrierConfigResolver,
        attachmentPreparer = attachmentPreparer,
        onBeginExternalPickerHandoff = pickerHandoffGuard::beginPickerHandoff,
        onEndExternalPickerHandoff = pickerHandoffGuard::endPickerHandoff,
        directChatControls = directChatControls,
        privateContactRemovedStatusMsg = privateContactRemovedStatusMsg,
        privateContactRestoredStatusMsg = privateContactRestoredStatusMsg,
        privateContactSaveFailedMsg = privateContactSaveFailedMsg,
        privateContactRemoveFailedMsg = privateContactRemoveFailedMsg,
        appMetadataDao = appMetadataDao,
        modifier = modifier,
    )

    val canShowHubPinDialog =
        authUi.showPinSheet && authUi.isPinConfigured && !authUi.hasPinStorageReadError
    if (destination == VaultSettingsDestination.HUB && canShowHubPinDialog) {
        HubVaultPinDialog(
            authUi = authUi,
            authFeedbackMessage = feedback.authFeedbackMessage,
            onClose = authCoordinator::closePinSheet,
            onRequestBiometricUnlock = launchBiometric,
            onSubmitPinForUnlock = authCoordinator::submitPinForUnlock,
            onConfigureNewPin = { pin ->
                authCoordinator.configureNewPin(pin, hasExistingProtectedVaultItems)
            },
        )
    }

    EmptyRecycleBinConfirmDialogHost(
        confirmSource = authCoordinator.pendingEmptyBinSource,
        isVaultUnlocked = isVaultUnlocked,
        totalTrashCount = observedData.totalTrashCount,
        nonVaultTrashCount = observedData.nonVaultTrashCount,
        dao = dao,
        stateMachine = stateMachine,
        authSessionManager = authSessionManager,
        feedback = feedback,
        lockedPurgeRequiresUnlockMsg = strings.lockedPurgeRequiresUnlockMsg,
        emptyBinErrorMsg = strings.emptyBinErrorMsg,
        retryActionLabel = strings.retryActionLabel,
        scope = scope,
        context = context,
        onClearConfirmSource = authCoordinator::clearPendingEmptyBin,
        onNavigateToHub = { destination = VaultSettingsDestination.HUB },
        onPromptUnlockForLockedOnlyTrash = { source ->
            authCoordinator.promptUnlockForLockedOnlyTrash(
                source = source,
                destination = destination,
                authUi = authUi,
                canBootstrapInitialPin = canBootstrapInitialPin,
            )
        },
    )

    RemoveDecoyPinConfirmDialogHost(
        isConfirmationVisible = authCoordinator.pendingRemoveDecoyPinConfirmation,
        isVaultUnlocked = isVaultUnlocked,
        isDecoyPinConfigured = isDecoyPinConfigured,
        onDismiss = authCoordinator::dismissRemoveDecoyPinConfirmation,
        onConfirm = authCoordinator::confirmRemoveDecoyPin,
    )
}

/**
 * Single-use in-memory handoff guard preventing a single `ON_STOP` triggered by an external
 * system media/document picker from locking an active Private Vault session while preserving
 * strict auto-lock on normal backgrounding, timeout, and route disposal.
 */
internal class VaultExternalPickerHandoffGuard {
    private var handoffActive: Boolean = false
    private var stopConsumed: Boolean = false

    fun beginPickerHandoff() {
        handoffActive = true
        stopConsumed = false
    }

    fun endPickerHandoff() {
        handoffActive = false
        stopConsumed = false
    }

    fun consumeStopIfPickerHandoff(): Boolean {
        if (handoffActive && !stopConsumed) {
            stopConsumed = true
            return true
        }
        handoffActive = false
        stopConsumed = false
        return false
    }

    fun onLifecycleResumed() {
        if (stopConsumed) {
            handoffActive = false
            stopConsumed = false
        }
    }
}

@Composable
internal fun VaultSessionLifecycleEffects(
    authSessionManager: VaultAuthSessionManager,
    vaultSessionMode: VaultSessionMode,
    inactivityTimeoutMillis: Long,
    throttledUntilMillis: Long,
    clockMillis: () -> Long,
    pickerHandoffGuard: VaultExternalPickerHandoffGuard,
    onThrottleSecondsChanged: (Long) -> Unit,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, authSessionManager, pickerHandoffGuard) {
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_STOP -> {
                        if (!pickerHandoffGuard.consumeStopIfPickerHandoff()) {
                            authSessionManager.lockVaultSession()
                        }
                    }
                    Lifecycle.Event.ON_RESUME -> {
                        pickerHandoffGuard.onLifecycleResumed()
                        authSessionManager.checkVaultAutoLockOnTimeout()
                    }
                    else -> Unit
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            pickerHandoffGuard.endPickerHandoff()
            lifecycleOwner.lifecycle.removeObserver(observer)
            authSessionManager.lockVaultSession()
        }
    }

    val isVaultSessionActive = vaultSessionMode != VaultSessionMode.LOCKED
    LaunchedEffect(isVaultSessionActive, inactivityTimeoutMillis, authSessionManager) {
        if (!isVaultSessionActive) return@LaunchedEffect
        awaitAutoLockDeadline(
            nextDelayMillis = {
                if (authSessionManager.vaultSessionMode.value != VaultSessionMode.LOCKED) {
                    authSessionManager.nextAutoLockDelayMillis()
                } else {
                    null
                }
            },
            checkAutoLockOnTimeout = {
                authSessionManager.checkVaultAutoLockOnTimeout()
                authSessionManager.checkAppLockAutoLockOnTimeout()
            },
        )
    }

    LaunchedEffect(throttledUntilMillis, authSessionManager) {
        awaitThrottleCountdown(
            remainingThrottleMillis = { authSessionManager.remainingThrottleMillis(clockMillis()) },
            onSecondsChanged = onThrottleSecondsChanged,
        )
    }
}

@Composable
private fun rememberVaultObservedData(
    stateMachine: VaultTrashStateMachine,
    authSessionManager: VaultAuthSessionManager,
    destination: VaultSettingsDestination,
    vaultSessionMode: VaultSessionMode,
): VaultObservedData {
    val isVaultUnlocked = vaultSessionMode == VaultSessionMode.UNLOCKED_REAL
    val isDecoyUnlocked = vaultSessionMode == VaultSessionMode.UNLOCKED_DECOY
    val metricsFlow = remember(stateMachine) { stateMachine.observeVaultTrashInventoryMetrics().asLoadStateFlow() }
    val metricsLoadState by metricsFlow.collectAsStateWithLifecycle(initialValue = VaultLoadState.Loading)
    val metrics = (metricsLoadState as? VaultLoadState.Ready)?.data

    val hubLeadFlow =
        remember(stateMachine, destination, isVaultUnlocked) {
            when {
                destination != VaultSettingsDestination.HUB -> flowOf(null)
                isVaultUnlocked -> stateMachine.observeLatestTrashLead()
                else -> stateMachine.observeLatestNonVaultTrashLead()
            }
        }
    val hubLead by hubLeadFlow.collectAsStateWithLifecycle(initialValue = null)
    val hubInventory =
        metrics?.let { currentMetrics ->
            buildHubInventory(
                metrics = currentMetrics,
                leadItem = hubLead,
                isBiometricLocked = !isVaultUnlocked,
            )
        }

    val offboardingFlow =
        remember(stateMachine, authSessionManager, destination) {
            if (destination == VaultSettingsDestination.DEFAULT_SMS_OFFBOARDING) {
                stateMachine.observeInventory(authSessionManager.vaultSessionMode).asLoadStateFlow()
            } else {
                flowOf(VaultLoadState.Loading)
            }
        }
    val offboardingLoadState by offboardingFlow.collectAsStateWithLifecycle(initialValue = VaultLoadState.Loading)

    val vaultEntitiesFlow =
        remember(stateMachine, destination, isVaultUnlocked, isDecoyUnlocked) {
            when {
                destination != VaultSettingsDestination.PRIVATE_VAULT -> flowOf(VaultLoadState.Loading)
                isVaultUnlocked -> stateMachine.observeMessagesByState(MessageStorageState.VAULT_OWNED).asLoadStateFlow()
                isDecoyUnlocked -> flowOf(VaultLoadState.Ready(emptyList()))
                else -> flowOf(VaultLoadState.Loading)
            }
        }
    val vaultLoadState by vaultEntitiesFlow.collectAsStateWithLifecycle(initialValue = VaultLoadState.Loading)

    val trashEntitiesFlow =
        remember(stateMachine, destination, isVaultUnlocked) {
            observeRecycleBinTrashFlow(stateMachine, destination, isVaultUnlocked)
        }
    val trashLoadState by trashEntitiesFlow.collectAsStateWithLifecycle(initialValue = VaultLoadState.Loading)
    val trashEntities = (trashLoadState as? VaultLoadState.Ready)?.data.orEmpty()

    return assembleVaultObservedData(
        metrics = metrics,
        isMetricsLoading = metricsLoadState is VaultLoadState.Loading,
        hubInventory = hubInventory,
        offboardingLoadState = offboardingLoadState,
        vaultLoadState = vaultLoadState,
        trashEntities = trashEntities,
        isTrashEntitiesLoading = trashLoadState is VaultLoadState.Loading,
        destination = destination,
        isVaultUnlocked = isVaultUnlocked,
    )
}

private fun <T> Flow<T>.asLoadStateFlow(): Flow<VaultLoadState<T>> = map { VaultLoadState.Ready(it) }

private fun observeRecycleBinTrashFlow(
    stateMachine: VaultTrashStateMachine,
    destination: VaultSettingsDestination,
    isVaultUnlocked: Boolean,
): Flow<VaultLoadState<List<MessageMetaEntity>>> =
    when {
        destination != VaultSettingsDestination.RECYCLE_BIN -> flowOf(VaultLoadState.Loading)
        isVaultUnlocked -> stateMachine.observeMessagesByState(MessageStorageState.TRASH_OWNED).asLoadStateFlow()
        else -> stateMachine.observeNonVaultTrashedMessages().asLoadStateFlow()
    }

@Suppress("LongParameterList")
private fun assembleVaultObservedData(
    metrics: VaultTrashInventoryMetrics?,
    isMetricsLoading: Boolean,
    hubInventory: VaultTrashInventory?,
    offboardingLoadState: VaultLoadState<VaultTrashInventory>,
    vaultLoadState: VaultLoadState<List<MessageMetaEntity>>,
    trashEntities: List<MessageMetaEntity>,
    isTrashEntitiesLoading: Boolean,
    destination: VaultSettingsDestination,
    isVaultUnlocked: Boolean,
): VaultObservedData {
    val rawLockedVaultTrashCount = if (isVaultUnlocked) 0 else metrics?.vaultOriginatedTrashCount ?: 0
    val rawMetricsTrashCount = metrics?.recycleBinMessageCount ?: 0
    val nonVaultTrashCount =
        if (isVaultUnlocked) {
            maxOf(
                rawMetricsTrashCount,
                if (destination == VaultSettingsDestination.RECYCLE_BIN) trashEntities.size else 0,
            )
        } else {
            maxOf(
                (rawMetricsTrashCount - rawLockedVaultTrashCount).coerceAtLeast(0),
                if (destination == VaultSettingsDestination.RECYCLE_BIN) trashEntities.size else 0,
            )
        }
    val totalTrashCount = nonVaultTrashCount
    return VaultObservedData(
        metrics = metrics,
        isMetricsLoading = isMetricsLoading,
        hubInventory = hubInventory,
        offboardingInventory = (offboardingLoadState as? VaultLoadState.Ready)?.data,
        isOffboardingLoading = offboardingLoadState is VaultLoadState.Loading,
        vaultEntities = (vaultLoadState as? VaultLoadState.Ready)?.data.orEmpty(),
        isVaultEntitiesLoading = vaultLoadState is VaultLoadState.Loading,
        trashEntities = trashEntities,
        isTrashEntitiesLoading = isTrashEntitiesLoading,
        totalTrashCount = totalTrashCount,
        nonVaultTrashCount = nonVaultTrashCount,
    )
}

@Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod")
@Composable
private fun VaultDestinationContent(
    destination: VaultSettingsDestination,
    observedData: VaultObservedData,
    authUi: VaultAuthUiSnapshot,
    canBootstrapInitialPin: Boolean,
    feedback: VaultRouteFeedbackCoordinator,
    strings: VaultRouteStrings,
    dao: VaultTrashDao,
    stateMachine: VaultTrashStateMachine,
    authSessionManager: VaultAuthSessionManager,
    roleController: DefaultSmsRoleController,
    clockMillis: () -> Long,
    scope: CoroutineScope,
    context: Context,
    onNavigateUpFromHub: () -> Unit,
    onNavigateTo: (VaultSettingsDestination) -> Unit,
    onEmptyRecycleBinRequest: (VaultSettingsDestination) -> Unit,
    onLaunchBiometric: () -> Unit,
    onOpenPinSheet: () -> Unit,
    onClosePinSheet: () -> Unit,
    onSubmitPinForUnlock: (CharArray) -> Unit,
    onConfigureNewPin: (CharArray) -> Unit,
    onToggleHideVaultEntryPoints: (Boolean) -> Unit = {},
    onOpenDecoyPinSheet: () -> Unit = {},
    onCloseDecoyPinSheet: () -> Unit = {},
    onConfigureDecoyPin: (CharArray) -> Unit = {},
    onRemoveDecoyPin: () -> Unit = {},
    selectedLauncherIconPreset: LauncherIconPreset = LauncherIconPreset.DEFAULT,
    onOpenAppIconDisguiseClick: () -> Unit = {},
    appName: String = AppBrandConfig.DEFAULT_APP_NAME,
    onLaunchSystemDefaultSmsPicker: () -> Boolean,
    onRequestEncryptedSafBackup: () -> Unit,
    discreetPreferences: DiscreetVaultNotificationPreferences = DiscreetVaultNotificationPreferences(),
    onToggleDiscreetVaultNotifications: (Boolean) -> Unit = {},
    onSaveDiscreetVaultNotificationLabel: (String) -> Unit = {},
    unacknowledgedIntrusionCount: Int = 0,
    intrusionAuditEntries: List<PinIntrusionAuditEntry> = emptyList(),
    onDismissIntrusionAlert: () -> Unit = {},
    onClearIntrusionHistory: () -> Unit = {},
    recycleBinRetentionWindow: RecycleBinRetentionWindow = RecycleBinRetentionWindow.DAYS_30,
    onSelectRecycleBinRetention: ((RecycleBinRetentionWindow) -> Unit)? = null,
    outboundSmsCustodyHandler: OutboundSmsCustodyHandler? = null,
    activeSimProvider: ActiveSimProvider = EmptyActiveSimProvider,
    enterKeySendsMessage: Boolean = false,
    attachmentUriLoader: MmsAttachmentUriLoader? = null,
    carrierConfigResolver: MmsCarrierConfigResolver? = null,
    attachmentPreparer: MmsAttachmentPreparer = remember { MmsAttachmentPreparer() },
    onBeginExternalPickerHandoff: () -> Unit = {},
    onEndExternalPickerHandoff: () -> Unit = {},
    directChatControls: VaultDirectChatControls = VaultDirectChatControls(),
    privateContactRemovedStatusMsg: String = "",
    privateContactRestoredStatusMsg: String = "",
    privateContactSaveFailedMsg: String = "",
    privateContactRemoveFailedMsg: String = "",
    appMetadataDao: AppMetadataDao? = null,
    modifier: Modifier = Modifier,
) {
    val resources = LocalResources.current
    var vaultSearchQuery by remember { mutableStateOf("") }
    var vaultFilteredMessages by remember { mutableStateOf<List<MessageMetaRecord>?>(null) }
    val vaultMessages =
        remember(authUi.isVaultUnlocked, observedData.vaultEntities) {
            if (authUi.isVaultUnlocked) {
                observedData.vaultEntities.map { it.toDomainModel() }
            } else {
                emptyList()
            }
        }
    val trashedMessages =
        remember(observedData.trashEntities) {
            observedData.trashEntities.map { it.toDomainModel() }
        }
    val isVaultSearchActive =
        destination == VaultSettingsDestination.PRIVATE_VAULT &&
            authUi.isVaultUnlocked &&
            vaultSearchQuery.isNotBlank()

    LaunchedEffect(destination, authUi.isVaultUnlocked) {
        if (destination != VaultSettingsDestination.PRIVATE_VAULT || !authUi.isVaultUnlocked) {
            if (vaultSearchQuery.isNotEmpty()) {
                vaultSearchQuery = ""
            }
            if (vaultFilteredMessages != null) {
                vaultFilteredMessages = null
            }
        }
    }

    LaunchedEffect(destination, authUi.isVaultUnlocked, vaultSearchQuery, vaultMessages) {
        if (!isVaultSearchActive) {
            if (vaultFilteredMessages != null) {
                vaultFilteredMessages = null
            }
        } else {
            delay(VAULT_SEARCH_DEBOUNCE_MS)
            val matchingMessages =
                runVaultGuarded {
                    val matchingIds =
                        withContext(Dispatchers.IO) {
                            searchVaultedMessageIds(
                                dao = dao,
                                items = vaultMessages,
                                query = vaultSearchQuery,
                            )
                        }
                    withContext(Dispatchers.Default) {
                        vaultMessages.filter { it.messageMetaId in matchingIds }
                    }
                }.getOrElse {
                    feedback.showErrorFeedback(strings.vaultSearchLoadErrorMsg)
                    withContext(Dispatchers.Default) {
                        filterPrivateVaultMessages(
                            messages = vaultMessages,
                            archivedSearchableTextById = emptyMap(),
                            query = vaultSearchQuery,
                        )
                    }
                }
            withContext(Dispatchers.Main.immediate) {
                vaultFilteredMessages = matchingMessages
            }
        }
    }

    when (destination) {
        VaultSettingsDestination.HUB -> {
            val defaultSmsStatusCheckJobRef = remember(roleController) { AtomicReference<Job?>(null) }
            DisposableEffect(roleController) {
                onDispose {
                    defaultSmsStatusCheckJobRef.getAndSet(null)?.cancel()
                }
            }
            val activeBanner = feedback.statusBanner
            VaultAndRecycleBinScreen(
                inventory = observedData.hubInventory,
                isLoading = observedData.isMetricsLoading,
                statusMessage = activeBanner?.message,
                statusSeverity = activeBanner?.severity ?: AccessibleStatusBannerSeverity.Info,
                onDismissStatusMessage = feedback::dismissStatusBanner,
                authFeedbackMessage = feedback.authFeedbackMessage,
                onDismissAuthFeedback = feedback::dismissAuthFeedback,
                snackbarHostState = feedback.snackbarHostState,
                onNavigateBack = onNavigateUpFromHub,
                onManageVaultClick = { onNavigateTo(VaultSettingsDestination.PRIVATE_VAULT) },
                onReviewRecycleBinClick = { onNavigateTo(VaultSettingsDestination.RECYCLE_BIN) },
                onEmptyRecycleBinClick = { onEmptyRecycleBinRequest(VaultSettingsDestination.HUB) },
                onRestoreOrBackupBeforeSwitchingClick = {
                    onNavigateTo(VaultSettingsDestination.DEFAULT_SMS_OFFBOARDING)
                },
                onCheckDefaultSmsStatusClick = {
                    authSessionManager.onVaultUserInteraction()
                    defaultSmsStatusCheckJobRef.getAndSet(null)?.cancel()
                    defaultSmsStatusCheckJobRef.set(
                        scope.launch {
                            val isDefaultSms =
                                runVaultGuarded {
                                    withContext(Dispatchers.IO) {
                                        roleController.refreshRoleState().isDefaultSmsApp
                                    }
                                }.getOrDefault(false)
                            val statusMsg =
                                if (isDefaultSms) {
                                    strings.defaultSmsActiveMsg
                                } else {
                                    strings.defaultSmsInactiveMsg
                                }
                            feedback.showStatusBanner(statusMsg, AccessibleStatusBannerSeverity.Info)
                        },
                    )
                },
                unacknowledgedIntrusionCount = if (authUi.isVaultUnlocked) unacknowledgedIntrusionCount else 0,
                intrusionAuditEntries = if (authUi.isVaultUnlocked) intrusionAuditEntries else emptyList(),
                onDismissIntrusionAlert = onDismissIntrusionAlert,
                onClearIntrusionHistory = onClearIntrusionHistory,
                recycleBinRetentionWindow = recycleBinRetentionWindow,
                onSelectRecycleBinRetention = onSelectRecycleBinRetention,
                modifier = modifier,
            )
        }

        VaultSettingsDestination.PRIVATE_VAULT -> {
            var isDefaultSmsApp by remember(roleController) { mutableStateOf(false) }
            var activeSims by remember(activeSimProvider) { mutableStateOf<List<ActiveSimSlot>>(emptyList()) }
            var defaultSmsSubId by remember(activeSimProvider) {
                mutableIntStateOf(SubscriptionManager.INVALID_SUBSCRIPTION_ID)
            }
            LifecycleResumeEffect(roleController, activeSimProvider) {
                val refreshJob =
                    scope.launch {
                        val (refreshedIsDefaultSmsApp, refreshedActiveSims, refreshedDefaultSmsSubId) =
                            withContext(Dispatchers.IO) {
                                val roleIsDefault =
                                    runVaultGuarded { roleController.refreshRoleState().isDefaultSmsApp }
                                        .getOrDefault(false)
                                val sims =
                                    runVaultGuarded { activeSimProvider.getActiveSims() }
                                        .getOrDefault(emptyList())
                                val defaultSubId =
                                    sims.firstOrNull { it.isDefaultSms }?.subscriptionId
                                        ?: runVaultGuarded { activeSimProvider.getDefaultSmsSubscriptionId() }
                                            .getOrDefault(SubscriptionManager.INVALID_SUBSCRIPTION_ID)
                                Triple(roleIsDefault, sims, defaultSubId)
                            }
                        isDefaultSmsApp = refreshedIsDefaultSmsApp
                        activeSims = refreshedActiveSims
                        defaultSmsSubId = refreshedDefaultSmsSubId
                    }
                onPauseOrDispose {
                    refreshJob.cancel()
                }
            }
            val retryingMessageIds =
                outboundSmsCustodyHandler
                    ?.inFlightVaultRetryIds
                    ?.collectAsStateWithLifecycle()
                    ?.value
                    ?: emptySet()
            val composerPrefs =
                rememberVaultComposerPreferences(
                    appMetadataDao = appMetadataDao,
                    activeSims = activeSims,
                    isVaultUnlocked = authUi.isVaultUnlocked,
                )
            val onLoadThreadSignatureOverride: (suspend (PrivateVaultThreadSummary) -> ConversationSignatureOverride)? =
                composerPrefs.appMetadataDao?.let { metadataDao ->
                    { thread ->
                        if (!authSessionManager.isUnlocked.value) {
                            ConversationSignatureOverride.Inherit
                        } else {
                            withContext(Dispatchers.IO) {
                                loadVaultThreadSignatureOverrideSuspend(
                                    appMetadataDao = metadataDao,
                                    thread = thread,
                                )
                            }
                        }
                    }
                }
            val onLoadReaderContent: suspend (MessageMetaRecord) -> VaultArchivedMessageContent? =
                remember(dao, authSessionManager, feedback, strings) {
                    { item ->
                        if (!authSessionManager.isUnlocked.value) {
                            null
                        } else {
                            val content =
                                runVaultGuarded {
                                    withContext(Dispatchers.IO) {
                                        loadArchivedVaultMessageContent(dao = dao, item = item)
                                    }
                                }.getOrElse {
                                    feedback.showErrorFeedback(strings.vaultReaderLoadErrorMsg)
                                    null
                                }
                            withContext(Dispatchers.Main.immediate) { content }
                        }
                    }
                }
            val onLoadThreadReaderContent: suspend (List<MessageMetaRecord>) -> Map<Long, VaultArchivedMessageContent> =
                remember(dao, authSessionManager, feedback, strings) {
                    { items ->
                        if (!authSessionManager.isUnlocked.value || items.isEmpty()) {
                            emptyMap()
                        } else {
                            runVaultGuarded {
                                withContext(Dispatchers.IO) {
                                    loadArchivedVaultThreadContent(dao = dao, items = items)
                                }
                            }.getOrElse {
                                feedback.showErrorFeedback(strings.vaultReaderLoadErrorMsg)
                                emptyMap()
                            }
                        }
                    }
                }
            val onObserveThreadSmsEnvelopes =
                remember(dao) {
                    { thread: PrivateVaultThreadSummary ->
                        dao.observeArchivedSmsForVaultThread(
                            threadId = thread.threadId,
                            normalizedAddress = thread.normalizedAddress,
                        )
                    }
                }
            val onObserveThreadMmsPdus =
                remember(dao) {
                    { thread: PrivateVaultThreadSummary ->
                        dao.observeArchivedMmsPdusForVaultThread(
                            threadId = thread.threadId,
                            normalizedAddress = thread.normalizedAddress,
                        )
                    }
                }
            val undoMoveVaultToTrash: (List<Long>) -> Unit = { movedIds ->
                if (movedIds.isNotEmpty() && authSessionManager.isUnlocked.value) {
                    authSessionManager.onVaultUserInteraction()
                    launchGuardedVaultMutation(
                        scope = scope,
                        feedback = feedback,
                        errorMessage = strings.restoreFromBinErrorMsg,
                        retryLabel = strings.retryActionLabel,
                        precondition = { authSessionManager.isUnlocked.value },
                        mutation = {
                            stateMachine.restoreFromTrash(
                                messageMetaIds = movedIds,
                                destinationOverride = MessageStorageState.VAULT_OWNED,
                            )
                        },
                        onSuccess = { restored ->
                            val restoredMessage =
                                if (restored.size == 1) {
                                    strings.restoredToVaultMsg
                                } else {
                                    resources.getQuantityString(
                                        R.plurals.recycle_bin_restored_vault_batch_status,
                                        restored.size,
                                        restored.size,
                                    )
                                }
                            feedback.showTransientFeedback(restoredMessage)
                        },
                    )
                }
            }
            val undoRemovePrivateContact: (VaultPreRegisteredContact) -> Unit = { removedContact ->
                val store = directChatControls.store
                if (store != null && authSessionManager.isUnlocked.value) {
                    authSessionManager.onVaultUserInteraction()
                    launchGuardedVaultMutation(
                        scope = scope,
                        feedback = feedback,
                        errorMessage = privateContactSaveFailedMsg,
                        retryLabel = strings.retryActionLabel,
                        precondition = { authSessionManager.isUnlocked.value },
                        mutation = {
                            withContext(Dispatchers.IO) {
                                val result =
                                    store.registerContact(
                                        rawAddress =
                                            removedContact.displayAddress.ifBlank {
                                                removedContact.normalizedAddress
                                            },
                                        displayName = removedContact.displayName,
                                        nowMillis = clockMillis(),
                                        createdAtMillis = removedContact.createdAtMillis,
                                    )
                                check(result.isSuccess) {
                                    "Failed to restore private contact rule: ${result.error}"
                                }
                                result
                            }
                        },
                        onSuccess = {
                            feedback.showTransientFeedback(privateContactRestoredStatusMsg)
                        },
                    )
                }
            }
            PrivateVaultManagementScreen(
                isUnlocked = authUi.isVaultUnlocked,
                isDecoyMode = authUi.isDecoyUnlocked,
                vaultMessages = vaultMessages,
                isLoading = observedData.isVaultEntitiesLoading,
                onNavigateBack = { onNavigateTo(VaultSettingsDestination.HUB) },
                onLockVaultNow = {
                    SensitiveClipboardCopier.clearTrackedSensitiveClipboard(context)
                    authSessionManager.lockVaultSession()
                },
                onRequestBiometricUnlock = onLaunchBiometric,
                onUnvaultMessageToInbox = { id ->
                    authSessionManager.onVaultUserInteraction()
                    if (authSessionManager.isUnlocked.value) {
                        launchGuardedVaultMutation(
                            scope = scope,
                            feedback = feedback,
                            errorMessage = strings.unvaultErrorMsg,
                            retryLabel = strings.retryActionLabel,
                            precondition = { authSessionManager.isUnlocked.value },
                            mutation = { stateMachine.unvaultToInbox(listOf(id)) },
                            onSuccess = {
                                feedback.showTransientFeedback(strings.conversationRestoredMsg)
                            },
                        )
                    }
                },
                onMoveVaultMessageToTrash = { id ->
                    authSessionManager.onVaultUserInteraction()
                    if (authSessionManager.isUnlocked.value) {
                        launchGuardedVaultMutation(
                            scope = scope,
                            feedback = feedback,
                            errorMessage = strings.moveToBinErrorMsg,
                            retryLabel = strings.retryActionLabel,
                            precondition = { authSessionManager.isUnlocked.value },
                            mutation = { stateMachine.moveToTrash(listOf(id)) },
                            onSuccess = { moved ->
                                val movedIds = moved.map { it.messageMetaId }
                                if (movedIds.isNotEmpty()) {
                                    feedback.showActionFeedback(
                                        message = strings.movedToBinMsg,
                                        actionLabel = strings.undoActionLabel,
                                        onAction = { undoMoveVaultToTrash(movedIds) },
                                    )
                                } else {
                                    feedback.showTransientFeedback(strings.movedToBinMsg)
                                }
                            },
                        )
                    }
                },
                onUnvaultMessagesToInbox = { ids ->
                    authSessionManager.onVaultUserInteraction()
                    if (ids.isNotEmpty() && authSessionManager.isUnlocked.value) {
                        launchGuardedVaultMutation(
                            scope = scope,
                            feedback = feedback,
                            errorMessage = strings.unvaultErrorMsg,
                            retryLabel = strings.retryActionLabel,
                            precondition = { authSessionManager.isUnlocked.value },
                            mutation = { stateMachine.unvaultToInbox(ids) },
                            onSuccess = { restored ->
                                val count = restored.size
                                val message =
                                    resources.getQuantityString(
                                        R.plurals.private_vault_unvaulted_batch_status,
                                        count,
                                        count,
                                    )
                                feedback.showTransientFeedback(message)
                            },
                        )
                    }
                },
                onMoveVaultMessagesToTrash = { ids ->
                    authSessionManager.onVaultUserInteraction()
                    if (ids.isNotEmpty() && authSessionManager.isUnlocked.value) {
                        launchGuardedVaultMutation(
                            scope = scope,
                            feedback = feedback,
                            errorMessage = strings.moveToBinErrorMsg,
                            retryLabel = strings.retryActionLabel,
                            precondition = { authSessionManager.isUnlocked.value },
                            mutation = { stateMachine.moveToTrash(ids) },
                            onSuccess = { moved ->
                                val movedIds = moved.map { it.messageMetaId }
                                val count = movedIds.size
                                val message =
                                    resources.getQuantityString(
                                        R.plurals.private_vault_trashed_batch_status,
                                        count,
                                        count,
                                    )
                                if (movedIds.isNotEmpty()) {
                                    feedback.showActionFeedback(
                                        message = message,
                                        actionLabel = strings.undoActionLabel,
                                        onAction = { undoMoveVaultToTrash(movedIds) },
                                    )
                                } else {
                                    feedback.showTransientFeedback(message)
                                }
                            },
                        )
                    }
                },
                filteredVaultMessages = if (isVaultSearchActive) (vaultFilteredMessages ?: vaultMessages) else null,
                searchQuery = vaultSearchQuery,
                onSearchQueryChange = { updated ->
                    vaultSearchQuery = updated
                    if (updated.isBlank() && vaultFilteredMessages != null) {
                        vaultFilteredMessages = null
                    }
                },
                onLoadReaderContent = onLoadReaderContent,
                onLoadThreadReaderContent = onLoadThreadReaderContent,
                onDecodeVaultImage = { metadata, maxDimensionPx ->
                    if (!authSessionManager.isUnlocked.value) {
                        null
                    } else {
                        withContext(Dispatchers.IO) {
                            decodeEncryptedVaultImage(
                                openDecryptingStream = stateMachine::openEncryptedAttachmentInputStream,
                                metadata = metadata,
                                maxDimensionPx = maxDimensionPx,
                            )
                        }
                    }
                },
                onLoadVaultThumbnail = { metadata, maxDimensionPx ->
                    if (!authSessionManager.isUnlocked.value) {
                        null
                    } else {
                        VaultPhotoThumbnailCache.getOrLoad(
                            metadata = metadata,
                            maxDimensionPx = maxDimensionPx,
                            isAllowed = { authSessionManager.isUnlocked.value },
                            decode = { attachmentMetadata, targetDimensionPx ->
                                decodeEncryptedVaultImage(
                                    openDecryptingStream = stateMachine::openEncryptedAttachmentInputStream,
                                    metadata = attachmentMetadata,
                                    maxDimensionPx = targetDimensionPx,
                                )
                            },
                        )
                    }
                },
                onUserInteraction = { authSessionManager.onVaultUserInteraction() },
                isPinConfigured = authUi.isPinConfigured,
                isDecoyPinConfigured = authUi.isDecoyPinConfigured,
                hideVaultEntryPoints = authUi.isHideVaultEntryPointsEnabled,
                hasPinStorageReadError = authUi.hasPinStorageReadError,
                canBootstrapInitialPin = canBootstrapInitialPin,
                isBiometricAvailable = authUi.isBiometricAvailable,
                showPinSheet = authUi.showPinSheet,
                showDecoyPinSheet = authUi.showDecoyPinSheet,
                remainingThrottleSeconds = authUi.remainingThrottleSeconds,
                authFeedbackMessage = feedback.authFeedbackMessage,
                isVerifyingPin = authUi.isVerifyingPin,
                onOpenPinSheet = onOpenPinSheet,
                onClosePinSheet = onClosePinSheet,
                onRequestDeviceLockRecovery = onLaunchBiometric,
                onSubmitPinForUnlock = onSubmitPinForUnlock,
                onConfigureNewPin = onConfigureNewPin,
                onToggleHideVaultEntryPoints = onToggleHideVaultEntryPoints,
                onOpenDecoyPinSheet = onOpenDecoyPinSheet,
                onCloseDecoyPinSheet = onCloseDecoyPinSheet,
                onConfigureDecoyPin = onConfigureDecoyPin,
                onRemoveDecoyPin = onRemoveDecoyPin,
                discreetVaultNotificationsEnabled = discreetPreferences.enabled,
                discreetVaultNotificationLabel = discreetPreferences.customLabel,
                onToggleDiscreetVaultNotifications = onToggleDiscreetVaultNotifications,
                onSaveDiscreetVaultNotificationLabel = onSaveDiscreetVaultNotificationLabel,
                selectedLauncherIconPreset = selectedLauncherIconPreset,
                onOpenAppIconDisguiseClick = onOpenAppIconDisguiseClick,
                appName = appName,
                isDefaultSmsApp = isDefaultSmsApp,
                activeSims = activeSims,
                defaultSmsSubId = defaultSmsSubId,
                enterKeySendsMessage = enterKeySendsMessage,
                simpleCharactersEnabled = composerPrefs.simpleCharactersEnabled,
                signatureSettings = composerPrefs.signatureSettings,
                onLoadThreadSignatureOverride = onLoadThreadSignatureOverride,
                onObserveThreadSmsEnvelopes = onObserveThreadSmsEnvelopes,
                onObserveThreadMmsPdus = onObserveThreadMmsPdus,
                attachmentUriLoader = attachmentUriLoader,
                carrierConfigResolver = carrierConfigResolver,
                attachmentPreparer = attachmentPreparer,
                onBeginExternalPickerHandoff = onBeginExternalPickerHandoff,
                onEndExternalPickerHandoff = onEndExternalPickerHandoff,
                isVaultUnlockedNow = { authSessionManager.isUnlocked.value },
                onLoadSendFailureDetails =
                    outboundSmsCustodyHandler?.let { handler ->
                        { messageMetaId ->
                            runVaultGuarded {
                                withContext(Dispatchers.IO) {
                                    handler.getRecordedSendFailure(VaultSmsUriContract.buildUri(messageMetaId))
                                }
                            }.getOrNull()
                        }
                    },
                onLoadMmsSendFailureDetails =
                    outboundSmsCustodyHandler?.let { handler ->
                        { messageMetaId ->
                            runVaultGuarded {
                                withContext(Dispatchers.IO) {
                                    handler.getRecordedVaultMmsSendFailure(VaultMmsUriContract.buildUri(messageMetaId))
                                }
                            }.getOrNull()
                        }
                    },
                onSendVaultReplyWithSignatureOption =
                    outboundSmsCustodyHandler?.let { handler ->
                        { thread, body, subId, includeSignature ->
                            authSessionManager.onVaultUserInteraction()
                            val replyAddress = thread.replyAddress?.trim()
                            if (!authSessionManager.isUnlocked.value) {
                                vaultRouteGuardFailure(
                                    reason = "Vault locked",
                                    messageResId = R.string.private_vault_send_error_vault_locked,
                                )
                            } else if (replyAddress.isNullOrBlank()) {
                                vaultRouteGuardFailure(
                                    reason = "Inline replies require a single SMS recipient",
                                    messageResId = R.string.private_vault_send_error_single_recipient_required,
                                )
                            } else {
                                runVaultGuarded {
                                    withContext(Dispatchers.IO) {
                                        if (thread.threadId <= 0L) {
                                            directChatControls.store?.registerContact(
                                                rawAddress = replyAddress,
                                                displayName = thread.displayTitle.takeIf { it != replyAddress },
                                                nowMillis = clockMillis(),
                                            )
                                        }
                                        handler.sendVaultSmsSuspend(
                                            threadId = thread.threadId,
                                            recipient = replyAddress,
                                            displayTitle = thread.displayTitle,
                                            body = body,
                                            subId = subId,
                                            timestampEpochMs = clockMillis(),
                                            includeSignature = includeSignature,
                                        )
                                    }
                                }.getOrElse { error ->
                                    OutboundSmsResult.Failed(
                                        failedUris = emptyList(),
                                        reason = "Vault message failed to send",
                                        failureDetails = SmsSendFailureMapper.fromDispatchException(error),
                                    )
                                }
                            }
                        }
                    },
                onSendVaultMmsReply =
                    outboundSmsCustodyHandler?.let { handler ->
                        { thread, textBody, attachments, subId ->
                            authSessionManager.onVaultUserInteraction()
                            val replyAddress = thread.replyAddress?.trim()
                            if (!authSessionManager.isUnlocked.value) {
                                vaultRouteGuardFailure(
                                    reason = "Vault locked",
                                    messageResId = R.string.private_vault_send_error_vault_locked,
                                )
                            } else if (replyAddress.isNullOrBlank()) {
                                vaultRouteGuardFailure(
                                    reason = "Inline replies require a single recipient",
                                    messageResId = R.string.private_vault_send_error_single_recipient_required,
                                )
                            } else {
                                runVaultGuarded {
                                    withContext(Dispatchers.IO) {
                                        if (thread.threadId <= 0L) {
                                            directChatControls.store?.registerContact(
                                                rawAddress = replyAddress,
                                                displayName = thread.displayTitle.takeIf { it != replyAddress },
                                                nowMillis = clockMillis(),
                                            )
                                        }
                                        handler.sendVaultMmsSuspend(
                                            threadId = thread.threadId,
                                            recipient = replyAddress,
                                            displayTitle = thread.displayTitle,
                                            textBody = textBody,
                                            attachments = attachments,
                                            subId = subId,
                                            timestampEpochMs = clockMillis(),
                                        )
                                    }
                                }.getOrElse { error ->
                                    OutboundSmsResult.Failed(
                                        failedUris = emptyList(),
                                        reason = "Vault MMS failed to send",
                                        failureDetails = SmsSendFailureMapper.fromDispatchException(error),
                                    )
                                }
                            }
                        }
                    },
                onRetryVaultReply =
                    outboundSmsCustodyHandler?.let { handler ->
                        { messageMetaId, subIdOverride ->
                            authSessionManager.onVaultUserInteraction()
                            if (!authSessionManager.isUnlocked.value) {
                                vaultRouteGuardFailure(
                                    reason = "Vault locked",
                                    messageResId = R.string.private_vault_send_error_vault_locked,
                                )
                            } else {
                                runVaultGuarded {
                                    withContext(Dispatchers.IO) {
                                        handler.retryVaultMessageSuspend(
                                            messageMetaId = messageMetaId,
                                            subIdOverride = subIdOverride,
                                            timestampEpochMs = clockMillis(),
                                        )
                                    }
                                }.getOrElse { error ->
                                    OutboundSmsResult.Failed(
                                        failedUris = listOf(VaultSmsUriContract.buildUri(messageMetaId)),
                                        reason = "Retry dispatch failed",
                                        failureDetails = SmsSendFailureMapper.fromDispatchException(error),
                                    )
                                }
                            }
                        }
                    },
                retryingMessageIds = retryingMessageIds,
                onShowTransientMessage = { message -> feedback.showTransientFeedback(message) },
                snackbarHostState = feedback.snackbarHostState,
                preRegisteredContacts = directChatControls.preRegisteredContacts,
                onRegisterPrivateContact =
                    directChatControls.store?.let { store ->
                        { rawAddress, displayName ->
                            authSessionManager.onVaultUserInteraction()
                            if (!authSessionManager.isUnlocked.value) {
                                VaultPreRegisteredContactSaveResult(
                                    contact = null,
                                    error = VaultContactValidationError.INVALID_ADDRESS,
                                )
                            } else {
                                withContext(Dispatchers.IO) {
                                    store.registerContact(
                                        rawAddress = rawAddress,
                                        displayName = displayName,
                                        nowMillis = clockMillis(),
                                    )
                                }
                            }
                        }
                    },
                onRemovePrivateContact =
                    directChatControls.store?.let { store ->
                        { normalizedAddress ->
                            authSessionManager.onVaultUserInteraction()
                            if (authSessionManager.isUnlocked.value) {
                                val capturedContact =
                                    directChatControls.preRegisteredContacts.firstOrNull {
                                        it.normalizedAddress == normalizedAddress
                                    }
                                launchGuardedVaultMutation(
                                    scope = scope,
                                    feedback = feedback,
                                    errorMessage = privateContactRemoveFailedMsg,
                                    retryLabel = strings.retryActionLabel,
                                    precondition = { authSessionManager.isUnlocked.value },
                                    mutation = {
                                        withContext(Dispatchers.IO) {
                                            val contactToRemove =
                                                capturedContact
                                                    ?: store.getContacts().firstOrNull {
                                                        it.normalizedAddress == normalizedAddress
                                                    }
                                            val removed =
                                                store.removeContact(
                                                    addressOrNormalized = normalizedAddress,
                                                    nowMillis = clockMillis(),
                                                )
                                            removed to contactToRemove
                                        }
                                    },
                                    onSuccess = { (removed, removedContact) ->
                                        if (removed) {
                                            if (removedContact != null) {
                                                feedback.showActionFeedback(
                                                    message = privateContactRemovedStatusMsg,
                                                    actionLabel = strings.undoActionLabel,
                                                    onAction = { undoRemovePrivateContact(removedContact) },
                                                )
                                            } else {
                                                feedback.showTransientFeedback(privateContactRemovedStatusMsg)
                                            }
                                        }
                                    },
                                )
                            }
                        }
                    },
                contactsResolver = directChatControls.contactsResolver,
                modifier = modifier,
            )
        }

        VaultSettingsDestination.RECYCLE_BIN -> {
            @Suppress("LongParameterList")
            fun runRecycleBinBatch(
                ids: List<Long>,
                errorMessage: String,
                @PluralsRes successPluralRes: Int,
                onBeforeMutation: ((selection: RecycleBinBatchSelection, isUnlocked: Boolean) -> Boolean)? = null,
                precondition: (RecycleBinBatchSelection) -> Boolean = { true },
                mutation: suspend (RecycleBinBatchSelection) -> Int,
            ) {
                launchRecycleBinBatchMutation(
                    ids = ids,
                    trashEntities = observedData.trashEntities,
                    authSessionManager = authSessionManager,
                    scope = scope,
                    feedback = feedback,
                    context = context,
                    errorMessage = errorMessage,
                    retryLabel = strings.retryActionLabel,
                    successPluralRes = successPluralRes,
                    onBeforeMutation = onBeforeMutation,
                    precondition = precondition,
                    mutation = mutation,
                )
            }
            RecycleBinReviewScreen(
                trashedMessages = trashedMessages,
                nowMillis = clockMillis(),
                isLoading = observedData.isTrashEntitiesLoading,
                onNavigateBack = { onNavigateTo(VaultSettingsDestination.HUB) },
                onRestoreToInbox = { id ->
                    authSessionManager.onVaultUserInteraction()
                    val target = observedData.trashEntities.firstOrNull { it.messageMetaId == id }
                    val isVaultOrigin = target?.originBeforeTrash == MessageStorageState.VAULT_OWNED
                    if (isVaultOrigin && !authSessionManager.isUnlocked.value) {
                        feedback.showAuthFeedback(strings.blockedOffboardingMsg)
                        onLaunchBiometric()
                    } else {
                        launchGuardedVaultMutation(
                            scope = scope,
                            feedback = feedback,
                            errorMessage = strings.restoreFromBinErrorMsg,
                            retryLabel = strings.retryActionLabel,
                            precondition = { !isVaultOrigin || authSessionManager.isUnlocked.value },
                            mutation = {
                                stateMachine.restoreFromTrash(
                                    messageMetaIds = listOf(id),
                                    destinationOverride = MessageStorageState.PROVIDER_BACKED,
                                    allowVaultToCleartext = isVaultOrigin && authSessionManager.isUnlocked.value,
                                )
                            },
                            onSuccess = {
                                feedback.showTransientFeedback(strings.restoredToSmsMsg)
                            },
                        )
                    }
                },
                onRestoreToVault = { id ->
                    authSessionManager.onVaultUserInteraction()
                    launchGuardedVaultMutation(
                        scope = scope,
                        feedback = feedback,
                        errorMessage = strings.restoreFromBinErrorMsg,
                        retryLabel = strings.retryActionLabel,
                        mutation = {
                            stateMachine.restoreFromTrash(listOf(id), MessageStorageState.VAULT_OWNED)
                        },
                        onSuccess = {
                            feedback.showTransientFeedback(strings.restoredToVaultMsg)
                        },
                    )
                },
                onRestoreMessagesToInbox = { ids, allowVaultToCleartext ->
                    runRecycleBinBatch(
                        ids = ids,
                        errorMessage = strings.restoreFromBinErrorMsg,
                        successPluralRes = R.plurals.recycle_bin_restored_inbox_batch_status,
                        onBeforeMutation = { selection, unlocked ->
                            when {
                                selection.safeIds.isEmpty() -> {
                                    feedback.showAuthFeedback(strings.blockedOffboardingMsg)
                                    onLaunchBiometric()
                                    false
                                }

                                selection.hasVaultOrigin && (!unlocked || !allowVaultToCleartext) -> {
                                    feedback.showAuthFeedback(strings.blockedOffboardingMsg)
                                    if (!unlocked) onLaunchBiometric()
                                    false
                                }

                                else -> true
                            }
                        },
                        precondition = { selection -> !selection.hasVaultOrigin || authSessionManager.isUnlocked.value },
                    ) { selection ->
                        stateMachine
                            .restoreFromTrash(
                                messageMetaIds = selection.safeIds,
                                destinationOverride = MessageStorageState.PROVIDER_BACKED,
                                allowVaultToCleartext =
                                    selection.hasVaultOrigin &&
                                        authSessionManager.isUnlocked.value &&
                                        allowVaultToCleartext,
                            ).size
                    }
                },
                onRestoreMessagesToVault = { ids ->
                    runRecycleBinBatch(
                        ids = ids,
                        errorMessage = strings.restoreFromBinErrorMsg,
                        successPluralRes = R.plurals.recycle_bin_restored_vault_batch_status,
                    ) { selection ->
                        stateMachine.restoreFromTrash(selection.safeIds, MessageStorageState.VAULT_OWNED).size
                    }
                },
                onRestoreAllVisible = { ids ->
                    runRecycleBinBatch(
                        ids = ids,
                        errorMessage = strings.restoreFromBinErrorMsg,
                        successPluralRes = R.plurals.recycle_bin_restored_all_batch_status,
                    ) { selection ->
                        stateMachine.restoreFromTrash(messageMetaIds = selection.safeIds).size
                    }
                },
                onDeleteMessagesForever = { ids ->
                    runRecycleBinBatch(
                        ids = ids,
                        errorMessage = strings.emptyBinErrorMsg,
                        successPluralRes = R.plurals.bin_status_purged_items,
                    ) { selection ->
                        stateMachine.emptyRecycleBin(specificMessageIds = selection.safeIds)
                    }
                },
                onUserInteraction = { authSessionManager.onVaultUserInteraction() },
                onEmptyBinClick = { onEmptyRecycleBinRequest(VaultSettingsDestination.RECYCLE_BIN) },
                isVaultUnlocked = authUi.isVaultUnlocked,
                isPinConfigured = authUi.isPinConfigured,
                isBiometricAvailable = authUi.isBiometricAvailable,
                showPinSheet = authUi.showPinSheet,
                remainingThrottleSeconds = authUi.remainingThrottleSeconds,
                authFeedbackMessage = feedback.authFeedbackMessage,
                isVerifyingPin = authUi.isVerifyingPin,
                onRequestBiometricUnlock = onLaunchBiometric,
                onRequestDeviceLockRecovery = onLaunchBiometric,
                onClosePinSheet = onClosePinSheet,
                onSubmitPinForUnlock = onSubmitPinForUnlock,
                onConfigureNewPin = onConfigureNewPin,
                snackbarHostState = feedback.snackbarHostState,
                recycleBinRetentionWindow = recycleBinRetentionWindow,
                modifier = modifier,
            )
        }

        VaultSettingsDestination.DEFAULT_SMS_OFFBOARDING -> {
            val activeBanner = feedback.statusBanner
            DefaultSmsOffboardingScreen(
                inventory = observedData.offboardingInventory,
                isLoading = observedData.isOffboardingLoading,
                statusMessage = activeBanner?.message,
                statusSeverity = activeBanner?.severity ?: AccessibleStatusBannerSeverity.Info,
                onDismissStatusMessage = feedback::dismissStatusBanner,
                onNavigateBack = { onNavigateTo(VaultSettingsDestination.HUB) },
                onSaveEncryptedBackupClick = {
                    authSessionManager.onVaultUserInteraction()
                    onRequestEncryptedSafBackup()
                },
                onRestoreSelectedAndLaunchSystemPicker = { selectedKeys ->
                    handleOffboardingRestoreAndSwitch(
                        selectedKeys = selectedKeys,
                        inventory = observedData.offboardingInventory,
                        authSessionManager = authSessionManager,
                        stateMachine = stateMachine,
                        feedback = feedback,
                        strings = strings,
                        scope = scope,
                        context = context,
                        onLaunchBiometric = onLaunchBiometric,
                        onNavigateToHub = { onNavigateTo(VaultSettingsDestination.HUB) },
                        onLaunchSystemDefaultSmsPicker = onLaunchSystemDefaultSmsPicker,
                    )
                },
                isVaultUnlocked = authUi.isVaultUnlocked,
                vaultSessionMode = authUi.vaultSessionMode,
                isPinConfigured = authUi.isPinConfigured,
                hasPinStorageReadError = authUi.hasPinStorageReadError,
                isBiometricAvailable = authUi.isBiometricAvailable,
                showPinSheet = authUi.showPinSheet,
                remainingThrottleSeconds = authUi.remainingThrottleSeconds,
                authFeedbackMessage = feedback.authFeedbackMessage,
                isVerifyingPin = authUi.isVerifyingPin,
                onRequestBiometricUnlock = onLaunchBiometric,
                onRequestDeviceLockRecovery = onLaunchBiometric,
                onOpenPinSheet = onOpenPinSheet,
                onClosePinSheet = onClosePinSheet,
                onSubmitPinForUnlock = onSubmitPinForUnlock,
                onConfigureNewPin = onConfigureNewPin,
                snackbarHostState = feedback.snackbarHostState,
                modifier = modifier,
            )
        }
    }
}

internal data class RecycleBinBatchSelection(
    val safeIds: List<Long>,
    val hasVaultOrigin: Boolean,
)

internal fun resolveRecycleBinBatchSelection(
    ids: List<Long>,
    trashEntities: List<MessageMetaEntity>,
    isVaultUnlocked: Boolean,
): RecycleBinBatchSelection {
    val targetsById = trashEntities.associateBy { it.messageMetaId }
    val safeIds =
        if (isVaultUnlocked) ids else ids.filter { targetsById[it]?.originBeforeTrash != MessageStorageState.VAULT_OWNED }
    val hasVaultOrigin = safeIds.any { targetsById[it]?.originBeforeTrash == MessageStorageState.VAULT_OWNED }
    return RecycleBinBatchSelection(safeIds = safeIds, hasVaultOrigin = hasVaultOrigin)
}

@Suppress("LongParameterList")
internal fun launchRecycleBinBatchMutation(
    ids: List<Long>,
    trashEntities: List<MessageMetaEntity>,
    authSessionManager: VaultAuthSessionManager,
    scope: CoroutineScope,
    feedback: VaultRouteFeedbackCoordinator,
    context: Context,
    errorMessage: String,
    retryLabel: String,
    @PluralsRes successPluralRes: Int,
    onBeforeMutation: ((selection: RecycleBinBatchSelection, isUnlocked: Boolean) -> Boolean)? = null,
    precondition: (RecycleBinBatchSelection) -> Boolean = { true },
    mutation: suspend (RecycleBinBatchSelection) -> Int,
): Job? {
    authSessionManager.onVaultUserInteraction()
    if (ids.isEmpty()) return null
    val isUnlocked = authSessionManager.isUnlocked.value
    val selection = resolveRecycleBinBatchSelection(ids, trashEntities, isUnlocked)
    if (onBeforeMutation != null && !onBeforeMutation(selection, isUnlocked)) return null
    if (selection.safeIds.isEmpty()) return null
    return launchGuardedVaultMutation(
        scope = scope,
        feedback = feedback,
        errorMessage = errorMessage,
        retryLabel = retryLabel,
        precondition = { precondition(selection) },
        mutation = { mutation(selection) },
        onSuccess = { count ->
            val message = context.resources.getQuantityString(successPluralRes, count, count)
            feedback.showTransientFeedback(message)
        },
    )
}

@Suppress("LongParameterList")
private fun handleOffboardingRestoreAndSwitch(
    selectedKeys: Set<HiddenThreadSelectionKey>,
    inventory: VaultTrashInventory?,
    authSessionManager: VaultAuthSessionManager,
    stateMachine: VaultTrashStateMachine,
    feedback: VaultRouteFeedbackCoordinator,
    strings: VaultRouteStrings,
    scope: CoroutineScope,
    context: Context,
    onLaunchBiometric: () -> Unit,
    onNavigateToHub: () -> Unit,
    onLaunchSystemDefaultSmsPicker: () -> Boolean,
) {
    authSessionManager.onVaultUserInteraction()
    val currentHiddenThreads = inventory?.hiddenThreads.orEmpty()
    val selectedSummaries =
        currentHiddenThreads.filter { summary ->
            HiddenThreadSelectionKey(summary.threadId, summary.storageState) in selectedKeys
        }
    val includesVaultKeys =
        selectedKeys.any { it.storageState == MessageStorageState.VAULT_OWNED } ||
            selectedSummaries.any { it.hasVaultOrigin }
    if (includesVaultKeys && !authSessionManager.isUnlocked.value) {
        feedback.showAuthFeedback(strings.blockedOffboardingMsg)
        onLaunchBiometric()
        return
    }
    launchGuardedVaultMutation(
        scope = scope,
        feedback = feedback,
        errorMessage = strings.offboardingRestoreErrorMsg,
        retryLabel = strings.retryActionLabel,
        showErrorAsBanner = true,
        precondition = { !includesVaultKeys || authSessionManager.isUnlocked.value },
        onAttemptStart = feedback::dismissStatusBanner,
        mutation = { stateMachine.restoreHiddenThreadsForOffboarding(selectedKeys) },
        onSuccess = { outcome ->
            onNavigateToHub()
            val launched = onLaunchSystemDefaultSmsPicker()
            if (!launched) {
                feedback.showStatusBanner(
                    message = strings.defaultSmsPickerUnavailableMsg,
                    severity = AccessibleStatusBannerSeverity.Error,
                )
            } else {
                val restoredMessagesLabel =
                    context.resources.getQuantityString(
                        R.plurals.offboarding_restored_hidden_messages_count,
                        outcome.restoredMessageCount,
                        outcome.restoredMessageCount,
                    )
                val restoredAttachmentsLabel =
                    context.resources.getQuantityString(
                        R.plurals.offboarding_thread_attachments_count,
                        outcome.restoredMmsAttachmentCount,
                        outcome.restoredMmsAttachmentCount,
                    )
                feedback.showStatusBanner(
                    message =
                        context.resources.getString(
                            R.string.offboarding_status_restored_format,
                            restoredMessagesLabel,
                            restoredAttachmentsLabel,
                        ),
                    severity = AccessibleStatusBannerSeverity.Info,
                )
            }
        },
    )
}

@Composable
internal fun HubVaultPinDialog(
    authUi: VaultAuthUiSnapshot,
    authFeedbackMessage: String?,
    onClose: () -> Unit,
    onRequestBiometricUnlock: () -> Unit,
    onSubmitPinForUnlock: (CharArray) -> Unit,
    onConfigureNewPin: (CharArray) -> Unit,
) {
    MySmsModalDialog(
        onDismissRequest = onClose,
        usePlatformDefaultWidth = false,
        testTag = "hub_vault_pin_dialog",
        shape = RectangleShape,
        containerColor = Color.Transparent,
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
        ) {
            VaultPinSheet(
                isPinConfigured = true,
                remainingThrottleSeconds = authUi.remainingThrottleSeconds,
                errorMessage = authFeedbackMessage,
                isBusy = authUi.isVerifyingPin,
                isBiometricAvailable = authUi.isBiometricAvailable,
                onClose = onClose,
                onRequestBiometricUnlock = onRequestBiometricUnlock,
                onRequestDeviceLockRecovery = onRequestBiometricUnlock,
                onSubmitPinForUnlock = onSubmitPinForUnlock,
                onConfigureNewPin = onConfigureNewPin,
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun EmptyRecycleBinConfirmDialogHost(
    confirmSource: VaultSettingsDestination?,
    isVaultUnlocked: Boolean,
    totalTrashCount: Int,
    nonVaultTrashCount: Int,
    dao: VaultTrashDao,
    stateMachine: VaultTrashStateMachine,
    authSessionManager: VaultAuthSessionManager,
    feedback: VaultRouteFeedbackCoordinator,
    lockedPurgeRequiresUnlockMsg: String,
    emptyBinErrorMsg: String,
    retryActionLabel: String,
    scope: CoroutineScope,
    context: Context,
    onClearConfirmSource: () -> Unit,
    onNavigateToHub: () -> Unit,
    onPromptUnlockForLockedOnlyTrash: (VaultSettingsDestination) -> Unit,
) {
    if (confirmSource == null) return
    val eligibleDeleteCount = if (isVaultUnlocked) totalTrashCount else nonVaultTrashCount
    if (eligibleDeleteCount <= 0) {
        LaunchedEffect(confirmSource, eligibleDeleteCount) {
            onClearConfirmSource()
        }
        return
    }
    val impactSummary =
        pluralStringResource(
            R.plurals.recycle_bin_empty_confirm_body,
            eligibleDeleteCount,
            eligibleDeleteCount,
        )
    DestructiveActionConfirmDialog(
        title = stringResource(R.string.recycle_bin_empty_confirm_title),
        impactSummary = impactSummary,
        confirmLabel = stringResource(R.string.recycle_bin_empty_confirm_cta),
        cancelLabel = stringResource(R.string.recycle_bin_empty_cancel_cta),
        onDismiss = onClearConfirmSource,
        onConfirm = {
            onClearConfirmSource()
            authSessionManager.onVaultUserInteraction()
            scope.launch {
                executeEmptyRecycleBinConfirm(
                    confirmSource = confirmSource,
                    dao = dao,
                    stateMachine = stateMachine,
                    authSessionManager = authSessionManager,
                    feedback = feedback,
                    lockedPurgeRequiresUnlockMsg = lockedPurgeRequiresUnlockMsg,
                    context = context,
                    onNavigateToHub = onNavigateToHub,
                    onPromptUnlockForLockedOnlyTrash = onPromptUnlockForLockedOnlyTrash,
                    emptyBinErrorMsg = emptyBinErrorMsg,
                    retryLabel = retryActionLabel,
                )
            }
        },
    )
}

private fun vaultRouteGuardFailure(
    reason: String,
    @StringRes messageResId: Int,
): OutboundSmsResult.Failed =
    OutboundSmsResult.Failed(
        failedUris = emptyList(),
        reason = reason,
        failureDetails =
            SmsSendFailureDetails(
                reason = SmsSendFailureReason.GENERIC_FAILURE,
                resultCode = SmsManager.RESULT_ERROR_GENERIC_FAILURE,
                suggestsAlternateSim = false,
                messageResId = messageResId,
            ),
    )
