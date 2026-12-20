package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.net.Uri
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.core.telephony.SmsDeliveryReportStatus
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveV18InboxL10nAndMetadataDedupTest {
    private class ReemittingMetadataDao : AppMetadataDao {
        private val snapshots = MutableSharedFlow<Map<String, AppMetadataEntity>>(replay = 1)
        private val current = LinkedHashMap<String, AppMetadataEntity>()

        init {
            snapshots.tryEmit(emptyMap())
        }

        override fun observeByKey(key: String): Flow<AppMetadataEntity?> = snapshots.map { it[key] }

        override suspend fun getByKey(key: String): AppMetadataEntity? = current[key]

        override suspend fun upsert(entity: AppMetadataEntity) {
            current[entity.metadataKey] = entity
            snapshots.emit(LinkedHashMap(current))
        }

        override suspend fun deleteByKey(key: String) {
            current.remove(key)
            snapshots.emit(LinkedHashMap(current))
        }
    }

    @Test
    fun `InboxPreviewDensityStore observePreviewDensity suppresses unrelated metadata writes and equivalent values`() =
        runTest {
            val dao = ReemittingMetadataDao()
            val store = InboxPreviewDensityStore(dao)
            val emissions = mutableListOf<InboxPreviewDensity>()

            val job =
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                    store.observePreviewDensity().collect { emissions += it }
                }

            assertEquals(listOf(InboxPreviewDensity.BALANCED), emissions)

            // Unrelated metadata writes trigger Room table invalidation, but must not re-emit downstream.
            dao.upsertValue("unrelated_key_1", "foo", 1_000L)
            dao.upsertValue("unrelated_key_2", "bar", 2_000L)
            assertEquals(listOf(InboxPreviewDensity.BALANCED), emissions)

            // Writing an equivalent value ("2" == BALANCED) must not emit a duplicate.
            dao.upsertValue(PREF_INBOX_PREVIEW_LINES, "2", 3_000L)
            assertEquals(listOf(InboxPreviewDensity.BALANCED), emissions)

            // Changing to COMPACT emits once; subsequent unrelated writes do not re-emit.
            dao.upsertValue(PREF_INBOX_PREVIEW_LINES, InboxPreviewDensity.COMPACT.maxLines.toString(), 4_000L)
            dao.upsertValue("unrelated_key_3", "baz", 5_000L)
            assertEquals(
                listOf(InboxPreviewDensity.BALANCED, InboxPreviewDensity.COMPACT),
                emissions,
            )

            job.cancel()
        }

    @Test
    fun `buildTabUnreadContentDescription formats singular, plural, and overflow via Android resources`() {
        val resources = ApplicationProvider.getApplicationContext<Context>().resources

        assertEquals(
            "Personal",
            InboxUnreadBadgeCalculator.buildTabUnreadContentDescription("Personal", 0, resources),
        )
        assertEquals(
            "Personal, 1 unread conversation",
            InboxUnreadBadgeCalculator.buildTabUnreadContentDescription("Personal", 1, resources),
        )
        assertEquals(
            "Personal, 7 unread conversations",
            InboxUnreadBadgeCalculator.buildTabUnreadContentDescription("Personal", 7, resources),
        )
        assertEquals(
            "Transactions, more than 99 unread conversations",
            InboxUnreadBadgeCalculator.buildTabUnreadContentDescription("Transactions", 150, resources),
        )
    }

    @Test
    fun `group MMS header subtitle plural resource formats singular and plural people counts`() {
        val resources = ApplicationProvider.getApplicationContext<Context>().resources

        assertEquals(
            "1 person · Group MMS · Tap for details",
            resources.getQuantityString(R.plurals.inbox_group_mms_header_subtitle, 1, 1),
        )
        assertEquals(
            "4 people · Group MMS · Tap for details",
            resources.getQuantityString(R.plurals.inbox_group_mms_header_subtitle, 4, 4),
        )
    }

    @Test
    fun `MessageDetailsFormatter populates resource IDs and formats localized labels with Context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sms = sampleEvaluatedMessage(id = "mms:42", sender = "You", body = "Invoice attached")
        val details =
            MessageDetailsFormatter.build(
                item = sms,
                metadata =
                    MessageDetailsMetadata(
                        outboundMeta =
                            OutboundMessageMeta(
                                providerUri = "content://mms/42",
                                status = OutboundMessageStatus.SENT,
                                deliveryReportStatus = SmsDeliveryReportStatus.DELIVERED,
                            ),
                        mmsMeta =
                            MmsMessageMeta(
                                mmsId = 42L,
                                parts = emptyList(),
                                messageSizeBytes = 2048L,
                            ),
                        fallbackAddress = "+919876543210",
                    ),
                formatConfig = MessageDetailsFormatConfig(locale = Locale.US),
                context = context,
            )

        assertEquals(R.string.inbox_message_details_type_mms, details.messageTypeLabelRes)
        assertEquals(R.string.inbox_message_details_direction_to, details.directionAddressLabelRes)
        assertEquals(R.string.inbox_message_details_status_delivered, details.deliveryStatusLabelRes)
        assertEquals(2048L, details.payloadSizeBytes)
        assertEquals("MMS", details.messageTypeLabel)
        assertEquals("To", details.directionAddressLabel)
        assertEquals("Delivered", details.deliveryStatusLabel)
        assertEquals("2.0 KB", details.payloadSizeLabel)
    }

    private fun sampleEvaluatedMessage(
        id: String,
        sender: String,
        body: String,
    ): EvaluatedSmsMessage {
        val header = TraiHeaderParser.parse(sender)
        return EvaluatedSmsMessage(
            sms =
                IncomingSms(
                    messageId = id,
                    sender = sender,
                    body = body,
                    timestampEpochMs = 1_700_000_000_000L,
                ),
            decision =
                ClassificationDecision(
                    messageId = id,
                    category = SmsCategory.PERSONAL,
                    labels = emptySet(),
                    transactionScore = 0.0,
                    promotionScore = 0.0,
                    confidence = 1.0,
                    traiHeader = header,
                    normalizedTemplateHash = "hash-$id",
                    winningRuleId = "test-rule",
                    rulePackVersion = "1.0",
                    whyIsThisHere =
                        WhyIsThisHereInfo(
                            traiSuffix = header.suffix,
                            traiSignalSummary = "Test",
                            traiPriorWeight = 0.0,
                            winningRuleId = "test-rule",
                            winningSignalSummary = "Test",
                            compactCardSummary = "Test",
                            passbookNote = "",
                        ),
                ),
            financialTransaction = null,
        )
    }

    @Test
    fun `ThreadGalleryExtractor uses localized Context resources for outbound You and fallback attachment names`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val record =
            ThreadSmsRecord(
                providerId = 10L,
                threadId = 5L,
                address = "+919876543210",
                body = "See attached PDF",
                timestampEpochMs = 1_700_000_000_000L,
                smsType = Telephony.Sms.MESSAGE_TYPE_SENT,
                subId = 1,
                isRead = true,
                mmsParts =
                    listOf(
                        ThreadMmsPart(
                            partId = 1L,
                            contentType = "application/pdf",
                            partUri = Uri.parse("content://mms/part/1"),
                            filename = null,
                        ),
                    ),
            )

        val content =
            ThreadGalleryExtractor.extractFromRecords(
                records = listOf(record),
                isSavedContact = true,
                hasPhishingBanner = false,
                starredMessageIds = setOf(record.stableMessageId),
                context = context,
            )

        assertEquals(1, content.files.size)
        assertEquals("Attachment (PDF)", content.files.first().displayName)
        assertEquals(1, content.starred.size)
        assertEquals("You", content.starred.first().senderLabel)
    }
}
