package com.mysmsapp.privatesms.core.telephony

import android.Manifest
import android.app.Application
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSubscriptionManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ActiveSimSlotResolutionTest {
    private lateinit var app: Application
    private lateinit var subscriptionManager: SubscriptionManager
    private lateinit var androidProvider: AndroidActiveSimProvider

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        subscriptionManager = app.getSystemService(SubscriptionManager::class.java)
        androidProvider = AndroidActiveSimProvider(app)
    }

    @Test
    fun `resolves swapped and non-contiguous subscription IDs to real physical SIM slots instead of subId mod 2`() {
        // subId 12 is even (would be guessed as SIM 2 by % 2), but physically in slot 0 -> SIM 1
        // subId 7 is odd (would be guessed as SIM 1 by % 2), but physically in slot 1 -> SIM 2
        val activeSims =
            listOf(
                ActiveSimSlot(
                    subscriptionId = 12,
                    simSlotIndex = 0,
                    carrierName = "Jio",
                    displayName = "Jio 5G",
                    isDefaultSms = false,
                ),
                ActiveSimSlot(
                    subscriptionId = 7,
                    simSlotIndex = 1,
                    carrierName = "Airtel",
                    displayName = "Airtel",
                    isDefaultSms = true,
                ),
            )

        assertEquals(1, SubscriptionIdExtractor.resolveActiveSimSlotNumber(12, activeSims))
        assertEquals(2, SubscriptionIdExtractor.resolveActiveSimSlotNumber(7, activeSims))
        assertEquals("SIM 1", SubscriptionIdExtractor.resolveActiveSimBadgeLabel(12, activeSims))
        assertEquals("SIM 2", SubscriptionIdExtractor.resolveActiveSimBadgeLabel(7, activeSims))
        assertEquals(
            "SIM 1 · Jio",
            SubscriptionIdExtractor.resolveActiveSimBadgeLabel(12, activeSims, includeCarrier = true),
        )
        assertEquals(
            "SIM 2 · Airtel",
            SubscriptionIdExtractor.resolveActiveSimBadgeLabel(7, activeSims, includeCarrier = true),
        )
    }

    @Test
    fun `returns null gracefully for inactive or removed SIMs and invalid subscription IDs`() {
        val activeSims =
            listOf(
                ActiveSimSlot(
                    subscriptionId = 12,
                    simSlotIndex = 0,
                    carrierName = "Jio",
                    displayName = "Jio",
                ),
            )

        // Removed SIM (subId 7 no longer active) must return null rather than guessing SIM 1
        assertNull(SubscriptionIdExtractor.resolveActiveSimSlot(7, activeSims))
        assertNull(SubscriptionIdExtractor.resolveActiveSimSlotNumber(7, activeSims))
        assertNull(SubscriptionIdExtractor.resolveActiveSimBadgeLabel(7, activeSims))

        // Invalid and negative subscription IDs must return null
        assertNull(SubscriptionIdExtractor.resolveActiveSimSlot(SubscriptionManager.INVALID_SUBSCRIPTION_ID, activeSims))
        assertNull(SubscriptionIdExtractor.resolveActiveSimSlot(-1, activeSims))
        assertNull(SubscriptionIdExtractor.resolveActiveSimBadgeLabel(-5, activeSims))
    }

    @Test
    fun `returns null gracefully when READ_PHONE_STATE permission is denied`() {
        val deniedProvider =
            object : ActiveSimProvider {
                override fun hasReadPhoneStatePermission(): Boolean = false

                override fun getActiveSims(): List<ActiveSimSlot> =
                    listOf(
                        ActiveSimSlot(subscriptionId = 12, simSlotIndex = 0, carrierName = "Jio", displayName = "Jio"),
                    )

                override fun getDefaultSmsSubscriptionId(): Int = 12
            }

        assertNull(deniedProvider.findSimBySubscriptionId(12))
        assertNull(deniedProvider.resolveSimSlotNumber(12))
        assertNull(deniedProvider.resolveSimBadgeLabel(12))
        assertTrue(deniedProvider.buildActiveSimSlotMap().isEmpty())
        assertNull(SubscriptionIdExtractor.resolveActiveSimBadgeLabel(12, deniedProvider))
    }

    @Test
    fun `AndroidActiveSimProvider resolves SubscriptionManager active slots accurately and handles missing permission`() {
        val subSlot0: SubscriptionInfo =
            ShadowSubscriptionManager.SubscriptionInfoBuilder
                .newBuilder()
                .setId(22)
                .setSimSlotIndex(0)
                .setCarrierName("Jio")
                .setDisplayName("Jio")
                .buildSubscriptionInfo()
        val subSlot1: SubscriptionInfo =
            ShadowSubscriptionManager.SubscriptionInfoBuilder
                .newBuilder()
                .setId(11)
                .setSimSlotIndex(1)
                .setCarrierName("Airtel")
                .setDisplayName("Airtel")
                .buildSubscriptionInfo()

        shadowOf(subscriptionManager).setActiveSubscriptionInfos(subSlot1, subSlot0)

        // Denied permission -> returns null, never guesses
        shadowOf(app).denyPermissions(Manifest.permission.READ_PHONE_STATE)
        assertNull(androidProvider.resolveSimSlotNumber(22))
        assertNull(androidProvider.resolveSimBadgeLabel(11))

        // Granted permission -> resolves real physical slot numbers
        shadowOf(app).grantPermissions(Manifest.permission.READ_PHONE_STATE)
        assertEquals(1, androidProvider.resolveSimSlotNumber(22))
        assertEquals(2, androidProvider.resolveSimSlotNumber(11))
        assertEquals("SIM 1", androidProvider.resolveSimBadgeLabel(22))
        assertEquals("SIM 2", androidProvider.resolveSimBadgeLabel(11))
        assertEquals("SIM 1 · Jio", androidProvider.resolveSimBadgeLabel(22, includeCarrier = true))
        assertEquals("SIM 2 · Airtel", androidProvider.resolveSimBadgeLabel(11, includeCarrier = true))
        assertNull(androidProvider.resolveSimBadgeLabel(99))
    }
}
