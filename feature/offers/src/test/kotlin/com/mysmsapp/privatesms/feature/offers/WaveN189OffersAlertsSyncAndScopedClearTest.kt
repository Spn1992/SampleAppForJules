package com.mysmsapp.privatesms.feature.offers

import android.Manifest
import android.app.Application
import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
import com.mysmsapp.privatesms.core.database.ExtractedOfferStatus
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN189OffersAlertsSyncAndScopedClearTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var database: PrivateSmsDatabase
    private val anchorNowMillis = 1_750_000_000_000L

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val context = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        database.close()
    }

    @Test
    @Suppress("LongMethod")
    fun setAutoRemindBookmarkedOffers_reconcilesAllBookmarkedOffers_onDisableAndReEnable() =
        runBlocking {
            val activeFutureOne =
                sampleEntity(
                    id = "offer-swiggy",
                    merchant = "Swiggy",
                    coupon = "SWIGGY100",
                    expiryEpochMillis = anchorNowMillis + 48L * 3_600_000L,
                    status = ExtractedOfferStatus.ACTIVE,
                )
            val activeFutureTwo =
                sampleEntity(
                    id = "offer-myntra",
                    merchant = "Myntra",
                    coupon = "MYNTRA20",
                    expiryEpochMillis = anchorNowMillis + 72L * 3_600_000L,
                    status = ExtractedOfferStatus.ACTIVE,
                )
            val usedOffer =
                sampleEntity(
                    id = "offer-used",
                    merchant = "Uber",
                    coupon = "UBER50",
                    expiryEpochMillis = anchorNowMillis + 48L * 3_600_000L,
                    status = ExtractedOfferStatus.USED,
                )
            val expiredOffer =
                sampleEntity(
                    id = "offer-expired",
                    merchant = "Zomato",
                    coupon = "OLD10",
                    expiryEpochMillis = anchorNowMillis - 60_000L,
                    status = ExtractedOfferStatus.ACTIVE,
                )
            val noExpiryOffer =
                sampleEntity(
                    id = "offer-no-expiry",
                    merchant = "Amazon",
                    coupon = null,
                    expiryEpochMillis = null,
                    status = ExtractedOfferStatus.ACTIVE,
                )
            seedOffers(listOf(activeFutureOne, activeFutureTwo, usedOffer, expiredOffer, noExpiryOffer))

            val bookmarkStore =
                InMemoryOfferBookmarkStore(
                    initialIds =
                        setOf(
                            activeFutureOne.offerId,
                            activeFutureTwo.offerId,
                            usedOffer.offerId,
                            expiredOffer.offerId,
                            noExpiryOffer.offerId,
                        ),
                )
            val scheduled = CopyOnWriteArrayList<OfferExpiryReminderRequest>()
            val cancelled = CopyOnWriteArrayList<String>()
            val viewModel =
                createViewModel(
                    bookmarkStore = bookmarkStore,
                    onSchedule = { scheduled.add(it) },
                    onCancel = { cancelled.add(it) },
                )

            withTimeout(5_000L) { viewModel.uiState.first { !it.isLoading } }

            // Disabling auto-alerts cancels pending deterministic reminders for ALL bookmarked offers
            viewModel.setAutoRemindBookmarkedOffers(false)
            withTimeout(5_000L) { viewModel.uiState.first { !it.autoRemindBookmarkedOffers } }
            val expectedCancelled =
                setOf(
                    OfferShareAndReminderHelper.deterministicReminderUuid(activeFutureOne.offerId),
                    OfferShareAndReminderHelper.deterministicReminderUuid(activeFutureTwo.offerId),
                    OfferShareAndReminderHelper.deterministicReminderUuid(usedOffer.offerId),
                    OfferShareAndReminderHelper.deterministicReminderUuid(expiredOffer.offerId),
                    OfferShareAndReminderHelper.deterministicReminderUuid(noExpiryOffer.offerId),
                )
            assertEquals(expectedCancelled, cancelled.toSet())
            assertNull(viewModel.uiState.value.errorMessage)

            // Re-enabling auto-alerts schedules ONLY eligible active, non-used, future-expiry bookmarks
            viewModel.setAutoRemindBookmarkedOffers(true)
            withTimeout(5_000L) { viewModel.uiState.first { it.autoRemindBookmarkedOffers } }
            val expectedScheduled =
                setOf(
                    OfferShareAndReminderHelper.deterministicReminderUuid(activeFutureOne.offerId),
                    OfferShareAndReminderHelper.deterministicReminderUuid(activeFutureTwo.offerId),
                )
            assertEquals(expectedScheduled, scheduled.map { it.reminderId }.toSet())
            assertNull(viewModel.uiState.value.errorMessage)
        }

    @Test
    @Suppress("LongMethod")
    fun reminderSyncFailures_surfaceRetryableErrorBanner_andRetryReRunsFailedSync() {
        val activeFuture =
            sampleEntity(
                id = "offer-retry-sync",
                merchant = "Swiggy",
                coupon = "SWIGGY150",
                expiryEpochMillis = anchorNowMillis + 48L * 3_600_000L,
                status = ExtractedOfferStatus.ACTIVE,
            )
        runBlocking { seedOffers(listOf(activeFuture)) }

        val bookmarkStore = InMemoryOfferBookmarkStore(initialIds = setOf(activeFuture.offerId))
        val shouldFailCancel = AtomicBoolean(true)
        val shouldFailSchedule = AtomicBoolean(true)
        val cancelled = CopyOnWriteArrayList<String>()
        val scheduled = CopyOnWriteArrayList<OfferExpiryReminderRequest>()
        val viewModel =
            createViewModel(
                bookmarkStore = bookmarkStore,
                onSchedule = { request ->
                    if (shouldFailSchedule.get()) {
                        throw IllegalStateException("Simulated schedule error")
                    }
                    scheduled.add(request)
                },
                onCancel = { reminderId ->
                    if (shouldFailCancel.get()) {
                        throw IllegalStateException("Simulated cancel error")
                    }
                    cancelled.add(reminderId)
                },
            )

        composeRule.setContent {
            MySmsTheme {
                OffersRoute(
                    onBackClick = {},
                    onOpenSourceSms = { _, _ -> },
                    viewModel = viewModel,
                    onScheduleExpiryReminder = { request ->
                        if (shouldFailSchedule.get()) {
                            throw IllegalStateException("Simulated schedule error")
                        }
                        scheduled.add(request)
                    },
                    onCancelExpiryReminder = { reminderId ->
                        if (shouldFailCancel.get()) {
                            throw IllegalStateException("Simulated cancel error")
                        }
                        cancelled.add(reminderId)
                    },
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000L) { !viewModel.uiState.value.isLoading }

        // Pausing alerts while canceller fails surfaces retryable error banner
        composeRule.onNodeWithTag(OffersTestTags.AUTO_REMIND_TOGGLE).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            viewModel.uiState.value.errorMessageRes == R.string.offers_error_reminder_sync &&
                viewModel.uiState.value.canRetryError
        }
        composeRule.onNodeWithTag(OffersTestTags.ERROR_BANNER).assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.ERROR_RETRY_BUTTON).assertIsDisplayed()

        // Fix canceller and tap Retry -> cancels reminder and clears error banner
        shouldFailCancel.set(false)
        composeRule.onNodeWithTag(OffersTestTags.ERROR_RETRY_BUTTON).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            viewModel.uiState.value.errorMessage == null && cancelled.size == 1
        }
        assertEquals(
            OfferShareAndReminderHelper.deterministicReminderUuid(activeFuture.offerId),
            cancelled[0],
        )

        // Enabling alerts while scheduler fails surfaces retryable error banner
        composeRule.onNodeWithTag(OffersTestTags.AUTO_REMIND_TOGGLE).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            viewModel.uiState.value.errorMessageRes == R.string.offers_error_reminder_sync &&
                viewModel.uiState.value.canRetryError
        }
        composeRule.onNodeWithTag(OffersTestTags.ERROR_BANNER).assertIsDisplayed()

        // Fix scheduler and tap Retry -> schedules reminder and clears error banner
        shouldFailSchedule.set(false)
        composeRule.onNodeWithTag(OffersTestTags.ERROR_RETRY_BUTTON).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            viewModel.uiState.value.errorMessage == null && scheduled.size == 1
        }
        assertEquals(
            OfferShareAndReminderHelper.deterministicReminderUuid(activeFuture.offerId),
            scheduled[0].reminderId,
        )
    }

    @Test
    fun alertsTopBarToggle_displaysVisibleLabelWithSwitchSemantics_andReflowsAt200PercentFontScale() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        OffersTopBar(
                            onBackClick = {},
                            autoRemindBookmarkedOffers = true,
                            onToggleAutoRemindBookmarkedOffers = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val topBarBounds = composeRule.onNodeWithTag(OffersTestTags.TOP_BAR).assertIsDisplayed().getUnclippedBoundsInRoot()
        val toggleNode = composeRule.onNodeWithTag(OffersTestTags.AUTO_REMIND_TOGGLE)
        toggleNode
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))

        composeRule.onNodeWithText("Alerts", useUnmergedTree = true).assertIsDisplayed()

        val toggleBounds = toggleNode.getUnclippedBoundsInRoot()
        assertTrue("Alerts toggle clipped past top bar right edge", toggleBounds.right <= topBarBounds.right)
    }

    @Test
    @Suppress("LongMethod")
    fun enablingAutoAlertsOnApi33Plus_requestsNotificationPermission_showsNoticeOnDeny_andEnablesOnGrant() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)

        val permissionRequests = AtomicInteger(0)
        val pendingPermissionCallback = AtomicReference<((Boolean) -> Unit)?>(null)
        val toggledValues = CopyOnWriteArrayList<Boolean>()

        composeRule.setContent {
            MySmsTheme {
                OffersScreen(
                    state =
                        OffersUiState(
                            isLoading = false,
                            autoRemindBookmarkedOffers = false,
                        ),
                    onBackClick = {},
                    onQueryChange = {},
                    onSelectFilter = {},
                    onSelectOffer = {},
                    onCopyCode = {},
                    onMarkAsUsed = {},
                    onMarkAsActive = {},
                    onDismissOffer = {},
                    onOpenSourceSms = { _, _ -> },
                    onToggleAutoRemindBookmarkedOffers = { toggledValues.add(it) },
                    onRequestNotificationPermission = { callback ->
                        pendingPermissionCallback.set(callback)
                        permissionRequests.incrementAndGet()
                    },
                )
            }
        }

        // Tap Alerts toggle while OFF and permission missing -> requests permission, does not enable yet
        composeRule.onNodeWithTag(OffersTestTags.AUTO_REMIND_TOGGLE).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            permissionRequests.get() == 1 && pendingPermissionCallback.get() != null
        }
        assertEquals(1, permissionRequests.get())
        assertTrue("Must not enable auto-alerts before permission is granted", toggledValues.isEmpty())

        // Deny permission -> stays OFF and shows actionable Settings notice
        composeRule.runOnUiThread { pendingPermissionCallback.getAndSet(null)?.invoke(false) }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("Settings").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue("Must remain disabled when permission is denied", toggledValues.isEmpty())
        composeRule.onNodeWithText("Settings").assertIsDisplayed()

        // Tap again and grant permission -> enables auto-alerts
        composeRule.onNodeWithTag(OffersTestTags.AUTO_REMIND_TOGGLE).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            permissionRequests.get() == 2 && pendingPermissionCallback.get() != null
        }
        assertEquals(2, permissionRequests.get())
        composeRule.runOnUiThread { pendingPermissionCallback.getAndSet(null)?.invoke(true) }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            toggledValues.toList() == listOf(true)
        }
        assertEquals(listOf(true), toggledValues.toList())
    }

    @Test
    @Suppress("LongMethod")
    fun clearExpiredWithActiveFilter_confirmsExactVisibleCount_dismissesOnlyVisible_andRestoresOnUndo() {
        val zomatoExpired =
            sampleEntity(
                id = "exp-zomato",
                merchant = "Zomato",
                coupon = "ZOM50",
                expiryEpochMillis = anchorNowMillis - 10_000L,
                status = ExtractedOfferStatus.ACTIVE,
            )
        val flipkartExpired =
            sampleEntity(
                id = "exp-flipkart",
                merchant = "Flipkart",
                coupon = "FLIP20",
                expiryEpochMillis = anchorNowMillis - 20_000L,
                status = ExtractedOfferStatus.ACTIVE,
            )
        val swiggyExpired =
            sampleEntity(
                id = "exp-swiggy",
                merchant = "Swiggy",
                coupon = "SWIG10",
                expiryEpochMillis = anchorNowMillis - 30_000L,
                status = ExtractedOfferStatus.ACTIVE,
            )
        runBlocking { seedOffers(listOf(zomatoExpired, flipkartExpired, swiggyExpired)) }

        val viewModel = createViewModel()
        composeRule.setContent {
            MySmsTheme {
                OffersRoute(
                    onBackClick = {},
                    onOpenSourceSms = { _, _ -> },
                    viewModel = viewModel,
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            !viewModel.uiState.value.isLoading && viewModel.uiState.value.expiredCount == 3
        }

        // Switch to Expired tab and filter to "Zomato" (1 visible of 3 total expired)
        composeRule.onNodeWithTag(OffersTestTags.FILTER_EXPIRED).performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            viewModel.uiState.value.selectedFilter == OfferFilterTab.EXPIRED
        }
        composeRule.onNodeWithTag(OffersTestTags.SEARCH_INPUT).performTextInput("Zomato")
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            viewModel.uiState.value.visibleOffers.size == 1
        }

        // Tap Clear expired -> opens DestructiveActionConfirmDialog stating exact count (1) and active filter scope
        composeRule.onNodeWithTag(OffersTestTags.CLEAR_EXPIRED_BUTTON).assertIsDisplayed().performClick()
        composeRule.onNodeWithTag(OffersTestTags.CLEAR_EXPIRED_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule
            .onNodeWithText(
                "Clear 1 matching expired offer? Active filters limit this action so hidden expired offers stay untouched.",
            ).assertIsDisplayed()

        // Cancel dismisses dialog cleanly without dismissing any offer
        composeRule.onNodeWithTag(OffersTestTags.CLEAR_EXPIRED_DISMISS_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OffersTestTags.CLEAR_EXPIRED_CONFIRM_DIALOG).assertDoesNotExist()
        assertEquals(3, viewModel.uiState.value.expiredCount)

        // Re-open and confirm -> dismisses ONLY Zomato, leaving Flipkart & Swiggy intact
        composeRule.onNodeWithTag(OffersTestTags.CLEAR_EXPIRED_BUTTON).performClick()
        composeRule.onNodeWithTag(OffersTestTags.CLEAR_EXPIRED_CONFIRM_BUTTON).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) { viewModel.uiState.value.expiredCount == 2 }

        val dao = database.extractedOfferDao()
        runBlocking {
            assertEquals(ExtractedOfferStatus.DISMISSED, dao.getById(zomatoExpired.offerId)?.status)
            assertEquals(ExtractedOfferStatus.ACTIVE, dao.getById(flipkartExpired.offerId)?.status)
            assertEquals(ExtractedOfferStatus.ACTIVE, dao.getById(swiggyExpired.offerId)?.status)
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("Cleared 1 expired offer").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithText("Undo").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Cleared 1 expired offer").assertIsDisplayed()

        // Tap Undo -> restores Zomato expired offer
        composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) { viewModel.uiState.value.expiredCount == 3 }
        assertEquals(ExtractedOfferStatus.ACTIVE, runBlocking { dao.getById(zomatoExpired.offerId)?.status })
        assertFalse(viewModel.uiState.value.hasLoadError)
    }

    private fun createViewModel(
        bookmarkStore: OfferBookmarkStore = InMemoryOfferBookmarkStore(),
        onSchedule: (suspend (OfferExpiryReminderRequest) -> Unit)? = null,
        onCancel: (suspend (String) -> Unit)? = null,
    ): OffersViewModel =
        OffersViewModel(
            extractedOfferDao = database.extractedOfferDao(),
            clockMillis = { anchorNowMillis },
            zoneId = { ZoneId.of("UTC") },
            clockRefreshIntervalMillis = Long.MAX_VALUE,
            bookmarkStore = bookmarkStore,
            onScheduleExpiryReminder = onSchedule,
            onCancelExpiryReminder = onCancel,
        )

    private suspend fun seedOffers(offers: List<ExtractedOfferEntity>) {
        database.passbookDao().upsertSmsMessages(
            offers.map { offer ->
                SmsMessageMetaEntity(
                    smsId = offer.sourceSmsId,
                    senderAddress = offer.senderAddress,
                    previewBody = offer.sourceBodyPreview,
                    timestampEpochMillis = offer.receivedAtEpochMillis,
                    simSlot = 0,
                    category = "Promotions",
                    createdAt = offer.createdAtEpochMillis,
                    updatedAt = offer.updatedAtEpochMillis,
                )
            },
        )
        database.extractedOfferDao().upsertAll(offers)
    }

    private fun sampleEntity(
        id: String,
        merchant: String,
        coupon: String?,
        expiryEpochMillis: Long?,
        status: String,
    ): ExtractedOfferEntity =
        ExtractedOfferEntity(
            offerId = id,
            sourceSmsId = "sms:$id",
            senderAddress = "VM-PROMO-P",
            merchantNormalized = merchant.lowercase(),
            merchantDisplayName = merchant,
            couponCode = coupon,
            discountSummary = "Flat Rs.100 OFF",
            expiryEpochMillis = expiryEpochMillis,
            confidence = 0.95f,
            status = status,
            sourceBodyPreview = "Promo from $merchant",
            receivedAtEpochMillis = anchorNowMillis - 7_200_000L,
            createdAtEpochMillis = anchorNowMillis - 7_200_000L,
            updatedAtEpochMillis = anchorNowMillis - 7_200_000L,
        )
}
