@file:Suppress("LargeClass", "LongMethod", "LongParameterList", "CyclomaticComplexMethod")

package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.ArchivedMmsAddrEntity
import com.mysmsapp.privatesms.core.database.ArchivedMmsPartEntity
import com.mysmsapp.privatesms.core.database.ArchivedMmsPduEntity
import com.mysmsapp.privatesms.core.database.ArchivedSmsEnvelopeEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SuppressionTombstoneEntity
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.model.MmsEnvelope
import com.mysmsapp.privatesms.core.model.MmsPartEntry
import com.mysmsapp.privatesms.core.model.MmsPduHeader
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.CloseableSequence
import com.mysmsapp.privatesms.core.telephony.InsertedProviderMessage
import com.mysmsapp.privatesms.core.telephony.MmsBatchQueryHelper
import com.mysmsapp.privatesms.core.telephony.ProviderMmsPartDescriptor
import com.mysmsapp.privatesms.core.telephony.ProviderMmsRecord
import com.mysmsapp.privatesms.core.telephony.TelephonyProviderGateway
import com.mysmsapp.privatesms.feature.backup.export.PlaintextExportFormat
import com.mysmsapp.privatesms.feature.backup.export.PlaintextMessageExporter
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.DeviceBackupPreEstimator
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupDataSource
import io.mockk.every
import io.mockk.spyk
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1268PlaintextExportLeaksAndSqlFiltersTest {
    private lateinit var application: Application
    private lateinit var database: PrivateSmsDatabase
    private lateinit var smsProvider: RecordingTelephonyContentProvider
    private lateinit var mmsProvider: RecordingTelephonyContentProvider

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        smsProvider = RecordingTelephonyContentProvider(isSms = true)
        mmsProvider = RecordingTelephonyContentProvider(isSms = false)
        ShadowContentResolver.registerProviderInternal(Telephony.Sms.CONTENT_URI.authority!!, smsProvider)
        ShadowContentResolver.registerProviderInternal(Telephony.Mms.CONTENT_URI.authority!!, mmsProvider)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun plaintextExport_filtersSuppressedTombstonesVaultedThreadsAndPreRegisteredContactsAcrossAllFormats() =
        runBlocking {
            seedLeakPreventionDataset()
            val gateway = RecordingMmsProviderGateway(mmsProvider.mmsRows)
            val dataSource =
                StreamingDeviceBackupDataSource(
                    context = application,
                    database = database,
                    providerGateway = gateway,
                    attachmentCrypto = null,
                    createdAtEpochMs = BASE_TS + 10_000L,
                )
            val exporter = PlaintextMessageExporter()

            // Locked / unauthorized: zero Vault, Recycle Bin, vaulted-thread, or pre-registered leaks.
            for (format in PlaintextExportFormat.entries) {
                val expectedLockedCount = if (format == PlaintextExportFormat.XML) 2 else 1
                val counted =
                    exporter.countMatchingMessages(
                        dataSource = dataSource,
                        format = format,
                        includeVaultAndTrash = false,
                    )
                assertEquals("Locked count mismatch for $format", expectedLockedCount, counted)

                val unauthorizedCount =
                    exporter.countMatchingMessages(
                        dataSource = dataSource,
                        format = format,
                        includeVaultAndTrash = true,
                        isRealVaultExportAuthorized = { false },
                    )
                assertEquals("Unauthorized count mismatch for $format", expectedLockedCount, unauthorizedCount)

                val out = ByteArrayOutputStream()
                val result =
                    exporter.exportStream(
                        dataSource = dataSource,
                        format = format,
                        outputStream = out,
                        includeVaultAndTrash = true,
                        isRealVaultExportAuthorized = { false },
                    )
                assertEquals("Unauthorized export count mismatch for $format", expectedLockedCount, result.exportedCount)
                assertFalse(result.abortedNoMatches)
                assertFalse(result.includedVaultAndTrash)
                val rendered = out.toString(Charsets.UTF_8.name())
                assertTrue("$format should include public Alice SMS", rendered.contains("Alice public hello"))
                if (format == PlaintextExportFormat.XML) {
                    assertTrue("XML should include public Alice MMS", rendered.contains("Alice public MMS"))
                }
                assertFalse("$format leaked Recycle Bin SMS", rendered.contains("Trash tombstone secret"))
                assertFalse("$format leaked Vault tombstone SMS", rendered.contains("Vault tombstone secret"))
                assertFalse("$format leaked vaulted-thread SMS", rendered.contains("Vaulted thread secret"))
                assertFalse("$format leaked pre-registered contact SMS", rendered.contains("PreReg contact secret"))
                assertFalse("$format leaked pre-registered contact address", rendered.contains("14155550777"))
                assertFalse("$format leaked Recycle Bin MMS", rendered.contains("Trash MMS secret"))
                assertFalse("$format leaked Vault tombstone MMS", rendered.contains("Vault MMS secret"))
                assertFalse("$format leaked vaulted-thread MMS", rendered.contains("Vaulted thread MMS secret"))
                assertFalse("$format leaked pre-registered contact MMS", rendered.contains("PreReg MMS secret"))
            }

            // Unlocked + authorized: authorized Vault/Trash Room records are exported ONCE without duplication.
            for (format in PlaintextExportFormat.entries) {
                // Public: 1 SMS (+1 MMS for XML). Authorized Room Vault+Trash: 2 SMS (vault + trash) + 2 MMS (vault + trash).
                val expectedUnlockedCount = if (format == PlaintextExportFormat.XML) 6 else 3
                val counted =
                    exporter.countMatchingMessages(
                        dataSource = dataSource,
                        format = format,
                        includeVaultAndTrash = true,
                        isRealVaultExportAuthorized = { true },
                    )
                assertEquals("Unlocked count mismatch for $format", expectedUnlockedCount, counted)

                val out = ByteArrayOutputStream()
                val result =
                    exporter.exportStream(
                        dataSource = dataSource,
                        format = format,
                        outputStream = out,
                        includeVaultAndTrash = true,
                        isRealVaultExportAuthorized = { true },
                    )
                assertEquals("Unlocked export count mismatch for $format", expectedUnlockedCount, result.exportedCount)
                assertTrue(result.includedVaultAndTrash)
                val rendered = out.toString(Charsets.UTF_8.name())
                assertEquals(
                    "Vault SMS must be exported exactly once from authorized Room source in $format",
                    1,
                    countOccurrences(rendered, "Authorized Vault SMS body"),
                )
                assertEquals(
                    "Trash SMS must be exported exactly once from authorized Room source in $format",
                    1,
                    countOccurrences(rendered, "Authorized Trash SMS body"),
                )
                assertFalse("$format must not emit suppressed Telephony Vault copy", rendered.contains("Vault tombstone secret"))
                assertFalse("$format must not emit suppressed Telephony Trash copy", rendered.contains("Trash tombstone secret"))
                if (format == PlaintextExportFormat.XML) {
                    assertEquals(
                        "Vault MMS must be exported exactly once from authorized Room source",
                        1,
                        countOccurrences(rendered, "Authorized Vault MMS body"),
                    )
                    assertEquals(
                        "Trash MMS must be exported exactly once from authorized Room source",
                        1,
                        countOccurrences(rendered, "Authorized Trash MMS body"),
                    )
                    assertFalse("XML must not emit suppressed Telephony Vault MMS copy", rendered.contains("Vault MMS secret"))
                }
            }
        }

    @Test
    fun preEstimator_excludesSuppressedTombstonesVaultedThreadsAndPreRegisteredContactsFromPickerAndEstimate() =
        runBlocking {
            seedLeakPreventionDataset()
            val vaultAuth =
                VaultAuthSessionManager(pinStore = InMemoryVaultPinStore(), pbkdf2Iterations = 1_000).apply {
                    configureVaultPin("123456".toCharArray(), hasExistingProtectedVaultItems = false)
                    lockVaultSession()
                }
            val estimator =
                DeviceBackupPreEstimator(
                    context = application,
                    databaseProvider = Provider { database },
                    dispatcherProvider = immediateDispatchers(),
                    requireReadSmsPermissionCheck = false,
                    vaultAuthSessionManager = vaultAuth,
                )

            val pickerLocked = estimator.listConversations(includeVaultAndTrash = false)
            assertEquals(
                "Picker without vault/trash must only contain Alice thread",
                listOf(THREAD_ALICE),
                pickerLocked.map { it.threadId },
            )
            assertEquals(2, pickerLocked.single().messageCount)
            assertFalse(pickerLocked.any { it.address.contains("0777") || it.address.contains("0999") || it.address.contains("0888") })

            val lockedEstimate = estimator.estimateBackup(BackupContentSelection(), BASE_TS + 10_000L)
            // Locked Vault: 1 public SMS + 1 non-vault Trash SMS = 2 SMS; 1 public MMS + 1 non-vault Trash MMS = 2 MMS.
            assertEquals(2, lockedEstimate.smsCount)
            assertEquals(2, lockedEstimate.mmsCount)

            assertTrue(vaultAuth.unlockVaultWithPin("123456".toCharArray()))
            val unlockedEstimate = estimator.estimateBackup(BackupContentSelection(), BASE_TS + 10_000L)
            // Unlocked Vault: adds 1 authorized Vault SMS and 1 authorized Vault MMS (no double counting from suppressed Telephony rows).
            assertEquals(3, unlockedEstimate.smsCount)
            assertEquals(3, unlockedEstimate.mmsCount)
        }

    @Test
    fun countPlaintextExportMessages_pushesThreadAndDateSqlPredicatesWithoutTouchingStreamingOrAudits() =
        runBlocking {
            smsProvider.smsRows.addAll(
                listOf(
                    TestSmsRow(1L, THREAD_ALICE, "+14155550101", BASE_TS, "Alice 1"),
                    TestSmsRow(2L, THREAD_ALICE, "+14155550101", BASE_TS + 5_000L, "Alice 2"),
                    TestSmsRow(3L, THREAD_BOB, "+14155550202", BASE_TS + 2_000L, "Bob 1"),
                    TestSmsRow(4L, THREAD_CAROL, "+14155550303", BASE_TS + 3_000L, "Carol 1"),
                ),
            )
            mmsProvider.mmsRows.addAll(
                listOf(
                    TestMmsRow(101L, THREAD_ALICE, (BASE_TS + 1_000L) / 1000L, listOf("+14155550101"), "Alice MMS"),
                    TestMmsRow(102L, THREAD_BOB, (BASE_TS + 2_000L) / 1000L, listOf("+14155550202"), "Bob MMS"),
                    TestMmsRow(103L, THREAD_CAROL, (BASE_TS + 4_000L) / 1000L, listOf("+14155550303"), "Carol MMS"),
                ),
            )
            seedRoomHiddenSms(THREAD_ALICE, "+14155550101", BASE_TS + 2_500L, MessageStorageState.VAULT_OWNED, 901L, "Vault Alice SMS")
            seedRoomHiddenSms(THREAD_CAROL, "+14155550303", BASE_TS + 2_500L, MessageStorageState.VAULT_OWNED, 902L, "Vault Carol SMS")
            seedRoomHiddenMms(THREAD_BOB, "+14155550202", BASE_TS + 2_500L, MessageStorageState.VAULT_OWNED, 903L, "Vault Bob MMS")

            val auditCalls = AtomicInteger(0)
            val spiedAuditDao = spyk(database.classificationAuditDao())
            val spiedDb = spyk(database)
            every { spiedDb.classificationAuditDao() } answers {
                auditCalls.incrementAndGet()
                spiedAuditDao
            }

            val gateway = RecordingMmsProviderGateway(mmsProvider.mmsRows)
            val dataSource =
                StreamingDeviceBackupDataSource(
                    context = application,
                    database = spiedDb,
                    providerGateway = gateway,
                    attachmentCrypto = null,
                    createdAtEpochMs = BASE_TS + 10_000L,
                )
            val exporter = PlaintextMessageExporter()

            val singleThreadCount =
                exporter.countMatchingMessages(
                    dataSource = dataSource,
                    format = PlaintextExportFormat.XML,
                    includeVaultAndTrash = true,
                    threadId = THREAD_ALICE,
                )
            // Alice: 2 SMS + 1 MMS + 1 Vault SMS = 4
            assertEquals(4, singleThreadCount)

            val multiThreadDateCount =
                exporter.countMatchingMessages(
                    dataSource = dataSource,
                    format = PlaintextExportFormat.XML,
                    includeVaultAndTrash = true,
                    includedThreadIds = setOf(THREAD_ALICE, THREAD_BOB),
                    startEpochMs = BASE_TS + 1_000L,
                    endEpochMs = BASE_TS + 3_000L,
                )
            // In [BASE_TS+1s, BASE_TS+3s] for Alice+Bob: Bob SMS (1) + Alice MMS (1) + Bob MMS (1) + Vault Alice SMS (1) + Vault Bob MMS (1) = 5
            assertEquals(5, multiThreadDateCount)

            assertEquals("Count must never touch classificationAuditDao", 0, auditCalls.get())
            assertEquals("Count must never open MMS stream", 0, gateway.streamOpens.get())
            assertTrue(
                "SMS count must never request BODY column",
                smsProvider.recordedProjections.none { proj -> proj?.contains(Telephony.Sms.BODY) == true },
            )
            assertTrue(
                "SMS count must push thread_id IN predicate to SQL",
                smsProvider.recordedSelections.any { sel -> sel != null && sel.contains("${Telephony.Sms.THREAD_ID} IN (") },
            )
            assertTrue(
                "MMS count must push thread_id IN predicate to SQL",
                mmsProvider.recordedSelections.any { sel -> sel != null && sel.contains("${Telephony.Mms.THREAD_ID} IN (") },
            )
        }

    @Test
    fun streamingExport_pushesSqlThreadFiltersChunksLargeSetsAndFallsBackOnOemRejectionOrThreadKey() =
        runBlocking {
            smsProvider.smsRows.addAll(
                listOf(
                    TestSmsRow(1L, THREAD_ALICE, "+14155550101", BASE_TS, "Alice msg"),
                    TestSmsRow(2L, THREAD_BOB, "+14155550202", BASE_TS + 1_000L, "Bob msg"),
                    TestSmsRow(3L, 250L, "+14155550250", BASE_TS + 2_000L, "Thread 250 msg"),
                ),
            )
            mmsProvider.mmsRows.addAll(
                listOf(
                    TestMmsRow(101L, THREAD_ALICE, BASE_TS / 1000L, listOf("+14155550101"), "Alice MMS"),
                    TestMmsRow(102L, THREAD_BOB, (BASE_TS + 1_000L) / 1000L, listOf("+14155550202"), "Bob MMS"),
                ),
            )
            val gateway = RecordingMmsProviderGateway(mmsProvider.mmsRows)
            val dataSource =
                StreamingDeviceBackupDataSource(
                    context = application,
                    database = database,
                    providerGateway = gateway,
                    attachmentCrypto = null,
                    createdAtEpochMs = BASE_TS + 10_000L,
                )
            val exporter = PlaintextMessageExporter()

            // 1. Multi-thread export pushes SQL thread_id IN (...) to SMS ContentResolver and MMS gateway.
            val xmlOut = ByteArrayOutputStream()
            val xmlResult =
                exporter.exportStream(
                    dataSource = dataSource,
                    format = PlaintextExportFormat.XML,
                    outputStream = xmlOut,
                    includedThreadIds = setOf(THREAD_ALICE, THREAD_BOB),
                )
            assertEquals(4, xmlResult.exportedCount)
            assertTrue(
                "SMS streaming export must push thread_id IN predicate",
                smsProvider.recordedSelections.any { it != null && it.contains("${Telephony.Sms.THREAD_ID} IN (?,?)") },
            )
            assertTrue(
                "MMS streaming export must push thread_id IN predicate",
                gateway.recordedSelections.any { it != null && it.contains("${Telephony.Mms.THREAD_ID} IN (?,?)") },
            )

            // 2. Large thread set (> MMS_IN_CLAUSE_CHUNK_SIZE) chunks SQL queries without double-counting.
            smsProvider.recordedSelections.clear()
            val largeThreadSet = (1L..(MmsBatchQueryHelper.MMS_IN_CLAUSE_CHUNK_SIZE + 25L)).toSet() + setOf(250L)
            val chunkedCount =
                exporter.countMatchingMessages(
                    dataSource = dataSource,
                    format = PlaintextExportFormat.TXT,
                    includedThreadIds = largeThreadSet,
                )
            assertEquals(3, chunkedCount)
            assertTrue("Expected at least 2 chunked SQL queries", smsProvider.recordedSelections.size >= 2)

            // 3. OEM TelephonyProvider rejecting SQL selection falls back safely to Kotlin filtering.
            smsProvider.throwSqliteOnSelection = true
            val oemFallbackOut = ByteArrayOutputStream()
            val oemResult =
                exporter.exportStream(
                    dataSource = dataSource,
                    format = PlaintextExportFormat.TXT,
                    outputStream = oemFallbackOut,
                    threadId = THREAD_ALICE,
                )
            assertEquals(1, oemResult.exportedCount)
            val oemRendered = oemFallbackOut.toString(Charsets.UTF_8.name())
            assertTrue(oemRendered.contains("Alice msg"))
            assertFalse(oemRendered.contains("Bob msg"))
            smsProvider.throwSqliteOnSelection = false

            // 4. Normalized sender threadKey falls back safely to Kotlin filtering.
            val senderOut = ByteArrayOutputStream()
            val senderResult =
                exporter.exportStream(
                    dataSource = dataSource,
                    format = PlaintextExportFormat.TXT,
                    outputStream = senderOut,
                    threadKey = "+14155550202",
                )
            assertEquals(1, senderResult.exportedCount)
            val senderRendered = senderOut.toString(Charsets.UTF_8.name())
            assertTrue(senderRendered.contains("Bob msg"))
            assertFalse(senderRendered.contains("Alice msg"))
        }

    @Test
    fun pdfAndXmlExport_streamInSinglePassAndWriteZeroBytesWhenEmpty() =
        runBlocking {
            val exporter = PlaintextMessageExporter()

            // Non-empty PDF: streams SMS once.
            val nonEmptySource =
                SinglePassTrackingDataSource(
                    sms =
                        listOf(
                            SmsMessageRecord(
                                providerMessageId = 1L,
                                address = "+14155550101",
                                timestampEpochMs = BASE_TS,
                                body = "Single pass PDF",
                                isIncoming = true,
                            ),
                        ),
                    mms =
                        listOf(
                            MmsMessageBackupSource(
                                timestampEpochMs = BASE_TS + 1_000L,
                                messageBox = 1,
                                providerMessageId = 101L,
                                threadId = THREAD_ALICE,
                                addresses =
                                    listOf(
                                        com.mysmsapp.privatesms.core.model
                                            .MmsAddressRecord(type = 137, address = "+14155550101"),
                                    ),
                                parts = listOf(MmsPartBackupSource(contentType = "text/plain", inlineText = "Single pass MMS")),
                            ),
                        ),
                )
            val pdfOut = ByteArrayOutputStream()
            val pdfResult = exporter.exportStream(nonEmptySource, PlaintextExportFormat.PDF, pdfOut)
            assertEquals(1, pdfResult.exportedCount)
            assertFalse(pdfResult.abortedNoMatches)
            assertTrue(pdfOut.toString(Charsets.ISO_8859_1.name()).startsWith("%PDF-1.4"))
            assertEquals("PDF must collect SMS stream in a single pass", 1, nonEmptySource.smsCollections.get())

            // Non-empty XML: streams SMS once and MMS once.
            nonEmptySource.resetCounters()
            val xmlOut = ByteArrayOutputStream()
            val xmlResult = exporter.exportStream(nonEmptySource, PlaintextExportFormat.XML, xmlOut)
            assertEquals(2, xmlResult.exportedCount)
            assertFalse(xmlResult.abortedNoMatches)
            assertTrue(xmlOut.toString(Charsets.UTF_8.name()).contains("<smses"))
            assertEquals("XML must collect SMS stream in a single pass", 1, nonEmptySource.smsCollections.get())
            assertEquals("XML must collect MMS stream in a single pass", 1, nonEmptySource.mmsCollections.get())

            // Empty PDF: single pass, zero bytes written, abortedNoMatches = true.
            val emptySource = SinglePassTrackingDataSource(sms = emptyList(), mms = emptyList())
            val emptyPdfOut = ByteArrayOutputStream()
            val emptyPdfResult = exporter.exportStream(emptySource, PlaintextExportFormat.PDF, emptyPdfOut)
            assertEquals(0, emptyPdfResult.exportedCount)
            assertTrue(emptyPdfResult.abortedNoMatches)
            assertEquals("Empty PDF must write zero bytes", 0, emptyPdfOut.size())
            assertEquals(1, emptySource.smsCollections.get())

            // Empty XML: single pass, zero bytes written, abortedNoMatches = true.
            emptySource.resetCounters()
            val emptyXmlOut = ByteArrayOutputStream()
            val emptyXmlResult = exporter.exportStream(emptySource, PlaintextExportFormat.XML, emptyXmlOut)
            assertEquals(0, emptyXmlResult.exportedCount)
            assertTrue(emptyXmlResult.abortedNoMatches)
            assertEquals("Empty XML must write zero bytes", 0, emptyXmlOut.size())
            assertEquals(1, emptySource.smsCollections.get())
            assertEquals(1, emptySource.mmsCollections.get())

            // XML with only an unrenderable empty MMS (no valid addresses, no parts): zero bytes written!
            val emptyMmsOnlySource =
                SinglePassTrackingDataSource(
                    sms = emptyList(),
                    mms =
                        listOf(
                            MmsMessageBackupSource(
                                timestampEpochMs = BASE_TS,
                                messageBox = 1,
                                providerMessageId = 500L,
                                threadId = THREAD_ALICE,
                                addresses = emptyList(),
                                parts = emptyList(),
                            ),
                        ),
                )
            val emptyMmsXmlOut = ByteArrayOutputStream()
            val emptyMmsXmlResult = exporter.exportStream(emptyMmsOnlySource, PlaintextExportFormat.XML, emptyMmsXmlOut)
            assertEquals(0, emptyMmsXmlResult.exportedCount)
            assertTrue(emptyMmsXmlResult.abortedNoMatches)
            assertEquals("Empty-MMS-only XML must write zero bytes", 0, emptyMmsXmlOut.size())
        }

    private suspend fun seedLeakPreventionDataset() {
        val dao = database.vaultTrashDao()
        smsProvider.smsRows.addAll(
            listOf(
                TestSmsRow(1L, THREAD_ALICE, "+14155550101", BASE_TS, "Alice public hello"),
                TestSmsRow(2L, THREAD_TRASH, "+14155550888", BASE_TS + 1_000L, "Trash tombstone secret"),
                TestSmsRow(3L, THREAD_VAULT_TOMBSTONE, "+14155550999", BASE_TS + 2_000L, "Vault tombstone secret"),
                TestSmsRow(4L, THREAD_VAULTED_RULE, "+14155550666", BASE_TS + 3_000L, "Vaulted thread secret"),
                TestSmsRow(5L, THREAD_PREREG_SMS, "+14155550777", BASE_TS + 4_000L, "PreReg contact secret"),
            ),
        )
        mmsProvider.mmsRows.addAll(
            listOf(
                TestMmsRow(101L, THREAD_ALICE, BASE_TS / 1000L, listOf("+14155550101"), "Alice public MMS"),
                TestMmsRow(102L, THREAD_TRASH, (BASE_TS + 1_000L) / 1000L, listOf("+14155550888"), "Trash MMS secret"),
                TestMmsRow(103L, THREAD_VAULT_TOMBSTONE, (BASE_TS + 2_000L) / 1000L, listOf("+14155550999"), "Vault MMS secret"),
                TestMmsRow(104L, THREAD_VAULTED_RULE, (BASE_TS + 3_000L) / 1000L, listOf("+14155550666"), "Vaulted thread MMS secret"),
                TestMmsRow(105L, THREAD_PREREG_MMS, (BASE_TS + 4_000L) / 1000L, listOf("+14155550777"), "PreReg MMS secret"),
            ),
        )

        // Authorized Room Vault & Trash records corresponding to the tombstoned Telephony rows.
        val trashSmsMetaId =
            seedRoomHiddenSms(
                THREAD_TRASH,
                "+14155550888",
                BASE_TS + 1_000L,
                MessageStorageState.TRASH_OWNED,
                2L,
                "Authorized Trash SMS body",
            )
        val vaultSmsMetaId =
            seedRoomHiddenSms(
                THREAD_VAULT_TOMBSTONE,
                "+14155550999",
                BASE_TS + 2_000L,
                MessageStorageState.VAULT_OWNED,
                3L,
                "Authorized Vault SMS body",
            )
        val trashMmsMetaId =
            seedRoomHiddenMms(
                THREAD_TRASH,
                "+14155550888",
                BASE_TS + 1_000L,
                MessageStorageState.TRASH_OWNED,
                102L,
                "Authorized Trash MMS body",
            )
        val vaultMmsMetaId =
            seedRoomHiddenMms(
                THREAD_VAULT_TOMBSTONE,
                "+14155550999",
                BASE_TS + 2_000L,
                MessageStorageState.VAULT_OWNED,
                103L,
                "Authorized Vault MMS body",
            )

        dao.upsertSuppressionTombstone(
            SuppressionTombstoneEntity(
                messageMetaId = trashSmsMetaId,
                protocol = MessageProtocol.SMS,
                suppressedProviderId = 2L,
                suppressedProviderUri = "content://sms/2",
                envelopeFingerprint = "fp-sms-2",
                ownershipState = MessageStorageState.TRASH_OWNED,
                createdAtMillis = BASE_TS,
            ),
        )
        dao.upsertSuppressionTombstone(
            SuppressionTombstoneEntity(
                messageMetaId = vaultSmsMetaId,
                protocol = MessageProtocol.SMS,
                suppressedProviderId = 3L,
                suppressedProviderUri = "content://sms/3",
                envelopeFingerprint = "fp-sms-3",
                ownershipState = MessageStorageState.VAULT_OWNED,
                createdAtMillis = BASE_TS,
            ),
        )
        dao.upsertSuppressionTombstone(
            SuppressionTombstoneEntity(
                messageMetaId = trashMmsMetaId,
                protocol = MessageProtocol.MMS,
                suppressedProviderId = 102L,
                suppressedProviderUri = "content://mms/102",
                envelopeFingerprint = "fp-mms-102",
                ownershipState = MessageStorageState.TRASH_OWNED,
                createdAtMillis = BASE_TS,
            ),
        )
        dao.upsertSuppressionTombstone(
            SuppressionTombstoneEntity(
                messageMetaId = vaultMmsMetaId,
                protocol = MessageProtocol.MMS,
                suppressedProviderId = 103L,
                suppressedProviderUri = "content://mms/103",
                envelopeFingerprint = "fp-mms-103",
                ownershipState = MessageStorageState.VAULT_OWNED,
                createdAtMillis = BASE_TS,
            ),
        )

        dao.upsertVaultedThread(
            VaultedThreadEntity(
                threadId = THREAD_VAULTED_RULE,
                normalizedAddressKey = "+14155550666",
                lockedAtMillis = BASE_TS,
            ),
        )

        VaultPreRegisteredContactsStore(database.appMetadataDao()).registerContact(
            rawAddress = "+14155550777",
            displayName = "PreReg Secret Contact",
            nowMillis = BASE_TS,
        )
    }

    private suspend fun seedRoomHiddenSms(
        threadId: Long,
        address: String,
        timestampMs: Long,
        storageState: MessageStorageState,
        originalProviderId: Long,
        body: String,
    ): Long {
        val dao = database.vaultTrashDao()
        val metaId =
            dao.insertMessageMeta(
                MessageMetaEntity(
                    threadId = threadId,
                    address = address,
                    protocol = MessageProtocol.SMS,
                    providerMessageId = null,
                    storageState = storageState,
                    timestampMillis = timestampMs,
                    isRead = true,
                    displayTitle = address,
                    previewSummary = body,
                    createdAtMillis = timestampMs,
                    updatedAtMillis = timestampMs,
                ),
            )
        dao.upsertArchivedSms(
            ArchivedSmsEnvelopeEntity(
                messageMetaId = metaId,
                originalProviderId = originalProviderId,
                originalThreadId = threadId,
                address = address,
                body = body,
                dateMillis = timestampMs,
                dateSentMillis = timestampMs,
                smsType = 1,
                read = true,
                seen = true,
                status = -1,
                subject = null,
                serviceCenter = null,
                protocolId = 0,
                replyPathPresent = false,
                locked = false,
                subId = 1,
                errorCode = 0,
                creator = null,
                person = null,
            ),
        )
        return metaId
    }

    private suspend fun seedRoomHiddenMms(
        threadId: Long,
        address: String,
        timestampMs: Long,
        storageState: MessageStorageState,
        originalPduId: Long,
        textBody: String,
    ): Long {
        val dao = database.vaultTrashDao()
        val metaId =
            dao.insertMessageMeta(
                MessageMetaEntity(
                    threadId = threadId,
                    address = address,
                    protocol = MessageProtocol.MMS,
                    providerMessageId = null,
                    storageState = storageState,
                    timestampMillis = timestampMs,
                    isRead = true,
                    displayTitle = address,
                    previewSummary = textBody,
                    createdAtMillis = timestampMs,
                    updatedAtMillis = timestampMs,
                ),
            )
        dao.upsertArchivedMmsPdu(
            ArchivedMmsPduEntity(
                messageMetaId = metaId,
                originalPduId = originalPduId,
                originalThreadId = threadId,
                msgBox = 1,
                dateSeconds = timestampMs / 1000L,
                dateSentSeconds = timestampMs / 1000L,
                read = true,
                seen = true,
                messageIdHeader = "mid-$originalPduId",
                subject = null,
                subjectCharset = null,
                contentType = "application/vnd.wap.multipart.related",
                contentLocation = null,
                expiry = null,
                messageClass = null,
                pduMessageType = 132,
                mmsVersion = 18,
                messageSize = 512L,
                priority = 129,
                readReport = null,
                reportAllowed = null,
                responseStatus = null,
                status = null,
                transactionId = null,
                retrieveStatus = null,
                retrieveText = null,
                retrieveTextCharset = null,
                readStatus = null,
                contentClass = null,
                responseText = null,
                deliveryTime = null,
                deliveryReport = null,
                locked = false,
                subId = 1,
                textOnly = true,
                creator = null,
            ),
        )
        dao.insertArchivedMmsAddrs(
            listOf(
                ArchivedMmsAddrEntity(
                    messageMetaId = metaId,
                    seqOrder = 0,
                    address = address,
                    addrType = 137,
                    charset = 106,
                ),
            ),
        )
        dao.insertArchivedMmsParts(
            listOf(
                ArchivedMmsPartEntity(
                    messageMetaId = metaId,
                    seqOrder = 0,
                    seq = 0,
                    contentType = "text/plain",
                    name = null,
                    charset = 106,
                    contentDisposition = null,
                    fileName = null,
                    contentId = null,
                    contentLocation = null,
                    contentTransferEncoding = null,
                    textContent = textBody,
                    originalPartId = null,
                    encryptedFileRelativePath = null,
                    plaintextSha256 = null,
                    ciphertextSha256 = null,
                    plaintextByteSize = null,
                    associatedData = null,
                ),
            ),
        )
        return metaId
    }

    private fun countOccurrences(
        haystack: String,
        needle: String,
    ): Int {
        var idx = 0
        var count = 0
        while (true) {
            val found = haystack.indexOf(needle, idx)
            if (found < 0) return count
            count++
            idx = found + needle.length
        }
    }

    private fun immediateDispatchers(): DispatcherProvider =
        object : DispatcherProvider {
            override val io: CoroutineDispatcher = Dispatchers.Unconfined
            override val default: CoroutineDispatcher = Dispatchers.Unconfined
            override val main: CoroutineDispatcher = Dispatchers.Unconfined
        }

    companion object {
        private const val THREAD_ALICE = 10L
        private const val THREAD_BOB = 20L
        private const val THREAD_CAROL = 25L
        private const val THREAD_TRASH = 28L
        private const val THREAD_VAULT_TOMBSTONE = 29L
        private const val THREAD_VAULTED_RULE = 30L
        private const val THREAD_PREREG_SMS = 40L
        private const val THREAD_PREREG_MMS = 41L
        private const val BASE_TS = 1_760_000_000_000L
    }
}

