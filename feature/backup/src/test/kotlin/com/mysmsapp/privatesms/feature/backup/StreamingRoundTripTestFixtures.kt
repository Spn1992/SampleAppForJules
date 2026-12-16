package com.mysmsapp.privatesms.feature.backup

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.Telephony
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.subtle.AesGcmJce
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.ArchivedMmsAddrEntity
import com.mysmsapp.privatesms.core.database.ArchivedMmsPartEntity
import com.mysmsapp.privatesms.core.database.ArchivedMmsPduEntity
import com.mysmsapp.privatesms.core.database.ArchivedSmsEnvelopeEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SuppressionTombstoneEntity
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.model.MmsEnvelope
import com.mysmsapp.privatesms.core.model.MmsPartEntry
import com.mysmsapp.privatesms.core.model.MmsPduHeader
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import com.mysmsapp.privatesms.core.security.BackupKeyDerivation
import com.mysmsapp.privatesms.core.security.KdfAlgorithm
import com.mysmsapp.privatesms.core.security.KdfSpec
import com.mysmsapp.privatesms.core.security.MasterKeyWrapper
import com.mysmsapp.privatesms.core.security.PsmsbakArchiveCodec
import com.mysmsapp.privatesms.core.security.PsmsbakHeader
import com.mysmsapp.privatesms.core.security.Slot1KdfAlgorithm
import com.mysmsapp.privatesms.core.security.Slot1KdfSpec
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.CloseableSequence
import com.mysmsapp.privatesms.core.telephony.InsertedProviderMessage
import com.mysmsapp.privatesms.core.telephony.ProviderMmsPartDescriptor
import com.mysmsapp.privatesms.core.telephony.ProviderMmsRecord
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyProviderGateway
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.atomic.AtomicLong

internal data class SeedMmsSpec(
    val dateSeconds: Long,
    val sender: String,
    val text: String,
    val fileName: String,
    val contentType: String,
    val binaryBytes: ByteArray,
)

internal data class SeededVaultTrashFixture(
    val trashedAt: Long,
    val purgeAt: Long,
    val vaultMmsBytes: ByteArray,
)

internal class RoundTripTestDispatcherProvider(
    private val dispatcher: CoroutineDispatcher,
) : DispatcherProvider {
    override val main: CoroutineDispatcher = dispatcher
    override val io: CoroutineDispatcher = dispatcher
    override val default: CoroutineDispatcher = dispatcher
}

internal object AlwaysDefaultSmsRoleController : SmsRoleController {
    override val packageName: String = "com.mysmsapp.privatesms"
    override val sdkInt: Int = 34

    override fun isSmsRoleAvailable(): Boolean = true

    override fun isSmsRoleHeld(): Boolean = true

    override fun isNotificationsPermissionGranted(): Boolean = true

    override fun createRequestSmsRoleIntent(): Intent = Intent()

    override fun createAppInfoSettingsIntent(): Intent = Intent()
}

internal class PassThroughMasterKeyWrapper : MasterKeyWrapper {
    override fun wrap(
        plaintextKey: ByteArray,
        associatedData: ByteArray,
    ): ByteArray = plaintextKey.copyOf()

    override fun unwrap(
        wrappedBlob: ByteArray,
        associatedData: ByteArray,
    ): ByteArray = wrappedBlob.copyOf()
}

internal open class FakeTelephonyProviderGateway : TelephonyProviderGateway {
    private val nextId = AtomicLong(1000L)
    private val seededMms = mutableListOf<ProviderMmsRecord>()
    private val partStreams = LinkedHashMap<Long, ByteArray>()
    val insertedMms = mutableListOf<MmsEnvelope>()
    val writtenBinaryParts = LinkedHashMap<Int, ByteArray>()

