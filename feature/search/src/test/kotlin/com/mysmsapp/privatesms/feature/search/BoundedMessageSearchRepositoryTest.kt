package com.mysmsapp.privatesms.feature.search

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ClassificationAuditEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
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
}
