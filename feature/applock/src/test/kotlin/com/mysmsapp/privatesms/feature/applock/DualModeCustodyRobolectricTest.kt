package com.mysmsapp.privatesms.feature.applock

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.BaseColumns
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.StreamingAead
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.security.VaultMediaCryptoEngine
import com.mysmsapp.privatesms.core.security.VaultMediaKeyPolicy
import com.mysmsapp.privatesms.core.security.VaultMediaKeyProvider
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.core.telephony.MmsUris
import com.mysmsapp.privatesms.core.telephony.RetentionPolicy
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DualModeCustodyRobolectricTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var provider: FakeTelephonyContentProvider
    private lateinit var vaultRootDir: File
    private lateinit var providerPartsDir: File
    private lateinit var cryptoEngine: VaultMediaCryptoEngine
    private val isRoleSmsHeld = AtomicBoolean(true)

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        vaultRootDir = tempFolder.newFolder("vault_tink_media")
        providerPartsDir = tempFolder.newFolder("telephony_mms_parts")

        FakeTelephonyContentProvider.reset(providerPartsDir)
        provider = Robolectric.buildContentProvider(FakeTelephonyContentProvider::class.java)
            .create(
                ProviderInfo().apply {
                    authority = "sms;mms;mms-sms"
                    grantUriPermissions = true
                },
            )
            .get()

        val testKeyProvider = object : VaultMediaKeyProvider {
            override val policy: VaultMediaKeyPolicy = VaultMediaKeyPolicy()
            private val aead: StreamingAead by lazy {
                VaultMediaKeyPolicy.generateFreshStreamingKeysetHandle()
                    .getPrimitive(RegistryConfiguration.get(), StreamingAead::class.java)
            }

            override fun getOrCreateStreamingAead(): StreamingAead = aead
            override fun vaultMediaRootDirectory(): File = vaultRootDir
        }
        cryptoEngine = VaultMediaCryptoEngine(testKeyProvider)
        isRoleSmsHeld.set(true)
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun buildRepository(
        beforeCommitHook: (() -> Unit)? = null,
    ): DualModeCustodyRepository = DualModeCustodyRepository(
        context = context,
        contentResolver = context.contentResolver,
        messageMetaDao = database.messageMetaDao(),
        vaultEnvelopeDao = database.vaultEnvelopeDao(),
        vaultMediaCryptoEngine = cryptoEngine,
        canAccessTelephonyProvider = { isRoleSmsHeld.get() },
        ioDispatcher = Dispatchers.Unconfined,
        beforeVaultDatabaseCommitHook = beforeCommitHook,
    )

    @Test
    fun softDelete_hidesSmsAndMmsFromInboxAndSearch_preservesTelephonyRows_andRestoresLocallyWithZeroProviderWrites() =
        runBlocking {
            val now = EpochMillis(1_765_100_000_000L)
            val smsProviderId = provider.seedSms(
                threadId = 10L,
                address = "AX-HDFCBK-S",
                body = "Acct XX4821 debited for INR 2,450.00",
                dateMillis = now.value - 3_600_000L,
            )
            val mmsAttachmentBytes = "JPEG_CLINIC_RECEIPT_PAYLOAD_BYTES".encodeToByteArray()
            val seededMms = provider.seedMms(
                threadId = 20L,
                senderAddress = "+919876543210",
                recipientAddress = "+919999988888",
                dateSeconds = (now.value / 1_000L) - 1_800L,
                subject = "Receipt",
                smilMarkup = "<smil><body><par><img src=\"receipt.jpg\"/></par></body></smil>",
                captionText = "Attached clinic receipt",
                binaryFileName = "receipt.jpg",
                binaryContentType = "image/jpeg",
                binaryBytes = mmsAttachmentBytes,
            )

            val repo = buildRepository()
            repo.syncFromTelephonyProvider(now)
            assertEquals(2, repo.getActiveInboxMessages().size)
            val writesBeforeTrash = repo.telephonyProviderWriteCount

            // Acceptance Criterion 1: Soft-delete both SMS and MMS
            val activeIds = repo.getActiveInboxMessages().map { it.messageId }
            val trashedCount = repo.softDeleteMessagesToRecycleBin(activeIds, now)
            assertEquals(2, trashedCount)
            assertEquals(
                "Soft-delete must perform zero TelephonyProvider writes",
                writesBeforeTrash,
                repo.telephonyProviderWriteCount,
            )

            // Hidden from active inbox & search
            assertTrue(repo.getActiveInboxMessages().isEmpty())
            assertTrue(repo.searchActiveInboxMessages("XX4821").isEmpty())
            assertTrue(repo.searchActiveInboxMessages("clinic").isEmpty())

            // Listed in Recycle Bin with 30-day window
            val binItems = repo.getRecycleBinSummaries(now.value)
            assertEquals(2, binItems.size)
            assertEquals("30 days left", binItems.first().formatDaysLeftBadge(now.value))

            // Underlying TelephonyProvider SMS, MMS (pdu, addr, part), and _data file remain 100% intact!
            assertTrue(provider.hasSms(smsProviderId))
            assertTrue(provider.hasMms(seededMms.mmsId))
            assertEquals(2, provider.countMmsAddrs(seededMms.mmsId))
            assertEquals(3, provider.countMmsParts(seededMms.mmsId))
            assertTrue(seededMms.binaryDataFile.exists())

            // Success metric 2: Restoring within 30 days completes via pure local SQLCipher update (0 provider writes)
            val writesBeforeRestore = repo.telephonyProviderWriteCount
            val restoredCount = repo.restoreMessagesFromRecycleBin(activeIds, now.plusMillis(60_000L))
            assertEquals(2, restoredCount)
            assertEquals(
                "Restoring from Recycle Bin within 30 days must perform zero TelephonyProvider writes",
                writesBeforeRestore,
                repo.telephonyProviderWriteCount,
            )
            assertEquals(2, repo.getActiveInboxMessages().size)
            assertTrue(repo.getRecycleBinSummaries(now.value).isEmpty())
        }

    @Test
    fun deletePermanentlyNow_immediatelyRemovesRowsFromBothTelephonyProviderAndSqlCipher() =
        runBlocking {
            val now = EpochMillis(1_765_200_000_000L)
            val smsId = provider.seedSms(
                threadId = 11L,
                address = "AD-AIRTEL-S",
                body = "Your monthly statement is ready",
                dateMillis = now.value,
            )
            val seededMms = provider.seedMms(
                threadId = 12L,
                senderAddress = "+919811112222",
                recipientAddress = "+919999988888",
                dateSeconds = now.toMmsProviderSeconds(),
                subject = "Bill",
                smilMarkup = "<smil/>",
                captionText = "Statement PDF",
                binaryFileName = "bill.pdf",
                binaryContentType = "application/pdf",
                binaryBytes = ByteArray(1024) { 0x5A },
            )

            val repo = buildRepository()
            repo.syncFromTelephonyProvider(now)
            val allIds = repo.getActiveInboxMessages().map { it.messageId }
            repo.softDeleteMessagesToRecycleBin(allIds, now)
            assertEquals(2, repo.getRecycleBinSummaries(now.value).size)

            // Acceptance Criterion 2: Tapping "Delete permanently now" removes from TelephonyProvider and SQLCipher
            val smsMeta = database.messageMetaDao().getByProviderId("SMS", smsId)!!
            val outcome = repo.deletePermanentlyNow(listOf(smsMeta.messageId))
            assertTrue(outcome is PermanentDeleteOutcome.Deleted)
            assertFalse("SMS row must be deleted from TelephonyProvider", provider.hasSms(smsId))
            assertNull(database.messageMetaDao().getById(smsMeta.messageId))
            assertEquals(1, repo.getRecycleBinSummaries(now.value).size)

            // Empty remaining MMS item permanently
            val emptyOutcome = repo.emptyRecycleBinNow()
            assertTrue(emptyOutcome is PermanentDeleteOutcome.Deleted)
            assertFalse("MMS PDU must be deleted from TelephonyProvider", provider.hasMms(seededMms.mmsId))
            assertEquals(0, provider.countMmsAddrs(seededMms.mmsId))
            assertEquals(0, provider.countMmsParts(seededMms.mmsId))
            assertFalse("MMS _data file must be deleted", seededMms.binaryDataFile.exists())
            assertTrue(repo.getRecycleBinSummaries(now.value).isEmpty())
        }

    @Test
    fun moveToPrivateVault_requiresConfirmation_guardsAgainstPreCommitFailure_exemptsFromObserver_andUnvaultsMms() =
        runBlocking {
            val now = EpochMillis(1_765_300_000_000L)
            val clinicPhone = "+919820012345"
            val smsId = provider.seedSms(
                threadId = 55L,
                address = clinicPhone,
                body = "Dr. Mehta Clinic appointment confirmed for 4:30 PM",
                dateMillis = now.value - 10_000L,
            )
            val xrayBytes = ByteArray(96 * 1024) { idx -> ((idx * 17 + 3) and 0xFF).toByte() }
            val smilXml = "<smil><head/><body/></smil>"
            val seededMms = provider.seedMms(
                threadId = 55L,
                senderAddress = clinicPhone,
                recipientAddress = "+919900011111",
                dateSeconds = 1_765_300_000L,
                subject = "Dr. Mehta Lab Scan",
                smilMarkup = smilXml,
                captionText = "Confidential diagnostic scan attached",
                binaryFileName = "diagnostic_scan.png",
                binaryContentType = "image/png",
                binaryBytes = xrayBytes,
            )

            // 1. Guardrail 2 Failure-Injection Test: if SQLCipher commit throws after Tink flushes media,
            // TelephonyProvider rows & _data files MUST NOT be deleted and staged Tink blobs must be wiped!
            val failingRepo = buildRepository(
                beforeCommitHook = {
                    throw IOException("Simulated SQLCipher commit crash before transaction finishes")
                },
            )
            failingRepo.syncFromTelephonyProvider(now)
            val convKey = CustodyMessageFingerprinter.buildConversationKey(clinicPhone)

            val thrown = runCatching {
                failingRepo.moveConversationToPrivateVault(
                    conversationKey = convKey,
                    confirmedByUser = true,
                    now = now,
                )
            }.exceptionOrNull()
            assertNotNull("Expected simulated commit failure", thrown)
            assertTrue("SMS must remain in TelephonyProvider on failure", provider.hasSms(smsId))
            assertTrue("MMS PDU must remain in TelephonyProvider on failure", provider.hasMms(seededMms.mmsId))
            assertEquals(2, provider.countMmsAddrs(seededMms.mmsId))
            assertEquals(3, provider.countMmsParts(seededMms.mmsId))
            assertTrue("Cleartext _data file must remain untouched on failure", seededMms.binaryDataFile.exists())
            assertTrue(
                "Staged Tink encrypted blobs must be cleaned up on failure",
                vaultRootDir.walkTopDown().filter { it.isFile }.toList().isEmpty(),
            )

            // 2. Requirement 5: Unconfirmed vault call is rejected without touching TelephonyProvider
            val repo = buildRepository()
            val unconfirmed = repo.moveConversationToPrivateVault(
                conversationKey = convKey,
                confirmedByUser = false,
                now = now,
            )
            assertEquals(VaultMigrationOutcome.ConfirmationRequired, unconfirmed)
            assertTrue(provider.hasSms(smsId))
            assertTrue(provider.hasMms(seededMms.mmsId))

            // 3. Acceptance Criterion 3: Confirming "Move to Private Vault" snapshots SMS + MMS (pdu, addr,
            // SMIL part, Tink-encrypted _data) and removes sms, pdu, part, addr, and _data from TelephonyProvider
            val moved = repo.moveConversationToPrivateVault(
                conversationKey = convKey,
                confirmedByUser = true,
                now = now,
            )
            assertTrue(moved is VaultMigrationOutcome.MovedToVault)
            moved as VaultMigrationOutcome.MovedToVault
            assertEquals(2, moved.vaultedMessageCount)
            assertEquals(1, moved.encryptedMediaBlobCount)

            assertFalse("Vaulted SMS must be removed from TelephonyProvider", provider.hasSms(smsId))
            assertFalse("Vaulted MMS PDU must be removed from TelephonyProvider", provider.hasMms(seededMms.mmsId))
            assertEquals(0, provider.countMmsAddrs(seededMms.mmsId))
            assertEquals(0, provider.countMmsParts(seededMms.mmsId))
            assertFalse("Vaulted MMS _data file must be removed", seededMms.binaryDataFile.exists())

            // Active inbox & search exclude vaulted threads, while Vault summary lists them
            assertTrue(repo.getActiveInboxMessages().isEmpty())
            assertTrue(repo.searchActiveInboxMessages("Mehta").isEmpty())
            val vaultThreads = repo.getVaultThreadSummaries()
            assertEquals(1, vaultThreads.size)
            assertEquals(2, vaultThreads.single().messageCount)
            assertEquals(1, vaultThreads.single().mmsAttachmentCount)

            // 4. Acceptance Criterion 4: Running ContentObserver sync preserves vaulted threads in SQLCipher
            // AND keeps soft-deleted items hidden in Recycle Bin!
            val extraTrashSmsId = provider.seedSms(
                threadId = 88L,
                address = "AX-BANK-S",
                body = "Soft-deleted OTP 000000",
                dateMillis = now.value,
            )
            repo.syncFromTelephonyProvider(now)
            val extraMeta = database.messageMetaDao().getByProviderId("SMS", extraTrashSmsId)!!
            repo.softDeleteMessagesToRecycleBin(listOf(extraMeta.messageId), now)

            val observer = TelephonySyncContentObserver(
                contentResolver = context.contentResolver,
                custodyRepository = repo,
            )
            val syncAfterVault = repo.syncFromTelephonyProvider(now.plusMillis(5_000L))
            assertTrue(syncAfterVault is TelephonySyncResult.Synced)
            syncAfterVault as TelephonySyncResult.Synced
            assertEquals("Vaulted rows must never be pruned by ContentObserver sync", 2, syncAfterVault.preservedVaultedCount)
            assertEquals("Soft-deleted Recycle Bin rows must stay hidden across sync", 1, syncAfterVault.preservedTrashedCount)
            assertTrue(repo.getActiveInboxMessages().isEmpty())
            assertEquals(1, repo.getVaultThreadSummaries().size)
            assertEquals(1, repo.getRecycleBinSummaries(now.value).size)
            observer.unregister()

            // 5. Acceptance Criterion 5: Unvaulting restores SMS and MMS pdu (epoch seconds), addr, SMIL/text part,
            // and binary _data attachment bytes into TelephonyProvider, and wipes Tink blobs!
            val unvaultOutcome = repo.unvaultConversationToTelephony(
                conversationKey = convKey,
                now = now.plusMillis(15_000L),
            )
            assertTrue(unvaultOutcome is UnvaultOutcome.RestoredToTelephony)
            unvaultOutcome as UnvaultOutcome.RestoredToTelephony
            assertEquals(2, unvaultOutcome.restoredMessageCount)
            assertEquals(1, unvaultOutcome.restoredAttachmentCount)

            // Vault is now empty and Tink encrypted files have been wiped
            assertTrue(repo.getVaultThreadSummaries().isEmpty())
            assertTrue(
                "Tink vault media files must be wiped after unvaulting",
                vaultRootDir.walkTopDown().filter { it.isFile }.toList().isEmpty(),
            )

            // Active inbox now shows the 2 restored messages (while soft-deleted AX-BANK-S stays in Recycle Bin)
            val restoredActive = repo.getActiveInboxMessages()
            assertEquals(2, restoredActive.size)
            val restoredMmsMeta = restoredActive.single { it.protocol == MessageProtocol.MMS.name }
            val newMmsProviderId = restoredMmsMeta.providerMessageId!!

            // Verify restored MMS PDU timestamp in content://mms is stored in whole epoch seconds (1_765_300_000L)
            context.contentResolver.query(
                ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, newMmsProviderId),
                null,
                null,
                null,
                null,
            )!!.use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(
                    1_765_300_000L,
                    cursor.getLong(cursor.getColumnIndexOrThrow(Telephony.Mms.DATE)),
                )
                assertEquals(
                    "Dr. Mehta Lab Scan",
                    cursor.getString(cursor.getColumnIndexOrThrow(Telephony.Mms.SUBJECT)),
                )
            }

            // Verify restored Addr rows
            assertEquals(2, provider.countMmsAddrs(newMmsProviderId))

            // Verify restored SMIL, caption text, and decrypted binary attachment bytes match byte-for-byte
            assertEquals(3, provider.countMmsParts(newMmsProviderId))
            val restoredParts = provider.getPartsForMms(newMmsProviderId)
            assertEquals(smilXml, restoredParts.single { it.contentType == "application/smil" }.inlineText)
            assertEquals(
                "Confidential diagnostic scan attached",
                restoredParts.single { it.contentType == "text/plain" }.inlineText,
            )
            val restoredImagePart = restoredParts.single { it.contentType == "image/png" }
            val restoredBytes = context.contentResolver.openInputStream(
                MmsUris.singlePartUri(restoredImagePart.id),
            )!!.use { it.readBytes() }
            assertArrayEquals(xrayBytes, restoredBytes)
        }

    @Test
    fun expiredTrashPurgeWorker_pausesWhenRoleSmsIsLost_andPurgesExpiredRowsOnceRoleSmsReturns() =
        runBlocking {
            val day0 = EpochMillis(1_765_000_000_000L)
            val expiredSmsId = provider.seedSms(
                threadId = 31L,
                address = "AX-OLD-S",
                body = "31 days old trashed message",
                dateMillis = day0.value,
            )
            val recentSmsId = provider.seedSms(
                threadId = 32L,
                address = "AX-RECENT-S",
                body = "5 days old trashed message",
                dateMillis = day0.value,
            )

            val repo = buildRepository()
            repo.syncFromTelephonyProvider(day0)

            val expiredMeta = database.messageMetaDao().getByProviderId("SMS", expiredSmsId)!!
            val recentMeta = database.messageMetaDao().getByProviderId("SMS", recentSmsId)!!

            // Trash expiredMeta at day 0 (purge_after = day 30), and recentMeta at day 26 (purge_after = day 56)
            repo.softDeleteMessagesToRecycleBin(listOf(expiredMeta.messageId), day0)
            repo.softDeleteMessagesToRecycleBin(
                listOf(recentMeta.messageId),
                day0.plusMillis(26L * RetentionPolicy.MILLIS_PER_DAY),
            )

            val day31Millis = day0.plusMillis(31L * RetentionPolicy.MILLIS_PER_DAY).value
            val workerFactory = object : WorkerFactory() {
                override fun createWorker(
                    appContext: Context,
                    workerClassName: String,
                    workerParameters: WorkerParameters,
                ): ListenableWorker = ExpiredTrashPurgeWorker(
                    appContext = appContext,
                    workerParams = workerParameters,
                    overrideRepository = repo,
                    clockNowMillis = { day31Millis },
                )
            }

            // Guardrail 5: Lose ROLE_SMS -> Worker MUST pause provider & SQLCipher deletes!
            isRoleSmsHeld.set(false)
            val pausedWorker = TestListenableWorkerBuilder<ExpiredTrashPurgeWorker>(context)
                .setWorkerFactory(workerFactory)
                .build()
            assertEquals(ListenableWorker.Result.success(), pausedWorker.doWork())
            assertTrue("Expired SMS must remain in TelephonyProvider while ROLE_SMS is lost", provider.hasSms(expiredSmsId))
            assertEquals(2, repo.getRecycleBinSummaries(day31Millis).size)

            // Requirement 4: Restore ROLE_SMS -> Worker purges expired (>30d) row while preserving recent (<30d) row
            isRoleSmsHeld.set(true)
            val activeWorker = TestListenableWorkerBuilder<ExpiredTrashPurgeWorker>(context)
                .setWorkerFactory(workerFactory)
                .build()
            assertEquals(ListenableWorker.Result.success(), activeWorker.doWork())

            assertFalse("Expired (>30d) SMS must be purged from TelephonyProvider", provider.hasSms(expiredSmsId))
            assertNull(database.messageMetaDao().getById(expiredMeta.messageId))
            assertTrue("Recent (<30d) SMS must remain in TelephonyProvider", provider.hasSms(recentSmsId))
            assertEquals(1, repo.getRecycleBinSummaries(day31Millis).size)
        }
}