    fun seedMms(spec: SeedMmsSpec) {
        val pduId = nextId.incrementAndGet()
        val partId = nextId.incrementAndGet()
        partStreams[partId] = spec.binaryBytes
        seededMms.add(
            ProviderMmsRecord(
                pdu =
                    MmsPduHeader(
                        originalPduId = pduId,
                        originalThreadId = 10L,
                        msgBox = 1,
                        dateSeconds = spec.dateSeconds,
                        dateSentSeconds = spec.dateSeconds,
                        read = true,
                        seen = true,
                        messageIdHeader = "mms-$pduId",
                        subject = "Test Subject",
                    ),
                addresses = listOf(MmsAddressEntry(seqOrder = 0, address = spec.sender, addrType = MmsAddressEntry.PDU_HEADER_FROM)),
                parts =
                    listOf(
                        ProviderMmsPartDescriptor(
                            partId = nextId.incrementAndGet(),
                            seqOrder = 0,
                            seq = 0,
                            contentType = "text/plain",
                            textContent = spec.text,
                        ),
                        ProviderMmsPartDescriptor(
                            partId = partId,
                            seqOrder = 1,
                            seq = 1,
                            contentType = spec.contentType,
                            fileName = spec.fileName,
                            dataPath = "/fake/mms/part_$partId",
                        ),
                    ),
            ),
        )
    }

    fun clear() {
        seededMms.clear()
        partStreams.clear()
        insertedMms.clear()
        writtenBinaryParts.clear()
    }

    override fun readSmsEnvelope(providerSmsId: Long): SmsEnvelope? = null

    override fun readMmsRecord(providerPduId: Long): ProviderMmsRecord? = seededMms.firstOrNull { it.pdu.originalPduId == providerPduId }

    override fun openMmsPartInputStream(partId: Long): InputStream = ByteArrayInputStream(partStreams.getValue(partId))

    override fun listAllSmsEnvelopes(): List<SmsEnvelope> = emptyList()

    override fun listAllMmsRecords(): List<ProviderMmsRecord> = seededMms.toList()

    override fun openMmsRecordStream(): CloseableSequence<ProviderMmsRecord> = CloseableSequence.from(seededMms.toList())

    override fun deleteSms(providerSmsId: Long): Boolean = false

    override fun deleteMms(providerPduId: Long): Boolean = false

    override fun insertSms(envelope: SmsEnvelope): InsertedProviderMessage =
        InsertedProviderMessage(nextId.incrementAndGet(), 1L, "content://sms/1")

    override fun insertMms(
        envelope: MmsEnvelope,
        writeBinaryPart: (MmsPartEntry, OutputStream) -> Unit,
    ): InsertedProviderMessage {
        val id = nextId.incrementAndGet()
        insertedMms.add(envelope)
        val binaryParts = mutableListOf<ProviderMmsPartDescriptor>()
        for (part in envelope.parts) {
            val pId = nextId.incrementAndGet()
            if (part.isBinaryMediaPart) {
                val out = ByteArrayOutputStream()
                writeBinaryPart(part, out)
                val bytes = out.toByteArray()
                writtenBinaryParts[part.seqOrder] = bytes
                partStreams[pId] = bytes
                binaryParts.add(
                    ProviderMmsPartDescriptor(
                        partId = pId,
                        seqOrder = part.seqOrder,
                        seq = part.seq,
                        contentType = part.contentType,
                        fileName = part.fileName,
                        dataPath = "/fake/restored/$pId",
                    ),
                )
            } else {
                binaryParts.add(
                    ProviderMmsPartDescriptor(
                        partId = pId,
                        seqOrder = part.seqOrder,
                        seq = part.seq,
                        contentType = part.contentType,
                        fileName = part.fileName,
                        textContent = part.textContent,
                    ),
                )
            }
        }
        seededMms.add(ProviderMmsRecord(envelope.pdu.copy(originalPduId = id), envelope.addresses, binaryParts))
        return InsertedProviderMessage(id, 10L, "content://mms/$id")
    }

    override fun canonicalUri(
        protocol: MessageProtocol,
        providerId: Long,
    ): String = "content://mms/$providerId"
}

class FakeSmsContentProvider : ContentProvider() {
    data class Row(
        val id: Long,
        val address: String,
        val body: String,
        val date: Long,
        val type: Int,
    )

    private val nextId = AtomicLong(1L)
    val rows = mutableListOf<Row>()

    fun insertRow(
        address: String,
        body: String,
        date: Long,
        type: Int,
    ) {
        rows.add(Row(nextId.incrementAndGet(), address, body, date, type))
    }

