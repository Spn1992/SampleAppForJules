package com.mysmsapp.privatesms

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.role.RoleManager
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.database.PassbookPrivacyPreferencesStore
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPreferencesStore
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPrivacyMode
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.FinancePinKeyPolicy
import com.mysmsapp.privatesms.core.security.FinancePinRecord
import com.mysmsapp.privatesms.core.security.FinancePinStore
import com.mysmsapp.privatesms.core.security.InMemoryFinancePinStore
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultPinKeyPolicy
import com.mysmsapp.privatesms.core.security.VaultPinRecord
import com.mysmsapp.privatesms.core.security.VaultPinStore
import com.mysmsapp.privatesms.core.telephony.notifications.NotificationActionEntryPoint
import com.mysmsapp.privatesms.feature.applock.AppLockTestTags
import com.mysmsapp.privatesms.feature.finance.InMemoryPassbookCustomCategoryStore
import com.mysmsapp.privatesms.feature.finance.InMemoryPassbookLocalMetadataStore
import com.mysmsapp.privatesms.feature.finance.MANUAL_CASH_ACCOUNT_ID
import com.mysmsapp.privatesms.feature.finance.ManualCashExpense
import com.mysmsapp.privatesms.feature.finance.OfflineFxRate
import com.mysmsapp.privatesms.feature.finance.PassbookDuplicateMergeLink
import com.mysmsapp.privatesms.feature.finance.PassbookManualCashTestTags
import com.mysmsapp.privatesms.feature.finance.PassbookMerchantPatternRule
import com.mysmsapp.privatesms.feature.finance.PassbookMerchantRuleActions
import com.mysmsapp.privatesms.feature.finance.PassbookMerchantRuleMatchMode
import com.mysmsapp.privatesms.feature.finance.PassbookViewModel
import com.mysmsapp.privatesms.feature.finance.RefundLink
import com.mysmsapp.privatesms.feature.finance.TransactionAnnotation
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBroadcastPendingResult
import org.robolectric.util.ReflectionHelpers
import org.xmlpull.v1.XmlPullParser
import java.io.IOException
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.atomic.AtomicInteger

