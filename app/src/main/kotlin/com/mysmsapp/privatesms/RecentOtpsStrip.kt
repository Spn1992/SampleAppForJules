package com.mysmsapp.privatesms

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.MarkEmailRead
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.OtpCodeExtractor
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSingleSelectChipGroup
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveMaxLines
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveTextOverflow
import com.mysmsapp.privatesms.core.designsystem.component.currentChipAvailableWidth
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import kotlinx.coroutines.delay

const val RECENT_OTP_WINDOW_MILLIS: Long = 10L * 60L * 1000L
const val DEFAULT_EXPIRED_OTP_GRACE_MILLIS: Long = 5L * 60L * 1000L
internal const val RECENT_OTP_REFRESH_INTERVAL_MS: Long = 30_000L
internal val MAX_SUPPORTED_OTP_EXPIRY_WINDOW_MILLIS: Long =
    (SUPPORTED_OTP_EXPIRY_MINUTES.maxOrNull() ?: DEFAULT_OTP_EXPIRY_MINUTES).toLong() * 60_000L

object RecentOtpsTestTags {
    const val STRIP = "inbox_recent_otps_strip"
    const val HEADER = "inbox_recent_otps_header"
    const val CARDS_ROW = "inbox_recent_otps_cards_row"
    const val EXPIRY_SELECTOR = "inbox_recent_otps_expiry_selector"
    const val EXPIRY_OPTIONS_ROW = "inbox_recent_otps_expiry_options_row"
    const val CLEAR_EXPIRED_BUTTON = "inbox_recent_otps_clear_expired_btn"

    fun expiryOption(minutes: Int): String = "inbox_recent_otps_expiry_option_${minutes}m"

    fun card(threadKey: String): String = "recent_otp_card_$threadKey"

    fun copyButton(threadKey: String): String = "recent_otp_copy_btn_$threadKey"

    fun markReadButton(threadKey: String): String = "recent_otp_mark_read_btn_$threadKey"

    fun deleteButton(threadKey: String): String = "recent_otp_delete_btn_$threadKey"

    fun expiredBadge(threadKey: String): String = "recent_otp_expired_badge_$threadKey"

    fun senderTarget(threadKey: String): String = "recent_otp_sender_$threadKey"

    fun codeTarget(threadKey: String): String = "recent_otp_code_$threadKey"
}

@Immutable
data class RecentOtpItem(
    val threadKey: String,
    val senderTitle: String,
    val code: String,
    val receivedEpochMs: Long,
    val isExpired: Boolean = false,
    val isUnread: Boolean = false,
    val threadId: Long = -1L,
    val senderAddress: String = "",
    val messageId: String? = null,
)

@Immutable
internal data class RecentOtpCandidate(
    val threadKey: String,
    val senderTitle: String,
    val code: String,
    val dedupeKey: String,
    val receivedEpochMs: Long,
    val isUnread: Boolean,
    val threadId: Long,
    val senderAddress: String,
    val messageId: String?,
    val isFutureAtAnchor: Boolean,
)

/**
 * Stage 1: Scans [threads] once when the thread list or retention bounds change, extracting
 * OTP codes at most once per eligible non-archived thread and returning newest-first candidates
 * bounded by [anchorEpochMs] - [maxRetentionMillis].
 */
internal fun extractRecentOtpCandidates(
    threads: List<InboxThreadSummary>,
    anchorEpochMs: Long,
    maxRetentionMillis: Long,
    otpCodeExtractor: (String) -> String? = OtpCodeExtractor::extractOtpCode,
): List<RecentOtpCandidate> {
    val effectiveRetentionMs = maxRetentionMillis.coerceAtLeast(0L)
    val minTimestampEpochMs = anchorEpochMs - effectiveRetentionMs
    val seenNonFutureKeys = mutableSetOf<String>()
    return threads
        .asSequence()
        .filter { !it.isArchived && it.timestampEpochMs >= minTimestampEpochMs }
        .sortedByDescending { it.timestampEpochMs }
        .mapNotNull { thread ->
            val code = otpCodeExtractor(thread.snippet) ?: return@mapNotNull null
            val dedupeKey = "${thread.displayTitle.lowercase()}:$code"
            val isFutureAtAnchor = thread.timestampEpochMs > anchorEpochMs
            if (!isFutureAtAnchor && !seenNonFutureKeys.add(dedupeKey)) {
                return@mapNotNull null
            }
            RecentOtpCandidate(
                threadKey = thread.threadKey,
                senderTitle = thread.displayTitle,
                code = code,
                dedupeKey = dedupeKey,
                receivedEpochMs = thread.timestampEpochMs,
                isUnread = thread.unreadCount > 0,
                threadId = thread.threadId,
                senderAddress = thread.senderAddress,
                messageId = thread.latestMessageId,
                isFutureAtAnchor = isFutureAtAnchor,
            )
        }.toList()
}

