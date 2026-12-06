package com.mysmsapp.privatesms.feature.backup

import android.content.Context
import android.net.Uri
import com.mysmsapp.privatesms.core.database.ArchivedMmsAddrEntity
import com.mysmsapp.privatesms.core.database.ArchivedMmsPartEntity
import com.mysmsapp.privatesms.core.database.ArchivedMmsPduEntity
import com.mysmsapp.privatesms.core.database.ArchivedSmsEnvelopeEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.SuppressionTombstoneEntity
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.database.buildMmsDomainEnvelope
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.model.MmsPartEntry
import com.mysmsapp.privatesms.core.model.MmsPduHeader
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.toHexLower
import com.mysmsapp.privatesms.core.telephony.TelephonyProviderGateway
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.HttpsURLConnection

data class BackupVerificationSummary(
    val totalMessagesBackedUp: Int,
    val vaultMessagesBackedUp: Int,
    val trashMessagesBackedUp: Int,
    val encryptedAttachmentsBackedUp: Int,
    val payloadPlaintextSha256: String,
    val ciphertextByteLength: Int,
)

data class BackupRestoreSummary(
    val restoredProviderBackedCount: Int,
    val restoredVaultOwnedCount: Int,
    val restoredTrashOwnedCount: Int,
    val restoredAttachmentsCount: Int,
    val skippedDuplicateCount: Int,
)

/**
 * Transport abstraction for Google Drive `appDataFolder` (`drive.appdata` scope only).
 * `:feature:backup` is the ONLY module in the codebase permitted to perform network calls
 * (`SPEC.md` Section 5.2).
 */
interface DriveAppDataTransport {
    @Throws(IOException::class)
    fun uploadBackupBlob(fileName: String, ciphertext: ByteArray, bearerAccessToken: String): String

    @Throws(IOException::class)
    fun downloadBackupBlob(fileId: String, bearerAccessToken: String): ByteArray
}

class HttpsDriveAppDataTransport : DriveAppDataTransport {
    override fun uploadBackupBlob(
        fileName: String,
        ciphertext: ByteArray,
        bearerAccessToken: String,
    ): String {
        val boundary = "privatesms_${UUID.randomUUID()}"
        val url = URL("https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart")
        val conn = (url.openConnection() as HttpsURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15_000
            readTimeout = 30_000
            setRequestProperty("Authorization", "Bearer $bearerAccessToken")
            setRequestProperty("Content-Type", "multipart/related; boundary=$boundary")
        }
        try {
            val metadataJson = JSONObject()
                .put("name", fileName)
                .put("parents", JSONArray().put("appDataFolder"))
                .toString()
            conn.outputStream.use { out ->
                out.write("--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n".encodeToByteArray())
                out.write(metadataJson.encodeToByteArray())
                out.write("\r\n--$boundary\r\nContent-Type: application/octet-stream\r\n\r\n".encodeToByteArray())
                out.write(ciphertext)
                out.write("\r\n--$boundary--\r\n".encodeToByteArray())
                out.flush()
            }
            if (conn.responseCode !in 200..299) {
                throw IOException("Drive appDataFolder upload failed with HTTP ${conn.responseCode}")
            }
            val responseBody = conn.inputStream.bufferedReader().use { it.readText() }
            return JSONObject(responseBody).getString("id")
        } finally {
            conn.disconnect()
        }
    }

