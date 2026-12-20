package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPrimaryButton
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Inbox repository exposing strictly `PROVIDER_BACKED` visible chats (`SPEC.md` Section 4.1).
 * `VAULT_OWNED` and `TRASH_OWNED` records are excluded at the Room query level.
 */
@Singleton
class InboxMessagesRepository
    @Inject
    constructor(
        private val dao: VaultTrashDao,
    ) {
        fun observeVisibleInboxMessages(): Flow<List<MessageMetaRecord>> =
            dao
                .observeMessagesByState(MessageStorageState.PROVIDER_BACKED)
                .map { rows -> rows.map { it.toDomainModel() } }
                .distinctUntilChanged()

        suspend fun getVisibleInboxMessages(): List<MessageMetaRecord> =
            dao
                .getMessagesByState(MessageStorageState.PROVIDER_BACKED)
                .map { it.toDomainModel() }

        /**
         * Removes any orphaned `vaulted_thread_rule` rows matching the original thread ID,
         * restored thread ID, or normalized sender address after unvaulting/offboarding so
         * future incoming messages from the sender do not re-vault or stay muted.
         */
        suspend fun cleanupVaultedThreadRulesForUnvaultedThread(
            originalThreadId: Long? = null,
            restoredThreadId: Long? = null,
            senderAddress: String? = null,
        ): Int {
            val targetThreadIds =
                buildSet {
                    if (originalThreadId != null && originalThreadId > 0L) add(originalThreadId)
                    if (restoredThreadId != null && restoredThreadId > 0L) add(restoredThreadId)
                }
            val trimmedSender = senderAddress.orEmpty().trim()
            val normalizedSender =
                if (trimmedSender.isNotEmpty()) {
                    SenderAddressNormalizer.DEFAULT.normalize(trimmedSender)
                } else {
                    ""
                }
            val rulesToDelete =
                dao.getAllVaultedThreads().filter { rule ->
                    matchesUnvaultTarget(
                        rule = rule,
                        targetThreadIds = targetThreadIds,
                        trimmedSender = trimmedSender,
                        normalizedSender = normalizedSender,
                    )
                }
            var deletedCount = 0
            for (rule in rulesToDelete) {
                dao.deleteVaultedThread(rule.threadId)
                deletedCount += 1
            }
            for (threadId in targetThreadIds) {
                if (rulesToDelete.none { it.threadId == threadId }) {
                    dao.deleteVaultedThread(threadId)
                }
            }
            return deletedCount
        }

        private fun matchesUnvaultTarget(
            rule: com.mysmsapp.privatesms.core.database.VaultedThreadEntity,
            targetThreadIds: Set<Long>,
            trimmedSender: String,
            normalizedSender: String,
        ): Boolean {
            if (rule.threadId in targetThreadIds) return true
            val ruleAddress = rule.normalizedAddressKey.trim()
            if (trimmedSender.isEmpty() || ruleAddress.isEmpty()) return false
            if (ruleAddress.equals(trimmedSender, ignoreCase = true)) return true
            if (normalizedSender.isEmpty()) return false
            return ruleAddress.equals(normalizedSender, ignoreCase = true) ||
                SenderAddressNormalizer.DEFAULT.normalize(ruleAddress) == normalizedSender
        }
    }

/**
 * Role banner displayed in Inbox and Settings (`SPEC.md` Section 4.1 & Requirement 8):
 * - When no longer the default SMS app, explains that live SMS/MMS sync is paused and offers
 *   one-tap re-enable while confirming encrypted Vault/Recycle Bin data remains safe.
 * - When active as default SMS app and hidden items exist, provides direct entry to the guided
 *   "Restore hidden messages before switching default SMS app" offboarding flow.
 */
