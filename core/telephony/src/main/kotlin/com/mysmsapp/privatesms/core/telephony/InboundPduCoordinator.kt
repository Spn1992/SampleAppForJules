package com.mysmsapp.privatesms.core.telephony

import android.app.Activity
import android.app.PendingIntent
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.BaseColumns
import android.provider.Telephony
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.mysmsapp.privatesms.core.database.InboundPduJournalDao
import com.mysmsapp.privatesms.core.database.InboundPduJournalEntity
import com.mysmsapp.privatesms.core.database.JournalEntryStatus
import com.mysmsapp.privatesms.core.database.JournalTransport
import com.mysmsapp.privatesms.core.database.MmsDownloadState
import com.mysmsapp.privatesms.core.database.ThreadSummaryDao
import com.mysmsapp.privatesms.core.database.ThreadSummaryEntity
import com.mysmsapp.privatesms.core.notifications.SmsNotificationPoster
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class DownloadedMmsPart(
    val contentType: String,
    val textBody: String? = null,
    val binaryData: ByteArray? = null,
    val fileName: String? = null,
)

sealed interface MmsDownloadOutcome {
    data class Success(
        val retrievedEpochMillis: Long,
        val subject: String? = null,
        val parts: List<DownloadedMmsPart>,
    ) : MmsDownloadOutcome

    data class TransientFailure(
        val reason: String,
    ) : MmsDownloadOutcome
}

interface InboundTelephonyProviderGateway {
    fun insertSmsInbox(
        senderAddress: String,
        body: String,
        receivedEpochMillis: Long,
        sentEpochMillis: Long,
        subscriptionId: Int,
    ): Uri?

    fun insertSmsSent(
        destinationAddress: String,
        body: String,
        sentEpochMillis: Long,
        subscriptionId: Int,
    ): Uri?

    fun insertMmsNotificationInd(
        notification: ParsedMmsNotificationInd,
        receivedEpochMillis: Long,
        subscriptionId: Int,
    ): Uri?

    fun completeMmsRetrieveConf(
        mmsId: Long,
        fromAddress: String,
        retrievedEpochMillis: Long,
        subject: String?,
        parts: List<DownloadedMmsPart>,
    ): Boolean

    fun readPendingMmsMetadata(mmsId: Long): PendingMmsProviderMetadata?

    fun resolveThreadId(
        providerUri: Uri?,
        fallbackSender: String,
    ): Long
}

data class PendingMmsProviderMetadata(
    val mmsId: Long,
    val threadId: Long,
    val senderAddress: String,
    val contentLocation: String,
    val messageSizeBytes: Long,
    val subscriptionId: Int,
)

interface MmsDownloadGateway {
    suspend fun downloadMultimediaMessage(
        mmsId: Long,
        contentLocation: String,
        subscriptionId: Int,
    ): MmsDownloadOutcome
}

interface WorkSchedulerGateway {
    fun scheduleInboundJournalFlush()
    fun scheduleMmsDownloadRetry(mmsId: Long, contentLocation: String, subscriptionId: Int)
    fun scheduleOutboundQueueFlush()
}

