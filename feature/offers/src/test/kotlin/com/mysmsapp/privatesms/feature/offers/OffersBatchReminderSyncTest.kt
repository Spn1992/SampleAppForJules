package com.mysmsapp.privatesms.feature.offers

import android.Manifest
import android.app.Application
import android.os.Build
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ExtractedOfferDao
import com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
import com.mysmsapp.privatesms.core.database.ExtractedOfferStatus
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import kotlinx.coroutines.CancellationException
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
import org.junit.Assert.assertNotNull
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class OffersBatchReminderSyncTest {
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
    fun `setAutoRemindBookmarkedOffers enable prefetches uncached offers via getByIds and invokes batch schedule once`() =
        runBlocking {
            val offers =
                (0 until 15).map { idx ->
                    sampleOffer(
                        id = "offer-uncached-$idx",
                        expiryEpochMillis = anchorNowMillis + (48L + idx) * 3_600_000L,
                        status = ExtractedOfferStatus.ACTIVE,
                    )
                }
            seedOffers(offers)

            val countingDao = CountingExtractedOfferDao(database.extractedOfferDao())
            val bookmarkStore = InMemoryOfferBookmarkStore(initialIds = offers.map { it.offerId }.toSet())
            val batchScheduleCalls = CopyOnWriteArrayList<List<OfferExpiryReminderRequest>>()
            val singleScheduleCalls = AtomicInteger(0)

            // Do not collect uiState so latestCardItemsById remains empty (cache miss for all 15 offers).
            val viewModel =
                createViewModel(
                    dao = countingDao,
                    bookmarkStore = bookmarkStore,
                    initialAutoRemind = false,
                    onScheduleSingle = { singleScheduleCalls.incrementAndGet() },
                    onScheduleBatch = { batch -> batchScheduleCalls.add(batch) },
                )

            viewModel.setAutoRemindBookmarkedOffers(true)

            assertEquals("Expected 0 per-item getById calls", 0, countingDao.getByIdCalls.get())
            assertEquals("Expected 1 batched getByIds call", 1, countingDao.getByIdsCalls.get())
            assertEquals("Expected 0 single-item schedule callbacks", 0, singleScheduleCalls.get())
            assertEquals("Expected 1 batch schedule callback", 1, batchScheduleCalls.size)
            assertEquals(15, batchScheduleCalls.single().size)
        }

    @Test
    fun `setAutoRemindBookmarkedOffers disable and clearExpiredOffers invoke batch cancel once`() =
        runBlocking {
            val activeOffers =
                (0 until 10).map { idx ->
                    sampleOffer(
                        id = "offer-active-$idx",
                        expiryEpochMillis = anchorNowMillis + 48L * 3_600_000L,
                        status = ExtractedOfferStatus.ACTIVE,
                    )
                }
            val expiredOffers =
                (0 until 8).map { idx ->
                    sampleOffer(
                        id = "offer-expired-$idx",
                        expiryEpochMillis = anchorNowMillis - 60_000L,
                        status = ExtractedOfferStatus.ACTIVE,
                    )
                }
            seedOffers(activeOffers + expiredOffers)

            val countingDao = CountingExtractedOfferDao(database.extractedOfferDao())
            val bookmarkStore = InMemoryOfferBookmarkStore(initialIds = activeOffers.map { it.offerId }.toSet())
            val batchCancelCalls = CopyOnWriteArrayList<List<String>>()
            val singleCancelCalls = AtomicInteger(0)

            val viewModel =
                createViewModel(
                    dao = countingDao,
                    bookmarkStore = bookmarkStore,
                    initialAutoRemind = true,
                    onCancelSingle = { singleCancelCalls.incrementAndGet() },
                    onCancelBatch = { ids -> batchCancelCalls.add(ids) },
                )
            withTimeout(5_000L) { viewModel.uiState.first { !it.isLoading } }

            // Disable auto-remind -> 1 batch cancel call
            viewModel.setAutoRemindBookmarkedOffers(false)
            assertEquals(0, singleCancelCalls.get())
            assertEquals(1, batchCancelCalls.size)
            val expectedActiveReminderIds =
                activeOffers.map { OfferShareAndReminderHelper.deterministicReminderUuid(it.offerId) }.toSet()
            assertEquals(expectedActiveReminderIds, batchCancelCalls.first().toSet())

            // Clear expired offers -> 1 batch cancel call
            viewModel.clearExpiredOffers()
            assertEquals(0, singleCancelCalls.get())
            assertEquals(2, batchCancelCalls.size)
            val expectedExpiredReminderIds =
                expiredOffers.map { OfferShareAndReminderHelper.deterministicReminderUuid(it.offerId) }.toSet()
            assertEquals(expectedExpiredReminderIds, batchCancelCalls.last().toSet())
            assertEquals(0, countingDao.getByIdCalls.get())
        }

    @Test
    fun `failing batch callback sets ReminderSyncFailure with affected IDs and retryError clears on success`() =
        runBlocking {
            val offers =
                (0 until 4).map { idx ->
                    sampleOffer(
                        id = "offer-retry-$idx",
                        expiryEpochMillis = anchorNowMillis + 48L * 3_600_000L,
                        status = ExtractedOfferStatus.ACTIVE,
                    )
                }
            seedOffers(offers)

            val bookmarkStore = InMemoryOfferBookmarkStore(initialIds = offers.map { it.offerId }.toSet())
            val shouldFailSchedule = AtomicBoolean(true)
            val shouldFailCancel = AtomicBoolean(true)
            val scheduledBatches = CopyOnWriteArrayList<List<OfferExpiryReminderRequest>>()
            val cancelledBatches = CopyOnWriteArrayList<List<String>>()

            val viewModel =
                createViewModel(
                    dao = database.extractedOfferDao(),
                    bookmarkStore = bookmarkStore,
                    initialAutoRemind = true,
                    onScheduleBatch = { batch ->
                        if (shouldFailSchedule.get()) error("Simulated batch schedule failure")
                        scheduledBatches.add(batch)
                    },
                    onCancelBatch = { ids ->
                        if (shouldFailCancel.get()) error("Simulated batch cancel failure")
                        cancelledBatches.add(ids)
                    },
                )
            withTimeout(5_000L) { viewModel.uiState.first { !it.isLoading } }

            // 1. Failing batch cancel sets ReminderSyncFailure, retryError succeeds and clears error
            viewModel.setAutoRemindBookmarkedOffers(false)
            withTimeout(5_000L) { viewModel.uiState.first { it.errorMessage != null } }
            assertNotNull(viewModel.uiState.value.errorMessage)
            assertTrue(viewModel.uiState.value.canRetryLastMutation)

            shouldFailCancel.set(false)
            viewModel.retryError()
            withTimeout(5_000L) { viewModel.uiState.first { it.errorMessage == null } }
            assertNull(viewModel.uiState.value.errorMessage)
            assertEquals(1, cancelledBatches.size)
            assertEquals(4, cancelledBatches.single().size)

            // 2. Failing batch schedule sets ReminderSyncFailure, retryError succeeds and clears error
            viewModel.setAutoRemindBookmarkedOffers(true)
            withTimeout(5_000L) { viewModel.uiState.first { it.errorMessage != null } }
            assertNotNull(viewModel.uiState.value.errorMessage)
            assertTrue(viewModel.uiState.value.canRetryLastMutation)

            shouldFailSchedule.set(false)
            viewModel.retryError()
            withTimeout(5_000L) { viewModel.uiState.first { it.errorMessage == null } }
            assertNull(viewModel.uiState.value.errorMessage)
            assertEquals(1, scheduledBatches.size)
            assertEquals(4, scheduledBatches.single().size)
        }

    @Test
    fun `null batch callbacks fall back to single-item callbacks while still prefetching via getByIds`() =
        runBlocking {
            val offers =
                (0 until 3).map { idx ->
                    sampleOffer(
                        id = "offer-fallback-$idx",
                        expiryEpochMillis = anchorNowMillis + 48L * 3_600_000L,
                        status = ExtractedOfferStatus.ACTIVE,
                    )
                }
            seedOffers(offers)

            val countingDao = CountingExtractedOfferDao(database.extractedOfferDao())
            val bookmarkStore = InMemoryOfferBookmarkStore(initialIds = offers.map { it.offerId }.toSet())
            val scheduledSingle = CopyOnWriteArrayList<OfferExpiryReminderRequest>()
            val cancelledSingle = CopyOnWriteArrayList<String>()

            val viewModel =
                createViewModel(
                    dao = countingDao,
                    bookmarkStore = bookmarkStore,
                    initialAutoRemind = false,
                    onScheduleSingle = { scheduledSingle.add(it) },
                    onCancelSingle = { cancelledSingle.add(it) },
                    onScheduleBatch = null,
                    onCancelBatch = null,
                )

            viewModel.setAutoRemindBookmarkedOffers(true)
            assertEquals(0, countingDao.getByIdCalls.get())
            assertEquals(1, countingDao.getByIdsCalls.get())
            assertEquals(3, scheduledSingle.size)

            viewModel.setAutoRemindBookmarkedOffers(false)
            assertEquals(3, cancelledSingle.size)
        }

    @Test
    fun `OffersRoute forwards batch callbacks via attachReminderBridge and preserves CancellationException`() {
        val offer =
            sampleOffer(
                id = "offer-route-bridge",
                expiryEpochMillis = anchorNowMillis + 48L * 3_600_000L,
                status = ExtractedOfferStatus.ACTIVE,
            )
        runBlocking { seedOffers(listOf(offer)) }

        val bookmarkStore = InMemoryOfferBookmarkStore(initialIds = setOf(offer.offerId))
        val viewModel =
            createViewModel(
                dao = database.extractedOfferDao(),
                bookmarkStore = bookmarkStore,
                initialAutoRemind = true,
            )
        val batchCancelCalls = CopyOnWriteArrayList<List<String>>()
        val batchScheduleCalls = CopyOnWriteArrayList<List<OfferExpiryReminderRequest>>()

        composeRule.setContent {
            OffersRoute(
                onBackClick = {},
                onOpenSourceSms = { _, _ -> },
                viewModel = viewModel,
                onScheduleExpiryRemindersBatch = { batch -> batchScheduleCalls.add(batch) },
                onCancelExpiryRemindersBatch = { ids -> batchCancelCalls.add(ids) },
            )
        }
        composeRule.waitForIdle()

        viewModel.setAutoRemindBookmarkedOffers(false)
        composeRule.waitForIdle()
        assertEquals(1, batchCancelCalls.size)

        viewModel.setAutoRemindBookmarkedOffers(true)
        composeRule.waitForIdle()
        assertEquals(1, batchScheduleCalls.size)

        // Verify CancellationException does not get swallowed into ReminderSyncFailure
        viewModel.attachReminderBridge(
            onScheduleExpiryReminder = null,
            onCancelExpiryReminder = null,
            onScheduleExpiryRemindersBatch = null,
            onCancelExpiryRemindersBatch = { throw CancellationException("cancelled") },
        )
        viewModel.setAutoRemindBookmarkedOffers(false)
        composeRule.waitForIdle()
        assertNull(viewModel.uiState.value.errorMessage)
    }

    @Suppress("LongParameterList")
    private fun createViewModel(
        dao: ExtractedOfferDao,
        bookmarkStore: OfferBookmarkStore,
        initialAutoRemind: Boolean = true,
        onScheduleSingle: (suspend (OfferExpiryReminderRequest) -> Unit)? = null,
        onCancelSingle: (suspend (String) -> Unit)? = null,
        onScheduleBatch: (suspend (List<OfferExpiryReminderRequest>) -> Unit)? = null,
        onCancelBatch: (suspend (List<String>) -> Unit)? = null,
    ): OffersViewModel =
        OffersViewModel(
            extractedOfferDao = dao,
            clockMillis = { anchorNowMillis },
            zoneId = { ZoneId.of("UTC") },
            clockRefreshIntervalMillis = Long.MAX_VALUE,
            computationDispatcher = UnconfinedTestDispatcher(),
            ioDispatcher = UnconfinedTestDispatcher(),
            bookmarkStore = bookmarkStore,
            initialAutoRemindBookmarkedOffers = initialAutoRemind,
            onScheduleExpiryReminder = onScheduleSingle,
            onCancelExpiryReminder = onCancelSingle,
            onScheduleExpiryRemindersBatch = onScheduleBatch,
            onCancelExpiryRemindersBatch = onCancelBatch,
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

    private fun sampleOffer(
        id: String,
        expiryEpochMillis: Long?,
        status: String,
    ): ExtractedOfferEntity =
        ExtractedOfferEntity(
            offerId = id,
            sourceSmsId = "sms:${id.hashCode().and(0x7FFF)}",
            senderAddress = "AX-SWIGGY",
            merchantDisplayName = "Swiggy",
            merchantNormalized = "swiggy",
            couponCode = "SAVE20",
            discountSummary = "20% off",
            category = "FOOD",
            expiryEpochMillis = expiryEpochMillis,
            confidence = 0.95f,
            sourceBodyPreview = "Use SAVE20 for 20% off on Swiggy",
            status = status,
            receivedAtEpochMillis = anchorNowMillis - 1_000L,
            createdAtEpochMillis = anchorNowMillis,
            updatedAtEpochMillis = anchorNowMillis,
        )

    private class CountingExtractedOfferDao(
        private val delegate: ExtractedOfferDao,
    ) : ExtractedOfferDao by delegate {
        val getByIdCalls = AtomicInteger(0)
        val getByIdsCalls = AtomicInteger(0)

        override suspend fun getById(offerId: String): ExtractedOfferEntity? {
            getByIdCalls.incrementAndGet()
            return delegate.getById(offerId)
        }

        override suspend fun getByIds(offerIds: List<String>): List<ExtractedOfferEntity> {
            getByIdsCalls.incrementAndGet()
            return delegate.getByIds(offerIds)
        }
    }
}
