package com.mysmsapp.privatesms

import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.BackupHiltEntryPoint
import com.mysmsapp.privatesms.feature.backup.CloudBackupDisabledException
import com.mysmsapp.privatesms.feature.backup.GoogleDriveAppDataBackupStore
import dagger.hilt.android.EntryPointAccessors
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class PrivateSmsApplicationStartupAndHiltTest {

    @Test
    fun `PrivateSmsApplication onCreate sweeps orphaned verified-restore and part files on background dispatcher`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<PrivateSmsApplication>()
        // Wait for initial Robolectric boot sweep before seeding test artifacts.
        app.startupSweepJob?.join()

        val noBackupDir = app.noBackupFilesDir.apply { mkdirs() }
        val orphanedLegacyPlainTmp = File(noBackupDir, "verified-restore-legacy-111.tmp").apply {
            writeText("legacy-orphaned-staging-content")
        }
        val orphanedEncryptedTmp = File(noBackupDir, "verified-restore-ephemeral-222.enc.tmp").apply {
            writeBytes(ByteArray(4096) { 0x5A })
        }
        val orphanedPartFile = File(noBackupDir, "sms-archive.psmsbak.part-333").apply {
            writeBytes(ByteArray(2048) { 0x3C })
        }
        val nestedDir = File(app.filesDir, "backups").apply { mkdirs() }
        val nestedOrphanedPart = File(nestedDir, "daily.psmsbak.part-444").apply {
            writeBytes(ByteArray(1024) { 0x1F })
        }

        // Legitimate permanent files that MUST NOT be deleted by startup cleanup.
        val legitimateBackup = File(noBackupDir, "keep-verified.psmsbak").apply {
            writeText("intact-encrypted-psmsbak")
        }
        val legitimateMasterKey = File(noBackupDir, "sqlcipher_master_key.enc").apply {
            writeText("wrapped-keystore-master-key")
        }

        try {
            app.onCreate()
            val sweepJob = app.startupSweepJob
            assertNotNull("Expected PrivateSmsApplication.onCreate() to launch async startup sweep job", sweepJob)
            sweepJob!!.join()

            assertEquals(
                "Startup sweep must execute asynchronously off the Android main thread",
                false,
                app.lastSweepRanOnMainThread,
            )

            assertFalse("verified-restore-*.tmp must be deleted on startup", orphanedLegacyPlainTmp.exists())
            assertFalse("verified-restore-*.enc.tmp must be deleted on startup", orphanedEncryptedTmp.exists())
            assertFalse("*.part-* in noBackupFilesDir must be deleted on startup", orphanedPartFile.exists())
            assertFalse("*.part-* in filesDir must be deleted on startup", nestedOrphanedPart.exists())

            assertTrue("Legitimate .psmsbak archive must remain untouched", legitimateBackup.exists())
            assertTrue("Legitimate sqlcipher_master_key.enc must remain untouched", legitimateMasterKey.exists())
        } finally {
            legitimateBackup.delete()
            legitimateMasterKey.delete()
            orphanedLegacyPlainTmp.delete()
            orphanedEncryptedTmp.delete()
            orphanedPartFile.delete()
            nestedOrphanedPart.delete()
        }
    }

    @Test
    fun `Hilt SingletonComponent provides active Singleton bindings across standard and offline flavors`() {
        val app = ApplicationProvider.getApplicationContext<PrivateSmsApplication>()
        val entryPoint = EntryPointAccessors.fromApplication(app, BackupHiltEntryPoint::class.java)

        val kdf1 = entryPoint.backupKeyDerivation()
        val kdf2 = entryPoint.backupKeyDerivation()
        assertNotNull(kdf1)
        assertSame("BackupKeyDerivation must be bound as @Singleton", kdf1, kdf2)

        val env1 = entryPoint.dualSlotEnvelopeManager()
        val env2 = entryPoint.dualSlotEnvelopeManager()
        assertNotNull(env1)
        assertSame("DualSlotEnvelopeManager must be bound as @Singleton", env1, env2)

        val engine1 = entryPoint.streamingBackupEngine()
        val engine2 = entryPoint.streamingBackupEngine()
        assertNotNull(engine1)
        assertSame("StreamingBackupEngine must be bound as @Singleton", engine1, engine2)

        val fp1 = entryPoint.restoreFingerprinter()
        val fp2 = entryPoint.restoreFingerprinter()
        assertNotNull(fp1)
        assertSame("RestoreFingerprinter must be bound as @Singleton", fp1, fp2)

        val dedup1 = entryPoint.restoreDeduplicator()
        val dedup2 = entryPoint.restoreDeduplicator()
        assertNotNull(dedup1)
        assertSame("RestoreDeduplicator must be bound as @Singleton", dedup1, dedup2)

        // Verify flavor-specific cloud policy binding on the Hilt-injected StreamingBackupEngine.
        val driveBytes = ByteArrayOutputStream()
        val driveStore = GoogleDriveAppDataBackupStore(
            uploadSinkOpener = {
                driveBytes.reset()
                driveBytes
            },
            downloadSourceOpener = { ByteArrayInputStream(driveBytes.toByteArray()) },
        )
        if (BuildConfig.OFFLINE_ONLY) {
            val pass = "offline-hilt-pass".toCharArray()
            assertThrows(CloudBackupDisabledException::class.java) {
                engine1.createAndVerifyBackup(
                    plaintextArchiveSource = ByteArrayInputStream("test".encodeToByteArray()),
                    destinationStore = driveStore,
                    passphrase = pass,
                    recoveryKey = RecoveryKey.generate(),
                )
            }
            assertTrue("Caller passphrase must be zeroized even on policy rejection", pass.all { it == '\u0000' })
        }
    }
}
