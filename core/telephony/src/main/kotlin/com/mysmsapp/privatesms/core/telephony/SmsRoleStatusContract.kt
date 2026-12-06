package com.mysmsapp.privatesms.core.telephony

/**
 * Bootstrap contract for default SMS handler state (Phase 3 implements RoleManager & provider sync).
 * Phase 3 BroadcastReceiver / Service telephony handlers remain intentionally out of scope during root bootstrap.
 */
enum class DefaultSmsRoleState {
    NOT_REQUESTED,
    HELD,
    LOST,
}

interface SmsRoleStatusContract {
    fun currentRoleState(): DefaultSmsRoleState
}
