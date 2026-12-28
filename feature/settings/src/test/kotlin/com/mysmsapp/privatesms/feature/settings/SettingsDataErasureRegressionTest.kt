package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.KeywordSortingRuleEntity
import com.mysmsapp.privatesms.core.database.PassbookReceiptAttachmentEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SqlCipherLegacyDatabaseOpener
import com.mysmsapp.privatesms.core.database.ThreadAutoDeleteEntity
import com.mysmsapp.privatesms.core.logging.AppLogger
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.security.PassbookReceiptVaultCrypto
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.TelephonyDataErasureCleaner
import com.mysmsapp.privatesms.core.telephony.custody.SharedPreferencesOutboundSmsTrackerStore
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduStagingStore
import com.mysmsapp.privatesms.core.telephony.mms.transport.SharedPreferencesMmsTransferJournal
import com.mysmsapp.privatesms.intelligence.rules.KeywordMatchMode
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
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsDataErasureRegressionTest {
    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `eraseAllAppManagedData wipes passbook_receipts files and passbook_receipt_attachments rows`() =
        runTest {
            val receiptsDir = File(context.filesDir, PassbookReceiptVaultCrypto.PASSBOOK_RECEIPTS_DIR_NAME)
            receiptsDir.mkdirs()
            val encryptedFile = File(receiptsDir, "rcpt_erase_1.enc").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            database.passbookReceiptAttachmentDao().upsert(
                PassbookReceiptAttachmentEntity(
                    attachmentId = "rcpt_erase_1",
                    transactionId = "txn_sms:9049",
                    displayName = "bill.png",
                    mimeType = PassbookReceiptVaultCrypto.MIME_IMAGE_PNG,
                    relativeFilePath = "${PassbookReceiptVaultCrypto.PASSBOOK_RECEIPTS_DIR_NAME}/rcpt_erase_1.enc",
                    plaintextByteSize = 4L,
                    encryptedByteSize = 32L,
                    sha256Hex = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
                    createdAtEpochMillis = 1_798_300_000_000L,
                    updatedAtEpochMillis = 1_798_300_000_000L,
                ),
            )
            assertTrue(encryptedFile.exists())
            assertEquals(1, database.passbookReceiptAttachmentDao().getAllSnapshot().size)

            val controller =
                SettingsDataMaintenanceController(
                    context = context,
                    database = database,
                    contactsResolver = NoOpRegressionContactsResolver(),
                    scopedMoveRuleDao = database.scopedMoveRuleDao(),
                    customFolderDao = database.customFolderDao(),
                    erasureHooks =
                        SettingsErasureHooks(
                            eraseTelephonyState = {},
                            notifyAllAppDataErased = {},
                            clearDirectBootIndexFallback = {},
                        ),
                )

            controller.eraseAllAppManagedData()

            assertFalse("Expected encrypted receipt file to be deleted on full erasure", encryptedFile.exists())
            assertTrue(
                "Expected passbook_receipts directory to be empty",
                !receiptsDir.exists() || receiptsDir.listFiles().isNullOrEmpty(),
            )
            assertTrue(
                "Expected passbook_receipt_attachments table to be empty",
                database.passbookReceiptAttachmentDao().getAllSnapshot().isEmpty(),
            )
        }

    @Test
    fun `eraseAllAppManagedData runs telephony cleaner and notifier before fallback direct boot index clear`() =
        runTest {
            val events = mutableListOf<String>()
            val notifierListener: () -> Unit = { events += "erasure_notifier_listener" }
            DatabaseDataErasureNotifier.registerListener(notifierListener)
            try {
                val controller =
                    SettingsDataMaintenanceController(
                        context = context,
                        database = database,
                        contactsResolver = NoOpRegressionContactsResolver(),
                        scopedMoveRuleDao = database.scopedMoveRuleDao(),
                        customFolderDao = database.customFolderDao(),
                        erasureHooks =
                            SettingsErasureHooks(
                                eraseTelephonyState = { events += "telephony_cleaner" },
                                notifyAllAppDataErased = {
                                    events += "notify_all_erased"
                                    DatabaseDataErasureNotifier.notifyAllAppDataErased()
                                },
                                clearDirectBootIndexFallback = { events += "fallback_direct_boot_clear" },
                            ),
                    )

                controller.eraseAllAppManagedData()

                val telephonyIdx = events.indexOf("telephony_cleaner")
                val notifierIdx = events.indexOf("notify_all_erased")
                val listenerIdx = events.indexOf("erasure_notifier_listener")
                val fallbackIdx = events.indexOf("fallback_direct_boot_clear")

                assertTrue("Expected telephony cleaner to run", telephonyIdx >= 0)
                assertTrue("Expected erasure notifier to run", notifierIdx >= 0)
                assertTrue("Expected registered erasure listener to run", listenerIdx >= 0)
                assertTrue("Expected fallback Direct Boot index clear to run", fallbackIdx >= 0)
                assertTrue(
                    "Telephony cleaner must run before fallback Direct Boot index clear (events=$events)",
                    telephonyIdx < fallbackIdx,
                )
                assertTrue(
                    "DatabaseDataErasureNotifier must run before fallback Direct Boot index clear (events=$events)",
                    notifierIdx < fallbackIdx && listenerIdx < fallbackIdx,
                )
            } finally {
                DatabaseDataErasureNotifier.unregisterListener(notifierListener)
            }
        }

    @Test
    fun `cold start eraseAllAppManagedData deletes lazy feature and telephony files on disk`() =
        runTest {
            val seeded = seedColdStartStores()
            seeded.files.forEach { (label, file) ->
                assertTrue("Expected $label to exist before erasure", file.exists())
            }
            assertTrue(seeded.stagingStore.exists(seeded.stagedSlotId))

            // Cold-start controller without instantiating FileOfferBookmarkStore or SharedPreferencesPassbookLocalMetadataStore
            val controller =
                SettingsDataMaintenanceController(
                    context = context,
                    database = database,
                    contactsResolver = NoOpRegressionContactsResolver(),
                    scopedMoveRuleDao = database.scopedMoveRuleDao(),
                    customFolderDao = database.customFolderDao(),
                )

            controller.eraseAllAppManagedData()

            seeded.files.forEach { (label, file) ->
                assertFalse("$label must be deleted on cold start", file.exists())
            }
            assertFalse("Staged MMS PDU file must be deleted on cold start", seeded.stagingStore.exists(seeded.stagedSlotId))
        }

    @Test
    fun `cold start eraseAllAppManagedData deletes unmigrated legacy passbook_local_metadata xml and bak files`() =
        runTest {
            val sharedPrefsDir = File(context.applicationInfo.dataDir, "shared_prefs").apply { mkdirs() }
            val legacyXml =
                File(sharedPrefsDir, "${SettingsDataMaintenanceController.PASSBOOK_LOCAL_METADATA_PREFS}.xml").apply {
                    writeText("<map><string name=\"note_1\">unmigrated-secret</string></map>", Charsets.UTF_8)
                }
            val legacyBak =
                File(sharedPrefsDir, "${SettingsDataMaintenanceController.PASSBOOK_LOCAL_METADATA_PREFS}.xml.bak").apply {
                    writeText("<map><string name=\"note_1\">unmigrated-backup</string></map>", Charsets.UTF_8)
                }
            assertTrue("Expected passbook_local_metadata.xml to exist before erasure", legacyXml.exists())
            assertTrue("Expected passbook_local_metadata.xml.bak to exist before erasure", legacyBak.exists())

            // Cold-start controller without opening or instantiating any legacy passbook metadata store
            val controller =
                SettingsDataMaintenanceController(
                    context = context,
                    database = database,
                    contactsResolver = NoOpRegressionContactsResolver(),
                    scopedMoveRuleDao = database.scopedMoveRuleDao(),
                    customFolderDao = database.customFolderDao(),
                )

            controller.eraseAllAppManagedData()

            assertFalse("Unmigrated passbook_local_metadata.xml must be deleted on cold start", legacyXml.exists())
            assertFalse("Unmigrated passbook_local_metadata.xml.bak must be deleted on cold start", legacyBak.exists())
        }

    @Test
    fun `eraseAllAppManagedData clears all per-thread auto-delete timers`() =
        runTest {
            database.threadAutoDeleteDao().upsertAll(
                listOf(
                    ThreadAutoDeleteEntity(
                        threadKey = "thread:42",
                        retentionDays = 7,
                        updatedAtEpochMillis = 1_766_000_000_000L,
                    ),
                    ThreadAutoDeleteEntity(
                        threadKey = "sender:+919876543210",
                        retentionDays = 30,
                        updatedAtEpochMillis = 1_766_000_001_000L,
                    ),
                ),
            )
            assertEquals(2, database.threadAutoDeleteDao().getAll().size)

            val controller =
                SettingsDataMaintenanceController(
                    context = context,
                    database = database,
                    contactsResolver = NoOpRegressionContactsResolver(),
                    scopedMoveRuleDao = database.scopedMoveRuleDao(),
                    customFolderDao = database.customFolderDao(),
                )

            controller.eraseAllAppManagedData()

            assertTrue(
                "All per-thread auto-delete timers must be cleared by eraseAllAppManagedData",
                database.threadAutoDeleteDao().getAll().isEmpty(),
            )
        }

    private fun seedColdStartStores(): SeededColdStartStores {
        val sharedPrefsDir = File(context.applicationInfo.dataDir, "shared_prefs").apply { mkdirs() }
        val files =
            linkedMapOf(
                "passbook_local_metadata.xml" to
                    seedSharedPrefsFile(
                        SettingsDataMaintenanceController.PASSBOOK_LOCAL_METADATA_PREFS,
                        "manual_cash_expenses",
                        "[{\"id\":\"cash-1\"}]",
                    ),
                "passbook_local_metadata.xml.bak" to
                    writeTextFile(sharedPrefsDir, "${SettingsDataMaintenanceController.PASSBOOK_LOCAL_METADATA_PREFS}.xml.bak", "<map/>"),
                "privatesms_outbound_sms_trackers.xml" to
                    seedSharedPrefsFile(SharedPreferencesOutboundSmsTrackerStore.PREFS_NAME, "send_tracker_1", "{\"totalParts\":1}"),
                "privatesms_outbound_sms_failures.xml" to
                    seedSharedPrefsFile(
                        SharedPreferencesOutboundSmsTrackerStore.FAILURE_PREFS_NAME,
                        "failed_send_1",
                        "{\"errorCode\":1}",
                    ),
                "mysms_reconciler_collection_watermarks.xml" to
                    seedSharedPrefsFile(SettingsDataMaintenanceController.TELEPHONY_RECONCILER_WATERMARKS_PREFS, "last_sms_id", "42"),
                "mysms_telephony_sync_watermarks.xml" to
                    seedSharedPrefsFile(SettingsDataMaintenanceController.TELEPHONY_SYNC_WATERMARKS_PREFS, "last_sms_id", "84"),
                "privatesms_mms_transfer_journal.xml" to
                    seedSharedPrefsFile(SharedPreferencesMmsTransferJournal.PREFS_NAME, "transfer_1", "{\"slotId\":\"abc\"}"),
                "privatesms_app_security_prefs.xml" to
                    seedSharedPrefsFile(SettingsDataMaintenanceController.APP_SECURITY_PREFS, "app_lock_enabled", "true"),
                "privatesms_otp_expiry_prefs.xml" to
                    seedSharedPrefsFile(SettingsDataMaintenanceController.OTP_EXPIRY_PREFS, "otp_auto_delete_enabled", "true"),
                "rupeevault_key_envelope.xml" to
                    seedSharedPrefsFile(
                        SqlCipherLegacyDatabaseOpener.LEGACY_RUPEEVAULT_PREFS,
                        "wrapped_db_secret",
                        "ciphertext",
                    ),
                "private_sms_offer_bookmarks.txt" to
                    writeTextFile(context.filesDir, SettingsDataMaintenanceController.OFFER_BOOKMARKS_FILE_NAME, "offer-1\noffer-2"),
                "private_sms_offer_bookmarks.txt.tmp" to
                    writeTextFile(context.filesDir, SettingsDataMaintenanceController.OFFER_BOOKMARKS_TEMP_FILE_NAME, "offer-1"),
            )
        val stagingStore =
            MmsPduStagingStore(
                context = context,
                uriResolver = { _, file -> Uri.fromFile(file) },
                clockEpochMs = System::currentTimeMillis,
            )
        val stagedSlot = stagingStore.stageOutboundPdu(byteArrayOf(0x01, 0x02, 0x03))
        return SeededColdStartStores(
            files = files,
            stagingStore = stagingStore,
            stagedSlotId = stagedSlot.slotId,
        )
    }

    private fun writeTextFile(
        dir: File,
        name: String,
        content: String,
    ): File =
        File(dir, name).apply {
            parentFile?.mkdirs()
            writeText(content, Charsets.UTF_8)
        }

    @Test
    fun `failure in TelephonyDataErasureCleaner still runs remaining wipes and fallback direct boot clear`() =
        runTest {
            database.keywordSortingRuleDao().upsert(
                KeywordSortingRuleEntity(
                    ruleId = "kw-resilience",
                    keyword = "statement",
                    targetCategory = SmsCategory.TRANSACTIONS.name,
                    customFolderName = null,
                    matchMode = KeywordMatchMode.CONTAINS.name,
                    isEnabled = true,
                    createdAtEpochMs = 1_000L,
                    updatedAtEpochMs = 1_000L,
                ),
            )
            val passbookPrefsFile =
                seedSharedPrefsFile(
                    SettingsDataMaintenanceController.PASSBOOK_LOCAL_METADATA_PREFS,
                    "note_1",
                    "sensitive",
                )
            val offerBookmarksFile =
                File(context.filesDir, SettingsDataMaintenanceController.OFFER_BOOKMARKS_FILE_NAME).apply {
                    parentFile?.mkdirs()
                    writeText("offer-resilience", Charsets.UTF_8)
                }

            var notifierInvoked = false
            var fallbackDirectBootCleared = false
            val recordingLogger = RecordingRegressionAppLogger()

            val controller =
                SettingsDataMaintenanceController(
                    context = context,
                    database = database,
                    contactsResolver = NoOpRegressionContactsResolver(),
                    scopedMoveRuleDao = database.scopedMoveRuleDao(),
                    customFolderDao = database.customFolderDao(),
                    erasureHooks =
                        SettingsErasureHooks(
                            eraseTelephonyState = {
                                throw IllegalStateException("simulated telephony failure for +919876543210")
                            },
                            notifyAllAppDataErased = { notifierInvoked = true },
                            clearDirectBootIndexFallback = { fallbackDirectBootCleared = true },
                            appLogger = recordingLogger,
                        ),
                )

            val result = controller.eraseAllAppManagedData()

            assertTrue(result.contains("Erased", ignoreCase = true))
            assertTrue("Room tables must still be cleared", database.keywordSortingRuleDao().getAllSnapshot().isEmpty())
            assertFalse("passbook_local_metadata.xml must still be deleted", passbookPrefsFile.exists())
            assertFalse("private_sms_offer_bookmarks.txt must still be deleted", offerBookmarksFile.exists())
            assertTrue("DatabaseDataErasureNotifier must still run", notifierInvoked)
            assertTrue("Fallback Direct Boot index clear must still run", fallbackDirectBootCleared)
            assertEquals(1, recordingLogger.warnings.size)
            val warning = recordingLogger.warnings.single()
            assertTrue(warning.contains("telephony_state"))
            assertTrue(warning.contains("IllegalStateException"))
            assertFalse("Exception message must not be logged raw", warning.contains("9876543210"))
        }

    @Test
    fun `mirrored storage constants stay aligned with feature and telephony store names`() {
        assertEquals("passbook_local_metadata", SettingsDataMaintenanceController.PASSBOOK_LOCAL_METADATA_PREFS)
        assertEquals("private_sms_offer_bookmarks.txt", SettingsDataMaintenanceController.OFFER_BOOKMARKS_FILE_NAME)
        assertEquals(
            "private_sms_offer_bookmarks.txt.tmp",
            SettingsDataMaintenanceController.OFFER_BOOKMARKS_TEMP_FILE_NAME,
        )
        assertEquals(
            "mysms_reconciler_collection_watermarks",
            SettingsDataMaintenanceController.TELEPHONY_RECONCILER_WATERMARKS_PREFS,
        )
        assertEquals(
            "mysms_telephony_sync_watermarks",
            SettingsDataMaintenanceController.TELEPHONY_SYNC_WATERMARKS_PREFS,
        )
        assertEquals(
            "privatesms_outbound_sms_trackers",
            SharedPreferencesOutboundSmsTrackerStore.PREFS_NAME,
        )
        assertEquals(
            "privatesms_outbound_sms_failures",
            SharedPreferencesOutboundSmsTrackerStore.FAILURE_PREFS_NAME,
        )
        assertEquals(
            "privatesms_mms_transfer_journal",
            SharedPreferencesMmsTransferJournal.PREFS_NAME,
        )
        assertEquals(
            "privatesms_app_security_prefs",
            SettingsDataMaintenanceController.APP_SECURITY_PREFS,
        )
        assertEquals(
            "privatesms_otp_expiry_prefs",
            SettingsDataMaintenanceController.OTP_EXPIRY_PREFS,
        )
        assertEquals(
            "rupeevault_key_envelope",
            SqlCipherLegacyDatabaseOpener.LEGACY_RUPEEVAULT_PREFS,
        )
        // Verify TelephonyDataErasureCleaner static fallback remains callable on cold start
        val report = TelephonyDataErasureCleaner.wipePersistedTelephonyState(context)
        assertEquals(5, report.clearedPreferenceStores)
    }

    @Test
    fun `cold start eraseAllAppManagedData deletes scheduled MMS attachments on disk`() =
        runTest {
            val scheduledDir =
                File(context.filesDir, TinkStreamingAttachmentCrypto.SCHEDULED_MMS_ATTACHMENTS_DIR_NAME).apply {
                    mkdirs()
                }
            val stagedFile =
                File(scheduledDir, "sched_cold_start.tink").apply {
                    writeBytes(ByteArray(128) { 0x2A })
                }
            assertTrue("Expected scheduled MMS attachment to exist before erasure", stagedFile.exists())

            val controller =
                SettingsDataMaintenanceController(
                    context = context,
                    database = database,
                    contactsResolver = NoOpRegressionContactsResolver(),
                    scopedMoveRuleDao = database.scopedMoveRuleDao(),
                    customFolderDao = database.customFolderDao(),
                )

            controller.eraseAllAppManagedData()

            assertFalse("Scheduled MMS attachment must be deleted on cold start", stagedFile.exists())
            assertTrue(scheduledDir.listFiles().orEmpty().isEmpty())
        }

    @Test
    fun `failure in TelephonyDataErasureCleaner still deletes scheduled MMS attachments via controller fallback`() =
        runTest {
            val scheduledDir =
                File(context.filesDir, TinkStreamingAttachmentCrypto.SCHEDULED_MMS_ATTACHMENTS_DIR_NAME).apply {
                    mkdirs()
                }
            val stagedFile =
                File(scheduledDir, "sched_fallback.tink").apply {
                    writeBytes(ByteArray(256) { 0x5B })
                }
            assertTrue(stagedFile.exists())

            val controller =
                SettingsDataMaintenanceController(
                    context = context,
                    database = database,
                    contactsResolver = NoOpRegressionContactsResolver(),
                    scopedMoveRuleDao = database.scopedMoveRuleDao(),
                    customFolderDao = database.customFolderDao(),
                    erasureHooks =
                        SettingsErasureHooks(
                            eraseTelephonyState = { throw IllegalStateException("simulated telephony cleaner failure") },
                            notifyAllAppDataErased = {},
                            clearDirectBootIndexFallback = {},
                        ),
                )

            controller.eraseAllAppManagedData()

            assertFalse(
                "Controller scheduled_mms_attachments step must still wipe files when telephony cleaner fails",
                stagedFile.exists(),
            )
        }

    @Test
    fun `missing and empty scheduled MMS attachments directory succeeds in erasure and reports zero bytes`() =
        runTest {
            val vaultDir = File(context.filesDir, SettingsDataMaintenanceController.VAULT_ATTACHMENTS_DIR)
            vaultDir.deleteRecursively()
            val scheduledDir = File(context.filesDir, TinkStreamingAttachmentCrypto.SCHEDULED_MMS_ATTACHMENTS_DIR_NAME)
            scheduledDir.deleteRecursively()

            val controller =
                SettingsDataMaintenanceController(
                    context = context,
                    database = database,
                    contactsResolver = NoOpRegressionContactsResolver(),
                    scopedMoveRuleDao = database.scopedMoveRuleDao(),
                    customFolderDao = database.customFolderDao(),
                )

            assertEquals(0L, controller.computeStorageBreakdown().vaultAttachmentsBytes)
            controller.eraseAllAppManagedData()

            assertTrue(scheduledDir.mkdirs())
            assertEquals(0L, controller.computeStorageBreakdown().vaultAttachmentsBytes)
            controller.eraseAllAppManagedData()
        }

    @Test
    fun `clearCaches leaves scheduled MMS attachments untouched`() =
        runTest {
            val cacheFile = File(context.cacheDir, "temp_cache.bin").apply { writeBytes(ByteArray(64) { 0x01 }) }
            val scheduledDir =
                File(context.filesDir, TinkStreamingAttachmentCrypto.SCHEDULED_MMS_ATTACHMENTS_DIR_NAME).apply {
                    mkdirs()
                }
            val stagedFile =
                File(scheduledDir, "sched_keep_after_cache_clear.tink").apply {
                    writeBytes(ByteArray(192) { 0x7F })
                }

            val controller =
                SettingsDataMaintenanceController(
                    context = context,
                    database = database,
                    contactsResolver = NoOpRegressionContactsResolver(),
                    scopedMoveRuleDao = database.scopedMoveRuleDao(),
                    customFolderDao = database.customFolderDao(),
                )

            controller.clearCaches()

            assertFalse("Cache file should be removed by clearCaches()", cacheFile.exists())
            assertTrue("Queued scheduled MMS attachment must survive clearCaches()", stagedFile.exists())
            assertEquals(192L, stagedFile.length())
        }

    @Test
    fun `computeStorageBreakdown includes scheduled MMS attachments in vaultAttachmentsBytes`() =
        runTest {
            val vaultDir = File(context.filesDir, SettingsDataMaintenanceController.VAULT_ATTACHMENTS_DIR)
            vaultDir.deleteRecursively()
            vaultDir.mkdirs()
            val scheduledDir = File(context.filesDir, TinkStreamingAttachmentCrypto.SCHEDULED_MMS_ATTACHMENTS_DIR_NAME)
            scheduledDir.deleteRecursively()
            scheduledDir.mkdirs()

            File(vaultDir, "vault_item.tink").writeBytes(ByteArray(300) { 0x10 })
            File(scheduledDir, "sched_item_1.tink").writeBytes(ByteArray(450) { 0x20 })
            File(scheduledDir, "sched_item_2.tink").writeBytes(ByteArray(150) { 0x30 })

            val controller =
                SettingsDataMaintenanceController(
                    context = context,
                    database = database,
                    contactsResolver = NoOpRegressionContactsResolver(),
                    scopedMoveRuleDao = database.scopedMoveRuleDao(),
                    customFolderDao = database.customFolderDao(),
                )

            val breakdown = controller.computeStorageBreakdown()

            assertEquals(900L, breakdown.vaultAttachmentsBytes)
            assertEquals(
                breakdown.databaseBytes + breakdown.vaultAttachmentsBytes + breakdown.cacheBytes,
                breakdown.totalBytes,
            )
        }

    private fun seedSharedPrefsFile(
        prefsName: String,
        key: String,
        value: String,
    ): File {
        context
            .getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            .edit()
            .putString(key, value)
            .commit()
        val prefsFile = File(File(context.applicationInfo.dataDir, "shared_prefs"), "$prefsName.xml")
        if (!prefsFile.exists()) {
            prefsFile.parentFile?.mkdirs()
            prefsFile.writeText("<map><string name=\"$key\">$value</string></map>", Charsets.UTF_8)
        }
        return prefsFile
    }
}

private data class SeededColdStartStores(
    val files: Map<String, File>,
    val stagingStore: MmsPduStagingStore,
    val stagedSlotId: String,
)

private class NoOpRegressionContactsResolver : ContactsResolver {
    override fun hasReadContactsPermission(): Boolean = false

    override fun lookupByPhoneNumber(address: String): ContactSummary? = null

    override fun searchContacts(
        query: String,
        limit: Int,
    ): List<ContactSummary> = emptyList()

    override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
}

private class RecordingRegressionAppLogger : AppLogger {
    val warnings = mutableListOf<String>()

    override fun info(
        tag: String,
        event: String,
    ) = Unit

    override fun warn(
        tag: String,
        event: String,
    ) {
        warnings += "$tag:$event"
    }

    override fun error(
        tag: String,
        event: String,
        throwableClass: String?,
    ) = Unit
}
