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
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import com.mysmsapp.privatesms.core.designsystem.component.SharedVaultPinSheet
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
        val activity = context.findHostActivity()
        if (activity == null) {
            if (isPinConfigured) {
                pinError = "Biometrics unavailable. Enter your Vault PIN to disable App Lock."
                activePinPurpose = AppLockPinSheetPurpose.DISABLE_APP_LOCK
            } else {
                feedbackMessage = "Biometric or device credential verification is required to disable App Lock."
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
                handleDisableAppLockBiometricResult(
                    result = result,
                    isPinConfigured = isPinConfigured,
                    authSessionManager = authSessionManager,
                    onUpdatePinPurpose = { activePinPurpose = it },
                    onUpdatePinError = { pinError = it },
                    onUpdateFeedback = { feedbackMessage = it },
                )
            },
        )
    }

    fun authenticateToConfigurePin() {
        val activity = context.findHostActivity()
        if (activity == null) {
            feedbackMessage =
                "Biometric or device credential verification is required before setting a Vault PIN."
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
                    activePinPurpose = activePinPurpose,
                    authSessionManager = authSessionManager,
                    onUpdatePinPurpose = { activePinPurpose = it },
                    onUpdatePinError = { pinError = it },
                    onUpdateFeedback = { feedbackMessage = it },
                )
            },
        )
    }

    Box(modifier = modifier.fillMaxSize()) {
        AppLockScreen(
            isAppLockEnabled = isAppLockEnabled,
            isPinConfigured = isPinConfigured,
            feedbackMessage = feedbackMessage,
            onBackClick = onBackClick,
            onToggleAppLock = { enable ->
                handleToggleAppLock(
                    enable = enable,
                    context = context,
                    isPinConfigured = isPinConfigured,
                    biometricAuthenticator = biometricAuthenticator,
                    authSessionManager = authSessionManager,
                    onUpdateFeedback = { feedbackMessage = it },
                    onRequestDisableAuth = ::authenticateToDisableAppLock,
                )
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
            AppLockPinSheetOverlay(
                purpose = purpose,
                remainingThrottleSeconds = remainingThrottleSeconds,
                pinError = pinError,
                isBusy = isBusy,
                onClose = {
                    activePinPurpose = null
                    pinError = null
                },
                onRequestBiometricAuth = {
                    when (purpose) {
                        AppLockPinSheetPurpose.DISABLE_APP_LOCK -> authenticateToDisableAppLock()
                        AppLockPinSheetPurpose.CONFIGURE_PIN -> authenticateToConfigurePin()
                    }
                },
                onSubmitPinForUnlock = { pin ->
                    submitPinToDisableAppLock(
                        pin = pin,
                        isBusy = isBusy,
                        scope = scope,
                        authSessionManager = authSessionManager,
                        onUpdateBusy = { isBusy = it },
                        onUpdatePinPurpose = { activePinPurpose = it },
                        onUpdatePinError = { pinError = it },
                        onUpdateFeedback = { feedbackMessage = it },
                        onUpdateThrottleSeconds = { remainingThrottleSeconds = it },
                    )
                },
                onConfigureNewPin = { pin ->
                    configureVaultPinFromAppLock(
                        pin = pin,
                        isBusy = isBusy,
                        scope = scope,
                        authSessionManager = authSessionManager,
                        onUpdateBusy = { isBusy = it },
                        onUpdatePinPurpose = { activePinPurpose = it },
                        onUpdatePinError = { pinError = it },
                        onUpdateFeedback = { feedbackMessage = it },
                    )
                },
            )
        }
    }
}

