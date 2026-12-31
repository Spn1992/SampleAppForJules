package com.mysmsapp.privatesms.feature.backup

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PassbookPrivacyPreferencesStore
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.RetentionPreferencesStore
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.RecycleBinRetentionWindow
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.KeystoreBackupCredentialStore
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.DualSimSelectionState
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClientFactory
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.restore.SafSidecarBlobSource
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.DeviceBackupPayloadProvider
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.serialization.json.Json
import org.junit.After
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
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.KeyGenerator
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN39PreferencesAndCustomizationsBackupTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var application: Application
    private lateinit var smsProvider: ThreadAwareSmsContentProvider
    private lateinit var database: PrivateSmsDatabase

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        Shadows.shadowOf(application).grantPermissions(Manifest.permission.READ_SMS)
        smsProvider = Robolectric.setupContentProvider(ThreadAwareSmsContentProvider::class.java, "sms")
        database =
            Room
                .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor { it.run() }
                .setTransactionExecutor { it.run() }
                .build()
        application
            .getSharedPreferences(
                SharedPreferencesOtpExpiryBackupContributor.PREFS_NAME,
                Context.MODE_PRIVATE,
            ).edit()
            .clear()
            .commit()
    }

    @After
    fun tearDown() {
        if (database.isOpen) {
            database.close()
        }
    }

    @Test
    fun backupSettingsAllowlist_includesAllWaveN39KeysAndBlocksSecretsAndDeviceLocalFlags() {
        val expectedKeys =
            listOf(
                "custom_quick_replies_v1",
                "search_history_enabled",
                "search_saved_presets_v1",
                "pref_show_iphone_reactions_as_emoji",
                "pref_unanswered_nudges_enabled",
                "pref_inbox_preview_lines",
                "pref_inbox_sort_mode",
                "pref_keep_archived_chats_archived",
                "long_sms_to_mms_mode",
                "long_sms_to_mms_custom_threshold",
                "sms_send_delay_seconds",
                "theme_preference",
                "dynamic_color",
                "recent_otp_expiry_minutes",
            )
        for (key in expectedKeys) {
            assertTrue("Expected allowlist to contain $key", BackupSettingsAllowlist.isAllowedKey(key))
        }

        val blockedKeys =
            listOf(
                "vault_pin_hash",
                "drive_oauth_token",
                "root_tamper_warning_dismissed",
                "group_custom_name:thread:42",
                "chat_theme_color:thread:42",
                "chat_repeat_interval_minutes:thread:42",
                "unknown_arbitrary_key",
            )
        for (key in blockedKeys) {
            assertFalse("Expected allowlist to block $key", BackupSettingsAllowlist.isAllowedKey(key))
        }

        assertEquals(
            "oldest_first",
            BackupSettingsAllowlist.normalizeAllowedValue(BackupSettingsAllowlist.INBOX_SORT_MODE_KEY, " OLDEST_FIRST "),
        )
        assertEquals(
            "newest_first",
            BackupSettingsAllowlist.normalizeAllowedValue(BackupSettingsAllowlist.INBOX_SORT_MODE_KEY, "invalid_sort"),
        )
        assertEquals(
            "true",
            BackupSettingsAllowlist.normalizeAllowedValue("pref_keep_archived_chats_archived", " TRUE "),
        )
        assertEquals(
            "false",
            BackupSettingsAllowlist.normalizeAllowedValue("pref_keep_archived_chats_archived", "false"),
        )
        assertNull(
            BackupSettingsAllowlist.normalizeAllowedValue("pref_keep_archived_chats_archived", "yes"),
        )
    }

    @Test
    fun backupSettingsAllowlist_includesPrivacyNotificationAndDualSimKeysMatchingContracts() {
        val expectedContractKeys =
            listOf(
                NotificationActionContract.METADATA_KEY_DISCREET_VAULT_NOTIFICATIONS_ENABLED,
                NotificationActionContract.METADATA_KEY_DISCREET_VAULT_NOTIFICATION_LABEL,
                NotificationActionContract.METADATA_KEY_REPEAT_UNREAD_INTERVAL_MINUTES,
                NotificationActionContract.METADATA_KEY_REPEAT_UNREAD_MAX_COUNT,
                NotificationActionContract.METADATA_KEY_PER_SIM_NOTIFICATION_CHANNELS_ENABLED,
                NotificationActionContract.METADATA_KEY_QUIET_HOURS_ENABLED,
                NotificationActionContract.METADATA_KEY_QUIET_HOURS_START_MINUTES,
                NotificationActionContract.METADATA_KEY_QUIET_HOURS_END_MINUTES,
                NotificationActionContract.METADATA_KEY_QUIET_HOURS_DAYS_CSV,
                NotificationActionContract.METADATA_KEY_QUIET_HOURS_DELIVERY_MODE,
                NotificationActionContract.METADATA_KEY_QUIET_HOURS_ALLOW_OTP,
                NotificationActionContract.METADATA_KEY_QUIET_HOURS_ALLOW_VIP,
                DualSimSelectionState.METADATA_KEY_ASK_SIM_EVERY_TIME,
            )
        assertEquals(13, expectedContractKeys.size)
        for (key in expectedContractKeys) {
            assertTrue("Expected allowlist to contain $key", BackupSettingsAllowlist.isAllowedKey(key))
        }
        assertEquals(
            NotificationActionContract.METADATA_KEY_CONVERSATION_REPEAT_INTERVAL_PREFIX,
            BackupSettingsAllowlist.CHAT_REPEAT_INTERVAL_KEY_PREFIX,
        )
        assertFalse(
            BackupSettingsAllowlist.isAllowedKey(
                "${NotificationActionContract.METADATA_KEY_CONVERSATION_REPEAT_INTERVAL_PREFIX}thread:42",
            ),
        )
        assertNull(
            BackupSettingsAllowlist.normalizeAllowedValue(
                "${NotificationActionContract.METADATA_KEY_CONVERSATION_REPEAT_INTERVAL_PREFIX}thread:42",
                "10",
            ),
        )
    }

    @Test
    fun normalizeAllowedValue_validatesNotificationNumericBoundsAndDiscreetLabel() {
        val startKey = NotificationActionContract.METADATA_KEY_QUIET_HOURS_START_MINUTES
        val endKey = NotificationActionContract.METADATA_KEY_QUIET_HOURS_END_MINUTES
        val intervalKey = NotificationActionContract.METADATA_KEY_REPEAT_UNREAD_INTERVAL_MINUTES
        val maxCountKey = NotificationActionContract.METADATA_KEY_REPEAT_UNREAD_MAX_COUNT
        val labelKey = NotificationActionContract.METADATA_KEY_DISCREET_VAULT_NOTIFICATION_LABEL

        assertEquals("0", BackupSettingsAllowlist.normalizeAllowedValue(startKey, "0"))
        assertEquals("1439", BackupSettingsAllowlist.normalizeAllowedValue(startKey, " 1439 "))
        assertNull(BackupSettingsAllowlist.normalizeAllowedValue(startKey, "-1"))
        assertNull(BackupSettingsAllowlist.normalizeAllowedValue(startKey, "1440"))
        assertNull(BackupSettingsAllowlist.normalizeAllowedValue(startKey, "not-a-number"))

        assertEquals("0", BackupSettingsAllowlist.normalizeAllowedValue(endKey, "0"))
        assertEquals("420", BackupSettingsAllowlist.normalizeAllowedValue(endKey, " 420 "))
        assertEquals("1439", BackupSettingsAllowlist.normalizeAllowedValue(endKey, "1439"))
        assertNull(BackupSettingsAllowlist.normalizeAllowedValue(endKey, "-5"))
        assertNull(BackupSettingsAllowlist.normalizeAllowedValue(endKey, "1440"))
        assertNull(BackupSettingsAllowlist.normalizeAllowedValue(endKey, ""))

        assertEquals("0", BackupSettingsAllowlist.normalizeAllowedValue(intervalKey, "0"))
        assertEquals("15", BackupSettingsAllowlist.normalizeAllowedValue(intervalKey, " 15 "))
        assertEquals("60", BackupSettingsAllowlist.normalizeAllowedValue(intervalKey, "60"))
        assertNull(BackupSettingsAllowlist.normalizeAllowedValue(intervalKey, "-1"))
        assertNull(BackupSettingsAllowlist.normalizeAllowedValue(intervalKey, "61"))
        assertNull(BackupSettingsAllowlist.normalizeAllowedValue(intervalKey, "abc"))

        assertEquals("1", BackupSettingsAllowlist.normalizeAllowedValue(maxCountKey, "1"))
        assertEquals("5", BackupSettingsAllowlist.normalizeAllowedValue(maxCountKey, " 5 "))
        assertEquals("10", BackupSettingsAllowlist.normalizeAllowedValue(maxCountKey, "10"))
        assertNull(BackupSettingsAllowlist.normalizeAllowedValue(maxCountKey, "0"))
        assertNull(BackupSettingsAllowlist.normalizeAllowedValue(maxCountKey, "11"))
        assertNull(BackupSettingsAllowlist.normalizeAllowedValue(maxCountKey, "bad"))

        assertEquals("New message", BackupSettingsAllowlist.normalizeAllowedValue(labelKey, "  New message  "))
        assertNull(BackupSettingsAllowlist.normalizeAllowedValue(labelKey, ""))
        assertNull(BackupSettingsAllowlist.normalizeAllowedValue(labelKey, "   "))
    }

    @Test
    fun backupSettingsAllowlist_waveN483Keys_validateAndNormalizeValues() {
        val waveN483Keys =
            listOf(
                RetentionPreferencesStore.KEY_RETENTION_KEEP_UNREAD,
                RetentionPreferencesStore.KEY_RETENTION_RECYCLE_BIN,
                BackupSettingsAllowlist.INCOGNITO_KEYBOARD_ENABLED_KEY,
                PassbookPrivacyPreferencesStore.KEY_PASSBOOK_HIDE_BALANCES_DEFAULT,
                NotificationActionContract.METADATA_KEY_NOTIFICATION_ACTION_SLOT_1,
                NotificationActionContract.METADATA_KEY_NOTIFICATION_ACTION_SLOT_2,
                NotificationActionContract.METADATA_KEY_NOTIFICATION_ACTION_SLOT_3,
                NotificationActionContract.METADATA_KEY_NOTIFICATION_SHADE_MUTE_DURATION,
            )
        for (key in waveN483Keys) {
            assertTrue("Expected allowlist to contain $key", BackupSettingsAllowlist.isAllowedKey(key))
        }
        assertTrue(
            PassbookPrivacyPreferencesStore.KEY_PASSBOOK_HIDE_BALANCES_DEFAULT in
                BackupSettingsAllowlist.PASSBOOK_METADATA_KEYS,
        )

        val booleanKeys =
            listOf(
                RetentionPreferencesStore.KEY_RETENTION_KEEP_UNREAD,
                BackupSettingsAllowlist.INCOGNITO_KEYBOARD_ENABLED_KEY,
                PassbookPrivacyPreferencesStore.KEY_PASSBOOK_HIDE_BALANCES_DEFAULT,
            )
        for (key in booleanKeys) {
            assertEquals("true", BackupSettingsAllowlist.normalizeAllowedValue(key, "true"))
            assertEquals("true", BackupSettingsAllowlist.normalizeAllowedValue(key, " TRUE "))
            assertEquals("false", BackupSettingsAllowlist.normalizeAllowedValue(key, " False "))
            for (invalid in listOf("", "   ", "yes", "1", "0", "maybe")) {
                assertNull("Expected '$invalid' rejected for $key", BackupSettingsAllowlist.normalizeAllowedValue(key, invalid))
            }
        }

        val recycleBinKey = RetentionPreferencesStore.KEY_RETENTION_RECYCLE_BIN
        assertEquals(RecycleBinRetentionWindow.DAYS_7.name, BackupSettingsAllowlist.normalizeAllowedValue(recycleBinKey, "DAYS_7"))
        assertEquals(RecycleBinRetentionWindow.DAYS_14.name, BackupSettingsAllowlist.normalizeAllowedValue(recycleBinKey, " days_14 "))
        assertEquals(RecycleBinRetentionWindow.DAYS_30.name, BackupSettingsAllowlist.normalizeAllowedValue(recycleBinKey, "30"))
        assertEquals(RecycleBinRetentionWindow.DAYS_90.name, BackupSettingsAllowlist.normalizeAllowedValue(recycleBinKey, " 90 "))
        for (invalid in listOf("", "   ", "OFF", "DAYS_3", "15", "-7", "999", "invalid")) {
            assertNull(
                "Expected '$invalid' rejected for $recycleBinKey",
                BackupSettingsAllowlist.normalizeAllowedValue(recycleBinKey, invalid),
            )
        }

        val actionKeys =
            listOf(
                NotificationActionContract.METADATA_KEY_NOTIFICATION_ACTION_SLOT_1,
                NotificationActionContract.METADATA_KEY_NOTIFICATION_ACTION_SLOT_2,
                NotificationActionContract.METADATA_KEY_NOTIFICATION_ACTION_SLOT_3,
                NotificationActionContract.METADATA_KEY_NOTIFICATION_SHADE_MUTE_DURATION,
            )
        for (key in actionKeys) {
            assertEquals("MARK_READ", BackupSettingsAllowlist.normalizeAllowedValue(key, "  MARK_READ  "))
            assertNull(BackupSettingsAllowlist.normalizeAllowedValue(key, ""))
            assertNull(BackupSettingsAllowlist.normalizeAllowedValue(key, "   "))
        }
    }

    @Test
    fun threadCustomizationBackupRecord_omittingRepeatUnreadIntervalMinutesRemainsBackwardCompatible() {
        val legacyJson =
            """{"threadKey":"thread:10","customGroupName":"Weekend Crew","chatThemeColor":"#FF3B82F6","updatedAtEpochMillis":1766000200000,"normalizedAddressKey":"+15551234567"}"""
        val decoded = Json.decodeFromString(ThreadCustomizationBackupRecord.serializer(), legacyJson)
        assertEquals("thread:10", decoded.threadKey)
        assertEquals("Weekend Crew", decoded.customGroupName)
        assertEquals("#FF3B82F6", decoded.chatThemeColor)
        assertEquals("+15551234567", decoded.normalizedAddressKey)
        assertNull(decoded.repeatUnreadIntervalMinutes)
    }

    @Test
    fun sharedPreferencesOtpExpiryContributor_roundTripsAndNormalizesValuesImmediately() =
        runBlocking {
            val contributor = SharedPreferencesOtpExpiryBackupContributor(application)
            // Fresh device without explicit key exports empty map so clean-device tests remain unaffected
            assertTrue(contributor.exportPreferences().isEmpty())

            val restoredCount = contributor.restorePreferences(mapOf("recent_otp_expiry_minutes" to "15"))
            assertEquals(1, restoredCount)
            assertEquals(mapOf("recent_otp_expiry_minutes" to "15"), contributor.exportPreferences())

            // Snapping out-of-range values to supported buckets [5, 10, 15, 30]
            contributor.restorePreferences(mapOf("recent_otp_expiry_minutes" to "999"))
            assertEquals(mapOf("recent_otp_expiry_minutes" to "30"), contributor.exportPreferences())

            contributor.restorePreferences(mapOf("recent_otp_expiry_minutes" to "1"))
            assertEquals(mapOf("recent_otp_expiry_minutes" to "5"), contributor.exportPreferences())

            // Invalid non-numeric values are rejected
            assertEquals(0, contributor.restorePreferences(mapOf("recent_otp_expiry_minutes" to "not-a-number")))
        }

    @Suppress("LongMethod")
    @Test
    fun fullRoundTrip_preservesAllNewPreferencesExternalContributorsAndRemapsThreadCustomizations() =
        runBlocking {
            val safRoot = tempFolder.newFolder("saf_n39_prefs")
            val cryptoRoot = tempFolder.newFolder("crypto_n39_prefs")
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AN39Prefs"
            val logger = PrivacySafeLogger()
            val safStorage =
                SafBackupStorage(
                    DirectoryBackedSafTreeGateway(safRoot).apply { grantPersistablePermission(treeUri) },
                    logger,
                )
            val providerGateway = FakeTelephonyProviderGateway()
            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val passphrase = "n39-prefs-roundtrip-pass!".toCharArray()

            // Source device SMS on thread 10
            smsProvider.insertRow(
                threadId = 10L,
                address = "+15551234567",
                body = "Hello custom theme thread",
                date = 1_766_000_001_000L,
                type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            )

            // Seed all newly allowlisted app_metadata preferences + secrets + per-thread customizations
            val seededAppMetadata =
                mapOf(
                    "custom_quick_replies_v1" to """["On my way!","Call you soon"]""",
                    "search_history_enabled" to "false",
                    "search_saved_presets_v1" to """["bank","otp"]""",
                    "pref_show_iphone_reactions_as_emoji" to "false",
                    "pref_unanswered_nudges_enabled" to "true",
                    "pref_inbox_preview_lines" to "3",
                    "pref_inbox_sort_mode" to "unread_first",
                    "long_sms_to_mms_mode" to "CUSTOM_THRESHOLD",
                    "long_sms_to_mms_custom_threshold" to "5",
                    "sms_send_delay_seconds" to "10",
                )
            val nowMs = 1_766_000_200_000L
            for ((k, v) in seededAppMetadata) {
                database.appMetadataDao().upsert(AppMetadataEntity(k, v, nowMs, nowMs))
            }
            // Sensitive / device-local keys that MUST NOT be backed up
            database.appMetadataDao().upsert(AppMetadataEntity("vault_pin_hash", "secret-hash", nowMs, nowMs))
            database.appMetadataDao().upsert(AppMetadataEntity("drive_oauth_token", "secret-token", nowMs, nowMs))
            database.appMetadataDao().upsert(
                AppMetadataEntity("root_tamper_warning_dismissed", "true", nowMs, nowMs),
            )
            // Per-thread customizations on source thread 10
            database.appMetadataDao().upsert(
                AppMetadataEntity("group_custom_name:thread:10", "Weekend Crew", nowMs, nowMs),
            )
            database.appMetadataDao().upsert(
                AppMetadataEntity("chat_theme_color:thread:10", "#FF3B82F6", nowMs, nowMs),
            )

            // External stores: OTP expiry SharedPreferences + fake theme DataStore contributor
            val otpContributor = SharedPreferencesOtpExpiryBackupContributor(application)
            otpContributor.restorePreferences(mapOf("recent_otp_expiry_minutes" to "30"))
            val themeStore = FakeThemePreferencesContributor(theme = "DARK", dynamicColor = "true")
            val contributors = setOf<BackupExternalPreferencesContributor>(otpContributor, themeStore)

            val orchestrator =
                buildOrchestrator(
                    treeUri = treeUri,
                    passphrase = passphrase,
                    safStorage = safStorage,
                    providerGateway = providerGateway,
                    attachmentCrypto = TinkStreamingAttachmentCrypto(cryptoRoot, PassThroughMasterKeyWrapper()),
                    dispatcherProvider = dispatcherProvider,
                    logger = logger,
                    externalPreferencesContributors = contributors,
                )
            val report = orchestrator.runBackupNow(nowEpochMs = nowMs + 1000L)
            assertNotNull(report.safResult)

            // Simulate fresh target device where +15551234567 gets assigned a DIFFERENT threadId (77 instead of 10)
            smsProvider.clear()
            providerGateway.clear()
            database.clearAllTables()
            application
                .getSharedPreferences(
                    SharedPreferencesOtpExpiryBackupContributor.PREFS_NAME,
                    Context.MODE_PRIVATE,
                ).edit()
                .clear()
                .commit()
            themeStore.theme = "SYSTEM"
            themeStore.dynamicColor = "false"
            smsProvider.insertRow(
                threadId = 77L,
                address = "+15551234567",
                body = "Existing target device message",
                date = 1_766_000_000_500L,
                type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            )

            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { database },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = logger,
                    scheduleCoordinatorProvider = null,
                    dispatcherProvider = dispatcherProvider,
                    providerGateway = providerGateway,
                    attachmentCrypto = TinkStreamingAttachmentCrypto(cryptoRoot, PassThroughMasterKeyWrapper()),
                    externalPreferencesContributors = contributors,
                )
            val restoreManager = BackupRestoreManager(restoreStore, logger, dispatcherProvider = dispatcherProvider)
            val latestBackup = safStorage.listBackups(treeUri).first()
            val outcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { safStorage.openBackupStream(treeUri, latestBackup.uriString) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    blobSource = SafSidecarBlobSource(safStorage, treeUri),
                ) as RestoreOutcome.Completed

            // Verify all newly allowlisted app_metadata keys restored
            for ((k, expected) in seededAppMetadata) {
                assertEquals("Mismatch for $k", expected, database.appMetadataDao().getByKey(k)?.metadataValue)
            }
            // Verify secrets & device-local flags were NOT restored
            assertNull(database.appMetadataDao().getByKey("vault_pin_hash"))
            assertNull(database.appMetadataDao().getByKey("drive_oauth_token"))
            assertNull(database.appMetadataDao().getByKey("root_tamper_warning_dismissed"))

            // Verify external preference contributors restored
            assertEquals("DARK", themeStore.theme)
            assertEquals("true", themeStore.dynamicColor)
            assertEquals(mapOf("recent_otp_expiry_minutes" to "30"), otpContributor.exportPreferences())

            // Verify per-thread customizations remapped from thread:10 -> thread:77
            assertNull(database.appMetadataDao().getByKey("group_custom_name:thread:10"))
            assertNull(database.appMetadataDao().getByKey("chat_theme_color:thread:10"))
            assertEquals(
                "Weekend Crew",
                database.appMetadataDao().getByKey("group_custom_name:thread:77")?.metadataValue,
            )
            assertEquals(
                "#FF3B82F6",
                database.appMetadataDao().getByKey("chat_theme_color:thread:77")?.metadataValue,
            )
            assertEquals(1, outcome.organizationCounts.threadCustomizationsRestored)
        }

    @Suppress("LongMethod")
    @Test
    fun fullRoundTrip_preservesPrivacyNotificationDualSimSettingsAndRemapsRepeatOverrides() =
        runBlocking {
            val safRoot = tempFolder.newFolder("saf_privacy_notif_dualsim")
            val cryptoRoot = tempFolder.newFolder("crypto_privacy_notif_dualsim")
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3APrivacyNotifDualSim"
            val logger = PrivacySafeLogger()
            val safStorage =
                SafBackupStorage(
                    DirectoryBackedSafTreeGateway(safRoot).apply { grantPersistablePermission(treeUri) },
                    logger,
                )
            val providerGateway = FakeTelephonyProviderGateway()
            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val passphrase = "privacy-notif-dualsim-pass!".toCharArray()

            smsProvider.insertRow(
                threadId = 10L,
                address = "+15551234567",
                body = "Hello repeat override thread",
                date = 1_766_000_001_000L,
                type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            )

            val seededSettings =
                mapOf(
                    NotificationActionContract.METADATA_KEY_DISCREET_VAULT_NOTIFICATIONS_ENABLED to "true",
                    NotificationActionContract.METADATA_KEY_DISCREET_VAULT_NOTIFICATION_LABEL to "  Sync Update  ",
                    NotificationActionContract.METADATA_KEY_REPEAT_UNREAD_INTERVAL_MINUTES to "10",
                    NotificationActionContract.METADATA_KEY_REPEAT_UNREAD_MAX_COUNT to "4",
                    NotificationActionContract.METADATA_KEY_PER_SIM_NOTIFICATION_CHANNELS_ENABLED to "true",
                    NotificationActionContract.METADATA_KEY_QUIET_HOURS_ENABLED to "true",
                    NotificationActionContract.METADATA_KEY_QUIET_HOURS_START_MINUTES to "1320",
                    NotificationActionContract.METADATA_KEY_QUIET_HOURS_END_MINUTES to "420",
                    NotificationActionContract.METADATA_KEY_QUIET_HOURS_DAYS_CSV to "1,2,3,4,5",
                    NotificationActionContract.METADATA_KEY_QUIET_HOURS_DELIVERY_MODE to "SILENT",
                    NotificationActionContract.METADATA_KEY_QUIET_HOURS_ALLOW_OTP to "true",
                    NotificationActionContract.METADATA_KEY_QUIET_HOURS_ALLOW_VIP to "true",
                    DualSimSelectionState.METADATA_KEY_ASK_SIM_EVERY_TIME to "true",
                    RetentionPreferencesStore.KEY_RETENTION_KEEP_UNREAD to " false ",
                    RetentionPreferencesStore.KEY_RETENTION_RECYCLE_BIN to " 60 ",
                    BackupSettingsAllowlist.INCOGNITO_KEYBOARD_ENABLED_KEY to " TRUE ",
                    NotificationActionContract.METADATA_KEY_NOTIFICATION_ACTION_SLOT_1 to "  REPLY  ",
                    NotificationActionContract.METADATA_KEY_NOTIFICATION_ACTION_SLOT_2 to "MARK_READ",
                    NotificationActionContract.METADATA_KEY_NOTIFICATION_ACTION_SLOT_3 to "MUTE",
                    NotificationActionContract.METADATA_KEY_NOTIFICATION_SHADE_MUTE_DURATION to "  EIGHT_HOURS  ",
                )
            val nowMs = 1_766_000_300_000L
            for ((k, v) in seededSettings) {
                database.appMetadataDao().upsert(AppMetadataEntity(k, v, nowMs, nowMs))
            }
            // Secrets must still be excluded
            database.appMetadataDao().upsert(AppMetadataEntity("vault_pin_hash", "secret-hash", nowMs, nowMs))
            // Per-conversation repeat override on source thread 10 (will remap to thread 77)
            database.appMetadataDao().upsert(
                AppMetadataEntity(
                    "${NotificationActionContract.METADATA_KEY_CONVERSATION_REPEAT_INTERVAL_PREFIX}thread:10",
                    "5",
                    nowMs,
                    nowMs,
                ),
            )
            // Unmappable thread override (no SMS in provider for thread 999) should be skipped safely on restore
            database.appMetadataDao().upsert(
                AppMetadataEntity(
                    "${NotificationActionContract.METADATA_KEY_CONVERSATION_REPEAT_INTERVAL_PREFIX}thread:999",
                    "15",
                    nowMs,
                    nowMs,
                ),
            )

            val orchestrator =
                buildOrchestrator(
                    treeUri = treeUri,
                    passphrase = passphrase,
                    safStorage = safStorage,
                    providerGateway = providerGateway,
                    attachmentCrypto = TinkStreamingAttachmentCrypto(cryptoRoot, PassThroughMasterKeyWrapper()),
                    dispatcherProvider = dispatcherProvider,
                    logger = logger,
                    externalPreferencesContributors = emptySet(),
                )
            val report = orchestrator.runBackupNow(nowEpochMs = nowMs + 1000L)
            assertNotNull(report.safResult)

            // Simulate fresh target device with remapped threadId 77
            smsProvider.clear()
            providerGateway.clear()
            database.clearAllTables()
            smsProvider.insertRow(
                threadId = 77L,
                address = "+15551234567",
                body = "Existing target device message",
                date = 1_766_000_000_500L,
                type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            )

            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { database },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = logger,
                    scheduleCoordinatorProvider = null,
                    dispatcherProvider = dispatcherProvider,
                    providerGateway = providerGateway,
                    attachmentCrypto = TinkStreamingAttachmentCrypto(cryptoRoot, PassThroughMasterKeyWrapper()),
                    externalPreferencesContributors = emptySet(),
                )
            val restoreManager = BackupRestoreManager(restoreStore, logger, dispatcherProvider = dispatcherProvider)
            val latestBackup = safStorage.listBackups(treeUri).first()
            val outcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { safStorage.openBackupStream(treeUri, latestBackup.uriString) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    blobSource = SafSidecarBlobSource(safStorage, treeUri),
                ) as RestoreOutcome.Completed

            for ((k, rawValue) in seededSettings) {
                val expected = BackupSettingsAllowlist.normalizeAllowedValue(k, rawValue)
                assertEquals("Mismatch for $k", expected, database.appMetadataDao().getByKey(k)?.metadataValue)
            }
            assertEquals("false", database.appMetadataDao().getByKey(RetentionPreferencesStore.KEY_RETENTION_KEEP_UNREAD)?.metadataValue)
            assertEquals(
                RecycleBinRetentionWindow.DAYS_60.name,
                database.appMetadataDao().getByKey(RetentionPreferencesStore.KEY_RETENTION_RECYCLE_BIN)?.metadataValue,
            )
            assertEquals("true", database.appMetadataDao().getByKey(BackupSettingsAllowlist.INCOGNITO_KEYBOARD_ENABLED_KEY)?.metadataValue)
            assertEquals(
                "REPLY",
                database.appMetadataDao().getByKey(NotificationActionContract.METADATA_KEY_NOTIFICATION_ACTION_SLOT_1)?.metadataValue,
            )
            assertEquals(
                "EIGHT_HOURS",
                database.appMetadataDao().getByKey(NotificationActionContract.METADATA_KEY_NOTIFICATION_SHADE_MUTE_DURATION)?.metadataValue,
            )
            assertNull(database.appMetadataDao().getByKey("vault_pin_hash"))

            // Repeat override remapped from thread:10 -> thread:77; unmappable thread:999 skipped
            assertNull(
                database.appMetadataDao().getByKey(
                    "${NotificationActionContract.METADATA_KEY_CONVERSATION_REPEAT_INTERVAL_PREFIX}thread:10",
                ),
            )
            assertNull(
                database.appMetadataDao().getByKey(
                    "${NotificationActionContract.METADATA_KEY_CONVERSATION_REPEAT_INTERVAL_PREFIX}thread:999",
                ),
            )
            assertEquals(
                "5",
                database
                    .appMetadataDao()
                    .getByKey(
                        "${NotificationActionContract.METADATA_KEY_CONVERSATION_REPEAT_INTERVAL_PREFIX}thread:77",
                    )?.metadataValue,
            )
            assertEquals(1, outcome.organizationCounts.threadCustomizationsRestored)

            // Verify out-of-range repeatUnreadIntervalMinutes is ignored by restoreThreadCustomizationsBatch
            val skippedOutOfRangeCount =
                restoreStore.restoreThreadCustomizationsBatch(
                    customizations =
                        listOf(
                            ThreadCustomizationBackupRecord(
                                threadKey = "thread:10",
                                repeatUnreadIntervalMinutes = 99,
                                normalizedAddressKey = "+15551234567",
                            ),
                        ),
                    resolveThreadIdByNormalizedAddress = { 77L },
                )
            assertEquals(0, skippedOutOfRangeCount)
            assertEquals(
                "5",
                database
                    .appMetadataDao()
                    .getByKey(
                        "${NotificationActionContract.METADATA_KEY_CONVERSATION_REPEAT_INTERVAL_PREFIX}thread:77",
                    )?.metadataValue,
            )
        }

    private class FakeThemePreferencesContributor(
        var theme: String,
        var dynamicColor: String,
    ) : BackupExternalPreferencesContributor {
        override val managedKeys: Set<String> = setOf("theme_preference", "dynamic_color")

        override suspend fun exportPreferences(): Map<String, String> =
            mapOf(
                "theme_preference" to theme,
                "dynamic_color" to dynamicColor,
            )

        override suspend fun restorePreferences(preferences: Map<String, String>): Int {
            var count = 0
            preferences["theme_preference"]?.let {
                theme = it
                count++
            }
            preferences["dynamic_color"]?.let {
                dynamicColor = it
                count++
            }
            return count
        }
    }

    class ThreadAwareSmsContentProvider : ContentProvider() {
        data class Row(
            val id: Long,
            val threadId: Long,
            val address: String,
            val body: String,
            val date: Long,
            val type: Int,
        )

        private val nextId = AtomicLong(100L)
        private val rows = mutableListOf<Row>()

        fun insertRow(
            threadId: Long,
            address: String,
            body: String,
            date: Long,
            type: Int,
        ) {
            rows.add(Row(nextId.incrementAndGet(), threadId, address, body, date, type))
        }

        fun clear() {
            rows.clear()
        }

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val cols =
                arrayOf(
                    Telephony.Sms._ID,
                    Telephony.Sms.THREAD_ID,
                    Telephony.Sms.ADDRESS,
                    Telephony.Sms.BODY,
                    Telephony.Sms.DATE,
                    Telephony.Sms.DATE_SENT,
                    Telephony.Sms.TYPE,
                    Telephony.Sms.READ,
                    Telephony.Sms.SEEN,
                    Telephony.Sms.LOCKED,
                    Telephony.Sms.SUBSCRIPTION_ID,
                )
            val cursor = MatrixCursor(cols)
            for (r in rows) {
                cursor.addRow(arrayOf<Any?>(r.id, r.threadId, r.address, r.body, r.date, r.date, r.type, 1, 1, 0, 1))
            }
            return cursor
        }

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri {
            val id = nextId.incrementAndGet()
            val addr = values?.getAsString(Telephony.Sms.ADDRESS).orEmpty()
            val existingThreadId = rows.firstOrNull { it.address == addr }?.threadId ?: id
            rows.add(
                Row(
                    id = id,
                    threadId = existingThreadId,
                    address = addr,
                    body = values?.getAsString(Telephony.Sms.BODY).orEmpty(),
                    date = values?.getAsLong(Telephony.Sms.DATE) ?: 0L,
                    type = values?.getAsInteger(Telephony.Sms.TYPE) ?: Telephony.Sms.MESSAGE_TYPE_INBOX,
                ),
            )
            return ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, id)
        }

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

        override fun getType(uri: Uri): String = "vnd.android.cursor.dir/sms"
    }

    @Suppress("LongParameterList")
    private fun buildOrchestrator(
        treeUri: String,
        passphrase: CharArray,
        safStorage: SafBackupStorage,
        providerGateway: FakeTelephonyProviderGateway,
        attachmentCrypto: TinkStreamingAttachmentCrypto,
        dispatcherProvider: RoundTripTestDispatcherProvider,
        logger: PrivacySafeLogger,
        externalPreferencesContributors: Set<BackupExternalPreferencesContributor>,
    ): BackupOrchestrator {
        val payloadProvider =
            DeviceBackupPayloadProvider(
                context = application,
                databaseProvider = Provider { database },
                dispatcherProvider = dispatcherProvider,
                providerGateway = providerGateway,
                attachmentCrypto = attachmentCrypto,
                externalPreferencesContributors = externalPreferencesContributors,
            )
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val credentialStore =
            KeystoreBackupCredentialStore(
                noBackupDir = tempFolder.newFolder("creds_${UUID.randomUUID()}"),
                wrappingKeyProvider = { wrappingKey },
            )
        val configRepo =
            SharedPrefsBackupConfigRepository(
                context = application,
                credentialStore = credentialStore,
                payloadProvider = payloadProvider,
            )
        configRepo.updatePassphraseChars(passphrase.copyOf())
        configRepo.updateSafFolderConfig(
            SafFolderConfig(treeUri, "N39Prefs", SafProviderType.LOCAL_STORAGE, hasPersistedReadWritePermission = true),
        )
        return BackupOrchestrator(
            configRepository = configRepo,
            safStorage = safStorage,
            driveSyncClient = DriveSyncClientFactory.create(logger),
            logger = logger,
            dispatcherProvider = dispatcherProvider,
            argon2Config = fastArgon2,
        )
    }
}
