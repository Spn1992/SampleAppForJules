package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VaultReconcilerCanonicalizationTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var database: PrivateSmsDatabase
    private lateinit var dao: VaultTrashDao
    private lateinit var provider: AospSimulatingTelephonyProvider
    private lateinit var stateMachine: VaultTrashStateMachine
    private lateinit var reconciler: TelephonySyncReconciler
    private var clockMillis: Long = 1_730_000_000_000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        dao = database.vaultTrashDao()
        provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("provider_mms_parts"))
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("vault_files"), EphemeralAesGcmKeyWrapper())
        stateMachine =
            VaultTrashStateMachine(
                dao = dao,
                providerGateway = provider,
                attachmentCrypto = crypto,
                clockMillis = { clockMillis },
            )
        reconciler =
            TelephonySyncReconciler(
                dao = dao,
                providerGateway = provider,
                stateMachine = stateMachine,
                clockMillis = { clockMillis },
            )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `lockToVault and transitionEncryptedOwnership store canonical E164 normalizedAddressKey`() =
        runTest {
            val smsId = provider.seedSms(address = "+91 98765-43210", body = "Vault seed")
            reconciler.reconcileWithProvider()
            val meta = dao.findByProviderMessage(MessageProtocol.SMS, smsId)!!

            stateMachine.lockToVault(listOf(meta.messageMetaId))
            val storedRule = dao.getVaultedThread(meta.threadId)
            assertNotNull(storedRule)
            assertEquals("+919876543210", storedRule!!.normalizedAddressKey)

            // Also verify VaultTrashDao.transitionEncryptedOwnershipWithoutProviderIo canonicalizes address
            val trashedId =
                dao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 777L,
                        address = "09811122233",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = null,
                        storageState = MessageStorageState.TRASH_OWNED,
                        timestampMillis = clockMillis,
                        isRead = true,
                        displayTitle = "09811122233",
                        previewSummary = "From trash",
                        createdAtMillis = clockMillis,
                        updatedAtMillis = clockMillis,
                    ),
                )
            val trashedMeta = dao.getMessageMetaById(trashedId)!!
            dao.transitionEncryptedOwnershipWithoutProviderIo(
                updatedMeta = trashedMeta.copy(storageState = MessageStorageState.VAULT_OWNED),
                updatedTombstoneState = MessageStorageState.VAULT_OWNED,
            )
            assertEquals("+919811122233", dao.getVaultedThread(777L)?.normalizedAddressKey)
        }

    @Test
    fun `reconciler auto-vaults national, trunk-zero, formatted SMS and individual MMS participants on new threadIds`() =
        runTest {
            // Seed legacy un-normalized vaulted thread rule on old threadId 42L
            dao.upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 42L,
                    normalizedAddressKey = "+91 98765 43210",
                    lockedAtMillis = clockMillis,
                ),
            )

            val nationalSmsId = provider.seedSms(address = "9876543210", body = "National variant")
            val trunkZeroSmsId = provider.seedSms(address = "09876543210", body = "Trunk zero variant")
            val formattedSmsId = provider.seedSms(address = "+91-98765-43210", body = "Formatted variant")
            val normalSmsId = provider.seedSms(address = "+919900001111", body = "Non-vaulted SMS")

            val groupMmsId =
                provider.seedGroupMms(
                    subject = "Group MMS with vaulted sender",
                    addresses =
                        listOf(
                            MmsAddressEntry(0, "9876543210", MmsAddressEntry.PDU_HEADER_FROM),
                            MmsAddressEntry(1, "+919900002222", MmsAddressEntry.PDU_HEADER_TO),
                        ),
                    parts =
                        listOf(
                            AospSimulatingTelephonyProvider.SeedPartSpec(
                                seq = 0,
                                contentType = "text/plain",
                                textContent = "Secret group MMS",
                            ),
                        ),
                )

            val report = reconciler.reconcileWithProvider()
            assertEquals(5, report.importedProviderMessages)
            assertEquals(4, report.autoVaultedIncomingMessages)

            // Vaulted SMS variants and MMS must be removed from TelephonyProvider and stored as VAULT_OWNED
            assertNull(provider.readSmsEnvelope(nationalSmsId))
            assertNull(provider.readSmsEnvelope(trunkZeroSmsId))
            assertNull(provider.readSmsEnvelope(formattedSmsId))
            assertNull(provider.readMmsRecord(groupMmsId))

            // Non-vaulted SMS remains PROVIDER_BACKED in TelephonyProvider
            assertNotNull(provider.readSmsEnvelope(normalSmsId))
            assertEquals(
                MessageStorageState.PROVIDER_BACKED,
                dao.findByProviderMessage(MessageProtocol.SMS, normalSmsId)?.storageState,
            )
            assertEquals(4, dao.getMessagesByState(MessageStorageState.VAULT_OWNED).size)
        }
}