@Suppress("LongParameterList")
private fun handleDisableAppLockBiometricResult(
    result: VaultBiometricAuthResult,
    isPinConfigured: Boolean,
    authSessionManager: VaultAuthSessionManager,
    onUpdatePinPurpose: (AppLockPinSheetPurpose?) -> Unit,
    onUpdatePinError: (String?) -> Unit,
    onUpdateFeedback: (String?) -> Unit,
) {
    when (result) {
        VaultBiometricAuthResult.Succeeded -> {
            authSessionManager.unlockWithBiometricSuccess()
            authSessionManager.setAppLockEnabled(false)
            onUpdatePinPurpose(null)
            onUpdatePinError(null)
            onUpdateFeedback("Whole-app lock disabled.")
        }

        VaultBiometricAuthResult.Unavailable -> {
            if (isPinConfigured) {
                onUpdatePinError("Biometrics unavailable. Enter your Vault PIN to disable App Lock.")
                onUpdatePinPurpose(AppLockPinSheetPurpose.DISABLE_APP_LOCK)
            } else {
                onUpdateFeedback("Biometrics unavailable on this device.")
            }
        }

        VaultBiometricAuthResult.Cancelled -> {
            if (isPinConfigured) {
                onUpdatePinError("Biometric verification cancelled. Enter your Vault PIN to disable App Lock.")
                onUpdatePinPurpose(AppLockPinSheetPurpose.DISABLE_APP_LOCK)
            } else {
                onUpdateFeedback("Verification cancelled. App Lock remains enabled.")
            }
        }

        is VaultBiometricAuthResult.Failed -> {
            if (isPinConfigured) {
                onUpdatePinError("Biometric verification failed. Enter your Vault PIN to disable App Lock.")
                onUpdatePinPurpose(AppLockPinSheetPurpose.DISABLE_APP_LOCK)
            } else {
                onUpdateFeedback("Verification failed. App Lock remains enabled.")
            }
        }
    }
}

@Suppress("LongParameterList")
private fun handleConfigurePinBiometricResult(
    result: VaultBiometricAuthResult,
    activePinPurpose: AppLockPinSheetPurpose?,
    authSessionManager: VaultAuthSessionManager,
    onUpdatePinPurpose: (AppLockPinSheetPurpose?) -> Unit,
    onUpdatePinError: (String?) -> Unit,
    onUpdateFeedback: (String?) -> Unit,
) {
    when (result) {
        VaultBiometricAuthResult.Succeeded -> {
            authSessionManager.unlockWithBiometricSuccess()
            onUpdatePinError(null)
            onUpdateFeedback(null)
            onUpdatePinPurpose(AppLockPinSheetPurpose.CONFIGURE_PIN)
        }

        VaultBiometricAuthResult.Unavailable -> {
            val message = "Biometric or device credential verification is required before setting a Vault PIN."
            onUpdateFeedback(message)
            if (activePinPurpose == AppLockPinSheetPurpose.CONFIGURE_PIN) onUpdatePinError(message)
        }

        VaultBiometricAuthResult.Cancelled -> {
            val message = "Verification cancelled. Verify your identity before setting a Vault PIN."
            onUpdateFeedback(message)
            if (activePinPurpose == AppLockPinSheetPurpose.CONFIGURE_PIN) onUpdatePinError(message)
        }

        is VaultBiometricAuthResult.Failed -> {
            val message = "Verification failed. Verify your identity before setting a Vault PIN."
            onUpdateFeedback(message)
            if (activePinPurpose == AppLockPinSheetPurpose.CONFIGURE_PIN) onUpdatePinError(message)
        }
    }
}

@Suppress("LongParameterList")
private fun handleToggleAppLock(
    enable: Boolean,
    context: Context,
    isPinConfigured: Boolean,
    biometricAuthenticator: VaultBiometricAuthenticator,
    authSessionManager: VaultAuthSessionManager,
    onUpdateFeedback: (String?) -> Unit,
    onRequestDisableAuth: () -> Unit,
) {
    if (!enable) {
        onRequestDisableAuth()
        return
    }
    val hasBiometricOrDeviceCredential =
        biometricAuthenticator.checkAvailability(
            context = context,
            allowDeviceCredentialFallback = true,
        ) == VaultBiometricAvailability.AVAILABLE
    if (!isPinConfigured && !hasBiometricOrDeviceCredential) {
        onUpdateFeedback(
            "Set up a Vault PIN or enable a device screen lock/biometrics before turning on App Lock.",
        )
    } else {
        authSessionManager.setAppLockEnabled(true)
        onUpdateFeedback("Whole-app lock enabled. Leaving the app will lock immediately.")
    }
}

