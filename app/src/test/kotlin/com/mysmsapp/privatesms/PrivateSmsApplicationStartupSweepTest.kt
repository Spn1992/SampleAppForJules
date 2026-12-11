package com.mysmsapp.privatesms

import android.os.Build
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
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
        assertFalse("Legacy ciphertext-cache-*.tmp must be deleted", nestedCipherCache.exists())
        assertTrue("Unrelated .psmsbak files must not be deleted", keepUserFile.exists())
        keepUserFile.delete()
    }
}
