package com.mysmsapp.privatesms

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ReconcileReason
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

@HiltAndroidApp
class PrivateSmsApplication : Application() {

    @Inject
    lateinit var scheduleCoordinator: DirectBootScheduleCoordinator

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val userUnlockedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            if (intent?.action == Intent.ACTION_USER_UNLOCKED) {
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