@Suppress("LongParameterList")
private fun submitPinToDisableAppLock(
    pin: CharArray,
    isBusy: Boolean,
    scope: kotlinx.coroutines.CoroutineScope,
    authSessionManager: VaultAuthSessionManager,
    onUpdateBusy: (Boolean) -> Unit,
    onUpdatePinPurpose: (AppLockPinSheetPurpose?) -> Unit,
    onUpdatePinError: (String?) -> Unit,
    onUpdateFeedback: (String?) -> Unit,
    onUpdateThrottleSeconds: (Long) -> Unit,
) {
    if (isBusy) {
        SecretMemory.zeroize(pin)
        return
    }
    onUpdateBusy(true)
    scope.launch {
        try {
            val matched = withContext(Dispatchers.Default) {
                authSessionManager.unlockWithPin(pin)
            }
            if (matched) {
                authSessionManager.setAppLockEnabled(false)
                onUpdatePinPurpose(null)
                onUpdatePinError(null)
                onUpdateFeedback("Whole-app lock disabled.")
            } else {
                val remMs = authSessionManager.remainingThrottleMillis()
                onUpdateThrottleSeconds(if (remMs > 0L) ceil(remMs / 1000.0).toLong() else 0L)
                onUpdatePinError("Incorrect Vault PIN. Try again.")
            }
        } finally {
            SecretMemory.zeroize(pin)
            onUpdateBusy(false)
        }
    }
}

@Suppress("LongParameterList")
private fun configureVaultPinFromAppLock(
    pin: CharArray,
    isBusy: Boolean,
    scope: kotlinx.coroutines.CoroutineScope,
    authSessionManager: VaultAuthSessionManager,
    onUpdateBusy: (Boolean) -> Unit,
    onUpdatePinPurpose: (AppLockPinSheetPurpose?) -> Unit,
    onUpdatePinError: (String?) -> Unit,
    onUpdateFeedback: (String?) -> Unit,
) {
    if (isBusy) {
        SecretMemory.zeroize(pin)
        return
    }
    onUpdateBusy(true)
    scope.launch {
        try {
            val configured = withContext(Dispatchers.Default) {
                runCatching { authSessionManager.configureVaultPin(pin = pin) }
            }
            if (configured.isSuccess) {
                onUpdatePinPurpose(null)
                onUpdatePinError(null)
                onUpdateFeedback("Vault PIN saved for App Lock, Passbook, and Private Vault.")
            } else {
                onUpdatePinError("Authenticate with biometrics before changing the Vault PIN.")
            }
        } finally {
            SecretMemory.zeroize(pin)
            onUpdateBusy(false)
        }
    }
}

@Composable
private fun AppLockPinSheetOverlay(
    purpose: AppLockPinSheetPurpose,
    remainingThrottleSeconds: Long,
    pinError: String?,
    isBusy: Boolean,
    onClose: () -> Unit,
    onRequestBiometricAuth: () -> Unit,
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
                        Switch(
                            checked = isAppLockEnabled,
                            onCheckedChange = onToggleAppLock,
                            thumbContent = if (isAppLockEnabled) {
                                {
                                    Icon(
                                        imageVector = Icons.Filled.Check,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(14.dp),
                                    )
                                }
                            } else {
                                null
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                checkedTrackColor = MaterialTheme.colorScheme.primaryContainer,
                                uncheckedThumbColor = MaterialTheme.colorScheme.outline,
                                uncheckedTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            ),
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
                        OutlinedButton(
                            onClick = onSetupPinClick,
                            shape = CircleShape,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.primary,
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

                Button(
                    onClick = ::launchBiometricPrompt,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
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
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                            contentColor = MaterialTheme.colorScheme.primary,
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