    fun clear() {
        rows.clear()
    }

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val cols =
            arrayOf(
                Telephony.Sms._ID,
                Telephony.Sms.ADDRESS,
                Telephony.Sms.BODY,
                Telephony.Sms.DATE,
                Telephony.Sms.DATE_SENT,
                Telephony.Sms.TYPE,
                Telephony.Sms.READ,
                Telephony.Sms.SEEN,
                Telephony.Sms.LOCKED,
                Telephony.Sms.SUBSCRIPTION_ID,
            )
        val cursor = MatrixCursor(cols)
        for (r in rows) {
            cursor.addRow(arrayOf<Any?>(r.id, r.address, r.body, r.date, r.date, r.type, 1, 1, 0, 1))
        }
        return cursor
    }

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri {
        val id = nextId.incrementAndGet()
        rows.add(
            Row(
                id = id,
                address = values?.getAsString(Telephony.Sms.ADDRESS).orEmpty(),
                body = values?.getAsString(Telephony.Sms.BODY).orEmpty(),
                date = values?.getAsLong(Telephony.Sms.DATE) ?: 0L,
                type = values?.getAsInteger(Telephony.Sms.TYPE) ?: Telephony.Sms.MESSAGE_TYPE_INBOX,
            ),
        )
        return ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, id)
    }

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    override fun getType(uri: Uri): String = "vnd.android.cursor.dir/sms"
}

internal suspend fun seedVaultAndTrashFixtures(
    database: PrivateSmsDatabase,
    attachmentCrypto: TinkStreamingAttachmentCrypto,
): SeededVaultTrashFixture {
    val dao = database.vaultTrashDao()
    val vaultSmsMetaId = seedVaultSms(dao)
    val trashedAt = 1_765_000_030_000L
    val purgeAt = trashedAt + 30L * 24L * 60L * 60L * 1000L
    seedTrashSms(dao, trashedAt, purgeAt)
    val vaultMmsBytes = ByteArray(96 * 1024) { (it * 13 + 5).toByte() }
    val vaultMmsMetaId = seedVaultMms(dao, attachmentCrypto, vaultMmsBytes)
    dao.upsertVaultedThread(
        VaultedThreadEntity(threadId = 42L, normalizedAddressKey = "+919800000003", lockedAtMillis = 1_765_000_020_000L),
    )
    dao.upsertSuppressionTombstone(
        SuppressionTombstoneEntity(
            messageMetaId = vaultSmsMetaId,
            protocol = MessageProtocol.SMS,
            suppressedProviderId = 101L,
            suppressedProviderUri = "content://sms/101",
            envelopeFingerprint = "fp-vault-sms-101",
            ownershipState = MessageStorageState.VAULT_OWNED,
            createdAtMillis = 1_765_000_020_000L,
        ),
    )
    dao.upsertSuppressionTombstone(
        SuppressionTombstoneEntity(
            messageMetaId = vaultMmsMetaId,
            protocol = MessageProtocol.MMS,
            suppressedProviderId = 201L,
            suppressedProviderUri = "content://mms/201",
            envelopeFingerprint = "fp-vault-mms-201",
            ownershipState = MessageStorageState.VAULT_OWNED,
            createdAtMillis = 1_765_000_040_000L,
        ),
    )
    return SeededVaultTrashFixture(trashedAt = trashedAt, purgeAt = purgeAt, vaultMmsBytes = vaultMmsBytes)
}

private suspend fun seedVaultSms(dao: com.mysmsapp.privatesms.core.database.VaultTrashDao): Long =
    dao.insertRestoredVaultTrashSms(
        meta =
            MessageMetaEntity(
                threadId = 42L,
                address = "+919800000003",
                protocol = MessageProtocol.SMS,
                providerMessageId = null,
                storageState = MessageStorageState.VAULT_OWNED,
                timestampMillis = 1_765_000_020_000L,
                isRead = true,
                displayTitle = "Vault Contact",
                previewSummary = "Secret vault SMS",
                createdAtMillis = 1_765_000_020_000L,
                updatedAtMillis = 1_765_000_020_000L,
            ),
        smsEnvelope =
            ArchivedSmsEnvelopeEntity(
                messageMetaId = 0L,
                originalProviderId = 101L,
                originalThreadId = 42L,
                address = "+919800000003",
                body = "Secret vault SMS body",
                dateMillis = 1_765_000_020_000L,
                dateSentMillis = 1_765_000_020_000L,
                smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                read = true,
                seen = true,
                status = -1,
                subject = null,
                serviceCenter = null,
                protocolId = null,
                replyPathPresent = false,
                locked = false,
                subId = 1,
                errorCode = 0,
                creator = null,
                person = null,
            ),
    )

