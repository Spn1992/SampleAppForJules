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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Lock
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
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.security.AndroidXVaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricAvailability
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
import kotlin.math.ceil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object AppLockTestTags {
    const val SWITCH = "app_lock_switch"
    const val STATUS_TEXT = "app_lock_status_text"
    const val SETUP_PIN_BUTTON = "app_lock_setup_pin_button"
    const val FEEDBACK_BANNER = "app_lock_feedback_banner"
    const val GATE_OVERLAY = "app_lock_gate_overlay"
    const val GATE_BIOMETRIC_BTN = "app_lock_gate_biometric_btn"
    const val GATE_PIN_BTN = "app_lock_gate_pin_btn"
    const val GATE_FEEDBACK = "app_lock_gate_feedback"
}

private enum class AppLockPinSheetPurpose {
    DISABLE_APP_LOCK,
    CONFIGURE_PIN,
}

@Composable
fun AppLockRoute(
    authSessionManager: VaultAuthSessionManager,
    biometricAuthenticator: VaultBiometricAuthenticator = remember { AndroidXVaultBiometricAuthenticator() },
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val isAppLockEnabled by authSessionManager.isAppLockEnabled.collectAsState()
    val isVaultUnlocked by authSessionManager.isUnlocked.collectAsState()
    val isPinConfigured by authSessionManager.isPinConfigured.collectAsState()
    val throttledUntilMillis by authSessionManager.throttledUntilMillis.collectAsState()

    var activePinPurpose by remember { mutableStateOf<AppLockPinSheetPurpose?>(null) }
    var feedbackMessage by remember { mutableStateOf<String?>(null) }
    var pinError by remember { mutableStateOf<String?>(null) }
    var isBusy by remember { mutableStateOf(false) }
    var remainingThrottleSeconds by remember { mutableLongStateOf(0L) }

    LaunchedEffect(throttledUntilMillis, authSessionManager) {
        while (true) {
            val remainingMs = authSessionManager.remainingThrottleMillis()
            remainingThrottleSeconds = if (remainingMs > 0L) {
                ceil(remainingMs / 1000.0).toLong()
            } else {
                0L
            }
            if (remainingMs <= 0L) break
            delay(250L)
        }
    }

    fun authenticateToDisableAppLock() {
        AppLockRouteActions.launchDisableBiometric(
            context = context,
            isPinConfigured = isPinConfigured,
            authSessionManager = authSessionManager,
            biometricAuthenticator = biometricAuthenticator,
        ) { nextPurpose, nextPinError, nextFeedback ->
            activePinPurpose = nextPurpose
            pinError = nextPinError
            if (nextFeedback != null) {
                feedbackMessage = nextFeedback
            }
        }
    }

    fun authenticateToConfigurePin() {
        AppLockRouteActions.launchConfigurePinBiometric(
            context = context,
            currentPurpose = activePinPurpose,
            authSessionManager = authSessionManager,
            biometricAuthenticator = biometricAuthenticator,
        ) { nextPurpose, nextPinError, nextFeedback ->
            activePinPurpose = nextPurpose
            pinError = nextPinError
            feedbackMessage = nextFeedback
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        AppLockScreen(
            isAppLockEnabled = isAppLockEnabled,
            isPinConfigured = isPinConfigured,
            feedbackMessage = feedbackMessage,
            onBackClick = onBackClick,
            onToggleAppLock = { enable ->
                if (enable) {
                    feedbackMessage = AppLockRouteActions.enableIfAvailable(
                        context = context,
                        isPinConfigured = isPinConfigured,
                        authSessionManager = authSessionManager,
                        biometricAuthenticator = biometricAuthenticator,
                    )
                } else {
                    authenticateToDisableAppLock()
                }
            },
            onSetupPinClick = {
                pinError = null
                if (isVaultUnlocked) {
                    activePinPurpose = AppLockPinSheetPurpose.CONFIGURE_PIN
                } else {
                    authenticateToConfigurePin()
                }
            },
        )

        val purpose = activePinPurpose
        if (purpose != null) {
            val requestBiometric = {
                if (purpose == AppLockPinSheetPurpose.DISABLE_APP_LOCK) {
                    authenticateToDisableAppLock()
                } else {
                    authenticateToConfigurePin()
                }
            }
            AppLockPinSheetOverlay(
                purpose = purpose,
                remainingThrottleSeconds = remainingThrottleSeconds,
                pinError = pinError,
                isBusy = isBusy,
                onClose = {
                    activePinPurpose = null
                    pinError = null
                },
                onRequestBiometric = requestBiometric,
                onSubmitPinForUnlock = { pin ->
                    AppLockRouteActions.submitPinToDisable(
                        pin = pin,
                        isBusy = isBusy,
                        scope = scope,
                        authSessionManager = authSessionManager,
                        onBusyChange = { isBusy = it },
                        onThrottleSeconds = { remainingThrottleSeconds = it },
                        onOutcome = { disabled ->
                            if (disabled) {
                                activePinPurpose = null
                                pinError = null
                                feedbackMessage = "Whole-app lock disabled."
                            } else {
                                pinError = "Incorrect Vault PIN. Try again."
                            }
                        },
                    )
                },
                onConfigureNewPin = { pin ->
                    AppLockRouteActions.submitNewPin(
                        pin = pin,
                        isBusy = isBusy,
                        scope = scope,
                        authSessionManager = authSessionManager,
                        onBusyChange = { isBusy = it },
                        onOutcome = { configured ->
                            if (configured) {
                                activePinPurpose = null
                                pinError = null
                                feedbackMessage = "Vault PIN saved for App Lock, Passbook, and Private Vault."
                            } else {
                                pinError = "Authenticate with biometrics before changing the Vault PIN."
                            }
                        },
                    )
                },
            )
        }
    }
}

private object AppLockRouteActions {
    fun launchDisableBiometric(
        context: Context,
        isPinConfigured: Boolean,
        authSessionManager: VaultAuthSessionManager,
        biometricAuthenticator: VaultBiometricAuthenticator,
        onUpdateState: (AppLockPinSheetPurpose?, String?, String?) -> Unit,
    ) {
        val activity = context.findHostActivity()
        if (activity == null) {
            if (isPinConfigured) {
                onUpdateState(
                    AppLockPinSheetPurpose.DISABLE_APP_LOCK,
                    "Biometrics unavailable. Enter your Vault PIN to disable App Lock.",
                    null,
                )
            } else {
                onUpdateState(
                    null,
                    null,
                    "Biometric or device credential verification is required to disable App Lock.",
                )
            }
            return
        }
        biometricAuthenticator.authenticate(
            activity = activity,
            request = VaultBiometricPromptRequest(
                title = "Disable App Lock",
                subtitle = "Verify your identity to turn off whole-app lock",
                negativeButtonText = "Use Vault PIN",
                allowDeviceCredentialFallback = true,
            ),
            onResult = { result ->
                handleDisableBiometricResult(
                    result = result,
                    isPinConfigured = isPinConfigured,
                    authSessionManager = authSessionManager,
                    onUpdateState = onUpdateState,
                )
            },
        )
    }

    fun launchConfigurePinBiometric(
        context: Context,
        currentPurpose: AppLockPinSheetPurpose?,
        authSessionManager: VaultAuthSessionManager,
        biometricAuthenticator: VaultBiometricAuthenticator,
        onUpdateState: (AppLockPinSheetPurpose?, String?, String?) -> Unit,
    ) {
        val activity = context.findHostActivity()
        if (activity == null) {
            onUpdateState(
                currentPurpose,
                null,
                "Biometric or device credential verification is required before setting a Vault PIN.",
            )
            return
        }
        biometricAuthenticator.authenticate(
            activity = activity,
            request = VaultBiometricPromptRequest(
                title = "Set up Vault PIN",
                subtitle = "Verify your identity before setting a shared Vault PIN",
                negativeButtonText = "Cancel",
                allowDeviceCredentialFallback = true,
            ),
            onResult = { result ->
                handleConfigurePinBiometricResult(
                    result = result,
                    currentPurpose = currentPurpose,
                    authSessionManager = authSessionManager,
                    onUpdateState = onUpdateState,
                )
            },
        )
    }

    fun enableIfAvailable(
        context: Context,
        isPinConfigured: Boolean,
        authSessionManager: VaultAuthSessionManager,
        biometricAuthenticator: VaultBiometricAuthenticator,
    ): String {
        val hasBiometricOrDeviceCredential =
            biometricAuthenticator.checkAvailability(
                context = context,
                allowDeviceCredentialFallback = true,
            ) == VaultBiometricAvailability.AVAILABLE
        return if (!isPinConfigured && !hasBiometricOrDeviceCredential) {
            "Set up a Vault PIN or enable a device screen lock/biometrics before turning on App Lock."
        } else {
            authSessionManager.setAppLockEnabled(true)
            "Whole-app lock enabled. Leaving the app will lock immediately."
        }
    }

    private fun handleDisableBiometricResult(
        result: VaultBiometricAuthResult,
        isPinConfigured: Boolean,
        authSessionManager: VaultAuthSessionManager,
        onUpdateState: (AppLockPinSheetPurpose?, String?, String?) -> Unit,
    ) {
        when (result) {
            VaultBiometricAuthResult.Succeeded -> {
                authSessionManager.unlockWithBiometricSuccess()
                authSessionManager.setAppLockEnabled(false)
                onUpdateState(null, null, "Whole-app lock disabled.")
            }

            VaultBiometricAuthResult.Unavailable -> {
                if (isPinConfigured) {
                    onUpdateState(
                        AppLockPinSheetPurpose.DISABLE_APP_LOCK,
                        "Biometrics unavailable. Enter your Vault PIN to disable App Lock.",
                        null,
                    )
                } else {
                    onUpdateState(null, null, "Biometrics unavailable on this device.")
                }
            }

            VaultBiometricAuthResult.Cancelled -> {
                if (isPinConfigured) {
                    onUpdateState(
                        AppLockPinSheetPurpose.DISABLE_APP_LOCK,
                        "Biometric verification cancelled. Enter your Vault PIN to disable App Lock.",
                        null,
                    )
                } else {
                    onUpdateState(null, null, "Verification cancelled. App Lock remains enabled.")
                }
            }

            is VaultBiometricAuthResult.Failed -> {
                if (isPinConfigured) {
                    onUpdateState(
                        AppLockPinSheetPurpose.DISABLE_APP_LOCK,
                        "Biometric verification failed. Enter your Vault PIN to disable App Lock.",
                        null,
                    )
                } else {
                    onUpdateState(null, null, "Verification failed. App Lock remains enabled.")
                }
            }
        }
    }

    private fun handleConfigurePinBiometricResult(
        result: VaultBiometricAuthResult,
        currentPurpose: AppLockPinSheetPurpose?,
        authSessionManager: VaultAuthSessionManager,
        onUpdateState: (AppLockPinSheetPurpose?, String?, String?) -> Unit,
    ) {
        when (result) {
            VaultBiometricAuthResult.Succeeded -> {
                authSessionManager.unlockWithBiometricSuccess()
                onUpdateState(AppLockPinSheetPurpose.CONFIGURE_PIN, null, null)
            }

            VaultBiometricAuthResult.Unavailable -> {
                val message = "Biometric or device credential verification is required before setting a Vault PIN."
                val nextPinError = if (currentPurpose == AppLockPinSheetPurpose.CONFIGURE_PIN) message else null
                onUpdateState(currentPurpose, nextPinError, message)
            }

            VaultBiometricAuthResult.Cancelled -> {
                val message = "Verification cancelled. Verify your identity before setting a Vault PIN."
                val nextPinError = if (currentPurpose == AppLockPinSheetPurpose.CONFIGURE_PIN) message else null
                onUpdateState(currentPurpose, nextPinError, message)
            }

            is VaultBiometricAuthResult.Failed -> {
                val message = "Verification failed. Verify your identity before setting a Vault PIN."
                val nextPinError = if (currentPurpose == AppLockPinSheetPurpose.CONFIGURE_PIN) message else null
                onUpdateState(currentPurpose, nextPinError, message)
            }
        }
    }

    @Suppress("LongParameterList")
    fun submitPinToDisable(
        pin: CharArray,
        isBusy: Boolean,
        scope: kotlinx.coroutines.CoroutineScope,
        authSessionManager: VaultAuthSessionManager,
        onBusyChange: (Boolean) -> Unit,
        onThrottleSeconds: (Long) -> Unit,
        onOutcome: (Boolean) -> Unit,
    ) {
        if (isBusy) {
            SecretMemory.zeroize(pin)
            return
        }
        onBusyChange(true)
        scope.launch {
            try {
                val matched = withContext(Dispatchers.Default) {
                    authSessionManager.unlockWithPin(pin)
                }
                if (matched) {
                    authSessionManager.setAppLockEnabled(false)
                    onOutcome(true)
                } else {
                    val remMs = authSessionManager.remainingThrottleMillis()
                    onThrottleSeconds(if (remMs > 0L) ceil(remMs / 1000.0).toLong() else 0L)
                    onOutcome(false)
                }
            } finally {
                SecretMemory.zeroize(pin)
                onBusyChange(false)
            }
        }
    }

    @Suppress("LongParameterList")
    fun submitNewPin(
        pin: CharArray,
        isBusy: Boolean,
        scope: kotlinx.coroutines.CoroutineScope,
        authSessionManager: VaultAuthSessionManager,
        onBusyChange: (Boolean) -> Unit,
        onOutcome: (Boolean) -> Unit,
    ) {
        if (isBusy) {
            SecretMemory.zeroize(pin)
            return
        }
        onBusyChange(true)
        scope.launch {
            try {
                val configured = withContext(Dispatchers.Default) {
                    runCatching { authSessionManager.configureVaultPin(pin = pin) }
                }
                onOutcome(configured.isSuccess)
            } finally {
                SecretMemory.zeroize(pin)
                onBusyChange(false)
            }
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun AppLockPinSheetOverlay(
    purpose: AppLockPinSheetPurpose,
    remainingThrottleSeconds: Long,
    pinError: String?,
    isBusy: Boolean,
    onClose: () -> Unit,
    onRequestBiometric: () -> Unit,
    onSubmitPinForUnlock: (CharArray) -> Unit,
    onConfigureNewPin: (CharArray) -> Unit,
) {
    FlagSecureScreenEffect(enabled = true)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f))
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        event.changes.forEach { it.consume() }
                    }
                }
            }
            .testTag("app_lock_pin_sheet_overlay"),
        contentAlignment = Alignment.BottomCenter,
    ) {
        SharedVaultPinSheet(
            isPinConfigured = purpose == AppLockPinSheetPurpose.DISABLE_APP_LOCK,
            remainingThrottleSeconds = remainingThrottleSeconds,
            errorMessage = pinError,
            isBusy = isBusy,
            onClose = onClose,
            onRequestBiometricUnlock = onRequestBiometric,
            onRequestDeviceLockRecovery = onRequestBiometric,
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
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            Row(
                modifier = Modifier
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
            modifier = Modifier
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
                        modifier = Modifier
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
                                text = if (isAppLockEnabled) {
                                    "Active · Locks immediately on background"
                                } else {
                                    "Off · Anyone with your phone can open messages"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                        text = "Uses your device biometrics or shared Vault PIN with progressive lockout throttling. Screen previews are hidden in Android Recents with FLAG_SECURE.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (!feedbackMessage.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier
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
                        text = if (isPinConfigured) {
                            "Vault PIN is configured and stored as a salted PBKDF2-HMAC-SHA256 hash (600,000 iterations) in Keystore-wrapped storage."
                        } else {
                            "Set up a 4 to 8 digit Vault PIN so you can unlock App Lock, Finance Passbook, and Private Vault when biometrics are unavailable."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (!isPinConfigured) {
                        val accentForeground = LocalPrivateSmsExtendedColors.current.accentForeground
                        OutlinedButton(
                            onClick = onSetupPinClick,
                            shape = CircleShape,
                            border = BorderStroke(1.dp, accentForeground),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = accentForeground,
                            ),
                            modifier = Modifier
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
            remainingThrottleSeconds = if (remainingMs > 0L) {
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
            request = VaultBiometricPromptRequest(
                title = "Unlock $appName",
                subtitle = "Verify your identity to access messages and passbook",
                negativeButtonText = "Use Vault PIN",
                allowDeviceCredentialFallback = true,
            ),
            onResult = { result ->
                when (result) {
                    VaultBiometricAuthResult.Succeeded -> {
                        feedbackMessage = null
                        showPinSheet = false
                        authSessionManager.unlockWithBiometricSuccess()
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
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        event.changes.forEach { it.consume() }
                    }
                }
            }
            .testTag(AppLockTestTags.GATE_OVERLAY),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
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
                        modifier = Modifier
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

                val gateAccentForeground = LocalPrivateSmsExtendedColors.current.accentForeground
                PrivateSmsPrimaryButton(
                    onClick = ::launchBiometricPrompt,
                    modifier = Modifier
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
                        border = BorderStroke(1.dp, gateAccentForeground),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                            contentColor = gateAccentForeground,
                        ),
                        modifier = Modifier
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
                modifier = Modifier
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
                SharedVaultPinSheet(
                    isPinConfigured = true,
                    remainingThrottleSeconds = remainingThrottleSeconds,
                    errorMessage = feedbackMessage,
                    isBusy = isVerifyingPin,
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
                                    val matched = withContext(Dispatchers.Default) {
                                        authSessionManager.unlockWithPin(pin)
                                    }
                                    if (matched) {
                                        feedbackMessage = null
                                        showPinSheet = false
                                    } else {
                                        val remMs = authSessionManager.remainingThrottleMillis()
                                        remainingThrottleSeconds = if (remMs > 0L) {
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

private tailrec fun Context.findHostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findHostActivity()
    else -> null
}