private data class TestSmsRow(
    val id: Long,
    val threadId: Long,
    val address: String,
    val dateMs: Long,
    val body: String,
)

private data class TestMmsRow(
    val id: Long,
    val threadId: Long,
    val dateSeconds: Long,
    val addresses: List<String>,
    val textBody: String,
)

private class SinglePassTrackingDataSource(
    private val sms: List<SmsMessageRecord>,
    private val mms: List<MmsMessageBackupSource>,
) : StreamingBackupDataSource {
    override val createdAtEpochMs: Long = 1_760_000_000_000L
    val smsCollections = AtomicInteger(0)
    val mmsCollections = AtomicInteger(0)

    fun resetCounters() {
        smsCollections.set(0)
        mmsCollections.set(0)
    }

    override fun smsMessages(): Flow<SmsMessageRecord> =
        flow {
            smsCollections.incrementAndGet()
            for (item in sms) emit(item)
        }

    override fun mmsMessages(): Flow<MmsMessageBackupSource> =
        flow {
            mmsCollections.incrementAndGet()
            for (item in mms) emit(item)
        }

    override fun vaultTrashSmsMessages(): Flow<VaultTrashSmsRecord> = emptyList<VaultTrashSmsRecord>().asFlow()

    override fun vaultTrashMmsMessages(): Flow<VaultTrashMmsBackupSource> = emptyList<VaultTrashMmsBackupSource>().asFlow()
}

