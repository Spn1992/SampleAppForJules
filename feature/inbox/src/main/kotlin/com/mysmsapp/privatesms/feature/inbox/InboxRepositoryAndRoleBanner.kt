package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import kotlinx.coroutines.flow.Flow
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

        suspend fun getVisibleInboxMessages(): List<MessageMetaRecord> =
            dao
                .getMessagesByState(MessageStorageState.PROVIDER_BACKED)
                .map { it.toDomainModel() }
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
) {
    val extended = LocalPrivateSmsExtendedColors.current
    if (!isDefaultSmsApp) {
        Surface(
            modifier =
                modifier
                    .fillMaxWidth()
                    .testTag("role_banner_not_default"),
            shape = RoundedCornerShape(12.dp),
            color = extended.secondaryFixed.copy(alpha = 0.45f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.25f)),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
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
                    Text(
                        text = stringResource(R.string.role_banner_inactive_title),
                        style = MaterialTheme.typography.headlineSmall,
                        color = extended.onSecondaryFixed,
                    )
                }
                Text(
                    text =
                        if (inventory.hasHiddenItems) {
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
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onRequestDefaultSmsRole,
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = extended.primaryContainerSolid,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                    ) {
                        Text(text = stringResource(R.string.role_banner_set_default_cta))
                    }
                    if (inventory.hasHiddenItems) {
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
    } else if (inventory.hasHiddenItems) {
        Surface(
            modifier =
                modifier
                    .fillMaxWidth()
                    .testTag("role_banner_offboarding_guard"),
            shape = RoundedCornerShape(12.dp),
            color = extended.secondaryFixed.copy(alpha = 0.35f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.20f)),
        ) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.SwapHoriz,
                        contentDescription = null,
                        tint = extended.onSecondaryFixedVariant,
                    )
                    Column {
                        Text(
                            text = stringResource(R.string.role_banner_switch_guard_title),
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
                TextButton(
                    onClick = onOpenGuidedOffboarding,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("role_banner_open_offboarding_btn"),
                ) {
                    Text(
                        text = stringResource(R.string.role_banner_switch_guard_action),
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}
