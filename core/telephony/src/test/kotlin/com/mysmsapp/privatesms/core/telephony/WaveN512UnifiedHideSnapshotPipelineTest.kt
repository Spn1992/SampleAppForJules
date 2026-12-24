package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.EncryptedAttachmentMetadata
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.VaultTrashTransition
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.listStoredCiphertextFiles
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN512UnifiedHideSnapshotPipelineTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var database: PrivateSmsDatabase
    private lateinit var dao: VaultTrashDao
    private lateinit var provider: AospSimulatingTelephonyProvider
    private lateinit var appFilesDir: File
    private lateinit var crypto: TinkStreamingAttachmentCrypto
    private lateinit var reconciler: TelephonySyncReconciler
    private var currentClockMillis: Long = 1_765_500_000_000L

    private val photoBytes = ByteArray(16 * 1024) { idx -> ((idx * 13 + 7) and 0xFF).toByte() }
    private val pdfBytes = ByteArray(8 * 1024) { idx -> ((idx * 19 + 5) and 0xFF).toByte() }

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
        appFilesDir = tempFolder.newFolder("app_private_files")
        crypto = TinkStreamingAttachmentCrypto(appFilesDir, EphemeralAesGcmKeyWrapper())
        reconciler =
            TelephonySyncReconciler(
                dao = dao,
                providerGateway = provider,
                stateMachine = buildStateMachine(),
                clockMillis = { currentClockMillis },
            )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun duplicateIdLockToVault_encryptsMmsWithTinkAadWritesTombstonesAndFlushesDeferredHooks() =
        runTest {
            val smsProviderId = provider.seedSms("+919876543210", "Private OTP 441920")
            val mmsProviderId = seedSampleGroupMms()
            val expectedSmsEnvelope = provider.readSmsEnvelope(smsProviderId)!!
            val expectedMmsRecord = provider.readMmsRecord(mmsProviderId)!!

            reconciler.reconcileWithProvider()
            val smsMeta = dao.findByProviderMessage(MessageProtocol.SMS, smsProviderId)!!
            val mmsMeta = dao.findByProviderMessage(MessageProtocol.MMS, mmsProviderId)!!

            val hooks = RecordingCleanupHooks()
            val stateMachine = buildStateMachine(hooks = hooks)

            val results =
                stateMachine.lockToVault(
                    listOf(
                        smsMeta.messageMetaId,
                        smsMeta.messageMetaId,
                        mmsMeta.messageMetaId,
                        mmsMeta.messageMetaId,
                    ),
                )

            assertEquals(4, results.size)
            assertTrue(results.all { it.storageState == MessageStorageState.VAULT_OWNED && it.providerMessageId == null })
            assertEquals(0, provider.currentSmsCount())
            assertEquals(0, provider.currentMmsPduCount())
            assertTrue(provider.currentProviderMediaFilesOnDisk().isEmpty())
            assertEquals(2, listStoredCiphertextFiles(appFilesDir).size)

            val vaultedSms = dao.getMessageMetaById(smsMeta.messageMetaId)!!
            val vaultedMms = dao.getMessageMetaById(mmsMeta.messageMetaId)!!
            assertEquals(2, vaultedMms.attachmentCount)
            assertEquals(1, vaultedMms.mmsPhotoCount)
            assertNotNull(dao.getArchivedSms(smsMeta.messageMetaId))
            assertNotNull(dao.getVaultedThread(smsMeta.threadId))
            assertNotNull(dao.getVaultedThread(mmsMeta.threadId))
            assertTrue(dao.getFtsSearchableBodiesByIds(listOf(smsMeta.messageMetaId, mmsMeta.messageMetaId)).isEmpty())

            val smsTombstone = dao.getTombstoneForMessage(smsMeta.messageMetaId)!!
            val mmsTombstone = dao.getTombstoneForMessage(mmsMeta.messageMetaId)!!
            assertEquals(VaultTrashStateMachine.computeSmsFingerprint(expectedSmsEnvelope), smsTombstone.envelopeFingerprint)
            assertEquals(VaultTrashStateMachine.computeMmsFingerprint(expectedMmsRecord), mmsTombstone.envelopeFingerprint)

            verifyArchivedMmsTinkAadAndPlaintext(mmsMeta.messageMetaId, mmsProviderId)

            val expectedPassbookIds = setOf("sms:$smsProviderId", "mms:$mmsProviderId")
            assertEquals(expectedPassbookIds, hooks.passbookIds.toSet())
            assertEquals(expectedPassbookIds, hooks.offerIds.toSet())
            assertEquals(expectedPassbookIds, hooks.pinnedIds.toSet())
            assertEquals(listOf(smsProviderId), hooks.reminderSmsIds)
            assertTrue(hooks.vaultedThreadIds.containsAll(listOf(smsMeta.threadId, mmsMeta.threadId)))
            assertTrue(hooks.vaultedAddresses.contains(SenderAddressNormalizer.DEFAULT.normalize(smsMeta.address)))
            assertEquals(MessageStorageState.VAULT_OWNED, vaultedSms.storageState)
        }

    @Test
    fun duplicateIdMoveToTrash_preservesRetentionOriginAndTinkAadEncryption() =
        runTest {
            val smsProviderId = provider.seedSms("+919811100001", "Temporary receipt")
            val mmsProviderId = seedSampleGroupMms()
            reconciler.reconcileWithProvider()
            val smsMeta = dao.findByProviderMessage(MessageProtocol.SMS, smsProviderId)!!
            val mmsMeta = dao.findByProviderMessage(MessageProtocol.MMS, mmsProviderId)!!

            val hooks = RecordingCleanupHooks()
            val stateMachine = buildStateMachine(hooks = hooks)

            val results =
                stateMachine.moveToTrash(
                    listOf(smsMeta.messageMetaId, mmsMeta.messageMetaId, smsMeta.messageMetaId),
                )

            assertEquals(3, results.size)
            assertEquals(0, provider.currentSmsCount())
            assertEquals(0, provider.currentMmsPduCount())
            assertEquals(2, listStoredCiphertextFiles(appFilesDir).size)

            val trashedSms = dao.getMessageMetaById(smsMeta.messageMetaId)!!
            val trashedMms = dao.getMessageMetaById(mmsMeta.messageMetaId)!!
            assertEquals(MessageStorageState.TRASH_OWNED, trashedSms.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, trashedSms.originBeforeTrash)
            assertEquals(currentClockMillis, trashedSms.trashedAtMillis)
            assertEquals(currentClockMillis + VaultTrashTransition.RECYCLE_BIN_RETENTION_MILLIS, trashedSms.purgeEligibleAtMillis)
            assertEquals(MessageStorageState.TRASH_OWNED, trashedMms.storageState)
            assertEquals(2, trashedMms.attachmentCount)
            assertEquals(1, trashedMms.mmsPhotoCount)
            assertNull(dao.getVaultedThread(smsMeta.threadId))
            assertTrue(hooks.vaultedThreadIds.isEmpty())
            assertEquals(setOf("sms:$smsProviderId", "mms:$mmsProviderId"), hooks.passbookIds.toSet())
            verifyArchivedMmsTinkAadAndPlaintext(mmsMeta.messageMetaId, mmsProviderId)
        }

    @Test
    fun duplicateIdMmsHide_rejectsZeroAddressRecordWithoutEncryptingOrDeletingProvider() =
        runTest {
            val mmsProviderId = seedSampleGroupMms()
            reconciler.reconcileWithProvider()
            val mmsMeta = dao.findByProviderMessage(MessageProtocol.MMS, mmsProviderId)!!

            val zeroAddrGateway =
                object : TelephonyProviderGateway by provider {
                    override fun readMmsRecord(pduId: Long): ProviderMmsRecord? =
                        provider.readMmsRecord(pduId)?.copy(addresses = emptyList())

                    override fun readMmsRecordsByIds(pduIds: Collection<Long>): List<ProviderMmsRecord> =
                        provider.readMmsRecordsByIds(pduIds).map { it.copy(addresses = emptyList()) }
                }
            val stateMachine = buildStateMachine(gateway = zeroAddrGateway)

            try {
                stateMachine.lockToVault(listOf(mmsMeta.messageMetaId, mmsMeta.messageMetaId))
                fail("Expected VaultTrashTransitionException for MMS PDU with zero addr rows")
            } catch (e: VaultTrashTransitionException) {
                assertTrue(e.message.orEmpty().contains("zero addr rows"))
            }

            assertEquals(1, provider.currentMmsPduCount())
            assertEquals(MessageStorageState.PROVIDER_BACKED, dao.getMessageMetaById(mmsMeta.messageMetaId)!!.storageState)
            assertNull(dao.getTombstoneForMessage(mmsMeta.messageMetaId))
            assertTrue(listStoredCiphertextFiles(appFilesDir).isEmpty())
        }

    @Test
    fun duplicateIdSmsAndMmsHide_rollsBackSqlCipherVaultRuleAndCiphertextOnProviderDeleteFailure() =
        runTest {
            val smsProviderId = provider.seedSms("+919822200001", "SMS rollback check")
            val mmsProviderId = seedSampleGroupMms()
            reconciler.reconcileWithProvider()
            val smsMeta = dao.findByProviderMessage(MessageProtocol.SMS, smsProviderId)!!
            val mmsMeta = dao.findByProviderMessage(MessageProtocol.MMS, mmsProviderId)!!

            val refusingGateway =
                object : TelephonyProviderGateway by provider {
                    override fun deleteSms(providerSmsId: Long): Boolean = false

                    override fun deleteMms(providerPduId: Long): Boolean = throw IOException("Injected delete failure")
                }
            val stateMachine = buildStateMachine(gateway = refusingGateway)

            try {
                stateMachine.lockToVault(listOf(smsMeta.messageMetaId, smsMeta.messageMetaId))
                fail("Expected VaultTrashTransitionException when deleteSms returns false")
            } catch (_: VaultTrashTransitionException) {
                // Expected
            }
            assertRolledBackToProviderBacked(smsMeta.messageMetaId, smsProviderId, smsMeta.threadId, isMms = false)

            try {
                stateMachine.lockToVault(listOf(mmsMeta.messageMetaId, mmsMeta.messageMetaId))
                fail("Expected VaultTrashTransitionException when deleteMms throws IOException")
            } catch (_: VaultTrashTransitionException) {
                // Expected
            }
            assertRolledBackToProviderBacked(mmsMeta.messageMetaId, mmsProviderId, mmsMeta.threadId, isMms = true)
            assertTrue("Staged MMS ciphertext must be unlinked on rollback", listStoredCiphertextFiles(appFilesDir).isEmpty())
        }

    @Test
    fun duplicateIdMmsHide_unlinksStagedCiphertextWhenDatabaseCommitInterceptorFails() =
        runTest {
            val mmsProviderId = seedSampleGroupMms()
            reconciler.reconcileWithProvider()
            val mmsMeta = dao.findByProviderMessage(MessageProtocol.MMS, mmsProviderId)!!

            val interceptedIds = mutableListOf<Long>()
            val stateMachine =
                buildStateMachine(
                    commitInterceptor =
                        DatabaseCommitInterceptor { _, metaId ->
                            interceptedIds += metaId
                            throw IllegalStateException("Injected commit failure")
                        },
                )

            try {
                stateMachine.lockToVault(listOf(mmsMeta.messageMetaId, mmsMeta.messageMetaId))
                fail("Expected VaultTrashTransitionException when DatabaseCommitInterceptor throws")
            } catch (_: VaultTrashTransitionException) {
                // Expected
            }

            assertEquals(listOf(mmsMeta.messageMetaId), interceptedIds)
            assertEquals(1, provider.currentMmsPduCount())
            assertEquals(MessageStorageState.PROVIDER_BACKED, dao.getMessageMetaById(mmsMeta.messageMetaId)!!.storageState)
            assertNull(dao.getTombstoneForMessage(mmsMeta.messageMetaId))
            assertTrue(listStoredCiphertextFiles(appFilesDir).isEmpty())
        }

    private suspend fun verifyArchivedMmsTinkAadAndPlaintext(
        messageMetaId: Long,
        mmsProviderId: Long,
    ) {
        val archivedParts = dao.getArchivedMmsParts(messageMetaId)
        assertEquals(3, archivedParts.size)
        val binaryParts = archivedParts.filter { it.encryptedFileRelativePath != null }
        assertEquals(2, binaryParts.size)

        val expectedPlaintexts = mapOf("image/jpeg" to photoBytes, "application/pdf" to pdfBytes)
        for (part in binaryParts) {
            val expectedAad = "mms:$messageMetaId:pdu:$mmsProviderId:part:${part.seqOrder}:${part.contentType}"
            assertEquals(expectedAad, part.associatedData)
            val decrypted = ByteArrayOutputStream()
            crypto.decryptAndVerifyAttachment(
                metadata =
                    EncryptedAttachmentMetadata(
                        relativeFilePath = part.encryptedFileRelativePath!!,
                        plaintextSha256 = part.plaintextSha256!!,
                        ciphertextSha256 = part.ciphertextSha256!!,
                        plaintextByteSize = part.plaintextByteSize!!,
                        associatedData = part.associatedData!!,
                    ),
                destination = decrypted,
            )
            assertArrayEquals(expectedPlaintexts.getValue(part.contentType), decrypted.toByteArray())
        }
    }

    private suspend fun assertRolledBackToProviderBacked(
        messageMetaId: Long,
        providerId: Long,
        threadId: Long,
        isMms: Boolean,
    ) {
        val restored = dao.getMessageMetaById(messageMetaId)!!
        assertEquals(MessageStorageState.PROVIDER_BACKED, restored.storageState)
        assertEquals(providerId, restored.providerMessageId)
        assertNull(dao.getTombstoneForMessage(messageMetaId))
        assertNull(dao.getVaultedThread(threadId))
        assertEquals(1, dao.getFtsSearchableBodiesByIds(listOf(messageMetaId)).size)
        if (isMms) {
            assertNull(dao.getArchivedMmsPdu(messageMetaId))
            assertTrue(dao.getArchivedMmsParts(messageMetaId).isEmpty())
            assertEquals(1, provider.currentMmsPduCount())
        } else {
            assertNull(dao.getArchivedSms(messageMetaId))
            assertEquals(1, provider.currentSmsCount())
        }
    }

    private fun seedSampleGroupMms(): Long =
        provider.seedGroupMms(
            subject = "Lab Attachments",
            addresses =
                listOf(
                    MmsAddressEntry(0, "+919876543210", MmsAddressEntry.PDU_HEADER_FROM),
                    MmsAddressEntry(1, "+919811122233", MmsAddressEntry.PDU_HEADER_TO),
                ),
            parts =
                listOf(
                    AospSimulatingTelephonyProvider.SeedPartSpec(
                        seq = 0,
                        contentType = "text/plain",
                        fileName = "note.txt",
                        textContent = "Attached scan and report.",
                    ),
                    AospSimulatingTelephonyProvider.SeedPartSpec(
                        seq = 1,
                        contentType = "image/jpeg",
                        fileName = "scan.jpg",
                        binaryBytes = photoBytes,
                    ),
                    AospSimulatingTelephonyProvider.SeedPartSpec(
                        seq = 2,
                        contentType = "application/pdf",
                        fileName = "report.pdf",
                        binaryBytes = pdfBytes,
                    ),
                ),
        )

    private fun buildStateMachine(
        gateway: TelephonyProviderGateway = provider,
        commitInterceptor: DatabaseCommitInterceptor = DatabaseCommitInterceptor.NO_OP,
        hooks: RecordingCleanupHooks = RecordingCleanupHooks(),
    ): VaultTrashStateMachine =
        VaultTrashStateMachine(
            dao = dao,
            providerGateway = gateway,
            attachmentCrypto = crypto,
            clockMillis = { currentClockMillis },
            databaseCommitInterceptor = commitInterceptor,
            passbookCleanupHook = { ids -> hooks.passbookIds += ids },
            reminderCleanupHook = { ids -> hooks.reminderSmsIds += ids },
            scheduledMessageCleanupHook = { threadIds, addresses ->
                hooks.vaultedThreadIds += threadIds
                hooks.vaultedAddresses += addresses
            },
            offerCleanupHook = { ids -> hooks.offerIds += ids },
            pinnedMessageCleanupHook = { ids -> hooks.pinnedIds += ids },
        )

    private class RecordingCleanupHooks {
        val passbookIds = mutableListOf<String>()
        val offerIds = mutableListOf<String>()
        val pinnedIds = mutableListOf<String>()
        val reminderSmsIds = mutableListOf<Long>()
        val vaultedThreadIds = mutableListOf<Long>()
        val vaultedAddresses = mutableListOf<String>()
    }
}
