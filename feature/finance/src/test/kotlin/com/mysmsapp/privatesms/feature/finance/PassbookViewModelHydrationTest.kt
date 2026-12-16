package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.FinancePinKeyPolicy
import com.mysmsapp.privatesms.core.security.FinancePinRecord
import com.mysmsapp.privatesms.core.security.FinancePinStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
class PassbookViewModelHydrationTest {
    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `PassbookViewModel stays fail-closed while FinanceAuthSessionManager is hydrating`() =
        runBlocking {
            val readStarted = CountDownLatch(1)
            val allowRead = CountDownLatch(1)
            val gatedStore =
                object : FinancePinStore {
                    override val policy: FinancePinKeyPolicy = FinancePinKeyPolicy()

                    override fun read(): FinancePinRecord {
                        readStarted.countDown()
                        allowRead.await(5, TimeUnit.SECONDS)
                        return FinancePinRecord(financeLockEnabled = false)
                    }

                    override fun write(record: FinancePinRecord) = Unit

                    override fun clear() = Unit
                }
            val executor = Executors.newSingleThreadExecutor()
            try {
                val financeAuth =
                    FinanceAuthSessionManager(
                        pinStore = gatedStore,
                        pbkdf2Iterations = 10_000,
                        ioDispatcher = executor.asCoroutineDispatcher(),
                    )
                assertTrue(readStarted.await(5, TimeUnit.SECONDS))
                assertFalse(financeAuth.isAuthStateHydrated.value)

                val viewModel = PassbookViewModel(financeAuthSessionManager = financeAuth)
                // Fail-closed until hydration completes, even when persisted financeLockEnabled is false
                assertTrue(viewModel.uiState.value.isFinanceLocked)

                allowRead.countDown()
                financeAuth.awaitHydration()

                assertTrue(financeAuth.isAuthStateHydrated.value)
                assertFalse(viewModel.uiState.value.isFinanceLockEnabled)
                assertFalse(viewModel.uiState.value.isFinanceLocked)
            } finally {
                allowRead.countDown()
                executor.shutdownNow()
            }
        }
}
