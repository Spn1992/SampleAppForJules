package com.mysmsapp.privatesms.feature.applock

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.OfflinePrivateBadge
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPrimaryButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSwitch
import com.mysmsapp.privatesms.core.designsystem.component.SharedVaultPinSheet
import com.mysmsapp.privatesms.core.security.AndroidXVaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricAvailability
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.ceil

object AppLockTestTags {
    const val SWITCH = "app_lock_switch"
    const val STATUS_TEXT = "app_lock_status_text"
    const val TIMEOUT_CARD = "app_lock_timeout_card"
    const val SETUP_PIN_BUTTON = "app_lock_setup_pin_button"
    const val FEEDBACK_BANNER = "app_lock_feedback_banner"
    const val GATE_OVERLAY = "app_lock_gate_overlay"
    const val GATE_BIOMETRIC_BTN = "app_lock_gate_biometric_btn"
    const val GATE_PIN_BTN = "app_lock_gate_pin_btn"
    const val GATE_FEEDBACK = "app_lock_gate_feedback"

    fun timeoutOption(timeoutMillis: Long): String = "app_lock_timeout_${timeoutMillis / 60_000L}m"
}

private fun formatInactivityTimeoutLabel(timeoutMillis: Long): String {
    val minutes = (timeoutMillis / 60_000L).coerceAtLeast(1L)
    return "$minutes min"
}

private enum class AppLockPinSheetPurpose {
    DISABLE_APP_LOCK,
    CONFIGURE_PIN,
}