private class RecordingMmsProviderGateway(
    private val rows: List<TestMmsRow>,
) : TelephonyProviderGateway {
    val streamOpens = AtomicInteger(0)
    val recordedSelections = mutableListOf<String?>()

    override fun readSmsEnvelope(providerSmsId: Long): SmsEnvelope? = null

    override fun readMmsRecord(providerPduId: Long): ProviderMmsRecord? = null

    override fun openMmsPartInputStream(partId: Long): InputStream = ByteArrayInputStream(ByteArray(0))

    override fun listAllSmsEnvelopes(): List<SmsEnvelope> = emptyList()

    override fun listAllMmsRecords(): List<ProviderMmsRecord> =
        rows.map { row ->
            ProviderMmsRecord(
                pdu =
                    MmsPduHeader(
                        originalPduId = row.id,
                        originalThreadId = row.threadId,
                        msgBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                        dateSeconds = row.dateSeconds,
                        dateSentSeconds = row.dateSeconds,
                        read = true,
                        seen = true,
                        subject = row.textBody,
                    ),
                addresses =
                    row.addresses.mapIndexed { idx, addr ->
                        MmsAddressEntry(seqOrder = idx, address = addr, addrType = 137, charset = 106)
                    },
                parts =
                    listOf(
                        ProviderMmsPartDescriptor(
                            partId = row.id * 10L,
                            seqOrder = 0,
                            seq = 0,
                            contentType = "text/plain",
                            textContent = row.textBody,
                        ),
                    ),
            )
        }

    override fun openMmsRecordStream(): CloseableSequence<ProviderMmsRecord> {
        streamOpens.incrementAndGet()
        recordedSelections.add(null)
        return CloseableSequence.from(listAllMmsRecords())
    }

    override fun openMmsRecordStream(
        selection: String?,
        selectionArgs: Array<String>?,
    ): CloseableSequence<ProviderMmsRecord> {
        streamOpens.incrementAndGet()
        recordedSelections.add(selection)
        return CloseableSequence.from(listAllMmsRecords())
    }

    override fun deleteSms(providerSmsId: Long): Boolean = false

    override fun deleteMms(providerPduId: Long): Boolean = false

    override fun insertSms(envelope: SmsEnvelope): InsertedProviderMessage = InsertedProviderMessage(1L, 1L, "content://sms/1")

    override fun insertMms(
        envelope: MmsEnvelope,
        writeBinaryPart: (MmsPartEntry, OutputStream) -> Unit,
    ): InsertedProviderMessage = InsertedProviderMessage(1L, 1L, "content://mms/1")

    override fun canonicalUri(
        protocol: MessageProtocol,
        providerId: Long,
    ): String = if (protocol == MessageProtocol.SMS) "content://sms/$providerId" else "content://mms/$providerId"
}