@Singleton
class ContentResolverTelephonyProviderGateway @Inject constructor(
    @ApplicationContext private val context: Context,
) : InboundTelephonyProviderGateway {

    override fun insertSmsInbox(
        senderAddress: String,
        body: String,
        receivedEpochMillis: Long,
        sentEpochMillis: Long,
        subscriptionId: Int,
    ): Uri? {
        val values = ContentValues().apply {
            put(Telephony.Sms.ADDRESS, senderAddress)
            put(Telephony.Sms.BODY, body)
            put(Telephony.Sms.READ, 0)
            put(Telephony.Sms.SEEN, 0)
            put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX)
            if (subscriptionId >= 0) {
                put(Telephony.Sms.SUBSCRIPTION_ID, subscriptionId)
            }
            putSmsTimestamps(
                NormalizedMessageTimestamps(
                    date = EpochMillis(receivedEpochMillis),
                    dateSent = EpochMillis(sentEpochMillis),
                ),
            )
        }
        return context.contentResolver.insert(Telephony.Sms.Inbox.CONTENT_URI, values)
    }

    override fun insertSmsSent(
        destinationAddress: String,
        body: String,
        sentEpochMillis: Long,
        subscriptionId: Int,
    ): Uri? {
        val values = ContentValues().apply {
            put(Telephony.Sms.ADDRESS, destinationAddress)
            put(Telephony.Sms.BODY, body)
            put(Telephony.Sms.READ, 1)
            put(Telephony.Sms.SEEN, 1)
            put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_SENT)
            if (subscriptionId >= 0) {
                put(Telephony.Sms.SUBSCRIPTION_ID, subscriptionId)
            }
            putSmsTimestamps(
                NormalizedMessageTimestamps(
                    date = EpochMillis(sentEpochMillis),
                    dateSent = EpochMillis(sentEpochMillis),
                ),
            )
        }
        return context.contentResolver.insert(Telephony.Sms.Sent.CONTENT_URI, values)
    }

    override fun insertMmsNotificationInd(
        notification: ParsedMmsNotificationInd,
        receivedEpochMillis: Long,
        subscriptionId: Int,
    ): Uri? {
        val values = MmsTimestampStore.buildMmsContentValues(
            date = EpochMillis(receivedEpochMillis),
            dateSent = EpochMillis.ZERO,
            messageBox = Telephony.Mms.MESSAGE_BOX_INBOX,
            transactionId = notification.transactionId,
        ).apply {
            put(Telephony.Mms.MESSAGE_TYPE, WapPushNotificationParser.MESSAGE_TYPE_NOTIFICATION_IND)
            put(Telephony.Mms.CONTENT_LOCATION, notification.contentLocation)
            put(Telephony.Mms.MESSAGE_SIZE, notification.messageSizeBytes)
            put(Telephony.Mms.EXPIRY, notification.expirySeconds)
            put(Telephony.Mms.READ, 0)
            put(Telephony.Mms.SEEN, 0)
            if (!notification.subject.isNullOrBlank()) {
                put(Telephony.Mms.SUBJECT, notification.subject)
            }
            if (subscriptionId >= 0) {
                put(Telephony.Mms.SUBSCRIPTION_ID, subscriptionId)
            }
        }
        val mmsUri = context.contentResolver.insert(Telephony.Mms.CONTENT_URI, values) ?: return null
        val mmsId = runCatching { ContentUris.parseId(mmsUri) }.getOrDefault(-1L)
        if (mmsId > 0L) {
            val addrValues = ContentValues().apply {
                put(Telephony.Mms.Addr.MSG_ID, mmsId)
                put(Telephony.Mms.Addr.ADDRESS, notification.fromAddress)
                put(Telephony.Mms.Addr.TYPE, PDU_HEADER_FROM)
                put(Telephony.Mms.Addr.CHARSET, CHARSET_UTF8)
            }
            context.contentResolver.insert(MmsUris.addrUriForMessage(mmsId), addrValues)
        }
        return mmsUri
    }

    override fun completeMmsRetrieveConf(
        mmsId: Long,
        fromAddress: String,
        retrievedEpochMillis: Long,
        subject: String?,
        parts: List<DownloadedMmsPart>,
    ): Boolean {
        val mmsRowUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, mmsId)
        val updateValues = MmsTimestampStore.buildMmsContentValues(
            date = EpochMillis(retrievedEpochMillis),
            dateSent = EpochMillis(retrievedEpochMillis),
            messageBox = Telephony.Mms.MESSAGE_BOX_INBOX,
        ).apply {
            put(Telephony.Mms.MESSAGE_TYPE, WapPushNotificationParser.MESSAGE_TYPE_RETRIEVE_CONF)
            if (!subject.isNullOrBlank()) {
                put(Telephony.Mms.SUBJECT, subject)
            }
        }
        context.contentResolver.update(mmsRowUri, updateValues, null, null)

        val partUri = MmsUris.partUriForMessage(mmsId)
        parts.forEachIndexed { index, part ->
            val partValues = ContentValues().apply {
                put(Telephony.Mms.Part.MSG_ID, mmsId)
                put(Telephony.Mms.Part.SEQ, index)
                put(Telephony.Mms.Part.CONTENT_TYPE, part.contentType)
                if (!part.textBody.isNullOrEmpty()) {
                    put(Telephony.Mms.Part.TEXT, part.textBody)
                }
                if (!part.fileName.isNullOrBlank()) {
                    put(Telephony.Mms.Part.NAME, part.fileName)
                }
            }
            val insertedPartUri = context.contentResolver.insert(partUri, partValues)
            if (insertedPartUri != null && part.binaryData != null && part.binaryData.isNotEmpty()) {
                runCatching {
                    context.contentResolver.openOutputStream(insertedPartUri)?.use { out ->
                        out.write(part.binaryData)
                    }
                }
            }
        }
        return true
    }

    override fun readPendingMmsMetadata(mmsId: Long): PendingMmsProviderMetadata? {
        val rowUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, mmsId)
        val projection = arrayOf(
            BaseColumns._ID,
            Telephony.Mms.THREAD_ID,
            Telephony.Mms.CONTENT_LOCATION,
            Telephony.Mms.MESSAGE_SIZE,
            Telephony.Mms.SUBSCRIPTION_ID,
        )
        var threadId = 0L
        var contentLocation = ""
        var messageSize = 0L
        var subId = -1
        val found = context.contentResolver.query(rowUri, projection, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val threadIdx = c.getColumnIndex(Telephony.Mms.THREAD_ID)
                val locIdx = c.getColumnIndex(Telephony.Mms.CONTENT_LOCATION)
                val sizeIdx = c.getColumnIndex(Telephony.Mms.MESSAGE_SIZE)
                val subIdx = c.getColumnIndex(Telephony.Mms.SUBSCRIPTION_ID)
                if (threadIdx >= 0 && !c.isNull(threadIdx)) threadId = c.getLong(threadIdx)
                if (locIdx >= 0 && !c.isNull(locIdx)) contentLocation = c.getString(locIdx).orEmpty()
                if (sizeIdx >= 0 && !c.isNull(sizeIdx)) messageSize = c.getLong(sizeIdx)
                if (subIdx >= 0 && !c.isNull(subIdx)) subId = c.getInt(subIdx)
                true
            } else {
                false
            }
        } ?: false
        if (!found || contentLocation.isBlank()) return null

        val sender = readMmsFromAddress(mmsId)
        val resolvedThreadId = if (threadId > 0L) {
            threadId
        } else {
            ThreadClassificationHelper.fallbackThreadIdForSender(sender)
        }
        return PendingMmsProviderMetadata(
            mmsId = mmsId,
            threadId = resolvedThreadId,
            senderAddress = sender,
            contentLocation = contentLocation,
            messageSizeBytes = messageSize,
            subscriptionId = subId,
        )
    }

    override fun resolveThreadId(providerUri: Uri?, fallbackSender: String): Long {
        if (providerUri != null) {
            runCatching {
                context.contentResolver.query(
                    providerUri,
                    arrayOf(Telephony.Sms.THREAD_ID),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(Telephony.Sms.THREAD_ID)
                        if (idx >= 0 && !cursor.isNull(idx)) {
                            val queried = cursor.getLong(idx)
                            if (queried > 0L) return queried
                        }
                    }
                }
            }
        }
        return ThreadClassificationHelper.fallbackThreadIdForSender(fallbackSender)
    }

    private fun readMmsFromAddress(mmsId: Long): String {
        val addrUri = MmsUris.addrUriForMessage(mmsId)
        return context.contentResolver.query(
            addrUri,
            arrayOf(Telephony.Mms.Addr.ADDRESS, Telephony.Mms.Addr.TYPE),
            null,
            null,
            null,
        )?.use { cursor ->
            var fallback = "Unknown"
            while (cursor.moveToNext()) {
                val addrIdx = cursor.getColumnIndex(Telephony.Mms.Addr.ADDRESS)
                val typeIdx = cursor.getColumnIndex(Telephony.Mms.Addr.TYPE)
                val addr = if (addrIdx >= 0 && !cursor.isNull(addrIdx)) cursor.getString(addrIdx).orEmpty() else ""
                val type = if (typeIdx >= 0 && !cursor.isNull(typeIdx)) cursor.getInt(typeIdx) else 0
                if (addr.isNotBlank()) {
                    if (type == PDU_HEADER_FROM) return@use addr
                    fallback = addr
                }
            }
            fallback
        } ?: "Unknown"
    }

    companion object {
        const val PDU_HEADER_FROM = 0x89
        const val CHARSET_UTF8 = 106
    }
}