@Suppress("LargeClass")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class PassbookQuickAddWidgetTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    private lateinit var app: Application
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase

    private val zoneId: ZoneId = ZoneId.of("Asia/Kolkata")
    private val nowEpochMs: Long =
        ZonedDateTime.parse("2026-11-20T12:00:00+05:30").toInstant().toEpochMilli()

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        context = app
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }

    @After
    fun tearDown() {
        PassbookQuickAddWidgetProvider.testStateLoader = null
        db.close()
    }

    @Test
    fun manifestDeclaresExportedPassbookQuickAddWidgetProviderWithMetadata() {
        val pm = context.packageManager
        val intent = Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE).setPackage(context.packageName)
        val receivers = pm.queryBroadcastReceivers(intent, PackageManager.GET_META_DATA)
        val match = receivers.firstOrNull { it.activityInfo.name == PassbookQuickAddWidgetProvider::class.java.name }
        assertNotNull("PassbookQuickAddWidgetProvider must be registered for APPWIDGET_UPDATE", match)
        assertTrue("PassbookQuickAddWidgetProvider must be exported", match!!.activityInfo.exported)
        val metaRes = match.activityInfo.metaData?.getInt(AppWidgetManager.META_DATA_APPWIDGET_PROVIDER, 0) ?: 0
        assertEquals(R.xml.passbook_quick_add_widget_info, metaRes)
    }

    @Test
    fun manifestAttachesStaticShortcutsOnlyToDefaultLauncherAlias() {
        val pm = context.packageManager
        val defaultAlias =
            pm.getActivityInfo(
                ComponentName(context.packageName, "com.mysmsapp.privatesms.LauncherDefaultAlias"),
                PackageManager.GET_META_DATA or PackageManager.MATCH_DISABLED_COMPONENTS,
            )
        assertEquals(
            "LauncherDefaultAlias must attach @xml/shortcuts metadata",
            R.xml.shortcuts,
            defaultAlias.metaData?.getInt("android.app.shortcuts", 0) ?: 0,
        )

        val disguisedAliases =
            listOf(
                "com.mysmsapp.privatesms.LauncherCalculatorAlias",
                "com.mysmsapp.privatesms.LauncherNotesAlias",
                "com.mysmsapp.privatesms.LauncherWeatherAlias",
            )
        for (aliasName in disguisedAliases) {
            val aliasInfo =
                pm.getActivityInfo(
                    ComponentName(context.packageName, aliasName),
                    PackageManager.GET_META_DATA or PackageManager.MATCH_DISABLED_COMPONENTS,
                )
            val shortcutMeta = aliasInfo.metaData?.getInt("android.app.shortcuts", 0) ?: 0
            assertEquals(
                "Disguised alias $aliasName must NOT expose android.app.shortcuts metadata",
                0,
                shortcutMeta,
            )
        }
    }

    private data class ParsedShortcutXml(
        val shortcutId: String?,
        val action: String?,
        val targetPackage: String?,
        val targetClass: String?,
        val extraName: String?,
        val extraValue: String?,
    )

    private fun resolveXmlStringAttribute(
        parser: XmlPullParser,
        namespace: String,
        name: String,
    ): String? {
        val resId = (parser as? android.content.res.XmlResourceParser)?.getAttributeResourceValue(namespace, name, 0) ?: 0
        return if (resId != 0) context.getString(resId) else parser.getAttributeValue(namespace, name)
    }

    private fun parseAddCashShortcutXml(): ParsedShortcutXml =
        context.resources.getXml(R.xml.shortcuts).use { parser ->
            parseShortcutParser(parser)
        }

    private fun parseShortcutParser(parser: XmlPullParser): ParsedShortcutXml {
        val androidNs = "http://schemas.android.com/apk/res/android"
        var shortcutId: String? = null
        var targetPackage: String? = null
        var targetClass: String? = null
        var action: String? = null
        var extraName: String? = null
        var extraValue: String? = null

        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            if (eventType != XmlPullParser.START_TAG) {
                eventType = parser.next()
                continue
            }
            when (parser.name) {
                "shortcut" -> shortcutId = parser.getAttributeValue(androidNs, "shortcutId")
                "intent" -> {
                    action = parser.getAttributeValue(androidNs, "action")
                    targetPackage = resolveXmlStringAttribute(parser, androidNs, "targetPackage")
                    targetClass = parser.getAttributeValue(androidNs, "targetClass")
                }
                "extra" -> {
                    extraName = parser.getAttributeValue(androidNs, "name")
                    extraValue = parser.getAttributeValue(androidNs, "value")
                }
            }
            eventType = parser.next()
        }
        return ParsedShortcutXml(shortcutId, action, targetPackage, targetClass, extraName, extraValue)
    }

    private fun sampleMixedManualCashExpenses(): List<ManualCashExpense> {
        val prevMonthMs = ZonedDateTime.parse("2026-10-15T10:00:00+05:30").toInstant().toEpochMilli()
        return listOf(
            ManualCashExpense(
                id = "cash_1",
                merchantName = "Local Kirana",
                amountPaise = 45_000L,
                occurredAtEpochMillis = nowEpochMs - 3_600_000L,
            ),
            ManualCashExpense(
                id = "cash_2",
                merchantName = "Coffee Shop",
                amountPaise = 25_000L,
                occurredAtEpochMillis = nowEpochMs - 7_200_000L,
            ),
            ManualCashExpense(
                id = "cash_transfer",
                merchantName = "ATM Withdrawal",
                amountPaise = 100_000L,
                occurredAtEpochMillis = nowEpochMs - 1_800_000L,
                state = FinancialTransactionState.INTERNAL_TRANSFER,
                direction = TransactionDirection.NEUTRAL,
            ),
            ManualCashExpense(
                id = "cash_credit",
                merchantName = "Cash Refund",
                amountPaise = 10_000L,
                occurredAtEpochMillis = nowEpochMs - 1_000_000L,
                direction = TransactionDirection.CREDIT,
            ),
            ManualCashExpense(
                id = "cash_oct",
                merchantName = "October Expense",
                amountPaise = 99_900L,
                occurredAtEpochMillis = prevMonthMs,
            ),
        )
    }

    @Test
    fun shortcutsXmlDeclaresAddCashShortcutTargetingMainActivityWithDestinationExtra() {
        val parsed = parseAddCashShortcutXml()

        assertEquals("passbook_add_cash", parsed.shortcutId)
        assertEquals(Intent.ACTION_VIEW, parsed.action)
        assertEquals(context.packageName, parsed.targetPackage)
        assertEquals(MainActivity::class.java.name, parsed.targetClass)
        assertEquals(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION, parsed.extraName)
        assertEquals(NotificationActionContract.DESTINATION_PASSBOOK_ADD_CASH, parsed.extraValue)
    }

    @Test
    fun loadStateAggregatesCurrentMonthManualCashDebitsAndExcludesTransfersAndPriorMonths() =
        runBlocking {
            val metadataStore = InMemoryPassbookLocalMetadataStore()
            metadataStore.upsertManualCashExpenses(sampleMixedManualCashExpenses())

            val state =
                loadPassbookQuickAddWidgetState(
                    isUserUnlocked = true,
                    dependencies =
                        PassbookQuickAddWidgetDependencies(
                            vaultAuthSessionManager = newVaultAuth(appLockEnabled = false),
                            financeAuthSessionManager = newFinanceAuth(financeLockEnabled = false),
                            passbookPrivacyPreferencesStore = PassbookPrivacyPreferencesStore(db.appMetadataDao()),
                            passbookLocalMetadataStore = metadataStore,
                            nowEpochMs = nowEpochMs,
                            zoneId = zoneId,
                        ),
                )

            assertEquals(
                PassbookQuickAddWidgetState.Content(
                    totalSpendPaise = 70_000L,
                    monthCashSpendPaise = 70_000L,
                    monthCashEntryCount = 2,
                ),
                state,
            )

            val inflated =
                PassbookQuickAddWidgetRenderer
                    .buildRemoteViews(context, state)
                    .apply(context, FrameLayout(context))
            assertEquals(View.VISIBLE, inflated.findViewById<View>(R.id.widget_passbook_content_container).visibility)
            assertEquals(View.GONE, inflated.findViewById<View>(R.id.widget_passbook_redacted_container).visibility)
            assertEquals(View.GONE, inflated.findViewById<View>(R.id.widget_passbook_empty_container).visibility)
            assertTrue(
                inflated
                    .findViewById<TextView>(R.id.widget_passbook_spend_amount)
                    .text
                    .toString()
                    .contains("700"),
            )
            assertEquals(
                context.resources.getQuantityString(R.plurals.widget_passbook_cash_entries_count, 2, 2),
                inflated.findViewById<TextView>(R.id.widget_passbook_entry_count).text.toString(),
            )
        }

    @Test
    fun directBootAppLockFinanceLockAndReadErrorsFailClosedWithZeroFigureLeakage() =
        runBlocking {
            val metadataStore = InMemoryPassbookLocalMetadataStore()
            metadataStore.upsertManualCashExpense(
                ManualCashExpense(
                    id = "cash_secret",
                    merchantName = "Secret Cash",
                    amountPaise = 888_800L,
                    occurredAtEpochMillis = nowEpochMs,
                ),
            )

            // Direct Boot locked
            assertLockedState(
                isUserUnlocked = false,
                vaultAuth = newVaultAuth(appLockEnabled = false),
                financeAuth = newFinanceAuth(financeLockEnabled = false),
                metadataStore = metadataStore,
            )
            // Whole-App Lock enabled
            assertLockedState(
                isUserUnlocked = true,
                vaultAuth = newVaultAuth(appLockEnabled = true),
                financeAuth = newFinanceAuth(financeLockEnabled = false),
                metadataStore = metadataStore,
            )
            // Finance Lock enabled
            assertLockedState(
                isUserUnlocked = true,
                vaultAuth = newVaultAuth(appLockEnabled = false),
                financeAuth = newFinanceAuth(financeLockEnabled = true),
                metadataStore = metadataStore,
            )
            // Vault PIN storage read error
            assertLockedState(
                isUserUnlocked = true,
                vaultAuth = newVaultAuthWithReadError(),
                financeAuth = newFinanceAuth(financeLockEnabled = false),
                metadataStore = metadataStore,
            )
            // Finance PIN storage read error
            assertLockedState(
                isUserUnlocked = true,
                vaultAuth = newVaultAuth(appLockEnabled = false),
                financeAuth = newFinanceAuthWithReadError(),
                metadataStore = metadataStore,
            )

            val inflated =
                PassbookQuickAddWidgetRenderer
                    .buildRemoteViews(context, PassbookQuickAddWidgetState.Locked)
                    .apply(context, FrameLayout(context))
            assertRedactedWidgetView(
                inflated = inflated,
                expectedTitle = context.getString(R.string.widget_passbook_locked_title),
                expectedSubtitle = context.getString(R.string.widget_passbook_locked_subtitle),
            )
        }

    @Test
    fun hideBalancesPreferenceFailsClosedToBalancesHiddenWithZeroFigureLeakage() =
        runBlocking {
            val privacyStore = PassbookPrivacyPreferencesStore(db.appMetadataDao())
            privacyStore.setHideBalancesDefault(true)
            val metadataStore = InMemoryPassbookLocalMetadataStore()
            metadataStore.upsertManualCashExpense(
                ManualCashExpense(
                    id = "cash_private",
                    merchantName = "Private Cash",
                    amountPaise = 432_100L,
                    occurredAtEpochMillis = nowEpochMs,
                ),
            )

            val state =
                loadPassbookQuickAddWidgetState(
                    isUserUnlocked = true,
                    dependencies =
                        PassbookQuickAddWidgetDependencies(
                            vaultAuthSessionManager = newVaultAuth(appLockEnabled = false),
                            financeAuthSessionManager = newFinanceAuth(financeLockEnabled = false),
                            passbookPrivacyPreferencesStore = privacyStore,
                            passbookLocalMetadataStore = metadataStore,
                            nowEpochMs = nowEpochMs,
                            zoneId = zoneId,
                        ),
                )

            assertEquals(PassbookQuickAddWidgetState.BalancesHidden, state)
            val inflated =
                PassbookQuickAddWidgetRenderer
                    .buildRemoteViews(context, state)
                    .apply(context, FrameLayout(context))
            assertRedactedWidgetView(
                inflated = inflated,
                expectedTitle = context.getString(R.string.widget_passbook_balances_hidden_title),
                expectedSubtitle = context.getString(R.string.widget_passbook_balances_hidden_subtitle),
            )
        }

    @Test
    fun hiddenCashWalletRedactsSpendForPopulatedAndEmptyEntriesWhileAllowingUnrelatedHiddenAccounts() =
        runBlocking {
            val sampleExpense =
                ManualCashExpense(
                    id = "cash_hidden_wallet",
                    merchantName = "Hidden Cash",
                    amountPaise = 55_000L,
                    occurredAtEpochMillis = nowEpochMs,
                )
            assertEquals(
                PassbookQuickAddWidgetState.AllAccountsHidden,
                buildPassbookQuickAddContentState(
                    manualCashExpenses = listOf(sampleExpense),
                    nowEpochMs = nowEpochMs,
                    zoneId = zoneId,
                    hiddenAccountIds = setOf(MANUAL_CASH_ACCOUNT_ID),
                ),
            )
            assertEquals(
                PassbookQuickAddWidgetState.AllAccountsHidden,
                buildPassbookQuickAddContentState(
                    manualCashExpenses = emptyList(),
                    nowEpochMs = nowEpochMs,
                    zoneId = zoneId,
                    hiddenAccountIds = setOf(MANUAL_CASH_ACCOUNT_ID),
                ),
            )

            val metadataStore = InMemoryPassbookLocalMetadataStore()
            metadataStore.upsertManualCashExpense(sampleExpense)
            metadataStore.setAccountHidden("bank_hdfc_1234", hidden = true)

            val deps =
                PassbookQuickAddWidgetDependencies(
                    vaultAuthSessionManager = newVaultAuth(appLockEnabled = false),
                    financeAuthSessionManager = newFinanceAuth(financeLockEnabled = false),
                    passbookPrivacyPreferencesStore = PassbookPrivacyPreferencesStore(db.appMetadataDao()),
                    passbookLocalMetadataStore = metadataStore,
                    nowEpochMs = nowEpochMs,
                    zoneId = zoneId,
                )
            assertTrue(loadPassbookQuickAddWidgetState(true, deps) is PassbookQuickAddWidgetState.Content)

            metadataStore.setAccountHidden(MANUAL_CASH_ACCOUNT_ID, hidden = true)
            val hiddenState = loadPassbookQuickAddWidgetState(true, deps)
            assertEquals(PassbookQuickAddWidgetState.AllAccountsHidden, hiddenState)

            val inflated =
                PassbookQuickAddWidgetRenderer
                    .buildRemoteViews(context, hiddenState)
                    .apply(context, FrameLayout(context))
            assertRedactedWidgetView(
                inflated = inflated,
                expectedTitle = context.getString(R.string.widget_passbook_all_accounts_hidden_title),
                expectedSubtitle = context.getString(R.string.widget_passbook_all_accounts_hidden_subtitle),
            )
            assertTrue(inflated.findViewById<View>(R.id.widget_passbook_root).hasOnClickListeners())
            assertTrue(inflated.findViewById<View>(R.id.widget_passbook_redacted_container).hasOnClickListeners())
            assertTrue(inflated.findViewById<View>(R.id.widget_passbook_add_cash_button).hasOnClickListeners())
        }

    @Test
    fun privacyStatesTakePrecedenceOverHiddenCashWallet() =
        runBlocking {
            val metadataStore = InMemoryPassbookLocalMetadataStore()
            metadataStore.upsertManualCashExpense(
                ManualCashExpense(
                    id = "cash_hidden_precedence",
                    merchantName = "Cash",
                    amountPaise = 20_000L,
                    occurredAtEpochMillis = nowEpochMs,
                ),
            )
            metadataStore.setAccountHidden(MANUAL_CASH_ACCOUNT_ID, hidden = true)

            fun deps(
                vaultAuth: VaultAuthSessionManager = newVaultAuth(appLockEnabled = false),
                financeAuth: FinanceAuthSessionManager = newFinanceAuth(financeLockEnabled = false),
                previewStore: NotificationPreviewPreferencesStore? = null,
                hideBalances: Boolean = false,
            ) = PassbookQuickAddWidgetDependencies(
                vaultAuthSessionManager = vaultAuth,
                financeAuthSessionManager = financeAuth,
                previewPreferencesStore = previewStore,
                passbookLocalMetadataStore = metadataStore,
                hideBalancesOverride = { hideBalances },
                nowEpochMs = nowEpochMs,
                zoneId = zoneId,
            )

            assertEquals(PassbookQuickAddWidgetState.Locked, loadPassbookQuickAddWidgetState(false, deps()))
            assertEquals(
                PassbookQuickAddWidgetState.Locked,
                loadPassbookQuickAddWidgetState(true, deps(vaultAuth = newVaultAuth(appLockEnabled = true))),
            )
            assertEquals(
                PassbookQuickAddWidgetState.Locked,
                loadPassbookQuickAddWidgetState(true, deps(financeAuth = newFinanceAuth(financeLockEnabled = true))),
            )
            assertEquals(
                PassbookQuickAddWidgetState.PreviewsHidden,
                loadPassbookQuickAddWidgetState(
                    true,
                    deps(previewStore = fixedPreviewStore(NotificationPreviewPrivacyMode.SHOW_SENDER_ONLY)),
                ),
            )
            assertEquals(
                PassbookQuickAddWidgetState.BalancesHidden,
                loadPassbookQuickAddWidgetState(true, deps(hideBalances = true)),
            )
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun refreshCollectorTriggersOnCashWalletVisibilityToggleAndIgnoresUnrelatedHiddenAccounts() =
        runTest {
            val expensesFlow =
                MutableStateFlow(
                    listOf(
                        ManualCashExpense(
                            id = "cash_vis_1",
                            merchantName = "Bakery",
                            amountPaise = 15_000L,
                            occurredAtEpochMillis = nowEpochMs,
                        ),
                    ),
                )
            val hiddenAccountIdsFlow = MutableStateFlow<Set<String>>(emptySet())
            val refreshCount = AtomicInteger(0)

            val job =
                launch {
                    collectPassbookQuickAddWidgetRefreshes(
                        manualCashExpensesFlow = expensesFlow,
                        hiddenAccountIdsFlow = hiddenAccountIdsFlow,
                        debounceMs = WIDGET_THREADS_DEBOUNCE_MS,
                        onRefresh = { refreshCount.incrementAndGet() },
                    )
                }
            runCurrent()
            assertEquals(0, refreshCount.get())

            // Hiding a bank account triggers debounced refresh because unified widget tracks all accounts
            hiddenAccountIdsFlow.value = setOf("bank_hdfc_1234")
            advanceTimeBy(WIDGET_THREADS_DEBOUNCE_MS + 50L)
            runCurrent()
            assertEquals(1, refreshCount.get())

            // Hiding Cash Wallet also triggers debounced refresh
            hiddenAccountIdsFlow.value = setOf("bank_hdfc_1234", MANUAL_CASH_ACCOUNT_ID)
            advanceTimeBy(WIDGET_THREADS_DEBOUNCE_MS + 50L)
            runCurrent()
            assertEquals(2, refreshCount.get())

            // Unhiding Cash Wallet triggers debounced refresh
            hiddenAccountIdsFlow.value = setOf("bank_hdfc_1234")
            advanceTimeBy(WIDGET_THREADS_DEBOUNCE_MS + 50L)
            runCurrent()
            assertEquals(3, refreshCount.get())

            job.cancel()
        }

    @Test
    fun previewPrivacyModeEnforcesPreviewsHiddenForRedactedModes() =
        runBlocking {
            val metadataStore = InMemoryPassbookLocalMetadataStore()
            metadataStore.upsertManualCashExpense(
                ManualCashExpense(
                    id = "cash_preview_privacy",
                    merchantName = "Coffee",
                    amountPaise = 25_000L,
                    occurredAtEpochMillis = nowEpochMs,
                ),
            )
            val vaultAuth = newVaultAuth(appLockEnabled = false)
            val financeAuth = newFinanceAuth(financeLockEnabled = false)

            fun deps(store: NotificationPreviewPreferencesStore) =
                PassbookQuickAddWidgetDependencies(
                    vaultAuthSessionManager = vaultAuth,
                    financeAuthSessionManager = financeAuth,
                    passbookPrivacyPreferencesStore = PassbookPrivacyPreferencesStore(db.appMetadataDao()),
                    previewPreferencesStore = store,
                    passbookLocalMetadataStore = metadataStore,
                    nowEpochMs = nowEpochMs,
                    zoneId = zoneId,
                )

            assertTrue(
                "SHOW_FULL_PREVIEWS must show Content",
                loadPassbookQuickAddWidgetState(true, deps(fixedPreviewStore(NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS)))
                    is PassbookQuickAddWidgetState.Content,
            )
            assertTrue(
                "HIDE_OTP_CODES must show Content",
                loadPassbookQuickAddWidgetState(true, deps(fixedPreviewStore(NotificationPreviewPrivacyMode.HIDE_OTP_CODES)))
                    is PassbookQuickAddWidgetState.Content,
            )
            assertEquals(
                PassbookQuickAddWidgetState.PreviewsHidden,
                loadPassbookQuickAddWidgetState(true, deps(fixedPreviewStore(NotificationPreviewPrivacyMode.SHOW_SENDER_ONLY))),
            )
            assertEquals(
                PassbookQuickAddWidgetState.PreviewsHidden,
                loadPassbookQuickAddWidgetState(true, deps(fixedPreviewStore(NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT))),
            )

            val inflated =
                PassbookQuickAddWidgetRenderer
                    .buildRemoteViews(context, PassbookQuickAddWidgetState.PreviewsHidden)
                    .apply(context, FrameLayout(context))
            assertRedactedWidgetView(
                inflated = inflated,
                expectedTitle = context.getString(R.string.widget_passbook_previews_hidden_title),
                expectedSubtitle = context.getString(R.string.widget_passbook_previews_hidden_subtitle),
            )
        }

    @Test
    fun previewPrivacyModeFailsClosedToLoadErrorAndRethrowsCancellation() =
        runBlocking {
            val metadataStore = InMemoryPassbookLocalMetadataStore()
            val vaultAuth = newVaultAuth(appLockEnabled = false)
            val financeAuth = newFinanceAuth(financeLockEnabled = false)

            val errorState =
                loadPassbookQuickAddWidgetState(
                    isUserUnlocked = true,
                    dependencies =
                        PassbookQuickAddWidgetDependencies(
                            vaultAuthSessionManager = vaultAuth,
                            financeAuthSessionManager = financeAuth,
                            passbookPrivacyPreferencesStore = PassbookPrivacyPreferencesStore(db.appMetadataDao()),
                            previewPreferencesStore = throwingPreviewStore(IOException("preview store read failed")),
                            passbookLocalMetadataStore = metadataStore,
                            nowEpochMs = nowEpochMs,
                            zoneId = zoneId,
                        ),
                )
            assertEquals(PassbookQuickAddWidgetState.LoadError, errorState)

            try {
                loadPassbookQuickAddWidgetState(
                    isUserUnlocked = true,
                    dependencies =
                        PassbookQuickAddWidgetDependencies(
                            vaultAuthSessionManager = vaultAuth,
                            financeAuthSessionManager = financeAuth,
                            passbookPrivacyPreferencesStore = PassbookPrivacyPreferencesStore(db.appMetadataDao()),
                            previewPreferencesStore = throwingPreviewStore(CancellationException("cancelled")),
                            passbookLocalMetadataStore = metadataStore,
                            nowEpochMs = nowEpochMs,
                            zoneId = zoneId,
                        ),
                )
                fail("Expected CancellationException to be rethrown")
            } catch (_: CancellationException) {
                // Expected cancellation propagation.
            }
        }

    private fun sampleMultiCurrencyAndNonCashExpenses(): List<ManualCashExpense> =
        listOf(
            // Native INR Cash Wallet debit (₹200.00 = 20_000 paise)
            ManualCashExpense(
                id = "cash_inr",
                merchantName = "Snacks",
                amountPaise = 20_000L,
                occurredAtEpochMillis = nowEpochMs - 3_600_000L,
                accountId = "  manual_cash_wallet  ",
            ),
            // Non-cash bank reconciliation debit must be excluded
            ManualCashExpense(
                id = "bank_recon",
                merchantName = "Bank Adjustment",
                amountPaise = 500_000L,
                occurredAtEpochMillis = nowEpochMs - 2_400_000L,
                accountId = "bank_hdfc_1234",
                institution = "HDFC Bank",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "1234",
            ),
            // USD Cash Wallet debit ($10.00) converted via offline FX rate (83.50 -> ₹835.00 = 83_500 paise)
            ManualCashExpense(
                id = "cash_usd",
                merchantName = "Airport Cafe",
                amountPaise = 1_000L,
                occurredAtEpochMillis = nowEpochMs - 1_800_000L,
                currencyCode = "usd",
            ),
            // EUR Cash Wallet debit (€20.00) converted via per-transaction billed INR override (₹1,850.00 = 185_000 paise)
            ManualCashExpense(
                id = "cash_eur",
                merchantName = "Museum Ticket",
                amountPaise = 2_000L,
                occurredAtEpochMillis = nowEpochMs - 1_200_000L,
                currencyCode = "EUR",
            ),
            // GBP Cash Wallet debit (£50.00) with no FX rate or override must NOT add raw minor units
            ManualCashExpense(
                id = "cash_gbp_unconverted",
                merchantName = "London Bus",
                amountPaise = 5_000L,
                occurredAtEpochMillis = nowEpochMs - 600_000L,
                currencyCode = "GBP",
            ),
        )

    @Test
    fun loadStateExcludesNonCashAccountsAndResolvesOfflineFxAndOverridesWithoutAssumingOneToOne() =
        runBlocking {
            val metadataStore = InMemoryPassbookLocalMetadataStore()
            metadataStore.upsertManualCashExpenses(sampleMultiCurrencyAndNonCashExpenses())
            metadataStore.setOfflineFxRate(currencyCode = "USD", rateMicroInrPerUnit = 83_500_000L)
            metadataStore.setBilledInrOverride(transactionId = "cash_eur", billedInrOverridePaise = 185_000L)

            val state =
                loadPassbookQuickAddWidgetState(
                    isUserUnlocked = true,
                    dependencies =
                        PassbookQuickAddWidgetDependencies(
                            vaultAuthSessionManager = newVaultAuth(appLockEnabled = false),
                            financeAuthSessionManager = newFinanceAuth(financeLockEnabled = false),
                            passbookPrivacyPreferencesStore = PassbookPrivacyPreferencesStore(db.appMetadataDao()),
                            passbookLocalMetadataStore = metadataStore,
                            nowEpochMs = nowEpochMs,
                            zoneId = zoneId,
                        ),
                )

            // Unified total = 500_000 (visible bank manual entry) + 20_000 + 83_500 + 185_000 = 788_500 paise
            // (1 non-cash entry, 3 converted cash entries, 1 unconverted)
            assertEquals(
                PassbookQuickAddWidgetState.Content(
                    totalSpendPaise = 788_500L,
                    smsSpendPaise = 500_000L,
                    smsEntryCount = 1,
                    monthCashSpendPaise = 288_500L,
                    monthCashEntryCount = 3,
                    unconvertedForeignEntryCount = 1,
                ),
                state,
            )

            val inflated =
                PassbookQuickAddWidgetRenderer
                    .buildRemoteViews(context, state)
                    .apply(context, FrameLayout(context))
            val expectedSubtitle =
                context.getString(
                    R.string.widget_passbook_entries_with_unconverted,
                    context.getString(R.string.widget_passbook_mixed_entries_count, 1, 3),
                    context.resources.getQuantityString(R.plurals.widget_passbook_unconverted_entries_short, 1, 1),
                )
            assertEquals(
                expectedSubtitle,
                inflated.findViewById<TextView>(R.id.widget_passbook_entry_count).text.toString(),
            )
        }

    @Test
    fun unconvertedOnlyForeignEntriesShowZeroInrAndForeignNeedsFxRateSubtitle() {
        val unconvertedOnlyState =
            buildPassbookQuickAddContentState(
                manualCashExpenses =
                    listOf(
                        ManualCashExpense(
                            id = "cash_gbp_only",
                            merchantName = "Tube",
                            amountPaise = 7_500L,
                            occurredAtEpochMillis = nowEpochMs,
                            currencyCode = "GBP",
                        ),
                    ),
                nowEpochMs = nowEpochMs,
                zoneId = zoneId,
            )
        assertEquals(
            PassbookQuickAddWidgetState.Content(
                totalSpendPaise = 0L,
                monthCashSpendPaise = 0L,
                monthCashEntryCount = 0,
                unconvertedForeignEntryCount = 1,
            ),
            unconvertedOnlyState,
        )
        val unconvertedInflated =
            PassbookQuickAddWidgetRenderer
                .buildRemoteViews(context, unconvertedOnlyState)
                .apply(context, FrameLayout(context))
        assertEquals(
            context.resources.getQuantityString(R.plurals.widget_passbook_unconverted_foreign_entries_only, 1, 1),
            unconvertedInflated.findViewById<TextView>(R.id.widget_passbook_entry_count).text.toString(),
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun refreshCollectorTracksAccountCurrencyBilledOverrideAndOfflineFxRateChanges() =
        runTest {
            val initialExpense =
                ManualCashExpense(
                    id = "cash_fx_1",
                    merchantName = "Hotel",
                    amountPaise = 1_000L,
                    occurredAtEpochMillis = nowEpochMs,
                    currencyCode = "USD",
                )
            val expensesFlow = MutableStateFlow(listOf(initialExpense))
            val annotationsFlow = MutableStateFlow<Map<String, TransactionAnnotation>>(emptyMap())
            val fxRatesFlow = MutableStateFlow<Map<String, OfflineFxRate>>(emptyMap())
            val refreshCount = AtomicInteger(0)

            val job =
                launch {
                    collectPassbookQuickAddWidgetRefreshes(
                        manualCashExpensesFlow = expensesFlow,
                        annotationsFlow = annotationsFlow,
                        offlineFxRatesFlow = fxRatesFlow,
                        debounceMs = WIDGET_THREADS_DEBOUNCE_MS,
                        onRefresh = { refreshCount.incrementAndGet() },
                    )
                }
            runCurrent()
            assertEquals(0, refreshCount.get())

            // Unrelated annotation (note only) must NOT trigger refresh
            annotationsFlow.value = mapOf("cash_fx_1" to TransactionAnnotation(transactionId = "cash_fx_1", note = "Trip"))
            advanceTimeBy(WIDGET_THREADS_DEBOUNCE_MS + 50L)
            runCurrent()
            assertEquals("Note-only annotation change must not trigger widget refresh", 0, refreshCount.get())

            // Editing currencyCode must trigger debounced refresh
            expensesFlow.value = listOf(initialExpense.copy(currencyCode = "EUR"))
            advanceTimeBy(WIDGET_THREADS_DEBOUNCE_MS + 50L)
            runCurrent()
            assertEquals("currencyCode change must trigger widget refresh", 1, refreshCount.get())

            // Editing accountId must trigger debounced refresh
            expensesFlow.value = listOf(initialExpense.copy(currencyCode = "EUR", accountId = "bank_sbi_9999"))
            advanceTimeBy(WIDGET_THREADS_DEBOUNCE_MS + 50L)
            runCurrent()
            assertEquals("accountId change must trigger widget refresh", 2, refreshCount.get())

            // Setting billedInrOverridePaise on the manual entry must trigger debounced refresh
            annotationsFlow.value =
                mapOf(
                    "cash_fx_1" to
                        TransactionAnnotation(
                            transactionId = "cash_fx_1",
                            billedInrOverridePaise = 92_000L,
                        ),
                )
            advanceTimeBy(WIDGET_THREADS_DEBOUNCE_MS + 50L)
            runCurrent()
            assertEquals("billedInrOverridePaise change must trigger widget refresh", 3, refreshCount.get())

            // Adding/updating offline FX rate must trigger debounced refresh
            fxRatesFlow.value = mapOf("EUR" to OfflineFxRate(currencyCode = "EUR", rateMicroInrPerUnit = 90_000_000L))
            advanceTimeBy(WIDGET_THREADS_DEBOUNCE_MS + 50L)
            runCurrent()
            assertEquals("offlineFxRate change must trigger widget refresh", 4, refreshCount.get())

            job.cancel()
        }

    private fun seedWidgetParityStores(inCycleNov18: Long): Pair<InMemoryPassbookLocalMetadataStore, InMemoryPassbookCustomCategoryStore> {
        val priorCycleNov10 = ZonedDateTime.parse("2026-11-10T11:00:00+05:30").toInstant().toEpochMilli()
        val metadataStore = InMemoryPassbookLocalMetadataStore(initialFinancialMonthStartDay = 15)
        val customCategoryStore = InMemoryPassbookCustomCategoryStore()
        customCategoryStore.saveMerchantRule(
            pattern = "office shuttle",
            matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
            actions = PassbookMerchantRuleActions(excludeFromSpend = true),
        )

        fun entry(
            id: String,
            merchant: String,
            amountPaise: Long,
            occurredAt: Long,
            currency: String = "INR",
        ) = ManualCashExpense(
            id = id,
            merchantName = merchant,
            amountPaise = amountPaise,
            occurredAtEpochMillis = occurredAt,
            currencyCode = currency,
        )
        metadataStore.upsertManualCashExpenses(
            listOf(
                entry("cash_split_ref", "Group Dinner", 100_000L, inCycleNov18),
                entry("cash_excluded", "Excluded Meal", 40_000L, inCycleNov18 - 1_000L),
                entry("cash_rule_excluded", "Office Shuttle A", 25_000L, inCycleNov18 - 2_000L),
                entry("cash_rule_opt_out", "Office Shuttle Personal", 15_000L, inCycleNov18 - 3_000L),
                entry("cash_dup_kept", "Metro", 12_000L, inCycleNov18 - 4_000L),
                entry("cash_dup_dropped", "Metro", 12_000L, inCycleNov18 - 5_000L),
                entry("cash_full_refund", "Returned Item", 30_000L, inCycleNov18 - 6_000L),
                entry("cash_usd_scaled", "Duty Free", 1_000L, inCycleNov18 - 7_000L, "USD"),
                entry("cash_gbp_unconverted", "Tube", 2_000L, inCycleNov18 - 8_000L, "GBP"),
                entry("cash_gbp_excluded", "Work Tube", 2_000L, inCycleNov18 - 9_000L, "GBP"),
                entry("cash_prior_cycle", "Before Cycle", 88_000L, priorCycleNov10),
            ),
        )
        metadataStore.setAnnotation("cash_split_ref", note = "", tags = emptyList(), personalSharePaise = 60_000L)
        metadataStore.setAnnotation("cash_excluded", note = "", tags = emptyList(), excludedFromSpend = true)
        metadataStore.setAnnotation("cash_gbp_excluded", note = "", tags = emptyList(), excludedFromSpend = true)
        metadataStore.setExcludeFromSpendOverride("cash_rule_opt_out", false)
        metadataStore.linkRefund("ref_1", "cash_split_ref", 10_000L)
        metadataStore.linkRefund("ref_2", "cash_full_refund", 30_000L)
        metadataStore.linkRefund("ref_3", "cash_usd_scaled", 200L)
        metadataStore.recordMergedDuplicateLink("cash_dup_kept", "cash_dup_dropped")
        metadataStore.setOfflineFxRate(currencyCode = "USD", rateMicroInrPerUnit = 85_000_000L)
        return metadataStore to customCategoryStore
    }

    @Test
    fun loadStateAppliesExclusionsSplitsRefundsMergedDuplicatesMerchantRulesFxScalingAndCustomCycle() =
        runBlocking {
            val inCycleNov18 = ZonedDateTime.parse("2026-11-18T11:00:00+05:30").toInstant().toEpochMilli()
            val (metadataStore, customCategoryStore) = seedWidgetParityStores(inCycleNov18)
            val widgetState =
                loadPassbookQuickAddWidgetState(
                    isUserUnlocked = true,
                    dependencies =
                        PassbookQuickAddWidgetDependencies(
                            vaultAuthSessionManager = newVaultAuth(appLockEnabled = false),
                            financeAuthSessionManager = newFinanceAuth(financeLockEnabled = false),
                            passbookPrivacyPreferencesStore = PassbookPrivacyPreferencesStore(db.appMetadataDao()),
                            passbookLocalMetadataStore = metadataStore,
                            passbookCustomCategoryStore = customCategoryStore,
                            nowEpochMs = nowEpochMs,
                            zoneId = zoneId,
                        ),
                )

            assertEquals(
                PassbookQuickAddWidgetState.Content(
                    totalSpendPaise = 145_000L,
                    monthCashSpendPaise = 145_000L,
                    monthCashEntryCount = 4,
                    unconvertedForeignEntryCount = 1,
                ),
                widgetState,
            )

            val vm =
                PassbookViewModel(
                    initialReferenceTimeMillis = nowEpochMs,
                    engine = PassbookLedgerEngine(),
                    financeAuthSessionManager = newFinanceAuth(financeLockEnabled = false),
                    defaultDispatcher = Dispatchers.Unconfined,
                    ioDispatcher = Dispatchers.Unconfined,
                    localMetadataStore = metadataStore,
                    customCategoryStore = customCategoryStore,
                )
            vm.ingestMessages(
                listOf(
                    PassbookSmsRecord(
                        smsId = "SMS-WIDGET-PARITY-1",
                        senderAddress = "AD-HDFCBK",
                        body =
                            "Amt Sent Rs.500.00 From HDFC Bank A/C *1234 To SWIGGY On 18-11-26 Ref 631812345678. Avl Bal Rs.25,000.00",
                        timestampEpochMillis = inCycleNov18,
                    ),
                ),
            )
            val vmManualCashPaise =
                vm.uiState.value.activePeriodSpendChartBuckets
                    .firstOrNull { it.key == "manual_cash" }
                    ?.amountPaise ?: 0L
            assertEquals(
                vmManualCashPaise,
                (widgetState as PassbookQuickAddWidgetState.Content).monthCashSpendPaise,
            )
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun refreshCollectorTracksExclusionsSplitsCycleDuplicatesRefundsAndMerchantRules() =
        runTest {
            val expensesFlow =
                MutableStateFlow(listOf(ManualCashExpense("cash_ref_1", "Office Shuttle", 30_000L, occurredAtEpochMillis = nowEpochMs)))
            val annotationsFlow = MutableStateFlow<Map<String, TransactionAnnotation>>(emptyMap())
            val startDayFlow = MutableStateFlow(1)
            val mergedLinksFlow = MutableStateFlow<List<PassbookDuplicateMergeLink>>(emptyList())
            val refundLinksFlow = MutableStateFlow<List<RefundLink>>(emptyList())
            val patternRulesFlow = MutableStateFlow<List<PassbookMerchantPatternRule>>(emptyList())
            val exactRuleActionsFlow = MutableStateFlow<Map<String, PassbookMerchantRuleActions>>(emptyMap())
            val refreshCount = AtomicInteger(0)

            val job =
                launch {
                    collectPassbookQuickAddWidgetRefreshes(
                        manualCashExpensesFlow = expensesFlow,
                        annotationsFlow = annotationsFlow,
                        financialMonthStartDayFlow = startDayFlow,
                        mergedDuplicateLinksFlow = mergedLinksFlow,
                        refundLinksFlow = refundLinksFlow,
                        merchantPatternRulesFlow = patternRulesFlow,
                        exactMerchantRuleActionsFlow = exactRuleActionsFlow,
                        debounceMs = WIDGET_THREADS_DEBOUNCE_MS,
                        onRefresh = { refreshCount.incrementAndGet() },
                    )
                }
            runCurrent()
            assertEquals(0, refreshCount.get())

            val mutations =
                listOf<() -> Unit>(
                    { annotationsFlow.value = mapOf("cash_ref_1" to TransactionAnnotation("cash_ref_1", excludedFromSpend = true)) },
                    {
                        annotationsFlow.value =
                            mapOf(
                                "cash_ref_1" to TransactionAnnotation("cash_ref_1", excludeFromSpendOverride = false),
                            )
                    },
                    { annotationsFlow.value = mapOf("cash_ref_1" to TransactionAnnotation("cash_ref_1", personalSharePaise = 15_000L)) },
                    { startDayFlow.value = 15 },
                    { mergedLinksFlow.value = listOf(PassbookDuplicateMergeLink("sms_1", "cash_ref_1", nowEpochMs)) },
                    { refundLinksFlow.value = listOf(RefundLink("ref_1", "cash_ref_1", 5_000L)) },
                    { patternRulesFlow.value = listOf(PassbookMerchantPatternRule("office", excludeFromSpend = true)) },
                    { exactRuleActionsFlow.value = mapOf("office shuttle" to PassbookMerchantRuleActions(excludeFromSpend = true)) },
                )
            mutations.forEachIndexed { index, mutate ->
                mutate()
                advanceTimeBy(WIDGET_THREADS_DEBOUNCE_MS + 50L)
                runCurrent()
                assertEquals(index + 1, refreshCount.get())
            }
            job.cancel()
        }

    @Test
    fun summaryViewsWrapUpToTwoLinesHideDuplicateTalkBackLabelAndBindRootClickTarget() {
        val contentState =
            PassbookQuickAddWidgetState.Content(
                totalSpendPaise = 123_450L,
                monthCashSpendPaise = 123_450L,
                monthCashEntryCount = 4,
            )
        val inflated =
            PassbookQuickAddWidgetRenderer
                .buildRemoteViews(context, contentState)
                .apply(context, FrameLayout(context))

        assertTrue(
            "widget_passbook_root must bind open-Passbook click listener on outer padding",
            inflated.findViewById<View>(R.id.widget_passbook_root).hasOnClickListeners(),
        )
        assertTrue(
            "widget_passbook_add_cash_button must keep its independent click listener",
            inflated.findViewById<View>(R.id.widget_passbook_add_cash_button).hasOnClickListeners(),
        )

        val spendLabel = inflated.findViewById<TextView>(R.id.widget_passbook_spend_label)
        val spendAmount = inflated.findViewById<TextView>(R.id.widget_passbook_spend_amount)
        val entryCount = inflated.findViewById<TextView>(R.id.widget_passbook_entry_count)

        assertEquals(2, spendLabel.maxLines)
        assertEquals(2, spendAmount.maxLines)
        assertEquals(2, entryCount.maxLines)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, spendLabel.importantForAccessibility)

        val expectedFormatted = InrCurrencyFormatter.formatRupeesFromPaise(123_450L)
        assertEquals(
            context.getString(R.string.widget_passbook_month_spend_cd, expectedFormatted),
            spendAmount.contentDescription?.toString(),
        )

        for (redactedState in listOf(
            PassbookQuickAddWidgetState.Locked,
            PassbookQuickAddWidgetState.PreviewsHidden,
            PassbookQuickAddWidgetState.BalancesHidden,
            PassbookQuickAddWidgetState.LoadError,
        )) {
            val redactedInflated =
                PassbookQuickAddWidgetRenderer
                    .buildRemoteViews(context, redactedState)
                    .apply(context, FrameLayout(context))
            assertNull(
                "Spend amount contentDescription must be cleared in $redactedState",
                redactedInflated.findViewById<TextView>(R.id.widget_passbook_spend_amount).contentDescription,
            )
            assertTrue(
                "widget_passbook_root must have click listener in $redactedState",
                redactedInflated.findViewById<View>(R.id.widget_passbook_root).hasOnClickListeners(),
            )
        }
    }

    @Test
    fun widgetIntentsRouteHeaderToPassbookAndAddCashButtonToPassbookAddCash() {
        val headerIntent = PassbookQuickAddWidgetRenderer.buildOpenPassbookIntent(context)
        assertEquals(MainActivity::class.java.name, headerIntent.component?.className)
        assertEquals(
            NotificationActionContract.DESTINATION_PASSBOOK,
            headerIntent.getStringExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION),
        )

        val addCashIntent = PassbookQuickAddWidgetRenderer.buildAddCashIntent(context)
        assertEquals(MainActivity::class.java.name, addCashIntent.component?.className)
        assertEquals(
            NotificationActionContract.DESTINATION_PASSBOOK_ADD_CASH,
            addCashIntent.getStringExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION),
        )

        val minTouchTargetPx = (48 * context.resources.displayMetrics.density).toInt()
        val inflated =
            PassbookQuickAddWidgetRenderer
                .buildRemoteViews(context, PassbookQuickAddWidgetState.Empty)
                .apply(context, FrameLayout(context))
        assertTrue(inflated.findViewById<View>(R.id.widget_passbook_header).minimumHeight >= minTouchTargetPx)
        assertTrue(inflated.findViewById<View>(R.id.widget_passbook_add_cash_button).minimumHeight >= minTouchTargetPx)
        assertTrue(inflated.findViewById<View>(R.id.widget_passbook_add_cash_button).minimumWidth >= minTouchTargetPx)
    }

    @Test
    fun erasureCleanupResetsWidgetToEmptyAndCoalescedBroadcastsFinishPendingResults() =
        runBlocking {
            val appWidgetManager = AppWidgetManager.getInstance(context)
            val shadowWidgetManager = Shadows.shadowOf(appWidgetManager)
            PassbookQuickAddWidgetProvider.testStateLoader = { PassbookQuickAddWidgetState.Empty }
            val widgetId =
                shadowWidgetManager.createWidget(
                    PassbookQuickAddWidgetProvider::class.java,
                    R.layout.widget_passbook_quick_add,
                )
            withTimeout(5_000L) {
                PassbookQuickAddWidgetProvider.activeUpdateJobForTesting?.join()
            }

            val firstStarted = CompletableDeferred<Unit>()
            val releaseLast = CompletableDeferred<Unit>()
            val startedCount = AtomicInteger(0)
            val completedCount = AtomicInteger(0)

            PassbookQuickAddWidgetProvider.testStateLoader = { _ ->
                if (startedCount.incrementAndGet() == 1) {
                    firstStarted.complete(Unit)
                }
                releaseLast.await()
                completedCount.incrementAndGet()
                PassbookQuickAddWidgetState.Empty
            }

            val pendingResults = mutableListOf<BroadcastReceiver.PendingResult>()
            val updateIntent =
                Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE).apply {
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, intArrayOf(widgetId))
                }

            repeat(4) { index ->
                val provider = PassbookQuickAddWidgetProvider()
                val pendingResult = createPendingResult(Activity.RESULT_OK)
                attachPendingResult(provider, pendingResult)
                pendingResults += pendingResult
                provider.onReceive(context, updateIntent)
                if (index == 0) {
                    withTimeout(2_000L) { firstStarted.await() }
                }
            }

            releaseLast.complete(Unit)
            withTimeout(5_000L) {
                PassbookQuickAddWidgetProvider.activeUpdateJobForTesting?.join()
            }

            val deadline = System.currentTimeMillis() + 3_000L
            while (pendingResults.any { !isPendingResultFinished(it) } && System.currentTimeMillis() < deadline) {
                Thread.sleep(10L)
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            pendingResults.forEachIndexed { idx, result ->
                assertTrue("PendingResult #$idx must finish even when superseded", isPendingResultFinished(result))
            }
            assertEquals(1, completedCount.get())

            PassbookQuickAddWidgetProvider.clearWidgetsForErasure(context)
            val clearedView = shadowWidgetManager.getViewFor(widgetId)
            assertEquals(View.VISIBLE, clearedView.findViewById<View>(R.id.widget_passbook_empty_container).visibility)
            assertEquals(View.GONE, clearedView.findViewById<View>(R.id.widget_passbook_content_container).visibility)
        }

    @Test
    fun destinationPassbookAddCashColdStartOpensPassbookAndManualCashEditor() {
        prepareActivityTestState()
        val intent =
            Intent(app, MainActivity::class.java).apply {
                putExtra(
                    NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION,
                    NotificationActionContract.DESTINATION_PASSBOOK_ADD_CASH,
                )
            }
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            waitForTag(PassbookManualCashTestTags.DIALOG_SHEET)
            composeRule.onNodeWithTag(PassbookManualCashTestTags.DIALOG_SHEET).assertIsDisplayed()
            scenario.onActivity { activity ->
                assertFalse(
                    "DESTINATION_PASSBOOK_ADD_CASH extra must be cleared once consumed",
                    activity.intent.hasExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION),
                )
            }
        }
    }

    @Test
    fun destinationPassbookAddCashWarmStartWaitsBehindAppLockThenOpensManualCashEditor() {
        val auth = prepareActivityTestState()
        auth.setAppLockEnabled(true)
        auth.lockSession()
        runBlocking { auth.flushPendingPersistence() }

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            waitForTag(AppLockTestTags.GATE_OVERLAY)
            val warmIntent =
                Intent(app, MainActivity::class.java).apply {
                    putExtra(
                        NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION,
                        NotificationActionContract.DESTINATION_PASSBOOK_ADD_CASH,
                    )
                }
            controller.newIntent(warmIntent)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            composeRule.waitForIdle()

            composeRule.onNodeWithTag(AppLockTestTags.GATE_OVERLAY).assertIsDisplayed()
            assertTrue(
                "Manual cash sheet must NOT open while Whole-App Lock is active",
                composeRule.onAllNodesWithTag(PassbookManualCashTestTags.DIALOG_SHEET).fetchSemanticsNodes().isEmpty(),
            )
            assertTrue(
                controller.get().intent.hasExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION),
            )

            auth.unlockAppWithBiometricSuccess()
            waitForTag(PassbookManualCashTestTags.DIALOG_SHEET)
            composeRule.onNodeWithTag(PassbookManualCashTestTags.DIALOG_SHEET).assertIsDisplayed()
            assertFalse(
                controller.get().intent.hasExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION),
            )
        } finally {
            controller.pause().stop().destroy()
            auth.unlockAppWithBiometricSuccess()
            auth.setAppLockEnabled(false)
            runBlocking { auth.flushPendingPersistence() }
        }
    }

    private suspend fun assertLockedState(
        isUserUnlocked: Boolean,
        vaultAuth: VaultAuthSessionManager,
        financeAuth: FinanceAuthSessionManager,
        metadataStore: InMemoryPassbookLocalMetadataStore,
    ) {
        val state =
            loadPassbookQuickAddWidgetState(
                isUserUnlocked = isUserUnlocked,
                dependencies =
                    PassbookQuickAddWidgetDependencies(
                        vaultAuthSessionManager = vaultAuth,
                        financeAuthSessionManager = financeAuth,
                        passbookPrivacyPreferencesStore = PassbookPrivacyPreferencesStore(db.appMetadataDao()),
                        passbookLocalMetadataStore = metadataStore,
                        nowEpochMs = nowEpochMs,
                        zoneId = zoneId,
                    ),
            )
        assertEquals(PassbookQuickAddWidgetState.Locked, state)
    }

    private fun assertRedactedWidgetView(
        inflated: View,
        expectedTitle: String,
        expectedSubtitle: String,
    ) {
        assertEquals(View.VISIBLE, inflated.findViewById<View>(R.id.widget_passbook_redacted_container).visibility)
        assertEquals(View.GONE, inflated.findViewById<View>(R.id.widget_passbook_empty_container).visibility)
        assertEquals(View.GONE, inflated.findViewById<View>(R.id.widget_passbook_content_container).visibility)
        assertEquals(expectedTitle, inflated.findViewById<TextView>(R.id.widget_passbook_redacted_title).text.toString())
        assertEquals(
            expectedSubtitle,
            inflated.findViewById<TextView>(R.id.widget_passbook_redacted_subtitle).text.toString(),
        )
        assertEquals("", inflated.findViewById<TextView>(R.id.widget_passbook_spend_amount).text.toString())
        assertNull(inflated.findViewById<TextView>(R.id.widget_passbook_spend_amount).contentDescription)
        assertEquals("", inflated.findViewById<TextView>(R.id.widget_passbook_entry_count).text.toString())
    }

    private fun prepareActivityTestState(): VaultAuthSessionManager {
        Shadows.shadowOf(app).grantPermissions(
            Manifest.permission.READ_SMS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.RECEIVE_MMS,
            Manifest.permission.RECEIVE_WAP_PUSH,
            Manifest.permission.POST_NOTIFICATIONS,
        )
        val roleManager = app.getSystemService(RoleManager::class.java)!!
        Shadows.shadowOf(roleManager).addAvailableRole(RoleManager.ROLE_SMS)
        Shadows.shadowOf(roleManager).addHeldRole(RoleManager.ROLE_SMS)
        val onboardingStore = (app as PrivateSmsApplication).onboardingStateStoreProvider.get()
        val auth =
            EntryPointAccessors
                .fromApplication(app, NotificationActionEntryPoint::class.java)
                .vaultAuthSessionManager()
        runBlocking {
            onboardingStore.markOnboardingCompleted()
            auth.awaitHydration()
        }
        return auth
    }

    private fun waitForTag(tag: String) {
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
    }

    private fun fixedPreviewStore(mode: NotificationPreviewPrivacyMode): NotificationPreviewPreferencesStore =
        object : NotificationPreviewPreferencesStore {
            override fun observeMode(): Flow<NotificationPreviewPrivacyMode> = flowOf(mode)

            override suspend fun getMode(): NotificationPreviewPrivacyMode = mode
        }

    private fun throwingPreviewStore(error: Throwable): NotificationPreviewPreferencesStore =
        object : NotificationPreviewPreferencesStore {
            override fun observeMode(): Flow<NotificationPreviewPrivacyMode> = throw error

            override suspend fun getMode(): NotificationPreviewPrivacyMode = throw error
        }

    private fun newVaultAuth(appLockEnabled: Boolean): VaultAuthSessionManager =
        VaultAuthSessionManager(
            pinStore = InMemoryVaultPinStore(),
            ioDispatcher = Dispatchers.Unconfined,
        ).apply { setAppLockEnabled(appLockEnabled) }

    private fun newFinanceAuth(financeLockEnabled: Boolean): FinanceAuthSessionManager =
        FinanceAuthSessionManager(
            pinStore = InMemoryFinancePinStore(),
            ioDispatcher = Dispatchers.Unconfined,
        ).apply { setFinanceLockEnabled(financeLockEnabled) }

    private fun newVaultAuthWithReadError(): VaultAuthSessionManager =
        VaultAuthSessionManager(
            pinStore =
                object : VaultPinStore {
                    override val policy: VaultPinKeyPolicy = VaultPinKeyPolicy()

                    override fun read(): VaultPinRecord = throw IOException("keystore read failure")

                    override fun write(record: VaultPinRecord) = Unit

                    override fun clear() = Unit
                },
            ioDispatcher = Dispatchers.Unconfined,
        )

    private fun newFinanceAuthWithReadError(): FinanceAuthSessionManager =
        FinanceAuthSessionManager(
            pinStore =
                object : FinancePinStore {
                    override val policy: FinancePinKeyPolicy = FinancePinKeyPolicy()

                    override fun read(): FinancePinRecord = throw IOException("keystore read failure")

                    override fun write(record: FinancePinRecord) = Unit

                    override fun clear() = Unit
                },
            ioDispatcher = Dispatchers.Unconfined,
        )

    private fun createPendingResult(resultCode: Int): BroadcastReceiver.PendingResult =
        ReflectionHelpers.callConstructor(
            BroadcastReceiver.PendingResult::class.java,
            ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, resultCode),
            ReflectionHelpers.ClassParameter.from(String::class.java, null),
            ReflectionHelpers.ClassParameter.from(Bundle::class.java, null),
            ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, 0),
            ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, false),
            ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, false),
            ReflectionHelpers.ClassParameter.from(IBinder::class.java, null),
            ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, 0),
            ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, 0),
        )

    private fun attachPendingResult(
        receiver: BroadcastReceiver,
        pendingResult: BroadcastReceiver.PendingResult,
    ) {
        ReflectionHelpers.setField(BroadcastReceiver::class.java, receiver, "mPendingResult", pendingResult)
    }

    private fun isPendingResultFinished(pendingResult: BroadcastReceiver.PendingResult): Boolean {
        val shadow = Shadow.extract<ShadowBroadcastPendingResult>(pendingResult)
        return shadow.future.isDone
    }
}