    override fun downloadBackupBlob(fileId: String, bearerAccessToken: String): ByteArray {
        val url = URL("https://www.googleapis.com/drive/v3/files/$fileId?alt=media")
        val conn = (url.openConnection() as HttpsURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 30_000
            setRequestProperty("Authorization", "Bearer $bearerAccessToken")
        }
        try {
            if (conn.responseCode !in 200..299) {
                throw IOException("Drive appDataFolder download failed with HTTP ${conn.responseCode}")
            }
            return conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }
}

/**
 * End-to-end encrypted backup & restore service (`SPEC.md` Section 4.11) covering:
 * - Local Storage Access Framework (`SAF`) files (`Uri` / `OutputStream`)
 * - Google Drive `appDataFolder` via [DriveAppDataTransport]
 * - Full inclusion of `PROVIDER_BACKED`, `VAULT_OWNED`, and `TRASH_OWNED` SMS/MMS envelopes
 *   and decrypted-then-backup-encrypted MMS attachments, with post-backup decryption + SHA-256
 *   verification and cleartext-free restoration of `VAULT_OWNED` / `TRASH_OWNED` items.
 */
class EncryptedBackupService(
    private val dao: VaultTrashDao,
    private val providerGateway: TelephonyProviderGateway,
    private val attachmentCrypto: TinkStreamingAttachmentCrypto,
    private val driveTransport: DriveAppDataTransport = HttpsDriveAppDataTransport(),
    private val pbkdf2Iterations: Int = DEFAULT_PBKDF2_ITERATIONS,
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
) {
    private val secureRandom = SecureRandom()

    suspend fun createSafBackup(
        context: Context,
        destinationUri: Uri,
        passphrase: CharArray,
    ): BackupVerificationSummary {
        val out = context.contentResolver.openOutputStream(destinationUri)
            ?: throw IOException("Unable to open SAF OutputStream for $destinationUri")
        return out.use { createBackupToStream(it, passphrase) }
    }

    suspend fun restoreSafBackup(
        context: Context,
        sourceUri: Uri,
        passphrase: CharArray,
    ): BackupRestoreSummary {
        val input = context.contentResolver.openInputStream(sourceUri)
            ?: throw IOException("Unable to open SAF InputStream for $sourceUri")
        return input.use { restoreBackupFromStream(it, passphrase) }
    }

    suspend fun createDriveBackup(
        fileName: String,
        passphrase: CharArray,
        bearerAccessToken: String,
    ): Pair<String, BackupVerificationSummary> {
        val buffer = ByteArrayOutputStream()
        val summary = createBackupToStream(buffer, passphrase)
        val fileId = driveTransport.uploadBackupBlob(fileName, buffer.toByteArray(), bearerAccessToken)
        return fileId to summary
    }

    suspend fun restoreDriveBackup(
        fileId: String,
        passphrase: CharArray,
        bearerAccessToken: String,
    ): BackupRestoreSummary {
        val bytes = driveTransport.downloadBackupBlob(fileId, bearerAccessToken)
        return restoreBackupFromStream(ByteArrayInputStream(bytes), passphrase)
    }

    suspend fun createBackupToStream(
        destination: OutputStream,
        passphrase: CharArray,
    ): BackupVerificationSummary {
        require(passphrase.size >= 8) { "Backup passphrase must be at least 8 characters." }

        val metas = dao.getAllMessageMetas()
        val itemsJson = JSONArray()
        var vaultCount = 0
        var trashCount = 0
        var attachmentCount = 0

        for (meta in metas) {
            val itemObj = JSONObject()
                .put("threadId", meta.threadId)
                .put("address", meta.address)
                .put("protocol", meta.protocol.name)
                .put("storageState", meta.storageState.name)
                .put("originBeforeTrash", meta.originBeforeTrash?.name ?: JSONObject.NULL)
                .put("timestampMillis", meta.timestampMillis)
                .put("isRead", meta.isRead)
                .put("displayTitle", meta.displayTitle)
                .put("previewSummary", meta.previewSummary)
                .put("trashedAtMillis", meta.trashedAtMillis ?: JSONObject.NULL)
                .put("purgeEligibleAtMillis", meta.purgeEligibleAtMillis ?: JSONObject.NULL)

            when (meta.storageState) {
                MessageStorageState.VAULT_OWNED -> vaultCount += 1
                MessageStorageState.TRASH_OWNED -> trashCount += 1
                MessageStorageState.PROVIDER_BACKED -> Unit
            }

            when (meta.protocol) {
                MessageProtocol.SMS -> {
                    val sms = if (meta.storageState == MessageStorageState.PROVIDER_BACKED) {
                        meta.providerMessageId?.let { providerGateway.readSmsEnvelope(it) }
                    } else {
                        dao.getArchivedSms(meta.messageMetaId)?.toDomainEnvelope()
                    }
                    if (sms != null) {
                        itemObj.put("smsEnvelope", serializeSms(sms))
                        itemsJson.put(itemObj)
                    }
                }

                MessageProtocol.MMS -> {
                    if (meta.storageState == MessageStorageState.PROVIDER_BACKED) {
                        val pid = meta.providerMessageId
                        val record = pid?.let { providerGateway.readMmsRecord(it) }
                        if (record != null) {
                            val (mmsJson, binaryCount) = serializeProviderMms(record)
                            attachmentCount += binaryCount
                            itemObj.put("mmsEnvelope", mmsJson)
                            itemsJson.put(itemObj)
                        }
                    } else {
                        val pdu = dao.getArchivedMmsPdu(meta.messageMetaId)
                        if (pdu != null) {
                            val addrs = dao.getArchivedMmsAddrs(meta.messageMetaId)
                            val parts = dao.getArchivedMmsParts(meta.messageMetaId)
                            val (mmsJson, binaryCount) = serializeArchivedMms(pdu, addrs, parts)
                            attachmentCount += binaryCount
                            itemObj.put("mmsEnvelope", mmsJson)
                            itemsJson.put(itemObj)
                        }
                    }
                }
            }
        }

        val vaultedThreadsJson = JSONArray()
        dao.getAllVaultedThreads().forEach { vt ->
            vaultedThreadsJson.put(
                JSONObject()
                    .put("threadId", vt.threadId)
                    .put("normalizedAddressKey", vt.normalizedAddressKey)
                    .put("lockedAtMillis", vt.lockedAtMillis)
            )
        }

        val rootPayload = JSONObject()
            .put("formatVersion", FORMAT_VERSION)
            .put("createdAtMillis", clockMillis())
            .put("messages", itemsJson)
            .put("vaultedThreads", vaultedThreadsJson)
            .toString()
            .encodeToByteArray()

        val payloadSha256 = sha256Hex(rootPayload)
        val envelopeBytes = JSONObject()
            .put("sha256", payloadSha256)
            .put("payloadBase64", Base64.getEncoder().encodeToString(rootPayload))
            .toString()
            .encodeToByteArray()

        val salt = ByteArray(32).also { secureRandom.nextBytes(it) }
        val iv = ByteArray(12).also { secureRandom.nextBytes(it) }
        val secretKey = deriveAesKey(passphrase, salt, pbkdf2Iterations)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
        cipher.updateAAD(BACKUP_MAGIC_AAD)
        val ciphertext = cipher.doFinal(envelopeBytes)

        val wireBytes = ByteArrayOutputStream().use { bos ->
            DataOutputStream(bos).use { dos ->
                dos.writeUTF(BACKUP_MAGIC_HEADER)
                dos.writeInt(FORMAT_VERSION)
                dos.writeInt(pbkdf2Iterations)
                dos.writeInt(salt.size)
                dos.write(salt)
                dos.writeInt(iv.size)
                dos.write(iv)
                dos.writeInt(ciphertext.size)
                dos.write(ciphertext)
                dos.flush()
            }
            bos.toByteArray()
        }

        // Mandatory post-backup verification: decrypt wire bytes & confirm SHA-256 matches
        val verifiedPlaintext = decryptAndVerifyWireBytes(wireBytes, passphrase)
        if (sha256Hex(verifiedPlaintext) != payloadSha256) {
            throw IOException("Backup post-write verification failed: SHA-256 mismatch.")
        }

        destination.write(wireBytes)
        destination.flush()

        return BackupVerificationSummary(
            totalMessagesBackedUp = itemsJson.length(),
            vaultMessagesBackedUp = vaultCount,
            trashMessagesBackedUp = trashCount,
            encryptedAttachmentsBackedUp = attachmentCount,
            payloadPlaintextSha256 = payloadSha256,
            ciphertextByteLength = wireBytes.size,
        )
    }

    suspend fun restoreBackupFromStream(
        source: InputStream,
        passphrase: CharArray,
    ): BackupRestoreSummary {
        val wireBytes = source.readBytes()
        val payloadBytes = decryptAndVerifyWireBytes(wireBytes, passphrase)
        val root = JSONObject(payloadBytes.decodeToString())
        val version = root.getInt("formatVersion")
        if (version != FORMAT_VERSION) {
            throw IOException("Unsupported backup format version: $version")
        }

        val existingDedupeHashes = buildExistingDedupeHashes()
        val now = clockMillis()

        var restoredProvider = 0
        var restoredVault = 0
        var restoredTrash = 0
        var restoredAttachments = 0
        var skippedDuplicates = 0

        val vaultedThreadsArray = root.optJSONArray("vaultedThreads") ?: JSONArray()
        for (i in 0 until vaultedThreadsArray.length()) {
            val vt = vaultedThreadsArray.getJSONObject(i)
            dao.upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = vt.getLong("threadId"),
                    normalizedAddressKey = vt.getString("normalizedAddressKey"),
                    lockedAtMillis = vt.getLong("lockedAtMillis"),
                )
            )
        }

