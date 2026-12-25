package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.RematerializationBatchItem
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.model.SmsEnvelope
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
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN578UnifiedRestoreRematerializationPipelineTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var database: PrivateSmsDatabase
    private lateinit var rawDao: VaultTrashDao
    private lateinit var provider: AospSimulatingTelephonyProvider
    private lateinit var appFilesDir: File
    private lateinit var crypto: TinkStreamingAttachmentCrypto
    private lateinit var reconciler: TelephonySyncReconciler
    private var currentClockMillis: Long = 1_765_600_000_000L

    private val photoBytes = ByteArray(16 * 1024) { idx -> ((idx * 11 + 3) and 0xFF).toByte() }
    private val pdfBytes = ByteArray(8 * 1024) { idx -> ((idx * 17 + 9) and 0xFF).toByte() }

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
        rawDao = database.vaultTrashDao()
        provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("provider_mms_parts"))
        appFilesDir = tempFolder.newFolder("app_private_files")
        crypto = TinkStreamingAttachmentCrypto(appFilesDir, EphemeralAesGcmKeyWrapper())
        reconciler =
            TelephonySyncReconciler(
                dao = rawDao,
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
    fun duplicateIdUnvaultToInbox_decryptsMmsUsesBatchFinalizeAndUnlinksCiphertextPostLock() =
        runTest {
            val (smsMetaId, mmsMetaId) = seedAndLockSmsAndMms(toTrash = false)
            val events = mutableListOf<String>()
            val restoredHookRecords = mutableListOf<MessageMetaRecord>()
            val spyDao = SpyRematerializationDao(rawDao, events)
            val stateMachine =
                buildStateMachine(
                    daoOverride = spyDao,
                    commitInterceptor =
                        DatabaseCommitInterceptor { transition, metaId ->
                            events += "interceptor:$transition:$metaId:cipherCount=${listStoredCiphertextFiles(appFilesDir).size}"
                        },
                    restoreSyncHook = ProviderRestoreSyncHook { records -> restoredHookRecords += records },
                )

            try {
                stateMachine.unvaultToInbox(listOf(smsMetaId, mmsMetaId, smsMetaId))
                fail("Expected IllegalStateException on duplicate already-unvaulted SMS ID")
            } catch (_: IllegalStateException) {
                // Expected after SMS and MMS have each been restored via unvaultSingleToInbox
            }

            assertEquals(2, spyDao.batchFinalizeCalls.get())
            assertEquals(0, spyDao.singleFinalizeCalls.get())
            assertEquals(listOf(smsMetaId, mmsMetaId), restoredHookRecords.map { it.messageMetaId })
            assertEquals(
                listOf(
                    "interceptor:UNVAULT_TO_INBOX:$smsMetaId:cipherCount=2",
                    "batchFinalize:$smsMetaId",
                    "interceptor:UNVAULT_TO_INBOX:$mmsMetaId:cipherCount=2",
                    "batchFinalize:$mmsMetaId",
                ),
                events,
            )
            assertRestoredSmsAndMmsState(smsMetaId, mmsMetaId, expectVaultRuleCleared = true)
        }

    @Test
    fun duplicateIdRestoreFromTrash_decryptsMmsClearsRetentionAndUsesBatchFinalize() =
        runTest {
            val (smsMetaId, mmsMetaId) = seedAndLockSmsAndMms(toTrash = true)
            val events = mutableListOf<String>()
            val spyDao = SpyRematerializationDao(rawDao, events)
            val stateMachine =
                buildStateMachine(
                    daoOverride = spyDao,
                    commitInterceptor =
                        DatabaseCommitInterceptor { transition, metaId ->
                            events += "interceptor:$transition:$metaId:cipherCount=${listStoredCiphertextFiles(appFilesDir).size}"
                        },
                )

            try {
                stateMachine.restoreFromTrash(listOf(smsMetaId, mmsMetaId, smsMetaId))
                fail("Expected VaultTrashTransitionException on duplicate already-restored SMS ID")
            } catch (_: VaultTrashTransitionException) {
                // Expected after SMS and MMS have each been restored via restoreSingleFromTrashLocked
            }

            assertEquals(2, spyDao.batchFinalizeCalls.get())
            assertEquals(0, spyDao.singleFinalizeCalls.get())
            assertEquals(
                listOf(
                    "interceptor:RESTORE_TRASH_TO_INBOX:$smsMetaId:cipherCount=2",
                    "batchFinalize:$smsMetaId",
                    "interceptor:RESTORE_TRASH_TO_INBOX:$mmsMetaId:cipherCount=2",
                    "batchFinalize:$mmsMetaId",
                ),
                events,
            )
            assertRestoredSmsAndMmsState(smsMetaId, mmsMetaId, expectVaultRuleCleared = false)
        }

    @Test
    fun duplicateIdUnvaultAndTrashRestore_rollsBackMmsAndPreservesArchivesOnVerificationFailure() =
        runTest {
            val (smsMetaId, mmsMetaId) = seedAndLockSmsAndMms(toTrash = false)
            val deletedMmsIds = mutableListOf<Long>()
            val interceptedIds = mutableListOf<Long>()
            val failingVerifyGateway =
                object : TelephonyProviderGateway by provider {
                    override fun readSmsEnvelope(providerSmsId: Long): SmsEnvelope? = null

                    override fun readMmsRecord(pduId: Long): ProviderMmsRecord? =
                        provider.readMmsRecord(pduId)?.copy(addresses = emptyList())

                    override fun deleteMms(providerPduId: Long): Boolean {
                        deletedMmsIds += providerPduId
                        return provider.deleteMms(providerPduId)
                    }
                }
            val stateMachine =
                buildStateMachine(
                    gateway = failingVerifyGateway,
                    commitInterceptor = DatabaseCommitInterceptor { _, metaId -> interceptedIds += metaId },
                )

            assertTransitionFailsWithMessage("Post-restore verification failed: SMS") {
                stateMachine.unvaultToInbox(listOf(smsMetaId, smsMetaId))
            }
            assertTransitionFailsWithMessage("Post-restore verification failed for MMS") {
                stateMachine.unvaultToInbox(listOf(mmsMetaId, mmsMetaId))
            }
            assertEquals(1, deletedMmsIds.size)
            assertEquals(0, provider.currentMmsPduCount())
            assertTrue(interceptedIds.isEmpty())
            assertEquals(2, listStoredCiphertextFiles(appFilesDir).size)
            assertNotNull(rawDao.getArchivedSms(smsMetaId))
            assertNotNull(rawDao.getArchivedMmsPdu(mmsMetaId))

            buildStateMachine().moveToTrash(listOf(mmsMetaId))
            assertTransitionFailsWithMessage("Post-restore verification failed for MMS") {
                stateMachine.restoreFromTrash(
                    messageMetaIds = listOf(mmsMetaId, mmsMetaId),
                    destinationOverride = MessageStorageState.PROVIDER_BACKED,
                    allowVaultToCleartext = true,
                )
            }
            assertEquals(2, deletedMmsIds.size)
            assertEquals(0, provider.currentMmsPduCount())
            assertEquals(2, listStoredCiphertextFiles(appFilesDir).size)
            assertEquals(MessageStorageState.TRASH_OWNED, rawDao.getMessageMetaById(mmsMetaId)!!.storageState)
        }

    @Test
    fun duplicateIdMmsUnvault_preservesCiphertextAndArchivedStateWhenCommitInterceptorThrows() =
        runTest {
            val (_, mmsMetaId) = seedAndLockSmsAndMms(toTrash = false)
            val interceptedTransitions = mutableListOf<VaultTrashTransition>()
            val stateMachine =
                buildStateMachine(
                    commitInterceptor =
                        DatabaseCommitInterceptor { transition, _ ->
                            interceptedTransitions += transition
                            throw IllegalStateException("Injected commit interceptor failure")
                        },
                )

            try {
                stateMachine.unvaultToInbox(listOf(mmsMetaId, mmsMetaId))
                fail("Expected IllegalStateException from databaseCommitInterceptor")
            } catch (e: IllegalStateException) {
                assertEquals("Injected commit interceptor failure", e.message)
            }

            assertEquals(listOf(VaultTrashTransition.UNVAULT_TO_INBOX), interceptedTransitions)
            assertEquals(MessageStorageState.VAULT_OWNED, rawDao.getMessageMetaById(mmsMetaId)!!.storageState)
            assertNotNull(rawDao.getArchivedMmsPdu(mmsMetaId))
            assertEquals(2, listStoredCiphertextFiles(appFilesDir).size)
        }

    private suspend fun seedAndLockSmsAndMms(toTrash: Boolean): Pair<Long, Long> {
        val smsProviderId = provider.seedSms("+919876543210", "Unified restore SMS body")
        val mmsProviderId =
            provider.seedGroupMms(
                subject = "Unified Restore MMS",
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
                            textContent = "MMS caption text",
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
        reconciler.reconcileWithProvider()
        val smsMetaId = rawDao.findByProviderMessage(MessageProtocol.SMS, smsProviderId)!!.messageMetaId
        val mmsMetaId = rawDao.findByProviderMessage(MessageProtocol.MMS, mmsProviderId)!!.messageMetaId
        val setupMachine = buildStateMachine()
        if (toTrash) {
            setupMachine.moveToTrash(listOf(smsMetaId, mmsMetaId))
        } else {
            setupMachine.lockToVault(listOf(smsMetaId, mmsMetaId))
        }
        assertEquals(2, listStoredCiphertextFiles(appFilesDir).size)
        return smsMetaId to mmsMetaId
    }

    private suspend fun assertRestoredSmsAndMmsState(
        smsMetaId: Long,
        mmsMetaId: Long,
        expectVaultRuleCleared: Boolean,
    ) {
        val restoredSms = rawDao.getMessageMetaById(smsMetaId)!!
        val restoredMms = rawDao.getMessageMetaById(mmsMetaId)!!
        assertEquals(MessageStorageState.PROVIDER_BACKED, restoredSms.storageState)
        assertEquals(MessageStorageState.PROVIDER_BACKED, restoredMms.storageState)
        assertNull(restoredSms.originBeforeTrash)
        assertNull(restoredSms.trashedAtMillis)
        assertNull(restoredSms.purgeEligibleAtMillis)
        assertNull(restoredMms.originBeforeTrash)
        assertNull(restoredMms.trashedAtMillis)
        assertNull(restoredMms.purgeEligibleAtMillis)
        assertNull(rawDao.getArchivedSms(smsMetaId))
        assertNull(rawDao.getArchivedMmsPdu(mmsMetaId))
        assertNull(rawDao.getTombstoneForMessage(smsMetaId))
        assertNull(rawDao.getTombstoneForMessage(mmsMetaId))
        if (expectVaultRuleCleared) {
            assertNull(rawDao.getVaultedThread(restoredSms.threadId))
            assertNull(rawDao.getVaultedThread(restoredMms.threadId))
        }

        val restoredMmsProviderId = restoredMms.providerMessageId!!
        val providerMms = provider.readMmsRecord(restoredMmsProviderId)!!
        assertEquals(2, providerMms.addresses.size)
        val restoredImagePart = providerMms.parts.first { it.contentType == "image/jpeg" }
        val restoredPdfPart = providerMms.parts.first { it.contentType == "application/pdf" }
        assertArrayEquals(photoBytes, provider.openMmsPartInputStream(restoredImagePart.partId).use { it.readBytes() })
        assertArrayEquals(pdfBytes, provider.openMmsPartInputStream(restoredPdfPart.partId).use { it.readBytes() })

        val ftsById =
            rawDao.getFtsSearchableBodiesByIds(listOf(smsMetaId, mmsMetaId)).associate { it.messageMetaId to it.searchableBody }
        assertEquals("Unified restore SMS body", ftsById[smsMetaId])
        assertTrue(ftsById[mmsMetaId].orEmpty().contains("Unified Restore MMS"))
        assertTrue(ftsById[mmsMetaId].orEmpty().contains("MMS caption text"))
        assertTrue("Tink ciphertext attachments must be deleted post-lock", listStoredCiphertextFiles(appFilesDir).isEmpty())
    }

    private fun buildStateMachine(
        daoOverride: VaultTrashDao = rawDao,
        gateway: TelephonyProviderGateway = provider,
        commitInterceptor: DatabaseCommitInterceptor = DatabaseCommitInterceptor.NO_OP,
        restoreSyncHook: ProviderRestoreSyncHook = ProviderRestoreSyncHook.NO_OP,
    ): VaultTrashStateMachine =
        VaultTrashStateMachine(
            dao = daoOverride,
            providerGateway = gateway,
            attachmentCrypto = crypto,
            clockMillis = { currentClockMillis },
            databaseCommitInterceptor = commitInterceptor,
            providerRestoreSyncHook = restoreSyncHook,
        )

    private class SpyRematerializationDao(
        private val delegate: VaultTrashDao,
        private val events: MutableList<String>,
    ) : VaultTrashDao by delegate {
        val batchFinalizeCalls = AtomicInteger(0)
        val singleFinalizeCalls = AtomicInteger(0)

        override suspend fun finalizeRematerializationBatchToProviderBacked(
            items: List<RematerializationBatchItem>,
            clearVaultThreadIfEmpty: Boolean,
        ) {
            batchFinalizeCalls.incrementAndGet()
            events += "batchFinalize:${items.joinToString(",") { it.restoredMeta.messageMetaId.toString() }}"
            delegate.finalizeRematerializationBatchToProviderBacked(items, clearVaultThreadIfEmpty)
        }

        override suspend fun finalizeRematerializationToProviderBacked(
            restoredMeta: MessageMetaEntity,
            ftsEntry: MessageSearchFtsEntity,
            clearVaultThreadIfEmpty: Boolean,
            originalThreadId: Long,
        ) {
            singleFinalizeCalls.incrementAndGet()
            delegate.finalizeRematerializationToProviderBacked(
                restoredMeta = restoredMeta,
                ftsEntry = ftsEntry,
                clearVaultThreadIfEmpty = clearVaultThreadIfEmpty,
                originalThreadId = originalThreadId,
            )
        }
    }
}

private suspend fun assertTransitionFailsWithMessage(
    expectedSnippet: String,
    block: suspend () -> Unit,
) {
    try {
        block()
        fail("Expected VaultTrashTransitionException containing '$expectedSnippet'")
    } catch (e: VaultTrashTransitionException) {
        assertTrue("Unexpected message: ${e.message}", e.message.orEmpty().contains(expectedSnippet))
    }
}
