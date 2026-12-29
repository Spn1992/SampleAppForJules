package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.ExportDateRangeFilter
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.ByteArrayOutputStream
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.measureNanoTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1070ChatExportMappingBenchmarkTest {
    @Test
    fun `loadFullExportMessages maps on ioDispatcher with zero OtpCodeExtractor calls and identical redaction`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = PrivateSmsDatabase.buildInMemoryForTest(context)
        val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "wave-n1070-export-io") }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        try {
            val rawRecords = buildSyntheticRecords(totalCount = 75, unloadedOtpIndex = 5, loadedOtpIndex = 71)
            val mappingThreads = CopyOnWriteArrayList<String>()
            val trackingList =
                object : AbstractList<ThreadSmsRecord>() {
                    override val size: Int get() = rawRecords.size

                    override fun get(index: Int): ThreadSmsRecord {
                        mappingThreads += Thread.currentThread().name
                        return rawRecords[index]
                    }
                }
            val vm = createBoundViewModel(context, db, ioDispatcher) { trackingList }
            mappingThreads.clear()

            val callerThread = Thread.currentThread().name
            mockkObject(OtpCodeExtractor)
            val exported =
                try {
                    val result = runBlocking { vm.loadFullExportMessages() }
                    verify(exactly = 0) { OtpCodeExtractor.extractOtpCode(any()) }
                    result
                } finally {
                    unmockkObject(OtpCodeExtractor)
                }

            assertEquals(75, exported.size)
            assertTrue("Mapping must read records on ioDispatcher", mappingThreads.isNotEmpty())
            assertTrue(
                "All mapping must run on wave-n1070-export-io, saw: ${mappingThreads.toSet()}",
                mappingThreads.all { it.startsWith("wave-n1070-export-io") && it != callerThread },
            )
            assertFalse("Unloaded message must not pre-extract OTP on load", exported[4].isOtpLabeled)
            assertTrue("Loaded OTP-labeled message must keep isOtpLabeled=true", exported[70].isOtpLabeled)

            assertRedactedExportOutput(exported)
        } finally {
            db.close()
            ioDispatcher.close()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun `synthetic 5000 message export benchmark confirms 3x load reduction`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = PrivateSmsDatabase.buildInMemoryForTest(context)
        val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "wave-n1070-bench-io") }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        try {
            val records = buildSyntheticRecords(totalCount = 5_000, unloadedOtpIndex = 10, loadedOtpIndex = 4_995)
            val loadCounter = AtomicInteger(0)
            val vm = createBoundViewModel(context, db, ioDispatcher) { records.also { loadCounter.incrementAndGet() } }
            val dateFilter =
                ExportDateRangeFilter.custom(
                    startEpochMs = records[2_500].timestampEpochMs,
                    endEpochMs = records.last().timestampEpochMs,
                )

            loadCounter.set(0)
            var baselineCount = 0
            val baselineNs =
                measureNanoTime {
                    runBlocking {
                        val preview = vm.loadFullExportMessages()
                        val previewCount = ChatExportScope.FULL_CONVERSATION.filterMessages(preview, dateFilter).size
                        val validation = vm.loadFullExportMessages()
                        val hasMatches = ChatExportScope.FULL_CONVERSATION.filterMessages(validation, dateFilter).isNotEmpty()
                        assertTrue(previewCount == 2_500 && hasMatches)
                        baselineCount = exportCount(vm.loadFullExportMessages(), dateFilter)
                    }
                }
            val baselineLoads = loadCounter.get()

            loadCounter.set(0)
            var cachedCount = 0
            val cachedNs =
                measureNanoTime {
                    runBlocking {
                        val snapshot = vm.loadFullExportMessages()
                        val previewCount = ChatExportScope.FULL_CONVERSATION.filterMessages(snapshot, dateFilter).size
                        val hasMatches = ChatExportScope.FULL_CONVERSATION.filterMessages(snapshot, dateFilter).isNotEmpty()
                        assertTrue(previewCount == 2_500 && hasMatches)
                        cachedCount = exportCount(snapshot, dateFilter)
                    }
                }
            val cachedLoads = loadCounter.get()

            assertEquals(3, baselineLoads)
            assertEquals(1, cachedLoads)
            assertTrue("Expected at least 3x load reduction", baselineLoads / cachedLoads >= 3)
            assertEquals(baselineCount, cachedCount)
            assertEquals(2_500, cachedCount)
            assertTrue("Expected valid benchmark timings ($baselineNs vs $cachedNs ns)", baselineNs > 0L && cachedNs > 0L)
        } finally {
            db.close()
            ioDispatcher.close()
            ioExecutor.shutdownNow()
        }
    }

    private fun assertRedactedExportOutput(exported: List<ExportableChatMessage>) =
        runBlocking {
            val out = ByteArrayOutputStream()
            val exportResult =
                PerChatExporter.exportToStream(
                    conversationTitle = "+919820144120",
                    messages = exported,
                    format = ChatExportFormat.TXT,
                    outputStream = out,
                    zoneId = ZoneOffset.UTC,
                )
            val transcript = out.toString(Charsets.UTF_8.name())
            assertEquals(75, exportResult.exportedMessageCount)
            assertFalse("Unloaded OTP must be redacted by PerChatExporter", transcript.contains("445566"))
            assertFalse("Loaded OTP must be redacted by PerChatExporter", transcript.contains("778899"))
            assertTrue(transcript.contains(REDACTED_OTP_PLACEHOLDER))
        }

    private suspend fun exportCount(
        messages: List<ExportableChatMessage>,
        dateFilter: ExportDateRangeFilter,
    ): Int =
        PerChatExporter
            .exportToStream(
                conversationTitle = "Bench",
                messages = messages,
                format = ChatExportFormat.TXT,
                outputStream = ByteArrayOutputStream(),
                dateRangeFilter = dateFilter,
                zoneId = ZoneOffset.UTC,
            ).exportedMessageCount

    private fun buildSyntheticRecords(
        totalCount: Int,
        unloadedOtpIndex: Int,
        loadedOtpIndex: Int,
    ): List<ThreadSmsRecord> =
        (1..totalCount).map { idx ->
            val body =
                when (idx) {
                    unloadedOtpIndex -> "Your OTP code is 445566"
                    loadedOtpIndex -> "Your OTP code is 778899"
                    else -> "History message $idx"
                }
            ThreadSmsRecord(
                providerId = idx.toLong(),
                threadId = 42L,
                address = "+919820144120",
                body = body,
                timestampEpochMs = 1_765_000_000_000L + idx * 60_000L,
                smsType = if (idx % 2 == 0) Telephony.Sms.MESSAGE_TYPE_SENT else Telephony.Sms.MESSAGE_TYPE_INBOX,
                subId = 1,
                isRead = true,
            )
        }

    private fun createBoundViewModel(
        context: Context,
        db: PrivateSmsDatabase,
        ioDispatcher: CoroutineDispatcher,
        loadRecords: () -> List<ThreadSmsRecord>,
    ): LiveConversationViewModel {
        val repo =
            object : TelephonyThreadRepository {
                override suspend fun resolveThreadId(address: String): Long = 42L

                override suspend fun loadMessagesForThread(
                    threadId: Long,
                    fallbackAddress: String?,
                ): List<ThreadSmsRecord> = loadRecords()

                override suspend fun markThreadAsRead(
                    threadId: Long,
                    fallbackAddress: String?,
                ): Int = 0
            }
        val noOpSorter =
            mockk<BackgroundInboxSorter>(relaxed = true).also {
                every { it.sortingState } returns MutableStateFlow(InboxSortingState.UpToDate(0))
            }
        val vm =
            LiveConversationViewModel(
                scopedInboxRepository = ScopedInboxRepository(db, ioDispatcher = ioDispatcher),
                offlinePassbookRepository = OfflinePassbookRepository(db.passbookDao()),
                telephonyThreadRepository = repo,
                outboundSmsCustodyHandler =
                    OutboundSmsCustodyHandler(
                        context = context,
                        smsTransportGateway = mockk<SmsTransportGateway>(relaxed = true),
                        notificationDispatcher = mockk<SmsNotificationDispatcher>(relaxed = true),
                        backgroundInboxSorter = noOpSorter,
                    ),
                ioDispatcher = ioDispatcher,
            )
        vm.bindConversation(senderAddress = "+919820144120", threadId = 42L)
        val deadlineMs = System.currentTimeMillis() + 5_000L
        while (
            System.currentTimeMillis() < deadlineMs &&
            (
                vm.uiState.value.messages.size != TelephonyThreadRepository.DEFAULT_THREAD_PAGE_SIZE ||
                    !vm.uiState.value.hasMoreOlderMessages
            )
        ) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(10L)
        }
        assertEquals(
            "Expected bound thread page to load",
            TelephonyThreadRepository.DEFAULT_THREAD_PAGE_SIZE,
            vm.uiState.value.messages.size,
        )
        assertTrue("Expected hasMoreOlderMessages=true", vm.uiState.value.hasMoreOlderMessages)
        return vm
    }
}
