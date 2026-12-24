package com.mysmsapp.privatesms

import android.content.Intent
import android.os.Build
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class PrivateSmsApplicationStartupSweepTest {
    @Test
    fun `onCreate sweeps legacy verified-restore and ciphertext-cache tmp files off the main thread`() {
        val app = ApplicationProvider.getApplicationContext<PrivateSmsApplication>()
        val cacheLegacyRestore = File(app.cacheDir, "verified-restore-1234.tmp").apply { writeText("stale plaintext") }
        val viewerDir = File(app.cacheDir, "archive_viewer").apply { mkdirs() }
        val staleViewerDb = File(viewerDir, "backup-viewer-stale.db").apply { writeText("stale db") }
        val staleViewerWal = File(app.cacheDir, "backup-viewer-stray.db-wal").apply { writeText("stale wal") }
        val nestedDir = File(app.filesDir, "backup_staging").apply { mkdirs() }
        val nestedCipherCache = File(nestedDir, "ciphertext-cache-5678.tmp").apply { writeText("stale ciphertext") }
        val keepUserFile = File(app.filesDir, "keep-me.psmsbak").apply { writeText("valid snapshot") }

        val latch = CountDownLatch(1)
        val ranOffMainThread = AtomicBoolean(false)
        app.startupCleanupExecutor =
            Executor { runnable ->
                Thread {
                    ranOffMainThread.set(Looper.myLooper() != Looper.getMainLooper())
                    runnable.run()
                    latch.countDown()
                }.start()
            }

        app.onCreate()

        assertTrue("Startup cleanup must complete promptly", latch.await(5, TimeUnit.SECONDS))
        assertTrue("Startup cleanup must run off the main thread", ranOffMainThread.get())
        assertFalse("Legacy verified-restore-*.tmp must be deleted", cacheLegacyRestore.exists())
        assertFalse("Stale archive_viewer DB must be deleted", staleViewerDb.exists())
        assertFalse("Stale archive_viewer directory must be deleted", viewerDir.exists())
        assertFalse("Stale backup-viewer-* file must be deleted", staleViewerWal.exists())
        assertFalse("Legacy ciphertext-cache-*.tmp must be deleted", nestedCipherCache.exists())
        assertTrue("Unrelated .psmsbak files must not be deleted", keepUserFile.exists())
        keepUserFile.delete()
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
