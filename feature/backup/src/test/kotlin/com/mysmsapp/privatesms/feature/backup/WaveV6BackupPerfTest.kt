package com.mysmsapp.privatesms.feature.backup

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.Telephony
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceEntity
import com.mysmsapp.privatesms.core.database.ExtractedOfferCategory
import com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
import com.mysmsapp.privatesms.core.database.ExtractedOfferStatus
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessagePartEntity
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupDataSource
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveV6BackupPerfTest {
    private lateinit var application: Application
    private lateinit var smsProvider: CountingThreadSmsContentProvider
    private lateinit var database: PrivateSmsDatabase
    private val executedSqlQueries = CopyOnWriteArrayList<String>()

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        Shadows.shadowOf(application).grantPermissions(Manifest.permission.READ_SMS)
        smsProvider = Robolectric.setupContentProvider(CountingThreadSmsContentProvider::class.java, "sms")
        executedSqlQueries.clear()
        database =
            Room
                .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor { it.run() }
                .setTransactionExecutor { it.run() }
                .setQueryCallback(
                    RoomDatabase.QueryCallback { sqlQuery, _ ->
                        executedSqlQueries.add(sqlQuery)
                    },
                ) { it.run() }
                .build()
    }

    @After
    fun tearDown() {
        database.close()
        smsProvider.clear()
    }

    @Test
    fun fullBackupRun_queriesTelephonySmsOnceAndReusesThreadAddressMap() =
        runBlocking {
            smsProvider.insertRow(threadId = 101L, address = "+91 98000-11111", body = "Hello 1", date = 1_765_000_001_000L)
            smsProvider.insertRow(threadId = 202L, address = "VK-HDFCBK", body = "Hello 2", date = 1_765_000_002_000L)
            smsProvider.insertRow(threadId = 101L, address = "+91 98000-11111", body = "Hello 3", date = 1_765_000_003_000L)

            database.threadTriageStateDao().upsert(
                ThreadTriageStateEntity(
                    threadKey = "thread:101",
                    isPinned = true,
                    pinnedAtMillis = 1_765_000_010_000L,
                    updatedAtMillis = 1_765_000_010_000L,
                ),
            )
            database.threadTriageStateDao().upsert(
                ThreadTriageStateEntity(
                    threadKey = "sender:vk-hdfcbk",
                    isStarred = true,
                    updatedAtMillis = 1_765_000_011_000L,
                ),
            )
            database.conversationNotificationPreferenceDao().upsert(
                ConversationNotificationPreferenceEntity(
                    threadKey = "thread:202",
                    isMuted = true,
                    updatedAtEpochMillis = 1_765_000_012_000L,
                ),
            )

            val normalizer = SenderAddressNormalizer()
            val expected101 = normalizer.normalize("+91 98000-11111")
            val expected202 = normalizer.normalize("VK-HDFCBK")

            smsProvider.resetQueryCount()
            StreamingDeviceBackupDataSource(
                context = application,
                database = database,
                providerGateway = null,
                attachmentCrypto = null,
                createdAtEpochMs = 1_765_000_050_000L,
            ).use { dataSource ->
                val sms = dataSource.smsMessages().toList()
                assertEquals(3, sms.size)
                assertEquals(1, smsProvider.queryCount.get())

                val triageStates = dataSource.threadTriageStates().toList()
                val notifPrefs = dataSource.conversationNotificationPreferences().toList()

                assertEquals(
                    "Full backup run should scan Telephony.Sms.CONTENT_URI exactly once",
                    1,
                    smsProvider.queryCount.get(),
                )
                val byThread = triageStates.associateBy { it.threadKey }
                assertEquals(expected101, byThread.getValue("thread:101").normalizedAddressKey)
                assertNull(byThread.getValue("sender:vk-hdfcbk").normalizedAddressKey)

                val prefByThread = notifPrefs.associateBy { it.threadKey }
                assertEquals(expected202, prefByThread.getValue("thread:202").normalizedAddressKey)
            }
        }

    @Test
    fun triageAndNotificationPrefsWithoutSmsScan_fallbackOnceAndCloseClearsCache() =
        runBlocking {
            smsProvider.insertRow(threadId = 303L, address = "+91 98000-22222", body = "Fallback msg", date = 1_765_000_001_000L)
            database.threadTriageStateDao().upsert(
                ThreadTriageStateEntity(
                    threadKey = "thread:303",
                    isPinned = true,
                    updatedAtMillis = 1_765_000_010_000L,
                ),
            )
            database.conversationNotificationPreferenceDao().upsert(
                ConversationNotificationPreferenceEntity(
                    threadKey = "thread:303",
                    isMuted = true,
                    updatedAtEpochMillis = 1_765_000_012_000L,
                ),
            )

            val expected303 = SenderAddressNormalizer().normalize("+91 98000-22222")
            smsProvider.resetQueryCount()

            val dataSource =
                StreamingDeviceBackupDataSource(
                    context = application,
                    database = database,
                    providerGateway = null,
                    attachmentCrypto = null,
                    createdAtEpochMs = 1_765_000_050_000L,
                )

            val triageStates = dataSource.threadTriageStates().toList()
            val notifPrefs = dataSource.conversationNotificationPreferences().toList()

            assertEquals(
                "Fallback scan should run at most once across triage and notification preferences",
                1,
                smsProvider.queryCount.get(),
            )
            assertEquals(expected303, triageStates.single().normalizedAddressKey)
            assertEquals(expected303, notifPrefs.single().normalizedAddressKey)

            // Closing clears the session-scoped thread-address cache.
            dataSource.close()

            val triageAfterClose = dataSource.threadTriageStates().toList()
            assertEquals(expected303, triageAfterClose.single().normalizedAddressKey)
            assertEquals(
                "Expected cache to be cleared by close(), triggering a fresh query if called again",
                2,
                smsProvider.queryCount.get(),
            )
            dataSource.close()
        }

    @Test
    fun loadSettings_batchesAllowlistedKeysAndSimPrefixWithoutRawLikeQueries() =
        runBlocking {
            val now = 1_765_000_100_000L
            database.appMetadataDao().upsertAll(
                listOf(
                    AppMetadataEntity("default_inbox_tab", "PERSONAL", now, now),
                    AppMetadataEntity("chat_font_size_option", "LARGE", now, now),
                    AppMetadataEntity("sms_signature_enabled", "true", now, now),
                    AppMetadataEntity("sms_signature_sim_1", "Sent from SIM 1", now, now),
                    AppMetadataEntity("sms_signature_sim_2", "Sent from SIM 2", now, now),
                    AppMetadataEntity("sms_signature_sim_not_a_number", "should-be-filtered", now, now),
                    AppMetadataEntity("secret_oauth_refresh_token", "must-never-export", now, now),
                ),
            )

            executedSqlQueries.clear()
            val settings =
                StreamingDeviceBackupDataSource(
                    context = application,
                    database = database,
                    providerGateway = null,
                    attachmentCrypto = null,
                    createdAtEpochMs = now,
                ).use { dataSource ->
                    dataSource.loadSettings()
                }

            assertEquals(
                mapOf(
                    "default_inbox_tab" to "PERSONAL",
                    "sms_signature_enabled" to "true",
                    "chat_font_size_option" to "LARGE",
                    "sms_signature_sim_1" to "Sent from SIM 1",
                    "sms_signature_sim_2" to "Sent from SIM 2",
                ),
                settings,
            )

            val appMetadataSelects =
                executedSqlQueries.filter { query ->
                    val normalized = query.lowercase()
                    normalized.contains("from app_metadata") && normalized.trimStart().startsWith("select")
                }
            assertTrue(
                "Expected batched app_metadata queries (<= 3), got ${appMetadataSelects.size}: $appMetadataSelects",
                appMetadataSelects.size <= 3,
            )
            assertFalse(
                "Must not execute raw SQL LIKE query for SIM signatures: $appMetadataSelects",
                appMetadataSelects.any { it.contains("LIKE", ignoreCase = true) },
            )
            assertTrue(
                "Expected batched IN query for allowlisted keys: $appMetadataSelects",
                appMetadataSelects.any { it.contains("metadata_key IN", ignoreCase = true) },
            )
        }

    @Test
    fun pendingScheduledSms_filtersScheduledStateInSqlite() =
        runBlocking {
            val now = 1_765_000_200_000L
            seedScheduledMessages(now)

            executedSqlQueries.clear()
            val pending =
                StreamingDeviceBackupDataSource(
                    context = application,
                    database = database,
                    providerGateway = null,
                    attachmentCrypto = null,
                    createdAtEpochMs = now,
                ).use { dataSource ->
                    dataSource.pendingScheduledSms().toList()
                }

            assertEquals(1, pending.size)
            assertEquals("sched-1", pending.single().scheduleUuid)
            assertEquals(1, pending.single().parts.size)
            val stateInWhereRegex = Regex("\\bWHERE\\s+(?:[a-z_][a-z0-9_]*\\.)?state\\s+IN\\b", RegexOption.IGNORE_CASE)
            assertTrue(
                "Expected SQLite state filter query on scheduled_messages, got: $executedSqlQueries",
                executedSqlQueries.any {
                    it.contains("scheduled_messages", ignoreCase = true) &&
                        stateInWhereRegex.containsMatchIn(it)
                },
            )
        }

    @Test
    fun pendingScheduledSms_excludesVaultedFormattedAndGroupMmsSchedules() =
        runBlocking {
            val now = 1_765_000_250_000L
            database.vaultTrashDao().upsertVaultedThread(
                com.mysmsapp.privatesms.core.database
                    .VaultedThreadEntity(42L, "+15550100123", now),
            )
            val dao = database.scheduledMessageLedgerDao()
            val groupJson =
                com.mysmsapp.privatesms.core.database.ScheduledMessageRecipientsCodec
                    .encode(listOf("+15550199999", "+1 (555) 010-0123"))
            val base =
                ScheduledMessageEntity(
                    scheduleUuid = "base",
                    conversationId = 0L,
                    recipientAddress = "+15550199999",
                    recipientDisplayName = "Contact",
                    bodyText = "Scheduled body",
                    scheduledForEpochMillis = now + 60_000L,
                    exactAlarmGranted = true,
                    state = ScheduledMessageState.SCHEDULED.name,
                    attemptCount = 0,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                )
            dao.upsertMessage(base.copy(scheduleUuid = "vaulted-formatted-backup", recipientAddress = "+1 (555) 010-0123"))
            dao.upsertMessage(
                base.copy(
                    scheduleUuid = "vaulted-group-backup",
                    conversationId = 77L,
                    isMms = true,
                    groupRecipientsJson = groupJson,
                ),
            )
            dao.upsertMessage(base.copy(scheduleUuid = "public-control-backup", conversationId = 99L))

            val pending =
                StreamingDeviceBackupDataSource(
                    context = application,
                    database = database,
                    providerGateway = null,
                    attachmentCrypto = null,
                    createdAtEpochMs = now,
                ).use { it.pendingScheduledSms().toList() }

            assertEquals(listOf("public-control-backup"), pending.map { it.scheduleUuid })
        }

    @Test
    fun savedOfferBookmarks_filtersSavedInSqliteAndPreservesOutputBeyond500UnsavedOffers() =
        runBlocking {
            val now = 1_765_000_300_000L
            seedSavedAndUnsavedOffers(now = now, unsavedCount = 510)

            executedSqlQueries.clear()
            val bookmarks =
                StreamingDeviceBackupDataSource(
                    context = application,
                    database = database,
                    providerGateway = null,
                    attachmentCrypto = null,
                    createdAtEpochMs = now,
                ).use { dataSource ->
                    dataSource.savedOfferBookmarks().toList()
                }

            assertEquals(listOf("offer-saved-exp", "offer-saved-no-exp"), bookmarks.map { it.offerId })
            val first = bookmarks.first()
            assertEquals("sms:saved-1", first.sourceSmsId)
            assertEquals("VM-MYNTRA-P", first.senderAddress)
            assertEquals("myntra", first.merchantNormalized)
            assertEquals("Myntra", first.merchantDisplayName)
            assertEquals("MYNTRA20", first.couponCode)
            assertEquals("20% off", first.discountSummary)
            assertEquals(now + 100_000L, first.expiryEpochMillis)
            assertEquals(ExtractedOfferCategory.SHOPPING, first.category)
            assertTrue(first.isSaved)
            assertEquals(now + 10L, first.savedAtEpochMillis)

            val offerSelects =
                executedSqlQueries.filter {
                    it.contains("extracted_offers", ignoreCase = true) && it.trimStart().startsWith("SELECT", ignoreCase = true)
                }
            val savedOfferWhereRegex =
                Regex("\\bWHERE\\s+(?:[a-z_][a-z0-9_]*\\.)?is_saved\\s*=\\s*1\\b", RegexOption.IGNORE_CASE)
            assertTrue(
                "Expected SQLite WHERE is_saved = 1 query on extracted_offers, got: $offerSelects",
                offerSelects.any { savedOfferWhereRegex.containsMatchIn(it) },
            )
            assertFalse(
                "Must not execute capped LIMIT 500 snapshot query on extracted_offers: $offerSelects",
                offerSelects.any { it.contains("LIMIT 500", ignoreCase = true) },
            )
        }

    private suspend fun seedSavedAndUnsavedOffers(
        now: Long,
        unsavedCount: Int,
    ) {
        val unsavedSmsIds = (1..unsavedCount).map { "sms:unsaved-$it" }
        val savedSmsIds = listOf("sms:saved-1", "sms:saved-2")
        database.passbookDao().upsertSmsMessages(
            (unsavedSmsIds + savedSmsIds).mapIndexed { idx, smsId ->
                SmsMessageMetaEntity(
                    smsId = smsId,
                    senderAddress = "VM-PROMO-P",
                    previewBody = "Promo $idx",
                    timestampEpochMillis = now + idx,
                    simSlot = 0,
                    category = "Promotions",
                    createdAt = now,
                    updatedAt = now,
                )
            },
        )
        val unsaved =
            unsavedSmsIds.mapIndexed { idx, smsId ->
                sampleOffer(
                    offerId = "offer-unsaved-$idx",
                    sourceSmsId = smsId,
                    expiryEpochMillis = now + idx + 1L,
                    now = now,
                    receivedAtEpochMillis = now + idx,
                )
            }
        val saved =
            listOf(
                sampleOffer("offer-saved-exp", "sms:saved-1", now + 100_000L, now, now + 1_000L).copy(
                    senderAddress = "VM-MYNTRA-P",
                    merchantNormalized = "myntra",
                    merchantDisplayName = "Myntra",
                    couponCode = "MYNTRA20",
                    discountSummary = "20% off",
                    confidence = 0.95f,
                    sourceBodyPreview = "Use MYNTRA20",
                    category = ExtractedOfferCategory.SHOPPING,
                    isSaved = true,
                    savedAtEpochMillis = now + 10L,
                ),
                sampleOffer("offer-saved-no-exp", "sms:saved-2", null, now, now + 2_000L).copy(
                    senderAddress = "VM-AMAZON-P",
                    merchantNormalized = "amazon",
                    merchantDisplayName = "Amazon",
                    couponCode = "AMZ50",
                    discountSummary = "Rs 50 off",
                    confidence = 0.92f,
                    status = ExtractedOfferStatus.USED,
                    sourceBodyPreview = "Use AMZ50",
                    category = ExtractedOfferCategory.SHOPPING,
                    isSaved = true,
                    savedAtEpochMillis = now + 20L,
                ),
            )
        database.extractedOfferDao().upsertAll(unsaved + saved)
    }

    private fun sampleOffer(
        offerId: String,
        sourceSmsId: String,
        expiryEpochMillis: Long?,
        now: Long,
        receivedAtEpochMillis: Long,
    ): ExtractedOfferEntity =
        ExtractedOfferEntity(
            offerId = offerId,
            sourceSmsId = sourceSmsId,
            senderAddress = "VM-SWIGGY-P",
            merchantNormalized = "swiggy",
            merchantDisplayName = "Swiggy",
            couponCode = "SWIGGY10",
            discountSummary = "10% off",
            expiryEpochMillis = expiryEpochMillis,
            confidence = 0.9f,
            status = ExtractedOfferStatus.ACTIVE,
            sourceBodyPreview = "Promo",
            receivedAtEpochMillis = receivedAtEpochMillis,
            createdAtEpochMillis = now,
            updatedAtEpochMillis = now,
            category = ExtractedOfferCategory.FOOD,
            isSaved = false,
            savedAtEpochMillis = null,
        )

    private suspend fun seedScheduledMessages(now: Long) {
        database.scheduledMessageLedgerDao().insertScheduledMessageWithParts(
            message =
                ScheduledMessageEntity(
                    scheduleUuid = "sched-1",
                    conversationId = 10L,
                    recipientAddress = "+91 98000-33333",
                    recipientDisplayName = "Alice",
                    bodyText = "Scheduled reminder",
                    scheduledForEpochMillis = now + 60_000L,
                    exactAlarmGranted = true,
                    state = ScheduledMessageState.SCHEDULED.name,
                    attemptCount = 0,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            parts =
                listOf(
                    ScheduledMessagePartEntity(
                        scheduleUuid = "sched-1",
                        partIndex = 0,
                        totalParts = 1,
                        charStartOffset = 0,
                        charEndOffset = 18,
                        state = "QUEUED",
                        requestCode = 1001,
                        attemptCount = 0,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                ),
        )
        database.scheduledMessageLedgerDao().upsertMessage(
            ScheduledMessageEntity(
                scheduleUuid = "sched-sent",
                conversationId = 10L,
                recipientAddress = "+91 98000-33333",
                recipientDisplayName = "Alice",
                bodyText = "Already sent",
                scheduledForEpochMillis = now - 60_000L,
                exactAlarmGranted = true,
                state = ScheduledMessageState.SENT.name,
                attemptCount = 1,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            ),
        )
    }
}

class CountingThreadSmsContentProvider : ContentProvider() {
    data class Row(
        val id: Long,
        val threadId: Long,
        val address: String,
        val body: String,
        val date: Long,
        val type: Int,
    )

    private val nextId = AtomicLong(1L)
    val rows = mutableListOf<Row>()
    val queryCount = AtomicInteger(0)

    fun insertRow(
        threadId: Long,
        address: String,
        body: String,
        date: Long,
        type: Int = Telephony.Sms.MESSAGE_TYPE_INBOX,
    ): Long {
        val id = nextId.incrementAndGet()
        rows.add(Row(id = id, threadId = threadId, address = address, body = body, date = date, type = type))
        return id
    }

    fun resetQueryCount() {
        queryCount.set(0)
    }

    fun clear() {
        rows.clear()
        queryCount.set(0)
    }

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        queryCount.incrementAndGet()
        val cols =
            arrayOf(
                Telephony.Sms._ID,
                Telephony.Sms.THREAD_ID,
                Telephony.Sms.ADDRESS,
                Telephony.Sms.BODY,
                Telephony.Sms.DATE,
                Telephony.Sms.DATE_SENT,
                Telephony.Sms.TYPE,
                Telephony.Sms.READ,
                Telephony.Sms.SEEN,
                Telephony.Sms.LOCKED,
                Telephony.Sms.SUBSCRIPTION_ID,
            )
        val cursor = MatrixCursor(cols)
        for (r in rows) {
            cursor.addRow(arrayOf<Any?>(r.id, r.threadId, r.address, r.body, r.date, r.date, r.type, 1, 1, 0, 1))
        }
        return cursor
    }

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri {
        val id = nextId.incrementAndGet()
        return ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, id)
    }

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    override fun getType(uri: Uri): String = "vnd.android.cursor.dir/sms"
}
