package com.mysmsapp.privatesms.feature.applock

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class AppLockPinSheetPurpose {
    DISABLE_APP_LOCK,
    DISABLE_BIOMETRIC_UNLOCK,
    ENABLE_BIOMETRIC_UNLOCK,
    VERIFY_CURRENT_PIN_FOR_CHANGE,
    CONFIGURE_PIN,
    RECOVER_HIDDEN_VAULT,
}

internal data class AppLockRouteUiState(
    val activePinPurpose: AppLockPinSheetPurpose? = null,
    val pendingDisableBiometricUnlock: Boolean = false,
    val feedback: AppLockFeedback? = null,
    val pinPrompt: String? = null,
    val pinError: String? = null,
)

internal data class AppLockGateUiState(
    val showPinSheet: Boolean = false,
    val feedbackMessage: String? = null,
    val pinSheetPrompt: String? = null,
    val pinSheetError: String? = null,
    val hasAttemptedAutoPrompt: Boolean = false,
)

/**
 * Holds UI state for [AppLockRoute] and [AppLockGateOverlay] backed by [SavedStateHandle] so
 * active PIN sheets, feedback banners, pending security transitions, and auto-prompt flags survive
 * configuration changes and process death.
 *
 * Security guardrail: raw PIN digits or `CharArray` buffers are NEVER stored in this ViewModel or
 * in [SavedStateHandle].
 */
class AppLockViewModel(
    private val savedStateHandle: SavedStateHandle,
) : ViewModel() {
    private val mutableRouteUiState = MutableStateFlow(savedStateHandle.readRouteUiState())
    internal val routeUiState: StateFlow<AppLockRouteUiState> = mutableRouteUiState.asStateFlow()

    private val mutableGateUiState = MutableStateFlow(savedStateHandle.readGateUiState())
    internal val gateUiState: StateFlow<AppLockGateUiState> = mutableGateUiState.asStateFlow()

    internal fun updateRouteState(transform: (AppLockRouteUiState) -> AppLockRouteUiState) {
        val updated = transform(mutableRouteUiState.value)
        savedStateHandle.persistRouteUiState(updated)
        mutableRouteUiState.value = updated
    }

    internal fun updateFeedback(
        message: String?,
        severity: AppLockFeedbackSeverity = AppLockFeedbackSeverity.INFO,
    ) {
        updateRouteState { state ->
            state.copy(
                feedback = message?.let { AppLockFeedback(message = it, severity = severity) },
            )
        }
    }

    internal fun openPinSheet(
        purpose: AppLockPinSheetPurpose,
        prompt: String? = null,
        clearFeedback: Boolean = false,
    ) {
        updateRouteState { state ->
            state.copy(
                activePinPurpose = purpose,
                pinPrompt = prompt,
                pinError = null,
                feedback = if (clearFeedback) null else state.feedback,
            )
        }
    }

    internal fun dismissPinSheet(clearPendingDisableBiometric: Boolean = true) {
        updateRouteState { state ->
            state.copy(
                activePinPurpose = null,
                pinPrompt = null,
                pinError = null,
                pendingDisableBiometricUnlock =
                    if (clearPendingDisableBiometric) {
                        false
                    } else {
                        state.pendingDisableBiometricUnlock
                    },
            )
        }
    }

    internal fun completeWithFeedback(
        message: String,
        severity: AppLockFeedbackSeverity = AppLockFeedbackSeverity.INFO,
        clearPendingDisableBiometric: Boolean = false,
    ) {
        updateRouteState { state ->
            state.copy(
                activePinPurpose = null,
                pinPrompt = null,
                pinError = null,
                pendingDisableBiometricUnlock =
                    if (clearPendingDisableBiometric) {
                        false
                    } else {
                        state.pendingDisableBiometricUnlock
                    },
                feedback = AppLockFeedback(message = message, severity = severity),
            )
        }
    }

    internal fun setPinError(errorMessage: String?) {
        updateRouteState { state ->
            state.copy(pinError = errorMessage)
        }
    }

    internal fun updateGateState(transform: (AppLockGateUiState) -> AppLockGateUiState) {
        val updated = transform(mutableGateUiState.value)
        savedStateHandle.persistGateUiState(updated)
        mutableGateUiState.value = updated
    }

    internal fun onGateUnlockSuccess() {
        val reset = AppLockGateUiState()
        savedStateHandle.persistGateUiState(reset)
        mutableGateUiState.value = reset
    }

    companion object {
        internal const val KEY_ACTIVE_PIN_PURPOSE = "applock_active_pin_purpose"
        internal const val KEY_PENDING_DISABLE_BIOMETRIC_UNLOCK = "applock_pending_disable_biometric_unlock"
        internal const val KEY_FEEDBACK_MESSAGE = "applock_feedback_message"
        internal const val KEY_FEEDBACK_SEVERITY = "applock_feedback_severity"
        internal const val KEY_PIN_PROMPT = "applock_pin_prompt"
        internal const val KEY_PIN_ERROR = "applock_pin_error"

        internal const val KEY_GATE_SHOW_PIN_SHEET = "applock_gate_show_pin_sheet"
        internal const val KEY_GATE_FEEDBACK_MESSAGE = "applock_gate_feedback_message"
        internal const val KEY_GATE_PIN_SHEET_PROMPT = "applock_gate_pin_sheet_prompt"
        internal const val KEY_GATE_PIN_SHEET_ERROR = "applock_gate_pin_sheet_error"
        internal const val KEY_GATE_HAS_ATTEMPTED_AUTO_PROMPT = "applock_gate_has_attempted_auto_prompt"
    }
}

