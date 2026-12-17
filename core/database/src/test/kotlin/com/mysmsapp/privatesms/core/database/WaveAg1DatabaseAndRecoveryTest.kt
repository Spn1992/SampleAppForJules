package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.security.DatabaseKeyFailureReason
import com.mysmsapp.privatesms.core.security.DatabaseKeyHealth
import com.mysmsapp.privatesms.core.security.DatabaseKeyProvider
import com.mysmsapp.privatesms.core.security.DatabaseKeyResult
import com.mysmsapp.privatesms.core.security.DatabaseMasterKeyPolicy
import com.mysmsapp.privatesms.core.security.WrappingKeyRotationResult
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveAg1DatabaseAndRecoveryTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    @Suppress("LongMethod")
    fun `VaultTrashDao sync key and display title projections paginate PROVIDER_BACKED rows only`() =
        runBlocking {
            val dao = db.vaultTrashDao()
            val ids =
                (1L..5L).map { idx ->
                    dao.insertMessageMeta(
                        sampleMeta(
                            providerId = idx,
                            storageState = MessageStorageState.PROVIDER_BACKED,
                            address = "+91980000000$idx",
                            displayTitle = "Contact $idx",
                            timestampMillis = 10_000L + idx * 1_000L,
                        ),
                    )
                }
            dao.insertMessageMeta(
                sampleMeta(
                    providerId = null,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    address = "+919800000099",
                    displayTitle = "No Provider Id",
                    timestampMillis = 20_000L,
                ),
            )
            dao.insertMessageMeta(
                sampleMeta(
                    providerId = 900L,
                    storageState = MessageStorageState.VAULT_OWNED,
                    address = "+919800000900",
                    displayTitle = "Vaulted",
                    timestampMillis = 21_000L,
                ),
            )
            dao.insertMessageMeta(
                sampleMeta(
                    providerId = 901L,
                    storageState = MessageStorageState.TRASH_OWNED,
                    address = "+919800000901",
                    displayTitle = "Trashed",
                    timestampMillis = 22_000L,
                ),
            )

            val syncKeys = mutableListOf<ProviderBackedSyncKeyProjection>()
            var cursor = 0L
            while (true) {
                val page = dao.getProviderBackedSyncKeysPage(afterMessageMetaId = cursor, limit = 2)
                if (page.isEmpty()) break
                syncKeys += page
                cursor = page.last().messageMetaId
            }
            assertEquals(listOf(1L, 2L, 3L, 4L, 5L), syncKeys.map { it.providerMessageId })
            assertEquals(ids, syncKeys.map { it.messageMetaId })

            val titles = mutableListOf<ProviderBackedDisplayTitleProjection>()
            cursor = 0L
            while (true) {
                val page = dao.getProviderBackedDisplayTitlesPage(afterMessageMetaId = cursor, limit = 2)
                if (page.isEmpty()) break
                titles += page
                cursor = page.last().messageMetaId
            }
            assertEquals(6, titles.size)
            assertTrue(titles.none { it.displayTitle == "Vaulted" || it.displayTitle == "Trashed" })
        }

    @Test
    fun `VaultTrashDao missing SIM metadata projection filters in SQL and targeted update patches row`() =
        runBlocking {
            val dao = db.vaultTrashDao()
            val missingBothId =
                dao.insertMessageMeta(
                    sampleMeta(providerId = 1L, subscriptionId = null, simSlot = null),
                )
            val missingSlotId =
                dao.insertMessageMeta(
                    sampleMeta(providerId = 2L, subscriptionId = 11, simSlot = null),
                )
            val completeId =
                dao.insertMessageMeta(
                    sampleMeta(providerId = 3L, subscriptionId = 11, simSlot = 1),
                )
            dao.insertMessageMeta(
                sampleMeta(
                    providerId = 4L,
                    storageState = MessageStorageState.VAULT_OWNED,
                    subscriptionId = null,
                    simSlot = null,
                ),
            )

            val missingPage = dao.getProviderBackedMissingSimMetadataPage(afterMessageMetaId = 0L, limit = 10)
            assertEquals(listOf(missingBothId, missingSlotId), missingPage.map { it.messageMetaId })
            assertTrue(missingPage.none { it.messageMetaId == completeId })

            val updated =
                dao.updateProviderBackedSimMetadata(
                    messageMetaId = missingBothId,
                    subscriptionId = 22,
                    simSlot = 2,
                    updatedAtMillis = 99_999L,
                )
            assertEquals(1, updated)
            val remaining = dao.getProviderBackedMissingSimMetadataPage(afterMessageMetaId = 0L, limit = 10)
            assertEquals(listOf(missingSlotId), remaining.map { it.messageMetaId })
            val patched = dao.getMessageMetaById(missingBothId)!!
            assertEquals(22, patched.subscriptionId)
            assertEquals(2, patched.simSlot)
        }

    @Test
    fun `PassbookDao observeRecentQuarantineCandidates bounds rows in descending timestamp order`() =
        runBlocking {
            val passbookDao = db.passbookDao()
            passbookDao.upsertSmsMessages(
                (1..10).map { idx ->
                    SmsMessageMetaEntity(
                        smsId = "sms-$idx",
                        senderAddress = "+9198000000$idx",
                        previewBody = "Body $idx",
                        timestampEpochMillis = 1_000L * idx,
                        simSlot = 1,
                        category = if (idx % 2 == 0) "SPAM" else "PERSONAL",
                        createdAt = 1_000L * idx,
                        updatedAt = 1_000L * idx,
                    )
                },
            )

            val recent = passbookDao.observeRecentQuarantineCandidates(limit = 3).first()
            assertEquals(listOf("sms-10", "sms-9", "sms-8"), recent.map { it.smsId })
            assertEquals("SPAM", recent.first().category)
        }

    @Test
    fun `BoundedMessageQueryDao withBody queries push unread, images, contact, amount, and link filters`() =
        runBlocking {
            val dao = db.vaultTrashDao()
            val bounded = db.boundedMessageQueryDao()
            val longBody =
                "Dear customer, your monthly account statement for the billing cycle has been generated and verified. " +
                    "Total due is Rs. 4,599.50 payable at https://pay.example.in/bill/9988."
            val preview = longBody.take(120)
            assertFalse(preview.contains("4,599"))
            assertFalse(preview.contains("https://"))

            val id =
                dao.insertMessageMeta(
                    sampleMeta(
                        providerId = 50L,
                        address = "VM-HDFCBK-S",
                        displayTitle = "HDFC Bank",
                        isRead = false,
                        previewSummary = preview,
                        mmsPhotoCount = 1,
                    ),
                )
            dao.upsertFtsEntry(
                MessageSearchFtsEntity(
                    rowId = id,
                    senderAddress = "VM-HDFCBK-S",
                    displayTitle = "HDFC Bank",
                    searchableBody = longBody,
                ),
            )

            val filtered =
                bounded.queryProviderBackedFilteredWithBodyPage(
                    unreadOnly = true,
                    imagesOnly = true,
                    contactFilterPattern = "%hdfc%",
                    amountOnly = true,
                    linksOnly = true,
                    limit = 10,
                )
            assertEquals(listOf(id), filtered.map { it.meta.messageMetaId })
            assertEquals(longBody, filtered.single().searchableBody)

            val fts =
                bounded.searchProviderBackedFtsWithBodyPage(
                    ftsQuery = "statement*",
                    unreadOnly = true,
                    amountOnly = true,
                    linksOnly = true,
                    limit = 10,
                )
            assertEquals(listOf(id), fts.map { it.meta.messageMetaId })
            assertEquals(longBody, fts.single().searchableBody)
        }

    @Test
    fun `SqlCipherRekeyCoordinator exposes UI-ready key health, wrapping rotation, and maintenanceState`() =
        runBlocking {
            val dbFile = File(tempFolder.root, "privatesms_encrypted.db").apply { writeText("cipher") }
            val keyProvider = FakeMaintenanceKeyProvider()
            val recoveryController =
                DefaultDatabaseRecoveryController(
                    databaseFileProvider = { dbFile },
                    keyProvider = keyProvider,
                    logger = PrivacySafeLogger(),
                    clockMillis = { 1_765_500_000_000L },
                )
            val coordinator =
                SqlCipherRekeyCoordinator(
                    keyProvider = keyProvider,
                    rekeyExecutor = SqlCipherRekeyExecutor {},
                    recoveryController = recoveryController,
                )

            assertEquals(DatabaseKeyMaintenanceState.Idle, coordinator.maintenanceState.value)
            val health = coordinator.inspectKeyHealth() as DatabaseKeyHealth.Healthy
            assertEquals(1, health.wrappingKeyVersion)

            val rotation = coordinator.rotateWrappingKey() as WrappingKeyRotationResult.Rotated
            assertEquals(2, rotation.newVersion)
            assertEquals(
                DatabaseKeyMaintenanceState.WrappingKeyRotated(
                    previousVersion = 1,
                    newVersion = 2,
                    newAlias = "privatesms_sqlcipher_wrapping_key_v2",
                    previousAliasRetired = true,
                ),
                coordinator.maintenanceState.value,
            )

            val rekey = coordinator.rekeyDatabase() as SqlCipherRekeyResult.Success
            assertEquals(2, rekey.wrappingKeyVersion)
            assertEquals(
                DatabaseKeyMaintenanceState.DatabaseRekeyed(
                    wrappingKeyVersion = 2,
                    wrappingKeyAlias = "privatesms_sqlcipher_wrapping_key_v2",
                ),
                coordinator.maintenanceState.value,
            )

            // Recovery mode blocks wrapping key rotation and sets Failed maintenanceState
            recoveryController.recordKeyUnwrapFailure(
                reason = DatabaseKeyFailureReason.AEAD_TAG_MISMATCH,
                existingDatabasePreserved = true,
                preservedDatabasePath = dbFile.absolutePath,
                message = "Tag mismatch",
            )
            val blockedRotation = coordinator.rotateWrappingKey() as WrappingKeyRotationResult.Failed
            assertTrue(blockedRotation.message.contains("recovery mode"))
            assertTrue(coordinator.maintenanceState.value is DatabaseKeyMaintenanceState.Failed)

            // Reset sets requiresAppRestart and resets isResetInProgress to false on completion
            assertFalse(recoveryController.isResetInProgress.value)
            val resetResult = recoveryController.resetCorruptedAppDatabase()
            assertTrue(resetResult is DatabaseResetResult.Success)
            assertFalse(recoveryController.isResetInProgress.value)
            val resetState = recoveryController.recoveryState.value as DatabaseKeyRecoveryState.ResetCompleted
            assertTrue(resetState.requiresAppRestart)
            assertNull((coordinator.maintenanceState.value as? DatabaseKeyMaintenanceState.DatabaseRekeyed))
        }

    @Suppress("LongParameterList")
    private fun sampleMeta(
        providerId: Long?,
        storageState: MessageStorageState = MessageStorageState.PROVIDER_BACKED,
        address: String = "+919800000001",
        displayTitle: String = "Sender",
        timestampMillis: Long = 10_000L,
        isRead: Boolean = true,
        previewSummary: String = "Preview",
        mmsPhotoCount: Int = 0,
        subscriptionId: Int? = 11,
        simSlot: Int? = 1,
    ): MessageMetaEntity =
        MessageMetaEntity(
            threadId = providerId ?: 1L,
            address = address,
            protocol = MessageProtocol.SMS,
            providerMessageId = providerId,
            storageState = storageState,
            timestampMillis = timestampMillis,
            isRead = isRead,
            displayTitle = displayTitle,
            previewSummary = previewSummary,
            mmsPhotoCount = mmsPhotoCount,
            subscriptionId = subscriptionId,
            simSlot = simSlot,
            createdAtMillis = timestampMillis,
            updatedAtMillis = timestampMillis,
        )

    private class FakeMaintenanceKeyProvider : DatabaseKeyProvider {
        override val policy: DatabaseMasterKeyPolicy = DatabaseMasterKeyPolicy()
        private var version = 1
        private var key = ByteArray(DatabaseMasterKeyPolicy.RAW_DB_KEY_BYTES) { 0x11 }
        private var staged: ByteArray? = null

        override fun getOrCreateDatabaseKey(): ByteArray = key.copyOf()

        override fun inspectKeyHealth(): DatabaseKeyHealth =
            DatabaseKeyHealth.Healthy(
                wrappingKeyVersion = version,
                wrappingKeyAlias = DatabaseMasterKeyPolicy.wrappingKeyAliasForVersion(version),
                hasOrphanedStagingEnvelope = staged != null,
            )

        override fun rotateWrappingKey(): WrappingKeyRotationResult {
            val prev = version
            version += 1
            return WrappingKeyRotationResult.Rotated(
                previousVersion = prev,
                newVersion = version,
                newAlias = DatabaseMasterKeyPolicy.wrappingKeyAliasForVersion(version),
                previousAliasRetired = true,
            )
        }

        override fun stageDatabaseKeyForRekey(newRawKey: ByteArray): DatabaseKeyResult {
            staged = newRawKey.copyOf()
            return DatabaseKeyResult.Success(
                keyBytes = newRawKey.copyOf(),
                wrappingKeyVersion = version,
                wrappingKeyAlias = DatabaseMasterKeyPolicy.wrappingKeyAliasForVersion(version),
            )
        }

        override fun promoteStagedDatabaseKey(expectedRawKey: ByteArray): DatabaseKeyResult {
            key = expectedRawKey.copyOf()
            staged = null
            return DatabaseKeyResult.Success(
                keyBytes = expectedRawKey.copyOf(),
                wrappingKeyVersion = version,
                wrappingKeyAlias = DatabaseMasterKeyPolicy.wrappingKeyAliasForVersion(version),
            )
        }

        override fun resetCorruptedKeyEnvelope(): DatabaseKeyResult {
            version += 1
            key = ByteArray(DatabaseMasterKeyPolicy.RAW_DB_KEY_BYTES) { 0x22 }
            staged = null
            return DatabaseKeyResult.Success(
                keyBytes = key.copyOf(),
                wrappingKeyVersion = version,
                wrappingKeyAlias = DatabaseMasterKeyPolicy.wrappingKeyAliasForVersion(version),
            )
        }
    }
}
