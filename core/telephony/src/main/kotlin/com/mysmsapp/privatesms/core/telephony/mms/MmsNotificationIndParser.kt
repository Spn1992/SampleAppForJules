package com.mysmsapp.privatesms.core.telephony.mms

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAddress
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsDecodeResult
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsDecoderLimits
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsEncodedText
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsMessageClass
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsPduCodec
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsVersion
import com.mysmsapp.privatesms.core.telephony.mms.codec.NotificationIndPdu
import java.io.File
import java.io.FileNotFoundException

/**
 * Parsed OMA MMS `m-notification.ind` (`0x82`) WAP push header metadata.
 */
data class MmsNotificationInd(
    val transactionId: String,
    val mmsVersion: Int = DEFAULT_MMS_VERSION_1_2,
    val fromAddress: String? = null,
    val subject: String? = null,
    val contentLocation: String,
    val messageSize: Long = 0L,
    val expiryEpochSeconds: Long = 0L,
    val messageClass: String = "personal",
    val messageId: String? = null,
    val dateSent: EpochMillis = EpochMillis.ZERO,
) {
    companion object {
        const val MESSAGE_TYPE_NOTIFICATION_IND = 0x82 // 130
        const val DEFAULT_MMS_VERSION_1_2 = 0x12 // 18
    }
}

/**
 * OMA-TS-MMS_ENC (`WAP-209-MMSEncapsulation`) adapter for inbound `WAP_PUSH_DELIVER`
 * `m-notification.ind` (`0x82`) PDUs. Delegates all binary decoding and encoding to the shared
 * bounded [MmsPduCodec] with strict [MmsDecoderLimits].
 */
object MmsNotificationIndParser {
    fun parse(
        pduBytes: ByteArray,
        receivedAtEpochSeconds: Long = System.currentTimeMillis() / 1000L,
        limits: MmsDecoderLimits = MmsDecoderLimits(),
    ): MmsNotificationInd? {
        if (pduBytes.isEmpty()) return null
        val decoded = MmsPduCodec.decode(pduBytes, limits) as? MmsDecodeResult.Success ?: return null
        val pdu = decoded.pdu as? NotificationIndPdu ?: return null
        val expiryEpochSeconds =
            if (pdu.expiryIsRelative) {
                receivedAtEpochSeconds + pdu.expirySeconds
            } else {
                pdu.expirySeconds
            }
        val dateSent =
            pdu.dateEpochSeconds
                ?.takeIf { it > 0L }
                ?.let { EpochMillis.fromMmsProvider(it) }
                ?: EpochMillis.ZERO
        return MmsNotificationInd(
            transactionId = pdu.transactionId,
            mmsVersion = pdu.mmsVersion.shortIntValue,
            fromAddress = pdu.from?.address?.takeIf { it.isNotBlank() },
            subject = pdu.subject?.text?.takeIf { it.isNotBlank() },
            contentLocation = pdu.contentLocation,
            messageSize = pdu.messageSizeBytes,
            expiryEpochSeconds = expiryEpochSeconds,
            messageClass = pdu.messageClass.tokenName,
            messageId = pdu.messageId?.takeIf { it.isNotBlank() },
            dateSent = dateSent,
        )
    }

    /**
     * Encodes an OMA `m-notification.ind` (`0x82`) binary PDU via [MmsPduCodec] for deterministic
     * round-trip verification and Robolectric `WAP_PUSH_DELIVER` broadcast testing.
     */
    fun encode(notificationInd: MmsNotificationInd): ByteArray {
        val version = MmsVersion.fromWireOctet(0x80 or (notificationInd.mmsVersion and 0x7F))
        val sentSeconds = notificationInd.dateSent.toMmsProviderSeconds().takeIf { it > 0L }
        val pdu =
            NotificationIndPdu(
                transactionId = notificationInd.transactionId,
                mmsVersion = version,
                from =
                    notificationInd.fromAddress
                        ?.takeIf { it.isNotBlank() }
                        ?.let { MmsAddress.fromWireEncodedText(MmsEncodedText(it)) },
                subject =
                    notificationInd.subject
                        ?.takeIf { it.isNotBlank() }
                        ?.let { MmsEncodedText(it) },
                messageClass = MmsMessageClass.fromToken(notificationInd.messageClass),
                messageSizeBytes = notificationInd.messageSize.coerceAtLeast(0L),
                expirySeconds = notificationInd.expiryEpochSeconds,
                expiryIsRelative = false,
                contentLocation = notificationInd.contentLocation,
                messageId = notificationInd.messageId?.takeIf { it.isNotBlank() },
                dateEpochSeconds = sentSeconds,
            )
        return MmsPduCodec.encode(pdu)
    }
}

/**
 * Unexported internal `ContentProvider` supplying `content://<applicationId>.mms.staging/<name>`
 * file descriptors to Android's system `SmsManager.downloadMultimediaMessage` service without
 * exposing `file://` URIs or requiring external storage permissions.
 */
class MmsStagingProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun openFile(
        uri: Uri,
        mode: String,
    ): ParcelFileDescriptor {
        val ctx = context ?: throw FileNotFoundException("Provider context unavailable")
        val target = resolveSafeStagingFile(ctx, uri)
        target.parentFile?.mkdirs()
        if (!target.exists()) {
            target.createNewFile()
        }
        val pfdMode = ParcelFileDescriptor.parseMode(mode)
        return ParcelFileDescriptor.open(target, pfdMode)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String = "application/vnd.wap.mms-message"

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri? = null

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int {
        val ctx = context ?: return 0
        val file = runCatching { resolveSafeStagingFile(ctx, uri) }.getOrNull() ?: return 0
        return if (file.exists() && file.delete()) 1 else 0
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    companion object {
        private const val STAGING_SUBDIR = "mms_staging"
        private val SAFE_NAME_REGEX = Regex("^[A-Za-z0-9._-]+$")

        fun authorityFor(context: Context): String = "${context.packageName}.mms.staging"

        fun createStagingUri(
            context: Context,
            mmsId: Long,
        ): Uri {
            val fileName = "mms_download_$mmsId.pdu"
            val dir = File(context.cacheDir, STAGING_SUBDIR).apply { mkdirs() }
            val file = File(dir, fileName)
            if (!file.exists()) {
                runCatching { file.createNewFile() }
            }
            return Uri
                .Builder()
                .scheme("content")
                .authority(authorityFor(context))
                .appendPath(fileName)
                .build()
        }

        internal fun resolveSafeStagingFile(
            context: Context,
            uri: Uri,
        ): File {
            val name =
                uri.lastPathSegment
                    ?.takeIf { SAFE_NAME_REGEX.matches(it) && !it.contains("..") }
                    ?: throw FileNotFoundException("Rejected unsafe MMS staging URI segment")
            val dir = File(context.cacheDir, STAGING_SUBDIR)
            return File(dir, name)
        }
    }
}
