package com.mysmsapp.privatesms

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.UserManager
import androidx.core.content.ContextCompat
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.domain.LifecycleReconcileTrigger
import com.mysmsapp.privatesms.feature.scheduler.receiver.ScheduleLifecycleReceiver
import com.mysmsapp.privatesms.feature.scheduler.receiver.ScheduleOrchestratorLocator
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

@HiltAndroidApp
class PrivateSmsApplication : Application() {

    @Inject
    lateinit var onboardingStateStore: OnboardingStateStore

    @Inject
    lateinit var notificationDispatcher: SmsNotificationDispatcher

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val userUnlockedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            if (intent?.action == Intent.ACTION_USER_UNLOCKED) {
                ScheduleLifecycleReceiver().onReceive(context, intent)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        if (::notificationDispatcher.isInitialized) {
            notificationDispatcher.ensureChannelsRegistered()
        }

        runCatching {
            ContextCompat.registerReceiver(
                this,
                userUnlockedReceiver,
                IntentFilter(Intent.ACTION_USER_UNLOCKED),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }

        val userManager = getSystemService(UserManager::class.java)
        if (userManager?.isUserUnlocked != false) {
            appScope.launch {
                runCatching {
                    ScheduleOrchestratorLocator.resolve(this@PrivateSmsApplication)
                        ?.reconcileAlarms(LifecycleReconcileTrigger.APP_STARTUP)
                }
            }
        }
    }
}