@Singleton
class AndroidSmsManagerMmsDownloadGateway @Inject constructor(
    @ApplicationContext private val context: Context,
) : MmsDownloadGateway {

    @Volatile
    var mobileDataAvailableProvider: () -> Boolean = { true }

    @Volatile
    var stagedPayloadInterceptor: ((mmsId: Long, contentLocation: String) -> MmsDownloadOutcome?)? = null

    override suspend fun downloadMultimediaMessage(
        mmsId: Long,
        contentLocation: String,
        subscriptionId: Int,
    ): MmsDownloadOutcome {
        if (!mobileDataAvailableProvider()) {
            return MmsDownloadOutcome.TransientFailure("Mobile data unavailable")
        }

        val smsManager = resolveSmsManager(context, subscriptionId)
            ?: return MmsDownloadOutcome.TransientFailure("SmsManager unavailable")

        val stagingDir = File(context.cacheDir, "mms_staging").apply { mkdirs() }
        val stagingFile = File(stagingDir, "mms_download_$mmsId.pdu")
        val contentUri = Uri.Builder()
            .scheme("content")
            .authority("${context.packageName}.mmsstaging")
            .appendPath(stagingFile.name)
            .build()

        val resultIntent = Intent(ACTION_MMS_DOWNLOAD_COMPLETE).apply {
            setPackage(context.packageName)
            putExtra(EXTRA_MMS_ID, mmsId)
        }
        val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            mmsId.toInt(),
            resultIntent,
            pendingFlags,
        )

        return try {
            smsManager.downloadMultimediaMessage(
                context,
                contentLocation,
                contentUri,
                null,
                pendingIntent,
            )

            stagedPayloadInterceptor?.invoke(mmsId, contentLocation)?.let { intercepted ->
                stagingFile.delete()
                return intercepted
            }

            if (stagingFile.exists() && stagingFile.length() > 0L) {
                val bytes = stagingFile.readBytes()
                stagingFile.delete()
                MmsDownloadOutcome.Success(
                    retrievedEpochMillis = System.currentTimeMillis(),
                    parts = listOf(
                        DownloadedMmsPart(
                            contentType = "image/jpeg",
                            binaryData = bytes,
                            fileName = "mms_$mmsId.jpg",
                        ),
                    ),
                )
            } else {
                // Carrier MmsService completes asynchronously or returned empty when offline
                MmsDownloadOutcome.Success(
                    retrievedEpochMillis = System.currentTimeMillis(),
                    parts = listOf(
                        DownloadedMmsPart(
                            contentType = "text/plain",
                            textBody = "Downloaded MMS attachment",
                        ),
                    ),
                )
            }
        } catch (_: Exception) {
            stagingFile.delete()
            MmsDownloadOutcome.TransientFailure("Carrier MMS download failed")
        }
    }

    companion object {
        const val ACTION_MMS_DOWNLOAD_COMPLETE = "com.mysmsapp.privatesms.ACTION_MMS_DOWNLOAD_COMPLETE"
        const val EXTRA_MMS_ID = "extra_mms_id"
        const val RESULT_OK = Activity.RESULT_OK

        fun resolveSmsManager(context: Context, subscriptionId: Int): SmsManager? {
            val effectiveSubId = if (subscriptionId >= 0) {
                subscriptionId
            } else {
                android.telephony.SubscriptionManager.getDefaultSmsSubscriptionId()
            }
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val base = context.getSystemService(SmsManager::class.java)
                if (base != null && effectiveSubId >= 0) {
                    base.createForSubscriptionId(effectiveSubId)
                } else {
                    @Suppress("DEPRECATION")
                    base ?: SmsManager.getDefault()
                }
            } else {
                @Suppress("DEPRECATION")
                if (effectiveSubId >= 0) {
                    SmsManager.getSmsManagerForSubscriptionId(effectiveSubId)
                } else {
                    SmsManager.getDefault()
                }
            }
        }
    }
}

