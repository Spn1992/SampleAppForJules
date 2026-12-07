package com.mysmsapp.privatesms.core.telephony

/**
 * Fail-closed containment gate for default SMS (`RoleManager.ROLE_SMS`) candidacy.
 *
 * Must remain `false` until full Phase 3 SMS/MMS telephony provider & SQLCipher persistence,
 * MMS WAP Push retrieval, and conversation thread views ship (`docs/DEVELOPMENT_STATUS.md`).
 */
object SmsPersistenceCapability {
    const val IS_ENABLED: Boolean = false
}
