package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
@Suppress("TooManyFunctions")
class WaveAb1DatabaseOptimizationTest {
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `BlockRuleMatcher pre-parsed rules match SENDER, HEADER, PREFIX, and KEYWORD identically`() =
        runBlocking {
            val rules = sampleBlockRules()
            db.blockRuleDao().upsertRulesInTransaction(rules)
            val matcher = BlockRuleMatcher(db.blockRuleDao())
            val compiled = matcher.loadCompiledRules()

            assertEquals(4, compiled.size)
            assertFalse(compiled.isEmpty)

            assertEquals("r-sender", matcher.findMatchingRule(compiled, "9820144120", "hello", isSavedContact = false)?.ruleId)
            assertTrue(matcher.isBlocked(rules, "+91-98201 44120", "hello", isSavedContact = false))

            assertEquals("r-header", matcher.findMatchingRule(compiled, "VM-HDFCBK-S", "offer", isSavedContact = false)?.ruleId)
            assertTrue(matcher.isBlocked(rules, "HDFCBK", "offer", isSavedContact = false))

            assertEquals("r-prefix", matcher.findMatchingRule(compiled, "+911408889999", "promo", isSavedContact = false)?.ruleId)
            assertTrue(matcher.isBlocked(rules, "1409988776", "promo", isSavedContact = false))

            assertEquals(
                "r-keyword",
                matcher.findMatchingRule(compiled, "+919999900000", "Click to Win Free Loan!", isSavedContact = false)?.ruleId,
            )
            assertTrue(matcher.isBlocked(rules, "+919999900000", "win free loan", isSavedContact = false))

            assertNull(matcher.findMatchingRule(compiled, "+919999900000", "Normal personal message", isSavedContact = false))
            assertFalse(matcher.isBlocked(rules, "+919999900000", "Normal personal message", isSavedContact = false))

            val updatedRules = rules.filterNot { it.ruleId == "r-keyword" }
            assertFalse(matcher.isBlocked(updatedRules, "+919999900000", "win free loan", isSavedContact = false))
            assertTrue(matcher.isBlocked(updatedRules, "1409988776", "promo", isSavedContact = false))
        }

    @Test
    fun `VaultTrashDao indexed existence checks and batch restore transactions work accurately`() =
        runBlocking {
            val dao = db.vaultTrashDao()
            assertFalse(dao.hasProtectedVaultItems())
            assertFalse(dao.hasExistingProtectedVaultItems())

            val trashSmsIds =
                dao.insertRestoredVaultTrashSmsBatch(
                    listOf(
                        sampleRestoredSmsItem(
                            threadId = 10L,
                            providerId = 1001L,
                            state = MessageStorageState.TRASH_OWNED,
                            originBeforeTrash = MessageStorageState.PROVIDER_BACKED,
                        ),
                    ),
                )
            assertEquals(1, trashSmsIds.size)
            assertFalse(dao.hasProtectedVaultItems())
            assertTrue(10L in dao.findThreadIdsWithMessageState(listOf(10L), MessageStorageState.TRASH_OWNED))
            assertFalse(10L in dao.findThreadIdsWithMessageState(listOf(10L), MessageStorageState.VAULT_OWNED))
            assertEquals(1, dao.countHiddenInThread(10L, MessageStorageState.TRASH_OWNED))

            val vaultSmsIds =
                dao.insertRestoredVaultTrashSmsBatch(
                    listOf(
                        sampleRestoredSmsItem(20L, 2001L, MessageStorageState.VAULT_OWNED, null),
                    ),
                )
            val vaultMmsIds = dao.insertRestoredVaultTrashMmsBatch(listOf(sampleRestoredMmsItem(threadId = 20L, providerId = 2002L)))
            assertEquals(1, vaultMmsIds.size)
            assertTrue(dao.hasProtectedVaultItems())
            assertTrue(dao.hasExistingProtectedVaultItems())
            assertEquals(2, dao.countHiddenInThread(20L, MessageStorageState.VAULT_OWNED))

            dao.upsertVaultedThreadsAndTombstonesBatch(
                vaultedThreads =
                    listOf(
                        VaultedThreadEntity(20L, "+919800000002", 2000L),
                        VaultedThreadEntity(30L, "+919800000003", 3000L),
                    ),
                tombstones =
                    listOf(
                        SuppressionTombstoneEntity(
                            messageMetaId = vaultSmsIds.single(),
                            protocol = MessageProtocol.SMS,
                            suppressedProviderId = 2001L,
                            suppressedProviderUri = "content://sms/2001",
                            envelopeFingerprint = "fp-2001",
                            ownershipState = MessageStorageState.VAULT_OWNED,
                            createdAtMillis = 2000L,
                        ),
                    ),
            )
            val vaultedThreadIds = dao.getAllVaultedThreads().map { it.threadId }.toSet()
            assertTrue(20L in vaultedThreadIds)
            assertFalse(99L in vaultedThreadIds)
            assertEquals(setOf(20L, 30L), vaultedThreadIds)
        }