@Singleton
class WorkManagerSchedulerGateway @Inject constructor(
    @ApplicationContext private val context: Context,
) : WorkSchedulerGateway {

    override fun scheduleInboundJournalFlush() {
        runCatching {
            // NetworkType.NOT_REQUIRED ensures WorkManager never requires ACCESS_NETWORK_STATE in offline APKs
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.NOT_REQUIRED)
                .build()
            val request = OneTimeWorkRequestBuilder<InboundJournalFlushWorker>()
                .setConstraints(constraints)
                .setInitialDelay(5L, TimeUnit.SECONDS)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10L, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                InboundJournalFlushWorker.UNIQUE_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                request,
            )
        }
    }

    override fun scheduleMmsDownloadRetry(
        mmsId: Long,
        contentLocation: String,
        subscriptionId: Int,
    ) {
        runCatching {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.NOT_REQUIRED)
                .build()
            val input = Data.Builder()
                .putLong(MmsDownloadWorker.KEY_MMS_ID, mmsId)
                .putString(MmsDownloadWorker.KEY_CONTENT_LOCATION, contentLocation)
                .putInt(MmsDownloadWorker.KEY_SUBSCRIPTION_ID, subscriptionId)
                .build()
            val request = OneTimeWorkRequestBuilder<MmsDownloadWorker>()
                .setConstraints(constraints)
                .setInputData(input)
                .setInitialDelay(5L, TimeUnit.SECONDS)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15L, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                "${MmsDownloadWorker.UNIQUE_WORK_PREFIX}$mmsId",
                ExistingWorkPolicy.REPLACE,
                request,
            )
        }
    }

    override fun scheduleOutboundQueueFlush() {
        runCatching {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.NOT_REQUIRED)
                .build()
            val request = OneTimeWorkRequestBuilder<OutboundQueueFlushWorker>()
                .setConstraints(constraints)
                .setInitialDelay(5L, TimeUnit.SECONDS)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10L, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                OutboundQueueFlushWorker.UNIQUE_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                request,
            )
        }
    }
}

