package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.model.MmsEnvelope
import com.mysmsapp.privatesms.core.model.MmsPartEntry
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import com.mysmsapp.privatesms.core.model.VaultTrashTransition
import com.mysmsapp.privatesms.core.security.AttachmentDiskFlushHook
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VaultTrashStateMachineConcurrencyTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var database: PrivateSmsDatabase
    private lateinit var dao: VaultTrashDao
    private lateinit var rawProvider: AospSimulatingTelephonyProvider
    private lateinit var provider: SynchronizedTelephonyProviderGateway
    private lateinit var appFilesDir: File
    private lateinit var keyWrapper: EphemeralAesGcmKeyWrapper
    private var currentClockMillis: Long = 1_765_000_000_000L

    private val dbExecutor = Executors.newFixedThreadPool(4)

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(dbExecutor)
                .setTransactionExecutor(dbExecutor)
                .build()
        dao = database.vaultTrashDao()
        rawProvider = AospSimulatingTelephonyProvider(tempFolder.newFolder("provider_mms_parts"))
        provider = SynchronizedTelephonyProviderGateway(rawProvider)
        appFilesDir = tempFolder.newFolder("vault_files")
        keyWrapper = EphemeralAesGcmKeyWrapper()
    }

    @After
    fun tearDown() {
        database.close()
        dbExecutor.shutdownNow()
    }

    @Test
    fun interactiveLockTrashAndRestoreCompleteBeforeSlowBackgroundMmsSweepFinishes() =
        runBlocking {
            val encryptionEntered = CountDownLatch(1)
            val allowEncryptionFinish = CountDownLatch(1)
            val gatedFlushHook =
                AttachmentDiskFlushHook { outputStream, fd, _ ->
                    outputStream.flush()
                    fd.sync()
                    encryptionEntered.countDown()
                    assertTrue(
                        "Timed out waiting for interactive actions to release MMS encryption gate",
                        allowEncryptionFinish.await(10, TimeUnit.SECONDS),
                    )
                }
            val crypto = TinkStreamingAttachmentCrypto(appFilesDir, keyWrapper, gatedFlushHook)
            val stateMachine = buildStateMachine(crypto)
            val reconciler = buildReconciler(stateMachine)

            val mmsProviderId = seedBinaryMms("Slow Background MMS")
            val smsForVault = rawProvider.seedSms(address = "+919800002001", body = "Interactive vault SMS")
            val smsForTrash = rawProvider.seedSms(address = "+919800002002", body = "Interactive trash SMS")
            val smsForRestore = rawProvider.seedSms(address = "+919800002003", body = "Interactive restore SMS")
            reconciler.reconcileWithProvider()

            val mmsMetaId = dao.findByProviderMessage(MessageProtocol.MMS, mmsProviderId)!!.messageMetaId
            val vaultMetaId = dao.findByProviderMessage(MessageProtocol.SMS, smsForVault)!!.messageMetaId
            val trashMetaId = dao.findByProviderMessage(MessageProtocol.SMS, smsForTrash)!!.messageMetaId
            val restoreMetaId = dao.findByProviderMessage(MessageProtocol.SMS, smsForRestore)!!.messageMetaId

            stateMachine.moveToTrash(listOf(restoreMetaId))
            assertEquals(0, stateMachine.activePerMessageLockCount())

            withTimeout(15_000L) {
                val backgroundSweep = async(Dispatchers.Default) { stateMachine.moveToTrash(listOf(mmsMetaId)) }
                assertTrue("Background MMS sweep did not reach attachment encryption", encryptionEntered.await(10, TimeUnit.SECONDS))
                assertEquals(1, stateMachine.activePerMessageLockCount())
                assertFalse(backgroundSweep.isCompleted)

                val interactiveWork =
                    async(Dispatchers.Default) {
                        stateMachine.lockToVault(listOf(vaultMetaId))
                        stateMachine.moveToTrash(listOf(trashMetaId))
                        stateMachine.restoreFromTrash(listOf(restoreMetaId))
                    }
                interactiveWork.await()

                assertFalse("Interactive actions should finish before background sweep finishes", backgroundSweep.isCompleted)
                assertEquals(MessageStorageState.VAULT_OWNED, dao.getMessageMetaById(vaultMetaId)?.storageState)
                assertEquals(MessageStorageState.TRASH_OWNED, dao.getMessageMetaById(trashMetaId)?.storageState)
                assertEquals(MessageStorageState.PROVIDER_BACKED, dao.getMessageMetaById(restoreMetaId)?.storageState)

                allowEncryptionFinish.countDown()
                backgroundSweep.await()
            }

            assertEquals(MessageStorageState.TRASH_OWNED, dao.getMessageMetaById(mmsMetaId)?.storageState)
            assertEquals(0, stateMachine.activePerMessageLockCount())
        }

    @Test
    fun overlappingMultiMessageBatchesInOppositeIdOrdersCompleteWithoutDeadlockOrCorruption() =
        runBlocking {
            val crypto = TinkStreamingAttachmentCrypto(appFilesDir, keyWrapper)
            val stateMachine =
                VaultTrashStateMachine(
                    dao = dao,
                    providerGateway = provider,
                    attachmentCrypto = crypto,
                    clockMillis = { currentClockMillis },
                )
            val reconciler =
                TelephonySyncReconciler(
                    dao = dao,
                    providerGateway = provider,
                    stateMachine = stateMachine,
                    clockMillis = { currentClockMillis },
                )

            val p1 = rawProvider.seedSms(address = "+919800003001", body = "Overlap encrypted 1")
            val p2 = rawProvider.seedSms(address = "+919800003002", body = "Overlap encrypted 2")
            val p3 = rawProvider.seedSms(address = "+919800003003", body = "Overlap provider 3")
            val p4 = rawProvider.seedSms(address = "+919800003004", body = "Overlap provider 4")
            reconciler.reconcileWithProvider()

            val m1 = dao.findByProviderMessage(MessageProtocol.SMS, p1)!!.messageMetaId
            val m2 = dao.findByProviderMessage(MessageProtocol.SMS, p2)!!.messageMetaId
            val m3 = dao.findByProviderMessage(MessageProtocol.SMS, p3)!!.messageMetaId
            val m4 = dao.findByProviderMessage(MessageProtocol.SMS, p4)!!.messageMetaId

            // Lock m1 and m2 into VAULT_OWNED so both threads contend on multi-lock encrypted batches.
            stateMachine.lockToVault(listOf(m1, m2))

            withTimeout(15_000L) {
                val encryptedForward = async(Dispatchers.Default) { stateMachine.moveToTrash(listOf(m1, m2)) }
                val encryptedReverse = async(Dispatchers.Default) { stateMachine.moveToTrash(listOf(m2, m1)) }
                val providerForward = async(Dispatchers.Default) { stateMachine.lockToVault(listOf(m3, m4)) }
                val providerReverse = async(Dispatchers.Default) { stateMachine.moveToTrash(listOf(m4, m3)) }

                encryptedForward.await()
                encryptedReverse.await()
                providerForward.await()
                providerReverse.await()
            }

            assertEquals(MessageStorageState.TRASH_OWNED, dao.getMessageMetaById(m1)?.storageState)
            assertEquals(MessageStorageState.TRASH_OWNED, dao.getMessageMetaById(m2)?.storageState)
            val m3State = dao.getMessageMetaById(m3)?.storageState
            val m4State = dao.getMessageMetaById(m4)?.storageState
            assertTrue(m3State == MessageStorageState.VAULT_OWNED || m3State == MessageStorageState.TRASH_OWNED)
            assertTrue(m4State == MessageStorageState.VAULT_OWNED || m4State == MessageStorageState.TRASH_OWNED)
            assertEquals(0, rawProvider.currentSmsCount())
            assertEquals(0, stateMachine.activePerMessageLockCount())
        }

    @Test
    fun blockedHideCleanupHookDoesNotHoldPerMessageLocksOrBlockUnrelatedTransitions() =
        runBlocking {
            val hideHookEntered = CompletableDeferred<Unit>()
            val releaseHideHook = CompletableDeferred<Unit>()
            val lockCountDuringHideHook = AtomicInteger(-1)
            lateinit var stateMachine: VaultTrashStateMachine

            val crypto = TinkStreamingAttachmentCrypto(appFilesDir, keyWrapper)
            stateMachine =
                VaultTrashStateMachine(
                    dao = dao,
                    providerGateway = provider,
                    attachmentCrypto = crypto,
                    clockMillis = { currentClockMillis },
                    passbookCleanupHook =
                        PassbookCleanupHook { ids ->
                            if (ids.any { it.endsWith(":1001") } && !hideHookEntered.isCompleted) {
                                lockCountDuringHideHook.set(stateMachine.activePerMessageLockCount())
                                hideHookEntered.complete(Unit)
                                releaseHideHook.await()
                            }
                        },
                )
            buildReconciler(stateMachine).let { reconciler ->
                val pHide = rawProvider.seedSms(address = "+919800004001", body = "Hide hook target")
                val pUnrelated = rawProvider.seedSms(address = "+919800004003", body = "Unrelated 1")
                assertEquals(1001L, pHide)
                reconciler.reconcileWithProvider()

                val mHide = dao.findByProviderMessage(MessageProtocol.SMS, pHide)!!.messageMetaId
                val mUnrelated = dao.findByProviderMessage(MessageProtocol.SMS, pUnrelated)!!.messageMetaId

                withTimeout(15_000L) {
                    val blockedHide = async(Dispatchers.Default) { stateMachine.moveToTrash(listOf(mHide)) }
                    hideHookEntered.await()
                    assertEquals(0, lockCountDuringHideHook.get())
                    assertEquals(0, stateMachine.activePerMessageLockCount())

                    stateMachine.lockToVault(listOf(mUnrelated))
                    assertEquals(MessageStorageState.VAULT_OWNED, dao.getMessageMetaById(mUnrelated)?.storageState)
                    assertFalse(blockedHide.isCompleted)

                    releaseHideHook.complete(Unit)
                    blockedHide.await()
                }
            }
            assertEquals(0, stateMachine.activePerMessageLockCount())
        }

    @Test
    fun blockedPurgeCleanupHookDoesNotHoldPerMessageLocksOrBlockUnrelatedTransitions() =
        runBlocking {
            val crypto = TinkStreamingAttachmentCrypto(appFilesDir, keyWrapper)
            val pUnrelated = rawProvider.seedSms(address = "+919800004004", body = "Unrelated 2")
            buildReconciler(buildStateMachine(crypto)).reconcileWithProvider()
            val mUnrelated = dao.findByProviderMessage(MessageProtocol.SMS, pUnrelated)!!.messageMetaId

            val expiredMetaId =
                dao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 900L,
                        address = "+919800004099",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 9902L,
                        storageState = MessageStorageState.TRASH_OWNED,
                        timestampMillis = currentClockMillis - 40L * 86_400_000L,
                        isRead = true,
                        displayTitle = "+919800004099",
                        previewSummary = "Expired item",
                        purgeEligibleAtMillis = currentClockMillis - 1_000L,
                        createdAtMillis = currentClockMillis - 40L * 86_400_000L,
                        updatedAtMillis = currentClockMillis - 40L * 86_400_000L,
                    ),
                )
            val purgeGateEntered = CompletableDeferred<Unit>()
            val releasePurgeGate = CompletableDeferred<Unit>()
            val lockCountDuringPurgeHook = AtomicInteger(-1)
            lateinit var purgeStateMachine: VaultTrashStateMachine
            purgeStateMachine =
                VaultTrashStateMachine(
                    dao = dao,
                    providerGateway = provider,
                    attachmentCrypto = crypto,
                    clockMillis = { currentClockMillis },
                    reminderCleanupHook =
                        ReminderCleanupHook { smsIds ->
                            if (smsIds.contains(9902L)) {
                                lockCountDuringPurgeHook.set(purgeStateMachine.activePerMessageLockCount())
                                purgeGateEntered.complete(Unit)
                                releasePurgeGate.await()
                            }
                        },
                )

            withTimeout(15_000L) {
                val blockedPurge = async(Dispatchers.Default) { purgeStateMachine.purgeExpiredTrash(currentClockMillis) }
                purgeGateEntered.await()
                assertEquals(0, lockCountDuringPurgeHook.get())
                assertEquals(0, purgeStateMachine.activePerMessageLockCount())

                purgeStateMachine.lockToVault(listOf(mUnrelated))
                assertEquals(MessageStorageState.VAULT_OWNED, dao.getMessageMetaById(mUnrelated)?.storageState)
                assertFalse(blockedPurge.isCompleted)

                releasePurgeGate.complete(Unit)
                assertEquals(1, blockedPurge.await())
            }

            assertNull(dao.getMessageMetaById(expiredMetaId))
            assertEquals(0, purgeStateMachine.activePerMessageLockCount())
        }

    @Test
    fun restoreDuringPurgeCleanupHookPreventsStaleDeletionWhenPurgeReacquiresLock() =
        runBlocking {
            val purgeHookEntered = CompletableDeferred<Unit>()
            val releasePurgeHook = CompletableDeferred<Unit>()
            val crypto = TinkStreamingAttachmentCrypto(appFilesDir, keyWrapper)
            val stateMachine =
                VaultTrashStateMachine(
                    dao = dao,
                    providerGateway = provider,
                    attachmentCrypto = crypto,
                    clockMillis = { currentClockMillis },
                    reminderCleanupHook =
                        ReminderCleanupHook { smsIds ->
                            if (smsIds.isNotEmpty() && !purgeHookEntered.isCompleted) {
                                purgeHookEntered.complete(Unit)
                                releasePurgeHook.await()
                            }
                        },
                )
            val reconciler =
                TelephonySyncReconciler(
                    dao = dao,
                    providerGateway = provider,
                    stateMachine = stateMachine,
                    clockMillis = { currentClockMillis },
                )

            val smsProviderId = rawProvider.seedSms(address = "+919800005001", body = "Race restore vs purge")
            reconciler.reconcileWithProvider()
            val metaId = dao.findByProviderMessage(MessageProtocol.SMS, smsProviderId)!!.messageMetaId

            // Move to trash without triggering the purge gate (complete gate after trash, then build fresh SM for purge).
            val setupStateMachine =
                VaultTrashStateMachine(
                    dao = dao,
                    providerGateway = provider,
                    attachmentCrypto = crypto,
                    clockMillis = { currentClockMillis },
                )
            setupStateMachine.moveToTrash(listOf(metaId))
            currentClockMillis += VaultTrashTransition.RECYCLE_BIN_RETENTION_MILLIS + 1_000L

            withTimeout(15_000L) {
                val purgeJob = async(Dispatchers.Default) { stateMachine.purgeExpiredTrash(currentClockMillis) }
                purgeHookEntered.await()

                // User restores the message while purgeExpiredTrash is outside locks in its cleanup hook.
                stateMachine.restoreFromTrash(listOf(metaId))
                assertEquals(MessageStorageState.PROVIDER_BACKED, dao.getMessageMetaById(metaId)?.storageState)

                releasePurgeHook.complete(Unit)
                val purgedCount = purgeJob.await()
                assertEquals(0, purgedCount)
            }

            // Message MUST still exist in PROVIDER_BACKED state and in TelephonyProvider.
            val finalMeta = dao.getMessageMetaById(metaId)
            assertNotNull(finalMeta)
            assertEquals(MessageStorageState.PROVIDER_BACKED, finalMeta?.storageState)
            assertEquals(1, rawProvider.currentSmsCount())
            assertEquals(0, stateMachine.activePerMessageLockCount())
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun stripedLockMapEvictsEntriesOnExceptionAndCoroutineCancellation() =
        runTest {
            val crypto = TinkStreamingAttachmentCrypto(appFilesDir, keyWrapper)
            val sms1 = rawProvider.seedSms(address = "+919800006001", body = "Failing transition")
            val sms2 = rawProvider.seedSms(address = "+919800006002", body = "Cancelled transition")

            val setupSm =
                VaultTrashStateMachine(
                    dao = dao,
                    providerGateway = provider,
                    attachmentCrypto = crypto,
                    clockMillis = { currentClockMillis },
                )
            TelephonySyncReconciler(
                dao = dao,
                providerGateway = provider,
                stateMachine = setupSm,
                clockMillis = { currentClockMillis },
            ).reconcileWithProvider()
            val failingMetaId = dao.findByProviderMessage(MessageProtocol.SMS, sms1)!!.messageMetaId
            val cancelledMetaId = dao.findByProviderMessage(MessageProtocol.SMS, sms2)!!.messageMetaId

            val holderEntered = CompletableDeferred<Unit>()
            val neverRelease = CompletableDeferred<Unit>()

            val gatedDao =
                object : VaultTrashDao by dao {
                    override suspend fun getMessageMetasByIds(ids: List<Long>): List<MessageMetaEntity> {
                        if (ids.size == 1 && ids[0] == cancelledMetaId) {
                            holderEntered.complete(Unit)
                            neverRelease.await()
                        }
                        return dao.getMessageMetasByIds(ids)
                    }
                }

            val faultStateMachine =
                VaultTrashStateMachine(
                    dao = gatedDao,
                    providerGateway = provider,
                    attachmentCrypto = crypto,
                    clockMillis = { currentClockMillis },
                    databaseCommitInterceptor = { _, messageMetaId ->
                        if (messageMetaId == failingMetaId) {
                            throw IllegalStateException("Simulated commit failure")
                        }
                    },
                )

            // 1. Exception inside lock must still evict the lock entry.
            try {
                faultStateMachine.lockToVault(listOf(failingMetaId))
                fail("Expected VaultTrashTransitionException")
            } catch (_: VaultTrashTransitionException) {
                // Expected
            }
            assertEquals(0, faultStateMachine.activePerMessageLockCount())

            // 2. Coroutine cancellation of waiter and holder must evict the lock entry cleanly.
            val holder = launch { faultStateMachine.unvaultToInbox(listOf(cancelledMetaId)) }
            runCurrent()
            assertTrue(holderEntered.isCompleted)
            assertEquals(1, faultStateMachine.activePerMessageLockCount())

            val waiter = launch { faultStateMachine.unvaultToInbox(listOf(cancelledMetaId)) }
            runCurrent()
            assertEquals(1, faultStateMachine.activePerMessageLockCount())

            waiter.cancelAndJoin()
            assertEquals(1, faultStateMachine.activePerMessageLockCount())

            holder.cancelAndJoin()
            assertEquals(0, faultStateMachine.activePerMessageLockCount())
        }

    private fun buildStateMachine(crypto: TinkStreamingAttachmentCrypto): VaultTrashStateMachine =
        VaultTrashStateMachine(
            dao = dao,
            providerGateway = provider,
            attachmentCrypto = crypto,
            clockMillis = { currentClockMillis },
        )

    private fun buildReconciler(stateMachine: VaultTrashStateMachine): TelephonySyncReconciler =
        TelephonySyncReconciler(
            dao = dao,
            providerGateway = provider,
            stateMachine = stateMachine,
            clockMillis = { currentClockMillis },
        )

    private fun seedBinaryMms(subject: String): Long =
        rawProvider.seedGroupMms(
            subject = subject,
            addresses =
                listOf(
                    MmsAddressEntry(0, "+919800001001", MmsAddressEntry.PDU_HEADER_FROM),
                    MmsAddressEntry(1, "+919800001002", MmsAddressEntry.PDU_HEADER_TO),
                ),
            parts =
                listOf(
                    AospSimulatingTelephonyProvider.SeedPartSpec(
                        seq = 0,
                        contentType = "image/jpeg",
                        fileName = "photo.jpg",
                        binaryBytes = ByteArray(16 * 1024) { (it % 251).toByte() },
                    ),
                ),
        )

    /**
     * Thread-safe wrapper around [AospSimulatingTelephonyProvider] for multi-threaded concurrency tests.
     */
    private class SynchronizedTelephonyProviderGateway(
        private val delegate: AospSimulatingTelephonyProvider,
    ) : TelephonyProviderGateway {
        private val lock = Any()

        override fun listAllSmsEnvelopes(): List<SmsEnvelope> = synchronized(lock) { delegate.listAllSmsEnvelopes() }

        override fun listAllMmsRecords(): List<ProviderMmsRecord> = synchronized(lock) { delegate.listAllMmsRecords() }

        override fun readSmsEnvelope(providerSmsId: Long): SmsEnvelope? = synchronized(lock) { delegate.readSmsEnvelope(providerSmsId) }

        override fun readSmsEnvelopesByIds(providerSmsIds: Collection<Long>): List<SmsEnvelope> =
            synchronized(lock) { delegate.readSmsEnvelopesByIds(providerSmsIds) }

        override fun readMmsRecord(providerPduId: Long): ProviderMmsRecord? = synchronized(lock) { delegate.readMmsRecord(providerPduId) }

        override fun readMmsRecordsByIds(providerPduIds: Collection<Long>): List<ProviderMmsRecord> =
            synchronized(lock) { delegate.readMmsRecordsByIds(providerPduIds) }

        override fun openMmsPartInputStream(partId: Long): InputStream = synchronized(lock) { delegate.openMmsPartInputStream(partId) }

        override fun deleteSms(providerSmsId: Long): Boolean = synchronized(lock) { delegate.deleteSms(providerSmsId) }

        override fun deleteMms(providerPduId: Long): Boolean = synchronized(lock) { delegate.deleteMms(providerPduId) }

        override fun deleteSmsBatch(providerSmsIds: Collection<Long>): Int = synchronized(lock) { delegate.deleteSmsBatch(providerSmsIds) }

        override fun deleteMmsBatch(providerPduIds: Collection<Long>): Int = synchronized(lock) { delegate.deleteMmsBatch(providerPduIds) }

        override fun insertSms(envelope: SmsEnvelope): InsertedProviderMessage = synchronized(lock) { delegate.insertSms(envelope) }

        override fun insertSmsBatch(envelopes: List<SmsEnvelope>): List<InsertedProviderMessage> =
            synchronized(lock) { delegate.insertSmsBatch(envelopes) }

        override fun insertMms(
            envelope: MmsEnvelope,
            writeBinaryPart: (part: MmsPartEntry, outputStream: OutputStream) -> Unit,
        ): InsertedProviderMessage = synchronized(lock) { delegate.insertMms(envelope, writeBinaryPart) }

        override fun canonicalUri(
            protocol: MessageProtocol,
            providerId: Long,
        ): String = delegate.canonicalUri(protocol, providerId)
    }
}