/**
 * Stage 2: Projects pre-extracted newest-first [candidates] against [nowEpochMs],
 * [windowMillis], and [expiredGraceMillis] in a single linear pass, partitioning active
 * OTPs before muted expired OTPs without re-scanning threads or re-running regex extraction.
 */
internal fun projectRecentOtpItems(
    candidates: List<RecentOtpCandidate>,
    nowEpochMs: Long,
    windowMillis: Long = RECENT_OTP_WINDOW_MILLIS,
    expiredGraceMillis: Long = 0L,
): List<RecentOtpItem> {
    if (candidates.isEmpty()) return emptyList()
    val effectiveWindowMs = windowMillis.coerceAtLeast(0L)
    val effectiveGraceMs = expiredGraceMillis.coerceAtLeast(0L)
    val maxRetentionMs = effectiveWindowMs + effectiveGraceMs
    val hasFutureCandidates = candidates.any { it.isFutureAtAnchor }
    val seenKeys = if (hasFutureCandidates) mutableSetOf<String>() else null
    val activeItems = mutableListOf<RecentOtpItem>()
    val expiredItems = mutableListOf<RecentOtpItem>()
    for (candidate in candidates) {
        val ageMs = nowEpochMs - candidate.receivedEpochMs
        if (ageMs !in 0L..maxRetentionMs) continue
        if (seenKeys != null && !seenKeys.add(candidate.dedupeKey)) continue
        val isExpired = ageMs > effectiveWindowMs
        val item =
            RecentOtpItem(
                threadKey = candidate.threadKey,
                senderTitle = candidate.senderTitle,
                code = candidate.code,
                receivedEpochMs = candidate.receivedEpochMs,
                isExpired = isExpired,
                isUnread = candidate.isUnread,
                threadId = candidate.threadId,
                senderAddress = candidate.senderAddress,
                messageId = candidate.messageId,
            )
        if (isExpired) {
            expiredItems.add(item)
        } else {
            activeItems.add(item)
        }
    }
    return if (expiredItems.isEmpty()) {
        activeItems
    } else {
        activeItems + expiredItems
    }
}

/**
 * Derives deduplicated OTP cards in memory from active [InboxThreadSummary] entries
 * received within [windowMillis] (active) and optionally within an additional
 * [expiredGraceMillis] window (marked [RecentOtpItem.isExpired] = `true` so they render
 * muted/greyed before removal). Active OTPs sort before expired OTPs, each newest first.
 */
fun deriveRecentOtpItems(
    threads: List<InboxThreadSummary>,
    nowEpochMs: Long,
    windowMillis: Long = RECENT_OTP_WINDOW_MILLIS,
    expiredGraceMillis: Long = 0L,
): List<RecentOtpItem> {
    val effectiveWindowMs = windowMillis.coerceAtLeast(0L)
    val effectiveGraceMs = expiredGraceMillis.coerceAtLeast(0L)
    val candidates =
        extractRecentOtpCandidates(
            threads = threads,
            anchorEpochMs = nowEpochMs,
            maxRetentionMillis = effectiveWindowMs + effectiveGraceMs,
        )
    return projectRecentOtpItems(
        candidates = candidates,
        nowEpochMs = nowEpochMs,
        windowMillis = effectiveWindowMs,
        expiredGraceMillis = effectiveGraceMs,
    )
}

@Composable
private fun formatOtpAgeLabel(
    receivedEpochMs: Long,
    nowEpochMs: Long,
): String {
    val elapsedMinutes = ((nowEpochMs - receivedEpochMs).coerceAtLeast(0L)) / 60_000L
    return when {
        elapsedMinutes <= 0L -> stringResource(R.string.recent_otps_just_now)
        else -> stringResource(R.string.recent_otps_minutes_ago, elapsedMinutes)
    }
}

/**
 * Self-contained Recent OTPs section that scopes the 30-second age refresh ticker locally
 * so parent inbox composables do not recompose on timer ticks, extracts OTP candidates once
 * per `(threads, retentionBounds)` update, and projects expiry state in O(K) per timer tick.
 */
