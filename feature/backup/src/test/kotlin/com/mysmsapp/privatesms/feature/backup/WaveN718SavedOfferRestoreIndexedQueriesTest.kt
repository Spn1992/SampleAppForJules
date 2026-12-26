package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ExtractedOfferCategory
import com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
import com.mysmsapp.privatesms.core.database.ExtractedOfferStatus
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.database.SuppressionTombstoneEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN718SavedOfferRestoreIndexedQueriesTest {
    private lateinit var application: Application
    private lateinit var db: PrivateSmsDatabase
    private val nowMillis = 1_765_000_000_000L

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        db =
            Room
                .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor { it.run() }
                .setTransactionExecutor { it.run() }
                .build()
    }

    @After
    fun tearDown() {
        if (db.isOpen) db.close()
    }

    @Test
    fun `restoreSavedOfferBookmarksBatch enforces suppression parity for sms mms and bare numeric ids`() =
        runTest {
            seedSuppressionFixtures()
            val restoreStore = createRestoreStore()

            val records =
                listOf(
                    sampleSavedOfferRecord("off-sms-ok", "sms:101", protocol = CanonicalMessageIdCodec.PROTOCOL_SMS),
                    sampleSavedOfferRecord("off-sms-suppressed", "sms:202", protocol = CanonicalMessageIdCodec.PROTOCOL_SMS),
                    sampleSavedOfferRecord("off-bare-sms-suppressed", "202", protocol = null),
                    sampleSavedOfferRecord("off-mms-ok", "mms:301", protocol = CanonicalMessageIdCodec.PROTOCOL_MMS),
                    sampleSavedOfferRecord("off-mms-suppressed", "mms:302", protocol = CanonicalMessageIdCodec.PROTOCOL_MMS),
                    sampleSavedOfferRecord("off-bare-mms-suppressed", "302", protocol = CanonicalMessageIdCodec.PROTOCOL_MMS),
                    sampleSavedOfferRecord("off-bare-sms-not-mms", "302", protocol = CanonicalMessageIdCodec.PROTOCOL_SMS),
                    sampleSavedOfferRecord("off-non-numeric", "sms:custom-promo", protocol = CanonicalMessageIdCodec.PROTOCOL_SMS),
                )

            val restoredCount = restoreStore.restoreSavedOfferBookmarksBatch(records) { null }

            assertEquals(4, restoredCount)
            assertNotNull(db.extractedOfferDao().getById("off-sms-ok"))
            assertNotNull(db.extractedOfferDao().getById("off-mms-ok"))
            assertNotNull(db.extractedOfferDao().getById("off-bare-sms-not-mms"))
            assertNotNull(db.extractedOfferDao().getById("off-non-numeric"))
            assertNull(db.extractedOfferDao().getById("off-sms-suppressed"))
            assertNull(db.extractedOfferDao().getById("off-bare-sms-suppressed"))
            assertNull(db.extractedOfferDao().getById("off-mms-suppressed"))
            assertNull(db.extractedOfferDao().getById("off-bare-mms-suppressed"))
        }

    @Test
    fun `restoreSavedOfferBookmarksBatch resolves timestamp conflicts accurately with more than 500 existing offers`() =
        runTest {
            seedExistingOffers(count = 540)

            val restoreStore = createRestoreStore()
            val backupRecords =
                listOf(
                    // Offer #535 is past the old 500-row snapshot cap; backup is older so it must be skipped
                    sampleSavedOfferRecord(
                        offerId = "offer-535",
                        sourceSmsId = "sms:535",
                        protocol = CanonicalMessageIdCodec.PROTOCOL_SMS,
                        merchantDisplayName = "StaleBackup-535",
                        updatedAtEpochMillis = nowMillis + 10_000L,
                    ),
                    // Offer #536 is past the 500-row cap; backup is newer so it must overwrite
                    sampleSavedOfferRecord(
                        offerId = "offer-536",
                        sourceSmsId = "sms:536",
                        protocol = CanonicalMessageIdCodec.PROTOCOL_SMS,
                        merchantDisplayName = "NewerBackup-536",
                        updatedAtEpochMillis = nowMillis + 90_000L,
                    ),
                )

            val restoredCount = restoreStore.restoreSavedOfferBookmarksBatch(backupRecords) { null }

            assertEquals(1, restoredCount)
            assertEquals("Local-535", db.extractedOfferDao().getById("offer-535")?.merchantDisplayName)
            assertEquals("NewerBackup-536", db.extractedOfferDao().getById("offer-536")?.merchantDisplayName)
        }

    private suspend fun seedExistingOffers(count: Int) {
        val smsIds = (1..count).map { "sms:$it" }
        db.passbookDao().upsertSmsMessages(
            smsIds.mapIndexed { idx, id ->
                SmsMessageMetaEntity(
                    smsId = id,
                    senderAddress = "VM-SWIGGY-P",
                    previewBody = "Promo #$idx",
                    timestampEpochMillis = nowMillis + idx,
                    simSlot = 0,
                    category = "Promotions",
                    createdAt = nowMillis,
                    updatedAt = nowMillis,
                )
            },
        )
        db.extractedOfferDao().upsertAll(
            (1..count).map { idx ->
                ExtractedOfferEntity(
                    offerId = "offer-$idx",
                    sourceSmsId = "sms:$idx",
                    senderAddress = "VM-SWIGGY-P",
                    merchantNormalized = "swiggy",
                    merchantDisplayName = "Local-$idx",
                    couponCode = "LOCAL$idx",
                    discountSummary = "Local summary",
                    expiryEpochMillis = nowMillis + 100_000L + idx * 1_000L,
                    confidence = 0.95f,
                    status = ExtractedOfferStatus.ACTIVE,
                    sourceBodyPreview = "Local body $idx",
                    receivedAtEpochMillis = nowMillis,
                    createdAtEpochMillis = nowMillis,
                    updatedAtEpochMillis = nowMillis + 50_000L,
                    category = ExtractedOfferCategory.FOOD,
                    isSaved = true,
                    savedAtEpochMillis = nowMillis + 50_000L,
                )
            },
        )
    }

    @Test
    fun `restoreSavedOfferBookmarksBatch handles direct calls with more than 200 offers safely`() =
        runTest {
            val totalRecords = 260
            db.vaultTrashDao().insertMessageMeta(
                sampleMeta(protocol = MessageProtocol.SMS, providerId = 255L, state = MessageStorageState.VAULT_OWNED),
            )
            val restoreStore = createRestoreStore()
            val records =
                (1..totalRecords).map { idx ->
                    sampleSavedOfferRecord(
                        offerId = "bulk-offer-$idx",
                        sourceSmsId = "sms:$idx",
                        protocol = CanonicalMessageIdCodec.PROTOCOL_SMS,
                    )
                }

            val restoredCount = restoreStore.restoreSavedOfferBookmarksBatch(records) { null }

            assertEquals(totalRecords - 1, restoredCount)
            assertEquals(totalRecords - 1, db.extractedOfferDao().countAll())
            assertNull(db.extractedOfferDao().getById("bulk-offer-255"))
            assertNotNull(db.extractedOfferDao().getById("bulk-offer-260"))
        }

    private suspend fun seedSuppressionFixtures() {
        db.vaultTrashDao().insertMessageMeta(
            sampleMeta(protocol = MessageProtocol.SMS, providerId = 101L, state = MessageStorageState.PROVIDER_BACKED),
        )
        val smsVaultMetaId =
            db.vaultTrashDao().insertMessageMeta(
                sampleMeta(protocol = MessageProtocol.SMS, providerId = null, state = MessageStorageState.VAULT_OWNED),
            )
        db.vaultTrashDao().upsertSuppressionTombstone(
            SuppressionTombstoneEntity(
                messageMetaId = smsVaultMetaId,
                protocol = MessageProtocol.SMS,
                suppressedProviderId = 202L,
                suppressedProviderUri = "content://sms/202",
                envelopeFingerprint = "fp-sms-202",
                ownershipState = MessageStorageState.VAULT_OWNED,
                createdAtMillis = nowMillis,
            ),
        )
        db.vaultTrashDao().insertMessageMeta(
            sampleMeta(protocol = MessageProtocol.MMS, providerId = 301L, state = MessageStorageState.PROVIDER_BACKED),
        )
        db.vaultTrashDao().insertMessageMeta(
            sampleMeta(protocol = MessageProtocol.MMS, providerId = 302L, state = MessageStorageState.TRASH_OWNED),
        )
    }

    private fun createRestoreStore(): PersistentSmsRestoreStore =
        PersistentSmsRestoreStore(
            context = application,
            databaseProvider = Provider { db },
            smsRoleController = AlwaysDefaultSmsRoleController,
            logger = PrivacySafeLogger(),
            dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
        )

    private fun sampleMeta(
        protocol: MessageProtocol,
        providerId: Long?,
        state: MessageStorageState,
    ): MessageMetaEntity =
        MessageMetaEntity(
            threadId = 10L,
            address = "VM-SWIGGY-P",
            protocol = protocol,
            providerMessageId = providerId,
            storageState = state,
            timestampMillis = nowMillis,
            isRead = true,
            displayTitle = "Swiggy",
            previewSummary = "Promo body",
            createdAtMillis = nowMillis,
            updatedAtMillis = nowMillis,
        )

    private fun sampleSavedOfferRecord(
        offerId: String,
        sourceSmsId: String,
        protocol: String?,
        merchantDisplayName: String = "Swiggy",
        updatedAtEpochMillis: Long = nowMillis,
    ): SavedOfferBookmarkBackupRecord =
        SavedOfferBookmarkBackupRecord(
            offerId = offerId,
            sourceSmsId = sourceSmsId,
            senderAddress = "VM-SWIGGY-P",
            merchantNormalized = "swiggy",
            merchantDisplayName = merchantDisplayName,
            couponCode = "SAVE50",
            discountSummary = "Flat Rs.50 off",
            expiryEpochMillis = nowMillis + 100_000L,
            confidence = 0.95f,
            status = ExtractedOfferStatus.ACTIVE,
            sourceBodyPreview = "Promo SMS body for $offerId",
            receivedAtEpochMillis = nowMillis,
            createdAtEpochMillis = nowMillis,
            updatedAtEpochMillis = updatedAtEpochMillis,
            category = ExtractedOfferCategory.FOOD,
            isSaved = true,
            savedAtEpochMillis = updatedAtEpochMillis,
            sourceMessageFingerprint = null,
            protocol = protocol,
        )
}
