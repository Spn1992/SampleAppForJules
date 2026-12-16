package com.mysmsapp.privatesms.core.telephony

import android.telephony.SubscriptionManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DualSimSelectionStateTest {
    private val sim1 =
        ActiveSimSlot(
            subscriptionId = 1,
            simSlotIndex = 0,
            carrierName = "Jio",
            displayName = "Jio 4G",
            isDefaultSms = true,
        )
    private val sim2 =
        ActiveSimSlot(
            subscriptionId = 2,
            simSlotIndex = 1,
            carrierName = "Airtel",
            displayName = "Airtel",
            isDefaultSms = false,
        )

    @Test
    fun `loadInitial picks default SMS sim when permission granted`() {
        val provider =
            object : ActiveSimProvider {
                override fun hasReadPhoneStatePermission(): Boolean = true

                override fun getDefaultSmsSubscriptionId(): Int = 1

                override fun getActiveSims(): List<ActiveSimSlot> = listOf(sim2, sim1)
            }

        val state = DualSimSelectionState.loadInitial(provider)

        assertTrue(state.hasReadPhoneStatePermission)
        assertEquals(2, state.availableSims.size)
        assertEquals(1, state.selectedSubscriptionId)
        assertEquals(sim1, state.selectedSim)
        assertEquals(sim1.chipLabel, state.selectedSimChipLabel)
        assertFalse(state.showSimPermissionRationale)
    }

    @Test
    fun `loadInitial falls back to Default SIM when permission denied`() {
        val provider =
            object : ActiveSimProvider {
                override fun hasReadPhoneStatePermission(): Boolean = false

                override fun getDefaultSmsSubscriptionId(): Int = 1

                override fun getActiveSims(): List<ActiveSimSlot> = listOf(sim1, sim2)
            }

        val state = DualSimSelectionState.loadInitial(provider)

        assertFalse(state.hasReadPhoneStatePermission)
        assertTrue(state.availableSims.isEmpty())
        assertEquals(SubscriptionManager.INVALID_SUBSCRIPTION_ID, state.selectedSubscriptionId)
        assertNull(state.selectedSim)
        assertEquals(DualSimSelectionState.DEFAULT_SIM_LABEL, state.selectedSimChipLabel)
    }

    @Test
    fun `refresh retains manually selected SIM if still active and falls back when removed`() {
        val initial =
            DualSimSelectionState(
                availableSims = listOf(sim1, sim2),
                selectedSubscriptionId = 2,
                hasReadPhoneStatePermission = true,
            )

        val retained = initial.refresh(hasReadPhoneStatePermission = true, availableSims = listOf(sim1, sim2))
        assertEquals(2, retained.selectedSubscriptionId)
        assertEquals(sim2, retained.selectedSim)

        val fallback = retained.refresh(hasReadPhoneStatePermission = true, availableSims = listOf(sim1))
        assertEquals(1, fallback.selectedSubscriptionId)
        assertEquals(sim1, fallback.selectedSim)
    }

    @Test
    fun `permission rationale and result transitions update state cleanly`() {
        val initial = DualSimSelectionState()
        val withRationale = initial.requestPermissionRationale()
        assertTrue(withRationale.showSimPermissionRationale)

        val dismissed = withRationale.dismissPermissionRationale()
        assertFalse(dismissed.showSimPermissionRationale)

        val granted = withRationale.onPermissionResult(granted = true, availableSims = listOf(sim1, sim2))
        assertFalse(granted.showSimPermissionRationale)
        assertTrue(granted.hasReadPhoneStatePermission)
        assertEquals(1, granted.selectedSubscriptionId)

        val selected = granted.selectSim(2)
        assertEquals(2, selected.selectedSubscriptionId)

        val revoked = selected.onPermissionResult(granted = false)
        assertFalse(revoked.showSimPermissionRationale)
        assertFalse(revoked.hasReadPhoneStatePermission)
        assertTrue(revoked.availableSims.isEmpty())
        assertEquals(SubscriptionManager.INVALID_SUBSCRIPTION_ID, revoked.selectedSubscriptionId)
    }
}