private suspend fun seedTrashSms(
    dao: com.mysmsapp.privatesms.core.database.VaultTrashDao,
    trashedAt: Long,
    purgeAt: Long,
): Long =
    dao.insertRestoredVaultTrashSms(
        meta =
            MessageMetaEntity(
                threadId = 43L,
                address = "+919800000004",
                protocol = MessageProtocol.SMS,
                providerMessageId = null,
                storageState = MessageStorageState.TRASH_OWNED,
                originBeforeTrash = MessageStorageState.VAULT_OWNED,
                timestampMillis = 1_765_000_025_000L,
                isRead = true,
                displayTitle = "Trash Contact",
                previewSummary = "Trashed SMS",
                trashedAtMillis = trashedAt,
                purgeEligibleAtMillis = purgeAt,
                createdAtMillis = 1_765_000_025_000L,
                updatedAtMillis = trashedAt,
            ),
        smsEnvelope =
            ArchivedSmsEnvelopeEntity(
                messageMetaId = 0L,
                originalProviderId = 102L,
                originalThreadId = 43L,
                address = "+919800000004",
                body = "Trashed vault SMS body",
                dateMillis = 1_765_000_025_000L,
                dateSentMillis = 1_765_000_025_000L,
                smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                read = true,
                seen = true,
                status = -1,
                subject = null,
                serviceCenter = null,
                protocolId = null,
                replyPathPresent = false,
                locked = false,
                subId = 1,
                errorCode = 0,
                creator = null,
                person = null,
            ),
    )

private suspend fun seedVaultMms(
    dao: com.mysmsapp.privatesms.core.database.VaultTrashDao,
    attachmentCrypto: TinkStreamingAttachmentCrypto,
    vaultMmsBytes: ByteArray,
): Long {
    val encrypted =
        attachmentCrypto.encryptAndVerifyAttachment(
            plaintextSource = ByteArrayInputStream(vaultMmsBytes),
            associatedData = "vault:mms:photo1",
        )
    return dao.insertRestoredVaultTrashMms(
        meta =
            MessageMetaEntity(
                threadId = 42L,
                address = "+919800000003",
                protocol = MessageProtocol.MMS,
                providerMessageId = null,
                storageState = MessageStorageState.VAULT_OWNED,
                timestampMillis = 1_765_000_040_000L,
                isRead = true,
                displayTitle = "Vault Contact",
                previewSummary = "Vault photo",
                attachmentCount = 1,
                mmsPhotoCount = 1,
                createdAtMillis = 1_765_000_040_000L,
                updatedAtMillis = 1_765_000_040_000L,
            ),
        pdu = buildSeedVaultMmsPdu(vaultMmsBytes.size.toLong()),
        addrs = listOf(ArchivedMmsAddrEntity(messageMetaId = 0L, seqOrder = 0, address = "+919800000003", addrType = 137, charset = 106)),
        parts = buildSeedVaultMmsParts(encrypted),
    )
}

private fun buildSeedVaultMmsPdu(messageSize: Long): ArchivedMmsPduEntity =
    ArchivedMmsPduEntity(
        messageMetaId = 0L,
        originalPduId = 201L,
        originalThreadId = 42L,
        msgBox = 1,
        dateSeconds = 1_765_000_040L,
        dateSentSeconds = 1_765_000_040L,
        read = true,
        seen = true,
        messageIdHeader = "vault-mms-1",
        subject = "Vault Subject",
        subjectCharset = 106,
        contentType = "application/vnd.wap.multipart.related",
        contentLocation = null,
        expiry = null,
        messageClass = "personal",
        pduMessageType = 132,
        mmsVersion = 18,
        messageSize = messageSize,
        priority = 129,
        readReport = null,
        reportAllowed = null,
        responseStatus = null,
        status = null,
        transactionId = null,
        retrieveStatus = null,
        retrieveText = null,
        retrieveTextCharset = null,
        readStatus = null,
        contentClass = null,
        responseText = null,
        deliveryTime = null,
        deliveryReport = null,
        locked = false,
        subId = 1,
        textOnly = false,
        creator = null,
    )

