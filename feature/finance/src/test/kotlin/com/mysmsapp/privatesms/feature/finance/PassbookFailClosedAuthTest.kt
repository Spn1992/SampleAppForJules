package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.FinancePinKeyPolicy
import com.mysmsapp.privatesms.core.security.FinancePinRecord
import com.mysmsapp.privatesms.core.security.FinancePinStore
import com.mysmsapp.privatesms.core.security.InMemoryFinancePinStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.security.GeneralSecurityException

@OptIn(ExperimentalCoroutinesApi::class)
class PassbookFailClosedAuthTest {
    private val testDispatcher = StandardTestDispatcher()

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `PassbookViewModel fails closed when FinancePinStore read throws and unlocks on biometric recovery`() =
        runTest(testDispatcher) {
            val failingStore =
                object : FinancePinStore {
                    override val policy: FinancePinKeyPolicy = FinancePinKeyPolicy()

                    override fun read(): FinancePinRecord = throw GeneralSecurityException("Simulated Keystore read failure")

                    override fun write(record: FinancePinRecord) = Unit

                    override fun clear() = Unit
                }
            val authSession =
                FinanceAuthSessionManager(
                    pinStore = failingStore,
                    pbkdf2Iterations = 10_000,
                )
            val viewModel =
                PassbookViewModel(
                    financeAuthSessionManager = authSession,
                    defaultDispatcher = testDispatcher,
                    ioDispatcher = testDispatcher,
                )

            // Immediately locked in initial state and after collector settles
            assertTrue(viewModel.uiState.value.isFinanceLockEnabled)
            assertTrue(viewModel.uiState.value.isFinanceLocked)
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.isFinanceLockEnabled)
            assertTrue(viewModel.uiState.value.isFinanceLocked)

            // Biometric/device-credential recovery unlocks Passbook
            authSession.unlockWithBiometricSuccess()
            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.isFinanceLocked)

            // Re-locking returns Passbook to locked state
            authSession.lockSession()
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.isFinanceLocked)
        }

    @Test
    fun `PassbookViewModel fails closed when FinancePinRecord has corrupted Base64`() =
        runTest(testDispatcher) {
            val corruptedStore =
                InMemoryFinancePinStore().apply {
                    write(
                        FinancePinRecord(
                            financeLockEnabled = false,
                            saltBase64 = "corrupted***",
                            pinHashBase64 = "corrupted***",
                        ),
                    )
                }
            val authSession =
                FinanceAuthSessionManager(
                    pinStore = corruptedStore,
                    pbkdf2Iterations = 10_000,
                )
            val viewModel =
                PassbookViewModel(
                    financeAuthSessionManager = authSession,
                    defaultDispatcher = testDispatcher,
                    ioDispatcher = testDispatcher,
                )
            advanceUntilIdle()

            assertTrue(authSession.hasPinStorageReadError.value)
            assertTrue(viewModel.uiState.value.isFinanceLockEnabled)
            assertTrue(viewModel.uiState.value.isFinanceLocked)
        }
}