private class AppLockRouteController(
    private val context: Context,
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val authSessionManager: VaultAuthSessionManager,
    private val biometricAuthenticator: VaultBiometricAuthenticator,
    private val hasExistingProtectedVaultItemsProvider: () -> Boolean,
) {
    var activePinPurpose by mutableStateOf<AppLockPinSheetPurpose?>(null)
    var feedbackMessage by mutableStateOf<String?>(null)
    var pinError by mutableStateOf<String?>(null)
    var isBusy by mutableStateOf(false)
    var remainingThrottleSeconds by mutableLongStateOf(0L)

    val isBiometricAvailable: Boolean
        get() =
            biometricAuthenticator.checkAvailability(
                context = context,
                allowDeviceCredentialFallback = true,
            ) == VaultBiometricAvailability.AVAILABLE

    fun refreshThrottleSeconds(): Long {
        val remainingMs = authSessionManager.remainingThrottleMillis()
        remainingThrottleSeconds = if (remainingMs > 0L) ceil(remainingMs / 1000.0).toLong() else 0L
        return remainingMs
    }

    fun onToggleAppLock(
        enable: Boolean,
        isPinConfigured: Boolean,
    ) {
        if (!enable) {
            authenticateToDisableAppLock(isPinConfigured)
            return
        }
        val hasBiometricOrDeviceCredential = isBiometricAvailable
        if (!isPinConfigured && !hasBiometricOrDeviceCredential) {
            feedbackMessage =
                "Set up a Vault PIN or enable a device screen lock/biometrics before turning on App Lock."
        } else {
            authSessionManager.setAppLockEnabled(true)
            feedbackMessage = "Whole-app lock enabled. Leaving the app will lock immediately."
        }
    }

    fun onSetupPinClick(isVaultUnlocked: Boolean) {
        pinError = null
        val hasExistingProtectedVaultItems = hasExistingProtectedVaultItemsProvider()
        val canBootstrap = authSessionManager.canBootstrapInitialPin(hasExistingProtectedVaultItems)
        when {
            isVaultUnlocked -> {
                activePinPurpose = AppLockPinSheetPurpose.CONFIGURE_PIN
            }

            !isBiometricAvailable && canBootstrap -> {
                feedbackMessage = null
                activePinPurpose = AppLockPinSheetPurpose.CONFIGURE_PIN
            }

            !isBiometricAvailable -> {
                feedbackMessage =
                    describeInitialBootstrapBlockedReason(authSessionManager, hasExistingProtectedVaultItems)
            }

            else -> {
                authenticateToConfigurePin()
            }
        }
    }

    fun authenticateToDisableAppLock(isPinConfigured: Boolean) {
        val activity = context.findHostActivity()
        if (activity == null) {
            applyDisableFallback(
                isPinConfigured = isPinConfigured,
                pinPrompt = "Biometrics unavailable. Enter your Vault PIN to disable App Lock.",
                fallbackFeedback = "Biometric or device credential verification is required to disable App Lock.",
            )
            return
        }
        biometricAuthenticator.authenticate(
            activity = activity,
            request =
                VaultBiometricPromptRequest(
                    title = "Disable App Lock",
                    subtitle = "Verify your identity to turn off whole-app lock",
                    negativeButtonText = "Use Vault PIN",
                    allowDeviceCredentialFallback = true,
                ),
            onResult = { result -> handleDisableResult(result, isPinConfigured) },
        )
    }

    fun authenticateToConfigurePin() {
        val activity = context.findHostActivity()
        if (activity == null) {
            val hasExistingProtectedVaultItems = hasExistingProtectedVaultItemsProvider()
            if (authSessionManager.canBootstrapInitialPin(hasExistingProtectedVaultItems)) {
                pinError = null
                feedbackMessage = null
                activePinPurpose = AppLockPinSheetPurpose.CONFIGURE_PIN
            } else {
                feedbackMessage =
                    describeInitialBootstrapBlockedReason(authSessionManager, hasExistingProtectedVaultItems)
            }
            return
        }
        biometricAuthenticator.authenticate(
            activity = activity,
            request =
                VaultBiometricPromptRequest(
                    title = "Set up Vault PIN",
                    subtitle = "Verify your identity before setting a shared Vault PIN",
                    negativeButtonText = "Cancel",
                    allowDeviceCredentialFallback = true,
                ),
            onResult = ::handleConfigurePinResult,
        )
    }

    fun submitPinForUnlock(pin: CharArray) {
        if (isBusy) {
            SecretMemory.zeroize(pin)
            return
        }
        isBusy = true
        scope.launch {
            try {
                val matched =
                    withContext(Dispatchers.Default) {
                        authSessionManager.verifyPinForAction(pin)
                    }
                if (matched) {
                    authSessionManager.setAppLockEnabled(false)
                    activePinPurpose = null
                    pinError = null
                    feedbackMessage = "Whole-app lock disabled."
                } else {
                    refreshThrottleSeconds()
                    pinError = "Incorrect Vault PIN. Try again."
                }
            } finally {
                SecretMemory.zeroize(pin)
                isBusy = false
            }
        }
    }

    fun configureNewPin(pin: CharArray) {
        if (isBusy) {
            SecretMemory.zeroize(pin)
            return
        }
        val hasExistingProtectedVaultItems = hasExistingProtectedVaultItemsProvider()
        isBusy = true
        scope.launch {
            try {
                val configured =
                    withContext(Dispatchers.Default) {
                        runCatching {
                            authSessionManager.configureVaultPin(
                                pin = pin,
                                hasExistingProtectedVaultItems = hasExistingProtectedVaultItems,
                            )
                        }
                    }
                if (configured.isSuccess) {
                    authSessionManager.lockVaultSession()
                    activePinPurpose = null
                    pinError = null
                    feedbackMessage = "Vault PIN saved for App Lock and Private Vault."
                } else {
                    pinError =
                        describeInitialBootstrapBlockedReason(authSessionManager, hasExistingProtectedVaultItems)
                }
            } finally {
                SecretMemory.zeroize(pin)
                isBusy = false
            }
        }
    }

    private fun applyDisableFallback(
        isPinConfigured: Boolean,
        pinPrompt: String,
        fallbackFeedback: String,
    ) {
        if (isPinConfigured) {
            pinError = pinPrompt
            activePinPurpose = AppLockPinSheetPurpose.DISABLE_APP_LOCK
        } else {
            feedbackMessage = fallbackFeedback
        }
    }

    private fun handleDisableResult(
        result: VaultBiometricAuthResult,
        isPinConfigured: Boolean,
    ) {
        when (result) {
            VaultBiometricAuthResult.Succeeded -> {
                authSessionManager.recordBiometricVerificationForAction()
                authSessionManager.setAppLockEnabled(false)
                activePinPurpose = null
                pinError = null
                feedbackMessage = "Whole-app lock disabled."
            }

            VaultBiometricAuthResult.Unavailable ->
                applyDisableFallback(
                    isPinConfigured = isPinConfigured,
                    pinPrompt = "Biometrics unavailable. Enter your Vault PIN to disable App Lock.",
                    fallbackFeedback = "Biometrics unavailable on this device.",
                )

            VaultBiometricAuthResult.Cancelled ->
                applyDisableFallback(
                    isPinConfigured = isPinConfigured,
                    pinPrompt = "Biometric verification cancelled. Enter your Vault PIN to disable App Lock.",
                    fallbackFeedback = "Verification cancelled. App Lock remains enabled.",
                )

            is VaultBiometricAuthResult.Failed ->
                applyDisableFallback(
                    isPinConfigured = isPinConfigured,
                    pinPrompt = "Biometric verification failed. Enter your Vault PIN to disable App Lock.",
                    fallbackFeedback = "Verification failed. App Lock remains enabled.",
                )
        }
    }

    private fun handleConfigurePinResult(result: VaultBiometricAuthResult) {
        val hasExistingProtectedVaultItems = hasExistingProtectedVaultItemsProvider()
        val rejectionMessage =
            when (result) {
                VaultBiometricAuthResult.Succeeded -> {
                    authSessionManager.recordBiometricVerificationForAction(allowPinConfiguration = true)
                    pinError = null
                    feedbackMessage = null
                    activePinPurpose = AppLockPinSheetPurpose.CONFIGURE_PIN
                    return
                }

                VaultBiometricAuthResult.Unavailable -> {
                    if (authSessionManager.canBootstrapInitialPin(hasExistingProtectedVaultItems)) {
                        pinError = null
                        feedbackMessage = null
                        activePinPurpose = AppLockPinSheetPurpose.CONFIGURE_PIN
                        return
                    }
                    describeInitialBootstrapBlockedReason(authSessionManager, hasExistingProtectedVaultItems)
                }

                VaultBiometricAuthResult.Cancelled ->
                    "Verification cancelled. Verify your identity before setting a Vault PIN."

                is VaultBiometricAuthResult.Failed ->
                    "Verification failed. Verify your identity before setting a Vault PIN."
            }
        feedbackMessage = rejectionMessage
        if (activePinPurpose == AppLockPinSheetPurpose.CONFIGURE_PIN) {
            pinError = rejectionMessage
        }
    }
}

