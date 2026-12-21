package com.mysmsapp.privatesms.core.telephony.schedule

import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.ScheduledMessageAttachmentEntity
import com.mysmsapp.privatesms.core.model.EncryptedAttachmentMetadata
import com.mysmsapp.privatesms.core.security.AttachmentCryptoException
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.StrictMmsAttachmentBatchResult
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.core.telephony.mms.loadDraftMmsAttachmentsStrict
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.lang.ref.WeakReference
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Thrown when one or more selected attachments cannot be read or encrypted during scheduled MMS staging.
 * [userMessage] is sanitized for direct display to the user without leaking URIs or raw file paths.
 */
class ScheduledMmsAttachmentStagingException(
    val userMessage: String,
    cause: Throwable? = null,
) : IOException(userMessage, cause)

/**
 * Encrypts and stages scheduled MMS attachment payloads in app-private files storage
 * (`filesDir/scheduled_mms_attachments/<uuid>.tink`) via [TinkStreamingAttachmentCrypto] so external
 * picker URI permissions cannot expire and Android cache eviction cannot drop queued media.
 *
 * Security & privacy invariants:
 * - Never writes phone numbers, subjects, original filenames, or media bytes to filenames or logs.
 * - Uses strict attachment reading matching [loadDraftMmsAttachmentsStrict]; fails clearly if any
 *   selected attachment is unreadable and rolls back any partial `.tink` files on failure.
 * - Registers with [DatabaseDataErasureNotifier] to wipe all staged files immediately on full erasure.
 */
