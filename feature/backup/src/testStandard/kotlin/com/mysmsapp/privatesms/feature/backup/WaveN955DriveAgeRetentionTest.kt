package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupRetentionMode
import com.mysmsapp.privatesms.core.model.BackupRetentionPolicy
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.drive.DriveArchiveUploadRequest
import com.mysmsapp.privatesms.feature.backup.drive.DriveRemoteArchive
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.drive.OkHttpGoogleDriveSyncClient
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.util.UUID

class WaveN955DriveAgeRetentionTest {
    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    private fun buildEncryptedArchive(): ByteArray {
        val out = ByteArrayOutputStream()
        val store = SafDocumentBackupStore(outputOpener = { out }, inputOpener = { ByteArrayInputStream(out.toByteArray()) })
        val backupId = UUID.randomUUID()
        StreamingBackupEngine(allowCloudBackup = true).createAndVerifyBackup(
            destinationStore = store,
            passphrase = "drive-age-passphrase".toCharArray(),
            recoveryKey = RecoveryKey.generate(),
            argon2Config = fastArgon2,
            backupId = backupId,
            createdAtEpochMillis = 1_764_920_000_000L,
        ) { plaintextOut ->
            val writer = BackupArchiveNdjsonCodec.openWriter(plaintextOut)
            writer.writeRecord(NdjsonArchiveRecord.Header(backupId = backupId.toString(), createdAtEpochMs = 1_764_920_000_000L))
            writer.writeRecord(
                NdjsonArchiveRecord.Sms(
                    SmsMessageRecord(address = "+1", timestampEpochMs = 1_764_920_000_000L, body = "Hi"),
                ),
            )
            writer.flush()
        }
        return out.toByteArray()
    }

    @Test
    fun uploadEncryptedArchiveStream_prunesRemoteArchivesOlderThanMaxAgeDays_andKeepsNewest() =
        runBlocking {
            val server = MockWebServer()
            server.start()
            try {
                val nowEpochMs = Instant.parse("2026-12-28T00:00:00Z").toEpochMilli()
                val encryptedArchive = buildEncryptedArchive()

                // 1. Folder lookup
                server.enqueue(
                    MockResponse().setResponseCode(200).setBody("""{"files": [{"id": "folder_1", "name": "PrivateSMS Backups"}]}"""),
                )
                // 2. Resumable upload init + upload
                server.enqueue(MockResponse().setResponseCode(200).addHeader("Location", server.url("/upload/1").toString()))
                server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id": "new_1", "name": "sms-backup-new.psmsbak"}"""))
                // 3. List archives for rotation: 1 fresh (2d old), 1 stale (45d old), 1 stale (90d old)
                server.enqueue(
                    MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "files": [
                            {"id": "new_1", "name": "sms-backup-new.psmsbak", "createdTime": "2026-12-26T00:00:00Z"},
                            {"id": "old_45d", "name": "sms-backup-45d.psmsbak", "createdTime": "2026-11-13T00:00:00Z"},
                            {"id": "old_90d", "name": "sms-backup-90d.psmsbak", "createdTime": "2026-09-29T00:00:00Z"}
                          ]
                        }
                        """.trimIndent(),
                    ),
                )
                // 4. Delete responses for 2 stale archives
                server.enqueue(MockResponse().setResponseCode(204))
                server.enqueue(MockResponse().setResponseCode(204))

                val client =
                    OkHttpGoogleDriveSyncClient(
                        logger = PrivacySafeLogger(),
                        baseApiUrl = server.url("").toString().trimEnd('/'),
                        httpClient = OkHttpClient(),
                    )
                val outcome =
                    client.uploadEncryptedArchiveStream(
                        DriveArchiveUploadRequest(
                            accessToken = "ya29.test",
                            scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                            fileName = "sms-backup-new.psmsbak",
                            archiveSizeBytes = encryptedArchive.size.toLong(),
                            openArchiveStream = { ByteArrayInputStream(encryptedArchive) },
                            retentionPolicy = BackupRetentionPolicy(mode = BackupRetentionMode.DAYS, maxAgeDays = 30),
                            nowEpochMs = nowEpochMs,
                        ),
                    )

                assertTrue(outcome is DriveUploadOutcome.Success)
                assertEquals(2, (outcome as DriveUploadOutcome.Success).rotatedOutCount)
            } finally {
                server.shutdown()
            }
        }

    @Test
    fun selectRemoteArchivesForDeletion_neverDeletesSingleNewestArchive_evenWhenAllExceedMaxAgeDays() {
        val dayMs = BackupRetentionPolicy.MILLIS_PER_DAY
        val nowEpochMs = 200L * dayMs
        val client =
            OkHttpGoogleDriveSyncClient(
                logger = PrivacySafeLogger(),
                baseApiUrl = "https://example.invalid",
                httpClient = OkHttpClient(),
            )
        val policy = BackupRetentionPolicy(mode = BackupRetentionMode.DAYS, maxAgeDays = 7)
        val allExpired =
            listOf(
                DriveRemoteArchive(fileId = "newest_expired", name = "a.psmsbak", createdTimeEpochMs = nowEpochMs - 20L * dayMs),
                DriveRemoteArchive(fileId = "older_expired", name = "b.psmsbak", createdTimeEpochMs = nowEpochMs - 40L * dayMs),
                DriveRemoteArchive(fileId = "unknown_age", name = "c.psmsbak", createdTimeEpochMs = null),
            )

        val toDelete = client.selectRemoteArchivesForDeletion(allExpired, policy, nowEpochMs)
        assertEquals(listOf("older_expired"), toDelete.map { it.fileId })
    }
}