private fun describeInitialBootstrapBlockedReason(
    authSessionManager: VaultAuthSessionManager,
    hasExistingProtectedVaultItems: Boolean,
): String =
    when {
        authSessionManager.hasPinStorageReadError.value ->
            "Vault PIN storage could not be read. Enable a device screen lock or biometrics to recover access."

        authSessionManager.isPinConfigured.value ->
            "A Vault PIN is already configured. Verify with biometrics or device lock before changing it."

        authSessionManager.isAppLockEnabled.value ->
            "App Lock is currently enabled. Disable App Lock or verify with device lock before setting a Vault PIN."

        hasExistingProtectedVaultItems ->
            "Private Vault already contains protected messages. Verify with biometrics or device lock before setting a Vault PIN."

        else ->
            "Biometric or device credential verification is required before setting a Vault PIN."
    }

@Composable
fun AppLockRoute(
    authSessionManager: VaultAuthSessionManager,
    biometricAuthenticator: VaultBiometricAuthenticator = remember { AndroidXVaultBiometricAuthenticator() },
    hasExistingProtectedVaultItems: Boolean = false,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val latestHasProtectedItems = androidx.compose.runtime.rememberUpdatedState(hasExistingProtectedVaultItems)
    val controller =
        remember(context, scope, authSessionManager, biometricAuthenticator) {
            AppLockRouteController(
                context = context,
                scope = scope,
                authSessionManager = authSessionManager,
                biometricAuthenticator = biometricAuthenticator,
                hasExistingProtectedVaultItemsProvider = { latestHasProtectedItems.value },
            )
        }

    val isAppLockEnabled by authSessionManager.isAppLockEnabled.collectAsState()
    val isVaultUnlocked by authSessionManager.isUnlocked.collectAsState()
    val isPinConfigured by authSessionManager.isPinConfigured.collectAsState()
    val inactivityTimeoutMillis by authSessionManager.inactivityTimeoutMillis.collectAsState()
    val throttledUntilMillis by authSessionManager.throttledUntilMillis.collectAsState()

    LaunchedEffect(throttledUntilMillis, authSessionManager) {
        while (controller.refreshThrottleSeconds() > 0L) {
            delay(250L)
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        AppLockScreen(
            isAppLockEnabled = isAppLockEnabled,
            isPinConfigured = isPinConfigured,
            inactivityTimeoutMillis = inactivityTimeoutMillis,
            feedbackMessage = controller.feedbackMessage,
            onBackClick = onBackClick,
            onToggleAppLock = { enable -> controller.onToggleAppLock(enable, isPinConfigured) },
            onSelectInactivityTimeout = { timeoutMillis ->
                authSessionManager.setInactivityTimeoutMillis(timeoutMillis)
                controller.feedbackMessage =
                    "Auto-lock after inactivity set to ${formatInactivityTimeoutLabel(timeoutMillis)}."
            },
            onSetupPinClick = { controller.onSetupPinClick(isVaultUnlocked) },
        )

        val purpose = controller.activePinPurpose
        if (purpose != null) {
            AppLockPinSheetOverlay(
                purpose = purpose,
                remainingThrottleSeconds = controller.remainingThrottleSeconds,
                pinError = controller.pinError,
                isBusy = controller.isBusy,
                isBiometricAvailable = controller.isBiometricAvailable,
                onClose = {
                    authSessionManager.revokePinConfigurationAuthorization()
                    controller.activePinPurpose = null
                    controller.pinError = null
                },
                onRequestBiometricAuth = {
                    when (purpose) {
                        AppLockPinSheetPurpose.DISABLE_APP_LOCK -> controller.authenticateToDisableAppLock(isPinConfigured)
                        AppLockPinSheetPurpose.CONFIGURE_PIN -> controller.authenticateToConfigurePin()
                    }
                },
                onSubmitPinForUnlock = controller::submitPinForUnlock,
                onConfigureNewPin = controller::configureNewPin,
            )
        }
    }
}

@Composable
private fun AppLockPinSheetOverlay(
    purpose: AppLockPinSheetPurpose,
    remainingThrottleSeconds: Long,
    pinError: String?,
    isBusy: Boolean,
    isBiometricAvailable: Boolean,
    onClose: () -> Unit,
    onRequestBiometricAuth: () -> Unit,
    onSubmitPinForUnlock: (CharArray) -> Unit,
    onConfigureNewPin: (CharArray) -> Unit,
) {
    FlagSecureScreenEffect(enabled = true)
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.45f))
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            event.changes.forEach { it.consume() }
                        }
                    }
                }.testTag("app_lock_pin_sheet_overlay"),
        contentAlignment = Alignment.BottomCenter,
    ) {
        SharedVaultPinSheet(
            isPinConfigured = purpose == AppLockPinSheetPurpose.DISABLE_APP_LOCK,
            remainingThrottleSeconds = remainingThrottleSeconds,
            errorMessage = pinError,
            isBusy = isBusy,
            isBiometricAvailable = isBiometricAvailable,
            onClose = onClose,
            onRequestBiometricUnlock = onRequestBiometricAuth,
            onRequestDeviceLockRecovery = onRequestBiometricAuth,
            onSubmitPinForUnlock = onSubmitPinForUnlock,
            onConfigureNewPin = onConfigureNewPin,
            modifier = Modifier.verticalScroll(rememberScrollState()),
        )
    }
}

