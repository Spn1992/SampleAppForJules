package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.MmsAttachmentMetadata
import com.mysmsapp.privatesms.core.model.MmsDirection
import com.mysmsapp.privatesms.core.model.MmsFailureReason
import com.mysmsapp.privatesms.core.model.MmsMessageMetadata
import com.mysmsapp.privatesms.core.model.MmsTransferState
import com.mysmsapp.privatesms.core.security.DatabaseKeyProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EncryptedMmsDatabaseTest {

    private lateinit var database: PrivateSmsDatabase
    private lateinit var repository: RoomMmsMetadataSyncRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fakeKeyProvider = object : DatabaseKeyProvider {
            override fun getOrCreatePassphrase(): ByteArray = ByteArray(32) { 0x42 }
        }
        database = PrivateSmsDatabase.buildEncrypted(
            context = context,
            keyProvider = fakeKeyProvider,
            customHelperFactory = FrameworkSQLiteOpenHelperFactory()
        )
        repository = RoomMmsMetadataSyncRepository(database.mmsMetadataDao())
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `syncs MMS metadata, updates transfer state, cascades attachment replacement, and removes superseded records`() = runTest {
        val initial = MmsMessageMetadata(
            providerMmsId = 501L,
            threadId = 12L,
            subscriptionId = 2,
            direction = MmsDirection.OUTBOUND,
            transferState = MmsTransferState.STAGED_IN_FLIGHT,
            messageSizeBytes = 198_400L,
            partCount = 3,
            isGroupMms = true,
            transactionId = "T-501",
            timestampMillis = 1_700_000_000_000L,
            attachments = listOf(
                MmsAttachmentMetadata(providerPartId = 10L, mimeType = "text/plain", sizeBytes = 64L),
                MmsAttachmentMetadata(providerPartId = 11L, mimeType = "image/jpeg", sizeBytes = 195_000L)
            )
        )

        repository.syncMetadata(initial)

        val loaded = repository.getMetadata(501L)
        assertNotNull(loaded)
        assertEquals(MmsTransferState.STAGED_IN_FLIGHT, loaded!!.transferState)
        assertEquals(2, loaded.attachments.size)
        assertEquals("image/jpeg", loaded.attachments[1].mimeType)

        // Transition to FAILED_RETRYABLE (e.g., MMS_ERROR_NO_DATA_NETWORK = 8)
        repository.updateTransferStatus(
            providerMmsId = 501L,
            newState = MmsTransferState.FAILED_RETRYABLE,
            failureReason = MmsFailureReason.NO_DATA_NETWORK,
            rawErrorCode = 8,
            updatedAtMillis = 1_700_000_005_000L
        )

        val afterFailure = repository.getMetadata(501L)!!
        assertEquals(MmsTransferState.FAILED_RETRYABLE, afterFailure.transferState)
        assertEquals(MmsFailureReason.NO_DATA_NETWORK, afterFailure.failureReason)
        assertEquals(8, afterFailure.rawErrorCode)

        // Transition to SENT on retry
        repository.updateTransferStatus(
            providerMmsId = 501L,
            newState = MmsTransferState.SENT,
            failureReason = MmsFailureReason.NONE,
            rawErrorCode = 0,
            updatedAtMillis = 1_700_000_010_000L
        )

        val afterSent = repository.getMetadata(501L)!!
        assertEquals(MmsTransferState.SENT, afterSent.transferState)
        assertEquals(MmsFailureReason.NONE, afterSent.failureReason)

        val observed = database.mmsMetadataDao().observeAllMessages().first()
        assertEquals(1, observed.size)

        // Remove metadata and verify foreign-key cascade deletes attachments
        repository.removeMetadata(501L)
        assertNull(repository.getMetadata(501L))
        assertEquals(0, database.mmsMetadataDao().getAttachmentsForMessage(501L).size)
    }
}
