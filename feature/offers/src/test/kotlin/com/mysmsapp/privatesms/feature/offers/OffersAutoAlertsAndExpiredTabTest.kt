package com.mysmsapp.privatesms.feature.offers

import android.Manifest
import android.app.Application
import android.os.Build
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
import com.mysmsapp.privatesms.core.database.ExtractedOfferStatus
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.designsystem.component.assertSubtreeVoiceLabelAndToggleSemantics
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class OffersAutoAlertsAndExpiredTabTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var database: PrivateSmsDatabase
    private val anchorNowMillis = System.currentTimeMillis()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val context = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        database.close()
    }

    @Test
    @Suppress("LongMethod")
    fun bookmarkingActiveFutureOffer_autoSchedulesDeterministicAlert_andUnbookmarkUsedDismissCancelIt() =
        runBlocking {
            val activeFuture =
                sampleEntity(
                    id = "offer-swiggy-future",
                    merchant = "Swiggy",
                    coupon = "SWIGGY150",
                    expiryEpochMillis = anchorNowMillis + 48L * 3_600_000L,
                    status = ExtractedOfferStatus.ACTIVE,
                )
            val noExpiry =
                sampleEntity(
                    id = "offer-amazon-no-expiry",
                    merchant = "Amazon",
                    coupon = null,
                    expiryEpochMillis = null,
                    status = ExtractedOfferStatus.ACTIVE,
                )
            val expiredOffer =
                sampleEntity(
                    id = "offer-zomato-expired",
                    merchant = "Zomato",
                    coupon = "OLD50",
                    expiryEpochMillis = anchorNowMillis - 3_600_000L,
                    status = ExtractedOfferStatus.ACTIVE,
                )
            seedOffers(listOf(activeFuture, noExpiry, expiredOffer))

            val scheduled = CopyOnWriteArrayList<OfferExpiryReminderRequest>()
            val cancelled = CopyOnWriteArrayList<String>()
            val viewModel =
                createViewModel(
                    onSchedule = { scheduled.add(it) },
                    onCancel = { cancelled.add(it) },
                )

            // Wait for initial load; unbookmarked promotional offers must NOT trigger unsolicited alerts
            withTimeout(5_000L) { viewModel.uiState.first { !it.isLoading } }
            assertTrue("Unbookmarked offers must not auto-schedule alerts", scheduled.isEmpty())

            // Bookmark active offer with future expiry -> auto-schedules deterministic 24h reminder
            viewModel.toggleBookmark(activeFuture.offerId)
            withTimeout(5_000L) {
                viewModel.uiState.first { it.savedCount == 1 }
            }
            assertEquals(1, scheduled.size)
            val expectedReminderId = OfferShareAndReminderHelper.deterministicReminderUuid(activeFuture.offerId)
            assertEquals(expectedReminderId, scheduled[0].reminderId)
            assertEquals(
                activeFuture.expiryEpochMillis!! - OfferShareAndReminderHelper.TWENTY_FOUR_HOURS_MILLIS,
                scheduled[0].triggerEpochMillis,
            )

            // Bookmarking no-expiry or expired offers must NOT schedule reminders
            viewModel.toggleBookmark(noExpiry.offerId)
            viewModel.toggleBookmark(expiredOffer.offerId)
            withTimeout(5_000L) { viewModel.uiState.first { it.savedCount == 2 } }
            assertEquals(1, scheduled.size)

            // Unbookmark active offer -> cancels deterministic reminder
            viewModel.toggleBookmark(activeFuture.offerId)
            withTimeout(5_000L) { viewModel.uiState.first { it.savedCount == 1 } }
            assertEquals(listOf(expectedReminderId), cancelled.toList())

            // Re-bookmark then mark as used -> re-schedules then cancels
            viewModel.toggleBookmark(activeFuture.offerId)
            withTimeout(5_000L) { viewModel.uiState.first { it.savedCount == 2 } }
            assertEquals(2, scheduled.size)

            viewModel.markAsUsed(activeFuture.offerId)
            withTimeout(5_000L) { viewModel.uiState.first { it.usedCount == 1 } }
            assertEquals(2, cancelled.size)
            assertEquals(expectedReminderId, cancelled[1])

            // Restore to active while still bookmarked -> re-schedules; dismiss -> cancels
            viewModel.markAsActive(activeFuture.offerId)
            withTimeout(5_000L) { viewModel.uiState.first { it.usedCount == 0 } }
            assertEquals(3, scheduled.size)

            viewModel.dismissOffer(activeFuture.offerId)
            withTimeout(5_000L) { viewModel.uiState.first { it.activeCount == 1 } }
            assertEquals(3, cancelled.size)
            assertEquals(expectedReminderId, cancelled[2])
        }

    @Test
    fun optOutToggle_disablesAutoScheduleOnBookmark_whileKeepingManualDetailSheetReminderWorking() =
        runBlocking {
            val activeFuture =
                sampleEntity(
                    id = "offer-opt-out",
                    merchant = "Myntra",
                    coupon = "MYNTRA20",
                    expiryEpochMillis = anchorNowMillis + 48L * 3_600_000L,
                    status = ExtractedOfferStatus.ACTIVE,
                )
            seedOffers(listOf(activeFuture))

            val scheduled = CopyOnWriteArrayList<OfferExpiryReminderRequest>()
            val persistedFlags = CopyOnWriteArrayList<Boolean>()
            val ioDispatcher = StandardTestDispatcher()
            val viewModel =
                createViewModel(
                    ioDispatcher = ioDispatcher,
                    persistAutoRemind = { persistedFlags.add(it) },
                    onSchedule = { scheduled.add(it) },
                )

            composeRule.setContent {
                MySmsTheme {
                    OffersRoute(
                        onBackClick = {},
                        onOpenSourceSms = { _, _ -> },
                        viewModel = viewModel,
                        onScheduleExpiryReminder = { scheduled.add(it) },
                    )
                }
            }

            composeRule.waitUntil(timeoutMillis = 5_000L) { !viewModel.uiState.value.isLoading }

            // Opt out via top bar toggle
            composeRule
                .onNodeWithTag(OffersTestTags.AUTO_REMIND_TOGGLE)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) { !viewModel.uiState.value.autoRemindBookmarkedOffers }
            ioDispatcher.scheduler.advanceUntilIdle()
            assertEquals(listOf(false), persistedFlags.toList())

            // Bookmarking while opted out must NOT auto-schedule
            composeRule.onNodeWithTag(OffersTestTags.bookmarkButton(activeFuture.offerId)).performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) { viewModel.uiState.value.savedCount == 1 }
            assertTrue("Opted-out bookmark must not auto-schedule", scheduled.isEmpty())

            // Manual detail-sheet reminder still works when opted out
            composeRule.onNodeWithTag(OffersTestTags.couponCard(activeFuture.offerId)).performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(OffersTestTags.SHEET_REMIND_BUTTON).assertIsDisplayed().performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) { scheduled.size == 1 }
            assertEquals(
                OfferShareAndReminderHelper.deterministicReminderUuid(activeFuture.offerId),
                scheduled[0].reminderId,
            )
        }

    @Test
    @Suppress("LongMethod")
    fun expiredTab_showsLiveCountBadge_isolatesExpiredFromActive_andClearExpiredSupportsUndoWithoutTouchingSms() =
        runBlocking {
            val activeOffer =
                sampleEntity(
                    id = "offer-live-1",
                    merchant = "Swiggy",
                    coupon = "LIVE50",
                    expiryEpochMillis = anchorNowMillis + 48L * 3_600_000L,
                    status = ExtractedOfferStatus.ACTIVE,
                )
            val expiredOne =
                sampleEntity(
                    id = "offer-exp-1",
                    merchant = "Zomato",
                    coupon = "EXP10",
                    expiryEpochMillis = anchorNowMillis - 10_000L,
                    status = ExtractedOfferStatus.ACTIVE,
                )
            val expiredTwo =
                sampleEntity(
                    id = "offer-exp-2",
                    merchant = "Flipkart",
                    coupon = "EXP20",
                    expiryEpochMillis = anchorNowMillis - 5_000L,
                    status = ExtractedOfferStatus.ACTIVE,
                )
            seedOffers(listOf(activeOffer, expiredOne, expiredTwo))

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
                !viewModel.uiState.value.isLoading && viewModel.uiState.value.expiredCount == 2
            }

            // Expired offers must not appear in ALL_ACTIVE
            assertEquals(
                listOf(activeOffer.offerId),
                viewModel.uiState.value.visibleOffers
                    .map { it.offerId },
            )

            // Expired filter chip renders live badge count "2"
            composeRule.onNodeWithTag(OffersTestTags.FILTER_EXPIRED).assertIsDisplayed()
            composeRule
                .onNodeWithTag(OffersTestTags.FILTER_EXPIRED_BADGE, useUnmergedTree = true)
                .assertIsDisplayed()
                .assertTextEquals("2")

            // Switch to Expired tab -> shows only expired offers and Clear expired button
            composeRule.onNodeWithTag(OffersTestTags.FILTER_EXPIRED).performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                viewModel.uiState.value.selectedFilter == OfferFilterTab.EXPIRED
            }
            composeRule.onNodeWithTag(OffersTestTags.FILTER_EXPIRED).assertIsSelected()
            assertEquals(
                setOf(expiredOne.offerId, expiredTwo.offerId),
                viewModel.uiState.value.visibleOffers
                    .map { it.offerId }
                    .toSet(),
            )

            // Tap Clear expired -> opens confirmation dialog -> confirming dismisses both expired rows, badge count drops to 0, SMS untouched
            composeRule
                .onNodeWithTag(OffersTestTags.COUPONS_GRID)
                .fetchSemanticsNode()
                .assertSubtreeVoiceLabelAndToggleSemantics()
            composeRule
                .onNodeWithTag(OffersTestTags.CLEAR_EXPIRED_BUTTON)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertContentDescriptionEquals("Clear expired, 2 offers")
                .performClick()
            composeRule
                .onNodeWithTag(OffersTestTags.CLEAR_EXPIRED_CONFIRM_DIALOG)
                .assertIsDisplayed()
            composeRule
                .onNodeWithTag(OffersTestTags.CLEAR_EXPIRED_CONFIRM_BUTTON)
                .assertIsDisplayed()
                .performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) { viewModel.uiState.value.expiredCount == 0 }
            composeRule.onNodeWithTag(OffersTestTags.FILTER_EXPIRED_BADGE, useUnmergedTree = true).assertDoesNotExist()
            composeRule.onNodeWithText("Cleared 2 expired offers").assertIsDisplayed()

            // Golden Message Safety: all 3 source SMS remain intact in sms_message_meta
            val smsCountAfterClear = database.passbookDao().getAllMessagesSnapshot().size
            assertEquals(3, smsCountAfterClear)

            // Tap Undo on snackbar -> restores both expired offers
            composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) { viewModel.uiState.value.expiredCount == 2 }
            assertEquals(2, viewModel.uiState.value.visibleOffers.size)
            assertFalse(viewModel.uiState.value.hasLoadError)
        }

    private fun createViewModel(
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        persistAutoRemind: (Boolean) -> Unit = {},
        onSchedule: (suspend (OfferExpiryReminderRequest) -> Unit)? = null,
        onCancel: (suspend (String) -> Unit)? = null,
    ): OffersViewModel =
        OffersViewModel(
            extractedOfferDao = database.extractedOfferDao(),
            clockMillis = { anchorNowMillis },
            zoneId = { ZoneId.of("UTC") },
            clockRefreshIntervalMillis = Long.MAX_VALUE,
            ioDispatcher = ioDispatcher,
            bookmarkStore = InMemoryOfferBookmarkStore(),
            persistAutoRemindBookmarkedOffers = persistAutoRemind,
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
