package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.custody.PersistedDeliveryTrackerState
import com.mysmsapp.privatesms.core.telephony.custody.PersistedSendTrackerState
import com.mysmsapp.privatesms.core.telephony.custody.SharedPreferencesOutboundSmsTrackerStore
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorCode
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorMapper
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsDecodeFailureReason
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduStagingStore
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferKind
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferMetadata
import com.mysmsapp.privatesms.core.telephony.mms.transport.SharedPreferencesMmsTransferJournal
import dagger.Lazy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class TelephonyErasureAndLocalizationTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun `DatabaseDataErasureNotifier clears telephony watermarks, trackers, MMS journal, and staged PDU files`() {
        val reconcilerStore = SharedPreferencesReconcilerWatermarkStore(context)
        val syncStore = SharedPreferencesTelephonySyncWatermarkStore(context)
        val trackerStore = SharedPreferencesOutboundSmsTrackerStore(context)
        val mmsJournal = SharedPreferencesMmsTransferJournal(context)
        val stagingStore =
            MmsPduStagingStore(
                context = context,
                uriResolver = { _, file -> Uri.fromFile(file) },
                clockEpochMs = System::currentTimeMillis,
            )

        reconcilerStore.setLastSmsId(500L)
        reconcilerStore.setLastMmsId(120L)
        syncStore.setLastSmsId(750L)
        syncStore.setLastMmsId(140L)
        trackerStore.saveSendTracker("content://sms/1", PersistedSendTrackerState(totalParts = 2, succeededParts = setOf(0)))
        trackerStore.saveDeliveryTracker("content://sms/1", PersistedDeliveryTrackerState(totalParts = 2))
        mmsJournal.record(
            MmsTransferMetadata(
                transferId = "tx-1",
                kind = MmsTransferKind.OUTBOUND_SEND,
                slotId = "a".repeat(32),
                mmsId = 99L,
                subscriptionId = 1,
                createdAtEpochMs = 1_771_000_000_000L,
            ),
        )
        val slot = stagingStore.stageOutboundPdu(byteArrayOf(0x01, 0x02, 0x03))
        assertTrue(stagingStore.exists(slot.slotId))

        // Trigger full app data erasure notification
        DatabaseDataErasureNotifier.notifyAllAppDataErased()

        assertEquals(0L, reconcilerStore.getLastSmsId())
        assertEquals(0L, reconcilerStore.getLastMmsId())
        assertEquals(0L, syncStore.getLastSmsId())
        assertEquals(0L, syncStore.getLastMmsId())
        assertTrue(trackerStore.loadAllSendTrackers().isEmpty())
        assertTrue(trackerStore.loadAllDeliveryTrackers().isEmpty())
        assertTrue(mmsJournal.listAll().isEmpty())
        assertFalse(stagingStore.exists(slot.slotId))
    }

    @Test
    fun `TelephonyDataErasureCleaner wipes persisted telephony stores and staged files directly`() {
        val reconcilerStore = SharedPreferencesReconcilerWatermarkStore(context)
        val stagingStore =
            MmsPduStagingStore(
                context = context,
                uriResolver = { _, file -> Uri.fromFile(file) },
                clockEpochMs = System::currentTimeMillis,
            )
        reconcilerStore.setLastSmsId(42L)
        val failurePrefs =
            context.getSharedPreferences(
                SharedPreferencesOutboundSmsTrackerStore.FAILURE_PREFS_NAME,
                Context.MODE_PRIVATE,
            )
        failurePrefs.edit().putString("fail_content://sms/99", "1|0|1000").commit()
        assertTrue(failurePrefs.all.isNotEmpty())
        val slot = stagingStore.stageOutboundPdu(byteArrayOf(0x0A, 0x0B))

        val report = TelephonyDataErasureCleaner.wipePersistedTelephonyState(context)

        assertEquals(5, report.clearedPreferenceStores)
        assertTrue(report.deletedStagedAndExportedFiles >= 1)
        assertEquals(0L, reconcilerStore.getLastSmsId())
        assertTrue(failurePrefs.all.isEmpty())
        assertFalse(stagingStore.exists(slot.slotId))
    }

    @Test
    fun `TelephonyDataErasureCleaner wipePersistedTelephonyState deletes scheduled MMS attachments on cold start`() {
        val scheduledDir =
            File(context.filesDir, TinkStreamingAttachmentCrypto.SCHEDULED_MMS_ATTACHMENTS_DIR_NAME).apply {
                mkdirs()
            }
        val firstAttachment = File(scheduledDir, "sched_1.tink").apply { writeBytes(byteArrayOf(0x01, 0x02, 0x03)) }
        val nestedDir = File(scheduledDir, "nested").apply { mkdirs() }
        val secondAttachment = File(nestedDir, "sched_2.tink").apply { writeBytes(byteArrayOf(0x04, 0x05)) }

        val report = TelephonyDataErasureCleaner.wipePersistedTelephonyState(context)

        assertEquals(5, report.clearedPreferenceStores)
        assertEquals(2, report.deletedStagedAndExportedFiles)
        assertFalse(firstAttachment.exists())
        assertFalse(secondAttachment.exists())
        assertFalse(nestedDir.exists())
        assertTrue(scheduledDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `TelephonyDataErasureCleaner eraseAllTelephonyState deletes scheduled MMS attachments and sums counts`() {
        val stagingStore =
            MmsPduStagingStore(
                context = context,
                uriResolver = { _, file -> Uri.fromFile(file) },
                clockEpochMs = System::currentTimeMillis,
            )
        val slot = stagingStore.stageOutboundPdu(byteArrayOf(0x0A, 0x0B))
        val scheduledDir =
            File(context.filesDir, TinkStreamingAttachmentCrypto.SCHEDULED_MMS_ATTACHMENTS_DIR_NAME).apply {
                mkdirs()
            }
        val attachmentA = File(scheduledDir, "sched_a.tink").apply { writeBytes(byteArrayOf(0x11, 0x22)) }
        val attachmentB = File(scheduledDir, "sched_b.tink").apply { writeBytes(byteArrayOf(0x33, 0x44, 0x55)) }

        val cleaner =
            TelephonyDataErasureCleaner(
                context = context,
                syncWatermarkStore = Lazy { SharedPreferencesTelephonySyncWatermarkStore(context) },
                mmsTransferJournal = Lazy { SharedPreferencesMmsTransferJournal(context) },
                mmsPduStagingStore = Lazy { stagingStore },
                directBootScheduleCoordinator = Lazy { error("unused in unit test") },
                contactsResolver =
                    Lazy {
                        object : ContactsResolver {
                            override fun hasReadContactsPermission(): Boolean = false

                            override fun lookupByPhoneNumber(address: String): ContactSummary? = null

                            override fun searchContacts(
                                query: String,
                                limit: Int,
                            ): List<ContactSummary> = emptyList()

                            override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
                        }
                    },
            )

        val report = cleaner.eraseAllTelephonyState()

        assertEquals(5, report.clearedPreferenceStores)
        assertEquals(3, report.deletedStagedAndExportedFiles)
        assertFalse(stagingStore.exists(slot.slotId))
        assertFalse(attachmentA.exists())
        assertFalse(attachmentB.exists())
    }

    @Test
    fun `TelephonyDataErasureCleaner handles missing and empty scheduled MMS attachments directory`() {
        val scheduledDir = File(context.filesDir, TinkStreamingAttachmentCrypto.SCHEDULED_MMS_ATTACHMENTS_DIR_NAME)
        scheduledDir.deleteRecursively()
        assertFalse(scheduledDir.exists())

        val missingReport = TelephonyDataErasureCleaner.wipePersistedTelephonyState(context)
        assertEquals(0, missingReport.deletedStagedAndExportedFiles)

        assertTrue(scheduledDir.mkdirs())
        val emptyReport = TelephonyDataErasureCleaner.wipePersistedTelephonyState(context)
        assertEquals(0, emptyReport.deletedStagedAndExportedFiles)
    }

    @Test
    fun `MmsErrorMapper uses plain language without raw technical jargon and supports localization`() {
        val corrupt = MmsErrorMapper.corruptPayload(MmsDecodeFailureReason.TRUNCATED_INPUT, canRetryDownload = true)
        assertFalse(corrupt.userMessage.contains("TRUNCATED_INPUT"))
        assertFalse(corrupt.title.contains("PDU", ignoreCase = true))

        val localizedCorrupt = MmsErrorMapper.localize(context, corrupt)
        assertEquals(MmsErrorCode.CORRUPT_PDU_PAYLOAD, localizedCorrupt.code)
        assertEquals(context.getString(R.string.mms_error_corrupt_payload_title), localizedCorrupt.title)
        assertEquals(context.getString(R.string.mms_error_corrupt_payload_retryable_message), localizedCorrupt.userMessage)

        val httpError = MmsErrorMapper.mapSmsManagerError(MmsErrorMapper.MMS_ERROR_HTTP_FAILURE, httpStatusCode = 502)
        assertFalse(httpError.title.contains("MMSC"))
        val localizedHttp = MmsErrorMapper.localize(context, httpError)
        assertTrue(localizedHttp.userMessage.contains("502"))

        val defaultRole = MmsErrorMapper.defaultSmsRoleRequired()
        assertFalse(defaultRole.userMessage.contains("persist", ignoreCase = true))
        assertEquals(
            context.getString(R.string.mms_error_default_sms_role_message),
            MmsErrorMapper.localize(context, defaultRole).userMessage,
        )
    }
}
