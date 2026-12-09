package com.mysmsapp.privatesms

import android.app.Application
import android.os.Looper
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.feature.backup.BackupStagingCleaner
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

@HiltAndroidApp
class PrivateSmsApplication : Application() {

    @Inject
    lateinit var onboardingStateStore: OnboardingStateStore

    @Inject
    lateinit var notificationDispatcher: SmsNotificationDispatcher

    @Inject
    lateinit var dispatcherProvider: DispatcherProvider

    private var applicationScope: CoroutineScope? = null

    internal var startupSweepJob: Job? = null
        private set

    @Volatile
    internal var lastSweepRanOnMainThread: Boolean? = null
        private set

    override fun onCreate() {
        super.onCreate()
        if (::notificationDispatcher.isInitialized) {
            notificationDispatcher.ensureChannelsRegistered()
        }
        val ioDispatcher = if (::dispatcherProvider.isInitialized) {
            dispatcherProvider.io
        } else {
            Dispatchers.IO
        }
        val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
        applicationScope = scope
        val directoriesToSweep = buildList {
            runCatching { noBackupFilesDir }.getOrNull()?.let(::add)
            runCatching { filesDir }.getOrNull()?.let(::add)
            runCatching { cacheDir }.getOrNull()?.let(::add)
        }.distinct()

        startupSweepJob = scope.launch {
            lastSweepRanOnMainThread = Looper.getMainLooper()?.thread === Thread.currentThread()
            BackupStagingCleaner.sweepDirectories(directoriesToSweep)
        }
    }
}
