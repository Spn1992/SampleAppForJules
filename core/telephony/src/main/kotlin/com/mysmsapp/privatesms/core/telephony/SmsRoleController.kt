package com.mysmsapp.privatesms.core.telephony

import android.Manifest
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.provider.Telephony
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

interface SmsRoleController {
    val packageName: String
    val sdkInt: Int
    val isSmsPersistenceEnabled: Boolean
        get() = SmsPersistenceCapability.isEnabled()
    fun isSmsRoleAvailable(): Boolean
    fun isSmsRoleHeld(): Boolean
    fun isNotificationsPermissionGranted(): Boolean
    fun createRequestSmsRoleIntent(): Intent
    fun createAppInfoSettingsIntent(): Intent
    fun createDefaultAppsSettingsIntent(): Intent =
        Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
}

@Singleton
class AndroidSmsRoleController(
    private val context: Context,
    private val isSmsPersistenceEnabledOverride: Boolean? = null,
) : SmsRoleController {

    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(
        context = context,
        isSmsPersistenceEnabledOverride = null,
    )

    override val isSmsPersistenceEnabled: Boolean
        get() = isSmsPersistenceEnabledOverride ?: SmsPersistenceCapability.isEnabled()

    override val packageName: String
        get() = context.packageName

    override val sdkInt: Int
        get() = Build.VERSION.SDK_INT

    override fun isSmsRoleAvailable(): Boolean {
        if (!isSmsPersistenceEnabled) {
            return false
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = context.getSystemService(RoleManager::class.java)
            roleManager?.isRoleAvailable(RoleManager.ROLE_SMS) == true
        } else {
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)
        }
    }

    override fun isSmsRoleHeld(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = context.getSystemService(RoleManager::class.java)
            roleManager != null &&
                roleManager.isRoleAvailable(RoleManager.ROLE_SMS) &&
                roleManager.isRoleHeld(RoleManager.ROLE_SMS)
        } else {
            Telephony.Sms.getDefaultSmsPackage(context) == context.packageName
        }
    }

    override fun isNotificationsPermissionGranted(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    override fun createRequestSmsRoleIntent(): Intent {
        check(isSmsPersistenceEnabled) {
            "Cannot request RoleManager.ROLE_SMS while SmsPersistenceCapability.IS_ENABLED is false"
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = requireNotNull(context.getSystemService(RoleManager::class.java)) {
                "RoleManager system service is unavailable"
            }
            roleManager.createRequestRoleIntent(RoleManager.ROLE_SMS)
        } else {
            Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT).apply {
                putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, context.packageName)
            }
        }
    }

    override fun createAppInfoSettingsIntent(): Intent {
        return Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
        }
    }

    override fun createDefaultAppsSettingsIntent(): Intent {
        return Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
    }
}
