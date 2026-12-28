package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PreRegisteredContactsBackupRestoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var application: Application
    private lateinit var database: PrivateSmsDatabase
    private lateinit var contactsStore: VaultPreRegisteredContactsStore
    private lateinit var restoreStore: PersistentSmsRestoreStore

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        contactsStore = VaultPreRegisteredContactsStore(database.appMetadataDao())
        restoreStore =
            PersistentSmsRestoreStore(
                context = application,
                databaseProvider = Provider { database },
                smsRoleController = AlwaysDefaultSmsRoleController,
                logger = PrivacySafeLogger(),
                scheduleCoordinatorProvider = null,
                dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
                providerGateway = FakeTelephonyProviderGateway(),
                attachmentCrypto =
                    TinkStreamingAttachmentCrypto(
                        tempFolder.newFolder("vault_crypto"),
                        PassThroughMasterKeyWrapper(),
                    ),
                externalPreferencesContributors = emptySet(),
            )
    }

    @After
    fun tearDown() {
        if (database.isOpen) {
            database.close()
        }
    }

    @Test
    fun backupSettingsAllowlist_acceptsAndCanonicalizesPreRegisteredContacts() {
        val key = BackupSettingsAllowlist.VAULT_PRE_REGISTERED_CONTACTS_KEY
        assertEquals(VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS, key)
        assertTrue(key in BackupSettingsAllowlist.ALLOWED_KEYS)
        assertTrue(BackupSettingsAllowlist.isAllowedKey(key))

        val rawPayload =
            """
            [
              {"normalizedAddress":"09876543210","displayAddress":"098765 43210","displayName":"  Dr. Sharma  ","createdAtMillis":2000},
              {"normalizedAddress":"+91 98765-43210","displayAddress":"Duplicate","displayName":"Ignored Duplicate","createdAtMillis":9000},
              {"normalizedAddress":"Alice, Bob","displayAddress":"Group MMS","createdAtMillis":3000},
              {"normalizedAddress":"---","displayAddress":"Invalid","createdAtMillis":4000},
              "malformed-entry",
              {"normalizedAddress":"+1 (415) 555-0199","displayAddress":"+1 415-555-0199","createdAtMillis":5000}
            ]
            """.trimIndent()

        val normalized = BackupSettingsAllowlist.normalizeAllowedValue(key, rawPayload)
        assertNotNull(normalized)

        val parsed = VaultPreRegisteredContactsBackupCodec.parse(normalized)
        assertEquals(2, parsed.size)
        assertEquals("+14155550199", parsed[0].normalizedAddress)
        assertEquals(5000L, parsed[0].createdAtMillis)
        assertEquals("+919876543210", parsed[1].normalizedAddress)
        assertEquals("Dr. Sharma", parsed[1].displayName)
        assertEquals(2000L, parsed[1].createdAtMillis)

        assertNull(BackupSettingsAllowlist.normalizeAllowedValue(key, "not-json"))
        assertNull(BackupSettingsAllowlist.normalizeAllowedValue(key, "{}"))
        assertNull(BackupSettingsAllowlist.normalizeAllowedValue(key, "[]"))
        assertNull(
            BackupSettingsAllowlist.normalizeAllowedValue(
                key,
                """[{"normalizedAddress":"---"},{"normalizedAddress":"a,b"}]""",
            ),
        )
    }

    @Test
    fun restoreAppSettings_mergesRestoredPreRegisteredContactsWithoutOverwritingLocalRules() =
        runTest {
            assertTrue(
                contactsStore
                    .registerContact(
                        rawAddress = "+91 98765-43210",
                        displayName = "Local Name",
                        nowMillis = 1_000L,
                    ).isSuccess,
            )
            assertTrue(
                contactsStore
                    .registerContact(
                        rawAddress = "+91 90000-11111",
                        displayName = "Local Only",
                        nowMillis = 2_000L,
                    ).isSuccess,
            )

            val restoredPayload =
                """
                [
                  {"normalizedAddress":"09876543210","displayAddress":"09876543210","displayName":"Backup Overwrite Attempt","createdAtMillis":9000},
                  {"normalizedAddress":"+1 (415) 555-0199","displayAddress":"+1 415-555-0199","displayName":"Restored Advisor","createdAtMillis":5000},
                  {"normalizedAddress":"Group MMS","displayAddress":"Group MMS","createdAtMillis":6000},
                  12345
                ]
                """.trimIndent()

            val restoredCount =
                restoreStore.restoreAppSettings(
                    mapOf(BackupSettingsAllowlist.VAULT_PRE_REGISTERED_CONTACTS_KEY to restoredPayload),
                )
            assertEquals(1, restoredCount)

            val mergedContacts = contactsStore.getContacts()
            assertEquals(3, mergedContacts.size)
            val byAddr = mergedContacts.associateBy { it.normalizedAddress }
            assertEquals("Local Name", byAddr["+919876543210"]?.displayName)
            assertEquals(1_000L, byAddr["+919876543210"]?.createdAtMillis)
            assertEquals("Local Only", byAddr["+919000011111"]?.displayName)
            assertEquals("Restored Advisor", byAddr["+14155550199"]?.displayName)
            assertEquals(5_000L, byAddr["+14155550199"]?.createdAtMillis)
        }

    @Test
    fun restoreAppSettings_ignoresMalformedPreRegisteredPayloadWithoutOverwritingLocalContacts() =
        runTest {
            assertTrue(
                contactsStore
                    .registerContact(
                        rawAddress = "+919876543210",
                        displayName = "Existing Contact",
                        nowMillis = 3_000L,
                    ).isSuccess,
            )

            val restoredCount =
                restoreStore.restoreAppSettings(
                    mapOf(
                        BackupSettingsAllowlist.VAULT_PRE_REGISTERED_CONTACTS_KEY to "not-valid-json",
                        BackupSettingsAllowlist.RETENTION_KEEP_UNREAD_KEY to "true",
                    ),
                )
            assertEquals(1, restoredCount)

            val contacts = contactsStore.getContacts()
            assertEquals(1, contacts.size)
            assertEquals("+919876543210", contacts.single().normalizedAddress)
            assertEquals("Existing Contact", contacts.single().displayName)
            assertEquals(
                "true",
                database
                    .appMetadataDao()
                    .getByKey(BackupSettingsAllowlist.RETENTION_KEEP_UNREAD_KEY)
                    ?.metadataValue,
            )
        }

    @Test
    fun backupFilterAllowed_roundTripsStoredPreRegisteredContactsMetadata() =
        runTest {
            assertTrue(
                contactsStore
                    .registerContact(
                        rawAddress = "+91 98765-43210",
                        displayName = "Confidential Contact",
                        nowMillis = 4_000L,
                    ).isSuccess,
            )
            val storedEntity: AppMetadataEntity =
                requireNotNull(
                    database
                        .appMetadataDao()
                        .getByKey(VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS),
                )

            val exported =
                BackupSettingsAllowlist.filterAllowed(
                    mapOf(storedEntity.metadataKey to storedEntity.metadataValue),
                )
            assertTrue(BackupSettingsAllowlist.VAULT_PRE_REGISTERED_CONTACTS_KEY in exported)

            database.appMetadataDao().deleteByKey(VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS)
            assertTrue(contactsStore.getContacts().isEmpty())

            assertEquals(1, restoreStore.restoreAppSettings(exported))
            val restored = contactsStore.getContacts()
            assertEquals(1, restored.size)
            assertEquals("+919876543210", restored.single().normalizedAddress)
            assertEquals("Confidential Contact", restored.single().displayName)
        }
}