/**
 * In-memory + real-file Robolectric `TelephonyProvider` supporting `content://sms` and
 * `content://mms` (`pdu`, `addr`, `part`, and `openFile` `_data` streams).
 */
class FakeTelephonyContentProvider : ContentProvider() {

    data class SeededMmsHandle(
        val mmsId: Long,
        val binaryPartId: Long,
        val binaryDataFile: File,
    )

    data class StoredPart(
        val id: Long,
        val mmsId: Long,
        val values: ContentValues,
    ) {
        val seq: Int get() = values.getAsInteger(Telephony.Mms.Part.SEQ) ?: 0
        val contentType: String get() = values.getAsString(Telephony.Mms.Part.CONTENT_TYPE).orEmpty()
        val inlineText: String? get() = values.getAsString(Telephony.Mms.Part.TEXT)
        val dataPath: String? get() = values.getAsString(Telephony.Mms.Part._DATA)
    }

    override fun onCreate(): Boolean = true

    fun seedSms(
        threadId: Long,
        address: String,
        body: String,
        dateMillis: Long,
        type: Int = Telephony.Sms.MESSAGE_TYPE_INBOX,
    ): Long {
        val values = ContentValues().apply {
            put(Telephony.Sms.THREAD_ID, threadId)
            put(Telephony.Sms.ADDRESS, address)
            put(Telephony.Sms.BODY, body)
            put(Telephony.Sms.DATE, dateMillis)
            put(Telephony.Sms.DATE_SENT, dateMillis)
            put(Telephony.Sms.TYPE, type)
            put(Telephony.Sms.READ, 1)
            put(Telephony.Sms.SEEN, 1)
            put(Telephony.Sms.STATUS, Telephony.Sms.STATUS_NONE)
            put(Telephony.Sms.SUBSCRIPTION_ID, 1)
        }
        val uri = insert(Telephony.Sms.CONTENT_URI, values)!!
        return ContentUris.parseId(uri)
    }

