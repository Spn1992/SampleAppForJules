package com.mysmsapp.privatesms

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import com.mysmsapp.privatesms.feature.backup.worker.BackupWorkerFactory
import com.mysmsapp.privatesms.feature.backup.worker.ScheduledBackupWorker
import java.io.File
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WorkManagerWiringTest {

    @Test
    fun `PrivateSmsApplication implements Configuration Provider and creates ScheduledBackupWorker via BackupWorkerFactory`() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        assertTrue(
            "PrivateSmsApplication must implement Configuration.Provider",
            app is Configuration.Provider,
        )

        val provider = app as Configuration.Provider
        val config = provider.workManagerConfiguration
        assertTrue(
            "WorkManager Configuration must register BackupWorkerFactory",
            config.workerFactory is BackupWorkerFactory,
        )

        val worker = TestListenableWorkerBuilder<ScheduledBackupWorker>(app)
            .setWorkerFactory(config.workerFactory)
            .build()
        assertNotNull(worker)
        assertTrue(worker is ScheduledBackupWorker)
    }

    @Test
    fun `AndroidManifest disables default WorkManagerInitializer with tools node remove`() {
        val repoRoot = generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .firstOrNull { File(it, "settings.gradle.kts").exists() }
            ?: error("Could not locate repository root")

        val manifestText = File(repoRoot, "app/src/main/AndroidManifest.xml").readText()
        assertTrue(manifestText.contains("androidx.startup.InitializationProvider"))
        assertTrue(manifestText.contains("androidx.work.WorkManagerInitializer"))
        assertTrue(manifestText.contains("tools:node=\"remove\""))
    }
}
