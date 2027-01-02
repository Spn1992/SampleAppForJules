package com.mysmsapp.privatesms

import android.app.Activity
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
import android.os.UserManager
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PassbookPrivacyPreferencesStore
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderPaymentEntity
import com.mysmsapp.privatesms.core.database.ReminderPaymentSource
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBroadcastPendingResult
import org.robolectric.util.ReflectionHelpers
import java.io.IOException
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

@Suppress("LargeClass")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class UpcomingBillsWidgetTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }

    @After
    fun tearDown() {
        UpcomingBillsWidgetProvider.testStateLoader = null
        InboxUnreadWidgetProvider.testStateLoader = null
        db.close()
    }

    @Test
    fun manifestDeclaresExportedUpcomingBillsWidgetProviderWithMetadata() {
        val pm = context.packageManager
        val intent = Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE).setPackage(context.packageName)
        val receivers = pm.queryBroadcastReceivers(intent, PackageManager.GET_META_DATA)
        val match = receivers.firstOrNull { it.activityInfo.name == UpcomingBillsWidgetProvider::class.java.name }
        assertNotNull("UpcomingBillsWidgetProvider must be registered for APPWIDGET_UPDATE", match)
        assertTrue("UpcomingBillsWidgetProvider must be exported", match!!.activityInfo.exported)
        val metaRes = match.activityInfo.metaData?.getInt(AppWidgetManager.META_DATA_APPWIDGET_PROVIDER, 0) ?: 0
        assertEquals(R.xml.upcoming_bills_widget_info, metaRes)
    }

    @Test
    fun loadStateAggregatesActiveBillsPartialPaymentsOverdueCountAndSortsEarliestFirst() =
        runBlocking {
            val now = 1_760_000_000_000L
            val dayMs = 24L * 60L * 60L * 1000L
            seedActiveBillsAndNonBills(now, dayMs)

            val state =
                loadUpcomingBillsWidgetState(
                    isUserUnlocked = true,
                    dependencies =
                        UpcomingBillsWidgetDependencies(
                            vaultAuthSessionManager = newVaultAuth(appLockEnabled = false),
                            financeAuthSessionManager = newFinanceAuth(financeLockEnabled = false),
                            reminderScheduleDao = db.reminderScheduleDao(),
                            passbookPrivacyPreferencesStore = PassbookPrivacyPreferencesStore(db.appMetadataDao()),
                            nowEpochMs = now,
                        ),
                )

            assertTrue("Expected Content state, got $state", state is UpcomingBillsWidgetState.Content)
            val content = state as UpcomingBillsWidgetState.Content
            assertEquals(6, content.unpaidBillsCount)
            assertEquals(2, content.overdueBillsCount)
            // Bill1: 150000 - 50000 = 100000; Bill2: 200000; Bill3: 300000; Bill4: 400000; Bill5: 500000; Bill6: 600000
            assertEquals(2_100_000L, content.unpaidBillsTotalPaise)
            assertFalse(content.hideBalances)
            assertEquals(MAX_UPCOMING_BILLS_WIDGET_ROWS, content.rows.size)
            assertEquals(
                listOf("bill-overdue-1", "bill-overdue-2", "bill-due-1", "bill-due-2", "bill-due-3"),
                content.rows.map { it.reminderId },
            )
            assertTrue(content.rows[0].isOverdue)
            assertEquals(100_000L, content.rows[0].remainingAmountPaise)
            assertTrue(content.rows[1].isOverdue)
            assertFalse(content.rows[2].isOverdue)
        }

    @Test
    fun directBootWholeAppLockAndFinanceLockFailClosedWithZeroBillLeakage() =
        runBlocking {
            val now = 1_760_000_000_000L
            db.reminderScheduleDao().upsertReminder(
                sampleBillReminder(
                    id = "bill-secret",
                    title = "Secret Electricity Bill",
                    dueEpochMs = now - 60_000L,
                    amountPaise = 456_700L,
                ),
            )
            assertLockedState(isUserUnlocked = false, vaultAuth = newVaultAuth(false), financeAuth = newFinanceAuth(false), now = now)
            assertLockedState(isUserUnlocked = true, vaultAuth = newVaultAuth(true), financeAuth = newFinanceAuth(false), now = now)
            assertLockedState(isUserUnlocked = true, vaultAuth = newVaultAuth(false), financeAuth = newFinanceAuth(true), now = now)
            assertLockedState(
                isUserUnlocked = true,
                vaultAuth = newVaultAuthWithReadError(),
                financeAuth = newFinanceAuth(false),
                now = now,
            )
            assertLockedState(
                isUserUnlocked = true,
                vaultAuth = newVaultAuth(false),
                financeAuth = newFinanceAuthWithReadError(),
                now = now,
            )

            val inflated =
                UpcomingBillsWidgetRenderer
                    .buildRemoteViews(context, UpcomingBillsWidgetState.Locked)
                    .apply(context, FrameLayout(context))
            assertRedactedBillsView(
                inflated = inflated,
                expectedTitle = context.getString(R.string.widget_bills_locked_title),
                expectedSubtitle = context.getString(R.string.widget_bills_locked_subtitle),
            )
        }

    private suspend fun assertLockedState(
        isUserUnlocked: Boolean,
        vaultAuth: VaultAuthSessionManager,
        financeAuth: FinanceAuthSessionManager,
        now: Long,
    ) {
        val state =
            loadUpcomingBillsWidgetState(
                isUserUnlocked = isUserUnlocked,
                dependencies =
                    UpcomingBillsWidgetDependencies(
                        vaultAuthSessionManager = vaultAuth,
                        financeAuthSessionManager = financeAuth,
                        reminderScheduleDao = db.reminderScheduleDao(),
                        passbookPrivacyPreferencesStore = PassbookPrivacyPreferencesStore(db.appMetadataDao()),
                        nowEpochMs = now,
                    ),
            )
        assertEquals(UpcomingBillsWidgetState.Locked, state)
    }

    @Test
    fun hideBalancesModeMasksHeaderTotalAndRowAmountsVisuallyAndInTalkBackLabels() =
        runBlocking {
            val now = 1_760_000_000_000L
            db.reminderScheduleDao().upsertReminder(
                sampleBillReminder(
                    id = "bill-1",
                    title = "Broadband Bill",
                    dueEpochMs = now + 86_400_000L,
                    amountPaise = 123_450L,
                ),
            )
            val privacyStore = PassbookPrivacyPreferencesStore(db.appMetadataDao())
            privacyStore.setHideBalancesDefault(enabled = true)

            val state =
                loadUpcomingBillsWidgetState(
                    isUserUnlocked = true,
                    dependencies =
                        UpcomingBillsWidgetDependencies(
                            vaultAuthSessionManager = newVaultAuth(appLockEnabled = false),
                            financeAuthSessionManager = newFinanceAuth(financeLockEnabled = false),
                            reminderScheduleDao = db.reminderScheduleDao(),
                            passbookPrivacyPreferencesStore = privacyStore,
                            nowEpochMs = now,
                        ),
                )
            assertTrue(state is UpcomingBillsWidgetState.Content)
            val content = state as UpcomingBillsWidgetState.Content
            assertTrue(content.hideBalances)

            val inflated =
                UpcomingBillsWidgetRenderer
                    .buildRemoteViews(context, content)
                    .apply(context, FrameLayout(context))

            val totalView = inflated.findViewById<TextView>(R.id.widget_bills_total_amount)
            assertEquals("₹•••••", totalView.text.toString())
            assertFalse(totalView.text.toString().contains("1,234"))
            assertEquals(
                context.getString(
                    R.string.widget_bills_total_remaining_cd,
                    context.getString(R.string.widget_bills_hidden_amount_cd),
                ),
                totalView.contentDescription.toString(),
            )
            assertFalse(totalView.contentDescription.toString().contains("1,234"))

            val row0Title = inflated.findViewById<TextView>(R.id.widget_bills_row_0_title)
            val row0Amount = inflated.findViewById<TextView>(R.id.widget_bills_row_0_amount)
            val row0Due = inflated.findViewById<TextView>(R.id.widget_bills_row_0_due)
            assertEquals("Broadband Bill", row0Title.text.toString())
            assertTrue(row0Due.text.toString().startsWith("Due "))
            assertEquals(View.VISIBLE, row0Amount.visibility)
            assertEquals("₹•••••", row0Amount.text.toString())
            assertEquals(
                context.getString(R.string.widget_bills_hidden_amount_cd),
                row0Amount.contentDescription.toString(),
            )
        }

    @Test
    fun emptyAndLoadErrorStatesReturnExpectedStatesAndRethrowCancellation() =
        runBlocking {
            val authVault = newVaultAuth(appLockEnabled = false)
            val authFinance = newFinanceAuth(financeLockEnabled = false)

            val emptyState =
                loadUpcomingBillsWidgetState(
                    isUserUnlocked = true,
                    dependencies =
                        UpcomingBillsWidgetDependencies(
                            vaultAuthSessionManager = authVault,
                            financeAuthSessionManager = authFinance,
                            reminderScheduleDao = db.reminderScheduleDao(),
                            passbookPrivacyPreferencesStore = PassbookPrivacyPreferencesStore(db.appMetadataDao()),
                        ),
                )
            assertEquals(UpcomingBillsWidgetState.Empty, emptyState)

            val errorState =
                loadUpcomingBillsWidgetState(
                    isUserUnlocked = true,
                    dependencies =
                        UpcomingBillsWidgetDependencies(
                            vaultAuthSessionManager = authVault,
                            financeAuthSessionManager = authFinance,
                            reminderScheduleDao = db.reminderScheduleDao(),
                            hideBalancesOverride = { throw IOException("prefs read failed") },
                        ),
                )
            assertEquals(UpcomingBillsWidgetState.LoadError, errorState)

            try {
                loadUpcomingBillsWidgetState(
                    isUserUnlocked = true,
                    dependencies =
                        UpcomingBillsWidgetDependencies(
                            vaultAuthSessionManager = authVault,
                            financeAuthSessionManager = authFinance,
                            reminderScheduleDao = db.reminderScheduleDao(),
                            hideBalancesOverride = { throw CancellationException("cancelled") },
                        ),
                )
                fail("Expected CancellationException to be rethrown")
            } catch (_: CancellationException) {
                // Expected cancellation propagation.
            }
        }

    @Test
    fun emptyAndLoadErrorStatesClearAllStaleHeaderAndRowSlots() {
        val contentState =
            UpcomingBillsWidgetState.Content(
                unpaidBillsCount = 2,
                overdueBillsCount = 1,
                unpaidBillsTotalPaise = 250_000L,
                hideBalances = false,
                rows =
                    listOf(
                        UpcomingBillWidgetRow(
                            reminderId = "b1",
                            displayTitle = "Electricity",
                            dueEpochMs = 1_760_000_000_000L,
                            remainingAmountPaise = 250_000L,
                            isOverdue = true,
                        ),
                    ),
            )
        val container = FrameLayout(context)
        val hostView = UpcomingBillsWidgetRenderer.buildRemoteViews(context, contentState).apply(context, container)
        assertEquals(View.VISIBLE, hostView.findViewById<View>(R.id.widget_bills_overdue_badge).visibility)

        UpcomingBillsWidgetRenderer.buildRemoteViews(context, UpcomingBillsWidgetState.Empty).reapply(context, hostView)
        assertEquals(View.VISIBLE, hostView.findViewById<View>(R.id.widget_bills_empty_container).visibility)
        assertEquals(View.GONE, hostView.findViewById<View>(R.id.widget_bills_rows_container).visibility)
        assertEquals(View.GONE, hostView.findViewById<View>(R.id.widget_bills_summary_row).visibility)
        assertEquals("", hostView.findViewById<TextView>(R.id.widget_bills_total_amount).text.toString())
        assertNull(hostView.findViewById<TextView>(R.id.widget_bills_total_amount).contentDescription)
        assertEquals("", hostView.findViewById<TextView>(R.id.widget_bills_overdue_badge).text.toString())
        assertNull(hostView.findViewById<TextView>(R.id.widget_bills_overdue_badge).contentDescription)
        assertEquals("", hostView.findViewById<TextView>(R.id.widget_bills_row_0_title).text.toString())
        assertEquals("", hostView.findViewById<TextView>(R.id.widget_bills_row_0_amount).text.toString())
        assertNull(hostView.findViewById<TextView>(R.id.widget_bills_row_0_amount).contentDescription)

        UpcomingBillsWidgetRenderer.buildRemoteViews(context, UpcomingBillsWidgetState.LoadError).reapply(context, hostView)
        assertRedactedBillsView(
            inflated = hostView,
            expectedTitle = context.getString(R.string.widget_bills_load_error_title),
            expectedSubtitle = context.getString(R.string.widget_bills_load_error_subtitle),
        )
    }

    @Test
    fun deepLinkIntentTargetsMainActivityRemindersDestinationAndTouchTargetsAre48dp() {
        val intent = UpcomingBillsWidgetRenderer.buildOpenRemindersIntent(context)
        assertEquals(ComponentName(context, MainActivity::class.java), intent.component)
        assertEquals(
            NotificationActionContract.DESTINATION_REMINDERS,
            intent.getStringExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION),
        )

        val minTouchTargetPx = (48 * context.resources.displayMetrics.density).toInt()
        val state =
            UpcomingBillsWidgetState.Content(
                unpaidBillsCount = 1,
                overdueBillsCount = 0,
                unpaidBillsTotalPaise = 50_000L,
                hideBalances = false,
                rows =
                    listOf(
                        UpcomingBillWidgetRow(
                            reminderId = "b1",
                            displayTitle = "Water Bill",
                            dueEpochMs = 1_760_000_000_000L,
                            remainingAmountPaise = 50_000L,
                            isOverdue = false,
                        ),
                    ),
            )
        val inflated = UpcomingBillsWidgetRenderer.buildRemoteViews(context, state).apply(context, FrameLayout(context))
        assertTrue(inflated.findViewById<View>(R.id.widget_bills_header).minimumHeight >= minTouchTargetPx)
        assertTrue(inflated.findViewById<View>(R.id.widget_bills_row_0).minimumHeight >= minTouchTargetPx)
    }

    @Test
    fun erasureCleanupClearsWidgetToEmptyAndCoalescedBroadcastsFinishPendingResults() =
        runBlocking {
            val appWidgetManager = AppWidgetManager.getInstance(context)
            val shadowWidgetManager = Shadows.shadowOf(appWidgetManager)
            UpcomingBillsWidgetProvider.testStateLoader = { UpcomingBillsWidgetState.Empty }
            val widgetId =
                shadowWidgetManager.createWidget(
                    UpcomingBillsWidgetProvider::class.java,
                    R.layout.widget_upcoming_bills,
                )
            withTimeout(5_000L) {
                UpcomingBillsWidgetProvider.activeUpdateJobForTesting?.join()
            }

            val firstStarted = CompletableDeferred<Unit>()
            val releaseLast = CompletableDeferred<Unit>()
            val startedCount = AtomicInteger(0)
            val completedCount = AtomicInteger(0)

            UpcomingBillsWidgetProvider.testStateLoader = { _ ->
                if (startedCount.incrementAndGet() == 1) {
                    firstStarted.complete(Unit)
                }
                releaseLast.await()
                completedCount.incrementAndGet()
                UpcomingBillsWidgetState.Empty
            }

            val pendingResults = mutableListOf<BroadcastReceiver.PendingResult>()
            val updateIntent =
                Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE).apply {
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, intArrayOf(widgetId))
                }

            repeat(4) { index ->
                val provider = UpcomingBillsWidgetProvider()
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
                UpcomingBillsWidgetProvider.activeUpdateJobForTesting?.join()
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

            // Verify clearWidgetsForErasure resets widget to Empty state
            UpcomingBillsWidgetProvider.clearWidgetsForErasure(context)
            val clearedView = shadowWidgetManager.getViewFor(widgetId)
            assertEquals(View.VISIBLE, clearedView.findViewById<View>(R.id.widget_bills_empty_container).visibility)
            assertEquals(View.GONE, clearedView.findViewById<View>(R.id.widget_bills_rows_container).visibility)
        }

    @Test
    fun previewPrivacyModeEnforcesPreviewsHiddenForRedactedModes() =
        runBlocking {
            val now = 1_760_000_000_000L
            db.reminderScheduleDao().upsertReminder(
                sampleBillReminder("bill-1", "Electricity", now + 86_400_000L, 120_000L),
            )
            val vaultAuth = newVaultAuth(appLockEnabled = false)
            val financeAuth = newFinanceAuth(financeLockEnabled = false)

            fun deps(store: NotificationPreviewPreferencesStore) =
                UpcomingBillsWidgetDependencies(
                    vaultAuthSessionManager = vaultAuth,
                    financeAuthSessionManager = financeAuth,
                    reminderScheduleDao = db.reminderScheduleDao(),
                    previewPreferencesStore = store,
                    nowEpochMs = now,
                )

            assertTrue(
                "SHOW_FULL_PREVIEWS must show Content",
                loadUpcomingBillsWidgetState(true, deps(fixedPreviewStore(NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS)))
                    is UpcomingBillsWidgetState.Content,
            )
            assertTrue(
                "HIDE_OTP_CODES must show Content",
                loadUpcomingBillsWidgetState(true, deps(fixedPreviewStore(NotificationPreviewPrivacyMode.HIDE_OTP_CODES)))
                    is UpcomingBillsWidgetState.Content,
            )
            assertEquals(
                UpcomingBillsWidgetState.PreviewsHidden,
                loadUpcomingBillsWidgetState(true, deps(fixedPreviewStore(NotificationPreviewPrivacyMode.SHOW_SENDER_ONLY))),
            )
            assertEquals(
                UpcomingBillsWidgetState.PreviewsHidden,
                loadUpcomingBillsWidgetState(true, deps(fixedPreviewStore(NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT))),
            )

            val inflated =
                UpcomingBillsWidgetRenderer
                    .buildRemoteViews(context, UpcomingBillsWidgetState.PreviewsHidden)
                    .apply(context, FrameLayout(context))
            assertRedactedBillsView(
                inflated = inflated,
                expectedTitle = context.getString(R.string.widget_bills_previews_hidden_title),
                expectedSubtitle = context.getString(R.string.widget_bills_previews_hidden_subtitle),
            )
        }

    @Test
    fun previewPrivacyModeFailsClosedToLoadErrorAndRethrowsCancellation() =
        runBlocking {
            val now = 1_760_000_000_000L
            val vaultAuth = newVaultAuth(appLockEnabled = false)
            val financeAuth = newFinanceAuth(financeLockEnabled = false)

            val errorState =
                loadUpcomingBillsWidgetState(
                    isUserUnlocked = true,
                    dependencies =
                        UpcomingBillsWidgetDependencies(
                            vaultAuthSessionManager = vaultAuth,
                            financeAuthSessionManager = financeAuth,
                            reminderScheduleDao = db.reminderScheduleDao(),
                            previewPreferencesStore = throwingPreviewStore(IOException("preview store read failed")),
                            nowEpochMs = now,
                        ),
                )
            assertEquals(UpcomingBillsWidgetState.LoadError, errorState)

            try {
                loadUpcomingBillsWidgetState(
                    isUserUnlocked = true,
                    dependencies =
                        UpcomingBillsWidgetDependencies(
                            vaultAuthSessionManager = vaultAuth,
                            financeAuthSessionManager = financeAuth,
                            reminderScheduleDao = db.reminderScheduleDao(),
                            previewPreferencesStore = throwingPreviewStore(CancellationException("cancelled")),
                            nowEpochMs = now,
                        ),
                )
                fail("Expected CancellationException to be rethrown")
            } catch (_: CancellationException) {
                // Expected cancellation propagation.
            }
        }

    @Test
    fun preRegisteredVaultBillsAreExcludedAndMalformedJsonFailsClosedToLoadError() =
        runBlocking {
            val now = 1_760_000_000_000L
            val dayMs = 24L * 60L * 60L * 1000L
            val preRegStore = VaultPreRegisteredContactsStore(db.appMetadataDao())
            preRegStore.registerContact(rawAddress = "+15550107788", nowMillis = now)
            val resolver = VaultMembershipResolver(db.vaultTrashDao(), preRegStore)

            db.reminderScheduleDao().upsertReminders(
                listOf(
                    sampleBillReminder("bill-prereg-sender", "Vaulted Card", now + dayMs, 400_000L)
                        .copy(conversationSender = "+1 (555) 010-7788"),
                    sampleBillReminder("bill-prereg-key", "Vaulted Loan", now + 2 * dayMs, 300_000L)
                        .copy(normalizedSenderKey = "+15550107788"),
                    sampleBillReminder("bill-public", "Public Electricity", now + 3 * dayMs, 150_000L)
                        .copy(conversationSender = "+15550199999"),
                    sampleBillReminder("bill-manual", "Manual Rent", now + 4 * dayMs, 250_000L),
                ),
            )

            val deps =
                UpcomingBillsWidgetDependencies(
                    vaultAuthSessionManager = newVaultAuth(appLockEnabled = false),
                    financeAuthSessionManager = newFinanceAuth(financeLockEnabled = false),
                    reminderScheduleDao = db.reminderScheduleDao(),
                    vaultMembershipResolver = resolver,
                    passbookPrivacyPreferencesStore = PassbookPrivacyPreferencesStore(db.appMetadataDao()),
                    nowEpochMs = now,
                )

            val filteredState = loadUpcomingBillsWidgetState(isUserUnlocked = true, dependencies = deps)
            assertTrue("Expected Content state, got $filteredState", filteredState is UpcomingBillsWidgetState.Content)
            val content = filteredState as UpcomingBillsWidgetState.Content
            assertEquals(2, content.unpaidBillsCount)
            assertEquals(400_000L, content.unpaidBillsTotalPaise)
            assertEquals(listOf("bill-public", "bill-manual"), content.rows.map { it.reminderId })

            // Malformed JSON must fail closed to LoadError
            db.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS,
                    metadataValue = "broken-json",
                    createdAtEpochMillis = now + 1L,
                    updatedAtEpochMillis = now + 1L,
                ),
            )
            val failClosedState = loadUpcomingBillsWidgetState(isUserUnlocked = true, dependencies = deps)
            assertEquals(UpcomingBillsWidgetState.LoadError, failClosedState)
        }

    @Test
    fun amountlessAndZeroRemainingBillsHideSummaryRowInsteadOfShowingZeroTotal() =
        runBlocking {
            val now = 1_760_000_000_000L
            db.reminderScheduleDao().upsertReminders(
                listOf(
                    sampleBillReminder("bill-no-amount", "Society Maintenance", now + 86_400_000L, null),
                    sampleBillReminder("bill-zero", "Zero Balance Bill", now + 172_800_000L, 0L),
                ),
            )

            val state =
                loadUpcomingBillsWidgetState(
                    isUserUnlocked = true,
                    dependencies =
                        UpcomingBillsWidgetDependencies(
                            vaultAuthSessionManager = newVaultAuth(appLockEnabled = false),
                            financeAuthSessionManager = newFinanceAuth(financeLockEnabled = false),
                            reminderScheduleDao = db.reminderScheduleDao(),
                            nowEpochMs = now,
                        ),
                )
            assertTrue(state is UpcomingBillsWidgetState.Content)
            val content = state as UpcomingBillsWidgetState.Content
            assertEquals(2, content.unpaidBillsCount)
            assertNull("Amountless/zero bills must have null unpaidBillsTotalPaise", content.unpaidBillsTotalPaise)

            val inflated =
                UpcomingBillsWidgetRenderer
                    .buildRemoteViews(context, content, nowEpochMs = now)
                    .apply(context, FrameLayout(context))
            assertEquals(View.GONE, inflated.findViewById<View>(R.id.widget_bills_summary_row).visibility)
            assertEquals("", inflated.findViewById<TextView>(R.id.widget_bills_total_amount).text.toString())
            assertEquals(View.VISIBLE, inflated.findViewById<View>(R.id.widget_bills_unpaid_count_badge).visibility)
            assertEquals("Society Maintenance", inflated.findViewById<TextView>(R.id.widget_bills_row_0_title).text.toString())
        }

    @Test
    fun rowClickIntentCarriesReminderIdAndRootAndRowsContainerHaveFallbackClickHandlers() {
        val rowIntent = UpcomingBillsWidgetRenderer.buildOpenRemindersIntent(context, reminderId = "bill-focus-42")
        assertEquals(
            NotificationActionContract.DESTINATION_REMINDERS,
            rowIntent.getStringExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION),
        )
        assertEquals("bill-focus-42", extractNotificationReminderIdFromIntent(rowIntent))

        clearNotificationDestinationIntentExtras(rowIntent)
        assertNull(rowIntent.getStringExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION))
        assertNull(extractNotificationReminderIdFromIntent(rowIntent))

        val state =
            UpcomingBillsWidgetState.Content(
                unpaidBillsCount = 1,
                overdueBillsCount = 0,
                unpaidBillsTotalPaise = 50_000L,
                hideBalances = false,
                rows =
                    listOf(
                        UpcomingBillWidgetRow(
                            reminderId = "bill-focus-42",
                            displayTitle = "Water Bill",
                            dueEpochMs = 1_760_000_000_000L,
                            remainingAmountPaise = 50_000L,
                            isOverdue = false,
                        ),
                    ),
            )
        val inflated = UpcomingBillsWidgetRenderer.buildRemoteViews(context, state).apply(context, FrameLayout(context))
        assertTrue(
            "widget_bills_root must have fallback click listener",
            inflated.findViewById<View>(R.id.widget_bills_root).hasOnClickListeners(),
        )
        assertTrue(
            "widget_bills_rows_container must have fallback click listener",
            inflated.findViewById<View>(R.id.widget_bills_rows_container).hasOnClickListeners(),
        )
        assertTrue(
            "Visible bill row must have click listener",
            inflated.findViewById<View>(R.id.widget_bills_row_0).hasOnClickListeners(),
        )
    }

    @Test
    fun formatBillDueStatusShowsRelativeUrgencyLabelsAndDisambiguatesDifferentCalendarYears() {
        val previousLocale = Locale.getDefault()
        Locale.setDefault(Locale.US)
        try {
            val utc = ZoneId.of("UTC")
            val now = ZonedDateTime.of(2026, 10, 10, 12, 0, 0, 0, utc).toInstant().toEpochMilli()
            val todayLater = ZonedDateTime.of(2026, 10, 10, 18, 0, 0, 0, utc).toInstant().toEpochMilli()
            val todayEarlier = ZonedDateTime.of(2026, 10, 10, 8, 0, 0, 0, utc).toInstant().toEpochMilli()
            val tomorrow = ZonedDateTime.of(2026, 10, 11, 12, 0, 0, 0, utc).toInstant().toEpochMilli()
            val sameYearFuture = ZonedDateTime.of(2026, 10, 20, 12, 0, 0, 0, utc).toInstant().toEpochMilli()
            val nextYearFuture = ZonedDateTime.of(2027, 1, 5, 12, 0, 0, 0, utc).toInstant().toEpochMilli()
            val overdueOneDay = ZonedDateTime.of(2026, 10, 9, 12, 0, 0, 0, utc).toInstant().toEpochMilli()
            val overdueThreeDays = ZonedDateTime.of(2026, 10, 7, 12, 0, 0, 0, utc).toInstant().toEpochMilli()
            val priorYearOverdue = ZonedDateTime.of(2025, 12, 28, 12, 0, 0, 0, utc).toInstant().toEpochMilli()

            assertEquals("Due today", formatBillDueStatus(context, todayLater, isOverdue = false, nowEpochMs = now, zoneId = utc))
            assertEquals("Overdue · Today", formatBillDueStatus(context, todayEarlier, isOverdue = true, nowEpochMs = now, zoneId = utc))
            assertEquals("Due tomorrow", formatBillDueStatus(context, tomorrow, isOverdue = false, nowEpochMs = now, zoneId = utc))
            assertEquals("Due Oct 20", formatBillDueStatus(context, sameYearFuture, isOverdue = false, nowEpochMs = now, zoneId = utc))
            assertEquals("Due Jan 5, 2027", formatBillDueStatus(context, nextYearFuture, isOverdue = false, nowEpochMs = now, zoneId = utc))
            assertEquals(
                "Overdue by 1 day · Oct 9",
                formatBillDueStatus(context, overdueOneDay, isOverdue = true, nowEpochMs = now, zoneId = utc),
            )
            assertEquals(
                "Overdue by 3 days · Oct 7",
                formatBillDueStatus(context, overdueThreeDays, isOverdue = true, nowEpochMs = now, zoneId = utc),
            )
            val priorYearLabel = formatBillDueStatus(context, priorYearOverdue, isOverdue = true, nowEpochMs = now, zoneId = utc)
            assertTrue("Expected year 2025 in '$priorYearLabel'", priorYearLabel.contains("2025"))
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun directBootLockedRedactsSynchronouslyAndProviderHooksStayIsolatedFromInboxWidget() =
        runBlocking {
            val userManager = context.getSystemService(UserManager::class.java)
            val shadowUserManager = Shadows.shadowOf(userManager)
            shadowUserManager.setUserUnlocked(false)
            try {
                val appWidgetManager = AppWidgetManager.getInstance(context)
                val shadowWidgetManager = Shadows.shadowOf(appWidgetManager)
                val widgetId =
                    shadowWidgetManager.createWidget(
                        UpcomingBillsWidgetProvider::class.java,
                        R.layout.widget_upcoming_bills,
                    )
                val view = shadowWidgetManager.getViewFor(widgetId)
                assertEquals(View.VISIBLE, view.findViewById<View>(R.id.widget_bills_locked_container).visibility)
                assertNull("Direct Boot locked update must not launch async job", UpcomingBillsWidgetProvider.activeUpdateJobForTesting)
            } finally {
                shadowUserManager.setUserUnlocked(true)
            }

            // Per-provider isolation of testStateLoader and activeUpdateJobForTesting
            val billsGate = CompletableDeferred<Unit>()
            UpcomingBillsWidgetProvider.testStateLoader = {
                billsGate.await()
                UpcomingBillsWidgetState.Empty
            }
            assertNull("Setting UpcomingBills testStateLoader must not leak to InboxUnread", InboxUnreadWidgetProvider.testStateLoader)

            val appWidgetManager = AppWidgetManager.getInstance(context)
            val shadowWidgetManager = Shadows.shadowOf(appWidgetManager)
            val billsId =
                shadowWidgetManager.createWidget(
                    UpcomingBillsWidgetProvider::class.java,
                    R.layout.widget_upcoming_bills,
                )
            val billsJob = UpcomingBillsWidgetProvider.activeUpdateJobForTesting
            assertNotNull("UpcomingBills job should be active while suspended", billsJob)
            assertNull(
                "InboxUnread job must remain null when only UpcomingBills updates",
                InboxUnreadWidgetProvider.activeUpdateJobForTesting,
            )

            // Erasure on InboxUnread must not cancel UpcomingBills job
            InboxUnreadWidgetProvider.clearWidgetsForErasure(context)
            assertTrue("InboxUnread erasure must not cancel UpcomingBills job", billsJob!!.isActive)

            billsGate.complete(Unit)
            withTimeout(5_000L) {
                billsJob.join()
            }
            assertNotNull(shadowWidgetManager.getViewFor(billsId))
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

    private suspend fun seedActiveBillsAndNonBills(
        now: Long,
        dayMs: Long,
    ) {
        val dao = db.reminderScheduleDao()
        dao.upsertReminders(
            listOf(
                sampleBillReminder("bill-due-3", "Gas Bill", now + 5 * dayMs, 500_000L),
                sampleBillReminder("bill-overdue-2", "Credit Card", now - 1 * dayMs, 200_000L),
                sampleBillReminder("bill-due-1", "Internet", now + 1 * dayMs, 300_000L),
                sampleBillReminder("bill-overdue-1", "Electricity", now - 3 * dayMs, 150_000L),
                sampleBillReminder("bill-due-4", "Insurance", now + 10 * dayMs, 600_000L),
                sampleBillReminder("bill-due-2", "Water", now + 2 * dayMs, 400_000L),
                // Non-active or non-bill reminders that must be excluded
                sampleBillReminder("bill-completed", "Paid Rent", now - 2 * dayMs, 999_900L, ReminderStatus.COMPLETED),
                sampleBillReminder("bill-suggested", "Suggested Bill", now + dayMs, 888_800L, ReminderStatus.SUGGESTED),
                sampleBillReminder("travel-1", "Flight", now + dayMs, 777_700L).copy(reminderType = ReminderType.TRAVEL.name),
            ),
        )
        // Partial payment on bill-overdue-1 for the current cycle (reduces 150_000 -> 100_000)
        dao.insertReminderPaymentIgnoreConflict(
            ReminderPaymentEntity(
                paymentId = "pay-1",
                reminderId = "bill-overdue-1",
                amountPaise = 50_000L,
                paidAtEpochMillis = now - 10_000L,
                sourceType = ReminderPaymentSource.MANUAL,
                cycleEventEpochMillis = now - 3 * dayMs,
                createdAtEpochMillis = now - 10_000L,
            ),
        )
    }

    private fun sampleBillReminder(
        id: String,
        title: String,
        dueEpochMs: Long,
        amountPaise: Long?,
        status: ReminderStatus = ReminderStatus.ACTIVE,
    ): ReminderEntity =
        ReminderEntity(
            reminderId = id,
            reminderType = ReminderType.BILL.name,
            title = title,
            eventEpochMillis = dueEpochMs,
            amountPaise = amountPaise,
            status = status.name,
            createdAtEpochMillis = 1_750_000_000_000L,
            updatedAtEpochMillis = 1_750_000_000_000L,
        )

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

    private fun assertRedactedBillsView(
        inflated: View,
        expectedTitle: String,
        expectedSubtitle: String,
    ) {
        assertEquals(View.VISIBLE, inflated.findViewById<View>(R.id.widget_bills_locked_container).visibility)
        assertEquals(View.GONE, inflated.findViewById<View>(R.id.widget_bills_empty_container).visibility)
        assertEquals(View.GONE, inflated.findViewById<View>(R.id.widget_bills_rows_container).visibility)
        assertEquals(View.GONE, inflated.findViewById<View>(R.id.widget_bills_summary_row).visibility)
        assertEquals(View.GONE, inflated.findViewById<View>(R.id.widget_bills_unpaid_count_badge).visibility)
        assertEquals(View.GONE, inflated.findViewById<View>(R.id.widget_bills_overdue_badge).visibility)
        assertEquals(expectedTitle, inflated.findViewById<TextView>(R.id.widget_bills_locked_title).text.toString())
        assertEquals(expectedSubtitle, inflated.findViewById<TextView>(R.id.widget_bills_locked_subtitle).text.toString())
        assertEquals("", inflated.findViewById<TextView>(R.id.widget_bills_total_amount).text.toString())
        assertNull(inflated.findViewById<TextView>(R.id.widget_bills_total_amount).contentDescription)
        assertEquals("", inflated.findViewById<TextView>(R.id.widget_bills_row_0_title).text.toString())
        assertEquals("", inflated.findViewById<TextView>(R.id.widget_bills_row_0_amount).text.toString())
        assertEquals("", inflated.findViewById<TextView>(R.id.widget_bills_row_0_due).text.toString())
    }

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
