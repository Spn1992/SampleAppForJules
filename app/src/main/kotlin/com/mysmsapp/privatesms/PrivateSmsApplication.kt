package com.mysmsapp.privatesms

import android.app.Application
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.StalePduCleanupWorker
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class PrivateSmsApplication : Application() {

    @Inject
    lateinit var onboardingStateStore: OnboardingStateStore

    @Inject
    lateinit var notificationDispatcher: SmsNotificationDispatcher

    override fun onCreate() {
        super.onCreate()
        if (::notificationDispatcher.isInitialized) {
            notificationDispatcher.ensureChannelsRegistered()
        }
        runCatching {
            StalePduCleanupWorker.schedulePeriodicSweep(this)
        }
    }
}
