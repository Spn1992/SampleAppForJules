package com.mysmsapp.privatesms

import android.view.inputmethod.EditorInfo
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mysmsapp.privatesms.core.common.OtpCodeExtractor
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.awaitAutoLockDeadline
import com.mysmsapp.privatesms.feature.applock.AppLockGateOverlay

internal data class AppLockSecurityState(
    val isAuthStateHydrated: Boolean,
    val isAppLockEnabled: Boolean,
    val hasPinStorageReadError: Boolean,
    val isAppUnlocked: Boolean,
    val wholeAppFlagSecureEnabled: Boolean,
    val incognitoKeyboardEnabled: Boolean = false,
) {
    val isAppLockRequired: Boolean
        get() = isAppLockEnabled || hasPinStorageReadError

    val isAppLocked: Boolean
        get() = isAppLockRequired && !isAppUnlocked

    val isGated: Boolean
        get() = !isAuthStateHydrated || isAppLocked
}

internal enum class AppLockGatePresentation {
    /**
     * Layers [AppLockGateOverlay] over [content] while locked (and hides underlying content from
     * accessibility) so the main navigation host stays mounted across lock/unlock transitions.
     */
    OVERLAY,

    /**
     * Replaces [content] with [AppLockGateOverlay] while locked so conversation content is not
     * composed until unlocked (used by conversation bubbles).
     */
    REPLACE,
}

/**
 * Shared Compose host centralizing Whole-App Lock flow collection, `ON_RESUME` inactivity timeout
 * checks, foreground `awaitAutoLockDeadline` enforcement, dual reference-counted `FLAG_SECURE`
 * screen-protection tokens, and hydration / lock-gate presentation across top-level `:app`
 * activities.
 */