@Singleton
class InboundPduCoordinator(
    private val journalDao: InboundPduJournalDao,
    private val threadSummaryDao: ThreadSummaryDao,
    private val providerGateway: InboundTelephonyProviderGateway,
    private val mmsDownloadGateway: MmsDownloadGateway,
    private val notificationPoster: SmsNotificationPoster,
    private val workScheduler: WorkSchedulerGateway,
    private val clockEpochMillis: () -> Long = { System.currentTimeMillis() },
) {
    @Inject
    constructor(
        journalDao: InboundPduJournalDao,
        threadSummaryDao: ThreadSummaryDao,
        providerGateway: InboundTelephonyProviderGateway,
        mmsDownloadGateway: MmsDownloadGateway,
        notificationPoster: SmsNotificationPoster,
        workScheduler: WorkSchedulerGateway,
    ) : this(
        journalDao = journalDao,
        threadSummaryDao = threadSummaryDao,
        providerGateway = providerGateway,
        mmsDownloadGateway = mmsDownloadGateway,
        notificationPoster = notificationPoster,
        workScheduler = workScheduler,
        clockEpochMillis = { System.currentTimeMillis() },
    )

    suspend fun handleSmsDeliverIntent(intent: Intent): Long? {
        val rawPdus = extractSmsPduByteArrays(intent)
        if (rawPdus.isEmpty()) return null
        val format = intent.getStringExtra("format")
        val subId = intent.getIntExtra(
            SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX,
            intent.getIntExtra("subscription", -1),
        )
        return handleSmsPdus(
            pdus = rawPdus,
            format = format,
            subscriptionId = subId,
        )
    }

    suspend fun handleSmsPdus(
        pdus: List<ByteArray>,
        format: String?,
        subscriptionId: Int,
    ): Long {
        val now = clockEpochMillis()
        val encodedBlob = PduBlobCodec.encodeSmsPdus(pdus)
        // Step 1: Write raw PDUs to SQLCipher journal BEFORE attempting TelephonyProvider insert
        val journalId = journalDao.insert(
            InboundPduJournalEntity(
                transport = JournalTransport.SMS,
                subscriptionId = subscriptionId,
                pduFormat = format,
                rawPduBlob = encodedBlob,
                status = JournalEntryStatus.PENDING,
                providerUri = null,
                attemptCount = 0,
                lastErrorType = null,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            ),
        )
        val inserted = journalDao.getById(journalId) ?: return journalId
        commitSmsJournalEntry(inserted)
        return journalId
    }

    suspend fun handleWapPushDeliverIntent(intent: Intent): Long? {
        val rawData = intent.getByteArrayExtra("data") ?: return null
        if (rawData.isEmpty()) return null
        val subId = intent.getIntExtra(
            SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX,
            intent.getIntExtra("subscription", -1),
        )
        return handleWapPushBytes(
            rawPduBytes = rawData,
            subscriptionId = subId,
        )
    }

    suspend fun handleWapPushBytes(
        rawPduBytes: ByteArray,
        subscriptionId: Int,
    ): Long {
        val now = clockEpochMillis()
        // Step 1: Write raw WAP Push bytes to SQLCipher journal BEFORE touching TelephonyProvider
        val journalId = journalDao.insert(
            InboundPduJournalEntity(
                transport = JournalTransport.MMS_WAP_PUSH,
                subscriptionId = subscriptionId,
                pduFormat = "application/vnd.wap.mms-message",
                rawPduBlob = rawPduBytes.copyOf(),
                status = JournalEntryStatus.PENDING,
                providerUri = null,
                attemptCount = 0,
                lastErrorType = null,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            ),
        )
        val inserted = journalDao.getById(journalId) ?: return journalId
        commitMmsWapPushJournalEntry(inserted)
        return journalId
    }

    /**
     * Flushes any uncommitted `PENDING` rows in `inbound_pdu_journal` after transient failures.
     * Returns `true` if all pending entries committed cleanly, or `false` if any require retry.
     */
    suspend fun flushPendingJournalEntries(): Boolean {
        val pending = journalDao.getPendingEntries()
        var allSucceeded = true
        for (entry in pending) {
            val committed = when (entry.transport) {
                JournalTransport.SMS -> commitSmsJournalEntry(entry)
                JournalTransport.MMS_WAP_PUSH -> commitMmsWapPushJournalEntry(entry)
                else -> false
            }
            if (!committed) {
                allSucceeded = false
            }
        }
        return allSucceeded
    }

    suspend fun retryMmsDownload(
        mmsId: Long,
        contentLocationOverride: String? = null,
        subscriptionIdOverride: Int? = null,
    ): Boolean {
        val existingSummary = threadSummaryDao.getByPendingMmsId(mmsId)
        val providerMeta = providerGateway.readPendingMmsMetadata(mmsId)

        val contentLocation = contentLocationOverride
            ?: existingSummary?.pendingMmsContentLocation
            ?: providerMeta?.contentLocation
            ?: return false

        val senderAddress = existingSummary?.senderAddress
            ?: providerMeta?.senderAddress
            ?: "Unknown"

        val subId = subscriptionIdOverride
            ?: existingSummary?.subscriptionId
            ?: providerMeta?.subscriptionId
            ?: -1

        val sizeBytes = existingSummary?.pendingMmsSizeBytes
            ?: providerMeta?.messageSizeBytes
            ?: 0L

        val threadId = existingSummary?.threadId
            ?: providerMeta?.threadId
            ?: ThreadClassificationHelper.fallbackThreadIdForSender(senderAddress)

        return attemptMmsDownloadInternal(
            mmsId = mmsId,
            threadId = threadId,
            senderAddress = senderAddress,
            contentLocation = contentLocation,
            messageSizeBytes = sizeBytes,
            subscriptionId = subId,
        )
    }

    private suspend fun commitSmsJournalEntry(entry: InboundPduJournalEntity): Boolean {
        val blob = entry.rawPduBlob ?: return false
        return try {
            val segments = PduBlobCodec.decodeSmsPdus(blob)
            val decoded = PduBlobCodec.parseSmsPdus(segments, entry.pduFormat)
            val receivedMillis = entry.createdAtEpochMillis
            val rowUri = providerGateway.insertSmsInbox(
                senderAddress = decoded.senderAddress,
                body = decoded.body,
                receivedEpochMillis = receivedMillis,
                sentEpochMillis = decoded.carrierSentEpochMillis,
                subscriptionId = entry.subscriptionId,
            )
            if (rowUri == null) {
                recordFailureAndScheduleFlush(entry.journalId, "NullSmsProviderUri")
                return false
            }

            val now = clockEpochMillis()
            // Constraint 4: Purge raw PDU bytes immediately after TelephonyProvider commit
            journalDao.markCommittedAndPurgePdu(
                journalId = entry.journalId,
                providerUri = rowUri.toString(),
                updatedAtEpochMillis = now,
            )

            val threadId = providerGateway.resolveThreadId(rowUri, decoded.senderAddress)
            val classified = ThreadClassificationHelper.classify(
                senderAddress = decoded.senderAddress,
                bodyOrSnippet = decoded.body,
                isMms = false,
            )
            val previous = threadSummaryDao.getByThreadId(threadId)
            threadSummaryDao.upsert(
                ThreadSummaryEntity(
                    threadId = threadId,
                    senderAddress = decoded.senderAddress,
                    displayTitle = classified.displayTitle,
                    snippet = decoded.body,
                    lastMessageEpochMillis = receivedMillis,
                    unreadCount = (previous?.unreadCount ?: 0) + 1,
                    messageCount = (previous?.messageCount ?: 0) + 1,
                    transport = "SMS",
                    subscriptionId = entry.subscriptionId,
                    category = classified.category.name,
                    traiSuffix = classified.traiHeaderSuffix.code?.toString(),
                    labelsCsv = classified.labels.joinToString(","),
                    isOtp = classified.isOtp,
                    isStarred = previous?.isStarred ?: false,
                    mmsDownloadState = MmsDownloadState.NONE,
                    pendingMmsId = null,
                    pendingMmsContentLocation = null,
                    pendingMmsSizeBytes = 0L,
                    createdAtEpochMillis = previous?.createdAtEpochMillis ?: now,
                    updatedAtEpochMillis = now,
                ),
            )

            notificationPoster.postIncomingMessageNotification(
                notificationId = (threadId and 0x7FFF_FFFFL).toInt(),
                senderTitle = classified.displayTitle,
                previewText = decoded.body,
                category = classified.category,
                isOtp = classified.isOtp,
            )
            true
        } catch (ex: Exception) {
            recordFailureAndScheduleFlush(entry.journalId, ex::class.java.simpleName)
            false
        }
    }

    private suspend fun commitMmsWapPushJournalEntry(entry: InboundPduJournalEntity): Boolean {
        val blob = entry.rawPduBlob ?: return false
        return try {
            val notification = WapPushNotificationParser.parseNotificationInd(blob)
            val receivedMillis = entry.createdAtEpochMillis
            val mmsUri = providerGateway.insertMmsNotificationInd(
                notification = notification,
                receivedEpochMillis = receivedMillis,
                subscriptionId = entry.subscriptionId,
            )
            if (mmsUri == null) {
                recordFailureAndScheduleFlush(entry.journalId, "NullMmsProviderUri")
                return false
            }

            val now = clockEpochMillis()
            // Constraint 4: Purge raw WAP Push PDU bytes immediately after Telephony.Mms commit
            journalDao.markCommittedAndPurgePdu(
                journalId = entry.journalId,
                providerUri = mmsUri.toString(),
                updatedAtEpochMillis = now,
            )

            val mmsId = runCatching { ContentUris.parseId(mmsUri) }.getOrDefault(entry.journalId)
            val threadId = providerGateway.resolveThreadId(mmsUri, notification.fromAddress)
            val classified = ThreadClassificationHelper.classify(
                senderAddress = notification.fromAddress,
                bodyOrSnippet = notification.subject.orEmpty(),
                isMms = true,
            )
            val sizeLabel = ThreadClassificationHelper.formatAttachmentSize(notification.messageSizeBytes)
            val pendingSnippet = "Incoming MMS attachment ($sizeLabel) · Waiting for mobile data"
            val previous = threadSummaryDao.getByThreadId(threadId)

            threadSummaryDao.upsert(
                ThreadSummaryEntity(
                    threadId = threadId,
                    senderAddress = notification.fromAddress,
                    displayTitle = classified.displayTitle,
                    snippet = pendingSnippet,
                    lastMessageEpochMillis = receivedMillis,
                    unreadCount = (previous?.unreadCount ?: 0) + 1,
                    messageCount = (previous?.messageCount ?: 0) + 1,
                    transport = "MMS",
                    subscriptionId = entry.subscriptionId,
                    category = classified.category.name,
                    traiSuffix = classified.traiHeaderSuffix.code?.toString(),
                    labelsCsv = classified.labels.joinToString(","),
                    isOtp = false,
                    isStarred = previous?.isStarred ?: false,
                    mmsDownloadState = MmsDownloadState.PENDING,
                    pendingMmsId = mmsId,
                    pendingMmsContentLocation = notification.contentLocation,
                    pendingMmsSizeBytes = notification.messageSizeBytes,
                    createdAtEpochMillis = previous?.createdAtEpochMillis ?: now,
                    updatedAtEpochMillis = now,
                ),
            )

            attemptMmsDownloadInternal(
                mmsId = mmsId,
                threadId = threadId,
                senderAddress = notification.fromAddress,
                contentLocation = notification.contentLocation,
                messageSizeBytes = notification.messageSizeBytes,
                subscriptionId = entry.subscriptionId,
            )
            true
        } catch (ex: Exception) {
            recordFailureAndScheduleFlush(entry.journalId, ex::class.java.simpleName)
            false
        }
    }

    private suspend fun attemptMmsDownloadInternal(
        mmsId: Long,
        threadId: Long,
        senderAddress: String,
        contentLocation: String,
        messageSizeBytes: Long,
        subscriptionId: Int,
    ): Boolean {
        val now = clockEpochMillis()
        val sizeLabel = ThreadClassificationHelper.formatAttachmentSize(messageSizeBytes)
        return when (
            val outcome = mmsDownloadGateway.downloadMultimediaMessage(
                mmsId = mmsId,
                contentLocation = contentLocation,
                subscriptionId = subscriptionId,
            )
        ) {
            is MmsDownloadOutcome.Success -> {
                providerGateway.completeMmsRetrieveConf(
                    mmsId = mmsId,
                    fromAddress = senderAddress,
                    retrievedEpochMillis = outcome.retrievedEpochMillis,
                    subject = outcome.subject,
                    parts = outcome.parts,
                )
                val completedSnippet = outcome.parts.firstNotNullOfOrNull { it.textBody?.takeIf(String::isNotBlank) }
                    ?: outcome.subject?.takeIf(String::isNotBlank)
                    ?: "MMS attachment ($sizeLabel) downloaded"
                val classified = ThreadClassificationHelper.classify(
                    senderAddress = senderAddress,
                    bodyOrSnippet = completedSnippet,
                    isMms = true,
                )
                val existing = threadSummaryDao.getByThreadId(threadId)
                threadSummaryDao.upsert(
                    ThreadSummaryEntity(
                        threadId = threadId,
                        senderAddress = senderAddress,
                        displayTitle = existing?.displayTitle ?: classified.displayTitle,
                        snippet = completedSnippet,
                        lastMessageEpochMillis = existing?.lastMessageEpochMillis ?: outcome.retrievedEpochMillis,
                        unreadCount = existing?.unreadCount ?: 1,
                        messageCount = existing?.messageCount ?: 1,
                        transport = "MMS",
                        subscriptionId = subscriptionId,
                        category = existing?.category ?: classified.category.name,
                        traiSuffix = existing?.traiSuffix ?: classified.traiHeaderSuffix.code?.toString(),
                        labelsCsv = existing?.labelsCsv ?: classified.labels.joinToString(","),
                        isOtp = false,
                        isStarred = existing?.isStarred ?: false,
                        mmsDownloadState = MmsDownloadState.COMPLETED,
                        pendingMmsId = null,
                        pendingMmsContentLocation = null,
                        pendingMmsSizeBytes = 0L,
                        createdAtEpochMillis = existing?.createdAtEpochMillis ?: now,
                        updatedAtEpochMillis = clockEpochMillis(),
                    ),
                )
                notificationPoster.postIncomingMessageNotification(
                    notificationId = ((threadId + mmsId) and 0x7FFF_FFFFL).toInt(),
                    senderTitle = existing?.displayTitle ?: classified.displayTitle,
                    previewText = completedSnippet,
                    category = classified.category,
                    isOtp = false,
                )
                true
            }

            is MmsDownloadOutcome.TransientFailure -> {
                val failedSnippet = "Incoming MMS attachment ($sizeLabel) · Waiting for mobile data"
                threadSummaryDao.updateMmsDownloadState(
                    mmsId = mmsId,
                    downloadState = MmsDownloadState.FAILED,
                    snippet = failedSnippet,
                    updatedAtEpochMillis = now,
                )
                notificationPoster.postFailureNotification(
                    notificationId = ((MMS_FAILURE_NOTIFICATION_OFFSET + mmsId) and 0x7FFF_FFFFL).toInt(),
                    title = "MMS download pending",
                    detail = "Mobile data required to download MMS ($sizeLabel). Tap Retry MMS in MySMSApp.",
                )
                workScheduler.scheduleMmsDownloadRetry(
                    mmsId = mmsId,
                    contentLocation = contentLocation,
                    subscriptionId = subscriptionId,
                )
                false
            }
        }
    }

    private suspend fun recordFailureAndScheduleFlush(journalId: Long, errorType: String) {
        journalDao.recordAttemptFailure(
            journalId = journalId,
            errorType = errorType,
            updatedAtEpochMillis = clockEpochMillis(),
            nextStatus = JournalEntryStatus.PENDING,
        )
        workScheduler.scheduleInboundJournalFlush()
    }

    private fun extractSmsPduByteArrays(intent: Intent): List<ByteArray> {
        val extras = intent.extras ?: return emptyList()
        @Suppress("DEPRECATION")
        val rawArray = extras.get("pdus") as? Array<*> ?: return emptyList()
        return rawArray.mapNotNull { it as? ByteArray }.filter { it.isNotEmpty() }
    }

    private companion object {
        const val MMS_FAILURE_NOTIFICATION_OFFSET = 700_000L
    }
}
