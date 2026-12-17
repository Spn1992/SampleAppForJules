package com.mysmsapp.privatesms

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.OtpCodeExtractor
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import kotlinx.coroutines.delay

const val RECENT_OTP_WINDOW_MILLIS: Long = 10L * 60L * 1000L
internal const val RECENT_OTP_REFRESH_INTERVAL_MS: Long = 30_000L

object RecentOtpsTestTags {
    const val STRIP = "inbox_recent_otps_strip"
    const val HEADER = "inbox_recent_otps_header"

    fun card(threadKey: String): String = "recent_otp_card_$threadKey"

    fun copyButton(threadKey: String): String = "recent_otp_copy_btn_$threadKey"
}

data class RecentOtpItem(
    val threadKey: String,
    val senderTitle: String,
    val code: String,
    val receivedEpochMs: Long,
)

/**
 * Derives deduplicated fresh OTP cards in memory from active [InboxThreadSummary] entries
 * received within [windowMillis] (default 10 minutes), sorted newest first.
 */
fun deriveRecentOtpItems(
    threads: List<InboxThreadSummary>,
    nowEpochMs: Long,
    windowMillis: Long = RECENT_OTP_WINDOW_MILLIS,
): List<RecentOtpItem> {
    val seenKeys = mutableSetOf<String>()
    return threads
        .asSequence()
        .filter { !it.isArchived }
        .filter { thread ->
            val ageMs = nowEpochMs - thread.timestampEpochMs
            ageMs in 0L..windowMillis
        }.sortedByDescending { it.timestampEpochMs }
        .mapNotNull { thread ->
            val code =
                if (thread.isOtp || OtpCodeExtractor.isOtpMessage(thread.snippet)) {
                    OtpCodeExtractor.extractOtpCode(thread.snippet)
                } else {
                    null
                }
            if (code == null) {
                null
            } else {
                val dedupeKey = "${thread.displayTitle.lowercase()}:$code"
                if (seenKeys.add(dedupeKey)) {
                    RecentOtpItem(
                        threadKey = thread.threadKey,
                        senderTitle = thread.displayTitle,
                        code = code,
                        receivedEpochMs = thread.timestampEpochMs,
                    )
                } else {
                    null
                }
            }
        }.toList()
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
 * so parent inbox composables do not recompose on timer ticks, and derives OTP cards once per
 * `(threads, nowEpochMs)` update.
 */
@Composable
internal fun RecentOtpsSection(
    threads: List<InboxThreadSummary>,
    enabled: Boolean,
    onCopyOtp: (RecentOtpItem) -> Unit,
    nowEpochMsProvider: () -> Long = { System.currentTimeMillis() },
    modifier: Modifier = Modifier,
) {
    if (!enabled) return

    var nowEpochMs by remember(threads, nowEpochMsProvider) { mutableStateOf(nowEpochMsProvider()) }
    val items =
        remember(threads, nowEpochMs) {
            deriveRecentOtpItems(threads = threads, nowEpochMs = nowEpochMs)
        }
    val hasActiveOtps = items.isNotEmpty()

    LaunchedEffect(hasActiveOtps, nowEpochMsProvider) {
        if (!hasActiveOtps) return@LaunchedEffect
        while (true) {
            delay(RECENT_OTP_REFRESH_INTERVAL_MS)
            nowEpochMs = nowEpochMsProvider()
        }
    }

    if (!hasActiveOtps) return

    RecentOtpsStrip(
        items = items,
        nowEpochMs = nowEpochMs,
        onCopyOtp = onCopyOtp,
        modifier = modifier,
    )
}

@Composable
internal fun RecentOtpsStrip(
    items: List<RecentOtpItem>,
    nowEpochMs: Long,
    onCopyOtp: (RecentOtpItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return

    FlagSecureScreenEffect(enabled = true)

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(RecentOtpsTestTags.STRIP),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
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
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
            ) {
                Text(
                    text = stringResource(R.string.recent_otps_window_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }

        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(
                items = items,
                key = { "${it.threadKey}_${it.receivedEpochMs}" },
            ) { item ->
                RecentOtpCard(
                    item = item,
                    ageLabel = formatOtpAgeLabel(item.receivedEpochMs, nowEpochMs),
                    onCopyClick = { onCopyOtp(item) },
                )
            }
        }
    }
}

@Composable
private fun RecentOtpCard(
    item: RecentOtpItem,
    ageLabel: String,
    onCopyClick: () -> Unit,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    val senderDescription = stringResource(R.string.recent_otps_sender_cd, item.senderTitle)
    val copyDescription = stringResource(R.string.recent_otps_copy_cd, item.senderTitle)
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, extended.controlBorder),
        modifier =
            Modifier
                .widthIn(min = 216.dp, max = 320.dp)
                .testTag(RecentOtpsTestTags.card(item.threadKey)),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = item.senderTitle,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier =
                        Modifier
                            .weight(1f)
                            .clearAndSetSemantics {
                                contentDescription = senderDescription
                            },
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = ageLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = extended.subtleText,
                    maxLines = 1,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = item.code,
                    style =
                        MaterialTheme.typography.headlineSmall.copy(
                            fontWeight = FontWeight.Bold,
                            fontFeatureSettings = "tnum",
                        ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(modifier = Modifier.width(12.dp))
                Button(
                    onClick = onCopyClick,
                    shape = CircleShape,
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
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
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
