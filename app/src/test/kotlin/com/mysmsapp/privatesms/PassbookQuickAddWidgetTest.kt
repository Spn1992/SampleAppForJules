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
import com.mysmsapp.privatesms.core.database.PassbookPrivacyPreferencesStore
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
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
import com.mysmsapp.privatesms.feature.finance.InMemoryPassbookLocalMetadataStore
import com.mysmsapp.privatesms.feature.finance.ManualCashExpense
import com.mysmsapp.privatesms.feature.finance.PassbookManualCashTestTags
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