        val messagesArray = root.getJSONArray("messages")
        for (i in 0 until messagesArray.length()) {
            val item = messagesArray.getJSONObject(i)
            val protocol = MessageProtocol.valueOf(item.getString("protocol"))
            val state = MessageStorageState.valueOf(item.getString("storageState"))
            val originBeforeTrash = item.optString("originBeforeTrash", "")
                .takeIf { it.isNotBlank() && it != "null" }
                ?.let { MessageStorageState.valueOf(it) }
            val address = item.getString("address")
            val timestampMillis = item.getLong("timestampMillis")

            val dedupeKey = when (protocol) {
                MessageProtocol.SMS -> {
                    val body = item.getJSONObject("smsEnvelope").getString("body")
                    dedupeHash("SMS|$address|$timestampMillis|$body")
                }
                MessageProtocol.MMS -> {
                    val mmsJson = item.getJSONObject("mmsEnvelope")
                    val mId = mmsJson.getJSONObject("pdu").optString("messageIdHeader", "")
                    dedupeHash("MMS|$address|$timestampMillis|$mId")
                }
            }
            if (!existingDedupeHashes.add(dedupeKey)) {
                skippedDuplicates += 1
                continue
            }

            if (state == MessageStorageState.PROVIDER_BACKED) {
                // Re-materialize visible inbox items into TelephonyProvider
                when (protocol) {
                    MessageProtocol.SMS -> {
                        val sms = deserializeSms(item.getJSONObject("smsEnvelope"))
                        val inserted = providerGateway.insertSms(sms)
                        val metaId = dao.insertMessageMeta(
                            MessageMetaEntity(
                                threadId = inserted.threadId,
                                address = address,
                                protocol = MessageProtocol.SMS,
                                providerMessageId = inserted.providerId,
                                storageState = MessageStorageState.PROVIDER_BACKED,
                                timestampMillis = timestampMillis,
                                isRead = item.getBoolean("isRead"),
                                displayTitle = item.getString("displayTitle"),
                                previewSummary = item.getString("previewSummary"),
                                createdAtMillis = now,
                                updatedAtMillis = now,
                            )
                        )
                        dao.upsertFtsEntry(
                            MessageSearchFtsEntity(
                                rowId = metaId,
                                senderAddress = address,
                                displayTitle = item.getString("displayTitle"),
                                searchableBody = sms.body,
                            )
                        )
                        restoredProvider += 1
                    }

                    MessageProtocol.MMS -> {
                        val mmsJson = item.getJSONObject("mmsEnvelope")
                        val (envelope, rawPartBytesBySeqOrder) = deserializeMmsForProviderInsert(mmsJson)
                        val inserted = providerGateway.insertMms(envelope) { part, out ->
                            val bytes = rawPartBytesBySeqOrder[part.seqOrder]
                                ?: throw IOException("Missing attachment bytes in backup for part ${part.seqOrder}")
                            out.write(bytes)
                        }
                        restoredAttachments += rawPartBytesBySeqOrder.size
                        val metaId = dao.insertMessageMeta(
                            MessageMetaEntity(
                                threadId = inserted.threadId,
                                address = address,
                                protocol = MessageProtocol.MMS,
                                providerMessageId = inserted.providerId,
                                storageState = MessageStorageState.PROVIDER_BACKED,
                                timestampMillis = timestampMillis,
                                isRead = item.getBoolean("isRead"),
                                displayTitle = item.getString("displayTitle"),
                                previewSummary = item.getString("previewSummary"),
                                attachmentCount = rawPartBytesBySeqOrder.size,
                                mmsPhotoCount = envelope.parts.count { it.isImageMediaPart && rawPartBytesBySeqOrder.containsKey(it.seqOrder) },
                                createdAtMillis = now,
                                updatedAtMillis = now,
                            )
                        )
                        dao.upsertFtsEntry(
                            MessageSearchFtsEntity(
                                rowId = metaId,
                                senderAddress = address,
                                displayTitle = item.getString("displayTitle"),
                                searchableBody = item.getString("previewSummary"),
                            )
                        )
                        restoredProvider += 1
                    }
                }
            } else {
                // CRITICAL PRIVACY RULE: Restore VAULT_OWNED and TRASH_OWNED directly into SQLCipher
                // + Tink StreamingAead app-private storage WITHOUT writing cleartext to TelephonyProvider!
                val trashedAt = if (item.isNull("trashedAtMillis")) null else item.getLong("trashedAtMillis")
                val purgeAt = if (item.isNull("purgeEligibleAtMillis")) null else item.getLong("purgeEligibleAtMillis")
                val metaId = dao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = item.getLong("threadId"),
                        address = address,
                        protocol = protocol,
                        providerMessageId = null,
                        storageState = state,
                        originBeforeTrash = originBeforeTrash,
                        timestampMillis = timestampMillis,
                        isRead = item.getBoolean("isRead"),
                        displayTitle = item.getString("displayTitle"),
                        previewSummary = item.getString("previewSummary"),
                        trashedAtMillis = trashedAt,
                        purgeEligibleAtMillis = purgeAt,
                        createdAtMillis = now,
                        updatedAtMillis = now,
                    )
                )