    private suspend fun VaultTrashDao.countHiddenInThread(
        threadId: Long,
        state: MessageStorageState,
    ): Int =
        getHiddenMessageMetasPage(afterMessageMetaId = 0L, limit = 10).count {
            it.threadId == threadId && it.storageState == state
        }

    @Test
    fun `AppMetadataDao upsertValue sets timestamps on insert and preserves createdAt on update`() =
        runBlocking {
            val dao = db.appMetadataDao()
            dao.upsertValue(key = "retention_otp_window", value = "HOURS_24", nowMillis = 1_000L)
            val inserted = dao.getByKey("retention_otp_window")!!
            assertEquals("HOURS_24", inserted.metadataValue)
            assertEquals(1_000L, inserted.createdAtEpochMillis)
            assertEquals(1_000L, inserted.updatedAtEpochMillis)

            dao.upsertValue(key = "retention_otp_window", value = "DAYS_7", nowMillis = 4_500L)
            val updated = dao.getByKey("retention_otp_window")!!
            assertEquals("DAYS_7", updated.metadataValue)
            assertEquals(1_000L, updated.createdAtEpochMillis)
            assertEquals(4_500L, updated.updatedAtEpochMillis)
        }

    @Test
    fun `ExtractedOfferDao ordering, bounding, and syncExtractedOffersBatch work correctly`() =
        runBlocking {
            val dao = db.extractedOfferDao()
            seedPromoSmsRows(listOf("sms-1", "sms-2", "sms-3", "sms-4"))
            dao.syncExtractedOffersBatch(
                ineligibleSourceSmsIds = emptyList(),
                newOffers =
                    listOf(
                        sampleOffer("offer-null-old", "sms-1", expiry = null, receivedAt = 1000L),
                        sampleOffer("offer-null-new", "sms-2", expiry = null, receivedAt = 2000L),
                        sampleOffer("offer-exp-later", "sms-3", expiry = 9000L, receivedAt = 1500L),
                        sampleOffer("offer-exp-soon", "sms-4", expiry = 5000L, receivedAt = 1200L),
                    ),
            )

            val ordered = dao.observeOffers().first()
            assertEquals(
                listOf("offer-exp-soon", "offer-exp-later", "offer-null-new", "offer-null-old"),
                ordered.map { it.offerId },
            )
            assertEquals(ordered.map { it.offerId }, dao.getAllOffersSnapshot().map { it.offerId })

            assertEquals(2, dao.observeOffers(limit = 2).first().size)

            dao.syncExtractedOffersBatch(
                ineligibleSourceSmsIds = listOf("sms-1", "sms-3"),
                newOffers = emptyList(),
            )
            assertEquals(
                listOf("offer-exp-soon", "offer-null-new"),
                dao.getAllOffersSnapshot().map { it.offerId },
            )
        }

