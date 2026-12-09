package com.mysmsapp.privatesms

import android.app.Application
import androidx.work.Configuration
import androidx.work.DelegatingWorkerFactory
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.feature.backup.worker.BackupWorkerFactory
import com.mysmsapp.privatesms.pipeline.PrivateSmsWorkerFactory
import dagger.Lazy
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class PrivateSmsApplication : Application(), Configuration.Provider {

    @Inject
    lateinit var onboardingStateStore: OnboardingStateStore

    @Inject
    lateinit var notificationDispatcher: SmsNotificationDispatcher

    @Inject
    lateinit var workerFactory: PrivateSmsWorkerFactory

    @Inject
    lateinit var backupWorkerFactory: Lazy<BackupWorkerFactory>

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(
                DelegatingWorkerFactory().apply {
                    if (::workerFactory.isInitialized) {
                        addFactory(workerFactory)
                    }
                    if (::backupWorkerFactory.isInitialized) {
                        addFactory(backupWorkerFactory.get())
                    }
                },
            )
            .build()

    override fun onCreate() {
        super.onCreate()
        if (::notificationDispatcher.isInitialized) {
            notificationDispatcher.ensureChannelsRegistered()
        }
    }
}