private fun SavedStateHandle.readRouteUiState(): AppLockRouteUiState {
    val rawPurpose = get<String>(AppLockViewModel.KEY_ACTIVE_PIN_PURPOSE)
    val purpose = AppLockPinSheetPurpose.entries.firstOrNull { it.name == rawPurpose }
    val feedbackMessage = get<String>(AppLockViewModel.KEY_FEEDBACK_MESSAGE)
    val rawSeverity = get<String>(AppLockViewModel.KEY_FEEDBACK_SEVERITY)
    val severity =
        AppLockFeedbackSeverity.entries.firstOrNull { it.name == rawSeverity }
            ?: AppLockFeedbackSeverity.INFO
    val feedback = feedbackMessage?.let { AppLockFeedback(message = it, severity = severity) }
    return AppLockRouteUiState(
        activePinPurpose = purpose,
        pendingDisableBiometricUnlock =
            get<Boolean>(AppLockViewModel.KEY_PENDING_DISABLE_BIOMETRIC_UNLOCK) ?: false,
        feedback = feedback,
        pinPrompt = get<String>(AppLockViewModel.KEY_PIN_PROMPT),
        pinError = get<String>(AppLockViewModel.KEY_PIN_ERROR),
    )
}

private fun SavedStateHandle.persistRouteUiState(state: AppLockRouteUiState) {
    set(AppLockViewModel.KEY_ACTIVE_PIN_PURPOSE, state.activePinPurpose?.name)
    set(AppLockViewModel.KEY_PENDING_DISABLE_BIOMETRIC_UNLOCK, state.pendingDisableBiometricUnlock)
    set(AppLockViewModel.KEY_FEEDBACK_MESSAGE, state.feedback?.message)
    set(AppLockViewModel.KEY_FEEDBACK_SEVERITY, state.feedback?.severity?.name)
    set(AppLockViewModel.KEY_PIN_PROMPT, state.pinPrompt)
    set(AppLockViewModel.KEY_PIN_ERROR, state.pinError)
}

private fun SavedStateHandle.readGateUiState(): AppLockGateUiState =
    AppLockGateUiState(
        showPinSheet = get<Boolean>(AppLockViewModel.KEY_GATE_SHOW_PIN_SHEET) ?: false,
        feedbackMessage = get<String>(AppLockViewModel.KEY_GATE_FEEDBACK_MESSAGE),
        pinSheetPrompt = get<String>(AppLockViewModel.KEY_GATE_PIN_SHEET_PROMPT),
        pinSheetError = get<String>(AppLockViewModel.KEY_GATE_PIN_SHEET_ERROR),
        hasAttemptedAutoPrompt =
            get<Boolean>(AppLockViewModel.KEY_GATE_HAS_ATTEMPTED_AUTO_PROMPT) ?: false,
    )

private fun SavedStateHandle.persistGateUiState(state: AppLockGateUiState) {
    set(AppLockViewModel.KEY_GATE_SHOW_PIN_SHEET, state.showPinSheet)
    set(AppLockViewModel.KEY_GATE_FEEDBACK_MESSAGE, state.feedbackMessage)
    set(AppLockViewModel.KEY_GATE_PIN_SHEET_PROMPT, state.pinSheetPrompt)
    set(AppLockViewModel.KEY_GATE_PIN_SHEET_ERROR, state.pinSheetError)
    set(AppLockViewModel.KEY_GATE_HAS_ATTEMPTED_AUTO_PROMPT, state.hasAttemptedAutoPrompt)
}