@Composable
internal fun RecentOtpsSection(
    threads: List<InboxThreadSummary>,
    onCopyOtp: (RecentOtpItem) -> Unit,
    onMarkOtpRead: ((RecentOtpItem) -> Unit)? = null,
    onDeleteOtp: ((RecentOtpItem) -> Unit)? = null,
    onOpenOtpThread: ((RecentOtpItem) -> Unit)? = null,
    onClearExpiredOtps: ((List<RecentOtpItem>) -> Unit)? = null,
    clearExpiredEnabled: Boolean = true,
    expiryMinutes: Int = DEFAULT_OTP_EXPIRY_MINUTES,
    expiredGraceMillis: Long = DEFAULT_EXPIRED_OTP_GRACE_MILLIS,
    onSelectExpiryMinutes: ((Int) -> Unit)? = null,
    nowEpochMsProvider: () -> Long = { System.currentTimeMillis() },
    modifier: Modifier = Modifier,
) {
    val normalizedExpiryMinutes = remember(expiryMinutes) { normalizeOtpExpiryMinutes(expiryMinutes) }
    val expiryWindowMillis = normalizedExpiryMinutes.toLong() * 60_000L
    val effectiveGraceMillis = expiredGraceMillis.coerceAtLeast(0L)
    val candidateRetentionMillis = MAX_SUPPORTED_OTP_EXPIRY_WINDOW_MILLIS + effectiveGraceMillis
    val initialNowEpochMs = remember(threads, candidateRetentionMillis) { nowEpochMsProvider() }
    var nowEpochMs by remember(threads, nowEpochMsProvider) { mutableLongStateOf(nowEpochMsProvider()) }
    val candidates =
        remember(threads, initialNowEpochMs, candidateRetentionMillis) {
            extractRecentOtpCandidates(
                threads = threads,
                anchorEpochMs = initialNowEpochMs,
                maxRetentionMillis = candidateRetentionMillis,
            )
        }
    val items =
        remember(candidates, nowEpochMs, expiryWindowMillis, effectiveGraceMillis) {
            projectRecentOtpItems(
                candidates = candidates,
                nowEpochMs = nowEpochMs,
                windowMillis = expiryWindowMillis,
                expiredGraceMillis = effectiveGraceMillis,
            )
        }
    val hasVisibleOtps = items.isNotEmpty()

    LaunchedEffect(hasVisibleOtps, nowEpochMsProvider) {
        if (!hasVisibleOtps) return@LaunchedEffect
        while (true) {
            delay(RECENT_OTP_REFRESH_INTERVAL_MS)
            nowEpochMs = nowEpochMsProvider()
        }
    }

    if (!hasVisibleOtps) return

    RecentOtpsStrip(
        items = items,
        nowEpochMs = nowEpochMs,
        expiryMinutes = normalizedExpiryMinutes,
        onSelectExpiryMinutes = onSelectExpiryMinutes,
        onCopyOtp = onCopyOtp,
        onMarkOtpRead = onMarkOtpRead,
        onDeleteOtp = onDeleteOtp,
        onOpenOtpThread = onOpenOtpThread,
        onClearExpiredOtps = onClearExpiredOtps,
        clearExpiredEnabled = clearExpiredEnabled,
        modifier = modifier,
    )
}

