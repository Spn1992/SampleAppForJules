package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.model.VaultTrashTransition
import com.mysmsapp.privatesms.core.security.AttachmentDiskFlushHook
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.listStoredCiphertextFiles
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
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
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VaultTrashStateMachineIntegrationTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var dao: VaultTrashDao
    private lateinit var provider: AospSimulatingTelephonyProvider
    private lateinit var appFilesDir: File
    private lateinit var keyWrapper: EphemeralAesGcmKeyWrapper
    private lateinit var crypto: TinkStreamingAttachmentCrypto
    private lateinit var stateMachine: VaultTrashStateMachine
    private lateinit var reconciler: TelephonySyncReconciler
    private var currentClockMillis: Long = 1_730_000_000_000L

    private val smilXmlLayout =
        """<smil><head><layout><root-layout width="1080" height="1920"/>""" +
            """<region id="Image" top="0" left="0" height="80%" width="100%"/>""" +
            """<region id="Text" top="80%" left="0" height="20%" width="100%"/>""" +
            """</layout></head><body><par dur="5000ms">""" +
            """<img src="xray_scan.jpg" region="Image"/><text src="caption.txt" region="Text"/></par>""" +
            """<par dur="5000ms"><img src="lab_chart.png" region="Image"/></par></body></smil>"""
    private val imageOneBytes = ByteArray(48 * 1024) { idx -> ((idx * 17 + 3) and 0xFF).toByte() }
    private val imageTwoBytes = ByteArray(36 * 1024) { idx -> ((idx * 29 + 11) and 0xFF).toByte() }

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
        dao = database.vaultTrashDao()
        provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("provider_mms_parts"))
        appFilesDir = tempFolder.newFolder("app_private_files")
        keyWrapper = EphemeralAesGcmKeyWrapper()
        crypto = TinkStreamingAttachmentCrypto(appFilesDir, keyWrapper)
        stateMachine =
            VaultTrashStateMachine(
                dao = dao,
                providerGateway = provider,
                attachmentCrypto = crypto,
                clockMillis = { currentClockMillis },
            )
        reconciler =
            TelephonySyncReconciler(
                dao = dao,
                providerGateway = provider,
                stateMachine = stateMachine,
                clockMillis = { currentClockMillis },
            )
    }

    @After
    fun tearDown() {
        TrashPurgeWorker.testCoordinatorOverride = null
        database.close()
    }

    @Test
    fun allEightVaultAndRecycleBinTransitions_preserveFullSmsAndGroupMmsFidelityWithoutProviderLeaks() =
        runTest {
            // Seed 1 SMS + 1 multi-part Group MMS in TelephonyProvider
            val smsProviderId =
                provider.seedSms(
                    address = "+919876543210",
                    body = "Confidential cardiology PIN: 882419 — private family chat",
                )
            val groupAddresses =
                listOf(
                    MmsAddressEntry(0, "+919876543210", MmsAddressEntry.PDU_HEADER_FROM),
                    MmsAddressEntry(1, "+919811122233", MmsAddressEntry.PDU_HEADER_TO),
                    MmsAddressEntry(2, "+919844455566", MmsAddressEntry.PDU_HEADER_TO),
                    MmsAddressEntry(3, "+919899900011", MmsAddressEntry.PDU_HEADER_CC),
                )
            val mmsProviderId =
                provider.seedGroupMms(
                    subject = "Clinic Lab Report",
                    addresses = groupAddresses,
                    parts =
                        listOf(
                            AospSimulatingTelephonyProvider.SeedPartSpec(
                                seq = -1,
                                contentType = "application/smil",
                                fileName = "smil.xml",
                                contentId = "<smil>",
                                textContent = smilXmlLayout,
                            ),
                            AospSimulatingTelephonyProvider.SeedPartSpec(
                                seq = 0,
                                contentType = "text/plain",
                                fileName = "caption.txt",
                                contentId = "<caption.txt>",
                                textContent = "Attached X-ray and lab bloodwork results for family review.",
                            ),
                            AospSimulatingTelephonyProvider.SeedPartSpec(
                                seq = 1,
                                contentType = "image/jpeg",
                                fileName = "xray_scan.jpg",
                                contentId = "<xray_scan.jpg>",
                                binaryBytes = imageOneBytes,
                            ),
                            AospSimulatingTelephonyProvider.SeedPartSpec(
                                seq = 2,
                                contentType = "image/png",
                                fileName = "lab_chart.png",
                                contentId = "<lab_chart.png>",
                                binaryBytes = imageTwoBytes,
                            ),
                        ),
                )

            // Initial import keeps active chats in PROVIDER_BACKED
            val initialSync = reconciler.reconcileWithProvider()
            assertEquals(2, initialSync.importedProviderMessages)

            val smsMeta = dao.findByProviderMessage(MessageProtocol.SMS, smsProviderId)!!
            val mmsMeta = dao.findByProviderMessage(MessageProtocol.MMS, mmsProviderId)!!
            assertEquals(MessageStorageState.PROVIDER_BACKED, smsMeta.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, mmsMeta.storageState)

            // --- Transition 1: PROVIDER_BACKED -> VAULT_OWNED (SMS + Group MMS) ---
            stateMachine.lockToVault(listOf(smsMeta.messageMetaId, mmsMeta.messageMetaId))

            // Zero cleartext rows or attachment files remain in TelephonyProvider!
            assertEquals(0, provider.currentSmsCount())
            assertEquals(0, provider.currentMmsPduCount())
            assertEquals(0, provider.currentMmsAddrTotalCount())
            assertEquals(0, provider.currentMmsPartTotalCount())
            assertTrue(provider.currentProviderMediaFilesOnDisk().isEmpty())
            assertEquals(2, listStoredCiphertextFiles(appFilesDir).size)

            val vaultedSms = dao.getMessageMetaById(smsMeta.messageMetaId)!!
            val vaultedMms = dao.getMessageMetaById(mmsMeta.messageMetaId)!!
            assertEquals(MessageStorageState.VAULT_OWNED, vaultedSms.storageState)
            assertEquals(MessageStorageState.VAULT_OWNED, vaultedMms.storageState)
            assertNull(vaultedSms.providerMessageId)
            assertNull(vaultedMms.providerMessageId)
            assertNotNull(dao.getTombstoneForMessage(smsMeta.messageMetaId))
            assertNotNull(dao.getTombstoneForMessage(mmsMeta.messageMetaId))

            // --- Transition 2: VAULT_OWNED -> PROVIDER_BACKED (Unvault Group MMS & SMS) ---
            stateMachine.unvaultToInbox(listOf(smsMeta.messageMetaId, mmsMeta.messageMetaId))

            assertEquals(1, provider.currentSmsCount())
            assertEquals(1, provider.currentMmsPduCount())
            assertEquals(4, provider.currentMmsAddrTotalCount())
            assertEquals(4, provider.currentMmsPartTotalCount())
            assertEquals(2, provider.currentProviderMediaFilesOnDisk().size)
            assertTrue(listStoredCiphertextFiles(appFilesDir).isEmpty())

            val unvaultedMmsMeta = dao.getMessageMetaById(mmsMeta.messageMetaId)!!
            assertEquals(MessageStorageState.PROVIDER_BACKED, unvaultedMmsMeta.storageState)
            val restoredMms = provider.readMmsRecord(unvaultedMmsMeta.providerMessageId!!)!!
            assertEquals("Clinic Lab Report", restoredMms.pdu.subject)
            assertEquals(groupAddresses, restoredMms.addresses)
            assertEquals(smilXmlLayout, restoredMms.parts[0].textContent)
            assertEquals(
                "Attached X-ray and lab bloodwork results for family review.",
                restoredMms.parts[1].textContent,
            )
            assertArrayEquals(imageOneBytes, provider.readPartBytes(restoredMms.parts[2].partId))
            assertArrayEquals(imageTwoBytes, provider.readPartBytes(restoredMms.parts[3].partId))

            // --- Transition 3: PROVIDER_BACKED -> TRASH_OWNED (Move SMS & Group MMS to Recycle Bin) ---
            stateMachine.moveToTrash(listOf(smsMeta.messageMetaId, mmsMeta.messageMetaId))
            assertEquals(0, provider.currentSmsCount())
            assertEquals(0, provider.currentMmsPduCount())
            assertEquals(0, provider.currentMmsAddrTotalCount())
            assertEquals(0, provider.currentMmsPartTotalCount())
            assertTrue(provider.currentProviderMediaFilesOnDisk().isEmpty())
            assertEquals(2, listStoredCiphertextFiles(appFilesDir).size)

            val trashedMms = dao.getMessageMetaById(mmsMeta.messageMetaId)!!
            assertEquals(MessageStorageState.TRASH_OWNED, trashedMms.storageState)
            assertEquals(
                currentClockMillis + VaultTrashTransition.RECYCLE_BIN_RETENTION_MILLIS,
                trashedMms.purgeEligibleAtMillis,
            )

            // --- Transition 4: TRASH_OWNED -> PROVIDER_BACKED (Restore Group MMS & SMS to Inbox) ---
            stateMachine.restoreFromTrash(listOf(smsMeta.messageMetaId, mmsMeta.messageMetaId))
            assertEquals(1, provider.currentSmsCount())
            assertEquals(1, provider.currentMmsPduCount())
            assertTrue(listStoredCiphertextFiles(appFilesDir).isEmpty())

            val restoredAfterTrashMms =
                provider.readMmsRecord(
                    dao.getMessageMetaById(mmsMeta.messageMetaId)!!.providerMessageId!!,
                )!!
            assertEquals(groupAddresses, restoredAfterTrashMms.addresses)
            assertArrayEquals(imageOneBytes, provider.readPartBytes(restoredAfterTrashMms.parts[2].partId))
            assertArrayEquals(imageTwoBytes, provider.readPartBytes(restoredAfterTrashMms.parts[3].partId))

            // --- Transitions 5 & 6: VAULT_OWNED <-> TRASH_OWNED without touching TelephonyProvider ---
            stateMachine.lockToVault(listOf(smsMeta.messageMetaId, mmsMeta.messageMetaId))
            val interactionsBeforeInternalMoves = provider.totalInteractionsCount

            // Transition 5: VAULT_OWNED -> TRASH_OWNED
            stateMachine.moveToTrash(listOf(mmsMeta.messageMetaId))
            val mmsInBinFromVault = dao.getMessageMetaById(mmsMeta.messageMetaId)!!
            assertEquals(MessageStorageState.TRASH_OWNED, mmsInBinFromVault.storageState)
            assertEquals(MessageStorageState.VAULT_OWNED, mmsInBinFromVault.originBeforeTrash)
            assertEquals(interactionsBeforeInternalMoves, provider.totalInteractionsCount)

            // Transition 6: TRASH_OWNED -> VAULT_OWNED (restores back to Private Vault)
            stateMachine.restoreFromTrash(listOf(mmsMeta.messageMetaId))
            val mmsRestoredToVault = dao.getMessageMetaById(mmsMeta.messageMetaId)!!
            assertEquals(MessageStorageState.VAULT_OWNED, mmsRestoredToVault.storageState)
            assertEquals(interactionsBeforeInternalMoves, provider.totalInteractionsCount)
            assertEquals(2, listStoredCiphertextFiles(appFilesDir).size)

            // --- Transition 7: TRASH_OWNED -> PURGED after 30 days via WorkManager ---
            stateMachine.moveToTrash(listOf(mmsMeta.messageMetaId))
            val interactionsBeforeWorkerPurge = provider.totalInteractionsCount

            // Advance 29 days -> not yet expired
            currentClockMillis += 29L * 24L * 60L * 60L * 1000L
            TrashPurgeWorker.testCoordinatorOverride =
                VaultTrashStateMachine(
                    dao = dao,
                    providerGateway = NoOpReadOnlyProviderGuardGateway(),
                    attachmentCrypto = crypto,
                    clockMillis = { currentClockMillis },
                )
            val workerEarly = TestListenableWorkerBuilder<TrashPurgeWorker>(context).build()
            assertEquals(ListenableWorker.Result.success(), workerEarly.doWork())
            assertNotNull(dao.getMessageMetaById(mmsMeta.messageMetaId))
            assertEquals(2, listStoredCiphertextFiles(appFilesDir).size)

            // Advance past 30 days -> expired TRASH_OWNED item + Tink ciphertext files are purged!
            currentClockMillis += 2L * 24L * 60L * 60L * 1000L
            val workerExpired = TestListenableWorkerBuilder<TrashPurgeWorker>(context).build()
            assertEquals(ListenableWorker.Result.success(), workerExpired.doWork())

            assertNull(dao.getMessageMetaById(mmsMeta.messageMetaId))
            assertTrue("Tink ciphertext files must be unlinked after 30-day purge", listStoredCiphertextFiles(appFilesDir).isEmpty())
            assertEquals(
                "30-day WorkManager purge must NEVER touch TelephonyProvider",
                interactionsBeforeWorkerPurge,
                provider.totalInteractionsCount,
            )
            // Vaulted SMS is still safe in VAULT_OWNED!
            assertEquals(MessageStorageState.VAULT_OWNED, dao.getMessageMetaById(smsMeta.messageMetaId)!!.storageState)

            // --- Transition 8: VAULT_OWNED -> PURGED ---
            val interactionsBeforeVaultPurge = provider.totalInteractionsCount
            val purgedVaultCount = stateMachine.purgeVaultMessagesPermanently(listOf(smsMeta.messageMetaId))
            assertEquals(1, purgedVaultCount)
            assertNull(dao.getMessageMetaById(smsMeta.messageMetaId))
            assertEquals(interactionsBeforeVaultPurge, provider.totalInteractionsCount)
        }

    @Test
    fun injectingIoFailureDuringAttachmentEncryptionOrDbCommit_leavesOriginalProviderMessageUntouched() =
        runTest {
            val mmsProviderId =
                provider.seedGroupMms(
                    subject = "Critical Insurance Claim",
                    addresses =
                        listOf(
                            MmsAddressEntry(0, "+919900112233", MmsAddressEntry.PDU_HEADER_FROM),
                            MmsAddressEntry(1, "+919988776655", MmsAddressEntry.PDU_HEADER_TO),
                        ),
                    parts =
                        listOf(
                            AospSimulatingTelephonyProvider.SeedPartSpec(
                                seq = 0,
                                contentType = "image/jpeg",
                                fileName = "page1.jpg",
                                binaryBytes = imageOneBytes,
                            ),
                            AospSimulatingTelephonyProvider.SeedPartSpec(
                                seq = 1,
                                contentType = "image/png",
                                fileName = "page2.png",
                                binaryBytes = imageTwoBytes,
                            ),
                        ),
                )
            reconciler.reconcileWithProvider()
            val mmsMeta = dao.findByProviderMessage(MessageProtocol.MMS, mmsProviderId)!!

            // Inject disk flush IOException specifically on the 2nd attachment!
            var flushCount = 0
            val faultyCrypto =
                TinkStreamingAttachmentCrypto(
                    appFilesDir = appFilesDir,
                    keyWrapper = keyWrapper,
                    diskFlushHook =
                        AttachmentDiskFlushHook { out, fd, _ ->
                            flushCount += 1
                            if (flushCount == 2) {
                                throw IOException("Injected disk I/O error while flushing 2nd attachment")
                            }
                            out.flush()
                            fd.sync()
                        },
                )
            val machineWithFaultyDisk =
                VaultTrashStateMachine(
                    dao = dao,
                    providerGateway = provider,
                    attachmentCrypto = faultyCrypto,
                    clockMillis = { currentClockMillis },
                )

            try {
                machineWithFaultyDisk.lockToVault(listOf(mmsMeta.messageMetaId))
                fail("Expected VaultTrashTransitionException on attachment disk flush failure")
            } catch (_: VaultTrashTransitionException) {
                // Expected
            }

            // Acceptance Criterion 2: Original message & media in TelephonyProvider are 100% untouched!
            assertEquals(1, provider.currentMmsPduCount())
            assertEquals(2, provider.currentMmsAddrTotalCount())
            assertEquals(2, provider.currentMmsPartTotalCount())
            val survivingRecord = provider.readMmsRecord(mmsProviderId)!!
            assertArrayEquals(imageOneBytes, provider.readPartBytes(survivingRecord.parts[0].partId))
            assertArrayEquals(imageTwoBytes, provider.readPartBytes(survivingRecord.parts[1].partId))
            assertEquals(MessageStorageState.PROVIDER_BACKED, dao.getMessageMetaById(mmsMeta.messageMetaId)!!.storageState)
            assertNull(dao.getTombstoneForMessage(mmsMeta.messageMetaId))
            assertTrue("Staged 1st attachment ciphertext must be rolled back", listStoredCiphertextFiles(appFilesDir).isEmpty())

            // Now also test SQLCipher transaction failure AFTER all attachments encrypt cleanly
            val machineWithFaultyDb =
                VaultTrashStateMachine(
                    dao = dao,
                    providerGateway = provider,
                    attachmentCrypto = crypto,
                    clockMillis = { currentClockMillis },
                    databaseCommitInterceptor =
                        DatabaseCommitInterceptor { _, _ ->
                            throw IllegalStateException("Injected SQLCipher transaction failure")
                        },
                )
            try {
                machineWithFaultyDb.moveToTrash(listOf(mmsMeta.messageMetaId))
                fail("Expected VaultTrashTransitionException on SQLCipher commit failure")
            } catch (_: VaultTrashTransitionException) {
                // Expected
            }

            assertEquals(1, provider.currentMmsPduCount())
            assertEquals(2, provider.currentProviderMediaFilesOnDisk().size)
            assertEquals(MessageStorageState.PROVIDER_BACKED, dao.getMessageMetaById(mmsMeta.messageMetaId)!!.storageState)
            assertTrue(listStoredCiphertextFiles(appFilesDir).isEmpty())
        }

    @Test
    fun periodicReconciliation_preservesAllVaultAndTrashRecords() =
        runTest {
            val observedChanges = mutableListOf<String>()
            provider.addChangeListener { uri ->
                observedChanges += uri.toString()
            }

            val vaultSmsId = provider.seedSms("+919800000001", "Private legal discussion")
            val trashSmsId = provider.seedSms("+919800000002", "Old promo code")
            val activeSmsId = provider.seedSms("+919800000003", "Dinner at 8pm")
            val externallyDeletedSmsId = provider.seedSms("+919800000004", "Deleted in another app")

            reconciler.reconcileWithProvider()

            val vaultMetaId = dao.findByProviderMessage(MessageProtocol.SMS, vaultSmsId)!!.messageMetaId
            val trashMetaId = dao.findByProviderMessage(MessageProtocol.SMS, trashSmsId)!!.messageMetaId
            val activeMetaId = dao.findByProviderMessage(MessageProtocol.SMS, activeSmsId)!!.messageMetaId
            val externalMetaId = dao.findByProviderMessage(MessageProtocol.SMS, externallyDeletedSmsId)!!.messageMetaId

            // Lock one to VAULT_OWNED and trash one to TRASH_OWNED
            stateMachine.lockToVault(listOf(vaultMetaId))
            stateMachine.moveToTrash(listOf(trashMetaId))

            // Simulate external deletion of the 4th PROVIDER_BACKED message while another app had access
            provider.deleteSms(externallyDeletedSmsId)

            // Run multiple periodic sync reconciliation passes
            val syncReport1 = reconciler.reconcileWithProvider()
            val syncReport2 = reconciler.reconcileWithProvider()

            assertTrue(observedChanges.size >= 3)
            assertEquals(1, syncReport1.preservedVaultMessages)
            assertEquals(1, syncReport1.preservedTrashMessages)
            assertEquals(1, syncReport2.preservedVaultMessages)
            assertEquals(1, syncReport2.preservedTrashMessages)

            // VAULT_OWNED, TRASH_OWNED, and remaining PROVIDER_BACKED survive; externally deleted PROVIDER_BACKED is pruned
            assertEquals(MessageStorageState.VAULT_OWNED, dao.getMessageMetaById(vaultMetaId)?.storageState)
            assertEquals(MessageStorageState.TRASH_OWNED, dao.getMessageMetaById(trashMetaId)?.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, dao.getMessageMetaById(activeMetaId)?.storageState)
            assertNull(dao.getMessageMetaById(externalMetaId))

            // Incoming SMS to the vaulted sender automatically locks into VAULT_OWNED and leaves 0 cleartext in provider!
            val newIncomingToVaultThreadId = provider.seedSms("+919800000001", "Follow-up confidential note")
            val incomingReport = reconciler.reconcileWithProvider()
            assertEquals(1, incomingReport.autoVaultedIncomingMessages)
            assertNull(provider.readSmsEnvelope(newIncomingToVaultThreadId))
            assertEquals(2, dao.getMessagesByState(MessageStorageState.VAULT_OWNED).size)
        }

    @Test
    fun trashPurgeWorkerFactory_createsWorkerUsingInjectedDatabaseAndPurgesOnlyExpiredTrash() =
        runTest {
            val expiredSmsId = provider.seedSms("+919800000099", "Expired trash item")
            val activeSmsId = provider.seedSms("+919800000098", "Active inbox item")
            reconciler.reconcileWithProvider()

            val expiredMetaId = dao.findByProviderMessage(MessageProtocol.SMS, expiredSmsId)!!.messageMetaId
            val activeMetaId = dao.findByProviderMessage(MessageProtocol.SMS, activeSmsId)!!.messageMetaId

            // Move one item to Trash, then advance the purge deadline past "now"
            stateMachine.moveToTrash(listOf(expiredMetaId))
            val trashedRow = dao.getMessageMetaById(expiredMetaId)!!
            dao.updateMessageMeta(
                trashedRow.copy(purgeEligibleAtMillis = System.currentTimeMillis() - 60_000L),
            )

            val workerFactory =
                TrashPurgeWorkerFactory(
                    database = dagger.Lazy { database },
                    attachmentCrypto = dagger.Lazy { crypto },
                )
            val worker =
                TestListenableWorkerBuilder<TrashPurgeWorker>(context)
                    .setWorkerFactory(workerFactory)
                    .build()

            val result = worker.doWork()
            assertEquals(ListenableWorker.Result.success(), result)
            assertNull(
                "Expired TRASH_OWNED row must be purged by TrashPurgeWorker",
                dao.getMessageMetaById(expiredMetaId),
            )
            assertEquals(
                "Active PROVIDER_BACKED row must remain intact",
                MessageStorageState.PROVIDER_BACKED,
                dao.getMessageMetaById(activeMetaId)?.storageState,
            )
            assertNotNull(
                "TrashPurgeWorker must use NoOpReadOnlyProviderGuardGateway and never touch TelephonyProvider",
                provider.readSmsEnvelope(activeSmsId),
            )
            assertTrue(
                "Singleton PrivateSmsDatabase must remain open after TrashPurgeWorker finishes",
                database.isOpen,
            )
        }

    @Test
    fun restoreFromTrash_rejectsVaultOriginCleartextUnlessAuthorized_andInventoryMasksLockedVaultTrash() =
        runTest {
            val vaultSmsId = provider.seedSms("+919800001111", "Secret Vault statement")
            val inboxSmsId = provider.seedSms("+919800002222", "Parcel delivery update")
            reconciler.reconcileWithProvider()

            val vaultMetaId = dao.findByProviderMessage(MessageProtocol.SMS, vaultSmsId)!!.messageMetaId
            val inboxMetaId = dao.findByProviderMessage(MessageProtocol.SMS, inboxSmsId)!!.messageMetaId

            // Lock first message into Vault, then trash it so originBeforeTrash == VAULT_OWNED
            stateMachine.lockToVault(listOf(vaultMetaId))
            currentClockMillis += 1_000L
            stateMachine.moveToTrash(listOf(vaultMetaId))

            // When only Vault-originated trash exists and Vault is locked, counts, lead title, and hiddenThreads must mask it
            val lockedOnlyVaultInventory = stateMachine.observeInventory(flowOf(true)).first()
            assertEquals(0, lockedOnlyVaultInventory.recycleBinMessageCount)
            assertNull(
                "recycleBinLeadItemTitle must not leak Vault sender when locked",
                lockedOnlyVaultInventory.recycleBinLeadItemTitle,
            )
            assertTrue(
                "Vault-origin trash must be excluded from hiddenThreads while locked",
                lockedOnlyVaultInventory.hiddenThreads.isEmpty(),
            )

            // Trash the Inbox message earlier so Vault trash is more recent, then verify locked inventory skips Vault trash
            currentClockMillis -= 500L
            stateMachine.moveToTrash(listOf(inboxMetaId))
            val lockedMixedInventory = stateMachine.observeInventory(flowOf(true)).first()
            assertEquals(1, lockedMixedInventory.recycleBinMessageCount)
            assertEquals("+919800002222", lockedMixedInventory.recycleBinLeadItemTitle)
            assertEquals(1, lockedMixedInventory.hiddenThreads.size)
            val lockedInboxTrashSummary = lockedMixedInventory.hiddenThreads.single()
            assertTrue(lockedInboxTrashSummary.messageIds.contains(inboxMetaId))
            assertTrue(!lockedInboxTrashSummary.hasVaultOrigin)

            // When unlocked, both Vault-origin and Inbox trash are visible
            val unlockedMixedInventory = stateMachine.observeInventory(flowOf(false)).first()
            assertEquals(2, unlockedMixedInventory.recycleBinMessageCount)
            val vaultTrashSummary = unlockedMixedInventory.hiddenThreads.first { it.messageIds.contains(vaultMetaId) }
            val inboxTrashSummary = unlockedMixedInventory.hiddenThreads.first { it.messageIds.contains(inboxMetaId) }
            assertTrue(vaultTrashSummary.hasVaultOrigin)
            assertTrue(!inboxTrashSummary.hasVaultOrigin)

            // Default restoreFromTrash to PROVIDER_BACKED for Vault-originated trash MUST be rejected
            try {
                stateMachine.restoreFromTrash(
                    messageMetaIds = listOf(vaultMetaId),
                    destinationOverride = MessageStorageState.PROVIDER_BACKED,
                )
                fail(
                    "Expected VaultTrashTransitionException when restoring Vault-originated trash " +
                        "to cleartext without allowVaultToCleartext",
                )
            } catch (_: VaultTrashTransitionException) {
                // Expected
            }
            assertEquals(0, provider.currentSmsCount())
            assertEquals(MessageStorageState.TRASH_OWNED, dao.getMessageMetaById(vaultMetaId)!!.storageState)

            // Explicit allowVaultToCleartext = true permits authorized restoration
            stateMachine.restoreFromTrash(
                messageMetaIds = listOf(vaultMetaId),
                destinationOverride = MessageStorageState.PROVIDER_BACKED,
                allowVaultToCleartext = true,
            )
            assertEquals(1, provider.currentSmsCount())
            assertEquals(MessageStorageState.PROVIDER_BACKED, dao.getMessageMetaById(vaultMetaId)!!.storageState)
        }
}
