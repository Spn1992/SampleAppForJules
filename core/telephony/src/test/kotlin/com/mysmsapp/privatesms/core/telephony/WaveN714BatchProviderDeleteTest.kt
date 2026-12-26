package com.mysmsapp.privatesms.core.telephony

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.listStoredCiphertextFiles
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN714BatchProviderDeleteTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var dao: VaultTrashDao
    private lateinit var provider: AospSimulatingTelephonyProvider
    private lateinit var vaultFilesDir: File
    private lateinit var crypto: TinkStreamingAttachmentCrypto
    private lateinit var reconciler: TelephonySyncReconciler
    private var clockMillis: Long = 1_766_000_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        dao = database.vaultTrashDao()
        provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("provider_mms_parts"))
        vaultFilesDir = tempFolder.newFolder("vault_files")
        crypto = TinkStreamingAttachmentCrypto(vaultFilesDir, EphemeralAesGcmKeyWrapper())
        val baseStateMachine =
            VaultTrashStateMachine(
                dao = dao,
                providerGateway = provider,
                attachmentCrypto = crypto,
                clockMillis = { clockMillis },
            )
        reconciler =
            TelephonySyncReconciler(
                dao = dao,
                providerGateway = provider,
                stateMachine = baseStateMachine,
                clockMillis = { clockMillis },
            )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun androidGateway_deleteSmsAndMmsBatch_deduplicatesChunksBy500WithParameterizedInClause() {
        val smsProvider = Robolectric.setupContentProvider(RecordingDeleteContentProvider::class.java, "sms")
        val mmsProvider = Robolectric.setupContentProvider(RecordingDeleteContentProvider::class.java, "mms")
        val gateway = AndroidTelephonyProviderGateway(context)

        assertEquals(0, gateway.deleteSmsBatch(emptyList()))
        assertEquals(0, gateway.deleteMmsBatch(emptyList()))
        assertTrue(smsProvider.recordedDeletes.isEmpty())
        assertTrue(mmsProvider.recordedDeletes.isEmpty())

        val idsWithDuplicates = (1L..505L).toList() + listOf(1L, 250L, 505L)
        val smsDeleted = gateway.deleteSmsBatch(idsWithDuplicates)
        val mmsDeleted = gateway.deleteMmsBatch(idsWithDuplicates)

        assertEquals(505, smsDeleted)
        assertEquals(505, mmsDeleted)
        assertEquals(2, smsProvider.recordedDeletes.size)
        assertEquals(2, mmsProvider.recordedDeletes.size)

        val firstSmsCall = smsProvider.recordedDeletes[0]
        val secondSmsCall = smsProvider.recordedDeletes[1]
        assertEquals(Telephony.Sms.CONTENT_URI, firstSmsCall.uri)
        assertEquals("${Telephony.Sms._ID} IN (${List(500) { "?" }.joinToString(",")})", firstSmsCall.selection)
        assertEquals((1L..500L).map { it.toString() }, firstSmsCall.selectionArgs)
        assertEquals("${Telephony.Sms._ID} IN (?,?,?,?,?)", secondSmsCall.selection)
        assertEquals((501L..505L).map { it.toString() }, secondSmsCall.selectionArgs)

        val firstMmsCall = mmsProvider.recordedDeletes[0]
        val secondMmsCall = mmsProvider.recordedDeletes[1]
        assertEquals(Telephony.Mms.CONTENT_URI, firstMmsCall.uri)
        assertEquals("${Telephony.Mms._ID} IN (${List(500) { "?" }.joinToString(",")})", firstMmsCall.selection)
        assertEquals((1L..500L).map { it.toString() }, firstMmsCall.selectionArgs)
        assertEquals("${Telephony.Mms._ID} IN (?,?,?,?,?)", secondMmsCall.selection)
        assertEquals((501L..505L).map { it.toString() }, secondMmsCall.selectionArgs)
    }

    @Test
    fun bulkHide64Sms_invokesDeleteSmsBatch4TimesInsteadOf64SingleDeletes() =
        runTest {
            repeat(64) { index ->
                provider.seedSms(
                    address = "+15550100001",
                    body = "Bulk SMS #$index",
                    dateMillis = clockMillis + index,
                )
            }
            reconciler.reconcileWithProvider()
            val metaIds = dao.getMessagesByState(MessageStorageState.PROVIDER_BACKED).map { it.messageMetaId }
            assertEquals(64, metaIds.size)

            val countingGateway = CountingDeleteGateway(provider)
            val stateMachine =
                VaultTrashStateMachine(
                    dao = dao,
                    providerGateway = countingGateway,
                    attachmentCrypto = crypto,
                    clockMillis = { clockMillis },
                )

            val locked = stateMachine.lockToVault(metaIds)
            assertEquals(64, locked.size)
            assertEquals(0, provider.currentSmsCount())
            assertEquals(4, countingGateway.deleteSmsBatchCalls.get())
            assertEquals(0, countingGateway.deleteSmsSingleCalls.get())
            assertEquals(0, countingGateway.deleteMmsBatchCalls.get())
            assertEquals(0, countingGateway.deleteMmsSingleCalls.get())
        }

    @Test
    fun mixedProtocolChunk_batchesMultiItemGroupsAndUsesSingleDeleteForOneItemGroup() =
        runTest {
            repeat(15) { index ->
                provider.seedSms("+15550200001", "Mixed SMS #$index", dateMillis = clockMillis + index)
            }
            seedGroupMms("Single MMS in chunk")
            reconciler.reconcileWithProvider()
            val metaIds = dao.getMessagesByState(MessageStorageState.PROVIDER_BACKED).map { it.messageMetaId }
            assertEquals(16, metaIds.size)

            val countingGateway = CountingDeleteGateway(provider)
            val stateMachine =
                VaultTrashStateMachine(
                    dao = dao,
                    providerGateway = countingGateway,
                    attachmentCrypto = crypto,
                    clockMillis = { clockMillis },
                )

            val trashed = stateMachine.moveToTrash(metaIds)
            assertEquals(16, trashed.size)
            assertEquals(0, provider.currentSmsCount())
            assertEquals(0, provider.currentMmsPduCount())
            assertEquals(1, countingGateway.deleteSmsBatchCalls.get())
            assertEquals(0, countingGateway.deleteSmsSingleCalls.get())
            assertEquals(0, countingGateway.deleteMmsBatchCalls.get())
            assertEquals(1, countingGateway.deleteMmsSingleCalls.get())
        }

    @Test
    fun partialSmsBatchDelete_keepsDeletedHiddenAndRollsBackSurvivingAndUnattemptedMms() =
        runTest {
            val sms1 = provider.seedSms("+15550300001", "SMS 1 deleted")
            val sms2 = provider.seedSms("+15550300002", "SMS 2 survives")
            val mms1 = seedGroupMms("Unattempted MMS")
            reconciler.reconcileWithProvider()
            val smsMeta1 = dao.findByProviderMessage(MessageProtocol.SMS, sms1)!!.messageMetaId
            val smsMeta2 = dao.findByProviderMessage(MessageProtocol.SMS, sms2)!!.messageMetaId
            val mmsMeta1 = dao.findByProviderMessage(MessageProtocol.MMS, mms1)!!.messageMetaId

            val partialGateway =
                object : TelephonyProviderGateway by provider {
                    override fun deleteSmsBatch(providerSmsIds: Collection<Long>): Int {
                        assertTrue(provider.deleteSms(sms1))
                        return 1
                    }
                }
            val cleanedPassbookIds = mutableListOf<String>()
            val cleanedReminderIds = mutableListOf<Long>()
            val stateMachine =
                VaultTrashStateMachine(
                    dao = dao,
                    providerGateway = partialGateway,
                    attachmentCrypto = crypto,
                    clockMillis = { clockMillis },
                    passbookCleanupHook = PassbookCleanupHook { ids -> cleanedPassbookIds.addAll(ids) },
                    reminderCleanupHook = ReminderCleanupHook { ids -> cleanedReminderIds.addAll(ids) },
                )

            try {
                stateMachine.lockToVault(listOf(smsMeta1, smsMeta2, mmsMeta1))
                fail("Expected VaultTrashTransitionException on partial SMS batch delete")
            } catch (_: VaultTrashTransitionException) {
                // Expected
            }

            assertEquals(MessageStorageState.VAULT_OWNED, dao.getMessageMetaById(smsMeta1)?.storageState)
            assertNull(provider.readSmsEnvelope(sms1))
            assertEquals(listOf("sms:$sms1"), cleanedPassbookIds)
            assertEquals(listOf(sms1), cleanedReminderIds)

            assertEquals(MessageStorageState.PROVIDER_BACKED, dao.getMessageMetaById(smsMeta2)?.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, dao.getMessageMetaById(mmsMeta1)?.storageState)
            assertNotNull(provider.readSmsEnvelope(sms2))
            assertNotNull(provider.readMmsRecord(mms1))
            assertTrue(
                "Unattempted MMS ciphertext must be unlinked on rollback",
                listStoredCiphertextFiles(vaultFilesDir).isEmpty(),
            )
        }

    @Test
    fun batchDeleteThrowingAfterPartialDeletion_reconcilesSurvivingRowsAndRollsBackUnapplied() =
        runTest {
            val sms1 = provider.seedSms("+15550400001", "SMS 1 deleted before throw")
            val sms2 = provider.seedSms("+15550400002", "SMS 2 survives throw")
            val sms3 = provider.seedSms("+15550400003", "SMS 3 survives throw")
            reconciler.reconcileWithProvider()
            val m1 = dao.findByProviderMessage(MessageProtocol.SMS, sms1)!!.messageMetaId
            val m2 = dao.findByProviderMessage(MessageProtocol.SMS, sms2)!!.messageMetaId
            val m3 = dao.findByProviderMessage(MessageProtocol.SMS, sms3)!!.messageMetaId

            val throwingGateway =
                object : TelephonyProviderGateway by provider {
                    override fun deleteSmsBatch(providerSmsIds: Collection<Long>): Int {
                        provider.deleteSms(sms1)
                        throw IOException("Simulated binder failure mid-batch")
                    }
                }
            val cleanedPassbookIds = mutableListOf<String>()
            val stateMachine =
                VaultTrashStateMachine(
                    dao = dao,
                    providerGateway = throwingGateway,
                    attachmentCrypto = crypto,
                    clockMillis = { clockMillis },
                    passbookCleanupHook = PassbookCleanupHook { ids -> cleanedPassbookIds.addAll(ids) },
                )

            try {
                stateMachine.moveToTrash(listOf(m1, m2, m3))
                fail("Expected VaultTrashTransitionException when deleteSmsBatch throws")
            } catch (_: VaultTrashTransitionException) {
                // Expected
            }

            assertEquals(MessageStorageState.TRASH_OWNED, dao.getMessageMetaById(m1)?.storageState)
            assertNull(provider.readSmsEnvelope(sms1))
            assertEquals(listOf("sms:$sms1"), cleanedPassbookIds)

            assertEquals(MessageStorageState.PROVIDER_BACKED, dao.getMessageMetaById(m2)?.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, dao.getMessageMetaById(m3)?.storageState)
            assertNotNull(provider.readSmsEnvelope(sms2))
            assertNotNull(provider.readSmsEnvelope(sms3))
        }

    @Test
    fun partialMmsBatchDelete_keepsDeletedCiphertextAndUnlinksRolledBackCiphertext() =
        runTest {
            val mms1 = seedGroupMms("MMS 1 deleted")
            val mms2 = seedGroupMms("MMS 2 survives")
            reconciler.reconcileWithProvider()
            val meta1 = dao.findByProviderMessage(MessageProtocol.MMS, mms1)!!.messageMetaId
            val meta2 = dao.findByProviderMessage(MessageProtocol.MMS, mms2)!!.messageMetaId

            val partialMmsGateway =
                object : TelephonyProviderGateway by provider {
                    override fun deleteMmsBatch(providerPduIds: Collection<Long>): Int {
                        assertTrue(provider.deleteMms(mms1))
                        return 1
                    }
                }
            val cleanedPassbookIds = mutableListOf<String>()
            val stateMachine =
                VaultTrashStateMachine(
                    dao = dao,
                    providerGateway = partialMmsGateway,
                    attachmentCrypto = crypto,
                    clockMillis = { clockMillis },
                    passbookCleanupHook = PassbookCleanupHook { ids -> cleanedPassbookIds.addAll(ids) },
                )

            try {
                stateMachine.lockToVault(listOf(meta1, meta2))
                fail("Expected VaultTrashTransitionException on partial MMS batch delete")
            } catch (_: VaultTrashTransitionException) {
                // Expected
            }

            assertEquals(MessageStorageState.VAULT_OWNED, dao.getMessageMetaById(meta1)?.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, dao.getMessageMetaById(meta2)?.storageState)
            assertNull(provider.readMmsRecord(mms1))
            assertNotNull(provider.readMmsRecord(mms2))
            assertEquals(listOf("mms:$mms1"), cleanedPassbookIds)
            assertEquals(
                "Only deleted MMS ciphertext should remain on disk",
                1,
                listStoredCiphertextFiles(vaultFilesDir).size,
            )
        }

    @Test
    fun noOpReadOnlyProviderGuardGateway_forbidsBatchDeletes() {
        val guard = NoOpReadOnlyProviderGuardGateway()
        try {
            guard.deleteSmsBatch(listOf(1L, 2L))
            fail("Expected UnsupportedOperationException for deleteSmsBatch")
        } catch (_: UnsupportedOperationException) {
            // Expected
        }
        try {
            guard.deleteMmsBatch(listOf(10L, 20L))
            fail("Expected UnsupportedOperationException for deleteMmsBatch")
        } catch (_: UnsupportedOperationException) {
            // Expected
        }
    }

    private fun seedGroupMms(subject: String): Long =
        provider.seedGroupMms(
            subject = subject,
            addresses =
                listOf(
                    MmsAddressEntry(0, "+15550900001", MmsAddressEntry.PDU_HEADER_FROM),
                    MmsAddressEntry(1, "+15550900002", MmsAddressEntry.PDU_HEADER_TO),
                ),
            parts =
                listOf(
                    AospSimulatingTelephonyProvider.SeedPartSpec(
                        seq = 0,
                        contentType = "image/jpeg",
                        fileName = "photo.jpg",
                        binaryBytes = ByteArray(1024) { idx -> (idx % 251).toByte() },
                    ),
                ),
            dateSeconds = clockMillis / 1000L,
        )

    private class CountingDeleteGateway(
        private val delegate: TelephonyProviderGateway,
    ) : TelephonyProviderGateway by delegate {
        val deleteSmsSingleCalls = AtomicInteger(0)
        val deleteMmsSingleCalls = AtomicInteger(0)
        val deleteSmsBatchCalls = AtomicInteger(0)
        val deleteMmsBatchCalls = AtomicInteger(0)

        override fun deleteSms(providerSmsId: Long): Boolean {
            deleteSmsSingleCalls.incrementAndGet()
            return delegate.deleteSms(providerSmsId)
        }

        override fun deleteMms(providerPduId: Long): Boolean {
            deleteMmsSingleCalls.incrementAndGet()
            return delegate.deleteMms(providerPduId)
        }

        override fun deleteSmsBatch(providerSmsIds: Collection<Long>): Int {
            deleteSmsBatchCalls.incrementAndGet()
            return delegate.deleteSmsBatch(providerSmsIds)
        }

        override fun deleteMmsBatch(providerPduIds: Collection<Long>): Int {
            deleteMmsBatchCalls.incrementAndGet()
            return delegate.deleteMmsBatch(providerPduIds)
        }
    }

    data class RecordedDeleteCall(
        val uri: Uri,
        val selection: String?,
        val selectionArgs: List<String>,
    )

    class RecordingDeleteContentProvider : ContentProvider() {
        val recordedDeletes = mutableListOf<RecordedDeleteCall>()

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = null

        override fun getType(uri: Uri): String? = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = null

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            val args = selectionArgs?.toList().orEmpty()
            recordedDeletes += RecordedDeleteCall(uri = uri, selection = selection, selectionArgs = args)
            return args.size
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0
    }
}
