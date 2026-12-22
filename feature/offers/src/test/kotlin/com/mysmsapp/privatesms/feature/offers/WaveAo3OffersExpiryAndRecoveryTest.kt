package com.mysmsapp.privatesms.feature.offers

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ExtractedOfferDao
import com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
import com.mysmsapp.privatesms.core.database.ExtractedOfferStatus
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.io.FileOutputStream
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveAo3OffersExpiryAndRecoveryTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var database: PrivateSmsDatabase
    private val pacificZone = ZoneId.of("America/Los_Angeles")
    private val baseNowMillis =
        LocalDate
            .of(2026, 12, 16)
            .atTime(14, 0)
            .atZone(pacificZone)
            .toInstant()
            .toEpochMilli()
    private val endOfTodayPacificMillis =
        LocalDate
            .of(2026, 12, 16)
            .atTime(23, 59, 59)
            .atZone(pacificZone)
            .toInstant()
            .toEpochMilli()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        seedOffers()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun mapper_pacificTimeZone_unifiesExpiringTonightAndBadgeLabel() {
        // In America/Los_Angeles: 16 Dec 22:00 PST.
        // An offer expiring 17 Dec 02:00 PST is only 4 hours away (<24h),
        // but it is on the next local calendar day so it must NOT be promoted as "Expires tonight".
        val lateEveningPst = pacificMillis(16, 22, 0)
        val sameNightPst = pacificMillis(16, 23, 45)
        val earlyTomorrowPst = pacificMillis(17, 2, 0)
        val tomorrowOnlyOffer = sampleEntity("offer-early-tomorrow", "TomorrowBrand", earlyTomorrowPst)
        val sameNightOffer = sampleEntity("offer-same-night", "TonightBrand", sameNightPst)
        val inputs = OffersFilterInputs("", OfferFilterTab.ALL_ACTIVE, null, lateEveningPst, null)

        val stateTomorrowOnly = OffersUiStateMapper.map(listOf(tomorrowOnlyOffer), inputs, pacificZone, Locale.US)
        assertNull(stateTomorrowOnly.expiringTonightFeatured)
        assertEquals(1, stateTomorrowOnly.visibleOffers.size)
        assertFalse(stateTomorrowOnly.visibleOffers.first().isExpiringTonight)
        assertEquals("1 day left", stateTomorrowOnly.visibleOffers.first().expiryLabel)

        val stateWithTonight =
            OffersUiStateMapper.map(listOf(tomorrowOnlyOffer, sameNightOffer), inputs, pacificZone, Locale.US)
        val featured = stateWithTonight.expiringTonightFeatured
        assertNotNull(featured)
        assertEquals("offer-same-night", featured?.offerId)
        assertTrue(featured?.isExpiringTonight == true)
        assertEquals("Expires tonight", featured?.expiryLabel)
    }

    @Test
    fun mapper_aucklandTimeZone_usesLocalCalendarDayBoundary() {
        // Verify Pacific/Auckland (UTC+13) boundary where IST/UTC is still the previous calendar day.
        val aucklandZone = ZoneId.of("Pacific/Auckland")
        val aucklandMorning =
            LocalDate
                .of(2026, 12, 17)
                .atTime(1, 0)
                .atZone(aucklandZone)
                .toInstant()
                .toEpochMilli()
        val aucklandTonight =
            LocalDate
                .of(2026, 12, 17)
                .atTime(23, 0)
                .atZone(aucklandZone)
                .toInstant()
                .toEpochMilli()

        val offer = sampleEntity("offer-auckland", "AucklandBrand", aucklandTonight)
        val snapshot = OffersUiStateMapper.mapEntities(listOf(offer), aucklandMorning, aucklandZone, Locale.US)

        assertTrue(OffersUiStateMapper.isExpiringTonight(aucklandTonight, aucklandMorning, aucklandZone))
        assertEquals("Expires tonight", snapshot.activeItems.single().expiryLabel)
    }

    @Test
    fun offersRoute_refreshesClockOnLifecycleResume_andHidesNewlyExpiredOffer() {
        val currentClock = AtomicLong(baseNowMillis)
        val viewModel =
            OffersViewModel(
                extractedOfferDao = database.extractedOfferDao(),
                clockMillis = { currentClock.get() },
                zoneId = { pacificZone },
            )
        val lifecycleOwner = ManualLifecycleOwner()
        lifecycleOwner.moveTo(Lifecycle.State.RESUMED)

        composeRule.setContent {
            MySmsTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                    OffersRoute(
                        onBackClick = {},
                        onOpenSourceSms = { _, _ -> },
                        viewModel = viewModel,
                    )
                }
            }
        }
        waitUntilState { !viewModel.uiState.value.isLoading }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OffersTestTags.EXPIRING_BANNER).assertIsDisplayed()
        composeRule.onNodeWithText("Swiggy").assertIsDisplayed()
        composeRule.onNodeWithText("Expires tonight").assertIsDisplayed()

        // Pause screen, advance clock past Swiggy's expiry, then resume without switching tabs.
        composeRule.runOnUiThread {
            lifecycleOwner.moveTo(Lifecycle.State.STARTED)
        }
        currentClock.set(endOfTodayPacificMillis + 60_000L)
        composeRule.runOnUiThread {
            lifecycleOwner.moveTo(Lifecycle.State.RESUMED)
        }

        waitUntilState {
            viewModel.uiState.value.expiringTonightFeatured == null &&
                viewModel.uiState.value.visibleOffers
                    .none { it.offerId == "offer-swiggy" }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Swiggy").assertDoesNotExist()
        composeRule.onNodeWithText("Myntra").assertIsDisplayed()
        // Underlying promotional SMS must remain untouched.
        runBlocking {
            assertEquals("sms:1", database.passbookDao().getSmsById("sms:1")?.smsId)
        }
    }

    @Test
    fun offersViewModel_periodicClockRefresh_hidesExpiredOffersWhileStayingOnOneTab() {
        val currentClock = AtomicLong(baseNowMillis)
        val viewModel =
            OffersViewModel(
                extractedOfferDao = database.extractedOfferDao(),
                clockMillis = { currentClock.get() },
                zoneId = { pacificZone },
                clockRefreshIntervalMillis = 50L,
            )

        composeRule.setContent {
            MySmsTheme {
                OffersRoute(
                    onBackClick = {},
                    onOpenSourceSms = { _, _ -> },
                    viewModel = viewModel,
                )
            }
        }
        waitUntilState {
            viewModel.uiState.value.expiringTonightFeatured
                ?.offerId == "offer-swiggy"
        }

        // Advance clock without switching filter tabs or manually invoking onRefreshClock().
        currentClock.set(endOfTodayPacificMillis + 1_000L)
        composeRule.runOnUiThread {
            ShadowLooper.idleMainLooper(100L, TimeUnit.MILLISECONDS)
        }

        waitUntilState {
            viewModel.uiState.value.expiringTonightFeatured == null &&
                viewModel.uiState.value.visibleOffers
                    .none { it.offerId == "offer-swiggy" }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Swiggy").assertDoesNotExist()
        runBlocking {
            assertEquals("sms:1", database.passbookDao().getSmsById("sms:1")?.smsId)
        }
    }

    @Test
    fun markAsUsed_fromGridCardAndDetailSheet_showsConfirmedUndoAndRestoresActive() {
        val viewModel =
            OffersViewModel(
                extractedOfferDao = database.extractedOfferDao(),
                clockMillis = { baseNowMillis },
                zoneId = { pacificZone },
            )
        setRouteContent(viewModel)

        // 1. Mark Used from CouponGridCard -> Undo restores ACTIVE
        composeRule.onNodeWithTag(OffersTestTags.markUsedButton("offer-myntra")).performClick()
        waitUntilState {
            runBlocking { database.extractedOfferDao().getById("offer-myntra")?.status == ExtractedOfferStatus.USED }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Offer marked as used").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()

        waitUntilState {
            runBlocking { database.extractedOfferDao().getById("offer-myntra")?.status == ExtractedOfferStatus.ACTIVE } &&
                viewModel.uiState.value.visibleOffers
                    .any { it.offerId == "offer-myntra" }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Myntra").assertIsDisplayed()

        // 2. Mark Used from OfferDetailSheet -> Undo restores ACTIVE
        composeRule.onNodeWithTag(OffersTestTags.couponCard("offer-zomato")).performTouchInput {
            click(Offset(width * 0.5f, height * 0.15f))
        }
        waitUntilState {
            viewModel.uiState.value.selectedOffer
                ?.offerId == "offer-zomato"
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("offer_sheet_mark_used").performClick()

        waitUntilState {
            runBlocking { database.extractedOfferDao().getById("offer-zomato")?.status == ExtractedOfferStatus.USED }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Offer marked as used").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()

        waitUntilState {
            runBlocking { database.extractedOfferDao().getById("offer-zomato")?.status == ExtractedOfferStatus.ACTIVE } &&
                viewModel.uiState.value.visibleOffers
                    .any { it.offerId == "offer-zomato" }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Zomato").assertIsDisplayed()
    }

    @Test
    fun failedUpdateStatus_forDismissAndMarkUsed_omitsUndoSnackbar_andRetryRecovers() {
        val failingDao = FailingUpdateOfferDao(database.extractedOfferDao())
        val viewModel =
            OffersViewModel(
                extractedOfferDao = failingDao,
                clockMillis = { baseNowMillis },
                zoneId = { pacificZone },
            )
        setRouteContent(viewModel)

        // Failed Mark Used must NOT show undo snackbar
        composeRule.onNodeWithTag(OffersTestTags.markUsedButton("offer-myntra")).performClick()
        waitUntilState {
            viewModel.uiState.value.errorMessage != null
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OffersTestTags.ERROR_BANNER).assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.ERROR_RETRY_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithText("Offer marked as used").assertDoesNotExist()
        composeRule.onNodeWithText("Undo").assertDoesNotExist()

        // Failed Dismiss from detail sheet must NOT show undo snackbar
        composeRule.onNodeWithTag(OffersTestTags.couponCard("offer-zomato")).performTouchInput {
            click(Offset(width * 0.5f, height * 0.15f))
        }
        waitUntilState {
            viewModel.uiState.value.selectedOffer
                ?.offerId == "offer-zomato"
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("offer_sheet_dismiss").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OffersTestTags.ERROR_BANNER).assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.ERROR_RETRY_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithText("Offer dismissed").assertDoesNotExist()
        composeRule.onNodeWithText("Undo").assertDoesNotExist()

        // Retry succeeds -> clears error, persists DISMISSED, and emits confirmed undo snackbar
        failingDao.shouldFailUpdate = false
        composeRule.onNodeWithTag(OffersTestTags.ERROR_RETRY_BUTTON).performClick()
        waitUntilState {
            viewModel.uiState.value.errorMessage == null &&
                runBlocking { database.extractedOfferDao().getById("offer-zomato")?.status == ExtractedOfferStatus.DISMISSED }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OffersTestTags.ERROR_BANNER).assertDoesNotExist()
        composeRule.onNodeWithText("Offer dismissed").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()

        waitUntilState {
            runBlocking { database.extractedOfferDao().getById("offer-zomato")?.status == ExtractedOfferStatus.ACTIVE }
        }
    }

    @Test
    fun loadStreamFailure_suppressesErrorBanner_showsSingleLoadErrorState_andRetryResubscribes() {
        val flakyDao = FlakyLoadOfferDao(database.extractedOfferDao())
        val viewModel =
            OffersViewModel(
                extractedOfferDao = flakyDao,
                clockMillis = { baseNowMillis },
                zoneId = { pacificZone },
            )
        var capturedView: View? = null

        composeRule.setContent {
            MySmsTheme {
                capturedView = LocalView.current
                Box(
                    modifier =
                        Modifier
                            .width(390.dp)
                            .height(844.dp)
                            .background(MaterialTheme.colorScheme.surface),
                ) {
                    OffersRoute(
                        onBackClick = {},
                        onOpenSourceSms = { _, _ -> },
                        viewModel = viewModel,
                    )
                }
            }
        }
        waitUntilState {
            !viewModel.uiState.value.isLoading && viewModel.uiState.value.hasLoadError
        }
        composeRule.waitForIdle()

        captureViewScreenshot(capturedView, "/tmp/offers_load_error_recovery.png")

        assertEquals(1, flakyDao.observeCount.get())
        assertTrue(viewModel.uiState.value.canRetryError)
        composeRule.onNodeWithTag(OffersTestTags.ERROR_BANNER).assertDoesNotExist()
        composeRule.onNodeWithTag(OffersTestTags.ERROR_RETRY_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(OffersTestTags.LOAD_ERROR_STATE).assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.LOAD_ERROR_RETRY_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.EMPTY_STATE).assertDoesNotExist()
        composeRule.onNodeWithText("No active offers yet").assertDoesNotExist()

        flakyDao.shouldFailLoad = false
        composeRule.onNodeWithTag(OffersTestTags.LOAD_ERROR_RETRY_BUTTON).performClick()
        composeRule.waitForIdle()
        waitUntilState {
            !viewModel.uiState.value.isLoading &&
                !viewModel.uiState.value.hasLoadError &&
                viewModel.uiState.value.activeCount == 3
        }
        composeRule.waitForIdle()

        assertEquals(2, flakyDao.observeCount.get())
        composeRule.onNodeWithTag(OffersTestTags.LOAD_ERROR_STATE).assertDoesNotExist()
        composeRule.onNodeWithTag(OffersTestTags.ERROR_BANNER).assertDoesNotExist()
        composeRule.onNodeWithText("Swiggy").assertIsDisplayed()
        composeRule.onNodeWithText("Myntra").assertIsDisplayed()
        composeRule.onNodeWithText("Zomato").assertIsDisplayed()
    }

    @Test
    fun loadStreamFailure_clearingErrorMessage_keepsInBodyRetryState_andRetryRecovers() {
        val flakyDao = FlakyLoadOfferDao(database.extractedOfferDao())
        val viewModel =
            OffersViewModel(
                extractedOfferDao = flakyDao,
                clockMillis = { baseNowMillis },
                zoneId = { pacificZone },
            )

        composeRule.setContent {
            MySmsTheme {
                Box(
                    modifier =
                        Modifier
                            .width(390.dp)
                            .height(844.dp)
                            .background(MaterialTheme.colorScheme.surface),
                ) {
                    OffersRoute(
                        onBackClick = {},
                        onOpenSourceSms = { _, _ -> },
                        viewModel = viewModel,
                    )
                }
            }
        }
        waitUntilState {
            !viewModel.uiState.value.isLoading && viewModel.uiState.value.hasLoadError
        }
        composeRule.waitForIdle()

        // Clearing errorFlow still keeps user on the single in-body retry state (never blank)
        viewModel.clearError()
        waitUntilState { viewModel.uiState.value.errorMessage == null && viewModel.uiState.value.hasLoadError }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OffersTestTags.ERROR_BANNER).assertDoesNotExist()
        composeRule.onNodeWithTag(OffersTestTags.EMPTY_STATE).assertDoesNotExist()
        composeRule.onNodeWithTag(OffersTestTags.LOAD_ERROR_STATE).assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.LOAD_ERROR_RETRY_BUTTON).assertIsDisplayed()

        // Tapping in-body Try again recovers even after errorFlow was cleared
        flakyDao.shouldFailLoad = false
        composeRule.onNodeWithTag(OffersTestTags.LOAD_ERROR_RETRY_BUTTON).performClick()
        composeRule.waitForIdle()
        waitUntilState {
            !viewModel.uiState.value.isLoading &&
                !viewModel.uiState.value.hasLoadError &&
                viewModel.uiState.value.activeCount == 3
        }
        composeRule.waitForIdle()

        assertEquals(2, flakyDao.observeCount.get())
        composeRule.onNodeWithTag(OffersTestTags.LOAD_ERROR_STATE).assertDoesNotExist()
        composeRule.onNodeWithText("Swiggy").assertIsDisplayed()
        composeRule.onNodeWithText("Myntra").assertIsDisplayed()
        composeRule.onNodeWithText("Zomato").assertIsDisplayed()
    }

    private fun captureViewScreenshot(
        view: View?,
        outputPath: String,
    ) {
        view ?: return
        runCatching {
            val bitmap = Bitmap.createBitmap(view.width.coerceAtLeast(1), view.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            FileOutputStream(File(outputPath)).use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out) }
        }
    }

    private fun pacificMillis(
        dayOfMonth: Int,
        hour: Int,
        minute: Int,
    ): Long =
        LocalDate
            .of(2026, 12, dayOfMonth)
            .atTime(hour, minute)
            .atZone(pacificZone)
            .toInstant()
            .toEpochMilli()

    private fun setRouteContent(viewModel: OffersViewModel) {
        composeRule.setContent {
            MySmsTheme {
                OffersRoute(
                    onBackClick = {},
                    onOpenSourceSms = { _, _ -> },
                    viewModel = viewModel,
                )
            }
        }
        waitUntilState { !viewModel.uiState.value.isLoading }
        composeRule.waitForIdle()
    }

    private fun waitUntilState(
        timeoutMillis: Long = 5_000L,
        condition: () -> Boolean,
    ) {
        composeRule.waitUntil(timeoutMillis = timeoutMillis) {
            ShadowLooper.idleMainLooper()
            condition()
        }
    }

    private fun seedOffers() =
        runBlocking {
            val smsRows =
                listOf(
                    sampleSms("sms:1", "VM-SWIGGY-P", "Flat Rs.150 off on Swiggy. Use SWIGGY150.", 1),
                    sampleSms("sms:2", "AD-MYNTRA-P", "20% off on Myntra. Use MYNTRA20.", 2),
                    sampleSms("sms:3", "VM-ZOMATO-P", "Flat Rs.125 off on Zomato. Use ZOMATO125.", 3),
                )
            database.passbookDao().upsertSmsMessages(smsRows)
            database.extractedOfferDao().upsertAll(
                listOf(
                    sampleEntity("offer-swiggy", "Swiggy", endOfTodayPacificMillis, "sms:1", "SWIGGY150"),
                    sampleEntity("offer-myntra", "Myntra", pacificMillis(18, 23, 59), "sms:2", "MYNTRA20"),
                    sampleEntity("offer-zomato", "Zomato", pacificMillis(20, 23, 59), "sms:3", "ZOMATO125"),
                ),
            )
        }

    private fun sampleSms(
        smsId: String,
        senderAddress: String,
        previewBody: String,
        hoursAgo: Long,
    ): SmsMessageMetaEntity =
        SmsMessageMetaEntity(
            smsId = smsId,
            senderAddress = senderAddress,
            previewBody = previewBody,
            timestampEpochMillis = baseNowMillis - hoursAgo * 3_600_000L,
            simSlot = 0,
            category = "PROMOTIONS",
            createdAt = baseNowMillis,
            updatedAt = baseNowMillis,
        )

    private fun sampleEntity(
        offerId: String,
        merchant: String,
        expiryEpochMillis: Long?,
        sourceSmsId: String = "sms:1",
        couponCode: String? = "CODE50",
    ): ExtractedOfferEntity =
        ExtractedOfferEntity(
            offerId = offerId,
            sourceSmsId = sourceSmsId,
            senderAddress = "VM-${merchant.uppercase(Locale.US)}-P",
            merchantNormalized = merchant.lowercase(Locale.US),
            merchantDisplayName = merchant,
            couponCode = couponCode,
            discountSummary = "Flat ₹150 off",
            expiryEpochMillis = expiryEpochMillis,
            confidence = 0.99f,
            status = ExtractedOfferStatus.ACTIVE,
            sourceBodyPreview = "Promo message for $merchant",
            receivedAtEpochMillis = baseNowMillis - 3_600_000L,
            createdAtEpochMillis = baseNowMillis,
            updatedAtEpochMillis = baseNowMillis,
        )

    private class ManualLifecycleOwner : LifecycleOwner {
        private val registry = LifecycleRegistry(this)

        override val lifecycle: Lifecycle
            get() = registry

        fun moveTo(state: Lifecycle.State) {
            registry.currentState = state
        }
    }

    private class FailingUpdateOfferDao(
        private val delegate: ExtractedOfferDao,
    ) : ExtractedOfferDao by delegate {
        @Volatile
        var shouldFailUpdate: Boolean = true

        override suspend fun updateStatus(
            offerId: String,
            status: String,
            updatedAtEpochMillis: Long,
        ): Int {
            if (shouldFailUpdate) {
                throw IllegalStateException("Simulated database write error")
            }
            return delegate.updateStatus(offerId, status, updatedAtEpochMillis)
        }
    }

    private class FlakyLoadOfferDao(
        private val delegate: ExtractedOfferDao,
    ) : ExtractedOfferDao by delegate {
        @Volatile
        var shouldFailLoad: Boolean = true

        val observeCount = AtomicInteger(0)

        override fun observeVisibleOffers(
            nowMillis: Long,
            limit: Int,
        ): Flow<List<ExtractedOfferEntity>> {
            observeCount.incrementAndGet()
            return if (shouldFailLoad) {
                flow {
                    throw IllegalStateException("Simulated database stream failure")
                }
            } else {
                delegate.observeVisibleOffers(nowMillis = nowMillis, limit = limit)
            }
        }
    }
}
