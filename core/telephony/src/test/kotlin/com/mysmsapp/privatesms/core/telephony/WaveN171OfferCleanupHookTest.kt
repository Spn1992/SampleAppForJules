package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import com.mysmsapp.privatesms.core.database.ExtractedOfferCategory
import com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
import com.mysmsapp.privatesms.core.database.ExtractedOfferStatus
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN171OfferCleanupHookTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var vaultDao: VaultTrashDao
    private lateinit var provider: AospSimulatingTelephonyProvider
    private lateinit var crypto: TinkStreamingAttachmentCrypto
    private var currentClockMillis: Long = 1_765_000_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        vaultDao = database.vaultTrashDao()
        provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("provider_mms_parts"))
        crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("vault_files"), EphemeralAesGcmKeyWrapper())
    }

    @After
    fun tearDown() {
        TrashPurgeWorker.testCoordinatorOverride = null
        database.close()
    }

    @Test
    fun `lockToVault, moveToTrash, and permanent purge delete extracted_offers even when passbookCleanupHook is NO_OP`() =
        runTest {
            val stateMachine =
                VaultTrashStateMachine(
                    dao = vaultDao,
                    providerGateway = provider,
                    attachmentCrypto = crypto,
                    clockMillis = { currentClockMillis },
                    passbookCleanupHook = PassbookCleanupHook.NO_OP,
                    offerCleanupHook =
                        OfferCleanupHook { sourceSmsIds ->
                            database.extractedOfferDao().deleteBySourceSmsIdsChunked(sourceSmsIds)
                        },
                )
            val reconciler =
                TelephonySyncReconciler(
                    dao = vaultDao,
                    providerGateway = provider,
                    stateMachine = stateMachine,
                    clockMillis = { currentClockMillis },
                )

            val pVault = provider.seedSms(address = "VM-SWIGGY-P", body = "Use SWIGGY150 for Rs.150 off")
            val pTrash1 = provider.seedSms(address = "AD-ZOMATO-P", body = "Use ZOMATO50 for Rs.50 off")
            val pTrash2 = provider.seedSms(address = "AD-MYNTRA-P", body = "Use MYNTRA20 for 20% off")
            reconciler.reconcileWithProvider()

            val mVault = vaultDao.findByProviderMessage(MessageProtocol.SMS, pVault)!!
            val mTrash1 = vaultDao.findByProviderMessage(MessageProtocol.SMS, pTrash1)!!
            val mTrash2 = vaultDao.findByProviderMessage(MessageProtocol.SMS, pTrash2)!!

            seedOfferForSms(pVault, "SWIGGY150")
            seedOfferForSms(pTrash1, "ZOMATO50")
            seedOfferForSms(pTrash2, "MYNTRA20")
            assertEquals(3, database.extractedOfferDao().countAll())

            // Single-message lock to Vault removes its extracted_offers row without PassbookCleanupHook
            stateMachine.lockToVault(listOf(mVault.messageMetaId))
            assertEquals(2, database.extractedOfferDao().countAll())

            // Bulk move to Trash flushes deferred OfferCleanupHook for both items
            stateMachine.moveToTrash(listOf(mTrash1.messageMetaId, mTrash2.messageMetaId))
            assertEquals(0, database.extractedOfferDao().countAll())

            // Re-seed an offer row for the vaulted message to simulate stale/raced row before permanent purge
            seedOfferForSms(pVault, "SWIGGY150")
            assertEquals(1, database.extractedOfferDao().countAll())

            // Permanent purge removes the extracted_offers row independently of PassbookCleanupHook
            stateMachine.purgeVaultMessagesPermanently(listOf(mVault.messageMetaId))
            assertEquals(0, database.extractedOfferDao().countAll())
        }

    @Test
    fun `OfferCleanupHook still deletes extracted_offers when passbookCleanupHook throws independently`() =
        runTest {
            val shouldFailPassbook = AtomicInteger(2)
            val stateMachine =
                VaultTrashStateMachine(
                    dao = vaultDao,
                    providerGateway = provider,
                    attachmentCrypto = crypto,
                    clockMillis = { currentClockMillis },
                    passbookCleanupHook =
                        PassbookCleanupHook { _ ->
                            if (shouldFailPassbook.getAndDecrement() > 0) {
                                throw IllegalStateException("Simulated passbook cleanup failure")
                            }
                        },
                    offerCleanupHook =
                        OfferCleanupHook { sourceSmsIds ->
                            database.extractedOfferDao().deleteBySourceSmsIdsChunked(sourceSmsIds)
                        },
                )
            val reconciler =
                TelephonySyncReconciler(
                    dao = vaultDao,
                    providerGateway = provider,
                    stateMachine = stateMachine,
                    clockMillis = { currentClockMillis },
                )

            val p1 = provider.seedSms(address = "VM-SWIGGY-P", body = "Use SWIGGY150 for Rs.150 off")
            reconciler.reconcileWithProvider()
            val m1 = vaultDao.findByProviderMessage(MessageProtocol.SMS, p1)!!
            seedOfferForSms(p1, "SWIGGY150")
            assertEquals(1, database.extractedOfferDao().countAll())

            // Hide throws because passbookCleanupHook failed, but OfferCleanupHook STILL ran and deleted the offer
            val hideError = runCatching { stateMachine.lockToVault(listOf(m1.messageMetaId)) }.exceptionOrNull()
            assertNotNull(hideError)
            assertEquals(0, database.extractedOfferDao().countAll())

            // Re-seed offer row before purge; purge fails in passbookCleanupHook -> offer deleted, message_meta retained for retry
            seedOfferForSms(p1, "SWIGGY150")
            assertEquals(1, database.extractedOfferDao().countAll())
            val purgeError = runCatching { stateMachine.purgeVaultMessagesPermanently(listOf(m1.messageMetaId)) }.exceptionOrNull()
            assertNotNull(purgeError)
            assertEquals(0, database.extractedOfferDao().countAll())
            assertNotNull(vaultDao.getMessageMetaById(m1.messageMetaId))
        }

    @Test
    @Suppress("LongMethod")
    fun `TrashPurgeWorkerFactory purges over 300 expired offers in chunks with zero TelephonyProvider I O`() =
        runTest {
            val totalExpired = 310
            val expiredAt = currentClockMillis - 60_000L
            val smsRows = ArrayList<SmsMessageMetaEntity>(totalExpired)
            val offers = ArrayList<ExtractedOfferEntity>(totalExpired)
            for (i in 1..totalExpired) {
                vaultDao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = i.toLong(),
                        address = "VM-OFFER-P",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = i.toLong(),
                        storageState = MessageStorageState.TRASH_OWNED,
                        timestampMillis = expiredAt - 86_400_000L,
                        isRead = true,
                        displayTitle = "Offer #$i",
                        previewSummary = "Promo #$i",
                        purgeEligibleAtMillis = expiredAt,
                        createdAtMillis = expiredAt - 86_400_000L,
                        updatedAtMillis = expiredAt - 86_400_000L,
                    ),
                )
                val sourceSmsId = "sms:$i"
                smsRows +=
                    SmsMessageMetaEntity(
                        smsId = sourceSmsId,
                        senderAddress = "VM-OFFER-P",
                        previewBody = "Promo #$i",
                        timestampEpochMillis = expiredAt - 86_400_000L,
                        simSlot = 0,
                        category = "Promotions",
                        createdAt = expiredAt,
                        updatedAt = expiredAt,
                    )
                offers +=
                    ExtractedOfferEntity(
                        offerId = "offer-exp-$i",
                        sourceSmsId = sourceSmsId,
                        senderAddress = "VM-OFFER-P",
                        merchantNormalized = "swiggy",
                        merchantDisplayName = "Swiggy",
                        couponCode = "CODE$i",
                        discountSummary = "Flat Rs.50 off",
                        expiryEpochMillis = currentClockMillis + 10_000L,
                        confidence = 0.9f,
                        status = ExtractedOfferStatus.ACTIVE,
                        sourceBodyPreview = "Promo #$i",
                        receivedAtEpochMillis = expiredAt,
                        createdAtEpochMillis = expiredAt,
                        updatedAtEpochMillis = expiredAt,
                        category = ExtractedOfferCategory.FOOD,
                    )
            }
            database.passbookDao().upsertSmsMessages(smsRows)
            database.extractedOfferDao().upsertAll(offers)
            assertEquals(totalExpired, database.extractedOfferDao().countAll())

            val factory =
                TrashPurgeWorkerFactory(
                    database = database,
                    attachmentCrypto = crypto,
                    clockMillis = { currentClockMillis },
                )
            val worker =
                TestListenableWorkerBuilder<TrashPurgeWorker>(context)
                    .setWorkerFactory(factory)
                    .build()

            val result = worker.doWork()
            assertEquals(ListenableWorker.Result.success(), result)
            assertEquals(0, database.extractedOfferDao().countAll())
            assertTrue(vaultDao.getExpiredTrashMessages(currentClockMillis).isEmpty())
        }

    private suspend fun seedOfferForSms(
        providerId: Long,
        couponCode: String,
    ) {
        val sourceSmsId = "sms:$providerId"
        database.passbookDao().upsertSmsMessages(
            listOf(
                SmsMessageMetaEntity(
                    smsId = sourceSmsId,
                    senderAddress = "VM-SWIGGY-P",
                    previewBody = "Use $couponCode",
                    timestampEpochMillis = currentClockMillis,
                    simSlot = 0,
                    category = "Promotions",
                    createdAt = currentClockMillis,
                    updatedAt = currentClockMillis,
                ),
            ),
        )
        database.extractedOfferDao().upsertAll(
            listOf(
                ExtractedOfferEntity(
                    offerId = ExtractedOfferEntity.deterministicOfferId(sourceSmsId, couponCode),
                    sourceSmsId = sourceSmsId,
                    senderAddress = "VM-SWIGGY-P",
                    merchantNormalized = "swiggy",
                    merchantDisplayName = "Swiggy",
                    couponCode = couponCode,
                    discountSummary = "Flat Rs.150 off",
                    expiryEpochMillis = currentClockMillis + 100_000L,
                    confidence = 0.95f,
                    status = ExtractedOfferStatus.ACTIVE,
                    sourceBodyPreview = "Use $couponCode for Rs.150 off",
                    receivedAtEpochMillis = currentClockMillis,
                    createdAtEpochMillis = currentClockMillis,
                    updatedAtEpochMillis = currentClockMillis,
                    category = ExtractedOfferCategory.FOOD,
                ),
            ),
        )
    }
}