    @Test
    fun `batched DAO transactions persist rules, folders, metadata, and passbook search bounds`() =
        runBlocking {
            db.scopedMoveRuleDao().upsertRulesInTransaction(
                listOf(
                    ScopedMoveRuleEntity(
                        ruleId = "sr-1",
                        normalizedSender = "HDFCBK",
                        displaySender = "AD-HDFCBK-T",
                        scope = RuleScope.ALL_NON_OTP.name,
                        targetCategory = SmsCategory.TRANSACTIONS.name,
                        customFolderName = null,
                        normalizedTemplateHash = "a".repeat(64),
                        scopedCompositeKey = "ALL_NON_OTP:HDFCBK",
                        intentLabelsCsv = "",
                        createdAtEpochMs = 1000L,
                        updatedAtEpochMs = 1000L,
                    ),
                ),
            )
            assertEquals(1, db.scopedMoveRuleDao().getAllRules().size)

            db.singleMessageOverrideDao().upsertOverridesInTransaction(
                listOf(SingleMessageOverrideEntity("sms-ov-1", SmsCategory.PERSONAL.name, null, 1000L)),
            )
            assertEquals(1, db.singleMessageOverrideDao().getAllOverrides().size)

            db.customFolderDao().upsertFoldersInTransaction(
                listOf(
                    CustomFolderEntity("f-1", "Receipts", "receipts", 1000L, 1000L),
                    CustomFolderEntity("f-2", "Travel", "travel", 1000L, 1000L),
                ),
            )
            assertEquals(2, db.customFolderDao().getAllFolders().size)

            db.starredMessageDao().starAll(listOf(StarredMessageEntity("sms:1", 1000L), StarredMessageEntity("sms:2", 2000L)))
            assertEquals(2, db.starredMessageDao().getStarredMessageIds().size)

            db.appMetadataDao().upsertAll(
                listOf(AppMetadataEntity("k1", "v1", 1000L, 1000L), AppMetadataEntity("k2", "v2", 1000L, 1000L)),
            )
            assertEquals("v2", db.appMetadataDao().getByKey("k2")?.metadataValue)
        }

    @Test
    fun `PassbookDao bounded search and observeSmsById work accurately`() =
        runBlocking {
            val passbookRepo = OfflinePassbookRepository(db.passbookDao())
            db.passbookDao().upsertSmsMessages(
                (1..5).map { idx ->
                    SmsMessageMetaEntity(
                        smsId = "sms-pb-$idx",
                        senderAddress = "AD-HDFCBK-T",
                        previewBody = "INR ${idx}00 debited to Swiggy",
                        timestampEpochMillis = 1000L * idx,
                        simSlot = 0,
                        category = "Transactions",
                        createdAt = 1000L * idx,
                        updatedAt = 1000L * idx,
                    )
                },
            )
            assertEquals(2, passbookRepo.searchMessages("Swiggy", limit = 2).first().size)
            assertEquals(2, passbookRepo.searchMessages("", limit = 2).first().size)
            assertEquals("sms-pb-3", passbookRepo.observeSmsById("sms-pb-3").first()?.smsId)
        }

    @Test
    fun `batched reminder and scheduled message ledger transactions persist atomically`() =
        runBlocking {
            db.reminderScheduleDao().upsertRemindersWithSchedulesBatch(
                reminders =
                    listOf(
                        ReminderEntity(
                            reminderId = "rem-1",
                            reminderType = ReminderType.BILL.name,
                            title = "Power Bill",
                            eventEpochMillis = 5000L,
                            status = ReminderStatus.ACTIVE.name,
                            createdAtEpochMillis = 1000L,
                            updatedAtEpochMillis = 1000L,
                        ),
                    ),
                schedules =
                    listOf(
                        ReminderScheduleEntity(
                            scheduleId = "sched-1",
                            reminderId = "rem-1",
                            triggerEpochMillis = 4000L,
                            exactAlarmGranted = true,
                            createdAtEpochMillis = 1000L,
                            updatedAtEpochMillis = 1000L,
                        ),
                    ),
            )
            val loadedReminder = db.reminderScheduleDao().getReminderWithSchedules("rem-1")
            assertEquals(1, loadedReminder?.schedules?.size)
        }