private class RecordingTelephonyContentProvider(
    private val isSms: Boolean,
) : ContentProvider() {
    val smsRows = mutableListOf<TestSmsRow>()
    val mmsRows = mutableListOf<TestMmsRow>()
    val recordedProjections = mutableListOf<Array<out String>?>()
    val recordedSelections = mutableListOf<String?>()
    var throwSqliteOnSelection: Boolean = false

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        recordedProjections.add(projection)
        recordedSelections.add(selection)
        if (throwSqliteOnSelection && selection != null) {
            throw SQLiteException("Simulated OEM selection rejection")
        }
        if (isSms) {
            return querySms(projection)
        }
        val uriText = uri.toString()
        return if (uriText.endsWith("/addr")) {
            queryMmsAddr(uri)
        } else {
            queryMms(projection)
        }
    }

    private fun querySms(projection: Array<out String>?): Cursor {
        val cols =
            projection?.toList()
                ?: listOf(
                    Telephony.Sms._ID,
                    Telephony.Sms.THREAD_ID,
                    Telephony.Sms.ADDRESS,
                    Telephony.Sms.BODY,
                    Telephony.Sms.DATE,
                    Telephony.Sms.DATE_SENT,
                    Telephony.Sms.TYPE,
                    Telephony.Sms.READ,
                    Telephony.Sms.SEEN,
                    Telephony.Sms.SUBSCRIPTION_ID,
                    Telephony.Sms.LOCKED,
                )
        val cursor = MatrixCursor(cols.toTypedArray())
        for (row in smsRows) {
            val values =
                cols.map { col ->
                    when (col) {
                        Telephony.Sms._ID -> row.id
                        Telephony.Sms.THREAD_ID -> row.threadId
                        Telephony.Sms.ADDRESS -> row.address
                        Telephony.Sms.BODY -> row.body
                        Telephony.Sms.DATE -> row.dateMs
                        Telephony.Sms.DATE_SENT -> row.dateMs
                        Telephony.Sms.TYPE -> Telephony.Sms.MESSAGE_TYPE_INBOX
                        Telephony.Sms.READ -> 1
                        Telephony.Sms.SEEN -> 1
                        Telephony.Sms.SUBSCRIPTION_ID -> 1
                        Telephony.Sms.LOCKED -> 0
                        else -> null
                    }
                }
            cursor.addRow(values.toTypedArray<Any?>())
        }
        return cursor
    }

    private fun queryMms(projection: Array<out String>?): Cursor {
        val cols =
            projection?.toList()
                ?: listOf(Telephony.Mms._ID, Telephony.Mms.THREAD_ID, Telephony.Mms.DATE, Telephony.Mms.MESSAGE_SIZE)
        val cursor = MatrixCursor(cols.toTypedArray())
        for (row in mmsRows) {
            val values =
                cols.map { col ->
                    when (col) {
                        Telephony.Mms._ID -> row.id
                        Telephony.Mms.THREAD_ID -> row.threadId
                        Telephony.Mms.DATE -> row.dateSeconds
                        Telephony.Mms.MESSAGE_SIZE -> 512L
                        else -> null
                    }
                }
            cursor.addRow(values.toTypedArray<Any?>())
        }
        return cursor
    }

    private fun queryMmsAddr(uri: Uri): Cursor {
        val mmsId = uri.pathSegments.getOrNull(0)?.toLongOrNull()
        val cursor = MatrixCursor(arrayOf(Telephony.Mms.Addr.MSG_ID, Telephony.Mms.Addr.ADDRESS))
        val targetRows = if (mmsId != null) mmsRows.filter { it.id == mmsId } else mmsRows
        for (row in targetRows) {
            for (addr in row.addresses) {
                cursor.addRow(arrayOf<Any>(row.id, addr))
            }
        }
        return cursor
    }

    override fun getType(uri: Uri): String? = null

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri? = null

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0
}