@Singleton
class ScheduledMmsAttachmentStore
    @Inject
    constructor(
        private val attachmentCrypto: TinkStreamingAttachmentCrypto,
    ) {
        init {
            val weakSelf = WeakReference(this)
            DatabaseDataErasureNotifier.registerListener {
                weakSelf.get()?.clearAllStagedAttachments()
            }
        }

        @Throws(ScheduledMmsAttachmentStagingException::class)
        fun stageAttachmentsStrict(
            scheduleUuid: String,
            attachments: List<DraftMmsAttachment>,
            attachmentUriLoader: MmsAttachmentUriLoader?,
            nowEpochMillis: Long = System.currentTimeMillis(),
        ): List<ScheduledMessageAttachmentEntity> {
            if (attachments.isEmpty()) return emptyList()
            val inputs =
                when (val result = loadDraftMmsAttachmentsStrict(attachments, attachmentUriLoader)) {
                    is StrictMmsAttachmentBatchResult.Failed ->
                        throw ScheduledMmsAttachmentStagingException(result.formatErrorMessage())
                    is StrictMmsAttachmentBatchResult.Loaded -> result.inputs
                }
            return stageAttachmentInputs(
                scheduleUuid = scheduleUuid,
                inputs = inputs,
                nowEpochMillis = nowEpochMillis,
            )
        }

        @Throws(ScheduledMmsAttachmentStagingException::class)
        fun stageAttachmentInputs(
            scheduleUuid: String,
            inputs: List<MmsAttachmentInput>,
            nowEpochMillis: Long = System.currentTimeMillis(),
        ): List<ScheduledMessageAttachmentEntity> {
            if (inputs.isEmpty()) return emptyList()
            val canonicalUuid = scheduleUuid.lowercase()
            val staged = ArrayList<ScheduledMessageAttachmentEntity>(inputs.size)
            try {
                inputs.forEachIndexed { index, input ->
                    val attachmentUuid = UUID.randomUUID().toString().lowercase()
                    val associatedData = buildAssociatedData(canonicalUuid, attachmentUuid)
                    val encrypted =
                        attachmentCrypto.encryptAndVerifyAttachment(
                            plaintextSource = ByteArrayInputStream(input.bytes),
                            associatedData = associatedData,
                            attachmentFileStem = "$FILE_STEM_PREFIX$attachmentUuid",
                            subdirectory = TinkStreamingAttachmentCrypto.SCHEDULED_MMS_ATTACHMENTS_DIR_NAME,
                        )
                    staged +=
                        ScheduledMessageAttachmentEntity(
                            attachmentUuid = attachmentUuid,
                            scheduleUuid = canonicalUuid,
                            sortOrder = index,
                            contentType = input.contentType,
                            displayName = input.filename.takeIf { it.isNotBlank() } ?: DEFAULT_ATTACHMENT_NAME,
                            relativeFilePath = encrypted.relativeFilePath,
                            plaintextSha256 = encrypted.plaintextSha256,
                            ciphertextSha256 = encrypted.ciphertextSha256,
                            plaintextByteSize = encrypted.plaintextByteSize,
                            associatedData = encrypted.associatedData,
                            createdAtEpochMillis = nowEpochMillis,
                        )
                }
                return staged
            } catch (e: AttachmentCryptoException) {
                deleteStagedAttachments(staged)
                throw ScheduledMmsAttachmentStagingException(
                    userMessage = "Could not securely store selected attachment. Please try again.",
                    cause = e,
                )
            } catch (e: IOException) {
                deleteStagedAttachments(staged)
                throw ScheduledMmsAttachmentStagingException(
                    userMessage = "Could not securely store selected attachment. Please try again.",
                    cause = e,
                )
            }
        }

        @Throws(AttachmentCryptoException::class)
        fun decryptStagedAttachments(attachments: List<ScheduledMessageAttachmentEntity>): List<MmsAttachmentInput> {
            if (attachments.isEmpty()) return emptyList()
            val ordered = attachments.sortedBy { it.sortOrder }
            return ordered.map { entity ->
                val baos = ByteArrayOutputStream(entity.plaintextByteSize.toInt().coerceIn(0, MAX_PREALLOC_BYTES))
                attachmentCrypto.decryptAndVerifyAttachment(
                    metadata = entity.toEncryptedMetadata(),
                    destination = baos,
                )
                MmsAttachmentInput(
                    contentType = entity.contentType,
                    filename = entity.displayName,
                    bytes = baos.toByteArray(),
                )
            }
        }

        @Throws(ScheduledMmsAttachmentStagingException::class)
        fun reencryptForNextOccurrence(
            nextScheduleUuid: String,
            existingAttachments: List<ScheduledMessageAttachmentEntity>,
            nowEpochMillis: Long = System.currentTimeMillis(),
        ): List<ScheduledMessageAttachmentEntity> {
            if (existingAttachments.isEmpty()) return emptyList()
            val decrypted =
                try {
                    decryptStagedAttachments(existingAttachments)
                } catch (e: AttachmentCryptoException) {
                    throw ScheduledMmsAttachmentStagingException(
                        userMessage = "Could not copy staged attachments for next recurring occurrence.",
                        cause = e,
                    )
                }
            return stageAttachmentInputs(
                scheduleUuid = nextScheduleUuid,
                inputs = decrypted,
                nowEpochMillis = nowEpochMillis,
            )
        }

        fun deleteStagedAttachments(attachments: List<ScheduledMessageAttachmentEntity>) {
            attachments.forEach { entity ->
                runCatching {
                    attachmentCrypto.deleteCiphertextAttachment(entity.relativeFilePath)
                }
            }
        }

        fun clearAllStagedAttachments(): Boolean =
            runCatching {
                attachmentCrypto.clearSubdirectory(TinkStreamingAttachmentCrypto.SCHEDULED_MMS_ATTACHMENTS_DIR_NAME)
            }.getOrDefault(false)

        fun stagedAttachmentExists(entity: ScheduledMessageAttachmentEntity): Boolean =
            runCatching {
                attachmentCrypto.ciphertextAttachmentExists(entity.relativeFilePath)
            }.getOrDefault(false)

        private fun ScheduledMessageAttachmentEntity.toEncryptedMetadata(): EncryptedAttachmentMetadata =
            EncryptedAttachmentMetadata(
                relativeFilePath = relativeFilePath,
                plaintextSha256 = plaintextSha256,
                ciphertextSha256 = ciphertextSha256,
                plaintextByteSize = plaintextByteSize,
                associatedData = associatedData,
            )

        private fun buildAssociatedData(
            canonicalScheduleUuid: String,
            attachmentUuid: String,
        ): String = "privatesms:scheduled-mms:$canonicalScheduleUuid:$attachmentUuid"

        companion object {
            private const val FILE_STEM_PREFIX = "sched_"
            private const val DEFAULT_ATTACHMENT_NAME = "attachment"
            private const val MAX_PREALLOC_BYTES = 1024 * 1024
        }
    }