    @Test
    fun `insertRestoredVaultTrashSmsBatch persists 200 items in order, clears FTS, and uses bulk DAO calls`() =
        runBlocking {
            val dao = db.vaultTrashDao()
            val countingDao = CountingVaultTrashDao(dao)

            assertEquals(emptyList<Long>(), countingDao.insertRestoredVaultTrashSmsBatch(emptyList()))
            assertEquals(0, countingDao.totalWriteCalls())

            val batchSize = 200
            seedStaleFtsRows(dao, 1L..batchSize.toLong())
            val items = buildRestoredSmsBatch(batchSize)

            val insertedIds = countingDao.insertRestoredVaultTrashSmsBatch(items)
            assertEquals(batchSize, insertedIds.size)
            assertEquals(batchSize, insertedIds.distinct().size)

            assertEquals(1, countingDao.insertMessageMetasCalls)
            assertEquals(0, countingDao.insertMessageMetaCalls)
            assertEquals(1, countingDao.upsertArchivedSmsBatchCalls)
            assertEquals(0, countingDao.upsertArchivedSmsCalls)
            assertEquals(1, countingDao.deleteFtsEntriesByIdsCalls)

            val metasById = dao.getMessageMetasByIds(insertedIds).associateBy { it.messageMetaId }
            val envelopesById = dao.getArchivedSmsByIds(insertedIds).associateBy { it.messageMetaId }
            assertEquals(batchSize, metasById.size)
            assertEquals(batchSize, envelopesById.size)

            items.forEachIndexed { index, item ->
                val metaId = insertedIds[index]
                val meta = requireNotNull(metasById[metaId])
                val envelope = requireNotNull(envelopesById[metaId])
                assertNull(meta.providerMessageId)
                assertEquals(item.meta.threadId, meta.threadId)
                assertEquals(item.meta.storageState, meta.storageState)
                assertEquals(metaId, envelope.messageMetaId)
                assertEquals(item.smsEnvelope.originalProviderId, envelope.originalProviderId)
                assertEquals(item.smsEnvelope.body, envelope.body)
            }
            assertTrue(dao.getFtsSearchableBodiesByIds(insertedIds).isEmpty())
        }

    @Test
    fun `insertRestoredVaultTrashMmsBatch persists 50 mixed items in order, clears FTS, and uses bulk DAO calls`() =
        runBlocking {
            val dao = db.vaultTrashDao()
            val countingDao = CountingVaultTrashDao(dao)

            assertEquals(emptyList<Long>(), countingDao.insertRestoredVaultTrashMmsBatch(emptyList()))
            assertEquals(0, countingDao.totalWriteCalls())

            val batchSize = 50
            seedStaleFtsRows(dao, 1L..batchSize.toLong())
            val items = buildMixedRestoredMmsBatch(batchSize)

            val insertedIds = countingDao.insertRestoredVaultTrashMmsBatch(items)
            assertEquals(batchSize, insertedIds.size)
            assertEquals(batchSize, insertedIds.distinct().size)

            assertEquals(1, countingDao.insertMessageMetasCalls)
            assertEquals(0, countingDao.insertMessageMetaCalls)
            assertEquals(1, countingDao.upsertArchivedMmsPdusCalls)
            assertEquals(0, countingDao.upsertArchivedMmsPduCalls)
            assertEquals(1, countingDao.insertArchivedMmsAddrsCalls)
            assertEquals(1, countingDao.insertArchivedMmsPartsCalls)
            assertEquals(1, countingDao.deleteFtsEntriesByIdsCalls)

            verifyRestoredMmsBatchPersistence(dao, items, insertedIds)
            assertTrue(dao.getFtsSearchableBodiesByIds(insertedIds).isEmpty())
        }

