package com.mysmsapp.privatesms

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.DelegatingWorkerFactory
import androidx.work.testing.TestListenableWorkerBuilder
import com.mysmsapp.privatesms.core.telephony.TrashPurgeWorker
import com.mysmsapp.privatesms.feature.backup.worker.ScheduledBackupWorker
import com.mysmsapp.privatesms.pipeline.InboxIndexingWorker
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
    fun `PrivateSmsApplication implements Configuration Provider and creates ScheduledBackupWorker InboxIndexingWorker and TrashPurgeWorker`() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        assertTrue(
            "PrivateSmsApplication must implement Configuration.Provider",
            app is Configuration.Provider,
        )

        val provider = app as Configuration.Provider
        val config = provider.workManagerConfiguration
        assertTrue(
            "WorkManager Configuration must register a composite DelegatingWorkerFactory",
            config.workerFactory is DelegatingWorkerFactory,
        )

        val backupWorker = TestListenableWorkerBuilder<ScheduledBackupWorker>(app)
            .setWorkerFactory(config.workerFactory)
            .build()
        assertNotNull(backupWorker)
        assertTrue(backupWorker is ScheduledBackupWorker)

        val indexingWorker = TestListenableWorkerBuilder<InboxIndexingWorker>(app)
            .setWorkerFactory(config.workerFactory)
            .build()
        assertNotNull(indexingWorker)
        assertTrue(indexingWorker is InboxIndexingWorker)

        val trashPurgeWorker = TestListenableWorkerBuilder<TrashPurgeWorker>(app)
            .setWorkerFactory(config.workerFactory)
            .build()
        assertNotNull(trashPurgeWorker)
        assertTrue(trashPurgeWorker is TrashPurgeWorker)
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
