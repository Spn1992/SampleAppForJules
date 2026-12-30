package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.TransactionReconciliationStatus
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.InMemoryFinancePinStore
import com.mysmsapp.privatesms.core.security.PassbookReceiptVaultCrypto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import java.time.ZoneId
import javax.crypto.KeyGenerator

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1163PassbookFinanceLockGuardTest {
    private val viewModelTeardown = PassbookViewModelTeardownTracker()
    private val testDispatcher = StandardTestDispatcher()
    private val referenceMillis =
        LocalDate
            .of(2026, 4, 15)
            .atTime(12, 0)
            .atZone(ZoneId.of("Asia/Kolkata"))
            .toInstant()
            .toEpochMilli()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var tempFilesDir: File
    private lateinit var vaultCrypto: PassbookReceiptVaultCrypto
    private lateinit var receiptRepository: PassbookReceiptAttachmentRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        tempFilesDir = Files.createTempDirectory("wave_n1163_finance_lock_test").toFile()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        vaultCrypto = PassbookReceiptVaultCrypto.createForTest(tempFilesDir, key)
        receiptRepository =
            PassbookReceiptAttachmentRepository(
                context = context,
                dao = db.passbookReceiptAttachmentDao(),
                vaultCrypto = vaultCrypto,
                ioDispatcher = testDispatcher,
            )
    }

    @After
    fun tearDown() {
        viewModelTeardown.cancelAndJoinAll { testDispatcher.scheduler.advanceUntilIdle() }
        Dispatchers.resetMain()
        if (db.isOpen) db.close()
        tempFilesDir.deleteRecursively()
    }

    private fun createLockedHarness(): LockedPassbookHarness {
        val authManager =
            FinanceAuthSessionManager(
                pinStore = InMemoryFinancePinStore(),
                pbkdf2Iterations = 10_000,
            ).apply {
                configureFinancePin("1234".toCharArray())
                setFinanceLockEnabled(true)
                lockSession()
            }
        val customCategoryStore = InMemoryPassbookCustomCategoryStore()
        val categoryOverrideStore = InMemoryPassbookCategoryOverrideStore()
        val budgetStore = InMemoryPassbookBudgetStore()
        val localMetadataStore = InMemoryPassbookLocalMetadataStore()
        val vm =
            PassbookViewModel(
                initialReferenceTimeMillis = referenceMillis,
                financeAuthSessionManager = authManager,
                defaultDispatcher = testDispatcher,
                ioDispatcher = testDispatcher,
                categoryOverrideStore = categoryOverrideStore,
                customCategoryStore = customCategoryStore,
                budgetStore = budgetStore,
                localMetadataStore = localMetadataStore,
                receiptAttachmentRepository = receiptRepository,
            ).also(viewModelTeardown::track)
        return LockedPassbookHarness(
            authManager = authManager,
            vm = vm,
            customCategoryStore = customCategoryStore,
            categoryOverrideStore = categoryOverrideStore,
            budgetStore = budgetStore,
            localMetadataStore = localMetadataStore,
        )
    }

    @Test
    fun `category and category group mutators reject while locked and persist when unlocked`() =
        runTest(testDispatcher) {
            val h = createLockedHarness()
            val seededGroup = (h.customCategoryStore.addCategoryGroup("Seeded Group") as PassbookCategoryGroupSaveResult.Saved).group
            val seededCat =
                (
                    h.customCategoryStore.addCustomCategory(
                        "Seeded Cat",
                        seededGroup.id,
                    ) as PassbookCustomCategoryCreateResult.Created
                ).category
            h.categoryOverrideStore.setCategoryKeyOverride("txn_cat_1", seededCat.key)
            val catScope = PassbookMonthlyBudgetEntity.categoryScopeKey(seededCat.key.rawKey)
            h.budgetStore.setBudget(catScope, PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH, 50_000L)
            advanceUntilIdle()
            assertTrue(h.vm.uiState.value.isFinanceLocked)

            assertTrue(h.vm.addCategoryGroup("Locked Group") is PassbookCategoryGroupSaveResult.Invalid)
            assertTrue(h.vm.renameCategoryGroup(seededGroup.id, "Renamed While Locked") is PassbookCategoryGroupSaveResult.Invalid)
            assertFalse(h.vm.deleteCategoryGroup(seededGroup.id))
            assertTrue(h.vm.addCustomCategory("Locked Cat 1") is PassbookCustomCategoryCreateResult.Invalid)
            assertTrue(h.vm.addCustomCategory("Locked Cat 2", seededGroup.id) is PassbookCustomCategoryCreateResult.Invalid)
            h.vm.deleteCustomCategory(seededCat.id)

            assertEquals(listOf(seededGroup), h.customCategoryStore.customCategoryGroups.value)
            assertEquals(listOf(seededCat), h.customCategoryStore.customCategories.value)
            assertEquals(seededCat.key, h.categoryOverrideStore.keyOverrides.value["txn_cat_1"])
            assertTrue(
                h.budgetStore.budgets.value
                    .any { it.scopeKey == catScope },
            )

            h.authManager.unlockWithBiometricSuccess()
            advanceUntilIdle()
            assertFalse(h.vm.uiState.value.isFinanceLocked)

            val addedGroup = (h.vm.addCategoryGroup("Unlocked Group") as PassbookCategoryGroupSaveResult.Saved).group
            assertTrue(h.vm.renameCategoryGroup(addedGroup.id, "Renamed Group") is PassbookCategoryGroupSaveResult.Saved)
            assertTrue(h.vm.addCustomCategory("Unlocked Cat 1") is PassbookCustomCategoryCreateResult.Created)
            assertTrue(h.vm.addCustomCategory("Unlocked Cat 2", addedGroup.id) is PassbookCustomCategoryCreateResult.Created)
            h.vm.deleteCustomCategory(seededCat.id)
            assertTrue(h.vm.deleteCategoryGroup(addedGroup.id))

            assertFalse(
                h.customCategoryStore.customCategories.value
                    .any { it.id == seededCat.id },
            )
            assertNull(h.categoryOverrideStore.keyOverrides.value["txn_cat_1"])
            assertFalse(
                h.budgetStore.budgets.value
                    .any { it.scopeKey == catScope },
            )
            assertFalse(
                h.customCategoryStore.customCategoryGroups.value
                    .any { it.id == addedGroup.id },
            )
        }

    @Test
    fun `budget mutators reject while locked and persist when unlocked`() =
        runTest(testDispatcher) {
            val h = createLockedHarness()
            val travelKey = PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL)
            val travelScope = PassbookMonthlyBudgetEntity.categoryScopeKey(travelKey.rawKey)
            val overallScope = PassbookMonthlyBudgetEntity.SCOPE_OVERALL
            val recurringYm = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH
            h.budgetStore.setBudget(overallScope, recurringYm, 200_000L)
            h.budgetStore.setBudget(travelScope, recurringYm, 80_000L)
            val initialAlertsEnabled = h.budgetStore.budgetAlertNotificationsEnabled.value
            advanceUntilIdle()
            assertTrue(h.vm.uiState.value.isFinanceLocked)

            exerciseBudgetMutators(h.vm, overallScope, travelKey, recurringYm, !initialAlertsEnabled, clearAfter = true)
            assertBudgetLimits(h.budgetStore, overallScope to 200_000L, travelScope to 80_000L)
            assertNull(h.budgetStore.warningThresholdsByScope.value[overallScope])
            assertNull(
                h.budgetStore.budgets.value
                    .first { it.scopeKey == overallScope }
                    .dismissedAlertLevel,
            )
            assertTrue(
                h.vm.uiState.value.filteredDismissedBudgetAlerts
                    .isEmpty(),
            )
            assertEquals(initialAlertsEnabled, h.budgetStore.budgetAlertNotificationsEnabled.value)

            h.authManager.unlockWithBiometricSuccess()
            advanceUntilIdle()

            exerciseBudgetMutators(h.vm, overallScope, travelKey, recurringYm, !initialAlertsEnabled, clearAfter = false)
            assertBudgetLimits(h.budgetStore, overallScope to 350_000L, travelScope to 120_000L)
            assertEquals(75, h.budgetStore.warningThresholdsByScope.value[overallScope])
            assertEquals(
                BudgetAlertLevel.WARNING_80,
                h.budgetStore.budgets.value
                    .first { it.scopeKey == overallScope }
                    .dismissedAlertLevel,
            )
            assertEquals(!initialAlertsEnabled, h.budgetStore.budgetAlertNotificationsEnabled.value)

            h.vm.clearBudgetForScope(overallScope, monthOnly = false)
            h.vm.clearBudgetForCategoryKey(travelKey, monthOnly = false)
            assertTrue(
                h.budgetStore.budgets.value
                    .isEmpty(),
            )
        }

    @Test
    fun `manual cash and annotation mutators reject while locked and persist when unlocked`() =
        runTest(testDispatcher) {
            val h = createLockedHarness()
            val seededCash = sampleCash("cash_locked_seed", "Seed Cafe", 250_00L, referenceMillis - 3_600_000L)
            h.localMetadataStore.upsertManualCashExpense(seededCash)
            val receiptFile = attachSampleReceipt(receiptRepository, vaultCrypto, seededCash.id, referenceMillis)
            advanceUntilIdle()
            assertTrue(h.vm.uiState.value.isFinanceLocked)

            val newCash1 = sampleCash("cash_new_1", "Cab", 100_00L, referenceMillis)
            val newCash2 = sampleCash("cash_new_2", "Tea", 50_00L, referenceMillis)
            exerciseCashAndNoteMutators(h.vm, newCash1, newCash2, seededCash.id, "LockedNote")
            advanceUntilIdle()

            assertEquals(
                listOf(seededCash.id),
                h.localMetadataStore.manualCashExpenses.value
                    .map { it.id },
            )
            assertTrue(receiptFile.isFile)
            assertFalse(receiptRepository.observeAllGroupedByTransaction().first()[seededCash.id].isNullOrEmpty())
            assertNull(h.localMetadataStore.annotations.value["txn_note_1"])

            h.authManager.unlockWithBiometricSuccess()
            advanceUntilIdle()

            exerciseCashAndNoteMutators(h.vm, newCash1, newCash2, seededCash.id, "UnlockedNote")
            advanceUntilIdle()

            val remainingIds =
                h.localMetadataStore.manualCashExpenses.value
                    .map { it.id }
                    .toSet()
            assertTrue(newCash1.id in remainingIds && newCash2.id in remainingIds && seededCash.id !in remainingIds)
            assertFalse(receiptFile.exists())
            assertTrue(receiptRepository.observeAllGroupedByTransaction().first()[seededCash.id].isNullOrEmpty())
            assertEquals(
                "UnlockedNote",
                h.localMetadataStore.annotations.value["txn_note_1"]
                    ?.note,
            )
        }

    @Test
    fun `undoBulkAction blocks all branches while locked and restores when unlocked`() =
        runTest(testDispatcher) {
            val h = createLockedHarness()
            val travelKey = PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL)
            val diningKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
            h.categoryOverrideStore.setCategoryKeyOverride("txn_u1", diningKey)
            h.localMetadataStore.setAnnotation("txn_u2", note = "Current", tags = listOf("now"))
            h.localMetadataStore.batchSetReconciliationStatus(
                transactionIds = setOf("txn_u3"),
                status = TransactionReconciliationStatus.CLEARED,
                reconciledAtEpochMillis = referenceMillis,
            )
            val restoredCash = sampleCash("cash_merged_undo", "Merged Cash", 300_00L, referenceMillis)
            val actions = buildAllUndoActions(travelKey, restoredCash)
            advanceUntilIdle()
            assertTrue(h.vm.uiState.value.isFinanceLocked)

            actions.forEach(h.vm::undoBulkAction)
            assertEquals(diningKey, h.categoryOverrideStore.keyOverrides.value["txn_u1"])
            assertEquals(
                "Current",
                h.localMetadataStore.annotations.value["txn_u2"]
                    ?.note,
            )
            assertEquals(
                TransactionReconciliationStatus.CLEARED,
                h.localMetadataStore.annotations.value["txn_u3"]
                    ?.reconciliationStatus,
            )
            assertFalse(
                h.localMetadataStore.manualCashExpenses.value
                    .any { it.id == restoredCash.id },
            )

            h.authManager.unlockWithBiometricSuccess()
            advanceUntilIdle()

            actions.forEach(h.vm::undoBulkAction)
            assertEquals(travelKey, h.categoryOverrideStore.keyOverrides.value["txn_u1"])
            assertEquals(
                "Prior",
                h.localMetadataStore.annotations.value["txn_u2"]
                    ?.note,
            )
            val reconStatus =
                h.localMetadataStore.annotations.value["txn_u3"]
                    ?.reconciliationStatus
            assertEquals(TransactionReconciliationStatus.UNCLEARED, reconStatus ?: TransactionReconciliationStatus.UNCLEARED)
            assertNotNull(
                h.localMetadataStore.manualCashExpenses.value
                    .firstOrNull { it.id == restoredCash.id },
            )
        }
}