    @Test
    fun `insertRestoredVaultTrashMmsBatch skips empty child table writes when all items lack addrs and parts`() =
        runBlocking {
            val dao = db.vaultTrashDao()
            val countingDao = CountingVaultTrashDao(dao)
            val items =
                (1..5).map { idx ->
                    sampleRestoredMmsItem(
                        threadId = 500L + idx,
                        providerId = 9000L + idx,
                        addrs = emptyList(),
                        parts = emptyList(),
                    )
                }

            val insertedIds = countingDao.insertRestoredVaultTrashMmsBatch(items)
            assertEquals(5, insertedIds.size)
            assertEquals(1, countingDao.insertMessageMetasCalls)
            assertEquals(1, countingDao.upsertArchivedMmsPdusCalls)
            assertEquals(0, countingDao.insertArchivedMmsAddrsCalls)
            assertEquals(0, countingDao.insertArchivedMmsPartsCalls)
            assertEquals(1, countingDao.deleteFtsEntriesByIdsCalls)
            assertTrue(dao.getArchivedMmsAddrsByIds(insertedIds).isEmpty())
            assertTrue(dao.getArchivedMmsPartsByIds(insertedIds).isEmpty())
        }

    private fun sampleBlockRules(): List<BlockRuleEntity> =
        listOf(
            BlockRuleEntity("r-invalid", "UNKNOWN_TYPE", "ignored", "ignored", 100L, 100L),
            BlockRuleEntity("r-sender", BlockRuleType.SENDER.name, "+91 98201-44120", "+919820144120", 200L, 200L),
            BlockRuleEntity("r-header", BlockRuleType.HEADER.name, "AD-HDFCBK-P", "AD-HDFCBK-P", 300L, 300L),
            BlockRuleEntity("r-prefix", BlockRuleType.PREFIX.name, "140", "140", 400L, 400L),
            BlockRuleEntity("r-keyword", BlockRuleType.KEYWORD.name, "WIN FREE LOAN", "win free loan", 500L, 500L),
        )

    private suspend fun seedPromoSmsRows(smsIds: List<String>) {
        db.passbookDao().upsertSmsMessages(
            smsIds.mapIndexed { index, smsId ->
                SmsMessageMetaEntity(
                    smsId = smsId,
                    senderAddress = "AD-PROMO-P",
                    previewBody = "Promo offer $index",
                    timestampEpochMillis = 1000L + index,
                    simSlot = 0,
                    category = "Promotions",
                    createdAt = 1000L + index,
                    updatedAt = 1000L + index,
                )
            },
        )
    }

    private fun sampleOffer(
        offerId: String,
        sourceSmsId: String,
        expiry: Long?,
        receivedAt: Long,
    ): ExtractedOfferEntity =
        ExtractedOfferEntity(
            offerId = offerId,
            sourceSmsId = sourceSmsId,
            senderAddress = "AD-PROMO-P",
            merchantNormalized = "merchant",
            merchantDisplayName = "Merchant",
            couponCode = "CODE100",
            discountSummary = "Flat 100 off",
            expiryEpochMillis = expiry,
            confidence = 0.9f,
            status = ExtractedOfferStatus.ACTIVE,
            sourceBodyPreview = "Use CODE100",
            receivedAtEpochMillis = receivedAt,
            createdAtEpochMillis = receivedAt,
            updatedAtEpochMillis = receivedAt,
        )
}

private suspend fun seedStaleFtsRows(
    dao: VaultTrashDao,
    rowIds: LongRange,
) {
    dao.upsertFtsEntries(
        rowIds.map { rowId ->
            MessageSearchFtsEntity(
                rowId = rowId,
                senderAddress = "+919800000000",
                displayTitle = "Stale $rowId",
                searchableBody = "Stale searchable body $rowId",
            )
        },
    )
    assertEquals(rowIds.count(), dao.getFtsSearchableBodiesByIds(rowIds.toList()).size)
}

