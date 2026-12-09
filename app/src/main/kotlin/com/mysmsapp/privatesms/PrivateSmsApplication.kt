package com.mysmsapp.privatesms

import android.app.Activity
import android.app.Application
import android.os.Bundle
import androidx.work.Configuration
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.security.BackupPassphraseSession
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.feature.backup.worker.BackupWorkerFactory
import dagger.Lazy
import dagger.hilt.android.HiltAndroidApp
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject

@HiltAndroidApp
class PrivateSmsApplication : Application(), Configuration.Provider {

    @Inject
    lateinit var onboardingStateStore: OnboardingStateStore

    @Inject
    lateinit var notificationDispatcher: SmsNotificationDispatcher

    @Inject
    lateinit var backupWorkerFactory: Lazy<BackupWorkerFactory>

    @Inject
    lateinit var backupPassphraseSession: Lazy<BackupPassphraseSession>

    private val startedActivityCount = AtomicInteger(0)

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(backupWorkerFactory.get())
            .build()

    override fun onCreate() {
        super.onCreate()
        if (::notificationDispatcher.isInitialized) {
            notificationDispatcher.ensureChannelsRegistered()
        }
        registerActivityLifecycleCallbacks(
            object : ActivityLifecycleCallbacks {
                override fun onActivityStarted(activity: Activity) {
                    startedActivityCount.incrementAndGet()
                }

                override fun onActivityStopped(activity: Activity) {
                    val remaining = startedActivityCount.decrementAndGet().coerceAtLeast(0)
                    if (remaining == 0 && !activity.isChangingConfigurations && ::backupPassphraseSession.isInitialized) {
                        backupPassphraseSession.get().onAppBackgrounded()
                    }
                }

                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
                override fun onActivityResumed(activity: Activity) = Unit
                override fun onActivityPaused(activity: Activity) = Unit
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
                override fun onActivityDestroyed(activity: Activity) = Unit
            },
        )
    }
}
