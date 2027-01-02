package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class PassbookViewModelVaultIsolationTest {
    private val testDispatcher = UnconfinedTestDispatcher()
    private val istZone = ZoneId.of("Asia/Kolkata")
    private lateinit var database: PrivateSmsDatabase

    private fun istEpoch(
        year: Int,
        month: Int,
        day: Int,
    ): Long =
        LocalDate
            .of(year, month, day)
            .atTime(10, 0)
            .atZone(istZone)
            .toInstant()
            .toEpochMilli()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        database.close()
        Dispatchers.resetMain()
    }

    @Test
    fun cardBillDueMapExcludesPreRegisteredVaultRemindersAndFailsClosedOnMalformedJson() =
        runTest {
            val now = istEpoch(2026, 3, 10)
            val preRegStore = VaultPreRegisteredContactsStore(database.appMetadataDao())
            preRegStore.registerContact(rawAddress = "+15550107788", nowMillis = now)
            seedCardBillReminders(now)

            val viewModel =
                PassbookViewModel(
                    initialReferenceTimeMillis = now,
                    engine = PassbookLedgerEngine(),
                    repository = null,
                    financeAuthSessionManager = FinanceAuthSessionManager(),
                    defaultDispatcher = testDispatcher,
                    ioDispatcher = testDispatcher,
                    localMetadataStore = InMemoryPassbookLocalMetadataStore(),
                    reminderScheduleDao = database.reminderScheduleDao(),
                    vaultMembershipResolver = VaultMembershipResolver(database.vaultTrashDao(), preRegStore),
                )
            viewModel.ingestMessages(sampleCardSpendMessages(), referenceTimeMillis = now)

            val stateWithPublicOnly =
                withTimeout(5_000L) {
                    viewModel.uiState.first { it.cardBillDueByAccountId.isNotEmpty() }
                }
            assertEquals(
                listOf("rem_public_icici_cc"),
                stateWithPublicOnly.cardBillDueByAccountId.values.map { it.reminderId },
            )

            // Malformed JSON must fail closed to an empty cardBillDueByAccountId map
            database.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS,
                    metadataValue = "broken-json",
                    createdAtEpochMillis = now + 1L,
                    updatedAtEpochMillis = now + 1L,
                ),
            )
            val failClosedState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { it.cardBillDueByAccountId.isEmpty() }
                }
            assertEquals(emptyMap<String, CardBillDueSummary>(), failClosedState.cardBillDueByAccountId)
        }

    @Test
    fun expiredFinanceSessionReportsLockedAndBlocksProtectedMutationsWithoutTimerTick() =
        runTest {
            var nowMillis = istEpoch(2026, 3, 10)
            val timeoutMillis = FinanceAuthSessionManager.DEFAULT_INACTIVITY_TIMEOUT_MILLIS
            val financeAuth =
                FinanceAuthSessionManager(
                    clockMillis = { nowMillis },
                    inactivityTimeoutMillis = timeoutMillis,
                    pbkdf2Iterations = 10_000,
                ).apply {
                    configureFinancePin("2468".toCharArray())
                    setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
                }

            val activeViewModel =
                PassbookViewModel(
                    initialReferenceTimeMillis = nowMillis,
                    engine = PassbookLedgerEngine(),
                    repository = null,
                    financeAuthSessionManager = financeAuth,
                    defaultDispatcher = testDispatcher,
                    ioDispatcher = testDispatcher,
                    localMetadataStore = InMemoryPassbookLocalMetadataStore(),
                )
            assertFalse(activeViewModel.uiState.value.isFinanceLocked)

            // Expire session without invoking checkAutoLockOnTimeout() or any UI timer.
            nowMillis += timeoutMillis

            // Protected mutations on an already-mounted ViewModel must fail closed immediately.
            activeViewModel.openExportCsvDialog()
            assertFalse(activeViewModel.uiState.value.showExportCsvDialog)

            activeViewModel.setFinanceLockEnabled(enabled = false)
            assertTrue(financeAuth.isFinanceLockEnabled.value)
            assertFalse(financeAuth.isFinanceUnlocked.value)

            // A freshly created ViewModel also observes the expired session as locked immediately.
            val freshViewModel =
                PassbookViewModel(
                    initialReferenceTimeMillis = nowMillis,
                    engine = PassbookLedgerEngine(),
                    repository = null,
                    financeAuthSessionManager = financeAuth,
                    defaultDispatcher = testDispatcher,
                    ioDispatcher = testDispatcher,
                    localMetadataStore = InMemoryPassbookLocalMetadataStore(),
                )
            assertTrue(freshViewModel.uiState.value.isFinanceLocked)
        }

    private suspend fun seedCardBillReminders(now: Long) {
        database.reminderScheduleDao().upsertReminders(
            listOf(
                ReminderEntity(
                    reminderId = "rem_vault_hdfc_cc",
                    reminderType = ReminderType.BILL.name,
                    title = "HDFC RuPay Credit Card Bill XX9012 Min Due Rs. 500",
                    providerName = "HDFC Bank",
                    eventEpochMillis = istEpoch(2026, 3, 20),
                    amountPaise = 12_000_00L,
                    referenceCode = "Card XX9012",
                    status = ReminderStatus.ACTIVE.name,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                    conversationSender = "+1 (555) 010-7788",
                ),
                ReminderEntity(
                    reminderId = "rem_public_icici_cc",
                    reminderType = ReminderType.BILL.name,
                    title = "ICICI Credit Card Bill XX4321 Min Due Rs. 800",
                    providerName = "ICICI Bank",
                    eventEpochMillis = istEpoch(2026, 3, 22),
                    amountPaise = 8_500_00L,
                    referenceCode = "Card XX4321",
                    status = ReminderStatus.ACTIVE.name,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                    conversationSender = "AX-ICICIB",
                ),
            ),
        )
    }

    private fun sampleCardSpendMessages(): List<PassbookSmsRecord> =
        listOf(
            PassbookSmsRecord(
                smsId = "s_hdfc_1",
                senderAddress = "AX-HDFCBK",
                body =
                    "INR 1,200.00 spent on HDFC RuPay Credit Card XX9012 via UPI at Swiggy on 05-03-2026. " +
                        "Avl Credit Limit INR 98,800.00",
                timestampEpochMillis = istEpoch(2026, 3, 5),
            ),
            PassbookSmsRecord(
                smsId = "s_icici_1",
                senderAddress = "AX-ICICIB",
                body =
                    "INR 900.00 spent on ICICI Credit Card XX4321 via UPI at Zomato on 06-03-2026. " +
                        "Avl Credit Limit INR 79,100.00",
                timestampEpochMillis = istEpoch(2026, 3, 6),
            ),
        )
}
