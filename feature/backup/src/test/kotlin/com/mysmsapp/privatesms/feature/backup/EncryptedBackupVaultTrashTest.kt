package com.mysmsapp.privatesms.feature.backup

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.model.MmsEnvelope
import com.mysmsapp.privatesms.core.model.MmsPartEntry
import com.mysmsapp.privatesms.core.model.MmsPduHeader
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.InsertedProviderMessage
import com.mysmsapp.privatesms.core.telephony.ProviderMmsPartDescriptor
import com.mysmsapp.privatesms.core.telephony.ProviderMmsRecord
import com.mysmsapp.privatesms.core.telephony.TelephonyProviderGateway
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EncryptedBackupVaultTrashTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var sourceDb: PrivateSmsDatabase
    private lateinit var targetDb: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        sourceDb =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        targetDb =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }

    @After
    fun tearDown() {
        sourceDb.close()
        targetDb.close()
    }

    @Test
    fun safAndDriveEncryptedBackups_includeVaultAndTrashEnvelopesAndMediaWithoutLeakingToProviderOnRestore() =
        runTest {
            val sourceProvider = InMemoryBackupTestProvider()
            val sourceCrypto =
                TinkStreamingAttachmentCrypto(
                    tempFolder.newFolder("source_files"),
                    EphemeralAesGcmKeyWrapper(),
                )
            val sourceStateMachine =
                VaultTrashStateMachine(
                    dao = sourceDb.vaultTrashDao(),
                    providerGateway = sourceProvider,
                    attachmentCrypto = sourceCrypto,
                )
            val sourceReconciler =
                TelephonySyncReconciler(
                    dao = sourceDb.vaultTrashDao(),
                    providerGateway = sourceProvider,
                    stateMachine = sourceStateMachine,
                )

            val inboxSmsId = sourceProvider.addSms("+919810000001", "Visible flight itinerary PNR AB12CD")
            val vaultPhotoBytes = ByteArray(24 * 1024) { i -> ((i * 19 + 5) and 0xFF).toByte() }
            val vaultMmsId =
                sourceProvider.addGroupMms(
                    subject = "Private Passport Scan",
                    addresses =
                        listOf(
                            MmsAddressEntry(0, "+919820000002", MmsAddressEntry.PDU_HEADER_FROM),
                            MmsAddressEntry(1, "+919830000003", MmsAddressEntry.PDU_HEADER_TO),
                        ),
                    textPart = "Encrypted family passport scan",
                    imageBytes = vaultPhotoBytes,
                )
            val trashAttachmentBytes = ByteArray(16 * 1024) { i -> ((i * 7 + 99) and 0xFF).toByte() }
            val trashMmsId =
                sourceProvider.addGroupMms(
                    subject = "Clinic Lab Report",
                    addresses =
                        listOf(
                            MmsAddressEntry(0, "+919840000004", MmsAddressEntry.PDU_HEADER_FROM),
                        ),
                    textPart = "Trashed medical report",
                    imageBytes = trashAttachmentBytes,
                )

            sourceReconciler.reconcileWithProvider()
            val vaultMeta = sourceDb.vaultTrashDao().findByProviderMessage(MessageProtocol.MMS, vaultMmsId)!!
            val trashMeta = sourceDb.vaultTrashDao().findByProviderMessage(MessageProtocol.MMS, trashMmsId)!!

            sourceStateMachine.lockToVault(listOf(vaultMeta.messageMetaId))
            sourceStateMachine.moveToTrash(listOf(trashMeta.messageMetaId))
            assertEquals(1, sourceProvider.smsMap.size)
            assertEquals(0, sourceProvider.mmsMap.size)

            val fakeDrive = InMemoryDriveTransport()
            val sourceBackupService =
                EncryptedBackupService(
                    dao = sourceDb.vaultTrashDao(),
                    providerGateway = sourceProvider,
                    attachmentCrypto = sourceCrypto,
                    driveTransport = fakeDrive,
                    pbkdf2Iterations = 20_000, // Fast enough for unit tests while >10k guard
                )

            val passphrase = "Correct-Horse-Battery-Staple-99!".toCharArray()

            // 1. Test SAF encrypted stream backup + Drive appDataFolder backup
            val safOut = ByteArrayOutputStream()
            val safSummary = sourceBackupService.createBackupToStream(safOut, passphrase)
            assertEquals(3, safSummary.totalMessagesBackedUp)
            assertEquals(1, safSummary.vaultMessagesBackedUp)
            assertEquals(1, safSummary.trashMessagesBackedUp)
            assertEquals(2, safSummary.encryptedAttachmentsBackedUp)

            val rawCiphertextString = safOut.toByteArray().decodeToString()
            assertFalse(rawCiphertextString.contains("Passport Scan"))
            assertFalse(rawCiphertextString.contains("Clinic Lab Report"))
            assertFalse(rawCiphertextString.contains("AB12CD"))

            val (driveFileId, driveSummary) =
                sourceBackupService.createDriveBackup(
                    fileName = "backup_2026.psms",
                    passphrase = passphrase,
                    bearerAccessToken = "test-drive-appdata-token",
                )
            assertEquals(3, driveSummary.totalMessagesBackedUp)

            // 2. Wrong passphrase must fail before touching target DB
            val targetProvider = InMemoryBackupTestProvider()
            val targetCrypto =
                TinkStreamingAttachmentCrypto(
                    tempFolder.newFolder("target_device_files"),
                    EphemeralAesGcmKeyWrapper(), // Brand-new keyset simulating a second phone!
                )
            val targetBackupService =
                EncryptedBackupService(
                    dao = targetDb.vaultTrashDao(),
                    providerGateway = targetProvider,
                    attachmentCrypto = targetCrypto,
                    driveTransport = fakeDrive,
                    pbkdf2Iterations = 20_000,
                )

            try {
                targetBackupService.restoreBackupFromStream(
                    ByteArrayInputStream(safOut.toByteArray()),
                    "Wrong-Passphrase-12345".toCharArray(),
                )
                fail("Expected IOException when restoring with wrong passphrase")
            } catch (_: IOException) {
                // Expected
            }

            // 3. Restore Drive backup onto the second phone
            val restoreSummary =
                targetBackupService.restoreDriveBackup(
                    fileId = driveFileId,
                    passphrase = passphrase,
                    bearerAccessToken = "test-drive-appdata-token",
                )
            assertEquals(1, restoreSummary.restoredProviderBackedCount)
            assertEquals(1, restoreSummary.restoredVaultOwnedCount)
            assertEquals(1, restoreSummary.restoredTrashOwnedCount)
            assertEquals(2, restoreSummary.restoredAttachmentsCount)

            // CRITICAL: Only the 1 PROVIDER_BACKED SMS is in target TelephonyProvider;
            // VAULT_OWNED and TRASH_OWNED MMS remain strictly encrypted in SQLCipher + Tink!
            assertEquals(1, targetProvider.smsMap.size)
            assertEquals(0, targetProvider.mmsMap.size)
            assertEquals(2, targetCrypto.listStoredCiphertextFiles().size)

            // Duplicate restore is idempotent (skips all 3 duplicates)
            val secondRestore =
                targetBackupService.restoreBackupFromStream(
                    ByteArrayInputStream(safOut.toByteArray()),
                    passphrase,
                )
            assertEquals(3, secondRestore.skippedDuplicateCount)

            // Unvaulting the restored VAULT_OWNED Group MMS on the new phone recovers identical media bytes!
            val targetStateMachine =
                VaultTrashStateMachine(
                    dao = targetDb.vaultTrashDao(),
                    providerGateway = targetProvider,
                    attachmentCrypto = targetCrypto,
                )
            val restoredVaultItem =
                targetDb
                    .vaultTrashDao()
                    .getMessagesByState(MessageStorageState.VAULT_OWNED)
                    .single()
            targetStateMachine.unvaultToInbox(listOf(restoredVaultItem.messageMetaId))

            assertEquals(1, targetProvider.mmsMap.size)
            val unvaultedPduId = targetProvider.mmsMap.keys.single()
            val restoredPartId =
                targetProvider.mmsMap
                    .getValue(unvaultedPduId)
                    .parts
                    .last()
                    .partId
            assertArrayEquals(vaultPhotoBytes, targetProvider.partBytes.getValue(restoredPartId))
        }
}

