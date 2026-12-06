package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import android.content.Intent
import android.os.Build
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSubscriptionManager

@RunWith(RobolectricTestRunner::class)
class DualSimRoutingTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val subManager = context.getSystemService(SubscriptionManager::class.java)
        val shadowSubManager: ShadowSubscriptionManager = Shadows.shadowOf(subManager)

        val sim1Jio = ShadowSubscriptionManager.SubscriptionInfoBuilder.newBuilder()
            .setId(3)
            .setSimSlotIndex(0)
            .setCarrierName("Jio 5G")
            .setDisplayName("Jio Personal")
            .buildSubscriptionInfo()
        val sim2Airtel = ShadowSubscriptionManager.SubscriptionInfoBuilder.newBuilder()
            .setId(7)
            .setSimSlotIndex(1)
            .setCarrierName("Airtel")
            .setDisplayName("Airtel Work")
            .buildSubscriptionInfo()

        shadowSubManager.setActiveSubscriptionInfos(sim1Jio, sim2Airtel)
        ShadowSubscriptionManager.setDefaultSmsSubscriptionId(3)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.S, Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
    fun `binds SmsManager to selected SIM on API 31+ using createForSubscriptionId`() {
        val factory = SubscriptionSmsManagerFactory(context)

        val jioBound = factory.resolveSmsManager(3)
        assertNotNull(jioBound.smsManager)
        assertEquals(3, jioBound.resolvedSubscriptionId)
        assertEquals(3, jioBound.smsManager.subscriptionId)
        assertTrue(jioBound.isSubscriptionActive)

        val airtelBound = factory.resolveSmsManager(7)
        assertNotNull(airtelBound.smsManager)
        assertEquals(7, airtelBound.resolvedSubscriptionId)
        assertEquals(7, airtelBound.smsManager.subscriptionId)
        assertTrue(airtelBound.isSubscriptionActive)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.O, Build.VERSION_CODES.R])
    fun `binds SmsManager to selected SIM on API 26-30 via subscription lookup`() {
        val factory = SubscriptionSmsManagerFactory(context)

        val airtelBound = factory.resolveSmsManager(7)
        assertNotNull(airtelBound.smsManager)
        assertEquals(7, airtelBound.resolvedSubscriptionId)
        assertEquals(7, airtelBound.smsManager.subscriptionId)
        assertTrue(airtelBound.isSubscriptionActive)

        // Invalid subscription falls back to default SMS subscription (SIM 1 = subId 3)
        val fallbackBound = factory.resolveSmsManager(SubscriptionManager.INVALID_SUBSCRIPTION_ID)
        assertEquals(3, fallbackBound.resolvedSubscriptionId)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
    fun `extracts receiving subscription ID across AOSP and dual-SIM OEM intent extras`() {
        val factory = SubscriptionSmsManagerFactory(context)

        // Standard Android EXTRA_SUBSCRIPTION_INDEX
        val aospIntent = Intent().putExtra(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX, 7)
        assertEquals(7, factory.extractSubscriptionIdFromIntent(aospIntent))

        // Legacy Long "subscription" extra
        val longExtraIntent = Intent().putExtra("subscription", 7L)
        assertEquals(7, factory.extractSubscriptionIdFromIntent(longExtraIntent))

        // String "sub_id" extra
        val stringExtraIntent = Intent().putExtra("sub_id", "7")
        assertEquals(7, factory.extractSubscriptionIdFromIntent(stringExtraIntent))

        // Dual-SIM OEM slot-index fallback ("slot" = 1 -> resolves to SIM 2 Airtel subId 7)
        val slotIntent = Intent().putExtra("slot", 1)
        assertEquals(7, factory.extractSubscriptionIdFromIntent(slotIntent))

        // Missing extras fall back to default SMS SIM (subId 3)
        assertEquals(3, factory.extractSubscriptionIdFromIntent(Intent()))
    }
}
