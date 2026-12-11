package com.mysmsapp.privatesms.core.telephony.schedule

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.UserManager
import android.provider.Settings
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton

interface ExactAlarmCapability {
    fun canScheduleExactAlarms(): Boolean

    fun createRequestExactAlarmIntent(): Intent
}

@Singleton
class AndroidExactAlarmCapability
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) : ExactAlarmCapability {
        override fun canScheduleExactAlarms(): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                return true
            }
            val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return false
            return alarmManager.canScheduleExactAlarms()
        }

        override fun createRequestExactAlarmIntent(): Intent {
            val packageUri = Uri.parse("package:${context.packageName}")
            val action =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM
                } else {
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS
                }
            return Intent(action, packageUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

interface UserUnlockedChecker {
    fun isUserUnlocked(): Boolean
}

@Singleton
class AndroidUserUnlockedChecker
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) : UserUnlockedChecker {
        override fun isUserUnlocked(): Boolean {
            val userManager = context.getSystemService(UserManager::class.java)
            return userManager?.isUserUnlocked ?: true
        }
    }

@Module
@InstallIn(SingletonComponent::class)
abstract class SchedulePlatformModule {
    @Binds
    @Singleton
    abstract fun bindExactAlarmCapability(impl: AndroidExactAlarmCapability): ExactAlarmCapability

    @Binds
    @Singleton
    abstract fun bindUserUnlockedChecker(impl: AndroidUserUnlockedChecker): UserUnlockedChecker
}
