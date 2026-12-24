package com.mysmsapp.privatesms.core.telephony

import android.app.role.RoleManager
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowTelephony

@RunWith(RobolectricTestRunner::class)
class SmsRolePlatformHelperTest {
    @Test
    @Config(sdk = [Build.VERSION_CODES.P])
    fun `API 28 isSmsRoleAvailable reflects PackageManager FEATURE_TELEPHONY`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val shadowPm = shadowOf(context.packageManager)

        shadowPm.setSystemFeature(PackageManager.FEATURE_TELEPHONY, true)
        assertTrue(SmsRolePlatformHelper.isSmsRoleAvailable(context))
        assertTrue(AndroidSmsRoleController(context).isSmsRoleAvailable())

        shadowPm.setSystemFeature(PackageManager.FEATURE_TELEPHONY, false)
        assertFalse(SmsRolePlatformHelper.isSmsRoleAvailable(context))
        assertFalse(AndroidSmsRoleController(context).isSmsRoleAvailable())
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.P])
    fun `API 28 role held checks and request intents use legacy Telephony APIs`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val androidController = AndroidSmsRoleController(context)
        val defaultController = DefaultSmsRoleController(context)

        ShadowTelephony.ShadowSms.setDefaultSmsPackage("com.other.sms")
        assertFalse(androidController.isSmsRoleHeld())
        assertFalse(defaultController.refreshRoleState().isDefaultSmsApp)

        ShadowTelephony.ShadowSms.setDefaultSmsPackage(context.packageName)
        assertTrue(androidController.isSmsRoleHeld())
        val snapshot = defaultController.refreshRoleState()
        assertTrue(snapshot.isDefaultSmsApp)
        assertEquals(context.packageName, snapshot.currentDefaultPackage)
        assertEquals(context.packageName, snapshot.ourPackageName)

        val androidIntent = androidController.createRequestSmsRoleIntent()
        assertEquals(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT, androidIntent.action)
        assertEquals(context.packageName, androidIntent.getStringExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME))

        val defaultIntent =
            SmsRolePlatformHelper.createRequestSmsRoleIntent(
                context = context,
                policy = SmsRolePlatformHelper.RequestRoleIntentPolicy.FALLBACK_TO_ACTION_CHANGE_DEFAULT,
            )
        assertEquals(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT, defaultIntent.action)
        assertEquals(context.packageName, defaultIntent.getStringExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME))
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.Q])
    fun `API 29 STRICT_ROLE_MANAGER requires available and held while FALLBACK checks isRoleHeld`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val roleManager = context.getSystemService(RoleManager::class.java)!!
        val shadowRoleManager = shadowOf(roleManager)
        val androidController = AndroidSmsRoleController(context)
        val defaultController = DefaultSmsRoleController(context)

        // Role neither available nor held
        assertFalse(androidController.isSmsRoleAvailable())
        assertFalse(androidController.isSmsRoleHeld())
        assertFalse(defaultController.refreshRoleState().isDefaultSmsApp)

        // Role available but not held -> available is true, held is false for both controllers
        shadowRoleManager.addAvailableRole(RoleManager.ROLE_SMS)
        assertTrue(androidController.isSmsRoleAvailable())
        assertFalse(androidController.isSmsRoleHeld())
        assertFalse(defaultController.refreshRoleState().isDefaultSmsApp)

        // Role available and held -> both return true
        shadowRoleManager.addHeldRole(RoleManager.ROLE_SMS)
        assertTrue(androidController.isSmsRoleAvailable())
        assertTrue(androidController.isSmsRoleHeld())
        assertTrue(defaultController.refreshRoleState().isDefaultSmsApp)

        // Role available but revoked -> both return false
        shadowRoleManager.removeHeldRole(RoleManager.ROLE_SMS)
        // Robolectric 4.18.1 clears default-application role availability when removing the sole holder.
        shadowRoleManager.addAvailableRole(RoleManager.ROLE_SMS)
        assertTrue(androidController.isSmsRoleAvailable())
        assertFalse(androidController.isSmsRoleHeld())
        assertFalse(defaultController.refreshRoleState().isDefaultSmsApp)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.Q])
    fun `API 29 request intent policies diverge when RoleManager is null or role unavailable`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val roleManager = context.getSystemService(RoleManager::class.java)!!
        val shadowRoleManager = shadowOf(roleManager)
        val androidController = AndroidSmsRoleController(context)
        val defaultController = DefaultSmsRoleController(context)

        // Role unavailable: AndroidSmsRoleController still delegates to RoleManager; DefaultSmsRoleController falls back
        val androidIntentWhenUnavailable = androidController.createRequestSmsRoleIntent()
        assertNotEquals(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT, androidIntentWhenUnavailable.action)

        val defaultFallbackIntent =
            SmsRolePlatformHelper.createRequestSmsRoleIntent(
                context = context,
                policy = SmsRolePlatformHelper.RequestRoleIntentPolicy.FALLBACK_TO_ACTION_CHANGE_DEFAULT,
            )
        assertEquals(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT, defaultFallbackIntent.action)
        assertEquals(context.packageName, defaultFallbackIntent.getStringExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME))

        // Role available: both delegate to RoleManager.createRequestRoleIntent
        shadowRoleManager.addAvailableRole(RoleManager.ROLE_SMS)
        val defaultRoleIntent =
            SmsRolePlatformHelper.createRequestSmsRoleIntent(
                context = context,
                policy = SmsRolePlatformHelper.RequestRoleIntentPolicy.FALLBACK_TO_ACTION_CHANGE_DEFAULT,
            )
        assertNotEquals(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT, defaultRoleIntent.action)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
    fun `API 34 null RoleManager throws in AndroidSmsRoleController and falls back in DefaultSmsRoleController`() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        ShadowTelephony.ShadowSms.setDefaultSmsPackage(baseContext.packageName)
        val nullRoleManagerContext = NullRoleManagerContext(baseContext)

        val androidController = AndroidSmsRoleController(nullRoleManagerContext)
        val defaultController = DefaultSmsRoleController(nullRoleManagerContext)

        assertFalse(androidController.isSmsRoleAvailable())
        assertFalse(androidController.isSmsRoleHeld())

        val exception =
            assertThrows(IllegalArgumentException::class.java) {
                androidController.createRequestSmsRoleIntent()
            }
        assertEquals("RoleManager system service is unavailable", exception.message)

        // DefaultSmsRoleController falls back to Telephony.Sms.getDefaultSmsPackage and ACTION_CHANGE_DEFAULT
        val snapshot = defaultController.refreshRoleState()
        assertTrue(snapshot.isDefaultSmsApp)
        assertEquals(baseContext.packageName, snapshot.currentDefaultPackage)

        val fallbackIntent =
            SmsRolePlatformHelper.createRequestSmsRoleIntent(
                context = nullRoleManagerContext,
                policy = SmsRolePlatformHelper.RequestRoleIntentPolicy.FALLBACK_TO_ACTION_CHANGE_DEFAULT,
            )
        assertEquals(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT, fallbackIntent.action)
        assertEquals(baseContext.packageName, fallbackIntent.getStringExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME))

        // When default package is another app and RoleManager is null, fallback returns false
        ShadowTelephony.ShadowSms.setDefaultSmsPackage("com.other.sms")
        assertFalse(defaultController.refreshRoleState().isDefaultSmsApp)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.Q])
    fun `DefaultSmsRoleController construction performs no role IPC until refreshRoleState`() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        var roleServiceLookups = 0
        val countingContext =
            object : ContextWrapper(baseContext) {
                override fun getSystemService(name: String): Any? {
                    if (name == Context.ROLE_SERVICE) {
                        roleServiceLookups++
                    }
                    return super.getSystemService(name)
                }
            }

        val controller = DefaultSmsRoleController(countingContext)
        assertEquals(0, roleServiceLookups)

        controller.refreshRoleState()
        assertEquals(1, roleServiceLookups)
    }

    private class NullRoleManagerContext(
        base: Context,
    ) : ContextWrapper(base) {
        override fun getSystemService(name: String): Any? =
            if (name == Context.ROLE_SERVICE) {
                null
            } else {
                super.getSystemService(name)
            }
    }
}
