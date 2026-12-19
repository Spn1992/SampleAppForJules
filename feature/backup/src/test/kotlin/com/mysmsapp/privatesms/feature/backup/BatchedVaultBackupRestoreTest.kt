package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import android.content.Intent
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ArchivedMmsAddrEntity
import com.mysmsapp.privatesms.core.database.ArchivedMmsPartEntity
import com.mysmsapp.privatesms.core.database.ArchivedMmsPduEntity
import com.mysmsapp.privatesms.core.database.ArchivedSmsEnvelopeEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ArchivedMmsAddrRecord
import com.mysmsapp.privatesms.core.model.ArchivedMmsPartRecord
import com.mysmsapp.privatesms.core.model.ArchivedMmsPduRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsPduHeader
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import com.mysmsapp.privatesms.core.model.VaultTrashMmsRecord
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.feature.backup.restore.PersistentMmsAndVaultRestoreHelper
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupDataSource
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BatchedVaultBackupRestoreTest {
    private lateinit var application: Application
    private lateinit var sourceDb: PrivateSmsDatabase
    private lateinit var targetDb: PrivateSmsDatabase

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        sourceDb =
            Room
                .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor { it.run() }
                .setTransactionExecutor { it.run() }
                .build()
        targetDb =
            Room
                .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor { it.run() }
                .setTransactionExecutor { it.run() }
                .build()
    }

    @After
    fun tearDown() {
        sourceDb.close()
        targetDb.close()
    }

    @Test
    fun streamingDeviceBackupDataSource_andPersistentRestoreHelper_batchHiddenSmsAndMmsIdentically() =
        runTest {
            val smsCount = 125
            val mmsCount = 110
            seedSourceVaultData(smsCount, mmsCount)

            val dataSource =
                StreamingDeviceBackupDataSource(
                    context = application,
                    database = sourceDb,
                    providerGateway = null,
                    attachmentCrypto = null,
                    createdAtEpochMs = 1_760_200_000_000L,
                )
            val exportedSms = dataSource.vaultTrashSmsMessages().toList()
            val exportedMms = dataSource.vaultTrashMmsMessages().toList()
            dataSource.close()

            assertEquals(smsCount, exportedSms.size)
            assertEquals(mmsCount, exportedMms.size)
            assertEquals("Secret SMS #1", exportedSms.first().body)
            assertEquals("Secret SMS #$smsCount", exportedSms.last().body)
            assertEquals(
                "MMS Caption #1",
                exportedMms
                    .first()
                    .parts
                    .single()
                    .textContent,
            )
            assertEquals(
                "MMS Caption #$mmsCount",
                exportedMms
                    .last()
                    .parts
                    .single()
                    .textContent,
            )

            verifyRestoreAndDedup(exportedSms, exportedMms)
        }

    private suspend fun seedSourceVaultData(
        smsCount: Int,
        mmsCount: Int,
    ) {
        val dao = sourceDb.vaultTrashDao()
        for (i in 1..smsCount) {
            seedHiddenSmsRow(dao, i)
        }
        for (i in 1..mmsCount) {
            seedHiddenMmsRow(dao, i)
        }
    }

    private suspend fun seedHiddenSmsRow(
        dao: com.mysmsapp.privatesms.core.database.VaultTrashDao,
        i: Int,
    ) {
        val state = if (i % 2 == 0) MessageStorageState.VAULT_OWNED else MessageStorageState.TRASH_OWNED
        val metaId =
            dao.insertMessageMeta(
                MessageMetaEntity(
                    threadId = i.toLong(),
                    address = "+91980000$i",
                    protocol = MessageProtocol.SMS,
                    providerMessageId = null,
                    storageState = state,
                    timestampMillis = 1_760_000_000_000L + i,
                    isRead = true,
                    displayTitle = "Vault SMS $i",
                    previewSummary = "Secret SMS #$i",
                    createdAtMillis = 1_760_000_000_000L + i,
                    updatedAtMillis = 1_760_000_000_000L + i,
                ),
            )
        dao.upsertArchivedSms(
            ArchivedSmsEnvelopeEntity.fromDomain(
                messageMetaId = metaId,
                envelope =
                    SmsEnvelope(
                        originalProviderId = i.toLong(),
                        originalThreadId = i.toLong(),
                        address = "+91980000$i",
                        body = "Secret SMS #$i",
                        dateMillis = 1_760_000_000_000L + i,
                        dateSentMillis = 1_760_000_000_000L + i,
                        smsType = 1,
                        read = true,
                        seen = true,
                        status = -1,
                    ),
            ),
        )
    }

    private suspend fun seedHiddenMmsRow(
        dao: com.mysmsapp.privatesms.core.database.VaultTrashDao,
        i: Int,
    ) {
        val state = if (i % 2 == 0) MessageStorageState.VAULT_OWNED else MessageStorageState.TRASH_OWNED
        val metaId =
            dao.insertMessageMeta(
                MessageMetaEntity(
                    threadId = 5000L + i,
                    address = "+91990000$i",
                    protocol = MessageProtocol.MMS,
                    providerMessageId = null,
                    storageState = state,
                    timestampMillis = 1_760_100_000_000L + i,
                    isRead = true,
                    displayTitle = "Vault MMS $i",
                    previewSummary = "Secret MMS #$i",
                    createdAtMillis = 1_760_100_000_000L + i,
                    updatedAtMillis = 1_760_100_000_000L + i,
                ),
            )
        dao.upsertArchivedMmsPdu(
            ArchivedMmsPduEntity.fromDomain(
                messageMetaId = metaId,
                header =
                    MmsPduHeader(
                        originalPduId = i.toLong(),
                        originalThreadId = 5000L + i,
                        msgBox = 1,
                        dateSeconds = 1_760_100_000L + i,
                        dateSentSeconds = 1_760_100_000L + i,
                        read = true,
                        seen = true,
                        messageIdHeader = "mms-msg-$i",
                        contentType = "application/vnd.wap.multipart.related",
                    ),
            ),
        )
        dao.insertArchivedMmsAddrs(
            listOf(
                ArchivedMmsAddrEntity(messageMetaId = metaId, seqOrder = 0, address = "+91990000$i", addrType = 137, charset = 106),
            ),
        )
        dao.insertArchivedMmsParts(listOf(buildHiddenPartEntity(metaId, "MMS Caption #$i")))
    }

    private fun buildHiddenPartEntity(
        metaId: Long,
        text: String,
    ): ArchivedMmsPartEntity =
        ArchivedMmsPartEntity(
            messageMetaId = metaId,
            seqOrder = 0,
            seq = 0,
            contentType = "text/plain",
            name = null,
            charset = null,
            contentDisposition = null,
            fileName = null,
            contentId = null,
            contentLocation = null,
            contentTransferEncoding = null,
            textContent = text,
            originalPartId = null,
            encryptedFileRelativePath = null,
            plaintextSha256 = null,
            ciphertextSha256 = null,
            plaintextByteSize = null,
            associatedData = null,
        )

    private suspend fun verifyRestoreAndDedup(
        exportedSms: List<com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord>,
        exportedMms: List<VaultTrashMmsBackupSource>,
    ) {
        val helper =
            PersistentMmsAndVaultRestoreHelper(
                databaseProvider = Provider { targetDb },
                providerGateway = null,
                attachmentCrypto = null,
                smsRoleController = BatchedTestSmsRoleController(),
                logger = PrivacySafeLogger(),
            )

        helper.beginSession()
        for (sms in exportedSms) {
            assertTrue(helper.restoreVaultTrashSms(sms).inserted)
        }
        for (mms in exportedMms) {
            assertTrue(helper.restoreVaultTrashMms(mms.toRecord(), emptyMap(), null).inserted)
        }
        helper.endSession()

        helper.beginSession()
        for (sms in exportedSms) {
            assertFalse(helper.restoreVaultTrashSms(sms).inserted)
        }
        for (mms in exportedMms) {
            assertFalse(helper.restoreVaultTrashMms(mms.toRecord(), emptyMap(), null).inserted)
        }
        helper.endSession()

        val targetDao = targetDb.vaultTrashDao()
        assertEquals(
            exportedSms.size + exportedMms.size,
            targetDao.getMessagesByState(MessageStorageState.VAULT_OWNED).size +
                targetDao.getMessagesByState(MessageStorageState.TRASH_OWNED).size,
        )
    }

    private fun VaultTrashMmsBackupSource.toRecord(): VaultTrashMmsRecord =
        VaultTrashMmsRecord(
            originalMessageMetaId = originalMessageMetaId,
            threadId = threadId,
            address = address,
            storageState = storageState,
            originBeforeTrash = originBeforeTrash,
            timestampMillis = timestampMillis,
            isRead = isRead,
            displayTitle = displayTitle,
            previewSummary = previewSummary,
            attachmentCount = attachmentCount,
            mmsPhotoCount = mmsPhotoCount,
            trashedAtMillis = trashedAtMillis,
            purgeEligibleAtMillis = purgeEligibleAtMillis,
            createdAtMillis = createdAtMillis,
            updatedAtMillis = updatedAtMillis,
            subscriptionId = subscriptionId,
            simSlot = simSlot,
            pdu =
                ArchivedMmsPduRecord(
                    originalPduId = pdu.originalPduId,
                    originalThreadId = pdu.originalThreadId,
                    msgBox = pdu.msgBox,
                    dateSeconds = pdu.dateSeconds,
                    dateSentSeconds = pdu.dateSentSeconds,
                    read = pdu.read,
                    seen = pdu.seen,
                    messageIdHeader = pdu.messageIdHeader,
                    contentType = pdu.contentType,
                ),
            addresses =
                addresses.map {
                    ArchivedMmsAddrRecord(
                        seqOrder = it.seqOrder,
                        address = it.address,
                        addrType = it.addrType,
                        charset = it.charset,
                    )
                },
            parts =
                parts.map {
                    ArchivedMmsPartRecord(
                        seqOrder = it.seqOrder,
                        seq = it.seq,
                        contentType = it.contentType,
                        textContent = it.textContent,
                    )
                },
        )
}

private class BatchedTestSmsRoleController : SmsRoleController {
    override val packageName: String = "com.mysmsapp.privatesms"
    override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    override fun isSmsRoleHeld(): Boolean = true

    override fun isSmsRoleAvailable(): Boolean = true

    override fun isNotificationsPermissionGranted(): Boolean = true

    override fun createRequestSmsRoleIntent(): Intent = Intent()

    override fun createAppInfoSettingsIntent(): Intent = Intent()
}
