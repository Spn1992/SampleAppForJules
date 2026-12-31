package com.mysmsapp.privatesms.feature.inbox

import android.content.ActivityNotFoundException
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.ActivityLaunchResult
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class WaveN1252LegacyMmsSafPickerGuardTest {
    private lateinit var context: Context
    private lateinit var pickerUnavailableMessage: String

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        pickerUnavailableMessage = context.getString(R.string.inbox_media_save_error_no_document_picker)
    }

    private fun samplePart(
        id: Long = 1L,
        filename: String = "photo_$id.jpg",
    ): ThreadMmsPart =
        ThreadMmsPart(
            partId = id,
            partUri = Uri.parse("content://mms/part/$id"),
            contentType = "image/jpeg",
            filename = filename,
        )

    @Test
    fun legacySingleMmsSave_activityNotFound_clearsPendingPartAndReportsError() {
        val part = samplePart()
        var pendingPart: ThreadMmsPart? = null
        var localMediaError: String? = null
        var reportedStatus: String? = null

        val result =
            launchLegacySingleMmsSave(
                part = part,
                setPendingPart = { pendingPart = it },
                launchDocumentPicker = { throw ActivityNotFoundException("No DocumentsUI") },
                pickerUnavailableMessage = pickerUnavailableMessage,
                onLaunchFailed = { message ->
                    localMediaError = message
                    reportedStatus = message
                },
            )

        assertEquals(ActivityLaunchResult.Unavailable, result)
        assertNull(pendingPart)
        assertEquals(pickerUnavailableMessage, localMediaError)
        assertEquals(pickerUnavailableMessage, reportedStatus)
    }

    @Test
    fun legacySingleMmsSave_securityDenied_clearsPendingPartAndReportsError() {
        val part = samplePart()
        var pendingPart: ThreadMmsPart? = null
        var localMediaError: String? = null
        var reportedStatus: String? = null

        val result =
            launchLegacySingleMmsSave(
                part = part,
                setPendingPart = { pendingPart = it },
                launchDocumentPicker = { throw SecurityException("Restricted profile") },
                pickerUnavailableMessage = pickerUnavailableMessage,
                onLaunchFailed = { message ->
                    localMediaError = message
                    reportedStatus = message
                },
            )

        assertEquals(ActivityLaunchResult.SecurityDenied, result)
        assertNull(pendingPart)
        assertEquals(pickerUnavailableMessage, localMediaError)
        assertEquals(pickerUnavailableMessage, reportedStatus)
    }

    @Test
    fun legacySingleMmsSave_success_keepsPendingPartAndPassesSuggestedFilename() {
        val part = samplePart(filename = "receipt.jpg")
        var pendingPart: ThreadMmsPart? = null
        var launchedFilename: String? = null
        var failureCalled = false

        val result =
            launchLegacySingleMmsSave(
                part = part,
                setPendingPart = { pendingPart = it },
                launchDocumentPicker = { suggestedName -> launchedFilename = suggestedName },
                pickerUnavailableMessage = pickerUnavailableMessage,
                onLaunchFailed = { failureCalled = true },
            )

        assertEquals(ActivityLaunchResult.LaunchedPrimary, result)
        assertEquals(part, pendingPart)
        assertEquals("receipt.jpg", launchedFilename)
        assertFalse(failureCalled)
    }

    @Test
    fun legacyBatchSingleExport_activityNotFound_clearsDeferredCompletesImmediatelyAndReturnsFailure() =
        runBlocking {
            val part = samplePart()
            var pendingDeferred: CompletableDeferred<Uri?>? = null
            var capturedDeferred: CompletableDeferred<Uri?>? = null
            var exportInvoked = false

            val result =
                launchLegacyBatchMmsExport(
                    parts = listOf(part),
                    getPendingDeferred = { pendingDeferred },
                    setPendingDeferred = { next ->
                        pendingDeferred = next
                        if (next != null) {
                            capturedDeferred = next
                        }
                    },
                    launchSinglePicker = { throw ActivityNotFoundException("No DocumentsUI") },
                    launchZipPicker = { error("Zip picker should not be used for single part") },
                    pickerUnavailableMessage = pickerUnavailableMessage,
                    exportSingle = { _, _ ->
                        exportInvoked = true
                        MmsMediaBatchSaveResult(savedCount = 1, failedCount = 0)
                    },
                    exportZip = { _, _ -> error("Zip export should not run") },
                )

            assertNull(pendingDeferred)
            assertNotNull(capturedDeferred)
            assertTrue(capturedDeferred!!.isCompleted)
            assertFalse(exportInvoked)
            assertFalse(result.cancelled)
            assertEquals(0, result.savedCount)
            assertEquals(1, result.failedCount)
            assertEquals(pickerUnavailableMessage, result.errorMessage)
        }

    @Test
    fun legacyBatchZipExport_securityDenied_clearsDeferredCompletesImmediatelyAndReturnsFailure() =
        runBlocking {
            val parts = listOf(samplePart(1L), samplePart(2L))
            var pendingDeferred: CompletableDeferred<Uri?>? = null
            var capturedDeferred: CompletableDeferred<Uri?>? = null
            var exportInvoked = false

            val result =
                launchLegacyBatchMmsExport(
                    parts = parts,
                    getPendingDeferred = { pendingDeferred },
                    setPendingDeferred = { next ->
                        pendingDeferred = next
                        if (next != null) {
                            capturedDeferred = next
                        }
                    },
                    launchSinglePicker = { error("Single picker should not be used for multi-part export") },
                    launchZipPicker = { throw SecurityException("Restricted profile") },
                    pickerUnavailableMessage = pickerUnavailableMessage,
                    exportSingle = { _, _ -> error("Single export should not run") },
                    exportZip = { _, _ ->
                        exportInvoked = true
                        MmsMediaBatchSaveResult(savedCount = parts.size, failedCount = 0)
                    },
                )

            assertNull(pendingDeferred)
            assertNotNull(capturedDeferred)
            assertTrue(capturedDeferred!!.isCompleted)
            assertFalse(exportInvoked)
            assertFalse(result.cancelled)
            assertEquals(0, result.savedCount)
            assertEquals(2, result.failedCount)
            assertEquals(pickerUnavailableMessage, result.errorMessage)
        }

    @Test
    fun legacyBatchZipExport_happyPath_awaitsDestinationUriAndExportsZip() =
        runBlocking {
            val parts = listOf(samplePart(1L), samplePart(2L))
            var pendingDeferred: CompletableDeferred<Uri?>? = null
            val expectedUri = Uri.parse("content://com.android.externalstorage.documents/document/attachments.zip")
            var launchedZipName: String? = null
            var exportedUri: Uri? = null

            val result =
                launchLegacyBatchMmsExport(
                    parts = parts,
                    getPendingDeferred = { pendingDeferred },
                    setPendingDeferred = { pendingDeferred = it },
                    launchSinglePicker = { error("Single picker should not be used") },
                    launchZipPicker = { suggestedName ->
                        launchedZipName = suggestedName
                        val deferred = pendingDeferred
                        pendingDeferred = null
                        deferred?.complete(expectedUri)
                    },
                    pickerUnavailableMessage = pickerUnavailableMessage,
                    exportSingle = { _, _ -> error("Single export should not run") },
                    exportZip = { exportedParts, destinationUri ->
                        exportedUri = destinationUri
                        MmsMediaBatchSaveResult(savedCount = exportedParts.size, failedCount = 0)
                    },
                    nowEpochMs = 1_700_000_000_000L,
                )

            assertEquals("attachments_1700000000000.zip", launchedZipName)
            assertEquals(expectedUri, exportedUri)
            assertFalse(result.cancelled)
            assertEquals(2, result.savedCount)
            assertEquals(0, result.failedCount)
            assertNull(result.errorMessage)
        }
}
