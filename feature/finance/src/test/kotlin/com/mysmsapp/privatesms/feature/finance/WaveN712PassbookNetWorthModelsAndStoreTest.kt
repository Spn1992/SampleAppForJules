package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.PassbookManualAccountEntity
import com.mysmsapp.privatesms.core.database.PassbookNetWorthDao
import com.mysmsapp.privatesms.core.database.PassbookNetWorthSnapshotEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN712PassbookNetWorthModelsAndStoreTest {
    private val viewModelTeardown = PassbookViewModelTeardownTracker()

    @Test
    fun `computeNetWorthSummary merges liquid balances, card dues, and visible manual accounts`() {
        val liquidSummary = sampleLiquidPositionSummary()
        val manualAccounts = sampleManualAccounts()

        val summary = computeNetWorthSummary(liquidSummary, manualAccounts)

        assertEquals(20_000_000L, summary.liquidAssetsPaise)
        assertEquals(50_000_000L, summary.manualAssetsPaise)
        assertEquals(70_000_000L, summary.totalAssetsPaise)
        assertEquals(1_500_000L, summary.cardDuesPaise)
        assertEquals(30_000_000L, summary.manualLiabilitiesPaise)
        assertEquals(31_500_000L, summary.totalLiabilitiesPaise)
        assertEquals(18_500_000L, summary.netLiquidPositionPaise)
        assertEquals(38_500_000L, summary.totalNetWorthPaise)
        assertEquals(1, summary.visibleManualAssetCount)
        assertEquals(1, summary.visibleManualLiabilityCount)
        assertTrue(summary.hasAnyData)
    }

    @Test
    fun `computeNetWorthTrendSummary returns six ordered months with deltas and overlays current month`() {
        val historical =
            listOf("2026-07", "2026-08", "2026-09", "2026-10", "2026-11").mapIndexed { idx, month ->
                val netWorth = (idx + 1) * 10_000_000L
                PassbookNetWorthSnapshot(
                    snapshotId = netWorthSnapshotIdForMonth(month),
                    monthKey = month,
                    liquidAssetsPaise = netWorth,
                    manualAssetsPaise = 0L,
                    cardDuesPaise = 0L,
                    manualLiabilitiesPaise = 0L,
                    netWorthPaise = netWorth,
                    capturedAtEpochMillis = 1_000L + idx,
                )
            }
        val currentSummary =
            PassbookNetWorthSummary.EMPTY.copy(
                liquidAssetsPaise = 20_000_000L,
                hasLiquidBalance = true,
                manualAssetsPaise = 45_000_000L,
                totalAssetsPaise = 65_000_000L,
                totalNetWorthPaise = 65_000_000L,
                visibleManualAssetCount = 1,
            )
        val dec2026Millis = utcEpochMillis(2026, 12, 15)

        val trend =
            computeNetWorthTrendSummary(
                snapshots = historical,
                currentSummary = currentSummary,
                referenceTimeMillis = dec2026Millis,
                maxMonths = 6,
                zoneId = ZoneOffset.UTC,
            )

        assertEquals(6, trend.points.size)
        assertEquals(
            listOf("2026-07", "2026-08", "2026-09", "2026-10", "2026-11", "2026-12"),
            trend.points.map { it.monthKey },
        )
        assertNull(trend.points.first().deltaFromPreviousPaise)
        assertEquals(10_000_000L, trend.points[1].deltaFromPreviousPaise)
        assertEquals(15_000_000L, trend.points.last().deltaFromPreviousPaise)
        assertTrue(trend.points.last().isCurrentMonth)
        assertEquals(65_000_000L, trend.maxAbsNetWorthPaise)
    }

    @Test
    fun `formatNetWorthMonthLabel reflects non-US locales and falls back to raw invalid keys`() {
        val expectedUs = YearMonth.of(2026, 5).format(DateTimeFormatter.ofPattern("MMM yyyy", Locale.US))
        val expectedFrench = YearMonth.of(2026, 5).format(DateTimeFormatter.ofPattern("MMM yyyy", Locale.FRENCH))
        val expectedGerman = YearMonth.of(2026, 12).format(DateTimeFormatter.ofPattern("MMM yyyy", Locale.GERMAN))

        assertEquals(expectedUs, formatNetWorthMonthLabel("2026-05", Locale.US))
        assertEquals(expectedFrench, formatNetWorthMonthLabel("2026-05", Locale.FRENCH))
        assertEquals(expectedGerman, formatNetWorthMonthLabel("2026-12", Locale.GERMAN))
        assertNotEquals(expectedUs, expectedFrench)

        val previousDefault = Locale.getDefault()
        try {
            Locale.setDefault(Locale.FRENCH)
            assertEquals(expectedFrench, formatNetWorthMonthLabel("2026-05"))
            Locale.setDefault(Locale.GERMAN)
            assertEquals(expectedGerman, formatNetWorthMonthLabel("2026-12"))
        } finally {
            Locale.setDefault(previousDefault)
        }

        assertEquals("not-a-month", formatNetWorthMonthLabel("not-a-month", Locale.FRENCH))
        assertEquals("", formatNetWorthMonthLabel("", Locale.GERMAN))
    }

    @Test
    fun `computeNetWorthTrendSummary formats month labels for non-US locales and preserves invalid snapshot keys`() {
        val snapshots =
            listOf(
                PassbookNetWorthSnapshot(
                    snapshotId = netWorthSnapshotIdForMonth("2026-05"),
                    monthKey = "2026-05",
                    liquidAssetsPaise = 10_000_000L,
                    manualAssetsPaise = 0L,
                    cardDuesPaise = 0L,
                    manualLiabilitiesPaise = 0L,
                    netWorthPaise = 10_000_000L,
                    capturedAtEpochMillis = 1_000L,
                ),
                PassbookNetWorthSnapshot(
                    snapshotId = netWorthSnapshotIdForMonth("invalid-key"),
                    monthKey = "invalid-key",
                    liquidAssetsPaise = 15_000_000L,
                    manualAssetsPaise = 0L,
                    cardDuesPaise = 0L,
                    manualLiabilitiesPaise = 0L,
                    netWorthPaise = 15_000_000L,
                    capturedAtEpochMillis = 2_000L,
                ),
            )
        val currentSummary =
            PassbookNetWorthSummary.EMPTY.copy(
                liquidAssetsPaise = 20_000_000L,
                hasLiquidBalance = true,
                totalAssetsPaise = 20_000_000L,
                totalNetWorthPaise = 20_000_000L,
            )

        val trend =
            computeNetWorthTrendSummary(
                snapshots = snapshots,
                currentSummary = currentSummary,
                referenceTimeMillis = utcEpochMillis(2026, 12, 15),
                maxMonths = 6,
                zoneId = ZoneOffset.UTC,
                locale = Locale.GERMAN,
            )

        val labelsByKey = trend.points.associate { it.monthKey to it.monthLabel }
        assertEquals(
            YearMonth.of(2026, 5).format(DateTimeFormatter.ofPattern("MMM yyyy", Locale.GERMAN)),
            labelsByKey["2026-05"],
        )
        assertEquals(
            YearMonth.of(2026, 12).format(DateTimeFormatter.ofPattern("MMM yyyy", Locale.GERMAN)),
            labelsByKey["2026-12"],
        )
        assertEquals("invalid-key", labelsByKey["invalid-key"])
    }

    @Test
    fun `RoomPassbookNetWorthStore persists CRUD and snapshots and clears state on erasure`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val dao = db.passbookNetWorthDao()
                val store = RoomPassbookNetWorthStore(dao = dao, ioDispatcher = Dispatchers.Unconfined)

                val created =
                    requireNotNull(
                        store.createManualAccount(
                            name = "Nifty 50 Index Fund",
                            side = PassbookManualAccountSide.ASSET,
                            category = PassbookManualAccountCategory.MUTUAL_FUNDS,
                            currentBalancePaise = 25_000_000L,
                            note = "Direct growth",
                        ),
                    )
                store.awaitPendingWrites()
                assertEquals(1, dao.getAllManualAccountsSnapshot().size)

                assertTrue(
                    store.updateManualAccount(
                        accountId = created.accountId,
                        name = "Nifty 50 Direct",
                        side = PassbookManualAccountSide.ASSET,
                        category = PassbookManualAccountCategory.MUTUAL_FUNDS,
                        currentBalancePaise = 30_000_000L,
                        note = "Updated NAV",
                    ),
                )
                assertTrue(store.setManualAccountHidden(created.accountId, hidden = true))
                assertTrue(store.restoreAllHiddenManualAccounts())

                assertNotNull(
                    store.recordMonthlySnapshot(
                        monthKey = "2026-12",
                        liquidAssetsPaise = 5_000_000L,
                        manualAssetsPaise = 30_000_000L,
                        cardDuesPaise = 1_000_000L,
                        manualLiabilitiesPaise = 0L,
                        capturedAtEpochMillis = 1_797_000_000_000L,
                    ),
                )
                store.awaitPendingWrites()
                assertEquals(34_000_000L, dao.getAllSnapshotsSnapshot().single().netWorthPaise)

                db.clearAllTables()
                DatabaseDataErasureNotifier.notifyAllAppDataErased()

                assertTrue(store.manualAccounts.value.isEmpty())
                assertTrue(store.snapshots.value.isEmpty())
                assertTrue(dao.getAllManualAccountsSnapshot().isEmpty())
                assertTrue(dao.getAllSnapshotsSnapshot().isEmpty())
            } finally {
                db.close()
            }
        }

    @Test
    fun `PassbookViewModel upserts current month snapshot when manual accounts change and blocks when locked`() {
        val netWorthStore = InMemoryPassbookNetWorthStore()
        val authSession = FinanceAuthSessionManager(pbkdf2Iterations = 10_000)
        val viewModel =
            PassbookViewModel(
                initialReferenceTimeMillis = utcEpochMillis(2026, 12, 18),
                financeAuthSessionManager = authSession,
                netWorthStore = netWorthStore,
            )

        val created =
            viewModel.createManualAccount(
                name = "PPF Account",
                side = PassbookManualAccountSide.ASSET,
                category = PassbookManualAccountCategory.EPF_PPF,
                currentBalancePaise = 40_000_000L,
            )
        assertNotNull(created)
        assertEquals(40_000_000L, viewModel.uiState.value.netWorthSummary.totalNetWorthPaise)
        assertEquals(1, netWorthStore.snapshots.value.size)
        assertEquals(
            40_000_000L,
            netWorthStore.snapshots.value
                .single()
                .netWorthPaise,
        )

        val loan =
            viewModel.createManualAccount(
                name = "Car Loan",
                side = PassbookManualAccountSide.LIABILITY,
                category = PassbookManualAccountCategory.CAR_LOAN,
                currentBalancePaise = 15_000_000L,
            )
        assertNotNull(loan)
        assertEquals(25_000_000L, viewModel.uiState.value.netWorthSummary.totalNetWorthPaise)
        assertEquals(1, netWorthStore.snapshots.value.size)
        assertEquals(
            25_000_000L,
            netWorthStore.snapshots.value
                .single()
                .netWorthPaise,
        )

        authSession.setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
        assertNull(
            viewModel.createManualAccount(
                name = "Blocked Asset",
                side = PassbookManualAccountSide.ASSET,
                category = PassbookManualAccountCategory.STOCKS,
                currentBalancePaise = 5_000_000L,
            ),
        )
        assertFalse(viewModel.deleteManualAccount(requireNotNull(created).accountId))
    }

    @Test
    fun `computeNetWorthTrendSummary omits stale current month snapshot when hasAnyData is false`() {
        val snapshots =
            listOf("2026-10", "2026-11", "2026-12").mapIndexed { idx, month ->
                val netWorth = (idx + 1) * 10_000_000L
                PassbookNetWorthSnapshot(
                    snapshotId = netWorthSnapshotIdForMonth(month),
                    monthKey = month,
                    liquidAssetsPaise = 0L,
                    manualAssetsPaise = netWorth,
                    cardDuesPaise = 0L,
                    manualLiabilitiesPaise = 0L,
                    netWorthPaise = netWorth,
                    capturedAtEpochMillis = 1_000L + idx,
                )
            }
        val dec2026Millis = utcEpochMillis(2026, 12, 18)

        val trendWithHistory =
            computeNetWorthTrendSummary(
                snapshots = snapshots,
                currentSummary = PassbookNetWorthSummary.EMPTY,
                referenceTimeMillis = dec2026Millis,
                maxMonths = 6,
                zoneId = ZoneOffset.UTC,
            )

        assertEquals(listOf("2026-10", "2026-11"), trendWithHistory.points.map { it.monthKey })
        assertTrue(trendWithHistory.points.none { it.isCurrentMonth })
        assertEquals(20_000_000L, trendWithHistory.maxAbsNetWorthPaise)

        val trendCurrentOnly =
            computeNetWorthTrendSummary(
                snapshots = listOf(snapshots.last()),
                currentSummary = PassbookNetWorthSummary.EMPTY,
                referenceTimeMillis = dec2026Millis,
                maxMonths = 6,
                zoneId = ZoneOffset.UTC,
            )
        assertTrue(trendCurrentOnly.isEmpty)
    }

    @Test
    fun `deleteMonthlySnapshot removes target month while preserving prior months in both stores`() =
        runTest {
            val inMemory = InMemoryPassbookNetWorthStore()
            inMemory.recordMonthlySnapshot("2026-11", 0L, 15_000_000L, 0L, 0L, 1_000L)
            inMemory.recordMonthlySnapshot("2026-12", 0L, 25_000_000L, 0L, 0L, 2_000L)

            assertFalse(inMemory.deleteMonthlySnapshot("   "))
            assertFalse(inMemory.deleteMonthlySnapshot("2026-09"))
            assertTrue(inMemory.deleteMonthlySnapshot(" 2026-12 "))
            assertEquals(listOf("2026-11"), inMemory.snapshots.value.map { it.monthKey })
            assertFalse(inMemory.deleteMonthlySnapshot("2026-12"))

            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val dao = db.passbookNetWorthDao()
                val roomStore = RoomPassbookNetWorthStore(dao = dao, ioDispatcher = Dispatchers.Unconfined)
                roomStore.recordMonthlySnapshot("2026-11", 0L, 15_000_000L, 0L, 0L, 1_000L)
                roomStore.recordMonthlySnapshot("2026-12", 0L, 25_000_000L, 0L, 0L, 2_000L)
                roomStore.awaitPendingWrites()
                assertEquals(listOf("2026-11", "2026-12"), dao.getAllSnapshotsSnapshot().map { it.monthKey })

                assertFalse(roomStore.deleteMonthlySnapshot("   "))
                assertFalse(roomStore.deleteMonthlySnapshot("2026-09"))
                assertTrue(roomStore.deleteMonthlySnapshot("2026-12"))
                roomStore.awaitPendingWrites()

                assertEquals(listOf("2026-11"), roomStore.snapshots.value.map { it.monthKey })
                assertEquals(listOf("2026-11"), dao.getAllSnapshotsSnapshot().map { it.monthKey })

                val restartedStore = RoomPassbookNetWorthStore(dao = dao, ioDispatcher = Dispatchers.Unconfined)
                assertTrue(restartedStore.isHydrated.value)
                assertEquals(listOf("2026-11"), restartedStore.snapshots.value.map { it.monthKey })
            } finally {
                db.close()
            }
        }

    @Test
    fun `PassbookViewModel clears current month snapshot when last account is hidden and restores fresh snapshot`() {
        val dec2026Millis = utcEpochMillis(2026, 12, 18)
        val netWorthStore = InMemoryPassbookNetWorthStore()
        netWorthStore.recordMonthlySnapshot("2026-11", 0L, 10_000_000L, 0L, 0L, utcEpochMillis(2026, 11, 20))
        val authSession = FinanceAuthSessionManager(pbkdf2Iterations = 10_000)
        val viewModel =
            PassbookViewModel(
                initialReferenceTimeMillis = dec2026Millis,
                financeAuthSessionManager = authSession,
                netWorthStore = netWorthStore,
            )

        val account =
            requireNotNull(
                viewModel.createManualAccount(
                    name = "Emergency FD",
                    side = PassbookManualAccountSide.ASSET,
                    category = PassbookManualAccountCategory.FIXED_DEPOSIT,
                    currentBalancePaise = 50_000_000L,
                ),
            )
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("2026-11", "2026-12"), netWorthStore.snapshots.value.map { it.monthKey })
        assertEquals(
            listOf("2026-11", "2026-12"),
            viewModel.uiState.value.netWorthTrendSummary.points
                .map { it.monthKey },
        )

        // Hiding the last manual account clears the current-month snapshot while preserving prior months.
        assertTrue(viewModel.setManualAccountHidden(account.accountId, hidden = true))
        ShadowLooper.idleMainLooper()
        assertFalse(viewModel.uiState.value.netWorthSummary.hasAnyData)
        assertEquals(listOf("2026-11"), netWorthStore.snapshots.value.map { it.monthKey })
        assertEquals(
            listOf("2026-11"),
            viewModel.uiState.value.netWorthTrendSummary.points
                .map { it.monthKey },
        )

        // Restoring the hidden account records a fresh current-month snapshot.
        viewModel.restoreAllHiddenAccounts()
        ShadowLooper.idleMainLooper()
        assertTrue(viewModel.uiState.value.netWorthSummary.hasAnyData)
        assertEquals(50_000_000L, viewModel.uiState.value.netWorthSummary.totalNetWorthPaise)
        assertEquals(listOf("2026-11", "2026-12"), netWorthStore.snapshots.value.map { it.monthKey })
        assertEquals(
            50_000_000L,
            netWorthStore.snapshots.value
                .last()
                .netWorthPaise,
        )
        assertEquals(
            50_000_000L,
            viewModel.uiState.value.netWorthTrendSummary.points
                .last()
                .netWorthPaise,
        )
    }

    @Test
    fun `PassbookViewModel clears current month snapshot on delete and records fresh snapshot on new account`() {
        val dec2026Millis = utcEpochMillis(2026, 12, 18)
        val store = InMemoryPassbookNetWorthStore()
        store.recordMonthlySnapshot("2026-11", 0L, 10_000_000L, 0L, 0L, utcEpochMillis(2026, 11, 20))
        val auth = FinanceAuthSessionManager(pbkdf2Iterations = 10_000)
        val viewModel =
            PassbookViewModel(initialReferenceTimeMillis = dec2026Millis, financeAuthSessionManager = auth, netWorthStore = store)

        val account =
            requireNotNull(
                viewModel.createManualAccount(
                    name = "Emergency FD",
                    side = PassbookManualAccountSide.ASSET,
                    category = PassbookManualAccountCategory.FIXED_DEPOSIT,
                    currentBalancePaise = 50_000_000L,
                ),
            )
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("2026-11", "2026-12"), store.snapshots.value.map { it.monthKey })

        // Deleting the last manual account clears the current-month snapshot and persists across restart.
        assertTrue(viewModel.deleteManualAccount(account.accountId))
        ShadowLooper.idleMainLooper()
        val afterDelete = viewModel.uiState.value
        assertFalse(afterDelete.netWorthSummary.hasAnyData)
        assertEquals(listOf("2026-11"), store.snapshots.value.map { it.monthKey })
        assertEquals(listOf("2026-11"), afterDelete.netWorthTrendSummary.points.map { it.monthKey })

        val restarted =
            PassbookViewModel(initialReferenceTimeMillis = dec2026Millis, financeAuthSessionManager = auth, netWorthStore = store)
        ShadowLooper.idleMainLooper()
        val afterRestart = restarted.uiState.value
        assertFalse(afterRestart.netWorthSummary.hasAnyData)
        assertEquals(listOf("2026-11"), afterRestart.netWorthTrendSummary.points.map { it.monthKey })

        // Adding a new account records a fresh current-month snapshot again.
        assertNotNull(
            restarted.createManualAccount(
                name = "Gold ETF",
                side = PassbookManualAccountSide.ASSET,
                category = PassbookManualAccountCategory.GOLD,
                currentBalancePaise = 12_500_000L,
            ),
        )
        ShadowLooper.idleMainLooper()
        val restoredTrend = restarted.uiState.value.netWorthTrendSummary.points
        assertEquals(listOf("2026-11", "2026-12"), store.snapshots.value.map { it.monthKey })
        assertEquals(
            12_500_000L,
            store.snapshots.value
                .last()
                .netWorthPaise,
        )
        assertEquals(12_500_000L, restoredTrend.last().netWorthPaise)
    }

    @Test
    fun `PassbookViewModel does not delete current month snapshot while finance is locked`() {
        val dec2026Millis = utcEpochMillis(2026, 12, 18)
        val lockedStore = InMemoryPassbookNetWorthStore()
        lockedStore.recordMonthlySnapshot("2026-12", 0L, 40_000_000L, 0L, 0L, dec2026Millis)
        val lockedAuth = FinanceAuthSessionManager(pbkdf2Iterations = 10_000)
        lockedAuth.setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
        val lockedVm =
            PassbookViewModel(
                initialReferenceTimeMillis = dec2026Millis,
                financeAuthSessionManager = lockedAuth,
                netWorthStore = lockedStore,
            )
        ShadowLooper.idleMainLooper()
        assertTrue(lockedVm.uiState.value.isFinanceLocked)
        assertEquals(listOf("2026-12"), lockedStore.snapshots.value.map { it.monthKey })
    }

    @Test
    fun `PassbookViewModel does not delete current month snapshot before Room store finishes hydrating`() =
        runTest {
            val dec2026Millis = utcEpochMillis(2026, 12, 18)
            val db = PrivateSmsDatabase.buildInMemoryForTest(ApplicationProvider.getApplicationContext())
            try {
                val baseDao = db.passbookNetWorthDao()
                val manualAccountsFlow = MutableSharedFlow<List<PassbookManualAccountEntity>>(replay = 1)
                val snapshotsFlow = MutableSharedFlow<List<PassbookNetWorthSnapshotEntity>>(replay = 1)
                val gatedDao =
                    object : PassbookNetWorthDao by baseDao {
                        override fun observeAllManualAccounts(): Flow<List<PassbookManualAccountEntity>> = manualAccountsFlow

                        override fun observeAllSnapshots(): Flow<List<PassbookNetWorthSnapshotEntity>> = snapshotsFlow
                    }
                val persistedAccount =
                    PassbookManualAccountEntity(
                        accountId = "m-1",
                        name = "PPF",
                        side = PassbookManualAccountSide.ASSET.storageValue,
                        category = PassbookManualAccountCategory.EPF_PPF.storageValue,
                        currentBalancePaise = 40_000_000L,
                        createdAtEpochMillis = 1_000L,
                        updatedAtEpochMillis = 1_000L,
                    )
                val persistedSnapshot =
                    PassbookNetWorthSnapshotEntity(
                        snapshotId = netWorthSnapshotIdForMonth("2026-12"),
                        monthKey = "2026-12",
                        liquidAssetsPaise = 0L,
                        manualAssetsPaise = 40_000_000L,
                        cardDuesPaise = 0L,
                        manualLiabilitiesPaise = 0L,
                        netWorthPaise = 40_000_000L,
                        capturedAtEpochMillis = dec2026Millis,
                    )
                baseDao.upsertManualAccount(persistedAccount)
                baseDao.upsertSnapshot(persistedSnapshot)

                val roomStore = RoomPassbookNetWorthStore(dao = gatedDao, ioDispatcher = Dispatchers.Unconfined)
                val hydratingVm =
                    PassbookViewModel(
                        initialReferenceTimeMillis = dec2026Millis,
                        financeAuthSessionManager = FinanceAuthSessionManager(pbkdf2Iterations = 10_000),
                        netWorthStore = roomStore,
                    ).also(viewModelTeardown::track)
                ShadowLooper.idleMainLooper()
                assertFalse(roomStore.isHydrated.value)

                // Emit snapshots stream BEFORE manual accounts stream arrives.
                snapshotsFlow.emit(listOf(persistedSnapshot))
                ShadowLooper.idleMainLooper()
                assertFalse(roomStore.isHydrated.value)
                assertEquals(listOf("2026-12"), roomStore.snapshots.value.map { it.monthKey })
                assertEquals(listOf("2026-12"), baseDao.getAllSnapshotsSnapshot().map { it.monthKey })

                // Now emit manual accounts stream — hydration completes and snapshot remains intact.
                manualAccountsFlow.emit(listOf(persistedAccount))
                ShadowLooper.idleMainLooper()
                roomStore.awaitPendingWrites()
                assertTrue(roomStore.isHydrated.value)
                assertTrue(hydratingVm.uiState.value.netWorthSummary.hasAnyData)
                assertEquals(listOf("2026-12"), roomStore.snapshots.value.map { it.monthKey })
                assertEquals(listOf("2026-12"), baseDao.getAllSnapshotsSnapshot().map { it.monthKey })
            } finally {
                viewModelTeardown.cancelAndJoinAll()
                db.close()
            }
        }

    private fun sampleLiquidPositionSummary(): PassbookLiquidPositionSummary {
        val accounts =
            listOf(
                FinancialAccountRef(
                    accountId = "bank-hdfc-1234",
                    institution = "HDFC Bank",
                    displayName = "HDFC Bank ••1234",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "1234",
                    reportedBalancePaise = 20_000_000L,
                    availableCreditLimitPaise = null,
                    lastSmsTimestampMillis = 1_796_000_000_000L,
                    lastSmsId = "sms-1",
                ),
                FinancialAccountRef(
                    accountId = "card-sbi-9012",
                    institution = "SBI Card",
                    displayName = "SBI Card ••9012",
                    accountKind = AccountKind.CREDIT_CARD,
                    last4 = "9012",
                    reportedBalancePaise = null,
                    availableCreditLimitPaise = 10_000_000L,
                    lastSmsTimestampMillis = 1_796_000_000_000L,
                    lastSmsId = "sms-2",
                ),
            )
        return computeLiquidPositionSummary(
            accounts = accounts,
            hiddenAccountIds = emptySet(),
            cardBillDueByAccountId =
                mapOf(
                    "card-sbi-9012" to
                        CardBillDueSummary(
                            accountId = "card-sbi-9012",
                            reminderId = "rem-1",
                            totalDuePaise = 1_500_000L,
                            dueEpochMillis = 1_797_000_000_000L,
                            providerName = "SBI Card",
                            maskedLast4 = "9012",
                        ),
                ),
        )
    }

    private fun sampleManualAccounts(): List<PassbookManualAccount> =
        listOf(
            PassbookManualAccount(
                accountId = "m-fd",
                name = "SBI FD",
                side = PassbookManualAccountSide.ASSET,
                category = PassbookManualAccountCategory.FIXED_DEPOSIT,
                currentBalancePaise = 50_000_000L,
                createdAtEpochMillis = 1_000L,
                updatedAtEpochMillis = 1_000L,
            ),
            PassbookManualAccount(
                accountId = "m-hidden-gold",
                name = "Hidden Gold",
                side = PassbookManualAccountSide.ASSET,
                category = PassbookManualAccountCategory.GOLD,
                currentBalancePaise = 10_000_000L,
                isHidden = true,
                createdAtEpochMillis = 1_000L,
                updatedAtEpochMillis = 1_000L,
            ),
            PassbookManualAccount(
                accountId = "m-loan",
                name = "HDFC Home Loan",
                side = PassbookManualAccountSide.LIABILITY,
                category = PassbookManualAccountCategory.HOME_LOAN,
                currentBalancePaise = 30_000_000L,
                createdAtEpochMillis = 1_000L,
                updatedAtEpochMillis = 1_000L,
            ),
        )

    private fun utcEpochMillis(
        year: Int,
        month: Int,
        day: Int,
    ): Long =
        LocalDate
            .of(year, month, day)
            .atTime(12, 0)
            .toInstant(ZoneOffset.UTC)
            .toEpochMilli()
}
