package com.mysmsapp.privatesms

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.work.WorkManager
import com.mysmsapp.privatesms.core.designsystem.PrivateSmsTheme
import com.mysmsapp.privatesms.core.security.RedactingPrivacySafeLogger
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClientFactory
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.AndroidDocumentFileTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsRoute
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.BackupScheduler
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val logger = RedactingPrivacySafeLogger()
        val configRepo = SharedPrefsBackupConfigRepository(applicationContext)
        val safStorage = SafBackupStorage(
            gateway = AndroidDocumentFileTreeGateway(applicationContext),
            logger = logger,
        )
        val driveClient = DriveSyncClientFactory.create(logger)
        val orchestrator = BackupOrchestrator(
            configRepository = configRepo,
            safStorage = safStorage,
            driveSyncClient = driveClient,
            logger = logger,
        )
        val restoreManager = BackupRestoreManager(
            store = InMemorySmsRestoreStore(),
            logger = logger,
        )
        val viewModel = BackupSettingsViewModel(
            configRepository = configRepo,
            orchestrator = orchestrator,
            restoreManager = restoreManager,
            onScheduleUpdated = { schedule ->
                BackupScheduler.applySchedule(WorkManager.getInstance(applicationContext), schedule)
            },
        )

        setContent {
            PrivateSmsTheme {
                BackupSettingsRoute(
                    viewModel = viewModel,
                    onNavigateBack = { finish() },
                )
            }
        }
    }
}
