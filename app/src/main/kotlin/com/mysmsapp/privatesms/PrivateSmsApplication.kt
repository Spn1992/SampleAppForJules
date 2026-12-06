package com.mysmsapp.privatesms

import android.app.Application
import com.mysmsapp.privatesms.core.telephony.TrashPurgeWorker
import dagger.hilt.android.HiltAndroidApp

@HiltAndroidApp
class PrivateSmsApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        runCatching {
            TrashPurgeWorker.scheduleDailyPurge(this)
        }
    }
}
