package com.mysmsapp.privatesms.core.telephony

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SmsRoleStatusContractTest {
    @Test
    fun `role states enumerate not requested held and lost`() {
        assertEquals(3, DefaultSmsRoleState.entries.size)
    }
}
