package com.mysmsapp.privatesms

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class PrivateSmsApplicationStartupSweepTest {
    private data class ExecutorThreadInfo(
        val isOffMainThread: Boolean,
        val isDaemon: Boolean,
        val threadName: String,
    )

    private class TrackingDirectoryFile(
        path: String,
        private val listedDirs: MutableList<String>,
        private val visitedEntries: AtomicInteger,
    ) : File(path) {
        override fun listFiles(): Array<File>? {
            listedDirs += name
            val children = super.listFiles() ?: return null
            visitedEntries.addAndGet(children.size)
            return children
                .map { child ->
                    if (child.isDirectory) {
                        TrackingDirectoryFile(child.absolutePath, listedDirs, visitedEntries)
                    } else {
                        child
                    }
                }.toTypedArray()
        }
    }

    private class CountingDirContext(
        base: Context,
        private val throwOnDirAccess: Boolean = false,
    ) : ContextWrapper(base) {
        val mainThreadCacheDirCalls = AtomicInteger(0)
        val mainThreadFilesDirCalls = AtomicInteger(0)
        val sweeperThreadCacheDirCalls = AtomicInteger(0)
        val sweeperThreadFilesDirCalls = AtomicInteger(0)

        override fun getCacheDir(): File {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                mainThreadCacheDirCalls.incrementAndGet()
            } else if (Thread.currentThread().name == SWEEPER_TEST_THREAD_NAME) {
                sweeperThreadCacheDirCalls.incrementAndGet()
            }
            check(!throwOnDirAccess) { "Credential-encrypted storage locked" }
            return super.getCacheDir()
        }

        override fun getFilesDir(): File {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                mainThreadFilesDirCalls.incrementAndGet()
            } else if (Thread.currentThread().name == SWEEPER_TEST_THREAD_NAME) {
                sweeperThreadFilesDirCalls.incrementAndGet()
            }
            check(!throwOnDirAccess) { "Credential-encrypted storage locked" }
            return super.getFilesDir()
        }
    }

    private class CountingAppWidgetContext(
        base: Context,
    ) : ContextWrapper(base) {
        val mainThreadAppWidgetServiceCalls = AtomicInteger(0)
        val backgroundThreadAppWidgetServiceCalls = AtomicInteger(0)
        val backgroundLatch = AtomicReference(CountDownLatch(3))

        override fun getSystemService(name: String): Any? {
            if (name == Context.APPWIDGET_SERVICE) {
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    mainThreadAppWidgetServiceCalls.incrementAndGet()
                } else {
                    backgroundThreadAppWidgetServiceCalls.incrementAndGet()
                    backgroundLatch.get().countDown()
                }
            }
            return super.getSystemService(name)
        }
    }

    @Test
    fun `onCreate sweeps legacy verified-restore and ciphertext-cache tmp files off the main thread`() {
        val app = ApplicationProvider.getApplicationContext<PrivateSmsApplication>()
        val originalExecutor = app.startupCleanupExecutor
        val initialSweepBarrier = FutureTask {}
        originalExecutor.execute(initialSweepBarrier)
        initialSweepBarrier.get(30, TimeUnit.SECONDS)

        val cacheLegacyRestore = File(app.cacheDir, "verified-restore-1234.tmp").apply { writeText("stale plaintext") }
        val viewerDir = File(app.cacheDir, "archive_viewer").apply { mkdirs() }
        val staleViewerDb = File(viewerDir, "backup-viewer-stale.db").apply { writeText("stale db") }
        val staleViewerWal = File(app.cacheDir, "backup-viewer-stray.db-wal").apply { writeText("stale wal") }
        val nestedDir = File(app.filesDir, "backup_staging").apply { mkdirs() }
        val nestedCipherCache = File(nestedDir, "ciphertext-cache-5678.tmp").apply { writeText("stale ciphertext") }
        val keepUserFile = File(app.filesDir, "keep-me.psmsbak").apply { writeText("valid snapshot") }

        val submittedTasks = mutableListOf<Runnable>()
        try {
            app.startupCleanupExecutor = Executor { runnable -> submittedTasks += runnable }

            app.onCreate()

            assertEquals("onCreate must submit exactly one startup cleanup task", 1, submittedTasks.size)
            assertTrue("Legacy verified-restore-*.tmp must not be deleted on the main thread", cacheLegacyRestore.exists())
            assertTrue("Stale archive_viewer DB must not be deleted on the main thread", staleViewerDb.exists())
            assertTrue("Stale archive_viewer directory must not be deleted on the main thread", viewerDir.exists())
            assertTrue("Stale backup-viewer-* file must not be deleted on the main thread", staleViewerWal.exists())
            assertTrue("Legacy ciphertext-cache-*.tmp must not be deleted on the main thread", nestedCipherCache.exists())
            assertTrue("Unrelated .psmsbak files must still exist before cleanup", keepUserFile.exists())

            submittedTasks.single().run()

            assertFalse("Legacy verified-restore-*.tmp must be deleted", cacheLegacyRestore.exists())
            assertFalse("Stale archive_viewer DB must be deleted", staleViewerDb.exists())
            assertFalse("Stale archive_viewer directory must be deleted", viewerDir.exists())
            assertFalse("Stale backup-viewer-* file must be deleted", staleViewerWal.exists())
            assertFalse("Legacy ciphertext-cache-*.tmp must be deleted", nestedCipherCache.exists())
            assertTrue("Unrelated .psmsbak files must not be deleted", keepUserFile.exists())
        } finally {
            app.startupCleanupExecutor = originalExecutor
            keepUserFile.delete()
        }
    }

    @Test
    fun `default startupCleanupExecutor runs tasks on daemon sweeper thread off the main thread`() {
        val app = ApplicationProvider.getApplicationContext<PrivateSmsApplication>()
        val probe =
            FutureTask {
                val thread = Thread.currentThread()
                ExecutorThreadInfo(
                    isOffMainThread = Looper.myLooper() != Looper.getMainLooper(),
                    isDaemon = thread.isDaemon,
                    threadName = thread.name,
                )
            }

        app.startupCleanupExecutor.execute(probe)

        val threadInfo = probe.get(30, TimeUnit.SECONDS)
        assertTrue("Default startupCleanupExecutor must run off the main thread", threadInfo.isOffMainThread)
        assertTrue("Default startupCleanupExecutor must use a daemon thread", threadInfo.isDaemon)
        assertEquals(
            "Default startupCleanupExecutor must use the dedicated sweeper thread name",
            "privatesms-legacy-temp-sweeper",
            threadInfo.threadName,
        )
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.S_V2])
    fun `onCreate registers user unlocked receiver on pre-API 33 SDK`() {
        val app = ApplicationProvider.getApplicationContext<PrivateSmsApplication>()
        Shadows
            .shadowOf(app)
            .grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")

        app.onCreate()

        val hasUserUnlockedReceiver =
            Shadows
                .shadowOf(app)
                .registeredReceivers
                .any { it.intentFilter.hasAction(Intent.ACTION_USER_UNLOCKED) }
        assertTrue("ACTION_USER_UNLOCKED receiver must be registered on API 32", hasUserUnlockedReceiver)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
    fun `onCreate registers user unlocked receiver on API 33+ SDK`() {
        val app = ApplicationProvider.getApplicationContext<PrivateSmsApplication>()
        val hasUserUnlockedReceiver =
            Shadows
                .shadowOf(app)
                .registeredReceivers
                .any { it.intentFilter.hasAction(Intent.ACTION_USER_UNLOCKED) }
        assertTrue("ACTION_USER_UNLOCKED receiver must be registered on API 34", hasUserUnlockedReceiver)
    }

    @Test
    fun `sweepLegacyBackupTempFiles cleans bounded staging and viewer dirs while skipping media dirs`() {
        val root = Files.createTempDirectory("startup-sweep-bounded").toFile()
        try {
            val topRestore = createFixtureFile(root, "verified-restore-top.tmp")
            val topViewerWal = createFixtureFile(root, "backup-viewer-top.db-wal")
            val keepSnapshot = createFixtureFile(root, "keep-snapshot.psmsbak")
            val archiveViewerDb = createFixtureFile(root, "archive_viewer/backup-viewer-1.db")
            val restoreTmp = createFixtureFile(root, "restore_staging/verified-restore-1.tmp")
            val backupTmp = createFixtureFile(root, "backup_staging/ciphertext-cache-1.tmp")
            val viewerStagingTmp = createFixtureFile(root, "viewer_staging_1001/ciphertext-cache-2.tmp")
            val emptyViewerStagingDir = File(root, "viewer_staging_empty").also { it.mkdirs() }
            val viewerUnrelated = createFixtureFile(root, "viewer_staging_keep/keep.txt")
            val unrelatedMediaFiles =
                UNRELATED_MEDIA_DIRS.map { dirName ->
                    createFixtureFile(root, "$dirName/ciphertext-cache-decoy.tmp")
                }

            val deleted = PrivateSmsApplication.sweepLegacyBackupTempFiles(listOf(root))

            assertEquals("Only the 6 matching temp files in bounded locations should be deleted", 6, deleted)
            val expectedDeleted =
                listOf(
                    topRestore,
                    topViewerWal,
                    archiveViewerDb,
                    File(root, "archive_viewer"),
                    restoreTmp,
                    backupTmp,
                    viewerStagingTmp,
                    File(root, "viewer_staging_1001"),
                    emptyViewerStagingDir,
                )
            expectedDeleted.forEach { entry ->
                assertFalse("Expected ${entry.name} to be deleted", entry.exists())
            }
            val expectedPreserved =
                listOf(File(root, "viewer_staging_keep"), viewerUnrelated, keepSnapshot) + unrelatedMediaFiles
            expectedPreserved.forEach { entry ->
                assertTrue("Expected ${entry.name} to be preserved", entry.exists())
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `sweepLegacyBackupTempFiles never descends into unrelated subdirectories under filesDir`() {
        val root = Files.createTempDirectory("startup-sweep-no-descend").toFile()
        val unrelatedDirs =
            listOf(
                "vault_attachments",
                "scheduled_mms_attachments",
                "draft_mms_attachments",
                "passbook_receipts",
                "attachment_temp",
            )
        try {
            unrelatedDirs.forEach { dirName ->
                val dir = File(root, dirName).apply { mkdirs() }
                File(dir, "media-item.tink").writeText("encrypted-media")
            }
            val restoreDir = File(root, "restore_staging").apply { mkdirs() }
            File(restoreDir, "verified-restore-9.tmp").writeText("stale")
            val listedDirs = mutableListOf<String>()
            val visitedEntries = AtomicInteger(0)
            val trackedRoot = TrackingDirectoryFile(root.absolutePath, listedDirs, visitedEntries)

            val deleted = PrivateSmsApplication.sweepLegacyBackupTempFiles(listOf(trackedRoot))

            assertEquals(1, deleted)
            assertTrue("Root directory must be scanned", root.name in listedDirs)
            assertTrue("restore_staging must be scanned", "restore_staging" in listedDirs)
            unrelatedDirs.forEach { dirName ->
                assertFalse("Must never call listFiles() on unrelated dir $dirName", dirName in listedDirs)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `onCreate and userUnlockedReceiver defer cacheDir and filesDir lookup to executor`() {
        val app = ApplicationProvider.getApplicationContext<PrivateSmsApplication>()
        val originalExecutor = app.startupCleanupExecutor
        val originalBase = app.baseContext
        val countingContext = CountingDirContext(originalBase)
        val submittedTasks = mutableListOf<Runnable>()
        val baseField = ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }
        try {
            baseField.set(app, countingContext)
            app.startupCleanupExecutor = Executor { runnable -> submittedTasks += runnable }

            app.onCreate()

            assertEquals("onCreate must submit one cleanup task", 1, submittedTasks.size)
            assertEquals("cacheDir must not be accessed on main thread", 0, countingContext.mainThreadCacheDirCalls.get())
            assertEquals("filesDir must not be accessed on main thread", 0, countingContext.mainThreadFilesDirCalls.get())

            runOnWorkerThread(submittedTasks.removeAt(0))
            assertEquals("cacheDir must be resolved in executor runnable", 1, countingContext.sweeperThreadCacheDirCalls.get())
            assertEquals("filesDir must be resolved in executor runnable", 1, countingContext.sweeperThreadFilesDirCalls.get())

            val receiverField = PrivateSmsApplication::class.java.getDeclaredField("userUnlockedReceiver").apply { isAccessible = true }
            val receiver = receiverField.get(app) as android.content.BroadcastReceiver
            receiver.onReceive(app, Intent(Intent.ACTION_USER_UNLOCKED))

            assertEquals("ACTION_USER_UNLOCKED must submit one cleanup task", 1, submittedTasks.size)
            assertEquals("cacheDir must not be accessed synchronously in onReceive", 0, countingContext.mainThreadCacheDirCalls.get())
            assertEquals("filesDir must not be accessed synchronously in onReceive", 0, countingContext.mainThreadFilesDirCalls.get())

            runOnWorkerThread(submittedTasks.removeAt(0))
            assertEquals("cacheDir must be resolved in unlock runnable", 2, countingContext.sweeperThreadCacheDirCalls.get())
            assertEquals("filesDir must be resolved in unlock runnable", 2, countingContext.sweeperThreadFilesDirCalls.get())

            val lockedContext = CountingDirContext(originalBase, throwOnDirAccess = true)
            baseField.set(app, lockedContext)
            app.onCreate()
            assertEquals(1, submittedTasks.size)
            runOnWorkerThread(submittedTasks.removeAt(0))
            assertEquals(0, lockedContext.mainThreadCacheDirCalls.get())
            assertEquals(1, lockedContext.sweeperThreadCacheDirCalls.get())
        } finally {
            baseField.set(app, originalBase)
            app.startupCleanupExecutor = originalExecutor
        }
    }

    @Test
    fun `onCreate and userUnlockedReceiver sync active widgets off the main thread`() {
        val app = ApplicationProvider.getApplicationContext<PrivateSmsApplication>()
        val originalBase = app.baseContext
        val countingContext = CountingAppWidgetContext(originalBase)
        val baseField = ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }
        try {
            baseField.set(app, countingContext)

            app.onCreate()

            assertEquals(
                "onCreate must not query AppWidgetManager on the main thread",
                0,
                countingContext.mainThreadAppWidgetServiceCalls.get(),
            )
            assertTrue(
                "onCreate must query AppWidgetManager asynchronously on a background thread",
                countingContext.backgroundLatch.get().await(10, TimeUnit.SECONDS),
            )
            assertEquals(
                "onCreate must still have zero main-thread AppWidgetManager lookups after background sync",
                0,
                countingContext.mainThreadAppWidgetServiceCalls.get(),
            )

            val unlockLatch = CountDownLatch(3)
            countingContext.backgroundLatch.set(unlockLatch)
            val receiverField = PrivateSmsApplication::class.java.getDeclaredField("userUnlockedReceiver").apply { isAccessible = true }
            val receiver = receiverField.get(app) as android.content.BroadcastReceiver
            receiver.onReceive(app, Intent(Intent.ACTION_USER_UNLOCKED))

            assertEquals(
                "ACTION_USER_UNLOCKED must not query AppWidgetManager on the main thread",
                0,
                countingContext.mainThreadAppWidgetServiceCalls.get(),
            )
            assertTrue(
                "ACTION_USER_UNLOCKED must query AppWidgetManager asynchronously on a background thread",
                unlockLatch.await(10, TimeUnit.SECONDS),
            )
            assertEquals(
                "ACTION_USER_UNLOCKED must still have zero main-thread AppWidgetManager lookups after background sync",
                0,
                countingContext.mainThreadAppWidgetServiceCalls.get(),
            )
        } finally {
            baseField.set(app, originalBase)
        }
    }

    @Test
    fun `sweepLegacyBackupTempFiles stays bounded and fast with 5000 unrelated media files`() {
        val root = Files.createTempDirectory("startup-sweep-5k-media").toFile()
        try {
            val vaultDir = File(root, "vault_attachments").apply { mkdirs() }
            val passbookDir = File(root, "passbook_receipts").apply { mkdirs() }
            repeat(2_500) { idx ->
                File(vaultDir, "att-$idx.tink").createNewFile()
                File(passbookDir, "receipt-$idx.pdf").createNewFile()
            }
            val restoreDir = File(root, "restore_staging").apply { mkdirs() }
            val restoreTmp = File(restoreDir, "verified-restore-bench.tmp").apply { writeText("stale") }
            val viewerDir = File(root, "viewer_staging_bench").apply { mkdirs() }
            val viewerTmp = File(viewerDir, "ciphertext-cache-bench.tmp").apply { writeText("stale") }

            val listedDirs = mutableListOf<String>()
            val visitedEntries = AtomicInteger(0)
            val trackedRoot = TrackingDirectoryFile(root.absolutePath, listedDirs, visitedEntries)

            val startNs = System.nanoTime()
            val deleted = PrivateSmsApplication.sweepLegacyBackupTempFiles(listOf(trackedRoot))
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)

            assertEquals(2, deleted)
            assertFalse(restoreTmp.exists())
            assertFalse(viewerTmp.exists())
            assertFalse(viewerDir.exists())
            assertFalse("vault_attachments must not be walked", "vault_attachments" in listedDirs)
            assertFalse("passbook_receipts must not be walked", "passbook_receipts" in listedDirs)
            assertTrue(
                "Bounded sweep must visit only top-level + staging entries, visited=${visitedEntries.get()}",
                visitedEntries.get() <= 20,
            )
            assertTrue("Bounded sweep should stay fast (elapsed=${elapsedMs}ms)", elapsedMs < 2_000L)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `onCreate sweeps orphaned sidecar blob staging files off the main thread`() {
        val app = ApplicationProvider.getApplicationContext<PrivateSmsApplication>()
        val originalExecutor = app.startupCleanupExecutor
        val initialSweepBarrier = FutureTask {}
        originalExecutor.execute(initialSweepBarrier)
        initialSweepBarrier.get(30, TimeUnit.SECONDS)

        val prefix = SidecarBlobCipher.STAGE_TEMP_FILE_PREFIX
        val suffix = SidecarBlobCipher.STAGE_TEMP_FILE_SUFFIX
        val cacheStage = File(app.cacheDir, "${prefix}cache$suffix").apply { writeText("orphaned cache") }
        val filesStage = File(app.filesDir, "${prefix}files$suffix").apply { writeText("orphaned files") }
        val backupStagingDir = File(app.filesDir, "backup_staging").apply { mkdirs() }
        val backupStage = File(backupStagingDir, "${prefix}backup$suffix").apply { writeText("orphaned backup") }
        val keepTink = File(app.cacheDir, "unrelated-blob.tink").apply { writeText("keep tink") }
        val keepPrefixOnly = File(app.filesDir, "${prefix}not-tink.tmp").apply { writeText("keep tmp") }
        val keepSuffixOnly = File(backupStagingDir, "unrelated$suffix").apply { writeText("keep suffix") }

        val submittedTasks = mutableListOf<Runnable>()
        try {
            app.startupCleanupExecutor = Executor { runnable -> submittedTasks += runnable }

            app.onCreate()

            assertEquals("onCreate must submit exactly one startup cleanup task", 1, submittedTasks.size)
            assertTrue("cacheDir stage file must not be deleted on the main thread", cacheStage.exists())
            assertTrue("filesDir stage file must not be deleted on the main thread", filesStage.exists())
            assertTrue("backup_staging stage file must not be deleted on the main thread", backupStage.exists())

            submittedTasks.single().run()

            assertFalse("cacheDir sidecar staging file must be deleted", cacheStage.exists())
            assertFalse("filesDir sidecar staging file must be deleted", filesStage.exists())
            assertFalse("backup_staging sidecar staging file must be deleted", backupStage.exists())
            assertTrue("Unrelated .tink file must be preserved", keepTink.exists())
            assertTrue("Prefix-only .tmp file must be preserved", keepPrefixOnly.exists())
            assertTrue("Suffix-only .tink.tmp file must be preserved", keepSuffixOnly.exists())
        } finally {
            app.startupCleanupExecutor = originalExecutor
            cacheStage.delete()
            filesStage.delete()
            backupStage.delete()
            keepTink.delete()
            keepPrefixOnly.delete()
            keepSuffixOnly.delete()
        }
    }

    @Test
    fun `sweepLegacyBackupTempFiles deletes orphaned sidecar staging files and skips media dirs`() {
        val root = Files.createTempDirectory("startup-sweep-sidecar-stage").toFile()
        val prefix = SidecarBlobCipher.STAGE_TEMP_FILE_PREFIX
        val suffix = SidecarBlobCipher.STAGE_TEMP_FILE_SUFFIX
        try {
            val topStage = createFixtureFile(root, "${prefix}top$suffix")
            val backupStage = createFixtureFile(root, "backup_staging/${prefix}nested$suffix")
            val keepUnrelatedTink = createFixtureFile(root, "media-item.tink")
            val keepWrongSuffix = createFixtureFile(root, "${prefix}wrong-ext.tmp")
            val keepNoTmp = createFixtureFile(root, "${prefix}no-tmp.tink")
            val keepWrongPrefix = createFixtureFile(root, "backup_staging/other$suffix")
            val vaultDecoy = createFixtureFile(root, "vault_attachments/${prefix}decoy$suffix")
            val passbookDecoy = createFixtureFile(root, "passbook_receipts/${prefix}decoy$suffix")

            val listedDirs = mutableListOf<String>()
            val visitedEntries = AtomicInteger(0)
            val trackedRoot = TrackingDirectoryFile(root.absolutePath, listedDirs, visitedEntries)

            val deleted = PrivateSmsApplication.sweepLegacyBackupTempFiles(listOf(trackedRoot))

            assertEquals("Only the 2 orphaned sidecar staging files should be deleted", 2, deleted)
            assertFalse("Top-level sidecar staging file must be deleted", topStage.exists())
            assertFalse("backup_staging sidecar staging file must be deleted", backupStage.exists())
            listOf(
                keepUnrelatedTink,
                keepWrongSuffix,
                keepNoTmp,
                keepWrongPrefix,
                vaultDecoy,
                passbookDecoy,
            ).forEach { preserved ->
                assertTrue("Expected ${preserved.name} to be preserved", preserved.exists())
            }
            assertFalse("vault_attachments must not be walked", "vault_attachments" in listedDirs)
            assertFalse("passbook_receipts must not be walked", "passbook_receipts" in listedDirs)
        } finally {
            root.deleteRecursively()
        }
    }

    private companion object {
        private val UNRELATED_MEDIA_DIRS =
            listOf(
                "vault_attachments",
                "scheduled_mms_attachments",
                "draft_mms_attachments",
                "passbook_receipts",
                "attachment_temp",
            )
    }
}

private const val SWEEPER_TEST_THREAD_NAME = "test-sweeper-worker"

private fun createFixtureFile(
    root: File,
    relativePath: String,
): File =
    File(root, relativePath).also { file ->
        file.parentFile?.mkdirs()
        file.writeText("fixture")
    }

private fun runOnWorkerThread(runnable: Runnable) {
    val future = FutureTask(runnable, Unit)
    Thread(future, SWEEPER_TEST_THREAD_NAME).start()
    future.get(10, TimeUnit.SECONDS)
}
