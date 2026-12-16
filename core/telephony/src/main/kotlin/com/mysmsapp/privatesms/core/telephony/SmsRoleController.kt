package com.mysmsapp.privatesms.core.telephony

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

interface SmsRoleController {
    val packageName: String
    val sdkInt: Int

    fun isSmsRoleAvailable(): Boolean

    fun isSmsRoleHeld(): Boolean

    fun isNotificationsPermissionGranted(): Boolean

    fun createRequestSmsRoleIntent(): Intent

    fun createAppInfoSettingsIntent(): Intent
}

@Singleton
class AndroidSmsRoleController
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) : SmsRoleController {
        override val packageName: String
            get() = context.packageName

        override val sdkInt: Int
            get() = Build.VERSION.SDK_INT

        override fun isSmsRoleAvailable(): Boolean = SmsRolePlatformHelper.isSmsRoleAvailable(context)

        override fun isSmsRoleHeld(): Boolean =
            SmsRolePlatformHelper.isSmsRoleHeld(
                context = context,
                policy = SmsRolePlatformHelper.RoleHeldPolicy.STRICT_ROLE_MANAGER,
            )

        override fun isNotificationsPermissionGranted(): Boolean =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }

        override fun createRequestSmsRoleIntent(): Intent =
            SmsRolePlatformHelper.createRequestSmsRoleIntent(
                context = context,
                policy = SmsRolePlatformHelper.RequestRoleIntentPolicy.REQUIRE_ROLE_MANAGER,
            )

        override fun createAppInfoSettingsIntent(): Intent =
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
            }
    }
