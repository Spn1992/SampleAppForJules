package com.mysmsapp.privatesms

import android.content.Intent
import android.os.Build
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class PrivateSmsApplicationStartupSweepTest {
    private data class ExecutorThreadInfo(
        val isOffMainThread: Boolean,
        val isDaemon: Boolean,
        val threadName: String,
    )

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
}
