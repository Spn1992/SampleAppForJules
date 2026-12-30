package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import com.mysmsapp.privatesms.core.database.PassbookReceiptAttachmentDao
import com.mysmsapp.privatesms.core.database.PassbookReceiptAttachmentEntity
import com.mysmsapp.privatesms.core.security.PassbookReceiptVaultCrypto
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Offline repository managing encrypted Passbook receipt attachments (photos & PDFs).
 *
 * Copies picked media/documents into app-private `filesDir/passbook_receipts/`, downsamples and
 * compresses oversized images within [PassbookReceiptVaultCrypto.MAX_RECEIPT_FILE_BYTES], encrypts
 * each file with AES-256-GCM via [PassbookReceiptVaultCrypto], and indexes metadata in SQLCipher
 * Room (`passbook_receipt_attachments`).
 */
@Singleton
@Suppress("TooManyFunctions")
class PassbookReceiptAttachmentRepository(
    @ApplicationContext private val context: Context,
    private val dao: PassbookReceiptAttachmentDao,
    private val vaultCrypto: PassbookReceiptVaultCrypto,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        dao: PassbookReceiptAttachmentDao,
        vaultCrypto: PassbookReceiptVaultCrypto,
    ) : this(
        context = context,
        dao = dao,
        vaultCrypto = vaultCrypto,
        ioDispatcher = Dispatchers.IO,
    )

    fun observeAllGroupedByTransaction(): Flow<Map<String, List<PassbookReceiptAttachment>>> =
        dao.observeAll().map { entities ->
            entities
                .map(PassbookReceiptAttachmentEntity::toDomain)
                .groupBy { it.transactionId }
        }

    fun observeByTransactionId(transactionId: String): Flow<List<PassbookReceiptAttachment>> {
        val cleanTransactionId = transactionId.trim()
        if (cleanTransactionId.isEmpty()) return flowOf(emptyList())
        return dao.observeByTransactionId(cleanTransactionId).map { entities ->
            entities.map(PassbookReceiptAttachmentEntity::toDomain)
        }
    }

    @Suppress("ReturnCount", "LongMethod", "CyclomaticComplexMethod")
    suspend fun attachFromStream(
        transactionId: String,
        displayName: String,
        mimeType: String,
        openInputStream: () -> InputStream?,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): PassbookReceiptAttachResult =
        withContext(ioDispatcher) {
            val cleanTransactionId = transactionId.trim()
            if (cleanTransactionId.isEmpty()) {
                return@withContext PassbookReceiptAttachResult.ReadOrWriteFailed
            }

            val existingCount = dao.countByTransactionId(cleanTransactionId)
            if (existingCount >= PassbookReceiptVaultCrypto.MAX_RECEIPTS_PER_TRANSACTION) {
                return@withContext PassbookReceiptAttachResult.TransactionCountLimitReached(
                    maxCount = PassbookReceiptVaultCrypto.MAX_RECEIPTS_PER_TRANSACTION,
                )
            }

            val normalizedMime =
                resolveSupportedMimeType(mimeType, displayName)
                    ?: return@withContext PassbookReceiptAttachResult.UnsupportedFormat(mimeType)

            val existingTotalBytes = dao.totalPlaintextBytesByTransactionId(cleanTransactionId)
            val remainingBudgetBytes =
                (PassbookReceiptVaultCrypto.MAX_TRANSACTION_TOTAL_RECEIPT_BYTES - existingTotalBytes)
                    .coerceAtLeast(0L)
            if (remainingBudgetBytes <= 0L) {
                return@withContext PassbookReceiptAttachResult.TransactionSizeLimitReached(
                    maxTotalBytes = PassbookReceiptVaultCrypto.MAX_TRANSACTION_TOTAL_RECEIPT_BYTES,
                )
            }

            val maxBytesForThisFile =
                minOf(PassbookReceiptVaultCrypto.MAX_RECEIPT_FILE_BYTES.toLong(), remainingBudgetBytes).toInt()

            val rawBytes =
                try {
                    val stream = openInputStream() ?: return@withContext PassbookReceiptAttachResult.ReadOrWriteFailed
                    val readCap =
                        if (normalizedMime == PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF) {
                            maxBytesForThisFile + 1
                        } else {
                            MAX_SOURCE_IMAGE_READ_BYTES
                        }
                    stream.use { readBoundedBytes(it, readCap) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    return@withContext PassbookReceiptAttachResult.ReadOrWriteFailed
                }

            if (rawBytes.isEmpty()) {
                return@withContext PassbookReceiptAttachResult.EmptyFile
            }

            val prepared =
                if (normalizedMime == PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF) {
                    preparePdfPayload(rawBytes, maxBytesForThisFile, remainingBudgetBytes)
                } else {
                    prepareImagePayload(rawBytes, normalizedMime, maxBytesForThisFile, remainingBudgetBytes)
                }

            val payload =
                when (prepared) {
                    is PreparedReceiptPayload.Error -> return@withContext prepared.result
                    is PreparedReceiptPayload.Ready -> prepared
                }

            val attachmentId = "rcpt_${UUID.randomUUID().toString().replace("-", "")}"
            val sanitizedName = sanitizeReceiptDisplayName(displayName, payload.mimeType)
            val stored =
                try {
                    vaultCrypto.encryptAndStore(
                        attachmentId = attachmentId,
                        mimeType = payload.mimeType,
                        plaintextBytes = payload.bytes,
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    return@withContext PassbookReceiptAttachResult.ReadOrWriteFailed
                }

            val entity =
                PassbookReceiptAttachmentEntity(
                    attachmentId = attachmentId,
                    transactionId = cleanTransactionId,
                    displayName = sanitizedName,
                    mimeType = payload.mimeType,
                    relativeFilePath = stored.relativeFilePath,
                    plaintextByteSize = stored.plaintextByteSize,
                    encryptedByteSize = stored.encryptedByteSize,
                    sha256Hex = stored.sha256Hex,
                    imageWidth = payload.imageWidth,
                    imageHeight = payload.imageHeight,
                    pageCount = payload.pageCount,
                    createdAtEpochMillis = nowEpochMillis,
                    updatedAtEpochMillis = nowEpochMillis,
                )

            try {
                dao.upsert(entity)
            } catch (e: CancellationException) {
                vaultCrypto.deleteReceiptFile(stored.relativeFilePath)
                throw e
            } catch (_: Exception) {
                vaultCrypto.deleteReceiptFile(stored.relativeFilePath)
                return@withContext PassbookReceiptAttachResult.ReadOrWriteFailed
            }

            PassbookReceiptAttachResult.Success(entity.toDomain())
        }

    suspend fun decryptAttachmentBytes(attachment: PassbookReceiptAttachment): Result<ByteArray> =
        withContext(ioDispatcher) {
            runCatching {
                vaultCrypto.decryptReceipt(
                    relativeFilePath = attachment.relativeFilePath,
                    attachmentId = attachment.attachmentId,
                    mimeType = attachment.mimeType,
                    expectedSha256Hex = attachment.sha256Hex,
                )
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
            }
        }

    /**
     * Deletes both the encrypted receipt file on disk and its Room metadata row without
     * leaving orphan files or dangling index entries.
     */
    suspend fun deleteAttachment(attachmentId: String): Boolean = deleteAttachmentAndReturnTransactionId(attachmentId) != null

    /**
     * Looks up [attachmentId] by primary key, deletes both the encrypted receipt file on disk
     * and its Room metadata row, and returns the associated transaction ID when deleted.
     */
    suspend fun deleteAttachmentAndReturnTransactionId(attachmentId: String): String? =
        withContext(ioDispatcher) {
            val existing = dao.getById(attachmentId) ?: return@withContext null
            vaultCrypto.deleteReceiptFile(existing.relativeFilePath)
            if (dao.deleteById(attachmentId) > 0) existing.transactionId else null
        }

    /**
     * Deletes every encrypted receipt file on disk and every Room metadata row associated with
     * [transactionId]. Runs idempotently when no attachments exist or files are already absent.
     *
     * @return number of Room metadata rows deleted.
     */
    suspend fun deleteAttachmentsForTransaction(transactionId: String): Int =
        withContext(ioDispatcher) {
            val cleanTransactionId = transactionId.trim()
            if (cleanTransactionId.isEmpty()) return@withContext 0
            deleteAttachmentsForNormalizedTransactionId(cleanTransactionId)
        }

    /**
     * Deletes every encrypted receipt file on disk and every Room metadata row associated with
     * each transaction ID in [transactionIds]. Runs idempotently for empty inputs, missing
     * files on disk, or transactions without attachments.
     *
     * @return total number of Room metadata rows deleted.
     */
    suspend fun deleteAttachmentsForTransactions(transactionIds: Collection<String>): Int =
        withContext(ioDispatcher) {
            val normalizedIds =
                transactionIds
                    .asSequence()
                    .map(String::trim)
                    .filter(String::isNotEmpty)
                    .distinct()
                    .toList()
            if (normalizedIds.isEmpty()) return@withContext 0
            var deletedRows = 0
            for (chunk in normalizedIds.chunked(BULK_TRANSACTION_QUERY_CHUNK_SIZE)) {
                currentCoroutineContext().ensureActive()
                val existing = dao.getByTransactionIds(chunk)
                if (existing.isEmpty()) continue
                for (attachment in existing) {
                    vaultCrypto.deleteReceiptFile(attachment.relativeFilePath)
                }
                deletedRows += dao.deleteByTransactionIds(chunk)
            }
            deletedRows
        }

    private suspend fun deleteAttachmentsForNormalizedTransactionId(cleanTransactionId: String): Int {
        val existing = dao.getByTransactionIdSnapshot(cleanTransactionId)
        if (existing.isEmpty()) return 0
        for (attachment in existing) {
            vaultCrypto.deleteReceiptFile(attachment.relativeFilePath)
        }
        return dao.deleteByTransactionId(cleanTransactionId)
    }

    private fun preparePdfPayload(
        rawBytes: ByteArray,
        maxBytesForThisFile: Int,
        remainingBudgetBytes: Long,
    ): PreparedReceiptPayload {
        if (rawBytes.size > maxBytesForThisFile) {
            return if (rawBytes.size <= PassbookReceiptVaultCrypto.MAX_RECEIPT_FILE_BYTES &&
                rawBytes.size.toLong() > remainingBudgetBytes
            ) {
                PreparedReceiptPayload.Error(
                    PassbookReceiptAttachResult.TransactionSizeLimitReached(
                        maxTotalBytes = PassbookReceiptVaultCrypto.MAX_TRANSACTION_TOTAL_RECEIPT_BYTES,
                    ),
                )
            } else {
                PreparedReceiptPayload.Error(
                    PassbookReceiptAttachResult.FileTooLarge(
                        maxBytes = PassbookReceiptVaultCrypto.MAX_RECEIPT_FILE_BYTES,
                    ),
                )
            }
        }
        if (!hasPdfMagicHeader(rawBytes)) {
            return PreparedReceiptPayload.Error(
                PassbookReceiptAttachResult.UnsupportedFormat(PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF),
            )
        }
        val pageCount = inspectPdfPageCount(rawBytes)
        return PreparedReceiptPayload.Ready(
            bytes = rawBytes,
            mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
            imageWidth = null,
            imageHeight = null,
            pageCount = pageCount,
        )
    }

    @Suppress("ReturnCount", "LongMethod")
    private fun prepareImagePayload(
        rawBytes: ByteArray,
        mimeType: String,
        maxBytesForThisFile: Int,
        remainingBudgetBytes: Long,
    ): PreparedReceiptPayload {
        val bounds =
            BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
        val srcWidth = bounds.outWidth
        val srcHeight = bounds.outHeight

        // If the file is already within budget and reasonable dimensions, store as-is without
        // re-encoding loss (also keeps Robolectric/synthetic image tests deterministic).
        val dimensionsWithinLimit =
            srcWidth <= 0 || (srcWidth <= MAX_IMAGE_DIMENSION_PX && srcHeight <= MAX_IMAGE_DIMENSION_PX)
        if (rawBytes.size <= maxBytesForThisFile && dimensionsWithinLimit) {
            return PreparedReceiptPayload.Ready(
                bytes = rawBytes,
                mimeType = mimeType,
                imageWidth = srcWidth.takeIf { it > 0 },
                imageHeight = srcHeight.takeIf { it > 0 },
                pageCount = null,
            )
        }

        if (srcWidth <= 0 || srcHeight <= 0) {
            return if (rawBytes.size > PassbookReceiptVaultCrypto.MAX_RECEIPT_FILE_BYTES) {
                PreparedReceiptPayload.Error(
                    PassbookReceiptAttachResult.FileTooLarge(PassbookReceiptVaultCrypto.MAX_RECEIPT_FILE_BYTES),
                )
            } else {
                PreparedReceiptPayload.Error(
                    PassbookReceiptAttachResult.TransactionSizeLimitReached(
                        PassbookReceiptVaultCrypto.MAX_TRANSACTION_TOTAL_RECEIPT_BYTES,
                    ),
                )
            }
        }

        val sampleSize = calculateInSampleSize(srcWidth, srcHeight, MAX_IMAGE_DIMENSION_PX)
        val decodeOptions =
            BitmapFactory.Options().apply {
                inSampleSize = sampleSize
            }
        val bitmap =
            BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOptions)
                ?: return PreparedReceiptPayload.Error(PassbookReceiptAttachResult.ReadOrWriteFailed)

        return try {
            val compressed = compressBitmapToBudget(bitmap, mimeType, maxBytesForThisFile)
            if (compressed == null) {
                val error =
                    if (remainingBudgetBytes < PassbookReceiptVaultCrypto.MAX_RECEIPT_FILE_BYTES.toLong()) {
                        PassbookReceiptAttachResult.TransactionSizeLimitReached(
                            PassbookReceiptVaultCrypto.MAX_TRANSACTION_TOTAL_RECEIPT_BYTES,
                        )
                    } else {
                        PassbookReceiptAttachResult.FileTooLarge(PassbookReceiptVaultCrypto.MAX_RECEIPT_FILE_BYTES)
                    }
                PreparedReceiptPayload.Error(error)
            } else {
                PreparedReceiptPayload.Ready(
                    bytes = compressed.first,
                    mimeType = compressed.second,
                    imageWidth = bitmap.width.takeIf { it > 0 },
                    imageHeight = bitmap.height.takeIf { it > 0 },
                    pageCount = null,
                )
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun compressBitmapToBudget(
        bitmap: Bitmap,
        preferredMime: String,
        maxBytes: Int,
    ): Pair<ByteArray, String>? {
        val (format, outputMime) =
            when (preferredMime) {
                PassbookReceiptVaultCrypto.MIME_IMAGE_WEBP -> {
                    val webpFormat =
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            Bitmap.CompressFormat.WEBP_LOSSY
                        } else {
                            @Suppress("DEPRECATION")
                            Bitmap.CompressFormat.WEBP
                        }
                    webpFormat to PassbookReceiptVaultCrypto.MIME_IMAGE_WEBP
                }
                else -> Bitmap.CompressFormat.JPEG to PassbookReceiptVaultCrypto.MIME_IMAGE_JPEG
            }

        for (quality in IMAGE_COMPRESSION_QUALITIES) {
            val out = ByteArrayOutputStream()
            val ok = bitmap.compress(format, quality, out)
            if (ok) {
                val bytes = out.toByteArray()
                if (bytes.isNotEmpty() && bytes.size <= maxBytes) {
                    return bytes to outputMime
                }
            }
        }
        return null
    }

    private fun inspectPdfPageCount(pdfBytes: ByteArray): Int? {
        var tempFile: File? = null
        return try {
            val cacheDir = File(context.cacheDir, "receipt_pdf_inspect").apply { mkdirs() }
            tempFile = File.createTempFile("inspect_", ".pdf", cacheDir)
            tempFile.writeBytes(pdfBytes)
            ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    renderer.pageCount.takeIf { it > 0 }
                }
            }
        } catch (_: Throwable) {
            null
        } finally {
            tempFile?.delete()
        }
    }

    private sealed interface PreparedReceiptPayload {
        data class Ready(
            val bytes: ByteArray,
            val mimeType: String,
            val imageWidth: Int?,
            val imageHeight: Int?,
            val pageCount: Int?,
        ) : PreparedReceiptPayload

        data class Error(
            val result: PassbookReceiptAttachResult,
        ) : PreparedReceiptPayload
    }

    companion object {
        internal const val BULK_TRANSACTION_QUERY_CHUNK_SIZE: Int = 200
        private const val MAX_SOURCE_IMAGE_READ_BYTES: Int = 16 * 1024 * 1024
        private const val MAX_IMAGE_DIMENSION_PX: Int = 2048
        private val IMAGE_COMPRESSION_QUALITIES = intArrayOf(88, 76, 64, 52, 40, 30)
        private val PDF_MAGIC = "%PDF-".encodeToByteArray()

        internal fun resolveSupportedMimeType(
            mimeType: String,
            displayName: String,
        ): String? {
            val clean = mimeType.trim().lowercase(Locale.ROOT)
            if (clean in PassbookReceiptVaultCrypto.SUPPORTED_MIME_TYPES) return clean
            if (clean == "image/jpg") return PassbookReceiptVaultCrypto.MIME_IMAGE_JPEG
            val ext = displayName.substringAfterLast('.', "").trim().lowercase(Locale.ROOT)
            return when (ext) {
                "jpg", "jpeg" -> PassbookReceiptVaultCrypto.MIME_IMAGE_JPEG
                "png" -> PassbookReceiptVaultCrypto.MIME_IMAGE_PNG
                "webp" -> PassbookReceiptVaultCrypto.MIME_IMAGE_WEBP
                "pdf" -> PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF
                else -> null
            }
        }

        internal fun hasPdfMagicHeader(bytes: ByteArray): Boolean {
            if (bytes.size < PDF_MAGIC.size) return false
            for (i in PDF_MAGIC.indices) {
                if (bytes[i] != PDF_MAGIC[i]) return false
            }
            return true
        }

        internal fun sanitizeReceiptDisplayName(
            rawName: String,
            mimeType: String,
        ): String {
            val trimmed =
                rawName
                    .replace('\\', '/')
                    .substringAfterLast('/')
                    .replace(Regex("[\\r\\n\\t\\u0000]"), " ")
                    .trim()
                    .take(80)
            if (trimmed.isNotEmpty()) return trimmed
            return when (mimeType) {
                PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF -> "receipt.pdf"
                PassbookReceiptVaultCrypto.MIME_IMAGE_PNG -> "receipt.png"
                PassbookReceiptVaultCrypto.MIME_IMAGE_WEBP -> "receipt.webp"
                else -> "receipt.jpg"
            }
        }

        private fun readBoundedBytes(
            input: InputStream,
            maxBytes: Int,
        ): ByteArray {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            var total = 0
            while (total < maxBytes) {
                val toRead = minOf(buffer.size, maxBytes - total)
                val read = input.read(buffer, 0, toRead)
                if (read <= 0) break
                out.write(buffer, 0, read)
                total += read
            }
            return out.toByteArray()
        }

        private fun calculateInSampleSize(
            width: Int,
            height: Int,
            maxDim: Int,
        ): Int {
            var sample = 1
            var w = width
            var h = height
            while (w / 2 >= maxDim || h / 2 >= maxDim) {
                sample *= 2
                w /= 2
                h /= 2
            }
            return sample
        }
    }
}
