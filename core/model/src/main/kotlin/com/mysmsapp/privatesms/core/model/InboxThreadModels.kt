package com.mysmsapp.privatesms.core.model

/**
 * Filter tabs shown at the top of `InboxHomeScreen` matching the approved Stitch inbox design.
 * Defaults to [ALL_MESSAGES] so every incoming SMS and MMS in Android `TelephonyProvider` is
 * immediately reachable (`SPEC.md` Section 4 Golden Rule).
 */
enum class InboxFilterTab(val label: String) {
    ALL_MESSAGES("All Messages"),
    PERSONAL("Personal"),
    TRANSACTIONS("Transactions"),
    PROMOTIONS("Promotions"),
    STARRED("Starred"),
}

/**
 * Lifecycle status of an inbound MMS `NotificationInd` / multimedia download in `content://mms`.
 */
enum class MmsDownloadState {
    NOT_APPLICABLE,
    DOWNLOADING,
    RETRYABLE_FAILURE,
    DOWNLOADED,
}

/**
 * Pre-filled recipient and body draft parsed from external `sms:`, `smsto:`, `mms:`, or `mmsto:`
 * intents by `ComposeSmsEntryActivity` and forwarded to `:feature:compose` for user-confirmed sending.
 */
data class ComposeDraftPayload(
    val recipients: String,
    val body: String,
)

/**
 * Extracted one-time password card displayed in the Recent OTPs strip (last 10 minutes).
 * Never auto-copied; user must explicitly tap Copy or Copy & Delete.
 */
data class ExtractedOtp(
    val messageId: String,
    val rawSmsRowId: Long? = null,
    val senderAddress: String,
    val serviceName: String,
    val code: String,
    val formattedCode: String,
    val receivedAtEpochMs: Long,
    val expiresAtEpochMs: Long,
) {
    fun remainingMinutes(nowEpochMs: Long): Int {
        val remainingMs = (expiresAtEpochMs - nowEpochMs).coerceAtLeast(0L)
        return ((remainingMs + 59_999L) / 60_000L).toInt()
    }

    fun isActiveAt(nowEpochMs: Long): Boolean = nowEpochMs <= expiresAtEpochMs
}

/**
 * Smart intelligence badge displayed on conversation thread rows in the Inbox.
 */
enum class ThreadSmartTag(val label: String) {
    PASSBOOK("Passbook"),
    REMINDER("Reminder"),
    BILL("Bill"),
    OTP("OTP"),
}

/**
 * Unified conversation thread summary rendered by `InboxHomeScreen` from Android's
 * `Telephony.Sms.CONTENT_URI` and `Telephony.Mms.CONTENT_URI` providers.
 */
data class InboxThreadSummary(
    val threadKey: String,
    val threadId: Long,
    val senderAddress: String,
    val displayTitle: String,
    val avatarInitials: String,
    val snippet: String,
    val isMms: Boolean,
    val mmsDownloadState: MmsDownloadState = if (isMms) MmsDownloadState.DOWNLOADED else MmsDownloadState.NOT_APPLICABLE,
    val timestampEpochMs: Long,
    val formattedTimestamp: String,
    val unreadCount: Int,
    val simBadgeLabel: String? = null,
    val isOtp: Boolean = false,
    val category: SmsCategory = SmsCategory.PERSONAL,
    val isStarred: Boolean = false,
    val smartTags: List<ThreadSmartTag> = emptyList(),
    val phishingWarningTitle: String? = null,
    val phishingWarningDescription: String? = null,
    val latestMessageId: String? = null,
    val hasAutoPayNotice: Boolean = false,
) {
    val isUnread: Boolean
        get() = unreadCount > 0

    fun matchesFilter(tab: InboxFilterTab): Boolean = when (tab) {
        InboxFilterTab.ALL_MESSAGES -> true
        InboxFilterTab.PERSONAL -> category == SmsCategory.PERSONAL || category == SmsCategory.GENERAL
        InboxFilterTab.TRANSACTIONS -> category == SmsCategory.TRANSACTIONS
        InboxFilterTab.PROMOTIONS -> category == SmsCategory.PROMOTIONS
        InboxFilterTab.STARRED -> isStarred
    }
}
