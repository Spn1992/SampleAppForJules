package com.mysmsapp.privatesms.feature.search

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteQuery
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BoundedMessageQueryDao
import com.mysmsapp.privatesms.core.database.ClassificationAuditEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ProviderBackedSearchRow
import com.mysmsapp.privatesms.core.database.StarredMessageEntity
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class BoundedMessageSearchRepositoryTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var repository: MessageSearchRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        repository =
            MessageSearchRepository(
                dao = db.vaultTrashDao(),
                boundedQueryDao = db.boundedMessageQueryDao(),
                recentSearchQueryDao = db.recentSearchQueryDao(),
                classificationAuditDao = db.classificationAuditDao(),
                activeSimProvider = EmptyActiveSimProvider,
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    @Suppress("LongMethod")
    fun `bounded keyset search respects pageSize, filters, amountOnly, and strictly excludes Vault and Trash`() =
        runTest {
            val now = 1_765_500_000_000L
            // Seed 60 provider-backed rows (half with amounts, half without) + 1 Vault + 1 Trash
            for (i in 1..60) {
                val hasAmount = i % 2 == 0
                val body =
                    if (hasAmount) {
                        "Swiggy order #$i paid Rs. ${i * 10}.00 via UPI"
                    } else {
                        "Swiggy delivery update #$i arriving soon"
                    }
                val id =
                    db.vaultTrashDao().insertMessageMeta(
                        MessageMetaEntity(
                            threadId = i.toLong(),
                            address = "VM-SWIGGY-S",
                            protocol = MessageProtocol.SMS,
                            providerMessageId = i.toLong(),
                            storageState = MessageStorageState.PROVIDER_BACKED,
                            timestampMillis = now - (61 - i) * 60_000L,
                            isRead = true,
                            displayTitle = "Swiggy",
                            previewSummary = body,
                            simSlot = if (i % 3 == 0) 2 else 1,
                            createdAtMillis = now,
                            updatedAtMillis = now,
                        ),
                    )
                db.vaultTrashDao().upsertFtsEntry(
                    MessageSearchFtsEntity(
                        rowId = id,
                        senderAddress = "VM-SWIGGY-S",
                        displayTitle = "Swiggy",
                        searchableBody = body,
                    ),
                )
                db.classificationAuditDao().upsertAll(
                    listOf(
                        ClassificationAuditEntity(
                            messageId = "sms:$i",
                            category = if (hasAmount) SmsCategory.TRANSACTIONS.name else SmsCategory.PROMOTIONS.name,
                            customFolderName = null,
                            labelsCsv = "",
                            transactionScore = if (hasAmount) 0.9 else 0.1,
                            promotionScore = if (hasAmount) 0.1 else 0.9,
                            confidence = 0.9,
                            traiSuffix = "S",
                            traiPriorWeight = 0.5,
                            winningRuleId = "test",
                            rulePackVersion = "v1",
                            normalizedTemplateHash = "hash-$i",
                            phishingFlagged = false,
                            passbookEligible = hasAmount,
                            visibleInAllMessages = true,
                            evaluatedAtEpochMs = now,
                        ),
                    ),
                )
            }

            val vaultId =
                db.vaultTrashDao().insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 900L,
                        address = "VM-SWIGGY-S",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 900L,
                        storageState = MessageStorageState.VAULT_OWNED,
                        timestampMillis = now + 10_000L,
                        isRead = true,
                        displayTitle = "Vaulted Swiggy",
                        previewSummary = "Swiggy secret Rs. 9999.00",
                        createdAtMillis = now,
                        updatedAtMillis = now,
                    ),
                )
            db.vaultTrashDao().upsertFtsEntry(
                MessageSearchFtsEntity(
                    rowId = vaultId,
                    senderAddress = "VM-SWIGGY-S",
                    displayTitle = "Vaulted Swiggy",
                    searchableBody = "Swiggy secret Rs. 9999.00",
                ),
            )

            val trashId =
                db.vaultTrashDao().insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 901L,
                        address = "VM-SWIGGY-S",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 901L,
                        storageState = MessageStorageState.TRASH_OWNED,
                        timestampMillis = now + 20_000L,
                        isRead = true,
                        displayTitle = "Trashed Swiggy",
                        previewSummary = "Swiggy trashed Rs. 8888.00",
                        createdAtMillis = now,
                        updatedAtMillis = now,
                    ),
                )
            db.vaultTrashDao().upsertFtsEntry(
                MessageSearchFtsEntity(
                    rowId = trashId,
                    senderAddress = "VM-SWIGGY-S",
                    displayTitle = "Trashed Swiggy",
                    searchableBody = "Swiggy trashed Rs. 8888.00",
                ),
            )

            val boundedAmountResults =
                repository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "Swiggy",
                    filters = SearchFilterCriteria(amountOnly = true, category = SmsCategory.TRANSACTIONS),
                    nowMillis = now + 30_000L,
                    pageSize = 15,
                )
            assertEquals(15, boundedAmountResults.records.size)
            assertTrue(boundedAmountResults.records.all { it.storageState == MessageStorageState.PROVIDER_BACKED })
            assertTrue(boundedAmountResults.records.none { it.providerMessageId == 900L || it.providerMessageId == 901L })
            assertTrue(boundedAmountResults.records.all { it.previewSummary.contains("Rs.") })
        }

    @Test
    @Suppress("LongMethod")
    fun `executeBoundedSearch pushes down SIM filter with slotBySubId and avoids 25-page truncation`() =
        runTest {
            val now = 1_765_500_000_000L
            val pageSize = 5
            val newerSim1Count = 26 * pageSize // Exceeds MAX_KEYSET_PAGES_PER_QUERY (25) if SIM filter is not pushed down

            suspend fun seed(
                providerId: Long,
                timestampMillis: Long,
                simSlot: Int?,
                subscriptionId: Int?,
                storageState: MessageStorageState = MessageStorageState.PROVIDER_BACKED,
            ) {
                val body = "Swiggy order #$providerId delivered"
                val id =
                    db.vaultTrashDao().insertMessageMeta(
                        MessageMetaEntity(
                            threadId = providerId,
                            address = "VM-SWIGGY-S",
                            protocol = MessageProtocol.SMS,
                            providerMessageId = providerId,
                            storageState = storageState,
                            timestampMillis = timestampMillis,
                            isRead = true,
                            displayTitle = "Swiggy",
                            previewSummary = body,
                            simSlot = simSlot,
                            subscriptionId = subscriptionId,
                            createdAtMillis = now,
                            updatedAtMillis = now,
                        ),
                    )
                db.vaultTrashDao().upsertFtsEntry(
                    MessageSearchFtsEntity(
                        rowId = id,
                        senderAddress = "VM-SWIGGY-S",
                        displayTitle = "Swiggy",
                        searchableBody = body,
                    ),
                )
            }

            // Seed 3 older SIM 2 messages (populated simSlot, null simSlot fallback, unset <= 0 simSlot fallback)
            seed(providerId = 1L, timestampMillis = now - 500_000L, simSlot = 0, subscriptionId = 22)
            seed(providerId = 2L, timestampMillis = now - 400_000L, simSlot = null, subscriptionId = 22)
            seed(providerId = 3L, timestampMillis = now - 300_000L, simSlot = 2, subscriptionId = 22)
            // Explicit SIM 1 with SIM 2 subId must NOT match SIM 2
            seed(providerId = 4L, timestampMillis = now - 250_000L, simSlot = 1, subscriptionId = 22)
            // Vaulted SIM 2 message must stay excluded
            seed(
                providerId = 5L,
                timestampMillis = now + 500_000L,
                simSlot = 2,
                subscriptionId = 22,
                storageState = MessageStorageState.VAULT_OWNED,
            )

            // Seed > 25 pages of newer SIM 1 messages ahead of the older SIM 2 messages
            for (i in 1..newerSim1Count) {
                seed(
                    providerId = 100L + i,
                    timestampMillis = now + i * 1_000L,
                    simSlot = 1,
                    subscriptionId = 11,
                )
            }

            val dualSimProvider =
                object : ActiveSimProvider {
                    override fun hasReadPhoneStatePermission(): Boolean = true

                    override fun getActiveSims(): List<ActiveSimSlot> =
                        listOf(
                            ActiveSimSlot(subscriptionId = 11, simSlotIndex = 0, carrierName = "Jio", displayName = "SIM 1"),
                            ActiveSimSlot(subscriptionId = 22, simSlotIndex = 1, carrierName = "Airtel", displayName = "SIM 2"),
                        )

                    override fun getDefaultSmsSubscriptionId(): Int = 11
                }

            val recordedFtsCalls = mutableListOf<Triple<Int?, Boolean, List<Int>>>()
            val recordedFilteredCalls = mutableListOf<Triple<Int?, Boolean, List<Int>>>()
            val delegateDao = db.boundedMessageQueryDao()
            val recordingDao =
                object : BoundedMessageQueryDao by delegateDao {
                    override suspend fun searchProviderBackedFtsMetadataRaw(query: SupportSQLiteQuery): List<MessageMetaEntity> {
                        recordedFtsCalls += extractSimFilterTriple(query)
                        return delegateDao.searchProviderBackedFtsMetadataRaw(query)
                    }

                    override suspend fun searchProviderBackedFtsWithBodyRaw(query: SupportSQLiteQuery): List<ProviderBackedSearchRow> {
                        recordedFtsCalls += extractSimFilterTriple(query)
                        return delegateDao.searchProviderBackedFtsWithBodyRaw(query)
                    }

                    override suspend fun searchProviderBackedFtsPage(
                        ftsQuery: String,
                        minTimestampMillis: Long?,
                        maxTimestampMillis: Long?,
                        simSlot: Int?,
                        hasFallbackSubIds: Boolean,
                        fallbackSubIds: List<Int>,
                        hasExcludedVaultAddresses: Boolean,
                        excludedVaultAddresses: List<String>,
                        attachmentsOnly: Boolean,
                        imagesOnly: Boolean,
                        unreadOnly: Boolean,
                        contactFilterPattern: String?,
                        isOutbound: Boolean?,
                        category: String?,
                        customFolderName: String?,
                        starredOnly: Boolean,
                        archiveFilterMode: Int,
                        archivedThreadIds: List<Long>,
                        cursorTimestampMillis: Long?,
                        cursorMessageMetaId: Long,
                        limit: Int,
                    ): List<MessageMetaEntity> {
                        recordedFtsCalls += Triple(simSlot, hasFallbackSubIds, fallbackSubIds)
                        return delegateDao.searchProviderBackedFtsPage(
                            ftsQuery = ftsQuery,
                            minTimestampMillis = minTimestampMillis,
                            maxTimestampMillis = maxTimestampMillis,
                            simSlot = simSlot,
                            hasFallbackSubIds = hasFallbackSubIds,
                            fallbackSubIds = fallbackSubIds,
                            hasExcludedVaultAddresses = hasExcludedVaultAddresses,
                            excludedVaultAddresses = excludedVaultAddresses,
                            attachmentsOnly = attachmentsOnly,
                            imagesOnly = imagesOnly,
                            unreadOnly = unreadOnly,
                            contactFilterPattern = contactFilterPattern,
                            isOutbound = isOutbound,
                            category = category,
                            customFolderName = customFolderName,
                            starredOnly = starredOnly,
                            archiveFilterMode = archiveFilterMode,
                            archivedThreadIds = archivedThreadIds,
                            cursorTimestampMillis = cursorTimestampMillis,
                            cursorMessageMetaId = cursorMessageMetaId,
                            limit = limit,
                        )
                    }

                    override suspend fun queryProviderBackedFilteredPage(
                        minTimestampMillis: Long?,
                        maxTimestampMillis: Long?,
                        simSlot: Int?,
                        hasFallbackSubIds: Boolean,
                        fallbackSubIds: List<Int>,
                        hasExcludedVaultAddresses: Boolean,
                        excludedVaultAddresses: List<String>,
                        attachmentsOnly: Boolean,
                        imagesOnly: Boolean,
                        unreadOnly: Boolean,
                        contactFilterPattern: String?,
                        isOutbound: Boolean?,
                        category: String?,
                        customFolderName: String?,
                        starredOnly: Boolean,
                        archiveFilterMode: Int,
                        archivedThreadIds: List<Long>,
                        cursorTimestampMillis: Long?,
                        cursorMessageMetaId: Long,
                        limit: Int,
                    ): List<MessageMetaEntity> {
                        recordedFilteredCalls += Triple(simSlot, hasFallbackSubIds, fallbackSubIds)
                        return delegateDao.queryProviderBackedFilteredPage(
                            minTimestampMillis = minTimestampMillis,
                            maxTimestampMillis = maxTimestampMillis,
                            simSlot = simSlot,
                            hasFallbackSubIds = hasFallbackSubIds,
                            fallbackSubIds = fallbackSubIds,
                            hasExcludedVaultAddresses = hasExcludedVaultAddresses,
                            excludedVaultAddresses = excludedVaultAddresses,
                            attachmentsOnly = attachmentsOnly,
                            imagesOnly = imagesOnly,
                            unreadOnly = unreadOnly,
                            contactFilterPattern = contactFilterPattern,
                            isOutbound = isOutbound,
                            category = category,
                            customFolderName = customFolderName,
                            starredOnly = starredOnly,
                            archiveFilterMode = archiveFilterMode,
                            archivedThreadIds = archivedThreadIds,
                            cursorTimestampMillis = cursorTimestampMillis,
                            cursorMessageMetaId = cursorMessageMetaId,
                            limit = limit,
                        )
                    }

                    override suspend fun searchProviderBackedFtsWithBodyPage(
                        ftsQuery: String,
                        minTimestampMillis: Long?,
                        maxTimestampMillis: Long?,
                        simSlot: Int?,
                        hasFallbackSubIds: Boolean,
                        fallbackSubIds: List<Int>,
                        hasExcludedVaultAddresses: Boolean,
                        excludedVaultAddresses: List<String>,
                        attachmentsOnly: Boolean,
                        imagesOnly: Boolean,
                        unreadOnly: Boolean,
                        contactFilterPattern: String?,
                        isOutbound: Boolean?,
                        amountOnly: Boolean,
                        linksOnly: Boolean,
                        category: String?,
                        customFolderName: String?,
                        starredOnly: Boolean,
                        archiveFilterMode: Int,
                        archivedThreadIds: List<Long>,
                        cursorTimestampMillis: Long?,
                        cursorMessageMetaId: Long,
                        limit: Int,
                    ): List<ProviderBackedSearchRow> {
                        recordedFtsCalls += Triple(simSlot, hasFallbackSubIds, fallbackSubIds)
                        return delegateDao.searchProviderBackedFtsWithBodyPage(
                            ftsQuery = ftsQuery,
                            minTimestampMillis = minTimestampMillis,
                            maxTimestampMillis = maxTimestampMillis,
                            simSlot = simSlot,
                            hasFallbackSubIds = hasFallbackSubIds,
                            fallbackSubIds = fallbackSubIds,
                            hasExcludedVaultAddresses = hasExcludedVaultAddresses,
                            excludedVaultAddresses = excludedVaultAddresses,
                            attachmentsOnly = attachmentsOnly,
                            imagesOnly = imagesOnly,
                            unreadOnly = unreadOnly,
                            contactFilterPattern = contactFilterPattern,
                            isOutbound = isOutbound,
                            amountOnly = amountOnly,
                            linksOnly = linksOnly,
                            category = category,
                            customFolderName = customFolderName,
                            starredOnly = starredOnly,
                            archiveFilterMode = archiveFilterMode,
                            archivedThreadIds = archivedThreadIds,
                            cursorTimestampMillis = cursorTimestampMillis,
                            cursorMessageMetaId = cursorMessageMetaId,
                            limit = limit,
                        )
                    }

                    override suspend fun queryProviderBackedFilteredWithBodyPage(
                        minTimestampMillis: Long?,
                        maxTimestampMillis: Long?,
                        simSlot: Int?,
                        hasFallbackSubIds: Boolean,
                        fallbackSubIds: List<Int>,
                        hasExcludedVaultAddresses: Boolean,
                        excludedVaultAddresses: List<String>,
                        attachmentsOnly: Boolean,
                        imagesOnly: Boolean,
                        unreadOnly: Boolean,
                        contactFilterPattern: String?,
                        isOutbound: Boolean?,
                        amountOnly: Boolean,
                        linksOnly: Boolean,
                        category: String?,
                        customFolderName: String?,
                        starredOnly: Boolean,
                        archiveFilterMode: Int,
                        archivedThreadIds: List<Long>,
                        cursorTimestampMillis: Long?,
                        cursorMessageMetaId: Long,
                        limit: Int,
                    ): List<ProviderBackedSearchRow> {
                        recordedFilteredCalls += Triple(simSlot, hasFallbackSubIds, fallbackSubIds)
                        return delegateDao.queryProviderBackedFilteredWithBodyPage(
                            minTimestampMillis = minTimestampMillis,
                            maxTimestampMillis = maxTimestampMillis,
                            simSlot = simSlot,
                            hasFallbackSubIds = hasFallbackSubIds,
                            fallbackSubIds = fallbackSubIds,
                            hasExcludedVaultAddresses = hasExcludedVaultAddresses,
                            excludedVaultAddresses = excludedVaultAddresses,
                            attachmentsOnly = attachmentsOnly,
                            imagesOnly = imagesOnly,
                            unreadOnly = unreadOnly,
                            contactFilterPattern = contactFilterPattern,
                            isOutbound = isOutbound,
                            amountOnly = amountOnly,
                            linksOnly = linksOnly,
                            category = category,
                            customFolderName = customFolderName,
                            starredOnly = starredOnly,
                            archiveFilterMode = archiveFilterMode,
                            archivedThreadIds = archivedThreadIds,
                            cursorTimestampMillis = cursorTimestampMillis,
                            cursorMessageMetaId = cursorMessageMetaId,
                            limit = limit,
                        )
                    }
                }

            val dualSimRepository =
                MessageSearchRepository(
                    dao = db.vaultTrashDao(),
                    boundedQueryDao = recordingDao,
                    recentSearchQueryDao = db.recentSearchQueryDao(),
                    classificationAuditDao = db.classificationAuditDao(),
                    activeSimProvider = dualSimProvider,
                )

            val ftsResults =
                dualSimRepository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "Swiggy",
                    filters = SearchFilterCriteria(simFilter = SearchSimFilter.SIM_2),
                    nowMillis = now + 1_000_000L,
                    pageSize = pageSize,
                )
            assertEquals(listOf(3L, 2L, 1L), ftsResults.records.map { it.providerMessageId })
            assertEquals(2, ftsResults.records.first { it.providerMessageId == 2L }.simSlot)
            assertEquals(listOf(Triple(2, true, listOf(22))), recordedFtsCalls)

            val filterOnlyResults =
                dualSimRepository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(simFilter = SearchSimFilter.SIM_2),
                    nowMillis = now + 1_000_000L,
                    pageSize = pageSize,
                )
            assertEquals(listOf(3L, 2L, 1L), filterOnlyResults.records.map { it.providerMessageId })
            assertEquals(2, filterOnlyResults.records.first { it.providerMessageId == 2L }.simSlot)
            assertEquals(listOf(Triple(2, true, listOf(22))), recordedFilteredCalls)
        }

    @Test
    @Suppress("LongMethod")
    fun `executeBoundedSearch pushes down starredOnly and avoids 25-page truncation while excluding Vault and Trash`() =
        runTest {
            val now = 1_765_500_000_000L
            val pageSize = 5
            val newerUnstarredCount = 26 * pageSize

            suspend fun seed(
                providerId: Long,
                timestampMillis: Long,
                protocol: MessageProtocol = MessageProtocol.SMS,
                storageState: MessageStorageState = MessageStorageState.PROVIDER_BACKED,
                starred: Boolean = false,
            ) {
                val body = "Booking confirmation #$providerId"
                val id =
                    db.vaultTrashDao().insertMessageMeta(
                        MessageMetaEntity(
                            threadId = providerId,
                            address = "VM-BOOK-S",
                            protocol = protocol,
                            providerMessageId = providerId,
                            storageState = storageState,
                            timestampMillis = timestampMillis,
                            isRead = true,
                            displayTitle = "Booking",
                            previewSummary = body,
                            createdAtMillis = now,
                            updatedAtMillis = now,
                        ),
                    )
                db.vaultTrashDao().upsertFtsEntry(
                    MessageSearchFtsEntity(
                        rowId = id,
                        senderAddress = "VM-BOOK-S",
                        displayTitle = "Booking",
                        searchableBody = body,
                    ),
                )
                if (starred) {
                    val canonicalId = if (protocol == MessageProtocol.MMS) "mms:$providerId" else "sms:$providerId"
                    db.starredMessageDao().star(StarredMessageEntity(canonicalId, timestampMillis))
                }
            }

            // Older starred SMS and MMS messages
            seed(providerId = 1L, timestampMillis = now - 500_000L, protocol = MessageProtocol.SMS, starred = true)
            seed(providerId = 2L, timestampMillis = now - 400_000L, protocol = MessageProtocol.MMS, starred = true)
            // Newer starred VAULT_OWNED and TRASH_OWNED must stay excluded
            seed(
                providerId = 900L,
                timestampMillis = now + 500_000L,
                storageState = MessageStorageState.VAULT_OWNED,
                starred = true,
            )
            seed(
                providerId = 901L,
                timestampMillis = now + 600_000L,
                storageState = MessageStorageState.TRASH_OWNED,
                starred = true,
            )

            // Seed > 25 pages of newer unstarred messages ahead of the starred ones
            for (i in 1..newerUnstarredCount) {
                seed(providerId = 100L + i, timestampMillis = now + i * 1_000L, starred = false)
            }

            val emptyQueryStarred =
                repository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(starredOnly = true),
                    nowMillis = now + 1_000_000L,
                    pageSize = pageSize,
                )
            assertEquals(listOf(2L, 1L), emptyQueryStarred.records.map { it.providerMessageId })
            assertTrue(emptyQueryStarred.records.all { it.storageState == MessageStorageState.PROVIDER_BACKED })

            val ftsStarred =
                repository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "Booking",
                    filters = SearchFilterCriteria(starredOnly = true),
                    nowMillis = now + 1_000_000L,
                    pageSize = pageSize,
                )
            assertEquals(listOf(2L, 1L), ftsStarred.records.map { it.providerMessageId })
            assertTrue(ftsStarred.records.all { it.storageState == MessageStorageState.PROVIDER_BACKED })
        }

    @Test
    fun `amountOnly and linksOnly match text appearing beyond 120-character previewSummary`() =
        runTest {
            val now = 1_765_500_000_000L
            val padding =
                "Dear customer, your monthly bank statement for the current billing cycle is ready " +
                    "and has been verified for accuracy. Please review carefully. "
            assertTrue(padding.length >= 120)
            val amountBody = "${padding}Total amount due is Rs. 12,345.67 before due date."
            val linkBody = "${padding}Track your shipment at https://track.example.in/order/887766."

            seedFullBodyMessage(providerId = 1L, timestampMillis = now - 2_000L, body = amountBody)
            seedFullBodyMessage(providerId = 2L, timestampMillis = now - 1_000L, body = linkBody)

            val boundedAmount =
                repository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(amountOnly = true),
                    nowMillis = now,
                )
            assertEquals(listOf(1L), boundedAmount.records.map { it.providerMessageId })

            val boundedFtsAmount =
                repository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "statement",
                    filters = SearchFilterCriteria(amountOnly = true),
                    nowMillis = now,
                )
            assertEquals(listOf(1L), boundedFtsAmount.records.map { it.providerMessageId })

            val boundedLinks =
                repository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(linksOnly = true),
                    nowMillis = now,
                )
            assertEquals(listOf(2L), boundedLinks.records.map { it.providerMessageId })

            val legacyRepo = MessageSearchRepository(db.vaultTrashDao())
            val legacyAmount =
                legacyRepo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(amountOnly = true),
                    nowMillis = now,
                )
            assertEquals(listOf(1L), legacyAmount.records.map { it.providerMessageId })
            val legacyLinks =
                legacyRepo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(linksOnly = true),
                    nowMillis = now,
                )
            assertEquals(listOf(2L), legacyLinks.records.map { it.providerMessageId })
        }

    @Test
    @Suppress("LongMethod")
    fun `filtered search finds matches older than 25 pages across unread, contact, media, amount, and links`() =
        runTest {
            val now = 1_765_500_000_000L
            val pageSize = 5
            val newerNoiseCount = 30 * pageSize // > 25 pages of newer non-matching rows

            seedFullBodyMessage(
                providerId = 1L,
                timestampMillis = now - 500_000L,
                address = "+919900112233",
                displayTitle = "Aarav Sharma",
                isRead = false,
                mmsPhotoCount = 1,
                body = "${"A".repeat(130)} Payment of INR 2,500.00 confirmed at https://receipt.example.com/1",
            )
            // Seed > 25 pages of newer read/plain rows, including false-positive "orders" containing "rs"
            for (i in 1..newerNoiseCount) {
                seedFullBodyMessage(
                    providerId = 100L + i,
                    timestampMillis = now + i * 1_000L,
                    address = "VM-NOISE-S",
                    displayTitle = "Noise Sender",
                    isRead = true,
                    mmsPhotoCount = 0,
                    body = "Your orders update #$i is on the way",
                )
            }

            val unread =
                repository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(unreadOnly = true),
                    nowMillis = now + 1_000_000L,
                    pageSize = pageSize,
                )
            assertEquals(listOf(1L), unread.records.map { it.providerMessageId })

            val contact =
                repository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(contactFilter = "aarav"),
                    nowMillis = now + 1_000_000L,
                    pageSize = pageSize,
                )
            assertEquals(listOf(1L), contact.records.map { it.providerMessageId })

            val images =
                repository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(mediaFilter = SearchMediaFilter.IMAGES),
                    nowMillis = now + 1_000_000L,
                    pageSize = pageSize,
                )
            assertEquals(listOf(1L), images.records.map { it.providerMessageId })

            var amountPage =
                repository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(amountOnly = true),
                    nowMillis = now + 1_000_000L,
                    pageSize = pageSize,
                )
            assertTrue("Expected scan cap to stop before scanning 30 false-positive pages", amountPage.hasMore)
            assertTrue(amountPage.nextCursorTimestampMillis != null)
            val collectedAmountIds = amountPage.records.map { it.providerMessageId }.toMutableList()
            var continuationCalls = 0
            while (amountPage.hasMore && continuationCalls < 10) {
                continuationCalls++
                amountPage =
                    repository.searchFilteredInboxMessagesWithMetadata(
                        rawQuery = "",
                        filters = SearchFilterCriteria(amountOnly = true),
                        nowMillis = now + 1_000_000L,
                        pageSize = pageSize,
                        cursorTimestampMillis = amountPage.nextCursorTimestampMillis,
                        cursorMessageMetaId = amountPage.nextCursorMessageMetaId ?: Long.MAX_VALUE,
                    )
                collectedAmountIds += amountPage.records.map { it.providerMessageId }
            }
            assertEquals(listOf(1L), collectedAmountIds)
            assertTrue(!amountPage.hasMore)

            val links =
                repository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(linksOnly = true),
                    nowMillis = now + 1_000_000L,
                    pageSize = pageSize,
                )
            assertEquals(listOf(1L), links.records.map { it.providerMessageId })
        }

    @Test
    @Suppress("LongMethod")
    fun `historical custom end-date window behind 1000 newer messages executes 1 page query and routes metadata-only vs body`() =
        runTest {
            val base = 1_765_000_000_000L
            // Seed 3 historical rows inside [base + 1_000, base + 3_000]
            seedFullBodyMessage(providerId = 1L, timestampMillis = base + 1_000L, body = "Historical invoice Rs. 100")
            seedFullBodyMessage(providerId = 2L, timestampMillis = base + 2_000L, body = "Historical delivery update")
            seedFullBodyMessage(providerId = 3L, timestampMillis = base + 3_000L, body = "Historical link https://example.com")
            // Seed 1,050 newer rows well above the historical end date
            for (i in 1..1_050) {
                seedFullBodyMessage(
                    providerId = 1_000L + i,
                    timestampMillis = base + 100_000L + i * 1_000L,
                    body = "Newer invoice #$i Rs. ${i * 10}",
                )
            }

            var ftsMetaCalls = 0
            var filteredMetaCalls = 0
            var ftsBodyCalls = 0
            var filteredBodyCalls = 0
            val delegateDao = db.boundedMessageQueryDao()
            val countingDao =
                object : BoundedMessageQueryDao by delegateDao {
                    override suspend fun searchProviderBackedFtsMetadataRaw(query: SupportSQLiteQuery): List<MessageMetaEntity> {
                        ftsMetaCalls++
                        return delegateDao.searchProviderBackedFtsMetadataRaw(query)
                    }

                    override suspend fun searchProviderBackedFtsWithBodyRaw(query: SupportSQLiteQuery): List<ProviderBackedSearchRow> {
                        ftsBodyCalls++
                        return delegateDao.searchProviderBackedFtsWithBodyRaw(query)
                    }

                    override suspend fun searchProviderBackedFtsPage(
                        ftsQuery: String,
                        minTimestampMillis: Long?,
                        maxTimestampMillis: Long?,
                        simSlot: Int?,
                        hasFallbackSubIds: Boolean,
                        fallbackSubIds: List<Int>,
                        hasExcludedVaultAddresses: Boolean,
                        excludedVaultAddresses: List<String>,
                        attachmentsOnly: Boolean,
                        imagesOnly: Boolean,
                        unreadOnly: Boolean,
                        contactFilterPattern: String?,
                        isOutbound: Boolean?,
                        category: String?,
                        customFolderName: String?,
                        starredOnly: Boolean,
                        archiveFilterMode: Int,
                        archivedThreadIds: List<Long>,
                        cursorTimestampMillis: Long?,
                        cursorMessageMetaId: Long,
                        limit: Int,
                    ): List<MessageMetaEntity> {
                        ftsMetaCalls++
                        return delegateDao.searchProviderBackedFtsPage(
                            ftsQuery,
                            minTimestampMillis,
                            maxTimestampMillis,
                            simSlot,
                            hasFallbackSubIds,
                            fallbackSubIds,
                            hasExcludedVaultAddresses,
                            excludedVaultAddresses,
                            attachmentsOnly,
                            imagesOnly,
                            unreadOnly,
                            contactFilterPattern,
                            isOutbound,
                            category,
                            customFolderName,
                            starredOnly,
                            archiveFilterMode,
                            archivedThreadIds,
                            cursorTimestampMillis,
                            cursorMessageMetaId,
                            limit,
                        )
                    }

                    override suspend fun queryProviderBackedFilteredPage(
                        minTimestampMillis: Long?,
                        maxTimestampMillis: Long?,
                        simSlot: Int?,
                        hasFallbackSubIds: Boolean,
                        fallbackSubIds: List<Int>,
                        hasExcludedVaultAddresses: Boolean,
                        excludedVaultAddresses: List<String>,
                        attachmentsOnly: Boolean,
                        imagesOnly: Boolean,
                        unreadOnly: Boolean,
                        contactFilterPattern: String?,
                        isOutbound: Boolean?,
                        category: String?,
                        customFolderName: String?,
                        starredOnly: Boolean,
                        archiveFilterMode: Int,
                        archivedThreadIds: List<Long>,
                        cursorTimestampMillis: Long?,
                        cursorMessageMetaId: Long,
                        limit: Int,
                    ): List<MessageMetaEntity> {
                        filteredMetaCalls++
                        return delegateDao.queryProviderBackedFilteredPage(
                            minTimestampMillis,
                            maxTimestampMillis,
                            simSlot,
                            hasFallbackSubIds,
                            fallbackSubIds,
                            hasExcludedVaultAddresses,
                            excludedVaultAddresses,
                            attachmentsOnly,
                            imagesOnly,
                            unreadOnly,
                            contactFilterPattern,
                            isOutbound,
                            category,
                            customFolderName,
                            starredOnly,
                            archiveFilterMode,
                            archivedThreadIds,
                            cursorTimestampMillis,
                            cursorMessageMetaId,
                            limit,
                        )
                    }

                    override suspend fun searchProviderBackedFtsWithBodyPage(
                        ftsQuery: String,
                        minTimestampMillis: Long?,
                        maxTimestampMillis: Long?,
                        simSlot: Int?,
                        hasFallbackSubIds: Boolean,
                        fallbackSubIds: List<Int>,
                        hasExcludedVaultAddresses: Boolean,
                        excludedVaultAddresses: List<String>,
                        attachmentsOnly: Boolean,
                        imagesOnly: Boolean,
                        unreadOnly: Boolean,
                        contactFilterPattern: String?,
                        isOutbound: Boolean?,
                        amountOnly: Boolean,
                        linksOnly: Boolean,
                        category: String?,
                        customFolderName: String?,
                        starredOnly: Boolean,
                        archiveFilterMode: Int,
                        archivedThreadIds: List<Long>,
                        cursorTimestampMillis: Long?,
                        cursorMessageMetaId: Long,
                        limit: Int,
                    ): List<ProviderBackedSearchRow> {
                        ftsBodyCalls++
                        return delegateDao.searchProviderBackedFtsWithBodyPage(
                            ftsQuery,
                            minTimestampMillis,
                            maxTimestampMillis,
                            simSlot,
                            hasFallbackSubIds,
                            fallbackSubIds,
                            hasExcludedVaultAddresses,
                            excludedVaultAddresses,
                            attachmentsOnly,
                            imagesOnly,
                            unreadOnly,
                            contactFilterPattern,
                            isOutbound,
                            amountOnly,
                            linksOnly,
                            category,
                            customFolderName,
                            starredOnly,
                            archiveFilterMode,
                            archivedThreadIds,
                            cursorTimestampMillis,
                            cursorMessageMetaId,
                            limit,
                        )
                    }

                    override suspend fun queryProviderBackedFilteredWithBodyPage(
                        minTimestampMillis: Long?,
                        maxTimestampMillis: Long?,
                        simSlot: Int?,
                        hasFallbackSubIds: Boolean,
                        fallbackSubIds: List<Int>,
                        hasExcludedVaultAddresses: Boolean,
                        excludedVaultAddresses: List<String>,
                        attachmentsOnly: Boolean,
                        imagesOnly: Boolean,
                        unreadOnly: Boolean,
                        contactFilterPattern: String?,
                        isOutbound: Boolean?,
                        amountOnly: Boolean,
                        linksOnly: Boolean,
                        category: String?,
                        customFolderName: String?,
                        starredOnly: Boolean,
                        archiveFilterMode: Int,
                        archivedThreadIds: List<Long>,
                        cursorTimestampMillis: Long?,
                        cursorMessageMetaId: Long,
                        limit: Int,
                    ): List<ProviderBackedSearchRow> {
                        filteredBodyCalls++
                        return delegateDao.queryProviderBackedFilteredWithBodyPage(
                            minTimestampMillis,
                            maxTimestampMillis,
                            simSlot,
                            hasFallbackSubIds,
                            fallbackSubIds,
                            hasExcludedVaultAddresses,
                            excludedVaultAddresses,
                            attachmentsOnly,
                            imagesOnly,
                            unreadOnly,
                            contactFilterPattern,
                            isOutbound,
                            amountOnly,
                            linksOnly,
                            category,
                            customFolderName,
                            starredOnly,
                            archiveFilterMode,
                            archivedThreadIds,
                            cursorTimestampMillis,
                            cursorMessageMetaId,
                            limit,
                        )
                    }
                }

            val countingRepo =
                MessageSearchRepository(
                    dao = db.vaultTrashDao(),
                    boundedQueryDao = countingDao,
                    recentSearchQueryDao = db.recentSearchQueryDao(),
                    classificationAuditDao = db.classificationAuditDao(),
                    activeSimProvider = EmptyActiveSimProvider,
                )

            // 1. Standard filtered search with historical custom date range -> 1 metadata-only page call, 0 body calls
            val historicalFiltered =
                countingRepo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters =
                        SearchFilterCriteria(
                            customStartMillis = base + 1_000L,
                            customEndMillis = base + 3_000L,
                        ),
                    pageSize = 200,
                )
            assertEquals(listOf(3L, 2L, 1L), historicalFiltered.records.map { it.providerMessageId })
            assertEquals(1, filteredMetaCalls)
            assertEquals(0, filteredBodyCalls)

            // 2. Standard FTS search with historical custom date range -> 1 metadata-only FTS page call, 0 body calls
            val historicalFts =
                countingRepo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "Historical",
                    filters =
                        SearchFilterCriteria(
                            customStartMillis = base + 1_000L,
                            customEndMillis = base + 3_000L,
                        ),
                    pageSize = 200,
                )
            assertEquals(listOf(3L, 2L, 1L), historicalFts.records.map { it.providerMessageId })
            assertEquals(1, ftsMetaCalls)
            assertEquals(0, ftsBodyCalls)

            // 3. Body-dependent search (amountOnly) -> routes to *WithBodyPage in 1 page call
            val historicalAmount =
                countingRepo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters =
                        SearchFilterCriteria(
                            amountOnly = true,
                            customStartMillis = base + 1_000L,
                            customEndMillis = base + 3_000L,
                        ),
                    pageSize = 200,
                )
            assertEquals(listOf(1L), historicalAmount.records.map { it.providerMessageId })
            assertEquals(1, filteredBodyCalls)
            assertEquals(1, filteredMetaCalls)
        }

    @Suppress("LongParameterList")
    private suspend fun seedFullBodyMessage(
        providerId: Long,
        timestampMillis: Long,
        address: String = "VM-BANK-S",
        displayTitle: String = "Bank",
        isRead: Boolean = true,
        mmsPhotoCount: Int = 0,
        body: String,
    ) {
        val id =
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = providerId,
                    address = address,
                    protocol = if (mmsPhotoCount > 0) MessageProtocol.MMS else MessageProtocol.SMS,
                    providerMessageId = providerId,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    timestampMillis = timestampMillis,
                    isRead = isRead,
                    displayTitle = displayTitle,
                    previewSummary = body.take(120),
                    mmsPhotoCount = mmsPhotoCount,
                    createdAtMillis = timestampMillis,
                    updatedAtMillis = timestampMillis,
                ),
            )
        db.vaultTrashDao().upsertFtsEntry(
            MessageSearchFtsEntity(
                rowId = id,
                senderAddress = address,
                displayTitle = displayTitle,
                searchableBody = body,
            ),
        )
    }
}