    fun seedMms(
        threadId: Long,
        senderAddress: String,
        recipientAddress: String,
        dateSeconds: Long,
        subject: String,
        smilMarkup: String,
        captionText: String,
        binaryFileName: String,
        binaryContentType: String,
        binaryBytes: ByteArray,
    ): SeededMmsHandle {
        val pduValues = ContentValues().apply {
            put(Telephony.Mms.THREAD_ID, threadId)
            put(Telephony.Mms.DATE, dateSeconds)
            put(Telephony.Mms.DATE_SENT, dateSeconds)
            put(Telephony.Mms.MESSAGE_BOX, Telephony.Mms.MESSAGE_BOX_INBOX)
            put(Telephony.Mms.READ, 1)
            put(Telephony.Mms.SEEN, 1)
            put(Telephony.Mms.MESSAGE_ID, "m-id-$dateSeconds")
            put(Telephony.Mms.SUBJECT, subject)
            put(Telephony.Mms.SUBJECT_CHARSET, 106)
            put(Telephony.Mms.CONTENT_TYPE, "application/vnd.wap.multipart.related")
            put(Telephony.Mms.MESSAGE_TYPE, 132)
            put(Telephony.Mms.MMS_VERSION, 18)
            put(Telephony.Mms.SUBSCRIPTION_ID, 1)
        }
        val mmsId = ContentUris.parseId(insert(Telephony.Mms.CONTENT_URI, pduValues)!!)

        insert(
            MmsUris.addrUriForMessage(mmsId),
            ContentValues().apply {
                put(Telephony.Mms.Addr.MSG_ID, mmsId)
                put(Telephony.Mms.Addr.ADDRESS, senderAddress)
                put(Telephony.Mms.Addr.TYPE, 137) // PduHeaders.FROM
                put(Telephony.Mms.Addr.CHARSET, 106)
            },
        )
        insert(
            MmsUris.addrUriForMessage(mmsId),
            ContentValues().apply {
                put(Telephony.Mms.Addr.MSG_ID, mmsId)
                put(Telephony.Mms.Addr.ADDRESS, recipientAddress)
                put(Telephony.Mms.Addr.TYPE, 151) // PduHeaders.TO
                put(Telephony.Mms.Addr.CHARSET, 106)
            },
        )

        // Part 0: SMIL presentation
        insert(
            MmsUris.partUriForMessage(mmsId),
            ContentValues().apply {
                put(Telephony.Mms.Part.MSG_ID, mmsId)
                put(Telephony.Mms.Part.SEQ, -1)
                put(Telephony.Mms.Part.CONTENT_TYPE, "application/smil")
                put(Telephony.Mms.Part.NAME, "smil.xml")
                put(Telephony.Mms.Part.CONTENT_ID, "<smil>")
                put(Telephony.Mms.Part.TEXT, smilMarkup)
            },
        )
        // Part 1: Inline text caption
        insert(
            MmsUris.partUriForMessage(mmsId),
            ContentValues().apply {
                put(Telephony.Mms.Part.MSG_ID, mmsId)
                put(Telephony.Mms.Part.SEQ, 0)
                put(Telephony.Mms.Part.CONTENT_TYPE, "text/plain")
                put(Telephony.Mms.Part.CHARSET, 106)
                put(Telephony.Mms.Part.TEXT, captionText)
            },
        )
        // Part 2: Binary _data attachment
        val partId = ContentUris.parseId(
            insert(
                MmsUris.partUriForMessage(mmsId),
                ContentValues().apply {
                    put(Telephony.Mms.Part.MSG_ID, mmsId)
                    put(Telephony.Mms.Part.SEQ, 1)
                    put(Telephony.Mms.Part.CONTENT_TYPE, binaryContentType)
                    put(Telephony.Mms.Part.FILENAME, binaryFileName)
                    put(Telephony.Mms.Part.NAME, binaryFileName)
                    put(Telephony.Mms.Part.CONTENT_LOCATION, binaryFileName)
                },
            )!!,
        )
        val dataFile = File(partsDirectory, "PART_${mmsId}_${partId}_$binaryFileName")
        dataFile.writeBytes(binaryBytes)
        mmsParts[partId]?.values?.put(Telephony.Mms.Part._DATA, dataFile.absolutePath)

        return SeededMmsHandle(mmsId = mmsId, binaryPartId = partId, binaryDataFile = dataFile)
    }

