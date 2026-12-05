package com.mysmsapp.privatesms

import android.app.Application
import com.mysmsapp.privatesms.core.telephony.StalePduCleanupWorker

class MySmsApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        runCatching {
            StalePduCleanupWorker.schedulePeriodicSweep(this)
        }
    }
}