private class InMemoryDriveTransport : DriveAppDataTransport {
    private val blobs = mutableMapOf<String, ByteArray>()

    override fun uploadBackupBlob(
        fileName: String,
        ciphertext: ByteArray,
        bearerAccessToken: String,
    ): String {
        val id = "drive_appdata_${blobs.size + 1}_$fileName"
        blobs[id] = ciphertext.copyOf()
        return id
    }

    override fun downloadBackupBlob(
        fileId: String,
        bearerAccessToken: String,
    ): ByteArray = blobs[fileId]?.copyOf() ?: throw IOException("Drive file $fileId not found")
}

private class InMemoryBackupTestProvider : TelephonyProviderGateway {
    private var idSeq = 100L
    val smsMap = linkedMapOf<Long, SmsEnvelope>()
    val mmsMap = linkedMapOf<Long, ProviderMmsRecord>()
    val partBytes = linkedMapOf<Long, ByteArray>()

    fun addSms(
        address: String,
        body: String,
    ): Long {
        val id = ++idSeq
        smsMap[id] =
            SmsEnvelope(
                originalProviderId = id,
                originalThreadId = id,
                address = address,
                body = body,
                dateMillis = 1_730_100_000_000L + id,
                dateSentMillis = 1_730_100_000_000L + id,
                smsType = 1,
                read = true,
                seen = true,
            )
        return id
    }