private fun buildRestoredSmsBatch(count: Int): List<RestoredVaultTrashSmsBatchItem> =
    (0 until count).map { idx ->
        val state = if (idx % 2 == 0) MessageStorageState.VAULT_OWNED else MessageStorageState.TRASH_OWNED
        val origin = if (state == MessageStorageState.TRASH_OWNED) MessageStorageState.PROVIDER_BACKED else null
        val base =
            sampleRestoredSmsItem(threadId = 100L + (idx % 10), providerId = 10_000L + idx, state = state, originBeforeTrash = origin)
        base.copy(
            meta = base.meta.copy(messageMetaId = 99_000L + idx, timestampMillis = 2000L + idx),
            smsEnvelope = base.smsEnvelope.copy(body = "Restored SMS body #$idx", dateMillis = 2000L + idx),
        )
    }

private fun buildMixedRestoredMmsBatch(count: Int): List<RestoredVaultTrashMmsBatchItem> =
    (0 until count).map { idx ->
        val addrs =
            when (idx % 4) {
                1, 3 -> emptyList()
                else ->
                    listOf(
                        ArchivedMmsAddrEntity(
                            archivedAddrId = 500L + idx,
                            messageMetaId = 88_000L + idx,
                            seqOrder = 0,
                            address = "+91980000${idx.toString().padStart(4, '0')}",
                            addrType = 137,
                            charset = 106,
                        ),
                    )
            }
        val parts =
            when (idx % 4) {
                2, 3 -> emptyList()
                else ->
                    listOf(
                        sampleArchivedMmsPart().copy(
                            archivedPartId = 700L + idx,
                            messageMetaId = 88_000L + idx,
                            textContent = "MMS caption #$idx",
                        ),
                    )
            }
        val base = sampleRestoredMmsItem(threadId = 200L + (idx % 5), providerId = 20_000L + idx, addrs = addrs, parts = parts)
        base.copy(
            meta = base.meta.copy(messageMetaId = 88_000L + idx, timestampMillis = 3000L + idx),
            pdu = base.pdu.copy(subject = "Subject #$idx", dateSeconds = 3000L + idx),
        )
    }

private suspend fun verifyRestoredMmsBatchPersistence(
    dao: VaultTrashDao,
    items: List<RestoredVaultTrashMmsBatchItem>,
    insertedIds: List<Long>,
) {
    val metasById = dao.getMessageMetasByIds(insertedIds).associateBy { it.messageMetaId }
    val pdusById = dao.getArchivedMmsPdusByIds(insertedIds).associateBy { it.messageMetaId }
    val addrsById = dao.getArchivedMmsAddrsByIds(insertedIds).groupBy { it.messageMetaId }
    val partsById = dao.getArchivedMmsPartsByIds(insertedIds).groupBy { it.messageMetaId }
    assertEquals(items.size, metasById.size)
    assertEquals(items.size, pdusById.size)

    items.forEachIndexed { index, item ->
        val metaId = insertedIds[index]
        val meta = requireNotNull(metasById[metaId])
        val pdu = requireNotNull(pdusById[metaId])
        assertNull(meta.providerMessageId)
        assertEquals(item.meta.threadId, meta.threadId)
        assertEquals(metaId, pdu.messageMetaId)
        assertEquals(item.pdu.originalPduId, pdu.originalPduId)
        assertEquals(item.pdu.subject, pdu.subject)

        val savedAddrs = addrsById[metaId].orEmpty()
        assertEquals(item.addrs.size, savedAddrs.size)
        savedAddrs.forEachIndexed { addrIdx, savedAddr ->
            assertEquals(metaId, savedAddr.messageMetaId)
            assertEquals(item.addrs[addrIdx].address, savedAddr.address)
        }

        val savedParts = partsById[metaId].orEmpty()
        assertEquals(item.parts.size, savedParts.size)
        savedParts.forEachIndexed { partIdx, savedPart ->
            assertEquals(metaId, savedPart.messageMetaId)
            assertEquals(item.parts[partIdx].textContent, savedPart.textContent)
        }
    }
}