@Composable
internal fun RecentOtpsStrip(
    items: List<RecentOtpItem>,
    nowEpochMs: Long,
    onCopyOtp: (RecentOtpItem) -> Unit,
    onMarkOtpRead: ((RecentOtpItem) -> Unit)? = null,
    onDeleteOtp: ((RecentOtpItem) -> Unit)? = null,
    onOpenOtpThread: ((RecentOtpItem) -> Unit)? = null,
    onClearExpiredOtps: ((List<RecentOtpItem>) -> Unit)? = null,
    clearExpiredEnabled: Boolean = true,
    expiryMinutes: Int = DEFAULT_OTP_EXPIRY_MINUTES,
    onSelectExpiryMinutes: ((Int) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return

    FlagSecureScreenEffect(enabled = true)
    var showExpiryOptions by rememberSaveable { mutableStateOf(false) }
    val expiredItems = remember(items) { items.filter { it.isExpired } }

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(RecentOtpsTestTags.STRIP),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FlowRow(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.recent_otps_header),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                modifier =
                    Modifier
                        .semantics { heading() }
                        .testTag(RecentOtpsTestTags.HEADER),
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (expiredItems.isNotEmpty() && onClearExpiredOtps != null) {
                    val clearExpiredCd =
                        pluralStringResource(
                            R.plurals.recent_otps_clear_expired_cd,
                            expiredItems.size,
                            expiredItems.size,
                        )
                    TextButton(
                        onClick = { onClearExpiredOtps(expiredItems) },
                        enabled = clearExpiredEnabled,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .semantics { contentDescription = clearExpiredCd }
                                .testTag(RecentOtpsTestTags.CLEAR_EXPIRED_BUTTON),
                    ) {
                        Text(
                            text = stringResource(R.string.recent_otps_clear_expired),
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        )
                    }
                }
                OtpExpiryWindowPill(
                    expiryMinutes = expiryMinutes,
                    interactive = onSelectExpiryMinutes != null,
                    expanded = showExpiryOptions,
                    onClick = { showExpiryOptions = !showExpiryOptions },
                )
            }
        }

        if (showExpiryOptions && onSelectExpiryMinutes != null) {
            OtpExpiryOptionsRow(
                selectedMinutes = expiryMinutes,
                onSelectMinutes = { chosen ->
                    onSelectExpiryMinutes(chosen)
                    showExpiryOptions = false
                },
            )
        }

        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.testTag(RecentOtpsTestTags.CARDS_ROW),
        ) {
            items(
                items = items,
                key = { "${it.threadKey}_${it.receivedEpochMs}" },
            ) { item ->
                val onCopyClick = remember(item, onCopyOtp) { { onCopyOtp(item) } }
                val onMarkReadClick =
                    remember(item, onMarkOtpRead) {
                        onMarkOtpRead?.let { handler -> { handler(item) } }
                    }
                val onDeleteClick =
                    remember(item, onDeleteOtp) {
                        onDeleteOtp?.let { handler -> { handler(item) } }
                    }
                val onOpenThreadClick =
                    remember(item, onOpenOtpThread) {
                        onOpenOtpThread?.let { handler -> { handler(item) } }
                    }
                RecentOtpCard(
                    item = item,
                    ageLabel = formatOtpAgeLabel(item.receivedEpochMs, nowEpochMs),
                    onCopyClick = onCopyClick,
                    onMarkReadClick = onMarkReadClick,
                    onDeleteClick = onDeleteClick,
                    onOpenThreadClick = onOpenThreadClick,
                )
            }
        }
    }
}

