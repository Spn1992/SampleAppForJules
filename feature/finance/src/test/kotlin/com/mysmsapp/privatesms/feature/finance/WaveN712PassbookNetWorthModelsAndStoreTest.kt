package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN712PassbookNetWorthModelsAndStoreTest {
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
        assertEquals(1, summary.hiddenManualAccountCount)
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
        assertEquals(15_000_000L, trend.latestDeltaPaise)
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