                when (protocol) {
                    MessageProtocol.SMS -> {
                        val sms = deserializeSms(item.getJSONObject("smsEnvelope"))
                        dao.upsertArchivedSms(ArchivedSmsEnvelopeEntity.fromDomain(metaId, sms))
                        dao.upsertSuppressionTombstone(
                            SuppressionTombstoneEntity(
                                messageMetaId = metaId,
                                protocol = MessageProtocol.SMS,
                                suppressedProviderId = sms.originalProviderId,
                                suppressedProviderUri = "content://sms/${sms.originalProviderId}",
                                envelopeFingerprint = dedupeKey,
                                ownershipState = state,
                                createdAtMillis = now,
                            )
                        )
                    }

                    MessageProtocol.MMS -> {
                        val mmsJson = item.getJSONObject("mmsEnvelope")
                        val pduHeader = deserializeMmsPdu(mmsJson.getJSONObject("pdu"))
                        val addrsJson = mmsJson.getJSONArray("addresses")
                        val addrEntities = (0 until addrsJson.length()).map { idx ->
                            val ao = addrsJson.getJSONObject(idx)
                            ArchivedMmsAddrEntity(
                                messageMetaId = metaId,
                                seqOrder = ao.getInt("seqOrder"),
                                address = ao.getString("address"),
                                addrType = ao.getInt("addrType"),
                                charset = ao.getInt("charset"),
                            )
                        }

                        val partsJson = mmsJson.getJSONArray("parts")
                        var binaryCount = 0
                        var photoCount = 0
                        val partEntities = (0 until partsJson.length()).map { idx ->
                            val po = partsJson.getJSONObject(idx)
                            val seqOrder = po.getInt("seqOrder")
                            val ct = po.getString("contentType")
                            val binaryBase64 = po.optString("binaryPayloadBase64", "")
                            val encryptedMeta = if (binaryBase64.isNotBlank()) {
                                val rawBytes = Base64.getDecoder().decode(binaryBase64)
                                val expectedSha = po.getString("plaintextSha256")
                                if (sha256Hex(rawBytes) != expectedSha) {
                                    throw IOException("Attachment checksum mismatch inside backup archive.")
                                }
                                val aad = "mms:$metaId:pdu:${pduHeader.originalPduId}:part:$seqOrder:$ct"
                                binaryCount += 1
                                if (ct.startsWith("image/", ignoreCase = true)) photoCount += 1
                                restoredAttachments += 1
                                ByteArrayInputStream(rawBytes).use { bais ->
                                    attachmentCrypto.encryptAndVerifyAttachment(
                                        plaintextSource = bais,
                                        associatedData = aad,
                                        attachmentFileStem = "restored_${metaId}_${seqOrder}_${UUID.randomUUID()}",
                                    )
                                }
                            } else {
                                null
                            }

                            ArchivedMmsPartEntity(
                                messageMetaId = metaId,
                                seqOrder = seqOrder,
                                seq = po.getInt("seq"),
                                contentType = ct,
                                name = po.optNullableString("name"),
                                charset = po.optNullableInt("charset"),
                                contentDisposition = po.optNullableString("contentDisposition"),
                                fileName = po.optNullableString("fileName"),
                                contentId = po.optNullableString("contentId"),
                                contentLocation = po.optNullableString("contentLocation"),
                                contentTransferEncoding = po.optNullableString("contentTransferEncoding"),
                                textContent = po.optNullableString("textContent"),
                                originalPartId = null,
                                encryptedFileRelativePath = encryptedMeta?.relativeFilePath,
                                plaintextSha256 = encryptedMeta?.plaintextSha256,
                                ciphertextSha256 = encryptedMeta?.ciphertextSha256,
                                plaintextByteSize = encryptedMeta?.plaintextByteSize,
                                associatedData = encryptedMeta?.associatedData,
                            )
                        }

                        dao.upsertArchivedMmsPdu(ArchivedMmsPduEntity.fromDomain(metaId, pduHeader))
                        dao.insertArchivedMmsAddrs(addrEntities)
                        dao.insertArchivedMmsParts(partEntities)
                        dao.getMessageMetaById(metaId)?.let { insertedMeta ->
                            dao.updateMessageMeta(
                                insertedMeta.copy(
                                    attachmentCount = binaryCount,
                                    mmsPhotoCount = photoCount,
                                )
                            )
                        }
                        dao.upsertSuppressionTombstone(
                            SuppressionTombstoneEntity(
                                messageMetaId = metaId,
                                protocol = MessageProtocol.MMS,
                                suppressedProviderId = pduHeader.originalPduId,
                                suppressedProviderUri = "content://mms/${pduHeader.originalPduId}",
                                envelopeFingerprint = dedupeKey,
                                ownershipState = state,
                                createdAtMillis = now,
                            )
                        )
                    }
                }

