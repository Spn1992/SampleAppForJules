package com.mysmsapp.privatesms.feature.search

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.ClassificationAuditEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.StarredMessageEntity
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
@Suppress("LongMethod")
class WaveN1051SearchVaultIsolationTest {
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
        val noOpSorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit

                override fun refreshInboxIfAuthorized() = Unit
            }
        repository =
            MessageSearchRepository(
                dao = db.vaultTrashDao(),
                boundedQueryDao = db.boundedMessageQueryDao(),
                recentSearchQueryDao = db.recentSearchQueryDao(),
                classificationAuditDao = db.classificationAuditDao(),
                activeSimProvider = EmptyActiveSimProvider,
                starredMessageDao = db.starredMessageDao(),
                contactsResolver = EmptyContactsResolver,
                singleMessageOverrideDao = db.singleMessageOverrideDao(),
                appMetadataDao = db.appMetadataDao(),
                backgroundInboxSorter = noOpSorter,
                threadTriageStateDao = db.threadTriageStateDao(),
                database = db,
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun allSearchPaths_excludePreRegisteredVaultContactRowsWhileReturningPublicRows() =
        runTest {
            val now = 1_767_200_000_000L
            val preRegStore = VaultPreRegisteredContactsStore(db.appMetadataDao())
            preRegStore.registerContact(rawAddress = "+15550107777", displayName = "PreReg Contact", nowMillis = now)

            // Seed pre-registered Vault contact (NO vaulted_thread_rule row!) and public control
            seedSearchableThread(
                threadId = 101L,
                providerMessageId = 1001L,
                address = "+1 (555) 010-7777",
                displayTitle = "PreReg Contact",
                body = "OrionInvoice Rs. 4500.00 confidential",
                now = now - 2_000L,
            )
            seedSearchableThread(
                threadId = 102L,
                providerMessageId = 1002L,
                address = "+1 (555) 010-8888",
                displayTitle = "Public Contact",
                body = "OrionInvoice Rs. 1200.00 public",
                now = now - 1_000L,
            )

            // 1. Bounded FTS search
            val ftsResults =
                repository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "OrionInvoice",
                    filters = SearchFilterCriteria(),
                    nowMillis = now,
                    pageSize = 20,
                )
            assertEquals(listOf(102L), ftsResults.records.map { it.threadId })

            // 2. Bounded filter-only search (category = TRANSACTIONS)
            val categoryResults =
                repository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(category = SmsCategory.TRANSACTIONS),
                    nowMillis = now,
                    pageSize = 20,
                )
            assertEquals(listOf(102L), categoryResults.records.map { it.threadId })

            // 3. Starred search
            val starredResults =
                repository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(starredOnly = true),
                    nowMillis = now,
                    pageSize = 20,
                )
            assertEquals(listOf(102L), starredResults.records.map { it.threadId })

            // 4. Custom folder search
            val folderResults =
                repository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(customFolderName = "Work"),
                    nowMillis = now,
                    pageSize = 20,
                )
            assertEquals(listOf(102L), folderResults.records.map { it.threadId })

            // 5. Grouped conversations search
            val grouped =
                repository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "OrionInvoice",
                    filters = SearchFilterCriteria(resultGrouping = SearchResultGrouping.CONVERSATIONS),
                    nowMillis = now,
                    pageSize = 20,
                )
            assertEquals(listOf(102L), grouped.conversationGroups.map { it.threadId })

            // 6. Thread drill-down search
            val vaultedDrilldown =
                repository.searchMatchedMessagesInThread(
                    threadId = 101L,
                    rawQuery = "OrionInvoice",
                    filters = SearchFilterCriteria(),
                    nowMillis = now,
                    pageSize = 20,
                )
            assertTrue("Vaulted pre-registered thread drill-down must return empty", vaultedDrilldown.records.isEmpty())

            val publicDrilldown =
                repository.searchMatchedMessagesInThread(
                    threadId = 102L,
                    rawQuery = "OrionInvoice",
                    filters = SearchFilterCriteria(),
                    nowMillis = now,
                    pageSize = 20,
                )
            assertEquals(listOf(102L), publicDrilldown.records.map { it.threadId })

            // 7. Unbounded search via legacy repository without boundedQueryDao
            val unboundedRepository =
                MessageSearchRepository(
                    dao = db.vaultTrashDao(),
                    appMetadataDao = db.appMetadataDao(),
                    backgroundInboxSorter = null,
                )
            val unbounded =
                unboundedRepository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "OrionInvoice",
                    filters = SearchFilterCriteria(),
                    nowMillis = now,
                    pageSize = 20,
                )
            assertEquals(listOf(102L), unbounded.records.map { it.threadId })
        }

    @Test
    fun corruptedPreRegisteredVaultJson_failsClosedAcrossSearchPaths() =
        runTest {
            val now = 1_767_200_100_000L
            seedSearchableThread(
                threadId = 202L,
                providerMessageId = 2002L,
                address = "+1 (555) 010-8888",
                displayTitle = "Public Contact",
                body = "OrionInvoice Rs. 1200.00 public",
                now = now - 1_000L,
            )
            db.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS,
                    metadataValue = "{corrupted-json",
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )

            val ftsResults =
                repository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "OrionInvoice",
                    filters = SearchFilterCriteria(),
                    nowMillis = now,
                    pageSize = 20,
                )
            assertTrue("Bounded FTS search must fail closed on corrupted Vault JSON", ftsResults.records.isEmpty())

            val grouped =
                repository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "OrionInvoice",
                    filters = SearchFilterCriteria(resultGrouping = SearchResultGrouping.CONVERSATIONS),
                    nowMillis = now,
                    pageSize = 20,
                )
            assertTrue("Grouped search must fail closed on corrupted Vault JSON", grouped.conversationGroups.isEmpty())

            val drilldown =
                repository.searchMatchedMessagesInThread(
                    threadId = 202L,
                    rawQuery = "OrionInvoice",
                    filters = SearchFilterCriteria(),
                    nowMillis = now,
                    pageSize = 20,
                )
            assertTrue("Thread drill-down must fail closed on corrupted Vault JSON", drilldown.records.isEmpty())

            val unboundedRepository =
                MessageSearchRepository(
                    dao = db.vaultTrashDao(),
                    appMetadataDao = db.appMetadataDao(),
                    backgroundInboxSorter = null,
                )
            val unbounded =
                unboundedRepository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "OrionInvoice",
                    filters = SearchFilterCriteria(),
                    nowMillis = now,
                    pageSize = 20,
                )
            assertTrue("Unbounded search must fail closed on corrupted Vault JSON", unbounded.records.isEmpty())
        }

    @Suppress("LongParameterList")
    private suspend fun seedSearchableThread(
        threadId: Long,
        providerMessageId: Long,
        address: String,
        displayTitle: String,
        body: String,
        now: Long,
    ) {
        val metaId =
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = threadId,
                    address = address,
                    protocol = MessageProtocol.SMS,
                    providerMessageId = providerMessageId,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    timestampMillis = now,
                    isRead = true,
                    displayTitle = displayTitle,
                    previewSummary = body,
                    simSlot = 1,
                    createdAtMillis = now,
                    updatedAtMillis = now,
                ),
            )
        db.vaultTrashDao().upsertFtsEntry(
            MessageSearchFtsEntity(
                rowId = metaId,
                senderAddress = address,
                displayTitle = displayTitle,
                searchableBody = body,
            ),
        )
        db.classificationAuditDao().upsertAll(
            listOf(
                ClassificationAuditEntity(
                    messageId = "sms:$providerMessageId",
                    category = SmsCategory.TRANSACTIONS.name,
                    customFolderName = "Work",
                    labelsCsv = "",
                    transactionScore = 0.9,
                    promotionScore = 0.1,
                    confidence = 0.9,
                    traiSuffix = "",
                    traiPriorWeight = 0.0,
                    winningRuleId = "test",
                    rulePackVersion = "v1",
                    normalizedTemplateHash = "hash-$providerMessageId",
                    phishingFlagged = false,
                    passbookEligible = true,
                    visibleInAllMessages = true,
                    evaluatedAtEpochMs = now,
                ),
            ),
        )
        db.starredMessageDao().star(
            StarredMessageEntity(
                messageId = "sms:$providerMessageId",
                starredAtEpochMillis = now,
            ),
        )
    }
}