@Composable
fun DefaultSmsRoleBanner(
    isDefaultSmsApp: Boolean,
    inventory: VaultTrashInventory,
    onOpenGuidedOffboarding: () -> Unit,
    onRequestDefaultSmsRole: () -> Unit,
    modifier: Modifier = Modifier,
    isInventoryLoading: Boolean = false,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    if (!isDefaultSmsApp) {
        val showHiddenInventoryDetails = !isInventoryLoading && inventory.hasHiddenItems
        Surface(
            modifier =
                modifier
                    .fillMaxWidth()
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("role_banner_not_default"),
            shape = MaterialTheme.shapes.medium,
            color = extended.secondaryFixed.copy(alpha = 0.45f),
            border = BorderStroke(1.dp, extended.controlBorder),
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.WarningAmber,
                        contentDescription = null,
                        tint = extended.onSecondaryFixedVariant,
                    )
                    SectionHeader(
                        title = stringResource(R.string.role_banner_inactive_title),
                        style = MaterialTheme.typography.headlineSmall,
                        color = extended.onSecondaryFixed,
                    )
                }
                Text(
                    text =
                        if (showHiddenInventoryDetails) {
                            stringResource(
                                R.string.role_banner_inactive_with_hidden_body,
                                inventory.totalHiddenMessageCount,
                            )
                        } else {
                            stringResource(R.string.role_banner_inactive_body)
                        },
                    style = MaterialTheme.typography.bodySmall,
                    color = extended.onSecondaryFixedVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PrivateSmsPrimaryButton(
                        onClick = onRequestDefaultSmsRole,
                        shape = MaterialTheme.shapes.medium,
                    ) {
                        Text(text = stringResource(R.string.role_banner_set_default_cta))
                    }
                    if (showHiddenInventoryDetails) {
                        TextButton(
                            onClick = onOpenGuidedOffboarding,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.role_banner_review_hidden_cta),
                                color = extended.onSecondaryFixedVariant,
                            )
                        }
                    }
                }
            }
        }
    } else if (!isInventoryLoading && inventory.hasHiddenItems) {
        var isExpanded by rememberSaveable { mutableStateOf(false) }
        val toggleLabel =
            stringResource(
                if (isExpanded) {
                    R.string.role_banner_switch_guard_collapse_cd
                } else {
                    R.string.role_banner_switch_guard_expand_cd
                },
            )
        Surface(
            modifier =
                modifier
                    .fillMaxWidth()
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("role_banner_offboarding_guard"),
            shape = MaterialTheme.shapes.medium,
            color = extended.secondaryFixed.copy(alpha = 0.35f),
            border = BorderStroke(1.dp, extended.controlBorder),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                FlowRow(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .padding(start = 12.dp, end = 4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .clickable(
                                    role = Role.Button,
                                    onClickLabel = toggleLabel,
                                    onClick = { isExpanded = !isExpanded },
                                ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.SwapHoriz,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = extended.onSecondaryFixedVariant,
                        )
                        Text(
                            text =
                                stringResource(
                                    R.string.role_banner_switch_guard_compact_summary,
                                    inventory.vaultConversationCount,
                                    inventory.recycleBinMessageCount,
                                ),
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                            color = extended.onSecondaryFixed,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(
                            onClick = onOpenGuidedOffboarding,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("role_banner_open_offboarding_btn"),
                        ) {
                            Text(
                                text = stringResource(R.string.role_banner_switch_guard_action),
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(
                            onClick = { isExpanded = !isExpanded },
                            modifier =
                                Modifier
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("role_banner_offboarding_toggle_btn"),
                        ) {
                            Icon(
                                imageVector = if (isExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                contentDescription = toggleLabel,
                                tint = extended.onSecondaryFixedVariant,
                            )
                        }
                    }
                }
                AnimatedVisibility(visible = isExpanded) {
                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = 12.dp, bottom = 10.dp)
                                .testTag("role_banner_offboarding_details"),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        SectionHeader(
                            title = stringResource(R.string.role_banner_switch_guard_title),
                            style = MaterialTheme.typography.labelLarge,
                            color = extended.onSecondaryFixed,
                        )
                        Text(
                            text =
                                stringResource(
                                    R.string.role_banner_switch_guard_subtitle,
                                    inventory.vaultConversationCount,
                                    inventory.recycleBinMessageCount,
                                ),
                            style = MaterialTheme.typography.bodySmall,
                            color = extended.onSecondaryFixedVariant,
                        )
                    }
                }
            }
        }
    }
}
