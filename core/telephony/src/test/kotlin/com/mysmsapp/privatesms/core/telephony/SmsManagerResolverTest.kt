package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSubscriptionManager

@RunWith(RobolectricTestRunner::class)
class SmsManagerResolverTest {
    @Test
    @Config(sdk = [Build.VERSION_CODES.R])
    fun `pre-API 31 RAW_NULLABLE preserves explicit subId and base fallback when subId is null`() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()

        val explicit =
            SmsManagerResolver.resolve(
                context = baseContext,
                subId = 5,
                policy = SmsManagerResolver.SubscriptionPolicy.RAW_NULLABLE,
            )
        assertEquals(5, explicit.subscriptionId)

        // When subId is null and getSystemService(SmsManager) returns a non-null base, preserve base
        @Suppress("DEPRECATION")
        val customBase = SmsManager.getSmsManagerForSubscriptionId(42)
        val withCustomBase = SmsManagerOverrideContext(baseContext, customBase)
        val resolvedFromBase =
            SmsManagerResolver.resolve(
                context = withCustomBase,
                subId = null,
                policy = SmsManagerResolver.SubscriptionPolicy.RAW_NULLABLE,
            )
        assertSame(customBase, resolvedFromBase)

        // When subId is null and getSystemService(SmsManager) returns null, fall back to SmsManager.getDefault()
        val withNullBase = SmsManagerOverrideContext(baseContext, null)
        val resolvedDefault =
            SmsManagerResolver.resolve(
                context = withNullBase,
                subId = null,
                policy = SmsManagerResolver.SubscriptionPolicy.RAW_NULLABLE,
            )
        @Suppress("DEPRECATION")
        assertSame(SmsManager.getDefault(), resolvedDefault)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.R])
    fun `pre-API 31 VALIDATED_EXPLICIT accepts valid subIds and falls back to default for invalid or negative`() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()

        @Suppress("DEPRECATION")
        val customBase = SmsManager.getSmsManagerForSubscriptionId(99)
        val wrappedContext = SmsManagerOverrideContext(baseContext, customBase)

        val valid =
            SmsManagerResolver.resolve(
                context = wrappedContext,
                subId = 3,
                policy = SmsManagerResolver.SubscriptionPolicy.VALIDATED_EXPLICIT,
            )
        assertEquals(3, valid.subscriptionId)

        val invalid =
            SmsManagerResolver.resolve(
                context = wrappedContext,
                subId = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
                policy = SmsManagerResolver.SubscriptionPolicy.VALIDATED_EXPLICIT,
            )
        // VALIDATED_EXPLICIT does not use getSystemService(SmsManager) on pre-API 31
        assertNotSame(customBase, invalid)
        @Suppress("DEPRECATION")
        assertSame(SmsManager.getDefault(), invalid)

        val negative =
            SmsManagerResolver.resolve(
                context = wrappedContext,
                subId = -2,
                policy = SmsManagerResolver.SubscriptionPolicy.VALIDATED_EXPLICIT,
            )
        @Suppress("DEPRECATION")
        assertSame(SmsManager.getDefault(), negative)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.R])
    fun `pre-API 31 DEFAULT_SMS_FALLBACK uses default SMS subscription when input is invalid`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        ShadowSubscriptionManager.setDefaultSmsSubscriptionId(7)

        // Valid explicit subId wins over default SMS subscription
        val explicit =
            SmsManagerResolver.resolve(
                context = context,
                subId = 2,
                policy = SmsManagerResolver.SubscriptionPolicy.DEFAULT_SMS_FALLBACK,
            )
        assertEquals(2, explicit.subscriptionId)

        // INVALID_SUBSCRIPTION_ID falls back to SubscriptionManager.getDefaultSmsSubscriptionId()
        val fromDefaultSms =
            SmsManagerResolver.resolve(
                context = context,
                subId = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
                policy = SmsManagerResolver.SubscriptionPolicy.DEFAULT_SMS_FALLBACK,
            )
        assertEquals(7, fromDefaultSms.subscriptionId)

        // When default SMS subscription is also invalid, falls back to SmsManager.getDefault()
        ShadowSubscriptionManager.setDefaultSmsSubscriptionId(SubscriptionManager.INVALID_SUBSCRIPTION_ID)
        val fallbackDefault =
            SmsManagerResolver.resolve(
                context = context,
                subId = -1,
                policy = SmsManagerResolver.SubscriptionPolicy.DEFAULT_SMS_FALLBACK,
            )
        @Suppress("DEPRECATION")
        assertSame(SmsManager.getDefault(), fallbackDefault)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.S])
    fun `API 31+ resolves via system SmsManager createForSubscriptionId across all policies`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val systemSmsManager = context.getSystemService(SmsManager::class.java)!!
        ShadowSubscriptionManager.setDefaultSmsSubscriptionId(11)

        // RAW_NULLABLE
        val rawExplicit =
            SmsManagerResolver.resolve(
                context = context,
                subId = 4,
                policy = SmsManagerResolver.SubscriptionPolicy.RAW_NULLABLE,
            )
        assertEquals(4, rawExplicit.subscriptionId)

        val rawNull =
            SmsManagerResolver.resolve(
                context = context,
                subId = null,
                policy = SmsManagerResolver.SubscriptionPolicy.RAW_NULLABLE,
            )
        assertSame(systemSmsManager, rawNull)

        // VALIDATED_EXPLICIT
        val validatedExplicit =
            SmsManagerResolver.resolve(
                context = context,
                subId = 6,
                policy = SmsManagerResolver.SubscriptionPolicy.VALIDATED_EXPLICIT,
            )
        assertEquals(6, validatedExplicit.subscriptionId)

        val validatedInvalid =
            SmsManagerResolver.resolve(
                context = context,
                subId = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
                policy = SmsManagerResolver.SubscriptionPolicy.VALIDATED_EXPLICIT,
            )
        assertSame(systemSmsManager, validatedInvalid)

        // DEFAULT_SMS_FALLBACK
        val defaultSmsFallback =
            SmsManagerResolver.resolve(
                context = context,
                subId = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
                policy = SmsManagerResolver.SubscriptionPolicy.DEFAULT_SMS_FALLBACK,
            )
        assertEquals(11, defaultSmsFallback.subscriptionId)

        ShadowSubscriptionManager.setDefaultSmsSubscriptionId(SubscriptionManager.INVALID_SUBSCRIPTION_ID)
        val defaultSmsUnavailable =
            SmsManagerResolver.resolve(
                context = context,
                subId = -5,
                policy = SmsManagerResolver.SubscriptionPolicy.DEFAULT_SMS_FALLBACK,
            )
        assertSame(systemSmsManager, defaultSmsUnavailable)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.S])
    fun `API 31+ falls back to legacy SmsManager when getSystemService returns null`() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val nullServiceContext = SmsManagerOverrideContext(baseContext, null)
        ShadowSubscriptionManager.setDefaultSmsSubscriptionId(15)

        val rawExplicit =
            SmsManagerResolver.resolve(
                context = nullServiceContext,
                subId = 8,
                policy = SmsManagerResolver.SubscriptionPolicy.RAW_NULLABLE,
            )
        assertEquals(8, rawExplicit.subscriptionId)

        val validatedInvalid =
            SmsManagerResolver.resolve(
                context = nullServiceContext,
                subId = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
                policy = SmsManagerResolver.SubscriptionPolicy.VALIDATED_EXPLICIT,
            )
        @Suppress("DEPRECATION")
        assertSame(SmsManager.getDefault(), validatedInvalid)

        val defaultSmsFallback =
            SmsManagerResolver.resolve(
                context = nullServiceContext,
                subId = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
                policy = SmsManagerResolver.SubscriptionPolicy.DEFAULT_SMS_FALLBACK,
            )
        assertEquals(15, defaultSmsFallback.subscriptionId)
    }

    private class SmsManagerOverrideContext(
        base: Context,
        private val overrideSmsManager: SmsManager?,
    ) : ContextWrapper(base) {
        private val smsServiceName: String = base.getSystemServiceName(SmsManager::class.java) ?: "sms"

        override fun getSystemServiceName(serviceClass: Class<*>): String? =
            if (serviceClass == SmsManager::class.java) {
                smsServiceName
            } else {
                super.getSystemServiceName(serviceClass)
            }

        override fun getSystemService(name: String): Any? =
            if (name == smsServiceName) {
                overrideSmsManager
            } else {
                super.getSystemService(name)
            }
    }
}