private data class LockedPassbookHarness(
    val authManager: FinanceAuthSessionManager,
    val vm: PassbookViewModel,
    val customCategoryStore: InMemoryPassbookCustomCategoryStore,
    val categoryOverrideStore: InMemoryPassbookCategoryOverrideStore,
    val budgetStore: InMemoryPassbookBudgetStore,
    val localMetadataStore: InMemoryPassbookLocalMetadataStore,
)

@Suppress("LongParameterList")
private fun exerciseBudgetMutators(
    vm: PassbookViewModel,
    overallScope: String,
    travelKey: PassbookCategoryKey,
    recurringYm: String,
    nextAlertsEnabled: Boolean,
    clearAfter: Boolean,
) {
    vm.setBudgetForScope(overallScope, 350_000L, monthOnly = false)
    vm.setBudgetForCategoryKey(travelKey, 120_000L, monthOnly = false)
    vm.setBudgetWarningThresholdPercent(overallScope, 75)
    vm.dismissBudgetAlert(overallScope, recurringYm, BudgetAlertLevel.WARNING_80)
    vm.toggleAccountFilter("acct_1")
    vm.dismissBudgetAlert(overallScope, recurringYm, BudgetAlertLevel.EXCEEDED_100)
    vm.toggleAccountFilter("acct_1")
    vm.setBudgetAlertNotificationsEnabled(nextAlertsEnabled)
    if (clearAfter) {
        vm.clearBudgetForScope(overallScope, monthOnly = false)
        vm.clearBudgetForCategoryKey(travelKey, monthOnly = false)
    }
}

