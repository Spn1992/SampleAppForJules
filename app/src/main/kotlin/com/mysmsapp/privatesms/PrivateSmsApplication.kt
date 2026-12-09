package com.mysmsapp.privatesms

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.UserManager
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ReconcileReason
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import javax.inject.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

@HiltAndroidApp
class PrivateSmsApplication : Application() {

    @Inject
    lateinit var scheduleCoordinator: DirectBootScheduleCoordinator

    @Inject
    lateinit var onboardingStateStoreProvider: Provider<OnboardingStateStore>

    @Inject
    lateinit var notificationDispatcher: SmsNotificationDispatcher

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val userUnlockedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            if (intent?.action == Intent.ACTION_USER_UNLOCKED) {
                if (::onboardingStateStoreProvider.isInitialized) {
                    runCatching { onboardingStateStoreProvider.get() }
                }
                applicationScope.launch {
                    runCatching {
                        scheduleCoordinator.reconcileAll(ReconcileReason.USER_UNLOCKED)
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        if (::notificationDispatcher.isInitialized) {
            runCatching { notificationDispatcher.ensureChannelsRegistered() }
        }
        val userUnlocked = runCatching {
            getSystemService(UserManager::class.java)?.isUserUnlocked ?: true
        }.getOrDefault(true)
        if (userUnlocked && ::onboardingStateStoreProvider.isInitialized) {
            runCatching { onboardingStateStoreProvider.get() }
        }
        registerUserUnlockedHydrationReceiver()
        if (::scheduleCoordinator.isInitialized) {
            applicationScope.launch {
                runCatching {
                    scheduleCoordinator.reconcileAll(ReconcileReason.APP_STARTUP)
                }
            }
        }
    }

    private fun registerUserUnlockedHydrationReceiver() {
        runCatching {
            val filter = IntentFilter(Intent.ACTION_USER_UNLOCKED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(userUnlockedReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(userUnlockedReceiver, filter)
            }
        }
    }
}