@Suppress("TooManyFunctions")
private class CountingVaultTrashDao(
    private val delegate: VaultTrashDao,
) : VaultTrashDao by delegate {
    var insertMessageMetaCalls = 0
    var insertMessageMetasCalls = 0
    var upsertArchivedSmsCalls = 0
    var upsertArchivedSmsBatchCalls = 0
    var upsertArchivedMmsPduCalls = 0
    var upsertArchivedMmsPdusCalls = 0
    var insertArchivedMmsAddrsCalls = 0
    var insertArchivedMmsPartsCalls = 0
    var deleteFtsEntriesByIdsCalls = 0

    fun totalWriteCalls(): Int =
        insertMessageMetaCalls +
            insertMessageMetasCalls +
            upsertArchivedSmsCalls +
            upsertArchivedSmsBatchCalls +
            upsertArchivedMmsPduCalls +
            upsertArchivedMmsPdusCalls +
            insertArchivedMmsAddrsCalls +
            insertArchivedMmsPartsCalls +
            deleteFtsEntriesByIdsCalls

    override suspend fun insertRestoredVaultTrashSmsBatch(items: List<RestoredVaultTrashSmsBatchItem>): List<Long> =
        super.insertRestoredVaultTrashSmsBatch(items)

    override suspend fun insertRestoredVaultTrashMmsBatch(items: List<RestoredVaultTrashMmsBatchItem>): List<Long> =
        super.insertRestoredVaultTrashMmsBatch(items)

    override suspend fun insertMessageMeta(entity: MessageMetaEntity): Long {
        insertMessageMetaCalls += 1
        return delegate.insertMessageMeta(entity)
    }

    override suspend fun insertMessageMetas(entities: List<MessageMetaEntity>): List<Long> {
        insertMessageMetasCalls += 1
        return delegate.insertMessageMetas(entities)
    }

    override suspend fun upsertArchivedSms(entity: ArchivedSmsEnvelopeEntity) {
        upsertArchivedSmsCalls += 1
        delegate.upsertArchivedSms(entity)
    }

    override suspend fun upsertArchivedSmsBatch(entities: List<ArchivedSmsEnvelopeEntity>) {
        upsertArchivedSmsBatchCalls += 1
        delegate.upsertArchivedSmsBatch(entities)
    }

    override suspend fun upsertArchivedMmsPdu(entity: ArchivedMmsPduEntity) {
        upsertArchivedMmsPduCalls += 1
        delegate.upsertArchivedMmsPdu(entity)
    }

    override suspend fun upsertArchivedMmsPdus(entities: List<ArchivedMmsPduEntity>) {
        upsertArchivedMmsPdusCalls += 1
        delegate.upsertArchivedMmsPdus(entities)
    }

    override suspend fun insertArchivedMmsAddrs(entities: List<ArchivedMmsAddrEntity>) {
        insertArchivedMmsAddrsCalls += 1
        delegate.insertArchivedMmsAddrs(entities)
    }

    override suspend fun insertArchivedMmsParts(entities: List<ArchivedMmsPartEntity>) {
        insertArchivedMmsPartsCalls += 1
        delegate.insertArchivedMmsParts(entities)
    }

    override suspend fun deleteFtsEntriesByIds(messageMetaIds: List<Long>) {
        deleteFtsEntriesByIdsCalls += 1
        delegate.deleteFtsEntriesByIds(messageMetaIds)
    }
}

