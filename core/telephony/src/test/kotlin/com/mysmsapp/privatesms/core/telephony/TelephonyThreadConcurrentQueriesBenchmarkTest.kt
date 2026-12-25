package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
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
import java.util.concurrent.Executors

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class TelephonyThreadConcurrentQueriesBenchmarkTest {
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

        smsProvider.rows +=
            ConcurrentSmsRow(
                id = 1L,
                threadId = 42L,
                address = "+919876543210",
                body = "Benchmark invoice SMS",
                dateMs = 1_730_000_100_000L,
            )
        mmsProvider.rows +=
            ConcurrentMmsRow(
                id = 10L,
                threadId = 42L,
                dateSeconds = 1_730_000_200L,
                address = "+919876543210",
                caption = "Benchmark invoice MMS",
            )
    }

    @After
    fun tearDown() {
        ioDispatcher.close()
    }

    @Test
    fun `page range search and signature wall-clock latency reflects slower branch rather than sum of SMS and MMS delays`() =
        runBlocking {
            // Warm up Robolectric ContentResolver, thread pool, and Kotlin reflection/classes before timing
            repository.loadMessagesPageForThread(threadId = 42L, fallbackAddress = "+919876543210")

            smsProvider.onQuery = { _, _, _, _ -> Thread.sleep(SMS_DELAY_MS) }
            mmsProvider.onHeaderQuery = { _, _, _, _ -> Thread.sleep(MMS_DELAY_MS) }

            val pageMs =
                measureWallClockMs {
                    val page = repository.loadMessagesPageForThread(threadId = 42L, fallbackAddress = "+919876543210")
                    assertEquals(2, page.records.size)
                }
            val rangeMs =
                measureWallClockMs {
                    val range =
                        repository.loadMessagesRangeForThread(
                            threadId = 42L,
                            fallbackAddress = "+919876543210",
                            beforeCursor = null,
                            minTimestampEpochMs = 1_730_000_000_000L,
                            maxRecords = 50,
                        )
                    assertEquals(2, range.records.size)
                }
            val searchMs =
                measureWallClockMs {
                    val search =
                        repository.searchSmsMatchesForThread(
                            threadId = 42L,
                            fallbackAddress = "+919876543210",
                            query = "invoice",
                            beforeCursor = null,
                            limit = 20,
                        )
                    assertEquals(2, search.matches.size)
                }
            val signatureMs =
                measureWallClockMs {
                    val sig = repository.readThreadSignature(threadId = 42L, fallbackAddress = "+919876543210")
                    assertNotNull(sig)
                }

            val sequentialSumMs = SMS_DELAY_MS + MMS_DELAY_MS
            val maxAllowedMs = sequentialSumMs - CONCURRENCY_MARGIN_MS
            println(
                "CONCURRENT_QUERY_BENCHMARK sms_delay_ms=$SMS_DELAY_MS mms_delay_ms=$MMS_DELAY_MS " +
                    "sequential_sum_ms=$sequentialSumMs page_ms=$pageMs range_ms=$rangeMs " +
                    "search_ms=$searchMs signature_ms=$signatureMs",
            )

            assertTrue("Expected page load ($pageMs ms) < $maxAllowedMs ms (sequential sum $sequentialSumMs ms)", pageMs < maxAllowedMs)
            assertTrue("Expected range load ($rangeMs ms) < $maxAllowedMs ms (sequential sum $sequentialSumMs ms)", rangeMs < maxAllowedMs)
            assertTrue("Expected search ($searchMs ms) < $maxAllowedMs ms (sequential sum $sequentialSumMs ms)", searchMs < maxAllowedMs)
            assertTrue(
                "Expected signature read ($signatureMs ms) < $maxAllowedMs ms (sequential sum $sequentialSumMs ms)",
                signatureMs < maxAllowedMs,
            )
        }

    private suspend fun measureWallClockMs(block: suspend () -> Unit): Long {
        val startNs = System.nanoTime()
        block()
        return (System.nanoTime() - startNs) / 1_000_000L
    }

    companion object {
        private const val SMS_DELAY_MS = 180L
        private const val MMS_DELAY_MS = 180L
        private const val CONCURRENCY_MARGIN_MS = 80L
    }
}