    fun hasSms(id: Long): Boolean = smsRows.containsKey(id)
    fun hasMms(id: Long): Boolean = mmsRows.containsKey(id)
    fun countMmsAddrs(mmsId: Long): Int = mmsAddrs[mmsId]?.size ?: 0
    fun countMmsParts(mmsId: Long): Int = mmsParts.values.count { it.mmsId == mmsId }
    fun getPartsForMms(mmsId: Long): List<StoredPart> =
        mmsParts.values.filter { it.mmsId == mmsId }.sortedBy { it.seq }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val segments = uri.pathSegments
        return when (uri.authority) {
            "sms" -> {
                val rows = if (segments.size == 1 && segments[0].toLongOrNull() != null) {
                    listOfNotNull(smsRows[segments[0].toLong()])
                } else {
                    smsRows.values.toList()
                }
                buildCursor(rows, projection ?: SMS_COLUMNS)
            }

            "mms" -> when {
                segments.size == 2 && segments[1] == "addr" -> {
                    val mmsId = segments[0].toLong()
                    buildCursor(mmsAddrs[mmsId].orEmpty(), projection ?: MMS_ADDR_COLUMNS)
                }

                segments.size == 2 && segments[1] == "part" -> {
                    val mmsId = segments[0].toLong()
                    val parts = mmsParts.values
                        .filter { it.mmsId == mmsId }
                        .sortedWith(compareBy({ it.seq }, { it.id }))
                        .map { it.values }
                    buildCursor(parts, projection ?: MMS_PART_COLUMNS)
                }

                segments.size == 2 && segments[0] == "part" -> {
                    val partId = segments[1].toLong()
                    buildCursor(listOfNotNull(mmsParts[partId]?.values), projection ?: MMS_PART_COLUMNS)
                }

                segments.size == 1 && segments[0].toLongOrNull() != null -> {
                    val mmsId = segments[0].toLong()
                    buildCursor(listOfNotNull(mmsRows[mmsId]), projection ?: MMS_PDU_COLUMNS)
                }

                else -> buildCursor(mmsRows.values.toList(), projection ?: MMS_PDU_COLUMNS)
            }

            else -> MatrixCursor(projection ?: arrayOf(BaseColumns._ID))
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        val copy = ContentValues(values ?: ContentValues())
        val segments = uri.pathSegments
        return when (uri.authority) {
            "sms" -> {
                val id = idGenerator.incrementAndGet()
                copy.put(BaseColumns._ID, id)
                smsRows[id] = copy
                ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, id)
            }

            "mms" -> when {
                segments.size == 2 && segments[1] == "addr" -> {
                    val mmsId = segments[0].toLong()
                    val id = idGenerator.incrementAndGet()
                    copy.put(BaseColumns._ID, id)
                    copy.put(Telephony.Mms.Addr.MSG_ID, mmsId)
                    mmsAddrs.getOrPut(mmsId) { mutableListOf() }.add(copy)
                    Uri.withAppendedPath(uri, id.toString())
                }

                segments.size == 2 && segments[1] == "part" -> {
                    val mmsId = segments[0].toLong()
                    val id = idGenerator.incrementAndGet()
                    copy.put(BaseColumns._ID, id)
                    copy.put(Telephony.Mms.Part.MSG_ID, mmsId)
                    mmsParts[id] = StoredPart(id = id, mmsId = mmsId, values = copy)
                    MmsUris.singlePartUri(id)
                }

                else -> {
                    val id = idGenerator.incrementAndGet()
                    copy.put(BaseColumns._ID, id)
                    mmsRows[id] = copy
                    ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, id)
                }
            }