@Composable
private fun OtpExpiryWindowPill(
    expiryMinutes: Int,
    interactive: Boolean,
    expanded: Boolean = false,
    onClick: () -> Unit,
) {
    val pillLabel = stringResource(R.string.recent_otps_window_minutes, expiryMinutes)
    val selectorCd = stringResource(R.string.recent_otps_window_selector_cd, expiryMinutes)
    val expandedStateText =
        stringResource(
            if (expanded) {
                R.string.recent_otps_window_expanded_state
            } else {
                R.string.recent_otps_window_collapsed_state
            },
        )
    val baseModifier =
        if (interactive) {
            Modifier
                .heightIn(min = 48.dp)
                .clickable(
                    role = Role.Button,
                    onClick = onClick,
                ).semantics {
                    contentDescription = selectorCd
                    stateDescription = expandedStateText
                }.testTag(RecentOtpsTestTags.EXPIRY_SELECTOR)
        } else {
            Modifier.testTag(RecentOtpsTestTags.EXPIRY_SELECTOR)
        }
    Box(
        contentAlignment = Alignment.Center,
        modifier = baseModifier,
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
        ) {
            Text(
                text = pillLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun OtpExpiryOptionsRow(
    selectedMinutes: Int,
    onSelectMinutes: (Int) -> Unit,
) {
    PrivateSmsSingleSelectChipGroup(
        items = SUPPORTED_OTP_EXPIRY_MINUTES,
        key = { it },
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalSpacing = 8.dp,
        modifier = Modifier.testTag(RecentOtpsTestTags.EXPIRY_OPTIONS_ROW),
    ) { optionMinutes ->
        val optionCd = stringResource(R.string.recent_otps_window_option_cd, optionMinutes)
        RadioChip(
            selected = optionMinutes == selectedMinutes,
            onClick = { onSelectMinutes(optionMinutes) },
            label = {
                Text(
                    text = stringResource(R.string.recent_otps_window_option_minutes, optionMinutes),
                    style = MaterialTheme.typography.labelMedium,
                )
            },
            modifier =
                Modifier
                    .semantics { contentDescription = optionCd }
                    .testTag(RecentOtpsTestTags.expiryOption(optionMinutes)),
        )
    }
}

@Composable
private fun RecentOtpCard(
    item: RecentOtpItem,
    ageLabel: String,
    onCopyClick: () -> Unit,
    onMarkReadClick: (() -> Unit)? = null,
    onDeleteClick: (() -> Unit)? = null,
    onOpenThreadClick: (() -> Unit)? = null,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    val expired = item.isExpired
    val senderDescription = stringResource(R.string.recent_otps_sender_cd, item.senderTitle)
    val copyDescription =
        if (expired) {
            stringResource(R.string.recent_otps_expired_copy_cd, item.senderTitle)
        } else {
            stringResource(R.string.recent_otps_copy_cd, item.senderTitle)
        }
    val markReadDescription = stringResource(R.string.recent_otps_mark_read_cd, item.senderTitle)
    val deleteDescription = stringResource(R.string.recent_otps_delete_cd, item.senderTitle)
    val openThreadLabel = stringResource(R.string.recent_otps_open_thread_label)
    val expiredStateCd = stringResource(R.string.recent_otps_expired_state_cd)
    val cardContainerColor =
        if (expired) {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        } else {
            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
        }
    val cardBorderColor = extended.controlBorder
    val primaryTextColor =
        if (expired) {
            MaterialTheme.colorScheme.onSurfaceVariant
        } else {
            MaterialTheme.colorScheme.onSurface
        }
    val availableCardWidth = (currentChipAvailableWidth() - 32.dp).coerceIn(216.dp, 320.dp)
    val cardBaseModifier =
        Modifier
            .widthIn(min = 216.dp, max = availableCardWidth)
            .semantics {
                if (expired) {
                    stateDescription = expiredStateCd
                }
            }.testTag(RecentOtpsTestTags.card(item.threadKey))

    Surface(
        shape = MaterialTheme.shapes.large,
        color = cardContainerColor,
        border = BorderStroke(1.dp, cardBorderColor),
        modifier = cardBaseModifier,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    contentAlignment = Alignment.CenterStart,
                    modifier =
                        Modifier
                            .let { base ->
                                if (onOpenThreadClick != null) {
                                    base
                                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                        .clickable(
                                            role = Role.Button,
                                            onClickLabel = openThreadLabel,
                                            onClick = onOpenThreadClick,
                                        )
                                } else {
                                    base
                                }
                            }.testTag(RecentOtpsTestTags.senderTarget(item.threadKey)),
                ) {
                    Text(
                        text = item.senderTitle,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = primaryTextColor,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier =
                            Modifier.clearAndSetSemantics {
                                contentDescription = senderDescription
                            },
                    )
                }
                if (expired) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.testTag(RecentOtpsTestTags.expiredBadge(item.threadKey)),
                    ) {
                        Text(
                            text = stringResource(R.string.recent_otps_expired_label),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                } else {
                    Text(
                        text = ageLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = extended.subtleText,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.Start),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    contentAlignment = Alignment.CenterStart,
                    modifier =
                        Modifier
                            .let { base ->
                                if (onOpenThreadClick != null) {
                                    base
                                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                        .clickable(
                                            role = Role.Button,
                                            onClickLabel = openThreadLabel,
                                            onClick = onOpenThreadClick,
                                        )
                                } else {
                                    base
                                }
                            }.testTag(RecentOtpsTestTags.codeTarget(item.threadKey)),
                ) {
                    Text(
                        text = item.code,
                        style =
                            MaterialTheme.typography.headlineSmall.copy(
                                fontWeight = FontWeight.Bold,
                                fontFeatureSettings = "tnum",
                                textDecoration = if (expired) TextDecoration.LineThrough else TextDecoration.None,
                            ),
                        color = primaryTextColor,
                        maxLines = adaptiveMaxLines(),
                        overflow = adaptiveTextOverflow(),
                    )
                }
                Button(
                    onClick = onCopyClick,
                    enabled = !expired,
                    shape = CircleShape,
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                            disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                            disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                        ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .semantics {
                                contentDescription = copyDescription
                            }.testTag(RecentOtpsTestTags.copyButton(item.threadKey)),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.action_copy),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (onMarkReadClick != null && item.isUnread) {
                    IconButton(
                        onClick = onMarkReadClick,
                        modifier =
                            Modifier
                                .size(48.dp)
                                .semantics {
                                    contentDescription = markReadDescription
                                }.testTag(RecentOtpsTestTags.markReadButton(item.threadKey)),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.MarkEmailRead,
                            contentDescription = null,
                            tint = primaryTextColor,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                if (onDeleteClick != null) {
                    IconButton(
                        onClick = onDeleteClick,
                        modifier =
                            Modifier
                                .size(48.dp)
                                .semantics {
                                    contentDescription = deleteDescription
                                }.testTag(RecentOtpsTestTags.deleteButton(item.threadKey)),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }
}
