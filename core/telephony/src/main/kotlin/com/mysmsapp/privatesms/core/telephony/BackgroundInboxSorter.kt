package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import android.provider.Telephony
import com.mysmsapp.privatesms.core.model.InboxSortingState
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Enforces Constraint 4 and SPEC.md Section 4.1:
 * - Never read, modify, or delete messages in the system Telephony provider while onboarding is incomplete.
 * - Immediately stop reading/processing SMS if `RoleManager.ROLE_SMS` is lost.
 */
@Singleton
class TelephonyAccessGuard @Inject constructor(
    private val onboardingStateStore: OnboardingStateStore,
    private val smsRoleController: SmsRoleController,
) {
    /**
     * Governs bulk reading and reconciliation of pre-existing `TelephonyProvider` history.
     * Requires both completed onboarding and active `RoleManager.ROLE_SMS`.
     */
    fun canAccessTelephonyProvider(): Boolean {
        return onboardingStateStore.isOnboardingCompletedSync() &&
            smsRoleController.isSmsRoleHeld()
    }

    /**
     * Governs inbound carrier broadcasts (`SMS_DELIVER`, `WAP_PUSH_DELIVER`) and
     * `ACTION_RESPOND_VIA_MESSAGE` custody. Once Android grants `RoleManager.ROLE_SMS`
     * (even before onboarding step 5 finishes or while DataStore is cold-loading),
     * OS auto-writes are off and `isSmsRoleHeld()` governs intake.
     */
    fun canAcceptInboundCarrierCustody(): Boolean {
        return smsRoleController.isSmsRoleHeld()
    }
}

interface TelephonyInboxCounter {
    suspend fun countInboxMessagesReadOnly(): Int
}

@Singleton
class ContentResolverTelephonyInboxCounter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val accessGuard: TelephonyAccessGuard,
) : TelephonyInboxCounter {

    override suspend fun countInboxMessagesReadOnly(): Int = withContext(Dispatchers.IO) {
        if (!accessGuard.canAccessTelephonyProvider()) {
            throw IllegalStateException(
                "Blocked Telephony provider query while onboarding is incomplete or ROLE_SMS is not held",
            )
        }
        try {
            context.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                arrayOf(Telephony.Sms._ID),
                null,
                null,
                null,
            )?.use { cursor -> cursor.count } ?: 0
        } catch (_: SecurityException) {
            0
        }
    }
}

interface BackgroundInboxSorter {
    val sortingState: StateFlow<InboxSortingState>
    fun syncAuthorizationState()
    fun startInitialSortIfAuthorized()
}

@Singleton
class DefaultBackgroundInboxSorter(
    private val onboardingStateStore: OnboardingStateStore,
    private val smsRoleController: SmsRoleController,
    private val accessGuard: TelephonyAccessGuard,
    private val inboxCounter: TelephonyInboxCounter,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : BackgroundInboxSorter {

    @Inject
    constructor(
        onboardingStateStore: OnboardingStateStore,
        smsRoleController: SmsRoleController,
        accessGuard: TelephonyAccessGuard,
        inboxCounter: TelephonyInboxCounter,
    ) : this(
        onboardingStateStore = onboardingStateStore,
        smsRoleController = smsRoleController,
        accessGuard = accessGuard,
        inboxCounter = inboxCounter,
        ioDispatcher = Dispatchers.IO,
    )

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private var activeSortJob: Job? = null

    private val _sortingState = MutableStateFlow<InboxSortingState>(
        InboxSortingState.BlockedUntilOnboardingComplete,
    )
    override val sortingState: StateFlow<InboxSortingState> = _sortingState.asStateFlow()

    override fun syncAuthorizationState() {
        if (!onboardingStateStore.isOnboardingCompletedSync()) {
            activeSortJob?.cancel()
            activeSortJob = null
            _sortingState.value = InboxSortingState.BlockedUntilOnboardingComplete
            return
        }
        if (!smsRoleController.isSmsRoleHeld()) {
            activeSortJob?.cancel()
            activeSortJob = null
            _sortingState.value = InboxSortingState.PausedDefaultSmsRoleLost
            return
        }
        if (_sortingState.value is InboxSortingState.BlockedUntilOnboardingComplete ||
            _sortingState.value is InboxSortingState.PausedDefaultSmsRoleLost
        ) {
            startInitialSortIfAuthorized()
        }
    }

    override fun startInitialSortIfAuthorized() {
        if (!accessGuard.canAccessTelephonyProvider()) {
            syncAuthorizationState()
            return
        }
        if (activeSortJob?.isActive == true) return

        activeSortJob = scope.launch {
            _sortingState.value = InboxSortingState.SortingInBackground(
                processedMessages = 0,
                totalMessages = 0,
            )
            if (!accessGuard.canAccessTelephonyProvider()) {
                syncAuthorizationState()
                return@launch
            }
            val total = inboxCounter.countInboxMessagesReadOnly()
            if (!accessGuard.canAccessTelephonyProvider()) {
                syncAuthorizationState()
                return@launch
            }
            _sortingState.value = InboxSortingState.SortingInBackground(
                processedMessages = total,
                totalMessages = total,
            )
            _sortingState.value = InboxSortingState.UpToDate(categorizedMessages = total)
        }
    }
}