                if (state == MessageStorageState.VAULT_OWNED) {
                    dao.upsertVaultedThread(
                        VaultedThreadEntity(
                            threadId = item.getLong("threadId"),
                            normalizedAddressKey = address,
                            lockedAtMillis = now,
                        )
                    )
                    restoredVault += 1
                } else {
                    restoredTrash += 1
                }
            }
        }

        return BackupRestoreSummary(
            restoredProviderBackedCount = restoredProvider,
            restoredVaultOwnedCount = restoredVault,
            restoredTrashOwnedCount = restoredTrash,
            restoredAttachmentsCount = restoredAttachments,
            skippedDuplicateCount = skippedDuplicates,
        )
    }

    private fun decryptAndVerifyWireBytes(wireBytes: ByteArray, passphrase: CharArray): ByteArray {
        return try {
            DataInputStream(ByteArrayInputStream(wireBytes)).use { dis ->
                val header = dis.readUTF()
                if (header != BACKUP_MAGIC_HEADER) {
                    throw IOException("Invalid backup file header.")
                }
                val version = dis.readInt()
                if (version != FORMAT_VERSION) {
                    throw IOException("Unsupported backup version $version")
                }
                val iterations = dis.readInt()
                if (iterations < MIN_ALLOWED_PBKDF2_ITERATIONS) {
                    throw IOException("Rejected weak KDF iteration count.")
                }
                val saltLen = dis.readInt()
                val salt = ByteArray(saltLen).also { dis.readFully(it) }
                val ivLen = dis.readInt()
                val iv = ByteArray(ivLen).also { dis.readFully(it) }
                val ctLen = dis.readInt()
                val ciphertext = ByteArray(ctLen).also { dis.readFully(it) }

                val secretKey = deriveAesKey(passphrase, salt, iterations)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
                cipher.updateAAD(BACKUP_MAGIC_AAD)
                val envelopeBytes = cipher.doFinal(ciphertext)

                val wrapper = JSONObject(envelopeBytes.decodeToString())
                val expectedSha = wrapper.getString("sha256")
                val payload = Base64.getDecoder().decode(wrapper.getString("payloadBase64"))
                if (sha256Hex(payload) != expectedSha) {
                    throw IOException("Decrypted backup payload SHA-256 mismatch.")
                }
                payload
            }
        } catch (e: Exception) {
            if (e is IOException) throw e
            throw IOException("Backup decryption failed (wrong passphrase or tampered archive).", e)
        }
    }

    private suspend fun buildExistingDedupeHashes(): MutableSet<String> {
        val hashes = mutableSetOf<String>()
        for (meta in dao.getAllMessageMetas()) {
            when (meta.protocol) {
                MessageProtocol.SMS -> {
                    val sms = if (meta.storageState == MessageStorageState.PROVIDER_BACKED) {
                        meta.providerMessageId?.let { providerGateway.readSmsEnvelope(it) }
                    } else {
                        dao.getArchivedSms(meta.messageMetaId)?.toDomainEnvelope()
                    }
                    if (sms != null) {
                        hashes += dedupeHash("SMS|${meta.address}|${meta.timestampMillis}|${sms.body}")
                    }
                }
                MessageProtocol.MMS -> {
                    val mId = if (meta.storageState == MessageStorageState.PROVIDER_BACKED) {
                        meta.providerMessageId?.let { providerGateway.readMmsRecord(it)?.pdu?.messageIdHeader }
                    } else {
                        dao.getArchivedMmsPdu(meta.messageMetaId)?.messageIdHeader
                    }
                    hashes += dedupeHash("MMS|${meta.address}|${meta.timestampMillis}|${mId.orEmpty()}")
                }
            }
        }
        return hashes
    }

    private fun serializeSms(sms: SmsEnvelope): JSONObject = JSONObject()
        .put("originalProviderId", sms.originalProviderId)
        .put("originalThreadId", sms.originalThreadId)
        .put("address", sms.address)
        .put("body", sms.body)
        .put("dateMillis", sms.dateMillis)
        .put("dateSentMillis", sms.dateSentMillis)
        .put("smsType", sms.smsType)
        .put("read", sms.read)
        .put("seen", sms.seen)
        .put("status", sms.status)
        .put("subject", sms.subject ?: JSONObject.NULL)
        .put("serviceCenter", sms.serviceCenter ?: JSONObject.NULL)
        .put("protocolId", sms.protocolId ?: JSONObject.NULL)
        .put("replyPathPresent", sms.replyPathPresent)
        .put("locked", sms.locked)
        .put("subId", sms.subId)
        .put("errorCode", sms.errorCode)
        .put("creator", sms.creator ?: JSONObject.NULL)

    private fun deserializeSms(obj: JSONObject): SmsEnvelope = SmsEnvelope(
        originalProviderId = obj.getLong("originalProviderId"),
        originalThreadId = obj.getLong("originalThreadId"),
        address = obj.getString("address"),
        body = obj.getString("body"),
        dateMillis = obj.getLong("dateMillis"),
        dateSentMillis = obj.getLong("dateSentMillis"),
        smsType = obj.getInt("smsType"),
        read = obj.getBoolean("read"),
        seen = obj.getBoolean("seen"),
        status = obj.getInt("status"),
        subject = obj.optNullableString("subject"),
        serviceCenter = obj.optNullableString("serviceCenter"),
        protocolId = obj.optNullableInt("protocolId"),
        replyPathPresent = obj.getBoolean("replyPathPresent"),
        locked = obj.getBoolean("locked"),
        subId = obj.getInt("subId"),
        errorCode = obj.getInt("errorCode"),
        creator = obj.optNullableString("creator"),
    )

    private fun serializeProviderMms(
        record: com.mysmsapp.privatesms.core.telephony.ProviderMmsRecord,
    ): Pair<JSONObject, Int> {
        var binaryCount = 0
        val partsArray = JSONArray()
        record.parts.sortedBy { it.seqOrder }.forEach { part ->
            val partJson = JSONObject()
                .put("seqOrder", part.seqOrder)
                .put("seq", part.seq)
                .put("contentType", part.contentType)
                .put("name", part.name ?: JSONObject.NULL)
                .put("charset", part.charset ?: JSONObject.NULL)
                .put("contentDisposition", part.contentDisposition ?: JSONObject.NULL)
                .put("fileName", part.fileName ?: JSONObject.NULL)
                .put("contentId", part.contentId ?: JSONObject.NULL)
                .put("contentLocation", part.contentLocation ?: JSONObject.NULL)
                .put("contentTransferEncoding", part.contentTransferEncoding ?: JSONObject.NULL)
                .put("textContent", part.textContent ?: JSONObject.NULL)
            if (part.hasBinaryDataStream) {
                val rawBytes = providerGateway.openMmsPartInputStream(part.partId).use { it.readBytes() }
                partJson.put("binaryPayloadBase64", Base64.getEncoder().encodeToString(rawBytes))
                partJson.put("plaintextSha256", sha256Hex(rawBytes))
                binaryCount += 1
            }
            partsArray.put(partJson)
        }
        val mmsJson = JSONObject()
            .put("pdu", serializeMmsPdu(record.pdu))
            .put("addresses", serializeMmsAddrs(record.addresses))
            .put("parts", partsArray)
        return mmsJson to binaryCount
    }

    private fun serializeArchivedMms(
        pduEntity: ArchivedMmsPduEntity,
        addrEntities: List<ArchivedMmsAddrEntity>,
        partEntities: List<ArchivedMmsPartEntity>,
    ): Pair<JSONObject, Int> {
        val envelope = buildMmsDomainEnvelope(pduEntity, addrEntities, partEntities)
        var binaryCount = 0
        val partsArray = JSONArray()
        envelope.parts.forEach { part ->
            val partJson = JSONObject()
                .put("seqOrder", part.seqOrder)
                .put("seq", part.seq)
                .put("contentType", part.contentType)
                .put("name", part.name ?: JSONObject.NULL)
                .put("charset", part.charset ?: JSONObject.NULL)
                .put("contentDisposition", part.contentDisposition ?: JSONObject.NULL)
                .put("fileName", part.fileName ?: JSONObject.NULL)
                .put("contentId", part.contentId ?: JSONObject.NULL)
                .put("contentLocation", part.contentLocation ?: JSONObject.NULL)
                .put("contentTransferEncoding", part.contentTransferEncoding ?: JSONObject.NULL)
                .put("textContent", part.textContent ?: JSONObject.NULL)
            val encrypted = part.encryptedAttachment
            if (encrypted != null) {
                val rawOut = ByteArrayOutputStream()
                attachmentCrypto.decryptAndVerifyAttachment(encrypted, rawOut)
                val rawBytes = rawOut.toByteArray()
                partJson.put("binaryPayloadBase64", Base64.getEncoder().encodeToString(rawBytes))
                partJson.put("plaintextSha256", encrypted.plaintextSha256)
                binaryCount += 1
            }
            partsArray.put(partJson)
        }
        val mmsJson = JSONObject()
            .put("pdu", serializeMmsPdu(envelope.pdu))
            .put("addresses", serializeMmsAddrs(envelope.addresses))
            .put("parts", partsArray)
        return mmsJson to binaryCount
    }

    private fun serializeMmsPdu(pdu: MmsPduHeader): JSONObject = JSONObject()
        .put("originalPduId", pdu.originalPduId)
        .put("originalThreadId", pdu.originalThreadId)
        .put("msgBox", pdu.msgBox)
        .put("dateSeconds", pdu.dateSeconds)
        .put("dateSentSeconds", pdu.dateSentSeconds)
        .put("read", pdu.read)
        .put("seen", pdu.seen)
        .put("messageIdHeader", pdu.messageIdHeader ?: JSONObject.NULL)
        .put("subject", pdu.subject ?: JSONObject.NULL)
        .put("subjectCharset", pdu.subjectCharset ?: JSONObject.NULL)
        .put("contentType", pdu.contentType)
        .put("pduMessageType", pdu.pduMessageType)
        .put("mmsVersion", pdu.mmsVersion)
        .put("priority", pdu.priority)
        .put("transactionId", pdu.transactionId ?: JSONObject.NULL)
        .put("subId", pdu.subId)
        .put("textOnly", pdu.textOnly)

    private fun deserializeMmsPdu(obj: JSONObject): MmsPduHeader = MmsPduHeader(
        originalPduId = obj.getLong("originalPduId"),
        originalThreadId = obj.getLong("originalThreadId"),
        msgBox = obj.getInt("msgBox"),
        dateSeconds = obj.getLong("dateSeconds"),
        dateSentSeconds = obj.getLong("dateSentSeconds"),
        read = obj.getBoolean("read"),
        seen = obj.getBoolean("seen"),
        messageIdHeader = obj.optNullableString("messageIdHeader"),
        subject = obj.optNullableString("subject"),
        subjectCharset = obj.optNullableInt("subjectCharset"),
        contentType = obj.getString("contentType"),
        pduMessageType = obj.getInt("pduMessageType"),
        mmsVersion = obj.getInt("mmsVersion"),
        priority = obj.getInt("priority"),
        transactionId = obj.optNullableString("transactionId"),
        subId = obj.getInt("subId"),
        textOnly = obj.getBoolean("textOnly"),
    )

    private fun serializeMmsAddrs(addrs: List<MmsAddressEntry>): JSONArray = JSONArray().apply {
        addrs.forEach { addr ->
            put(
                JSONObject()
                    .put("seqOrder", addr.seqOrder)
                    .put("address", addr.address)
                    .put("addrType", addr.addrType)
                    .put("charset", addr.charset)
            )
        }
    }

    private fun deserializeMmsForProviderInsert(
        mmsJson: JSONObject,
    ): Pair<com.mysmsapp.privatesms.core.model.MmsEnvelope, Map<Int, ByteArray>> {
        val pdu = deserializeMmsPdu(mmsJson.getJSONObject("pdu"))
        val addrsJson = mmsJson.getJSONArray("addresses")
        val addrs = (0 until addrsJson.length()).map { idx ->
            val ao = addrsJson.getJSONObject(idx)
            MmsAddressEntry(
                seqOrder = ao.getInt("seqOrder"),
                address = ao.getString("address"),
                addrType = ao.getInt("addrType"),
                charset = ao.getInt("charset"),
            )
        }
        val binaryMap = mutableMapOf<Int, ByteArray>()
        val partsJson = mmsJson.getJSONArray("parts")
        val parts = (0 until partsJson.length()).map { idx ->
            val po = partsJson.getJSONObject(idx)
            val seqOrder = po.getInt("seqOrder")
            val b64 = po.optString("binaryPayloadBase64", "")
            val hasBinary = b64.isNotBlank()
            if (hasBinary) {
                val raw = Base64.getDecoder().decode(b64)
                val expectedSha = po.getString("plaintextSha256")
                if (sha256Hex(raw) != expectedSha) {
                    throw IOException("Backup MMS attachment SHA-256 verification failed.")
                }
                binaryMap[seqOrder] = raw
            }
            MmsPartEntry(
                seqOrder = seqOrder,
                seq = po.getInt("seq"),
                contentType = po.getString("contentType"),
                name = po.optNullableString("name"),
                charset = po.optNullableInt("charset"),
                contentDisposition = po.optNullableString("contentDisposition"),
                fileName = po.optNullableString("fileName"),
                contentId = po.optNullableString("contentId"),
                contentLocation = po.optNullableString("contentLocation"),
                contentTransferEncoding = po.optNullableString("contentTransferEncoding"),
                textContent = po.optNullableString("textContent"),
                encryptedAttachment = if (hasBinary) {
                    com.mysmsapp.privatesms.core.model.EncryptedAttachmentMetadata(
                        relativeFilePath = "in_memory_restore",
                        plaintextSha256 = po.getString("plaintextSha256"),
                        ciphertextSha256 = "",
                        plaintextByteSize = binaryMap.getValue(seqOrder).size.toLong(),
                        associatedData = "",
                    )
                } else {
                    null
                },
            )
        }
        return com.mysmsapp.privatesms.core.model.MmsEnvelope(pdu, addrs, parts) to binaryMap
    }

    private fun deriveAesKey(passphrase: CharArray, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(passphrase, salt, iterations, 256)
        return try {
            val keyBytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            SecretKeySpec(keyBytes, "AES")
        } finally {
            spec.clearPassword()
        }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).toHexLower()

    private fun dedupeHash(input: String): String = sha256Hex(input.encodeToByteArray())

    companion object {
        const val FORMAT_VERSION = 1
        const val DEFAULT_PBKDF2_ITERATIONS = 600_000
        private const val MIN_ALLOWED_PBKDF2_ITERATIONS = 10_000
        private const val BACKUP_MAGIC_HEADER = "PRIVATESMS_E2EE_BACKUP"
        private val BACKUP_MAGIC_AAD = "privatesms:e2ee-backup:v1".encodeToByteArray()
    }
}

private fun JSONObject.optNullableString(key: String): String? =
    if (isNull(key) || !has(key)) null else getString(key)

private fun JSONObject.optNullableInt(key: String): Int? =
    if (isNull(key) || !has(key)) null else getInt(key)
