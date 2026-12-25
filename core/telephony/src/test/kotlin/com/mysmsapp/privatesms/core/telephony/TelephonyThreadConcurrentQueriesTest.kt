package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import android.os.Build
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class TelephonyThreadConcurrentQueriesTest {
    private lateinit var context: Context
    private lateinit var smsProvider: GatedConcurrentSmsProvider
    private lateinit var mmsProvider: GatedConcurrentMmsProvider
    private lateinit var ioDispatcher: ExecutorCoroutineDispatcher
    private lateinit var repository: AndroidTelephonyThreadRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        smsProvider = Robolectric.setupContentProvider(GatedConcurrentSmsProvider::class.java, "sms")
        mmsProvider = Robolectric.setupContentProvider(GatedConcurrentMmsProvider::class.java, "mms")
        smsProvider.rows.clear()
        mmsProvider.rows.clear()
        smsProvider.queryCount.set(0)
        mmsProvider.headerQueryCount.set(0)
        smsProvider.onQuery = null
        mmsProvider.onHeaderQuery = null
        ioDispatcher = Executors.newFixedThreadPool(4).asCoroutineDispatcher()
        repository = createConcurrentTestRepository(context = context, ioDispatcher = ioDispatcher)
    }

    @After
    fun tearDown() {
        ioDispatcher.close()
    }

    @Test
    fun `loadMessagesPageForThread overlaps SMS and MMS queries on resolved thread`() =
        runBlocking {
            smsProvider.rows +=
                ConcurrentSmsRow(
                    id = 1L,
                    threadId = 42L,
                    address = "+919876543210",
                    body = "Hello SMS",
                    dateMs = 1_730_000_100_000L,
                )
            mmsProvider.rows +=
                ConcurrentMmsRow(
                    id = 10L,
                    threadId = 42L,
                    dateSeconds = 1_730_000_200L,
                    address = "+919876543210",
                    caption = "Hello MMS",
                )

            val gate = OverlapGate(parties = 2)
            smsProvider.onQuery = { _, _, _, _ -> gate.awaitOverlap() }
            mmsProvider.onHeaderQuery = { _, _, _, _ -> gate.awaitOverlap() }

            val page =
                repository.loadMessagesPageForThread(
                    threadId = 42L,
                    fallbackAddress = "+919876543210",
                    beforeTimestampEpochMs = null,
                    pageSize = 50,
                )

            assertTrue("SMS and MMS page queries must overlap concurrently", gate.overlapSucceeded.get())
            assertEquals(2, gate.maxOverlap.get())
            assertEquals(listOf("sms:1", "mms:10"), page.records.map { it.stableMessageId })
        }

    @Test
    fun `loadMessagesRangeForThread overlaps SMS and MMS queries on resolved thread`() =
        runBlocking {
            smsProvider.rows +=
                ConcurrentSmsRow(
                    id = 2L,
                    threadId = 42L,
                    address = "+919876543210",
                    body = "Range SMS",
                    dateMs = 1_730_000_150_000L,
                )
            mmsProvider.rows +=
                ConcurrentMmsRow(
                    id = 11L,
                    threadId = 42L,
                    dateSeconds = 1_730_000_250L,
                    address = "+919876543210",
                    caption = "Range MMS",
                )

            val gate = OverlapGate(parties = 2)
            smsProvider.onQuery = { _, _, _, _ -> gate.awaitOverlap() }
            mmsProvider.onHeaderQuery = { _, _, _, _ -> gate.awaitOverlap() }

            val page =
                repository.loadMessagesRangeForThread(
                    threadId = 42L,
                    fallbackAddress = "+919876543210",
                    beforeCursor = null,
                    minTimestampEpochMs = 1_730_000_100_000L,
                    maxRecords = 50,
                )

            assertTrue("SMS and MMS range queries must overlap concurrently", gate.overlapSucceeded.get())
            assertEquals(2, gate.maxOverlap.get())
            assertEquals(listOf("sms:2", "mms:11"), page.records.map { it.stableMessageId })
        }

    @Test
    fun `loadMessagesPageForThread overlaps SMS and MMS queries on fallback address path`() =
        runBlocking {
            // threadId = 0 ensures resolveThreadIdByExactQuery returns null so loadFallbackAddressPage runs
            smsProvider.rows +=
                ConcurrentSmsRow(
                    id = 3L,
                    threadId = 0L,
                    address = "+919876543210",
                    body = "Fallback SMS",
                    dateMs = 1_730_000_100_000L,
                )
            mmsProvider.rows +=
                ConcurrentMmsRow(
                    id = 12L,
                    threadId = 0L,
                    dateSeconds = 1_730_000_200L,
                    address = "+919876543210",
                    caption = "Fallback MMS",
                )

            val gate = OverlapGate(parties = 2)
            smsProvider.onQuery = { _, projection, _, _ ->
                if (projection?.contains(Telephony.Sms.BODY) == true) {
                    gate.awaitOverlap()
                }
            }
            mmsProvider.onHeaderQuery = { _, _, _, sortOrder ->
                if (sortOrder?.contains("LIMIT") == true) {
                    gate.awaitOverlap()
                }
            }

            val page =
                repository.loadMessagesPageForThread(
                    threadId = -1L,
                    fallbackAddress = "+919876543210",
                    beforeTimestampEpochMs = null,
                    pageSize = 50,
                )

            assertTrue("Fallback SMS and MMS queries must overlap concurrently", gate.overlapSucceeded.get())
            assertEquals(2, gate.maxOverlap.get())
            assertEquals(listOf("sms:3", "mms:12"), page.records.map { it.stableMessageId })
        }

    @Test
    fun `searchSmsMatchesForThread overlaps SMS and MMS queries`() =
        runBlocking {
            smsProvider.rows +=
                ConcurrentSmsRow(
                    id = 4L,
                    threadId = 42L,
                    address = "+919876543210",
                    body = "Invoice 9981 confirmed",
                    dateMs = 1_730_000_100_000L,
                )
            mmsProvider.rows +=
                ConcurrentMmsRow(
                    id = 13L,
                    threadId = 42L,
                    dateSeconds = 1_730_000_200L,
                    address = "+919876543210",
                    caption = "Attached invoice 9981",
                )

            val gate = OverlapGate(parties = 2)
            smsProvider.onQuery = { _, _, _, _ -> gate.awaitOverlap() }
            mmsProvider.onHeaderQuery = { _, _, _, _ -> gate.awaitOverlap() }

            val result =
                repository.searchSmsMatchesForThread(
                    threadId = 42L,
                    fallbackAddress = "+919876543210",
                    query = "invoice",
                    beforeCursor = null,
                    limit = 20,
                )

            assertTrue("SMS and MMS search queries must overlap concurrently", gate.overlapSucceeded.get())
            assertEquals(2, gate.maxOverlap.get())
            assertEquals(listOf("mms:13", "sms:4"), result.matches.map { it.stableMessageId })
        }

    @Test
    fun `readThreadSignature overlaps SMS and MMS signature queries`() =
        runBlocking {
            smsProvider.rows +=
                ConcurrentSmsRow(
                    id = 5L,
                    threadId = 42L,
                    address = "+919876543210",
                    body = "Sig SMS",
                    dateMs = 1_730_000_100_000L,
                )
            mmsProvider.rows +=
                ConcurrentMmsRow(
                    id = 14L,
                    threadId = 42L,
                    dateSeconds = 1_730_000_200L,
                    address = "+919876543210",
                    caption = "Sig MMS",
                )

            val gate = OverlapGate(parties = 2)
            smsProvider.onQuery = { _, _, _, _ -> gate.awaitOverlap() }
            mmsProvider.onHeaderQuery = { _, _, _, _ -> gate.awaitOverlap() }

            val signature = repository.readThreadSignature(threadId = 42L, fallbackAddress = "+919876543210")

            assertTrue("SMS and MMS signature queries must overlap concurrently", gate.overlapSucceeded.get())
            assertEquals(2, gate.maxOverlap.get())
            assertNotNull(signature)
            assertEquals(1, signature!!.smsCount)
            assertEquals(5L, signature.maxSmsId)
            assertEquals(1, signature.mmsCount)
            assertEquals(14L, signature.maxMmsId)
        }

    @Test
    fun `non-cancellation exception in MMS provider preserves runCatching fallback and returns SMS rows`() =
        runBlocking {
            smsProvider.rows +=
                ConcurrentSmsRow(
                    id = 6L,
                    threadId = 42L,
                    address = "+919876543210",
                    body = "Surviving SMS",
                    dateMs = 1_730_000_100_000L,
                )
            mmsProvider.onHeaderQuery = { _, _, _, _ -> error("Simulated MMS provider failure") }

            val page =
                repository.loadMessagesPageForThread(
                    threadId = 42L,
                    fallbackAddress = "+919876543210",
                    beforeTimestampEpochMs = null,
                    pageSize = 50,
                )

            assertEquals(listOf("sms:6"), page.records.map { it.stableMessageId })
        }

    @Test
    fun `CancellationException in SMS query propagates immediately instead of being swallowed`() =
        runBlocking {
            val smsEntered = CountDownLatch(1)
            val cancelledCaught = AtomicBoolean(false)
            smsProvider.onQuery = { _, _, _, _ ->
                smsEntered.countDown()
                throw CancellationException("Simulated caller cancellation")
            }

            try {
                repository.loadMessagesPageForThread(
                    threadId = 42L,
                    fallbackAddress = "+919876543210",
                    beforeTimestampEpochMs = null,
                    pageSize = 50,
                )
            } catch (_: CancellationException) {
                cancelledCaught.set(true)
            }

            assertTrue(smsEntered.await(2, TimeUnit.SECONDS))
            assertTrue("Expected CancellationException to propagate", cancelledCaught.get())
        }
}