private fun buildSeedVaultMmsParts(
    encrypted: com.mysmsapp.privatesms.core.model.EncryptedAttachmentMetadata,
): List<ArchivedMmsPartEntity> =
    listOf(
        ArchivedMmsPartEntity(
            messageMetaId = 0L,
            seqOrder = 0,
            seq = 0,
            contentType = "text/plain",
            name = null,
            charset = 106,
            contentDisposition = null,
            fileName = null,
            contentId = null,
            contentLocation = null,
            contentTransferEncoding = null,
            textContent = "Secret vault photo caption",
            originalPartId = null,
            encryptedFileRelativePath = null,
            plaintextSha256 = null,
            ciphertextSha256 = null,
            plaintextByteSize = null,
            associatedData = null,
        ),
        ArchivedMmsPartEntity(
            messageMetaId = 0L,
            seqOrder = 1,
            seq = 1,
            contentType = "image/jpeg",
            name = "vault.jpg",
            charset = null,
            contentDisposition = null,
            fileName = "vault.jpg",
            contentId = null,
            contentLocation = null,
            contentTransferEncoding = null,
            textContent = null,
            originalPartId = null,
            encryptedFileRelativePath = encrypted.relativeFilePath,
            plaintextSha256 = encrypted.plaintextSha256,
            ciphertextSha256 = encrypted.ciphertextSha256,
            plaintextByteSize = encrypted.plaintextByteSize,
            associatedData = encrypted.associatedData,
        ),
    )

internal fun buildLegacyPsmsbak1ArchiveBytes(
    payload: BackupPayload,
    passphrase: CharArray,
): ByteArray {
    AeadConfig.register()
    val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    val random = SecureRandom()
    val kdfSpec =
        KdfSpec(
            algorithm = KdfAlgorithm.ARGON2ID,
            argon2MemoryKiB = KdfSpec.MIN_ARGON2_MEMORY_KIB,
            argon2Iterations = KdfSpec.MIN_ARGON2_ITERATIONS,
            argon2Parallelism = 1,
        )
    val dek = ByteArray(KdfSpec.KEY_BYTES).also { random.nextBytes(it) }
    val salt = ByteArray(KdfSpec.SALT_BYTES).also { random.nextBytes(it) }
    val kek =
        BackupKeyDerivation().deriveSlot1KekFromHeader(
            passphrase = passphrase,
            salt = salt,
            spec =
                Slot1KdfSpec(
                    algorithm = Slot1KdfAlgorithm.ARGON2ID_V13,
                    memoryKiB = kdfSpec.argon2MemoryKiB,
                    iterations = kdfSpec.argon2Iterations,
                    parallelism = kdfSpec.argon2Parallelism,
                ),
        )
    val wrappedDek =
        AesGcmJce(kek).encrypt(dek, "psmsbak-v1-dek-slot-passphrase".toByteArray(StandardCharsets.US_ASCII))
    val payloadBytes = json.encodeToString(payload).toByteArray(StandardCharsets.UTF_8)
    val header =
        PsmsbakHeader(
            createdAtEpochMs = payload.createdAtEpochMs,
            kdfSpec = kdfSpec,
            passphraseSaltBase64 = Base64.getEncoder().encodeToString(salt),
            wrappedDekPassphraseBase64 = Base64.getEncoder().encodeToString(wrappedDek),
            payloadSha256Hex = PsmsbakArchiveCodec.sha256Hex(payloadBytes),
            messageCount = payload.messages.size,
        )
    val headerBytes = json.encodeToString(header).toByteArray(StandardCharsets.UTF_8)
    val ciphertext = AesGcmJce(dek).encrypt(payloadBytes, headerBytes)
    val out = ByteArrayOutputStream()
    DataOutputStream(out).use { dos ->
        dos.write(PsmsbakArchiveCodec.MAGIC_BYTES)
        dos.writeInt(headerBytes.size)
        dos.write(headerBytes)
        dos.write(ciphertext)
    }
    return out.toByteArray()
}