            else -> null
        }
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        val segments = uri.pathSegments
        return when (uri.authority) {
            "sms" -> {
                if (segments.size == 1 && segments[0].toLongOrNull() != null) {
                    if (smsRows.remove(segments[0].toLong()) != null) 1 else 0
                } else {
                    val count = smsRows.size
                    smsRows.clear()
                    count
                }
            }

            "mms" -> when {
                segments.size == 2 && segments[1] == "addr" -> {
                    val mmsId = segments[0].toLong()
                    mmsAddrs.remove(mmsId)?.size ?: 0
                }

                segments.size == 2 && segments[1] == "part" -> {
                    val mmsId = segments[0].toLong()
                    val matching = mmsParts.values.filter { it.mmsId == mmsId }
                    matching.forEach { part ->
                        part.dataPath?.let { File(it).delete() }
                        mmsParts.remove(part.id)
                    }
                    matching.size
                }

                segments.size == 1 && segments[0].toLongOrNull() != null -> {
                    val mmsId = segments[0].toLong()
                    if (mmsRows.remove(mmsId) != null) 1 else 0
                }

                else -> 0
            }

            else -> 0
        }
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    override fun getType(uri: Uri): String? = null

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val segments = uri.pathSegments
        require(uri.authority == "mms" && segments.size == 2 && segments[0] == "part") {
            "Unsupported openFile URI: $uri"
        }
        val partId = segments[1].toLong()
        val stored = mmsParts[partId] ?: throw java.io.FileNotFoundException("No part $partId")
        val existingPath = stored.dataPath
        val targetFile = if (!existingPath.isNullOrBlank()) {
            File(existingPath)
        } else {
            File(partsDirectory, "PART_RESTORED_${stored.mmsId}_$partId.bin").also {
                stored.values.put(Telephony.Mms.Part._DATA, it.absolutePath)
            }
        }
        val pfdMode = if (mode.contains("w")) {
            targetFile.parentFile?.mkdirs()
            ParcelFileDescriptor.MODE_CREATE or
                ParcelFileDescriptor.MODE_TRUNCATE or
                ParcelFileDescriptor.MODE_WRITE_ONLY
        } else {
            ParcelFileDescriptor.MODE_READ_ONLY
        }
        return ParcelFileDescriptor.open(targetFile, pfdMode)
    }

    private fun buildCursor(rows: List<ContentValues>, columns: Array<out String>): Cursor {
        val cursor = MatrixCursor(columns)
        for (row in rows) {
            val values = Array<Any?>(columns.size) { idx -> row.get(columns[idx]) }
            cursor.addRow(values)
        }
        return cursor
    }

    companion object {
        private val idGenerator = AtomicLong(1000L)
        private val smsRows = LinkedHashMap<Long, ContentValues>()
        private val mmsRows = LinkedHashMap<Long, ContentValues>()
        private val mmsAddrs = LinkedHashMap<Long, MutableList<ContentValues>>()
        private val mmsParts = LinkedHashMap<Long, StoredPart>()
        private lateinit var partsDirectory: File

        fun reset(partsDir: File) {
            idGenerator.set(1000L)
            smsRows.clear()
            mmsRows.clear()
            mmsAddrs.clear()
            mmsParts.clear()
            partsDirectory = partsDir
        }

        private val SMS_COLUMNS = arrayOf(
            BaseColumns._ID,
            Telephony.Sms.THREAD_ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.PERSON,
            Telephony.Sms.DATE,
            Telephony.Sms.DATE_SENT,
            Telephony.Sms.PROTOCOL,
            Telephony.Sms.READ,
            Telephony.Sms.STATUS,
            Telephony.Sms.TYPE,
            Telephony.Sms.REPLY_PATH_PRESENT,
            Telephony.Sms.SUBJECT,
            Telephony.Sms.BODY,
            Telephony.Sms.SERVICE_CENTER,
            Telephony.Sms.LOCKED,
            Telephony.Sms.ERROR_CODE,
            Telephony.Sms.SUBSCRIPTION_ID,
            Telephony.Sms.CREATOR,
            Telephony.Sms.SEEN,
        )

        private val MMS_PDU_COLUMNS = arrayOf(
            BaseColumns._ID,
            Telephony.Mms.THREAD_ID,
            Telephony.Mms.DATE,
            Telephony.Mms.DATE_SENT,
            Telephony.Mms.MESSAGE_BOX,
            Telephony.Mms.READ,
            Telephony.Mms.SEEN,
            Telephony.Mms.MESSAGE_ID,
            Telephony.Mms.SUBJECT,
            Telephony.Mms.SUBJECT_CHARSET,
            Telephony.Mms.CONTENT_TYPE,
            Telephony.Mms.CONTENT_LOCATION,
            Telephony.Mms.EXPIRY,
            Telephony.Mms.MESSAGE_CLASS,
            Telephony.Mms.MESSAGE_TYPE,
            Telephony.Mms.MMS_VERSION,
            Telephony.Mms.MESSAGE_SIZE,
            Telephony.Mms.PRIORITY,
            Telephony.Mms.READ_REPORT,
            Telephony.Mms.REPORT_ALLOWED,
            Telephony.Mms.RESPONSE_STATUS,
            Telephony.Mms.STATUS,
            Telephony.Mms.TRANSACTION_ID,
            Telephony.Mms.DELIVERY_REPORT,
            Telephony.Mms.LOCKED,
            Telephony.Mms.SUBSCRIPTION_ID,
            Telephony.Mms.CREATOR,
            Telephony.Mms.TEXT_ONLY,
        )

        private val MMS_ADDR_COLUMNS = arrayOf(
            BaseColumns._ID,
            Telephony.Mms.Addr.MSG_ID,
            Telephony.Mms.Addr.ADDRESS,
            Telephony.Mms.Addr.TYPE,
            Telephony.Mms.Addr.CHARSET,
            Telephony.Mms.Addr.CONTACT_ID,
        )

        private val MMS_PART_COLUMNS = arrayOf(
            BaseColumns._ID,
            Telephony.Mms.Part.MSG_ID,
            Telephony.Mms.Part.SEQ,
            Telephony.Mms.Part.CONTENT_TYPE,
            Telephony.Mms.Part.NAME,
            Telephony.Mms.Part.CHARSET,
            Telephony.Mms.Part.CONTENT_DISPOSITION,
            Telephony.Mms.Part.FILENAME,
            Telephony.Mms.Part.CONTENT_ID,
            Telephony.Mms.Part.CONTENT_LOCATION,
            Telephony.Mms.Part.CT_START,
            Telephony.Mms.Part.CT_TYPE,
            Telephony.Mms.Part.TEXT,
            Telephony.Mms.Part._DATA,
        )
    }
}
