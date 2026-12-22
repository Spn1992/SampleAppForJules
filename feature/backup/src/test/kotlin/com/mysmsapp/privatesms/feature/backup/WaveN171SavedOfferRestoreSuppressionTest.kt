package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ExtractedOfferCategory
import com.mysmsapp.privatesms.core.database.ExtractedOfferStatus
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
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
class WaveN171SavedOfferRestoreSuppressionTest {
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
    @Suppress("LongMethod")
    fun `restoreSavedOfferBookmarksBatch skips offers whose resolved sourceSmsId is vaulted or trashed`() =
        runTest {
            // Seed active PROVIDER_BACKED SMS 101
            db.vaultTrashDao().insertMessageMeta(
                sampleMeta(providerId = 101L, state = MessageStorageState.PROVIDER_BACKED),
            )

            // Seed VAULT_OWNED tombstone for SMS 202
            val vaultMetaId =
                db.vaultTrashDao().insertMessageMeta(
                    sampleMeta(providerId = null, state = MessageStorageState.VAULT_OWNED),
                )
            db.vaultTrashDao().upsertSuppressionTombstone(
                SuppressionTombstoneEntity(
                    messageMetaId = vaultMetaId,
                    protocol = MessageProtocol.SMS,
                    suppressedProviderId = 202L,
                    suppressedProviderUri = "content://sms/202",
                    envelopeFingerprint = "fp-vault-202",
                    ownershipState = MessageStorageState.VAULT_OWNED,
                    createdAtMillis = nowMillis,
                ),
            )

            // Seed TRASH_OWNED tombstone for SMS 303
            val trashMetaId =
                db.vaultTrashDao().insertMessageMeta(
                    sampleMeta(providerId = null, state = MessageStorageState.TRASH_OWNED),
                )
            db.vaultTrashDao().upsertSuppressionTombstone(
                SuppressionTombstoneEntity(
                    messageMetaId = trashMetaId,
                    protocol = MessageProtocol.SMS,
                    suppressedProviderId = 303L,
                    suppressedProviderUri = "content://sms/303",
                    envelopeFingerprint = "fp-trash-303",
                    ownershipState = MessageStorageState.TRASH_OWNED,
                    createdAtMillis = nowMillis,
                ),
            )

            // Seed non-PROVIDER_BACKED message_meta without tombstone for SMS 404
            db.vaultTrashDao().insertMessageMeta(
                sampleMeta(providerId = 404L, state = MessageStorageState.TRASH_OWNED),
            )

            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { db },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
                )

            val records =
                listOf(
                    sampleSavedOfferRecord(
                        offerId = "offer-active-101",
                        sourceSmsId = "sms:101",
                        fingerprint = "fp-active-101",
                    ),
                    sampleSavedOfferRecord(
                        offerId = "offer-vault-202",
                        sourceSmsId = "sms:9999",
                        fingerprint = "fp-vault-202",
                    ),
                    sampleSavedOfferRecord(
                        offerId = "offer-trash-303",
                        sourceSmsId = "303",
                        fingerprint = null,
                    ),
                    sampleSavedOfferRecord(
                        offerId = "offer-meta-hidden-404",
                        sourceSmsId = "sms:404",
                        fingerprint = null,
                    ),
                )

            val restoredCount =
                restoreStore.restoreSavedOfferBookmarksBatch(
                    offers = records,
                    resolveSmsProviderId = { fp ->
                        when (fp) {
                            "fp-active-101" -> 101L
                            "fp-vault-202" -> 202L
                            else -> null
                        }
                    },
                )

            assertEquals(1, restoredCount)
            assertEquals(1, db.extractedOfferDao().countAll())
            val restored = db.extractedOfferDao().getAllOffersSnapshot()
            assertEquals(listOf("offer-active-101"), restored.map { it.offerId })
            assertEquals("sms:101", restored.single().sourceSmsId)
            assertNull(db.extractedOfferDao().getById("offer-vault-202"))
            assertNull(db.extractedOfferDao().getById("offer-trash-303"))
            assertNull(db.extractedOfferDao().getById("offer-meta-hidden-404"))
        }

    private fun sampleMeta(
        providerId: Long?,
        state: MessageStorageState,
    ): MessageMetaEntity =
        MessageMetaEntity(
            threadId = 10L,
            address = "VM-SWIGGY-P",
            protocol = MessageProtocol.SMS,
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
        fingerprint: String?,
    ): SavedOfferBookmarkBackupRecord =
        SavedOfferBookmarkBackupRecord(
            offerId = offerId,
            sourceSmsId = sourceSmsId,
            senderAddress = "VM-SWIGGY-P",
            merchantNormalized = "swiggy",
            merchantDisplayName = "Swiggy",
            couponCode = "SAVE50",
            discountSummary = "Flat Rs.50 off",
            expiryEpochMillis = nowMillis + 100_000L,
            confidence = 0.95f,
            status = ExtractedOfferStatus.ACTIVE,
            sourceBodyPreview = "Secret promo SMS body for $offerId",
            receivedAtEpochMillis = nowMillis,
            createdAtEpochMillis = nowMillis,
            updatedAtEpochMillis = nowMillis,
            category = ExtractedOfferCategory.FOOD,
            isSaved = true,
            savedAtEpochMillis = nowMillis,
            sourceMessageFingerprint = fingerprint,
            protocol = CanonicalMessageIdCodec.PROTOCOL_SMS,
        )
}