private fun assertBudgetLimits(
    budgetStore: InMemoryPassbookBudgetStore,
    vararg expected: Pair<String, Long>,
) {
    expected.forEach { (scopeKey, limitPaise) ->
        assertEquals(
            limitPaise,
            budgetStore.budgets.value
                .first { it.scopeKey == scopeKey }
                .limitPaise,
        )
    }
}

private fun sampleCash(
    id: String,
    merchant: String,
    amountPaise: Long,
    occurredAtEpochMillis: Long,
): ManualCashExpense =
    ManualCashExpense(
        id = id,
        merchantName = merchant,
        amountPaise = amountPaise,
        occurredAtEpochMillis = occurredAtEpochMillis,
    )

private suspend fun attachSampleReceipt(
    receiptRepository: PassbookReceiptAttachmentRepository,
    vaultCrypto: PassbookReceiptVaultCrypto,
    transactionId: String,
    nowEpochMillis: Long,
): File {
    val pdfBytes = "%PDF-1.4\nlocked-receipt\n%%EOF".encodeToByteArray()
    val result =
        receiptRepository.attachFromStream(
            transactionId = transactionId,
            displayName = "seed.pdf",
            mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
            openInputStream = { ByteArrayInputStream(pdfBytes) },
            nowEpochMillis = nowEpochMillis,
        ) as PassbookReceiptAttachResult.Success
    return vaultCrypto.resolveSafeReceiptFile(result.attachment.relativeFilePath)
}

private fun exerciseCashAndNoteMutators(
    vm: PassbookViewModel,
    newCash1: ManualCashExpense,
    newCash2: ManualCashExpense,
    deleteId: String,
    note: String,
) {
    vm.upsertManualCashExpense(newCash1)
    vm.upsertManualCashExpenseWithCategoryKey(newCash2, PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL))
    vm.setTransactionAnnotation("txn_note_1", note = note, tags = listOf("tag"))
    vm.deleteManualCashExpense(deleteId)
}

private fun buildAllUndoActions(
    travelKey: PassbookCategoryKey,
    restoredCash: ManualCashExpense,
): List<PassbookBulkUndoAction> =
    listOf(
        PassbookBulkUndoAction.CategoryOverrides(mapOf("txn_u1" to travelKey)),
        PassbookBulkUndoAction.Annotations(mapOf("txn_u2" to TransactionAnnotation("txn_u2", note = "Prior"))),
        PassbookBulkUndoAction.ReconciliationStatus(mapOf("txn_u3" to TransactionAnnotation("txn_u3"))),
        PassbookBulkUndoAction.Merged("txn_kept", restoredCash.id, restoredCash, null, null, null, null),
    )
