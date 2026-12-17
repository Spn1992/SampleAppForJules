package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.security.DatabaseKeyFailureReason
import com.mysmsapp.privatesms.core.security.DatabaseKeyProvider
import com.mysmsapp.privatesms.core.security.DatabaseKeyResult
import com.mysmsapp.privatesms.core.security.DatabaseMasterKeyPolicy
import com.mysmsapp.privatesms.core.security.SecretMemory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import javax.crypto.AEADBadTagException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SqlCipherRekeyAndRecoveryTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun sqlCipherHexKeyFormatter_formatsValid64HexLiteralAndRejectsInvalidLength() {
        val rawKey = ByteArray(32) { it.toByte() }
        val literal = SqlCipherHexKeyFormatter.formatRawHexLiteral(rawKey)
        assertTrue(literal.startsWith("x'"))
        assertTrue(literal.endsWith("'"))
        assertEquals(67, literal.length)
        assertTrue(literal.substring(2, 66).all { it in '0'..'9' || it in 'a'..'f' })

        val pragmaSql = SqlCipherHexKeyFormatter.buildRekeyPragmaSql(rawKey)
        assertEquals("PRAGMA rekey = \"$literal\"", pragmaSql)

        var threw = false
        try {
            SqlCipherHexKeyFormatter.formatRawHexLiteral(ByteArray(16))
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun rekeyCoordinator_executesPragmaRekeyPromotesStagingAndCleansUp() =
        runBlocking {
            val keyProvider = FakeStageableDatabaseKeyProvider()
            val originalKey = keyProvider.getOrCreateDatabaseKey()
            var executedSql: String? = null
            var stagingExistedDuringPragma = false

            val coordinator =
                SqlCipherRekeyCoordinator(
                    keyProvider = keyProvider,
                    rekeyExecutor =
                        SqlCipherRekeyExecutor { sql ->
                            executedSql = sql
                            stagingExistedDuringPragma = keyProvider.hasStagedDatabaseKey()
                        },
                )

            val result = coordinator.rekeyDatabase()
            assertTrue(result is SqlCipherRekeyResult.Success)
            assertTrue("Staging envelope must exist before PRAGMA rekey runs", stagingExistedDuringPragma)
            assertTrue(executedSql!!.startsWith("PRAGMA rekey = \"x'"))
            assertFalse("Staging envelope must be cleaned up after promotion", keyProvider.hasStagedDatabaseKey())

            val newActiveKey = keyProvider.getOrCreateDatabaseKey()
            assertNotEquals(originalKey.toList(), newActiveKey.toList())
            assertEquals(
                SqlCipherHexKeyFormatter.buildRekeyPragmaSql(newActiveKey),
                executedSql,
            )
        }

    @Test
    fun rekeyCoordinator_rollsBackStagingOnPragmaRekeyFailure() =
        runBlocking {
            val keyProvider = FakeStageableDatabaseKeyProvider()
            val originalKey = keyProvider.getOrCreateDatabaseKey()

            val coordinator =
                SqlCipherRekeyCoordinator(
                    keyProvider = keyProvider,
                    rekeyExecutor =
                        SqlCipherRekeyExecutor {
                            throw IllegalStateException("Simulated SQLCipher PRAGMA rekey I/O failure")
                        },
                )

            val result = coordinator.rekeyDatabase()
            assertTrue(result is SqlCipherRekeyResult.Failed)
            result as SqlCipherRekeyResult.Failed
            assertFalse(result.stagingPreservedForRecovery)
            assertFalse(keyProvider.hasStagedDatabaseKey())
            assertArrayEquals(originalKey, keyProvider.getOrCreateDatabaseKey())
        }

    @Test
    fun rekeyCoordinator_preservesStagingOnPromoteFailureAndRecoversOnNextStartup() =
        runBlocking {
            val keyProvider = FakeStageableDatabaseKeyProvider()
            val originalKey = keyProvider.getOrCreateDatabaseKey()
            keyProvider.failPromote = true
            var activeDbKeyInSqlCipher = originalKey

            val coordinator =
                SqlCipherRekeyCoordinator(
                    keyProvider = keyProvider,
                    rekeyExecutor =
                        SqlCipherRekeyExecutor {
                            // Simulate SQLCipher DB file now encrypted with the staged key
                            val staged = keyProvider.readStagedDatabaseKey() as DatabaseKeyResult.Success
                            activeDbKeyInSqlCipher = staged.keyBytes.copyOf()
                        },
                )

            // Mid-rekey crash simulation: PRAGMA rekey succeeded, promote failed
            val failed = coordinator.rekeyDatabase() as SqlCipherRekeyResult.Failed
            assertTrue(failed.stagingPreservedForRecovery)
            assertTrue(keyProvider.hasStagedDatabaseKey())
            assertArrayEquals(originalKey, keyProvider.getOrCreateDatabaseKey())

            // Next startup: recover orphaned staging envelope -> detects staged key opens DB and promotes it
            keyProvider.failPromote = false
            val recovery =
                coordinator.recoverOrphanedStagingEnvelopeIfNeeded { candidateKey ->
                    SecretMemory.constantTimeEquals(candidateKey, activeDbKeyInSqlCipher)
                }
            assertTrue(recovery is StagingRecoveryResult.PromotedStagedKey)
            assertFalse(keyProvider.hasStagedDatabaseKey())
            assertArrayEquals(activeDbKeyInSqlCipher, keyProvider.getOrCreateDatabaseKey())
        }

    @Test
    fun rekeyCoordinator_startupRecoveryDiscardsStaleStagingWhenActiveKeyOpensDb() {
        val keyProvider = FakeStageableDatabaseKeyProvider()
        val activeKey = keyProvider.getOrCreateDatabaseKey()
        val staleKey = DatabaseMasterKeyPolicy.generateRandomDatabaseKey()
        assertTrue(keyProvider.stageDatabaseKeyForRekey(staleKey) is DatabaseKeyResult.Success)
        assertTrue(keyProvider.hasStagedDatabaseKey())

        val coordinator =
            SqlCipherRekeyCoordinator(
                keyProvider = keyProvider,
                rekeyExecutor = SqlCipherRekeyExecutor {},
            )

        val recovery =
            coordinator.recoverOrphanedStagingEnvelopeIfNeeded { candidate ->
                SecretMemory.constantTimeEquals(candidate, activeKey)
            }
        assertEquals(StagingRecoveryResult.DiscardedStaleStaging, recovery)
        assertFalse(keyProvider.hasStagedDatabaseKey())
        assertArrayEquals(activeKey, keyProvider.getOrCreateDatabaseKey())
    }

    @Test
    fun privateSmsDatabase_unwrapFailureDoesNotCrashAndPreservesExistingDbFile() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbFile = context.getDatabasePath(DatabaseMigrations.DATABASE_NAME)
        dbFile.parentFile?.mkdirs()
        val sentinelEncryptedBytes = "simulated-encrypted-sqlcipher-db-header".encodeToByteArray()
        dbFile.writeBytes(sentinelEncryptedBytes)

        val failingKeyProvider =
            FakeStageableDatabaseKeyProvider().apply {
                forcedUnwrapFailure =
                    DatabaseKeyResult.Failure(
                        reason = DatabaseKeyFailureReason.AEAD_TAG_MISMATCH,
                        wrappingKeyVersion = 1,
                        wrappingKeyAlias = DatabaseMasterKeyPolicy.DEFAULT_KEYSTORE_ALIAS,
                        message = "Simulated OEM Keystore reset (AEADBadTagException)",
                        cause = AEADBadTagException("Tag mismatch"),
                    )
            }
        val recoveryController =
            DefaultDatabaseRecoveryController(
                databaseFileProvider = { dbFile },
                keyProvider = failingKeyProvider,
                logger = PrivacySafeLogger(),
                clockMillis = { 1_700_000_000_000L },
            )

        var encryptedBuilderCalled = false
        val db =
            DatabaseModule.openOrRecoverPrivateSmsDatabase(
                context = context,
                keyProvider = failingKeyProvider,
                recoveryController = recoveryController,
                encryptedDatabaseBuilder = {
                    encryptedBuilderCalled = true
                    PrivateSmsDatabase.buildInMemoryForTest(context)
                },
                fallbackInMemoryBuilder = { PrivateSmsDatabase.buildInMemoryForTest(context) },
            )

        try {
            assertFalse("Encrypted builder must not be called when key unwrap fails", encryptedBuilderCalled)
            assertTrue(recoveryController.isInRecoveryMode)

            val state = recoveryController.recoveryState.value
            assertTrue(state is DatabaseKeyRecoveryState.KeyUnwrapFailed)
            state as DatabaseKeyRecoveryState.KeyUnwrapFailed
            assertEquals(DatabaseKeyFailureReason.AEAD_TAG_MISMATCH, state.reason)
            assertTrue(state.existingDatabasePreserved)
            assertEquals(dbFile.absolutePath, state.preservedDatabasePath)

            // Guardrail: existing encrypted DB file MUST remain untouched on disk
            assertTrue(dbFile.exists())
            assertArrayEquals(sentinelEncryptedBytes, dbFile.readBytes())

            // Rekey coordinator refuses rekey while in recovery mode
            val rekeyCoordinator =
                SqlCipherRekeyCoordinator(
                    keyProvider = failingKeyProvider,
                    rekeyExecutor = SqlCipherRekeyExecutor {},
                    recoveryController = recoveryController,
                )
            assertTrue(rekeyCoordinator.rekeyDatabaseBlocking() is SqlCipherRekeyResult.Failed)
        } finally {
            db.close()
            dbFile.delete()
        }
    }

    @Test
    fun recoveryController_explicitResetRemovesCorruptedDbSidecarsAndProvisionsFreshKey() =
        runBlocking {
            val dbDir = tempFolder.newFolder("databases")
            val dbFile = File(dbDir, DatabaseMigrations.DATABASE_NAME).apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val walFile = File("${dbFile.absolutePath}-wal").apply { writeBytes(byteArrayOf(4, 5)) }
            val shmFile = File("${dbFile.absolutePath}-shm").apply { writeBytes(byteArrayOf(6, 7)) }

            val keyProvider =
                FakeStageableDatabaseKeyProvider().apply {
                    forcedUnwrapFailure =
                        DatabaseKeyResult.Failure(
                            reason = DatabaseKeyFailureReason.KEYSTORE_KEY_MISSING,
                            wrappingKeyVersion = 1,
                            wrappingKeyAlias = DatabaseMasterKeyPolicy.DEFAULT_KEYSTORE_ALIAS,
                            message = "Keystore alias missing",
                        )
                }
            val controller =
                DefaultDatabaseRecoveryController(
                    databaseFileProvider = { dbFile },
                    keyProvider = keyProvider,
                    logger = PrivacySafeLogger(),
                    clockMillis = { 1_750_000_000_000L },
                )
            controller.recordKeyUnwrapFailure(
                reason = DatabaseKeyFailureReason.KEYSTORE_KEY_MISSING,
                existingDatabasePreserved = true,
                preservedDatabasePath = dbFile.absolutePath,
                message = "Keystore alias missing",
            )
            assertTrue(controller.isInRecoveryMode)

            val resetResult = controller.resetCorruptedAppDatabase()
            assertTrue(resetResult is DatabaseResetResult.Success)
            resetResult as DatabaseResetResult.Success
            assertFalse(dbFile.exists())
            assertFalse(walFile.exists())
            assertFalse(shmFile.exists())
            assertEquals(3, resetResult.removedDatabaseFiles.size)

            val state = controller.recoveryState.value
            assertTrue(state is DatabaseKeyRecoveryState.ResetCompleted)
            state as DatabaseKeyRecoveryState.ResetCompleted
            assertEquals(1_750_000_000_000L, state.resetAtEpochMillis)
            assertFalse(controller.isInRecoveryMode)

            // Subsequent key unwrap succeeds with fresh key
            assertTrue(keyProvider.tryGetOrCreateDatabaseKey() is DatabaseKeyResult.Success)
        }

    private class FakeStageableDatabaseKeyProvider : DatabaseKeyProvider {
        override val policy: DatabaseMasterKeyPolicy = DatabaseMasterKeyPolicy()
        private var activeKey: ByteArray = DatabaseMasterKeyPolicy.generateRandomDatabaseKey()
        private var stagedKey: ByteArray? = null
        private var wrappingKeyVersion: Int = 1
        var failPromote: Boolean = false
        var forcedUnwrapFailure: DatabaseKeyResult.Failure? = null

        override fun getOrCreateDatabaseKey(): ByteArray =
            when (val result = tryGetOrCreateDatabaseKey()) {
                is DatabaseKeyResult.Success -> result.keyBytes
                is DatabaseKeyResult.Failure -> throw result.cause ?: IllegalStateException(result.message)
            }

        override fun tryGetOrCreateDatabaseKey(): DatabaseKeyResult {
            forcedUnwrapFailure?.let { return it }
            return DatabaseKeyResult.Success(
                keyBytes = activeKey.copyOf(),
                wrappingKeyVersion = wrappingKeyVersion,
                wrappingKeyAlias = DatabaseMasterKeyPolicy.wrappingKeyAliasForVersion(wrappingKeyVersion),
            )
        }

        override fun stageDatabaseKeyForRekey(newRawKey: ByteArray): DatabaseKeyResult {
            stagedKey = newRawKey.copyOf()
            return DatabaseKeyResult.Success(
                keyBytes = newRawKey.copyOf(),
                wrappingKeyVersion = wrappingKeyVersion,
                wrappingKeyAlias = DatabaseMasterKeyPolicy.wrappingKeyAliasForVersion(wrappingKeyVersion),
            )
        }

        override fun promoteStagedDatabaseKey(expectedRawKey: ByteArray): DatabaseKeyResult {
            if (failPromote) {
                return DatabaseKeyResult.Failure(
                    reason = DatabaseKeyFailureReason.IO_ERROR,
                    wrappingKeyVersion = wrappingKeyVersion,
                    wrappingKeyAlias = DatabaseMasterKeyPolicy.wrappingKeyAliasForVersion(wrappingKeyVersion),
                    message = "Injected staging promotion failure",
                )
            }
            val currentStaged =
                stagedKey
                    ?: return DatabaseKeyResult.Failure(
                        reason = DatabaseKeyFailureReason.ENVELOPE_CORRUPTED,
                        wrappingKeyVersion = wrappingKeyVersion,
                        wrappingKeyAlias = null,
                        message = "No staged key",
                    )
            activeKey = currentStaged.copyOf()
            stagedKey = null
            return DatabaseKeyResult.Success(
                keyBytes = activeKey.copyOf(),
                wrappingKeyVersion = wrappingKeyVersion,
                wrappingKeyAlias = DatabaseMasterKeyPolicy.wrappingKeyAliasForVersion(wrappingKeyVersion),
            )
        }

        override fun readStagedDatabaseKey(): DatabaseKeyResult? =
            stagedKey?.let {
                DatabaseKeyResult.Success(
                    keyBytes = it.copyOf(),
                    wrappingKeyVersion = wrappingKeyVersion,
                    wrappingKeyAlias = DatabaseMasterKeyPolicy.wrappingKeyAliasForVersion(wrappingKeyVersion),
                )
            }

        override fun hasStagedDatabaseKey(): Boolean = stagedKey != null

        override fun discardStagedDatabaseKey(): Boolean {
            val hadStaged = stagedKey != null
            stagedKey = null
            return hadStaged
        }

        override fun resetCorruptedKeyEnvelope(): DatabaseKeyResult {
            forcedUnwrapFailure = null
            stagedKey = null
            wrappingKeyVersion += 1
            activeKey = DatabaseMasterKeyPolicy.generateRandomDatabaseKey()
            return DatabaseKeyResult.Success(
                keyBytes = activeKey.copyOf(),
                wrappingKeyVersion = wrappingKeyVersion,
                wrappingKeyAlias = DatabaseMasterKeyPolicy.wrappingKeyAliasForVersion(wrappingKeyVersion),
            )
        }
    }
}
