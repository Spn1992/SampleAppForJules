package com.mysmsapp.privatesms

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.startup.InitializationProvider
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.DelegatingWorkerFactory
import com.mysmsapp.privatesms.feature.backup.worker.BackupWorkerFactory
import com.mysmsapp.privatesms.feature.backup.worker.ScheduledBackupWorker
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WorkManagerConfigurationAndManifestTest {

    @Test
    fun `PrivateSmsApplication implements Configuration Provider with BackupWorkerFactory and disables default WorkManagerInitializer`() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        assertTrue(
            "PrivateSmsApplication must implement androidx.work.Configuration.Provider",
            app is Configuration.Provider,
        )

        val provider = app as Configuration.Provider
        val config = provider.workManagerConfiguration
        val workerFactory = config.workerFactory
        assertTrue(
            "WorkManager Configuration must wire BackupWorkerFactory or a DelegatingWorkerFactory",
            workerFactory is BackupWorkerFactory || workerFactory is DelegatingWorkerFactory,
        )

        // Verify AndroidManifest removed default androidx.work.WorkManagerInitializer from InitializationProvider.
        val providerInfo = app.packageManager.getProviderInfo(
            ComponentName(app, InitializationProvider::class.java),
            PackageManager.GET_META_DATA,
        )
        val hasDefaultWorkManagerInitializer = providerInfo.metaData
            ?.containsKey("androidx.work.WorkManagerInitializer") == true
        assertFalse(
            "Default androidx.work.WorkManagerInitializer must be removed from AndroidManifest",
            hasDefaultWorkManagerInitializer,
        )

        // Verify BackupWorkerFactory instantiates ScheduledBackupWorker cleanly (no NoSuchMethodException).
        val workerParams = androidx.work.testing.TestListenableWorkerBuilder<ScheduledBackupWorker>(app)
            .setWorkerFactory(config.workerFactory)
            .build()
        assertNotNull(workerParams)
    }
}
