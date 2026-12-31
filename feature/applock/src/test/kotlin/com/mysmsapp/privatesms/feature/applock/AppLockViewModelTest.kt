package com.mysmsapp.privatesms.feature.applock

import androidx.lifecycle.SavedStateHandle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLockViewModelTest {
    @Test
    fun defaultState_isCleared() {
        val viewModel = AppLockViewModel(SavedStateHandle())

        assertEquals(AppLockRouteUiState(), viewModel.routeUiState.value)
        assertEquals(AppLockGateUiState(), viewModel.gateUiState.value)
    }

    @Test
    fun routeState_persistsToSavedStateHandle_andRestoresAcrossRecreation() {
        val initialHandle = SavedStateHandle()
        val viewModel = AppLockViewModel(initialHandle)

        viewModel.updateRouteState { state ->
            state.copy(
                activePinPurpose = AppLockPinSheetPurpose.ENABLE_BIOMETRIC_UNLOCK,
                pendingDisableBiometricUnlock = true,
                feedback = AppLockFeedback("Set up PIN first", AppLockFeedbackSeverity.ERROR),
                pinPrompt = "Enter Vault PIN",
                pinError = "Incorrect Vault PIN",
            )
        }

        val restoredHandle = SavedStateHandle(initialHandle.keys().associateWith { key -> initialHandle.get<Any?>(key) })
        val restoredViewModel = AppLockViewModel(restoredHandle)

        assertEquals(AppLockPinSheetPurpose.ENABLE_BIOMETRIC_UNLOCK, restoredViewModel.routeUiState.value.activePinPurpose)
        assertTrue(restoredViewModel.routeUiState.value.pendingDisableBiometricUnlock)
        assertEquals(
            AppLockFeedback("Set up PIN first", AppLockFeedbackSeverity.ERROR),
            restoredViewModel.routeUiState.value.feedback,
        )
        assertEquals("Enter Vault PIN", restoredViewModel.routeUiState.value.pinPrompt)
        assertEquals("Incorrect Vault PIN", restoredViewModel.routeUiState.value.pinError)
    }

    @Test
    fun gateState_persistsToSavedStateHandle_andRestoresAcrossRecreation() {
        val initialHandle = SavedStateHandle()
        val viewModel = AppLockViewModel(initialHandle)

        viewModel.updateGateState { state ->
            state.copy(
                showPinSheet = true,
                feedbackMessage = "Biometrics cancelled",
                pinSheetPrompt = "Use your Vault PIN",
                pinSheetError = "Incorrect Vault PIN",
                hasAttemptedAutoPrompt = true,
            )
        }

        val restoredHandle = SavedStateHandle(initialHandle.keys().associateWith { key -> initialHandle.get<Any?>(key) })
        val restoredViewModel = AppLockViewModel(restoredHandle)

        assertTrue(restoredViewModel.gateUiState.value.showPinSheet)
        assertEquals("Biometrics cancelled", restoredViewModel.gateUiState.value.feedbackMessage)
        assertEquals("Use your Vault PIN", restoredViewModel.gateUiState.value.pinSheetPrompt)
        assertEquals("Incorrect Vault PIN", restoredViewModel.gateUiState.value.pinSheetError)
        assertTrue(restoredViewModel.gateUiState.value.hasAttemptedAutoPrompt)
    }

    @Test
    fun dismissPinSheet_clearsPendingDisableBiometricByDefault_andPreservesWhenRequested() {
        val handle = SavedStateHandle()
        val viewModel = AppLockViewModel(handle)

        viewModel.updateRouteState {
            it.copy(
                activePinPurpose = AppLockPinSheetPurpose.CONFIGURE_PIN,
                pendingDisableBiometricUnlock = true,
                pinPrompt = "Prompt",
                pinError = "Error",
            )
        }

        viewModel.dismissPinSheet(clearPendingDisableBiometric = false)
        assertNull(viewModel.routeUiState.value.activePinPurpose)
        assertNull(viewModel.routeUiState.value.pinPrompt)
        assertNull(viewModel.routeUiState.value.pinError)
        assertTrue(viewModel.routeUiState.value.pendingDisableBiometricUnlock)

        viewModel.openPinSheet(AppLockPinSheetPurpose.CONFIGURE_PIN)
        viewModel.dismissPinSheet(clearPendingDisableBiometric = true)
        assertNull(viewModel.routeUiState.value.activePinPurpose)
        assertFalse(viewModel.routeUiState.value.pendingDisableBiometricUnlock)
        assertEquals(false, handle.get<Boolean>(AppLockViewModel.KEY_PENDING_DISABLE_BIOMETRIC_UNLOCK))
    }

    @Test
    fun onGateUnlockSuccess_resetsGateStateAndSavedStateHandle() {
        val handle = SavedStateHandle()
        val viewModel = AppLockViewModel(handle)

        viewModel.updateGateState {
            it.copy(
                showPinSheet = true,
                feedbackMessage = "Error",
                pinSheetPrompt = "Prompt",
                pinSheetError = "Wrong PIN",
                hasAttemptedAutoPrompt = true,
            )
        }

        viewModel.onGateUnlockSuccess()

        assertEquals(AppLockGateUiState(), viewModel.gateUiState.value)
        val restored = AppLockViewModel(SavedStateHandle(handle.keys().associateWith { handle.get<Any?>(it) }))
        assertEquals(AppLockGateUiState(), restored.gateUiState.value)
    }

    @Test
    fun savedStateHandle_handlesUnknownEnumValuesGracefully() {
        val handle =
            SavedStateHandle(
                mapOf(
                    AppLockViewModel.KEY_ACTIVE_PIN_PURPOSE to "UNKNOWN_PURPOSE",
                    AppLockViewModel.KEY_FEEDBACK_MESSAGE to "Restored message",
                    AppLockViewModel.KEY_FEEDBACK_SEVERITY to "UNKNOWN_SEVERITY",
                ),
            )
        val viewModel = AppLockViewModel(handle)

        assertNull(viewModel.routeUiState.value.activePinPurpose)
        assertEquals(
            AppLockFeedback("Restored message", AppLockFeedbackSeverity.INFO),
            viewModel.routeUiState.value.feedback,
        )
    }
}
