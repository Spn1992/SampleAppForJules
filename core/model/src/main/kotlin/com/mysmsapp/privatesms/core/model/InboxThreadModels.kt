package com.mysmsapp.privatesms.core.model

/**
 * Filter tabs shown at the top of `InboxHomeScreen` matching the approved Stitch inbox design.
 * Defaults to [ALL_MESSAGES] so every incoming SMS and MMS in Android `TelephonyProvider` is
 * immediately reachable (`SPEC.md` Section 4 Golden Rule).
 */
enum class InboxFilterTab {
    ALL_MESSAGES,
    PERSONAL,
    TRANSACTIONS,
    PROMOTIONS,
    STARRED,
    ARCHIVED,
    ;

    companion object {
        fun fromStorageName(
            raw: String?,
            defaultValue: InboxFilterTab = ALL_MESSAGES,
        ): InboxFilterTab {
            if (raw.isNullOrBlank()) return defaultValue
            return entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: defaultValue
        }
    }
}

/**
 * Configurable swipe gesture actions supported on `InboxThreadRow`.
 * Persisted in `AppMetadataDao` so users can match Microsoft SMS Organizer or Google Messages habits.
 */
enum class InboxSwipeAction {
    OFF,
    PIN,
    MARK_READ_UNREAD,
    ARCHIVE,
    MOVE_TO,
    STAR,
    MUTE,
    SNOOZE,
    MOVE_TO_TRASH,
    ;

    val requiresDefaultSmsRole: Boolean
        get() = this == MARK_READ_UNREAD || this == MOVE_TO_TRASH

    companion object {
        val DEFAULT_LEFT: InboxSwipeAction = MARK_READ_UNREAD
        val DEFAULT_RIGHT: InboxSwipeAction = MOVE_TO

        fun fromStorageName(
            raw: String?,
            defaultValue: InboxSwipeAction,
        ): InboxSwipeAction {
            if (raw.isNullOrBlank()) return defaultValue
            return entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: defaultValue
        }
    }
}

/**
 * Configurable double-tap gesture actions supported on conversation message bubbles.
 * Defaults to [OFF] so single-tap bubble clicks fire without double-tap disambiguation delay
 * on new installs while preserving any explicitly saved preference.
 */
enum class ConversationDoubleTapAction {
    OFF,
    STAR,
    COPY,
    QUICK_REACT,
    REPLY,
    ;

    companion object {
        val DEFAULT: ConversationDoubleTapAction = OFF

        fun fromStorageName(
            raw: String?,
            defaultValue: ConversationDoubleTapAction = DEFAULT,
        ): ConversationDoubleTapAction {
            if (raw.isNullOrBlank()) return defaultValue
            return entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: defaultValue
        }
    }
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
 * Pre-filled recipient, body, and optional MMS attachment URI draft parsed from external
 * `sms:`, `smsto:`, `mms:`, `mmsto:`, or share intents by `ComposeSmsEntryActivity` and
 * forwarded to `:feature:compose` for user-confirmed sending.
 */
data class ComposeDraftPayload(
    val recipients: String,
    val body: String,
    val attachmentUris: List<String> = emptyList(),
)

/**
 * Returns `true` when [snoozedUntilEpochMillis] represents an active snooze strictly in the future
 * relative to [nowEpochMillis].
 */
fun isSnoozeActiveAt(
    snoozedUntilEpochMillis: Long?,
    nowEpochMillis: Long,
): Boolean = snoozedUntilEpochMillis != null && snoozedUntilEpochMillis > nowEpochMillis

/**
 * Computes an overflow-safe, non-negative delay in milliseconds until [snoozedUntilEpochMillis]
 * expires relative to [nowEpochMillis].
 */
fun computeRemainingSnoozeDelayMillis(
    snoozedUntilEpochMillis: Long,
    nowEpochMillis: Long,
): Long {
    if (snoozedUntilEpochMillis <= nowEpochMillis) return 0L
    if (nowEpochMillis < 0L && snoozedUntilEpochMillis > Long.MAX_VALUE + nowEpochMillis) {
        return Long.MAX_VALUE
    }
    return (snoozedUntilEpochMillis - nowEpochMillis).coerceAtLeast(0L)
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
    val contactPhotoUri: String? = null,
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
    val hasAutoPayNotice: Boolean = false,
    val isPinned: Boolean = false,
    val pinnedAtMillis: Long = 0L,
    val isArchived: Boolean = false,
    val isMuted: Boolean = false,
    val snoozedUntilEpochMillis: Long? = null,
    val customFolderName: String? = null,
    val draftPreview: String? = null,
    val hasDraft: Boolean = !draftPreview.isNullOrBlank(),
    val latestMessageId: String? = null,
    val isLatestMessageOutbound: Boolean? = null,
    val failedMessageCount: Int = 0,
) {
    val isUnread: Boolean
        get() = unreadCount > 0

    val hasFailedMessage: Boolean
        get() = failedMessageCount > 0

    fun isSnoozedAt(nowEpochMillis: Long): Boolean = isSnoozeActiveAt(snoozedUntilEpochMillis, nowEpochMillis)

    val isSnoozed: Boolean
        get() = isSnoozedAt(System.currentTimeMillis())

    fun isEffectivelyMutedAt(nowEpochMillis: Long): Boolean {
        val until = snoozedUntilEpochMillis
        if (until != null) {
            return isSnoozeActiveAt(until, nowEpochMillis)
        }
        return isMuted
    }

    val isEffectivelyMuted: Boolean
        get() = isEffectivelyMutedAt(System.currentTimeMillis())

    fun matchesFilter(tab: InboxFilterTab): Boolean =
        when (tab) {
            InboxFilterTab.ALL_MESSAGES -> true
            InboxFilterTab.PERSONAL -> !isArchived && (category == SmsCategory.PERSONAL || category == SmsCategory.GENERAL)
            InboxFilterTab.TRANSACTIONS -> !isArchived && category == SmsCategory.TRANSACTIONS
            InboxFilterTab.PROMOTIONS -> !isArchived && category == SmsCategory.PROMOTIONS
            InboxFilterTab.STARRED -> !isArchived && isStarred
            InboxFilterTab.ARCHIVED -> isArchived
        }

    fun matchesFilter(
        tab: InboxFilterTab,
        unreadOnly: Boolean,
    ): Boolean = matchesFilter(tab) && (!unreadOnly || isUnread)
}