@Composable
fun AppLockScreen(
    isAppLockEnabled: Boolean,
    isPinConfigured: Boolean,
    feedbackMessage: String?,
    onBackClick: () -> Unit,
    onToggleAppLock: (Boolean) -> Unit,
    onSetupPinClick: () -> Unit,
    inactivityTimeoutMillis: Long = VaultAuthSessionManager.DEFAULT_INACTIVITY_TIMEOUT_MILLIS,
    onSelectInactivityTimeout: (Long) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onBackClick,
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Go back",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = "App Lock",
                        modifier = Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                OfflinePrivateBadge()
            }
        },
    ) { innerPadding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Require unlock to open app",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text =
                                    if (isAppLockEnabled) {
                                        "Active · Locks after ${formatInactivityTimeoutLabel(
                                            inactivityTimeoutMillis,
                                        )} idle or on background"
                                    } else {
                                        "Off · Anyone with your phone can open messages"
                                    },
                                style = MaterialTheme.typography.bodySmall,
                                color =
                                    if (isAppLockEnabled) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                modifier = Modifier.testTag(AppLockTestTags.STATUS_TEXT),
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        PrivateSmsSwitch(
                            checked = isAppLockEnabled,
                            onCheckedChange = onToggleAppLock,
                            modifier = Modifier.testTag(AppLockTestTags.SWITCH),
                        )
                    }

                    Text(
                        text =
                            "Uses your device biometrics or shared Vault PIN with progressive lockout throttling. " +
                                "Screen previews are hidden in Android Recents with FLAG_SECURE.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (!feedbackMessage.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag(AppLockTestTags.FEEDBACK_BANNER),
                ) {
                    Text(
                        text = feedbackMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                }
            }

            InactivityTimeoutSelectorCard(
                selectedTimeoutMillis = inactivityTimeoutMillis,
                onSelectTimeout = onSelectInactivityTimeout,
            )

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Shield,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp),
                        )
                        Text(
                            text = "Shared Vault PIN Fallback",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    Text(
                        text =
                            if (isPinConfigured) {
                                "Vault PIN is configured and stored as a salted PBKDF2-HMAC-SHA256 hash " +
                                    "(600,000 iterations) in Keystore-wrapped storage."
                            } else {
                                "Set up a 4 to 8 digit Vault PIN so you can unlock App Lock " +
                                    "and Private Vault when biometrics are unavailable."
                            },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (!isPinConfigured) {
                        OutlinedButton(
                            onClick = onSetupPinClick,
                            shape = CircleShape,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            colors =
                                ButtonDefaults.outlinedButtonColors(
                                    contentColor = MaterialTheme.colorScheme.primary,
                                ),
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag(AppLockTestTags.SETUP_PIN_BUTTON),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Lock,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Set up Vault PIN",
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InactivityTimeoutSelectorCard(
    selectedTimeoutMillis: Long,
    onSelectTimeout: (Long) -> Unit,
) {
    Surface(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(AppLockTestTags.TIMEOUT_CARD),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Schedule,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = "Auto-lock after inactivity",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
            }
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                VaultAuthSessionManager.SUPPORTED_INACTIVITY_TIMEOUTS_MILLIS.forEach { presetMillis ->
                    val isSelected = selectedTimeoutMillis == presetMillis
                    val label = formatInactivityTimeoutLabel(presetMillis)
                    Surface(
                        shape = CircleShape,
                        color =
                            if (isSelected) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainer
                            },
                        modifier =
                            Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .clip(CircleShape)
                                .selectable(
                                    selected = isSelected,
                                    role = Role.RadioButton,
                                    onClick = { onSelectTimeout(presetMillis) },
                                ).semantics {
                                    contentDescription =
                                        if (isSelected) {
                                            "$label inactivity timeout selected"
                                        } else {
                                            "Set inactivity timeout to $label"
                                        }
                                }.testTag(AppLockTestTags.timeoutOption(presetMillis)),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                        ) {
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Filled.Check,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelLarge,
                                color =
                                    if (isSelected) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
            Text(
                text = "Applies to whole-app lock and Private Vault while the app stays open.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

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
) {
    FlagSecureScreenEffect(enabled = true)

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isPinConfigured by authSessionManager.isPinConfigured.collectAsState()
    val throttledUntilMillis by authSessionManager.throttledUntilMillis.collectAsState()

    var showPinSheet by remember { mutableStateOf(false) }
    var feedbackMessage by remember { mutableStateOf<String?>(null) }
    var isVerifyingPin by remember { mutableStateOf(false) }
    var remainingThrottleSeconds by remember { mutableLongStateOf(0L) }

    BackHandler(enabled = true) {
        if (showPinSheet) {
            showPinSheet = false
        }
    }

    LaunchedEffect(throttledUntilMillis, authSessionManager) {
        while (true) {
            val remainingMs = authSessionManager.remainingThrottleMillis()
            remainingThrottleSeconds =
                if (remainingMs > 0L) {
                    ceil(remainingMs / 1000.0).toLong()
                } else {
                    0L
                }
            if (remainingMs <= 0L) break
            delay(250L)
        }
    }

    fun launchBiometricPrompt() {
        val activity = context.findHostActivity()
        if (activity == null) {
            if (isPinConfigured) {
                feedbackMessage = "Biometrics unavailable on this device. Use your Vault PIN."
                showPinSheet = true
            } else {
                feedbackMessage = "Biometrics unavailable on this device."
            }
            return
        }
        biometricAuthenticator.authenticate(
            activity = activity,
            request =
                VaultBiometricPromptRequest(
                    title = "Unlock $appName",
                    subtitle = "Verify your identity to access your messages",
                    negativeButtonText = "Use Vault PIN",
                    allowDeviceCredentialFallback = true,
                ),
            onResult = { result ->
                when (result) {
                    VaultBiometricAuthResult.Succeeded -> {
                        feedbackMessage = null
                        showPinSheet = false
                        authSessionManager.unlockAppWithBiometricSuccess()
                    }

                    VaultBiometricAuthResult.Cancelled -> {
                        feedbackMessage = "Biometric verification cancelled. Try again or use your Vault PIN."
                    }

                    VaultBiometricAuthResult.Unavailable -> {
                        if (isPinConfigured) {
                            feedbackMessage = "Biometrics unavailable. Enter your Vault PIN."
                            showPinSheet = true
                        } else {
                            feedbackMessage = "Biometrics unavailable on this device."
                        }
                    }

                    is VaultBiometricAuthResult.Failed -> {
                        feedbackMessage = "Biometric verification failed. Try again or use your Vault PIN."
                    }
                }
            },
        )
    }

    Box(
        modifier =
            modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surface)
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            event.changes.forEach { it.consume() }
                        }
                    }
                }.testTag(AppLockTestTags.GATE_OVERLAY),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp),
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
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
                    text = "$appName Locked",
                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { heading() },
                )

                Text(
                    text = "Authenticate with biometrics or your Vault PIN to access messages, reminders, and financial records.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )

                if (!feedbackMessage.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .semantics { liveRegion = LiveRegionMode.Polite }
                                .testTag(AppLockTestTags.GATE_FEEDBACK),
                    ) {
                        Text(
                            text = feedbackMessage.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))

                PrivateSmsPrimaryButton(
                    onClick = ::launchBiometricPrompt,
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
                        text = "Unlock with Biometrics",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }

                if (isPinConfigured) {
                    OutlinedButton(
                        onClick = {
                            feedbackMessage = null
                            showPinSheet = true
                        },
                        shape = CircleShape,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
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
                            text = "Use Vault PIN",
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }

                Text(
                    text = "Auto-locks when you leave the app · Screenshots blocked",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                    textAlign = TextAlign.Center,
                )
            }
        }

        if (showPinSheet) {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.45f))
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    event.changes.forEach { it.consume() }
                                }
                            }
                        },
                contentAlignment = Alignment.BottomCenter,
            ) {
                val isBiometricAvailable =
                    biometricAuthenticator.checkAvailability(
                        context = context,
                        allowDeviceCredentialFallback = true,
                    ) == VaultBiometricAvailability.AVAILABLE
                SharedVaultPinSheet(
                    isPinConfigured = true,
                    remainingThrottleSeconds = remainingThrottleSeconds,
                    errorMessage = feedbackMessage,
                    isBusy = isVerifyingPin,
                    isBiometricAvailable = isBiometricAvailable,
                    onClose = { showPinSheet = false },
                    onRequestBiometricUnlock = ::launchBiometricPrompt,
                    onRequestDeviceLockRecovery = ::launchBiometricPrompt,
                    onSubmitPinForUnlock = { pin ->
                        if (isVerifyingPin) {
                            SecretMemory.zeroize(pin)
                        } else {
                            isVerifyingPin = true
                            scope.launch {
                                try {
                                    val matched =
                                        withContext(Dispatchers.Default) {
                                            authSessionManager.unlockAppWithPin(pin)
                                        }
                                    if (matched) {
                                        feedbackMessage = null
                                        showPinSheet = false
                                    } else {
                                        val remMs = authSessionManager.remainingThrottleMillis()
                                        remainingThrottleSeconds =
                                            if (remMs > 0L) {
                                                ceil(remMs / 1000.0).toLong()
                                            } else {
                                                0L
                                            }
                                        feedbackMessage = "Incorrect Vault PIN. Try again."
                                    }
                                } finally {
                                    SecretMemory.zeroize(pin)
                                    isVerifyingPin = false
                                }
                            }
                        }
                    },
                    onConfigureNewPin = { pin -> SecretMemory.zeroize(pin) },
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            }
        }
    }
}

private tailrec fun Context.findHostActivity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findHostActivity()
        else -> null
    }
