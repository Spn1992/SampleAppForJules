package com.mysmsapp.privatesms.core.telephony

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Telephony

/**
 * Stateless module-internal helper centralizing Android `RoleManager.ROLE_SMS` vs. legacy
 * `Telephony.Sms` SDK version branching across `:core:telephony`.
 */
internal object SmsRolePlatformHelper {
    enum class RoleHeldPolicy {
        /**
         * On API 29+, requires a non-null [RoleManager] where `ROLE_SMS` is both available and
         * held. On pre-API 29, compares `Telephony.Sms.getDefaultSmsPackage` to
         * `context.packageName`.
         */
        STRICT_ROLE_MANAGER,

        /**
         * On API 29+, checks `roleManager.isRoleHeld(ROLE_SMS)` and falls back to default-SMS
         * package equality when [RoleManager] is null. On pre-API 29, compares default-SMS
         * package equality.
         */
        FALLBACK_TO_DEFAULT_PACKAGE_WHEN_UNAVAILABLE,
    }

    enum class RequestRoleIntentPolicy {
        /**
         * On API 29+, requires a non-null [RoleManager] (throwing [IllegalArgumentException] via
         * `requireNotNull` when unavailable) and returns `createRequestRoleIntent(ROLE_SMS)`.
         */
        REQUIRE_ROLE_MANAGER,

        /**
         * On API 29+, returns `roleManager.createRequestRoleIntent(ROLE_SMS)` only when
         * [RoleManager] is non-null and `ROLE_SMS` is available; otherwise falls back to
         * `Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT`.
         */
        FALLBACK_TO_ACTION_CHANGE_DEFAULT,
    }

    fun isSmsRoleAvailable(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = context.getSystemService(RoleManager::class.java)
            roleManager?.isRoleAvailable(RoleManager.ROLE_SMS) == true
        } else {
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)
        }

    fun isSmsRoleHeld(
        context: Context,
        policy: RoleHeldPolicy,
        defaultSmsPackageProvider: () -> String? = { Telephony.Sms.getDefaultSmsPackage(context) },
    ): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = context.getSystemService(RoleManager::class.java)
            when (policy) {
                RoleHeldPolicy.STRICT_ROLE_MANAGER ->
                    roleManager != null &&
                        roleManager.isRoleAvailable(RoleManager.ROLE_SMS) &&
                        roleManager.isRoleHeld(RoleManager.ROLE_SMS)

                RoleHeldPolicy.FALLBACK_TO_DEFAULT_PACKAGE_WHEN_UNAVAILABLE ->
                    roleManager?.isRoleHeld(RoleManager.ROLE_SMS)
                        ?: (defaultSmsPackageProvider() == context.packageName)
            }
        } else {
            defaultSmsPackageProvider() == context.packageName
        }

    fun createRequestSmsRoleIntent(
        context: Context,
        policy: RequestRoleIntentPolicy,
    ): Intent {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = context.getSystemService(RoleManager::class.java)
            when (policy) {
                RequestRoleIntentPolicy.REQUIRE_ROLE_MANAGER -> {
                    val requiredManager =
                        requireNotNull(roleManager) {
                            "RoleManager system service is unavailable"
                        }
                    return requiredManager.createRequestRoleIntent(RoleManager.ROLE_SMS)
                }

                RequestRoleIntentPolicy.FALLBACK_TO_ACTION_CHANGE_DEFAULT -> {
                    if (roleManager != null && roleManager.isRoleAvailable(RoleManager.ROLE_SMS)) {
                        return roleManager.createRequestRoleIntent(RoleManager.ROLE_SMS)
                    }
                }
            }
        }
        return Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT).apply {
            putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, context.packageName)
        }
    }
}