private fun sampleRestoredSmsItem(
    threadId: Long,
    providerId: Long,
    state: MessageStorageState,
    originBeforeTrash: MessageStorageState?,
): RestoredVaultTrashSmsBatchItem =
    RestoredVaultTrashSmsBatchItem(
        meta =
            MessageMetaEntity(
                threadId = threadId,
                address = "+919800000001",
                protocol = MessageProtocol.SMS,
                providerMessageId = providerId,
                storageState = state,
                originBeforeTrash = originBeforeTrash,
                timestampMillis = 2000L,
                isRead = true,
                displayTitle = "Sender",
                previewSummary = "Preview",
                trashedAtMillis = if (state == MessageStorageState.TRASH_OWNED) 2100L else null,
                purgeEligibleAtMillis = if (state == MessageStorageState.TRASH_OWNED) 3100L else null,
                createdAtMillis = 2000L,
                updatedAtMillis = 2000L,
            ),
        smsEnvelope =
            ArchivedSmsEnvelopeEntity(
                messageMetaId = 0L,
                originalProviderId = providerId,
                originalThreadId = threadId,
                address = "+919800000001",
                body = "Body",
                dateMillis = 2000L,
                dateSentMillis = 2000L,
                smsType = 1,
                read = true,
                seen = true,
                status = -1,
                subject = null,
                serviceCenter = null,
                protocolId = null,
                replyPathPresent = false,
                locked = false,
                subId = 1,
                errorCode = 0,
                creator = null,
                person = null,
            ),
    )

private fun sampleRestoredMmsItem(
    threadId: Long,
    providerId: Long,
    addrs: List<ArchivedMmsAddrEntity> =
        listOf(
            ArchivedMmsAddrEntity(
                messageMetaId = 0L,
                seqOrder = 0,
                address = "+919800000002",
                addrType = 137,
                charset = 106,
            ),
        ),
    parts: List<ArchivedMmsPartEntity> = listOf(sampleArchivedMmsPart()),
): RestoredVaultTrashMmsBatchItem =
    RestoredVaultTrashMmsBatchItem(
        meta =
            MessageMetaEntity(
                threadId = threadId,
                address = "+919800000002",
                protocol = MessageProtocol.MMS,
                providerMessageId = providerId,
                storageState = MessageStorageState.VAULT_OWNED,
                originBeforeTrash = null,
                timestampMillis = 2100L,
                isRead = true,
                displayTitle = "Vault MMS",
                previewSummary = "Photo",
                attachmentCount = 1,
                mmsPhotoCount = 1,
                createdAtMillis = 2100L,
                updatedAtMillis = 2100L,
            ),
        pdu = sampleArchivedMmsPdu(threadId = threadId, providerId = providerId),
        addrs = addrs,
        parts = parts,
    )

private fun sampleArchivedMmsPdu(
    threadId: Long,
    providerId: Long,
): ArchivedMmsPduEntity =
    ArchivedMmsPduEntity(
        messageMetaId = 0L,
        originalPduId = providerId,
        originalThreadId = threadId,
        msgBox = 1,
        dateSeconds = 2100L,
        dateSentSeconds = 2100L,
        read = true,
        seen = true,
        messageIdHeader = null,
        subject = "Pic",
        subjectCharset = null,
        contentType = "application/vnd.wap.multipart.related",
        contentLocation = null,
        expiry = null,
        messageClass = null,
        pduMessageType = 132,
        mmsVersion = 18,
        messageSize = 1024L,
        priority = 129,
        readReport = null,
        reportAllowed = null,
        responseStatus = null,
        status = null,
        transactionId = null,
        retrieveStatus = null,
        retrieveText = null,
        retrieveTextCharset = null,
        readStatus = null,
        contentClass = null,
        deliveryReport = null,
        deliveryTime = null,
        responseText = null,
        locked = false,
        subId = 1,
        creator = null,
        textOnly = false,
    )

private fun sampleArchivedMmsPart(): ArchivedMmsPartEntity =
    ArchivedMmsPartEntity(
        messageMetaId = 0L,
        seqOrder = 0,
        seq = 0,
        contentType = "text/plain",
        name = null,
        charset = 106,
        contentDisposition = null,
        fileName = null,
        contentId = null,
        contentLocation = null,
        contentTransferEncoding = null,
        textContent = "Photo caption",
        originalPartId = null,
        encryptedFileRelativePath = null,
        plaintextSha256 = null,
        ciphertextSha256 = null,
        plaintextByteSize = null,
        associatedData = null,
    )
