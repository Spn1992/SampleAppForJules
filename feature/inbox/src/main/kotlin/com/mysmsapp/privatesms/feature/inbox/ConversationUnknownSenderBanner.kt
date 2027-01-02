package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity

internal const val UNKNOWN_SENDER_SAFETY_BANNER_TAG = "unknown_sender_safety_banner"
internal const val UNKNOWN_SENDER_SAFETY_BANNER_TEXT_TAG = "unknown_sender_safety_banner_text"
internal const val UNKNOWN_SENDER_SAFETY_BANNER_ADD_CONTACT_TAG = "unknown_sender_safety_banner_add_contact_btn"
internal const val UNKNOWN_SENDER_SAFETY_BANNER_BLOCK_TAG = "unknown_sender_safety_banner_block_btn"
internal const val UNKNOWN_SENDER_SAFETY_BANNER_DISMISS_TAG = "unknown_sender_safety_banner_dismiss_btn"

@Suppress("LongParameterList")
internal fun shouldShowUnknownSenderSafetyBanner(
    hasReadContactsPermission: Boolean,
    canDirectPhoneAction: Boolean,
    isSavedContact: Boolean,
    hasPhishingBanner: Boolean,
    isSpamThread: Boolean,
    isVaultOwnedThread: Boolean,
    isMarkedNotSpam: Boolean,
    isDismissed: Boolean,
    hasInboundMessage: Boolean,
): Boolean =
    hasReadContactsPermission &&
        canDirectPhoneAction &&
        !isSavedContact &&
        !hasPhishingBanner &&
        !isSpamThread &&
        !isVaultOwnedThread &&
        !isMarkedNotSpam &&
        !isDismissed &&
        hasInboundMessage

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UnknownSenderSafetyBanner(
    onAddToContacts: () -> Unit,
    onBlockSender: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val dismissCd = stringResource(R.string.inbox_unknown_sender_banner_dismiss_cd)
    val buttonPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
    AccessibleStatusBanner(
        message = stringResource(R.string.inbox_unknown_sender_banner_message),
        severity = AccessibleStatusBannerSeverity.Info,
        leadingIcon = Icons.Outlined.Info,
        leadingIconContentDescription = stringResource(R.string.inbox_unknown_sender_banner_icon_cd),
        statusTextTestTag = UNKNOWN_SENDER_SAFETY_BANNER_TEXT_TAG,
        actionsContent = {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onAddToContacts,
                    contentPadding = buttonPadding,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(UNKNOWN_SENDER_SAFETY_BANNER_ADD_CONTACT_TAG),
                ) {
                    Text(text = stringResource(R.string.inbox_top_bar_add_to_contacts))
                }
                TextButton(
                    onClick = onBlockSender,
                    contentPadding = buttonPadding,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(UNKNOWN_SENDER_SAFETY_BANNER_BLOCK_TAG),
                ) {
                    Text(
                        text = stringResource(R.string.inbox_banner_block_sender),
                        color = colors.error,
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier =
                        Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag(UNKNOWN_SENDER_SAFETY_BANNER_DISMISS_TAG),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = dismissCd,
                        tint = colors.onSecondaryContainer,
                    )
                }
            }
        },
        modifier = modifier.testTag(UNKNOWN_SENDER_SAFETY_BANNER_TAG),
    )
}
