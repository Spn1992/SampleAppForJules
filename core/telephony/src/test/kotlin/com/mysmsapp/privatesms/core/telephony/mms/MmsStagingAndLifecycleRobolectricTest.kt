package com.mysmsapp.privatesms.core.telephony.mms

import android.content.Context
import android.content.pm.ProviderInfo
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduFileProvider
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduStagingStore
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsStagedFilePruneWorker
import com.mysmsapp.privatesms.core.telephony.mms.staging.WorkManagerMmsStagedFilePruneScheduler
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MmsStagingAndLifecycleRobolectricTest {
    private lateinit var context: Context
    private lateinit var stagingStore: MmsPduStagingStore
    private var fakeClockMs: Long = 1_796_700_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val authority = MmsPduFileProvider.authorityFor(context)
        val providerInfo =
            ProviderInfo().apply {
                this.authority = authority
                exported = false
                grantUriPermissions = true
            }
        Robolectric
            .buildContentProvider(MmsPduFileProvider::class.java)
            .create(providerInfo)

        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        stagingStore =
            MmsPduStagingStore(
                context = context,
                uriResolver = { ctx, file ->
                    androidx.core.content.FileProvider.getUriForFile(
                        ctx,
                        MmsPduFileProvider.authorityFor(ctx),
                        file,
                    )
                },
                clockEpochMs = { fakeClockMs },
            )
        stagingStore.stagingDirectory().listFiles()?.forEach { it.delete() }
    }

    @After
    fun tearDown() {
        stagingStore.stagingDirectory().listFiles()?.forEach { it.delete() }
        stagingStore.mediaExportDirectory().listFiles()?.forEach { it.delete() }
    }

    @Test
    fun `stages outbound PDU as single-file FileProvider URI without PII and deletes immediately`() {
        val samplePdu = byteArrayOf(0x8C.toByte(), 0x80.toByte(), 0x98.toByte(), 't'.code.toByte(), 0x00)
        val slot = stagingStore.stageOutboundPdu(samplePdu)

        assertEquals("content", slot.contentUri.scheme)
        assertEquals(MmsPduFileProvider.authorityFor(context), slot.contentUri.authority)
        assertTrue(slot.contentUri.path!!.startsWith("/mms_pdu_staging/pdu_"))
        assertTrue(slot.contentUri.path!!.endsWith(".mms"))
        assertTrue(stagingStore.exists(slot.slotId))

        // Verify Android OS SmsManager can read exact PDU bytes through ContentResolver
        val readViaProvider = context.contentResolver.openInputStream(slot.contentUri)!!.use { it.readBytes() }
        assertArrayEquals(samplePdu, readViaProvider)

        // Delete immediately upon callback completion
        assertTrue(stagingStore.deleteSlot(slot.slotId))
        assertFalse(stagingStore.exists(slot.slotId))
    }

    @Test
    fun `allocates writable inbound download slot, enforces maxBytes cap, and rejects path traversal`() {
        val downloadSlot = stagingStore.createInboundDownloadSlot()
        assertEquals(0L, downloadSlot.byteLength)

        // Simulate SmsManager writing downloaded Retrieve.conf bytes through FileProvider URI
        val inboundBytes = ByteArray(512) { (it and 0xFF).toByte() }
        context.contentResolver.openOutputStream(downloadSlot.contentUri)!!.use { out ->
            out.write(inboundBytes)
        }

        val readBack = stagingStore.readStagedPduBytes(downloadSlot.slotId, maxBytes = 1024)
        assertArrayEquals(inboundBytes, readBack)

        // Enforces size cap before allocating buffer if carrier response exceeds maxBytes
        val oversizedResult =
            runCatching {
                stagingStore.readStagedPduBytes(downloadSlot.slotId, maxBytes = 256)
            }
        assertTrue(oversizedResult.exceptionOrNull() is IOException)

        // Rejects path-traversal or malformed slot identifiers
        assertFalse(stagingStore.deleteSlot("../outside"))
        assertFalse(stagingStore.exists("../../etc/passwd"))
        val badSlotRead = runCatching { stagingStore.readStagedPduBytes("../escape") }
        assertTrue(badSlotRead.isFailure)
    }

    @Test
    fun `MmsStagedFilePruneWorker sweeps orphaned files via WorkManager while preserving fresh in-flight files`() =
        runBlocking {
            val orphanSlot = stagingStore.stageOutboundPdu(byteArrayOf(0x01, 0x02, 0x03))
            val orphanFile = File(stagingStore.stagingDirectory(), "pdu_${orphanSlot.slotId}.mms")
            assertTrue(orphanFile.setLastModified(System.currentTimeMillis() - 60L * 60L * 1000L)) // 60 mins old

            val activeSlot = stagingStore.stageOutboundPdu(byteArrayOf(0x04, 0x05, 0x06))
            val activeFile = File(stagingStore.stagingDirectory(), "pdu_${activeSlot.slotId}.mms")
            assertTrue(activeFile.setLastModified(System.currentTimeMillis()))

            val worker =
                TestListenableWorkerBuilder<MmsStagedFilePruneWorker>(context)
                    .setInputData(
                        workDataOf(MmsStagedFilePruneWorker.KEY_MAX_AGE_MS to MmsPduStagingStore.DEFAULT_ORPHAN_MAX_AGE_MS),
                    ).build()

            val result = worker.doWork()
            assertTrue(result is ListenableWorker.Result.Success)
            val prunedCount =
                (result as ListenableWorker.Result.Success)
                    .outputData
                    .getInt(MmsStagedFilePruneWorker.KEY_PRUNED_COUNT, -1)
            assertEquals(1, prunedCount)

            assertFalse("Orphaned staged PDU file must be pruned", stagingStore.exists(orphanSlot.slotId))
            assertTrue("Fresh active staged PDU file must remain intact", stagingStore.exists(activeSlot.slotId))

            // Also verify WorkManagerMmsStagedFilePruneScheduler schedules offline-safe work (NOT_REQUIRED network)
            val scheduler = WorkManagerMmsStagedFilePruneScheduler(context)
            scheduler.scheduleOrphanPrune(initialDelayMinutes = 35L)

            val workInfos =
                WorkManager
                    .getInstance(context)
                    .getWorkInfosForUniqueWork(MmsStagedFilePruneWorker.UNIQUE_WORK_NAME)
                    .get()
            assertEquals(1, workInfos.size)
            assertEquals(WorkInfo.State.ENQUEUED, workInfos.single().state)
            assertEquals(NetworkType.NOT_REQUIRED, workInfos.single().constraints.requiredNetworkType)
        }

    @Test
    fun `exportMediaPart streams opaque FileProvider file without PII and pruneOrphanedFiles sweeps expired exports`() {
        val sourceFile =
            File(context.cacheDir, "sensitive_phone_+919876543210_lease.pdf").apply {
                writeBytes("%PDF-1.4\nPrivate lease summary".toByteArray())
            }
        val exported =
            stagingStore.exportMediaPart(
                sourceUri = android.net.Uri.fromFile(sourceFile),
                mimeType = "application/pdf",
            )

        assertEquals("content", exported.contentUri.scheme)
        assertEquals(MmsPduFileProvider.authorityFor(context), exported.contentUri.authority)
        assertTrue(exported.contentUri.path!!.startsWith("/mms_media_export/media_"))
        assertTrue(exported.contentUri.path!!.endsWith(".pdf"))
        assertFalse("Exported path must never contain original filename or PII", exported.contentUri.path!!.contains("9876543210"))
        assertFalse("Exported path must never contain original filename", exported.contentUri.path!!.contains("sensitive"))

        val readViaProvider = context.contentResolver.openInputStream(exported.contentUri)!!.use { it.readBytes() }
        assertArrayEquals(sourceFile.readBytes(), readViaProvider)

        // Backdate exported file and verify pruneOrphanedFiles sweeps it along with PDU staging files
        val exportedDiskFile = File(stagingStore.mediaExportDirectory(), "media_${exported.slotId}.pdf")
        assertTrue(exportedDiskFile.exists())
        assertTrue(exportedDiskFile.setLastModified(fakeClockMs - 60L * 60L * 1000L))

        val pruned = stagingStore.pruneOrphanedFiles(nowEpochMs = fakeClockMs)
        assertEquals(1, pruned)
        assertFalse("Expired media export must be swept by pruneOrphanedFiles", exportedDiskFile.exists())
    }
}
