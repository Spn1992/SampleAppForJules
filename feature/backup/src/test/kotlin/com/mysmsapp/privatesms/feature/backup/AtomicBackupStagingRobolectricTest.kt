package com.mysmsapp.privatesms.feature.backup

import android.content.ContentProvider
import java.io.ByteArrayInputStream
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.RecoveryKey
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AtomicBackupStagingRobolectricTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val fastArgon2 = Argon2idConfig(
        memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
        iterations = 2,
        parallelism = 1,
    )

    private lateinit var providerRootDir: File

    @Before
    fun setUpProvider() {
        providerRootDir = tempFolder.newFolder("saf_content_provider_docs")
        NonTruncatingUnlessWtSafContentProvider.backingDirectory = providerRootDir
        NonTruncatingUnlessWtSafContentProvider.recordedWriteModes.clear()

        val providerInfo = ProviderInfo().apply {
            authority = NonTruncatingUnlessWtSafContentProvider.AUTHORITY
            exported = false
            grantUriPermissions = true
        }
        Robolectric.buildContentProvider(NonTruncatingUnlessWtSafContentProvider::class.java)
            .create(providerInfo)
    }

    @Test
    fun safDocumentBackupStore_withAndroidContextAndContentProvider_usesWtModeTruncatesAndStagesInNoBackupFilesDir() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val targetUri = Uri.parse("content://${NonTruncatingUnlessWtSafContentProvider.AUTHORITY}/sms-archive.psmsbak")
        val backingFile = File(providerRootDir, "sms-archive.psmsbak")
        val safStore = SafDocumentBackupStore(context = context, targetUri = targetUri)
        val engine = StreamingBackupEngine(allowCloudBackup = false)
        val recoveryKey = RecoveryKey.generate()

        // Step 1: Write a 3.5 MiB SAF backup.
        val initial35MiB = ByteArray(3 * 1024 * 1024 + 512 * 1024) { (it * 13 + 5).toByte() }
        val pass1 = "saf-overwrite-passphrase-1".toCharArray()
        val summary1 = engine.createAndVerifyBackup(
            plaintextArchiveSource = java.io.ByteArrayInputStream(initial35MiB),
            destinationStore = safStore,
            passphrase = pass1,
            recoveryKey = recoveryKey,
            argon2Config = fastArgon2,
        )
        assertTrue(pass1.all { it == '\u0000' })
        val firstLength = backingFile.length()
        assertTrue(firstLength > initial35MiB.size)

        // Step 2: Overwrite the same SAF URI with a smaller 2.2 MiB archive.
        val smaller22MiB = ByteArray(2 * 1024 * 1024 + 204_800) { (it * 29 + 3).toByte() }
        val pass2 = "saf-overwrite-passphrase-2".toCharArray()
        val summary2 = engine.createAndVerifyBackup(
            plaintextArchiveSource = java.io.ByteArrayInputStream(smaller22MiB),
            destinationStore = safStore,
            passphrase = pass2,
            recoveryKey = recoveryKey,
            argon2Config = fastArgon2,
        )
        assertTrue(pass2.all { it == '\u0000' })
        val secondLength = backingFile.length()

        assertTrue(
            "Expected 2.2 MiB overwrite ($secondLength B) to truncate 3.5 MiB SAF archive ($firstLength B)",
            secondLength < firstLength,
        )
        assertTrue(
            "Expected SafDocumentBackupStore to open SAF descriptors exclusively with mode 'wt'",
            NonTruncatingUnlessWtSafContentProvider.recordedWriteModes.isNotEmpty() &&
                NonTruncatingUnlessWtSafContentProvider.recordedWriteModes.all { it == "wt" },
        )
        assertEquals(smaller22MiB.size.toLong(), summary2.plaintextByteCount)
        assertTrue(summary1.plaintextSha256Hex != summary2.plaintextSha256Hex)

        // Verify no leftover .part-* staging or rollback files remain in noBackupFilesDir.
        val leftovers = context.noBackupFilesDir.listFiles()
            ?.filter { BackupStagingCleaner.isOrphanedStagingFileName(it.name) }
            .orEmpty()
        assertTrue("Expected zero leftover SAF staging files in noBackupFilesDir, found $leftovers", leftovers.isEmpty())

        // Step 3: Simulate source IOException during a subsequent overwrite and confirm the 2.2 MiB SAF backup stays intact.
        val failingSource = object : java.io.InputStream() {
            private var emitted = 0
            override fun read(): Int = throw IOException("Simulated MMS attachment read failure")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (emitted >= 512 * 1024) {
                    throw IOException("Simulated MMS attachment read failure after 512 KiB")
                }
                val chunk = minOf(len, 64 * 1024)
                for (i in 0 until chunk) b[off + i] = 0x42
                emitted += chunk
                return chunk
            }
        }
        val pass3 = "saf-failed-overwrite-pass".toCharArray()
        assertThrows(IOException::class.java) {
            engine.createAndVerifyBackup(
                plaintextArchiveSource = failingSource,
                destinationStore = safStore,
                passphrase = pass3,
                recoveryKey = recoveryKey,
                argon2Config = fastArgon2,
            )
        }
        assertTrue(pass3.all { it == '\u0000' })

        // Prior 2.2 MiB SAF archive must still verify and restore byte-for-byte!
        val restoreCred = BackupUnlockCredential.Passphrase("saf-overwrite-passphrase-2".toCharArray())
        val restored = engine.restoreBackup(
            sourceStore = safStore,
            credential = restoreCred,
            stagingDirectory = context.noBackupFilesDir,
        ) { stream, _ ->
            stream.readBytes()
        }
        assertTrue(restoreCred.chars.all { it == '\u0000' })
        assertArrayEquals(smaller22MiB, restored)
    }

    /**
     * Simulates real Android DocumentsProvider behavior where mode `"w"` opens an existing file
     * WITHOUT truncating (`MODE_WRITE_ONLY | MODE_CREATE`), whereas `"wt"` includes `MODE_TRUNCATE`.
     */
    class NonTruncatingUnlessWtSafContentProvider : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val name = uri.lastPathSegment ?: "backup.psmsbak"
            val target = File(backingDirectory, name)
            target.parentFile?.mkdirs()

            if (mode == "r") {
                return ParcelFileDescriptor.open(target, ParcelFileDescriptor.MODE_READ_ONLY)
            }

            recordedWriteModes += mode
            if (!target.exists()) {
                target.createNewFile()
            }
            val pfdMode = if ('t' in mode) {
                ParcelFileDescriptor.MODE_READ_WRITE or
                    ParcelFileDescriptor.MODE_CREATE or
                    ParcelFileDescriptor.MODE_TRUNCATE
            } else {
                ParcelFileDescriptor.MODE_READ_WRITE or
                    ParcelFileDescriptor.MODE_CREATE
            }
            return ParcelFileDescriptor.open(target, pfdMode)
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = null

        override fun getType(uri: Uri): String = "application/octet-stream"
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

        companion object {
            const val AUTHORITY = "com.mysmsapp.privatesms.test.safprovider"
            lateinit var backingDirectory: File
            val recordedWriteModes = mutableListOf<String>()
        }
    }
}