@Composable
@Suppress("LongParameterList")
internal fun AppLockSecurityGateHost(
    authSessionManager: VaultAuthSessionManager,
    securityPreferencesStore: AppSecurityPreferencesStore,
    biometricAuthenticator: VaultBiometricAuthenticator,
    appName: String,
    presentation: AppLockGatePresentation,
    financeAuthSessionManager: FinanceAuthSessionManager? = null,
    extraTimerActive: Boolean = false,
    onResumeTimeoutCheck: (() -> Unit)? = null,
    bypassGate: Boolean = false,
    isAdditionalLoadingActive: Boolean = false,
    loadingContent: @Composable () -> Unit = { DefaultAppLockHydrationIndicator() },
    content: @Composable (AppLockSecurityState) -> Unit,
) {
    val isAuthStateHydrated by authSessionManager.isAuthStateHydrated.collectAsStateWithLifecycle()
    val isAppLockEnabled by authSessionManager.isAppLockEnabled.collectAsStateWithLifecycle()
    val hasPinStorageReadError by authSessionManager.hasPinStorageReadError.collectAsStateWithLifecycle()
    val isAppUnlocked by authSessionManager.isAppUnlocked.collectAsStateWithLifecycle()
    val inactivityTimeoutMillis by authSessionManager.inactivityTimeoutMillis.collectAsStateWithLifecycle()
    val wholeAppFlagSecureEnabled by securityPreferencesStore.wholeAppFlagSecureEnabled.collectAsStateWithLifecycle()
    val incognitoKeyboardEnabled by securityPreferencesStore.incognitoKeyboardEnabled.collectAsStateWithLifecycle()

    val securityState =
        AppLockSecurityState(
            isAuthStateHydrated = isAuthStateHydrated,
            isAppLockEnabled = isAppLockEnabled,
            hasPinStorageReadError = hasPinStorageReadError,
            isAppUnlocked = isAppUnlocked,
            wholeAppFlagSecureEnabled = wholeAppFlagSecureEnabled,
            incognitoKeyboardEnabled = incognitoKeyboardEnabled,
        )
    val currentOnResumeTimeoutCheck by rememberUpdatedState(onResumeTimeoutCheck)

    // Evaluate Whole-App Lock monotonic background grace and foreground inactivity timeouts
    // (plus optional Finance Lock and caller-specific timeout checks) on ON_RESUME.
    LifecycleResumeEffect(authSessionManager, financeAuthSessionManager) {
        authSessionManager.checkAutoLockOnTimeout()
        financeAuthSessionManager?.checkAutoLockOnTimeout()
        currentOnResumeTimeoutCheck?.invoke()
        onPauseOrDispose { }
    }

    // Foreground inactivity deadline timer while Whole-App Lock (or an extra session such as Vault) is unlocked.
    LaunchedEffect(
        securityState.isAppLockRequired,
        securityState.isAppUnlocked,
        extraTimerActive,
        inactivityTimeoutMillis,
        authSessionManager,
    ) {
        if (!((securityState.isAppLockRequired && securityState.isAppUnlocked) || extraTimerActive)) {
            return@LaunchedEffect
        }
        awaitAutoLockDeadline(
            nextDelayMillis = authSessionManager::nextAutoLockDelayMillis,
            checkAutoLockOnTimeout = authSessionManager::checkAutoLockOnTimeout,
        )
    }

    if (financeAuthSessionManager != null) {
        FinanceLockAutoLockEffect(financeAuthSessionManager = financeAuthSessionManager)
    }

    // Keep FLAG_SECURE active during hydration, whenever whole-app lock is enabled, on PIN storage
    // read error, or when optional whole-app screen capture protection is enabled. Uses separate
    // reference-counted FlagSecureScreenEffect tokens so toggling one off never clears FLAG_SECURE
    // while another holder (or OTP detection) remains active.
    FlagSecureScreenEffect(enabled = !securityState.isAuthStateHydrated || securityState.isAppLockRequired)
    FlagSecureScreenEffect(enabled = securityState.wholeAppFlagSecureEnabled)

    IncognitoKeyboardTextInputInterceptor(enabled = securityState.incognitoKeyboardEnabled) {
        when {
            bypassGate -> {
                content(securityState)
            }

            !securityState.isAuthStateHydrated || isAdditionalLoadingActive -> {
                loadingContent()
            }

            presentation == AppLockGatePresentation.REPLACE -> {
                if (securityState.isAppLocked) {
                    AppLockGateOverlay(
                        authSessionManager = authSessionManager,
                        biometricAuthenticator = biometricAuthenticator,
                        appName = appName,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    content(securityState)
                }
            }

            else -> {
                Box(modifier = Modifier.fillMaxSize()) {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .then(
                                    if (securityState.isAppLocked) {
                                        Modifier.clearAndSetSemantics { hideFromAccessibility() }
                                    } else {
                                        Modifier
                                    },
                                ),
                    ) {
                        content(securityState)
                    }

                    if (securityState.isAppLocked) {
                        AppLockGateOverlay(
                            authSessionManager = authSessionManager,
                            biometricAuthenticator = biometricAuthenticator,
                            appName = appName,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Intercepts platform text input sessions across the Compose subtree and ORs
 * [EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING] into [EditorInfo.imeOptions] when [enabled] is
 * `true`. Keeps a stable [PlatformTextInputInterceptor] instance across toggles so changing the
 * setting while a keyboard is open does not tear down active input sessions or drop draft text.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun IncognitoKeyboardTextInputInterceptor(
    enabled: Boolean,
    content: @Composable () -> Unit,
) {
    val currentEnabled by rememberUpdatedState(enabled)
    val interceptor =
        remember {
            PlatformTextInputInterceptor { request, nextHandler ->
                val wrappedRequest =
                    PlatformTextInputMethodRequest { outAttributes ->
                        val inputConnection = request.createInputConnection(outAttributes)
                        if (currentEnabled) {
                            outAttributes.imeOptions =
                                outAttributes.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                        }
                        inputConnection
                    }
                nextHandler.startInputMethod(wrappedRequest)
            }
        }
    InterceptPlatformTextInput(
        interceptor = interceptor,
        content = content,
    )
}

@Composable
private fun FinanceLockAutoLockEffect(financeAuthSessionManager: FinanceAuthSessionManager) {
    val isFinanceLockEnabled by financeAuthSessionManager.isFinanceLockEnabled.collectAsStateWithLifecycle()
    val hasFinancePinStorageReadError by financeAuthSessionManager.hasPinStorageReadError.collectAsStateWithLifecycle()
    val isFinanceUnlocked by financeAuthSessionManager.isFinanceUnlocked.collectAsStateWithLifecycle()
    val isFinanceLockRequired = isFinanceLockEnabled || hasFinancePinStorageReadError

    LaunchedEffect(isFinanceLockRequired, isFinanceUnlocked, financeAuthSessionManager) {
        if (!isFinanceLockRequired || !isFinanceUnlocked) return@LaunchedEffect
        awaitAutoLockDeadline(
            nextDelayMillis = financeAuthSessionManager::nextAutoLockDelayMillis,
            checkAutoLockOnTimeout = financeAuthSessionManager::checkAutoLockOnTimeout,
        )
    }
}

@Composable
private fun DefaultAppLockHydrationIndicator() {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        AccessibleProgressIndicator(
            contentDescription = stringResource(R.string.app_loading_state_message),
        )
    }
}

/**
 * Shared Compose effect binding a conversation target with lock-aware read marking, triggering
 * `markBoundThreadAsRead()` when Whole-App Lock transitions from locked to unlocked, and applying
 * a reference-counted `FLAG_SECURE` token whenever any message in the conversation is an OTP.
 */
@Composable
@Suppress("LongParameterList")
internal fun ConversationSecurityBindingEffect(
    senderAddress: String,
    threadId: Long,
    isAppLocked: Boolean,
    messages: List<EvaluatedSmsMessage>,
    onBindConversation: (
        senderAddress: String,
        threadId: Long,
        highlightedMessageId: String?,
        allowMarkAsRead: Boolean,
    ) -> Unit,
    onMarkBoundThreadAsRead: () -> Unit,
    highlightedMessageId: String? = null,
) {
    val currentOnBindConversation by rememberUpdatedState(onBindConversation)
    val currentOnMarkBoundThreadAsRead by rememberUpdatedState(onMarkBoundThreadAsRead)

    LaunchedEffect(senderAddress, threadId, highlightedMessageId) {
        currentOnBindConversation(
            senderAddress,
            threadId,
            highlightedMessageId,
            !isAppLocked,
        )
    }

    var wasAppLocked by remember { mutableStateOf(isAppLocked) }
    LaunchedEffect(isAppLocked, senderAddress, threadId) {
        if (wasAppLocked && !isAppLocked) {
            currentOnMarkBoundThreadAsRead()
        }
        wasAppLocked = isAppLocked
    }

    val hasOtpInConversation =
        remember(messages) {
            messages.any { item ->
                MessageLabel.OTP in item.decision.labels ||
                    OtpCodeExtractor.isOtpMessage(item.sms.body)
            }
        }
    FlagSecureScreenEffect(enabled = hasOtpInConversation)
}