    fun addGroupMms(
        subject: String,
        addresses: List<MmsAddressEntry>,
        textPart: String,
        imageBytes: ByteArray,
    ): Long {
        val pduId = ++idSeq
        val textPartId = ++idSeq
        val imgPartId = ++idSeq
        partBytes[imgPartId] = imageBytes
        mmsMap[pduId] =
            ProviderMmsRecord(
                pdu =
                    MmsPduHeader(
                        originalPduId = pduId,
                        originalThreadId = pduId,
                        msgBox = 1,
                        dateSeconds = 1_730_100_000L + pduId,
                        dateSentSeconds = 1_730_100_000L + pduId,
                        read = true,
                        seen = true,
                        messageIdHeader = "<mid-$pduId@test>",
                        subject = subject,
                    ),
                addresses = addresses,
                parts =
                    listOf(
                        ProviderMmsPartDescriptor(
                            partId = textPartId,
                            seqOrder = 0,
                            seq = 0,
                            contentType = "text/plain",
                            textContent = textPart,
                        ),
                        ProviderMmsPartDescriptor(
                            partId = imgPartId,
                            seqOrder = 1,
                            seq = 1,
                            contentType = "image/jpeg",
                            fileName = "scan.jpg",
                            dataPath = "/virtual/part/$imgPartId",
                        ),
                    ),
            )
        return pduId
    }

    override fun readSmsEnvelope(providerSmsId: Long): SmsEnvelope? = smsMap[providerSmsId]

    override fun readMmsRecord(providerPduId: Long): ProviderMmsRecord? = mmsMap[providerPduId]

    override fun openMmsPartInputStream(partId: Long): InputStream =
        ByteArrayInputStream(partBytes[partId] ?: throw IOException("Missing part $partId"))

    override fun listAllSmsEnvelopes(): List<SmsEnvelope> = smsMap.values.toList()

    override fun listAllMmsRecords(): List<ProviderMmsRecord> = mmsMap.values.toList()

    override fun deleteSms(providerSmsId: Long): Boolean = smsMap.remove(providerSmsId) != null

    override fun deleteMms(providerPduId: Long): Boolean {
        val rec = mmsMap.remove(providerPduId) ?: return false
        rec.parts.forEach { partBytes.remove(it.partId) }
        return true
    }

    override fun insertSms(envelope: SmsEnvelope): InsertedProviderMessage {
        val id = ++idSeq
        smsMap[id] = envelope.copy(originalProviderId = id)
        return InsertedProviderMessage(id, envelope.originalThreadId, "content://sms/$id")
    }

    override fun insertMms(
        envelope: MmsEnvelope,
        writeBinaryPart: (MmsPartEntry, OutputStream) -> Unit,
    ): InsertedProviderMessage {
        val pduId = ++idSeq
        val descriptors =
            envelope.parts.map { part ->
                val pid = ++idSeq
                if (part.isBinaryMediaPart) {
                    val out = ByteArrayOutputStream()
                    writeBinaryPart(part, out)
                    partBytes[pid] = out.toByteArray()
                }
                ProviderMmsPartDescriptor(
                    partId = pid,
                    seqOrder = part.seqOrder,
                    seq = part.seq,
                    contentType = part.contentType,
                    fileName = part.fileName,
                    textContent = part.textContent,
                    dataPath = if (part.isBinaryMediaPart) "/virtual/part/$pid" else null,
                )
            }
        mmsMap[pduId] =
            ProviderMmsRecord(
                pdu = envelope.pdu.copy(originalPduId = pduId),
                addresses = envelope.addresses,
                parts = descriptors,
            )
        return InsertedProviderMessage(pduId, envelope.pdu.originalThreadId, "content://mms/$pduId")
    }

    override fun canonicalUri(
        protocol: MessageProtocol,
        providerId: Long,
    ): String = if (protocol == MessageProtocol.SMS) "content://sms/$providerId" else "content://mms/$providerId"
}
