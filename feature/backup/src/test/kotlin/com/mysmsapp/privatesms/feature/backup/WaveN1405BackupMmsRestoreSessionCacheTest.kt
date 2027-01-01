package com.mysmsapp.privatesms.feature.backup

import android.content.Context
import android.content.Intent
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.MmsEnvelope
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.MmsPartEntry
import com.mysmsapp.privatesms.core.model.MmsPartRecord
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.core.telephony.InsertedProviderMessage
import com.mysmsapp.privatesms.core.telephony.MmsInsertSession
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.feature.backup.restore.PersistentMmsAndVaultRestoreHelper
import com.mysmsapp.privatesms.feature.backup.restore.SidecarBlobSource
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1405BackupMmsRestoreSessionCacheTest {
    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor { it.run() }
                .setTransactionExecutor { it.run() }
                .build()
    }

    @After
    fun tearDown() {
        if (database.isOpen) {
            database.close()
        }
    }

    @Test
    fun persistentMmsAndVaultRestoreHelper_reusesSingleMmsInsertSessionPerRestoreSession_andClosesOnEnd() =
        runBlocking {
            val sessionsOpened = AtomicInteger(0)
            val sessionsClosed = AtomicInteger(0)
            val sessionInserts = AtomicInteger(0)
            val directInserts = AtomicInteger(0)
            val gateway =
                object : FakeTelephonyProviderGateway() {
                    private fun insertViaSuper(
                        envelope: MmsEnvelope,
                        writeBinaryPart: (MmsPartEntry, OutputStream) -> Unit,
                    ): InsertedProviderMessage = super.insertMms(envelope, writeBinaryPart)

                    override fun insertMms(
                        envelope: MmsEnvelope,
                        writeBinaryPart: (MmsPartEntry, OutputStream) -> Unit,
                    ): InsertedProviderMessage {
                        directInserts.incrementAndGet()
                        return insertViaSuper(envelope, writeBinaryPart)
                    }

                    override fun openMmsInsertSession(): MmsInsertSession {
                        sessionsOpened.incrementAndGet()
                        return object : MmsInsertSession {
                            override fun insertMms(
                                envelope: MmsEnvelope,
                                writeBinaryPart: (MmsPartEntry, OutputStream) -> Unit,
                            ): InsertedProviderMessage {
                                sessionInserts.incrementAndGet()
                                return insertViaSuper(envelope, writeBinaryPart)
                            }

                            override fun close() {
                                sessionsClosed.incrementAndGet()
                            }
                        }
                    }
                }

            val helper =
                PersistentMmsAndVaultRestoreHelper(
                    databaseProvider = Provider { database },
                    providerGateway = gateway,
                    attachmentCrypto = null,
                    smsRoleController = DefaultRoleHeldController,
                    logger = PrivacySafeLogger(),
                )

            // 1. Inside a restore session: 3 MMS records share 1 MmsInsertSession
            helper.beginSession()
            repeat(3) { idx ->
                val res =
                    helper.insertRestoredMms(
                        record = sampleMmsRecord(idx),
                        blobTable = emptyMap(),
                        blobSource = null,
                    )
                assertTrue(res.inserted)
            }
            assertEquals(1, sessionsOpened.get())
            assertEquals(3, sessionInserts.get())
            assertEquals(0, directInserts.get())
            assertEquals(0, sessionsClosed.get())

            // Ending session closes the MmsInsertSession
            helper.endSession()
            assertEquals(1, sessionsClosed.get())

            // 2. Outside a session: falls back to direct gateway.insertMms (no leaked session)
            val outsideRes =
                helper.insertRestoredMms(
                    record = sampleMmsRecord(99),
                    blobTable = emptyMap(),
                    blobSource = null,
                )
            assertTrue(outsideRes.inserted)
            assertEquals(1, sessionsOpened.get())
            assertEquals(1, directInserts.get())
        }

    @Test
    fun persistentMmsAndVaultRestoreHelper_closesPreOpenedStreamsOnSessionInsertSuccessAndFailure() =
        runBlocking {
            val plaintext = "mms-binary-payload-bytes".toByteArray()
            val fixture = createEncryptedBlobFixture(plaintext)

            // 1. Success path closes pre-opened stream
            val successHelper = createRestoreHelper(FakeTelephonyProviderGateway())
            successHelper.beginSession()
            try {
                val res =
                    successHelper.insertRestoredMms(
                        record = sampleBinaryMmsRecord(1, fixture.sha, plaintext.size.toLong()),
                        blobTable = fixture.blobTable,
                        blobSource = fixture.blobSource,
                    )
                assertTrue(res.inserted)
                assertEquals(1, res.attachmentsRestored)
            } finally {
                successHelper.endSession()
            }
            assertEquals(1, fixture.closedFlags.size)
            assertTrue("Pre-opened blob stream must be closed on success", fixture.closedFlags[0].get())

            // 2. Failure path closes pre-opened stream
            val failingGateway =
                object : FakeTelephonyProviderGateway() {
                    override fun openMmsInsertSession(): MmsInsertSession =
                        object : MmsInsertSession {
                            override fun insertMms(
                                envelope: MmsEnvelope,
                                writeBinaryPart: (MmsPartEntry, OutputStream) -> Unit,
                            ): InsertedProviderMessage = throw IOException("Simulated MMS session insert failure")
                        }
                }
            val failingHelper = createRestoreHelper(failingGateway)
            failingHelper.beginSession()
            try {
                failingHelper.insertRestoredMms(
                    record = sampleBinaryMmsRecord(2, fixture.sha, plaintext.size.toLong()),
                    blobTable = fixture.blobTable,
                    blobSource = fixture.blobSource,
                )
                fail("Expected IOException from failing session insertMms")
            } catch (e: IOException) {
                assertTrue(e.message.orEmpty().contains("Simulated MMS session insert failure"))
            } finally {
                failingHelper.endSession()
            }
            assertEquals(2, fixture.closedFlags.size)
            assertTrue("Pre-opened blob stream must be closed on failure", fixture.closedFlags[1].get())
        }

    private data class EncryptedBlobFixture(
        val sha: String,
        val blobTable: Map<String, SidecarBlobReference>,
        val blobSource: SidecarBlobSource,
        val closedFlags: MutableList<AtomicBoolean>,
    )

    private fun createRestoreHelper(gateway: FakeTelephonyProviderGateway): PersistentMmsAndVaultRestoreHelper =
        PersistentMmsAndVaultRestoreHelper(
            databaseProvider = Provider { database },
            providerGateway = gateway,
            attachmentCrypto = null,
            smsRoleController = DefaultRoleHeldController,
            logger = PrivacySafeLogger(),
        )

    private fun createEncryptedBlobFixture(plaintext: ByteArray): EncryptedBlobFixture {
        val expectedSha =
            MessageDigest
                .getInstance("SHA-256")
                .digest(plaintext)
                .joinToString("") { "%02x".format(it) }
        val backupId = UUID.randomUUID()
        val ciphertextOut = ByteArrayOutputStream()
        val encrypted =
            SidecarBlobCipher.encryptBlob(
                plaintextInput = ByteArrayInputStream(plaintext),
                ciphertextOutput = ciphertextOut,
                expectedSha256Hex = expectedSha,
                backupId = backupId,
            )
        val ciphertextBytes = ciphertextOut.toByteArray()
        val sha = encrypted.sha256Hex
        val blobRef =
            SidecarBlobReference(
                sha256Hex = sha,
                keyBase64 = encrypted.keyBase64,
                originBackupId = backupId.toString(),
                plaintextSizeBytes = plaintext.size.toLong(),
            )
        val closedFlags = mutableListOf<AtomicBoolean>()
        val blobSource =
            object : SidecarBlobSource {
                override fun blobExists(sha256Hex: String): Boolean = sha256Hex == sha

                override fun openBlobInputStream(sha256Hex: String): InputStream {
                    val closed = AtomicBoolean(false)
                    closedFlags += closed
                    return object : ByteArrayInputStream(ciphertextBytes) {
                        override fun close() {
                            closed.set(true)
                            super.close()
                        }
                    }
                }
            }
        return EncryptedBlobFixture(
            sha = sha,
            blobTable = mapOf(sha to blobRef),
            blobSource = blobSource,
            closedFlags = closedFlags,
        )
    }

    private fun sampleMmsRecord(index: Int): MmsMessageRecord =
        MmsMessageRecord(
            timestampEpochMs = 1_767_000_000_000L + index * 1000L,
            messageBox = Telephony.Mms.MESSAGE_BOX_INBOX,
            messageId = "wave-n1405-mms-$index",
            subject = "Restored MMS $index",
            addresses =
                listOf(
                    MmsAddressRecord(type = 137, address = "+15551112222"),
                    MmsAddressRecord(type = 151, address = "+15559990000"),
                ),
            parts =
                listOf(
                    MmsPartRecord(
                        seq = 0,
                        contentType = "text/plain",
                        inlineText = "Body $index",
                    ),
                ),
        )

    private fun sampleBinaryMmsRecord(
        index: Int,
        sha256: String,
        byteSize: Long,
    ): MmsMessageRecord =
        sampleMmsRecord(index).copy(
            parts =
                listOf(
                    MmsPartRecord(
                        seq = 0,
                        contentType = "image/jpeg",
                        fileName = "photo_$index.jpg",
                        blobSha256 = sha256,
                        byteSize = byteSize,
                    ),
                ),
        )

    private object DefaultRoleHeldController : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = true

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent("test.ROLE")

        override fun createAppInfoSettingsIntent(): Intent = Intent("test.SETTINGS")
    }
}
