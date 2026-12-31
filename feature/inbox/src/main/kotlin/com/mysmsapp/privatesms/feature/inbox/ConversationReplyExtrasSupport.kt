package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.ContactsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.VoiceTypingSupport
import com.mysmsapp.privatesms.core.designsystem.component.AttachmentPickerMenu
import com.mysmsapp.privatesms.core.designsystem.component.AttachmentPickerMenuTestTags
import com.mysmsapp.privatesms.core.designsystem.component.QuickReplyTemplateStrip
import com.mysmsapp.privatesms.core.designsystem.component.SignaturePreviewRow
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveMaxLines
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveTextOverflow
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
internal fun ConversationQuickReplyToggleButton(
    visible: Boolean,
    expanded: Boolean,
    onClick: () -> Unit,
) {
    if (!visible) return
    val colors = MaterialTheme.colorScheme
    IconButton(
        onClick = onClick,
        modifier =
            Modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .semantics { toggleableState = ToggleableState(expanded) }
                .testTag("conversation_quick_reply_toggle_button"),
    ) {
        Icon(
            imageVector = Icons.Outlined.Bolt,
            contentDescription = stringResource(R.string.inbox_templates_toggle_cd),
            tint = if (expanded) colors.primary else colors.onSurfaceVariant,
        )
    }
}

@Composable
@Suppress("LongParameterList")
internal fun ConversationReplyExtrasSection(
    activeSignature: String?,
    onDisableSignatureClick: (() -> Unit)?,
    showQuickReplyStrip: Boolean,
    quickReplyTemplates: List<String>,
    onSelectTemplate: (String) -> Unit,
    onManageTemplates: (() -> Unit)? = null,
    contextualSmartReplies: List<String> = emptyList(),
    onSelectSmartReply: ((String) -> Unit)? = null,
    quotedReplyTarget: QuotedReplyTarget? = null,
    onDismissQuotedReply: (() -> Unit)? = null,
    editingFailedMessage: EditingFailedMessageTarget? = null,
    onCancelEditFailedMessage: (() -> Unit)? = null,
) {
    if (editingFailedMessage != null && onCancelEditFailedMessage != null) {
        EditingFailedMessageBanner(
            target = editingFailedMessage,
            onDismiss = onCancelEditFailedMessage,
        )
    }
    if (editingFailedMessage == null && quotedReplyTarget != null && onDismissQuotedReply != null) {
        QuotedReplyPreviewBanner(
            target = quotedReplyTarget,
            onDismiss = onDismissQuotedReply,
        )
    }
    if (editingFailedMessage == null && activeSignature != null) {
        SignaturePreviewRow(
            previewText = stringResource(R.string.inbox_signature_preview_format, activeSignature),
            disableActionLabel = stringResource(R.string.inbox_signature_hide_cta),
            previewTestTag = "conversation_signature_preview",
            disableButtonTestTag = "conversation_signature_hide_button",
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            onDisableSignatureClick = onDisableSignatureClick,
        )
    }
    if (contextualSmartReplies.isNotEmpty() && onSelectSmartReply != null) {
        val smartRepliesCd = stringResource(R.string.inbox_smart_replies_cd)
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier =
                Modifier
                    .semantics { contentDescription = smartRepliesCd }
                    .testTag("conversation_smart_reply_strip"),
        ) {
            itemsIndexed(
                items = contextualSmartReplies.take(MAX_CONTEXTUAL_SMART_REPLIES),
                key = { index, reply -> "$index:$reply" },
            ) { index, reply ->
                SuggestionChip(
                    onClick = { onSelectSmartReply(reply) },
                    label = { Text(reply) },
                    border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("conversation_smart_reply_chip_$index"),
                )
            }
        }
    }
    if (showQuickReplyStrip && (quickReplyTemplates.isNotEmpty() || onManageTemplates != null)) {
        QuickReplyTemplateStrip(
            templates = quickReplyTemplates,
            onSelectTemplate = onSelectTemplate,
            stripTestTag = "conversation_quick_reply_strip",
            chipTestTag = { index -> "conversation_quick_reply_chip_$index" },
            onManageTemplates = onManageTemplates,
            manageChipTestTag = "conversation_quick_reply_manage_chip",
            maxTemplatesHeight = 144.dp,
        )
    }
}

@Composable
internal fun ReplyContextBanner(
    headerText: String,
    bodyText: String,
    accentColor: Color,
    dismissContentDescription: String,
    bannerTestTag: String,
    dismissButtonTestTag: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalPrivateSmsExtendedColors.current

    Surface(
        color = colors.surfaceContainerHigh,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, extended.controlBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(bannerTestTag),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min)
                    .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier =
                    Modifier
                        .width(3.dp)
                        .fillMaxHeight()
                        .clip(MaterialTheme.shapes.extraSmall)
                        .background(accentColor),
            )
            Column(
                modifier =
                    Modifier
                        .weight(1f)
                        .semantics(mergeDescendants = true) {
                            liveRegion = LiveRegionMode.Polite
                        },
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = headerText,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = accentColor,
                    maxLines = adaptiveMaxLines(standardMaxLines = 1),
                    overflow = adaptiveTextOverflow(),
                )
                Text(
                    text = bodyText,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = adaptiveMaxLines(standardMaxLines = 2),
                    overflow = adaptiveTextOverflow(),
                )
            }
            IconButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag(dismissButtonTestTag),
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = dismissContentDescription,
                    tint = colors.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
internal fun EditingFailedMessageBanner(
    target: EditingFailedMessageTarget,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ReplyContextBanner(
        headerText = stringResource(R.string.inbox_edit_failed_banner_title),
        bodyText = target.originalBody,
        accentColor = MaterialTheme.colorScheme.error,
        dismissContentDescription = stringResource(R.string.inbox_edit_failed_cancel_cd),
        bannerTestTag = "conversation_edit_failed_banner",
        dismissButtonTestTag = "conversation_edit_failed_dismiss_button",
        onDismiss = onDismiss,
        modifier = modifier,
    )
}

internal enum class PendingInboxContactAction {
    NONE,
    ATTACH_VCARD,
    INSERT_TEXT,
}

private val ConversationAttachMenuTestTags =
    AttachmentPickerMenuTestTags(
        media = "conversation_attach_menu_media",
        contact = "conversation_attach_menu_contact",
        files = "conversation_attach_menu_files",
        contactText = "conversation_attach_menu_contact_text",
    )

@Composable
internal fun ConversationAttachPickerMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    onFallbackAttachClick: () -> Unit,
    onAttachVisualMediaClick: (() -> Unit)?,
    onAttachContactClick: (() -> Unit)?,
    onAttachDocumentClick: (() -> Unit)?,
    onInsertContactTextClick: (() -> Unit)? = null,
    isSubjectFieldVisible: Boolean = false,
    hasSubjectText: Boolean = false,
    onToggleSubjectField: (() -> Unit)? = null,
) {
    AttachmentPickerMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        onFallbackAttachClick = onFallbackAttachClick,
        onAttachVisualMediaClick = onAttachVisualMediaClick,
        onAttachContactClick = onAttachContactClick,
        onAttachDocumentClick = onAttachDocumentClick,
        testTags = ConversationAttachMenuTestTags,
        onInsertContactTextClick = onInsertContactTextClick,
        extraItems =
            onToggleSubjectField?.let { toggleSubject ->
                {
                    DropdownMenuItem(
                        text = {
                            Text(
                                text =
                                    stringResource(
                                        when {
                                            isSubjectFieldVisible && hasSubjectText ->
                                                R.string.inbox_menu_remove_subject
                                            isSubjectFieldVisible -> R.string.inbox_menu_hide_subject
                                            else -> R.string.inbox_menu_show_subject
                                        },
                                    ),
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Outlined.Edit,
                                contentDescription = null,
                            )
                        },
                        onClick = {
                            onDismissRequest()
                            toggleSubject()
                        },
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("conversation_menu_toggle_subject"),
                    )
                }
            },
    )
}

internal suspend fun resolveInboxContactVCardUri(
    context: Context,
    contactUri: Uri,
): Uri? =
    withContext(Dispatchers.IO) {
        val lookupKey =
            runCatching {
                context.contentResolver
                    .query(
                        contactUri,
                        arrayOf(ContactsContract.Contacts.LOOKUP_KEY),
                        null,
                        null,
                        null,
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            cursor.getString(0)?.trim()?.takeIf { it.isNotEmpty() }
                        } else {
                            null
                        }
                    }
            }.getOrNull() ?: return@withContext null
        Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_VCARD_URI, Uri.encode(lookupKey))
    }

internal suspend fun resolveInboxContactPhoneNumbers(
    context: Context,
    contactUri: Uri,
): List<ContactSummary> =
    withContext(Dispatchers.IO) {
        InboxContactPhoneLookup.resolve(context, contactUri)
    }

private object InboxContactPhoneLookup {
    private val phoneProjection =
        arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.TYPE,
            ContactsContract.CommonDataKinds.Phone.LABEL,
        )

    private val contactProjection =
        arrayOf(
            ContactsContract.Contacts._ID,
            ContactsContract.Contacts.DISPLAY_NAME,
        )

    fun resolve(
        context: Context,
        contactUri: Uri,
    ): List<ContactSummary> {
        val directMatches = queryPhones(context, contactUri, null, null, fallbackDisplayName = "")
        if (directMatches.isNotEmpty()) {
            return directMatches
        }

        val contactMeta = queryContactMeta(context, contactUri) ?: return emptyList()

        return queryPhones(
            context = context,
            uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            selection = "${ContactsContract.CommonDataKinds.Phone.CONTACT_ID} = ?",
            selectionArgs = arrayOf(contactMeta.first),
            fallbackDisplayName = contactMeta.second,
        )
    }

    private fun queryContactMeta(
        context: Context,
        contactUri: Uri,
    ): Pair<String, String>? =
        try {
            context.contentResolver
                .query(
                    contactUri,
                    contactProjection,
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (!cursor.moveToFirst()) return@use null
                    val id = cursor.readTrimmed(ContactsContract.Contacts._ID)
                    val name = cursor.readTrimmed(ContactsContract.Contacts.DISPLAY_NAME)
                    id.takeIf { it.isNotEmpty() }?.let { it to name }
                }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: RuntimeException) {
            null
        }

    private fun queryPhones(
        context: Context,
        uri: Uri,
        selection: String?,
        selectionArgs: Array<String>?,
        fallbackDisplayName: String,
    ): List<ContactSummary> =
        try {
            context.contentResolver
                .query(
                    uri,
                    phoneProjection,
                    selection,
                    selectionArgs,
                    null,
                )?.use { cursor ->
                    cursor.collectSummaries(context, fallbackDisplayName)
                }.orEmpty()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: SecurityException) {
            emptyList()
        } catch (_: IllegalArgumentException) {
            emptyList()
        } catch (_: RuntimeException) {
            emptyList()
        }

    private fun Cursor.collectSummaries(
        context: Context,
        fallbackDisplayName: String,
    ): List<ContactSummary> {
        val numberIndex = getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
        if (numberIndex < 0) return emptyList()
        val nameIndex = getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
        val typeIndex = getColumnIndex(ContactsContract.CommonDataKinds.Phone.TYPE)
        val labelIndex = getColumnIndex(ContactsContract.CommonDataKinds.Phone.LABEL)
        val results = ArrayList<ContactSummary>()
        val seenKeys = HashSet<String>()
        while (moveToNext()) {
            val number = getString(numberIndex)?.trim().orEmpty()
            if (number.isEmpty() || !seenKeys.add(normalizeKey(number))) continue
            val displayName =
                (if (nameIndex >= 0) getString(nameIndex)?.trim().orEmpty() else "")
                    .ifEmpty { fallbackDisplayName }
            val phoneTypeLabel =
                if (typeIndex >= 0 && !isNull(typeIndex)) {
                    val type = getInt(typeIndex)
                    val customLabel = if (labelIndex >= 0) getString(labelIndex) else null
                    ContactsContract.CommonDataKinds.Phone
                        .getTypeLabel(context.resources, type, customLabel)
                        ?.toString()
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                } else {
                    null
                }
            results +=
                ContactSummary(
                    displayName = displayName,
                    phoneNumber = number,
                    phoneTypeLabel = phoneTypeLabel,
                )
        }
        return results
    }

    private fun Cursor.readTrimmed(columnName: String): String {
        val index = getColumnIndex(columnName)
        if (index < 0 || isNull(index)) return ""
        return getString(index)?.trim().orEmpty()
    }

    private fun normalizeKey(phoneNumber: String): String {
        val trimmed = phoneNumber.trim()
        val digits = trimmed.filter { it.isDigit() }
        return if (digits.length >= 10) {
            digits.takeLast(10)
        } else {
            digits.ifEmpty { trimmed.uppercase(Locale.ROOT) }
        }
    }
}

@Composable
internal fun rememberReplyBarVoiceTypingClick(
    draft: String,
    updateLocalDraft: (String) -> Unit,
    onDraftChanged: (String) -> Unit,
    onVoiceTypingClick: (() -> Unit)?,
    onVoiceTypingResult: ((String) -> Unit)?,
    onVoiceTypingUnavailable: (String) -> Unit,
): () -> Unit {
    val context = LocalContext.current
    val voiceTypingPrompt = stringResource(R.string.inbox_voice_typing_prompt)
    val voiceTypingUnavailableHint = stringResource(R.string.inbox_voice_typing_unavailable_hint)
    val latestDraft by rememberUpdatedState(draft)
    val latestOnVoiceTypingResult by rememberUpdatedState(onVoiceTypingResult)
    val latestOnDraftChanged by rememberUpdatedState(onDraftChanged)
    val latestUpdateLocalDraft by rememberUpdatedState(updateLocalDraft)
    val voiceTypingLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.StartActivityForResult(),
        ) { result ->
            VoiceTypingSupport.extractSpokenText(result.resultCode, result.data)?.let { spoken ->
                val resultCallback = latestOnVoiceTypingResult
                if (resultCallback != null) {
                    resultCallback(spoken)
                } else {
                    val next = VoiceTypingSupport.appendSpokenText(latestDraft, spoken)
                    latestUpdateLocalDraft(next)
                    latestOnDraftChanged(next)
                }
            }
        }
    return {
        if (onVoiceTypingClick != null) {
            onVoiceTypingClick()
        } else {
            VoiceTypingSupport.launchVoiceTyping(
                context = context,
                prompt = voiceTypingPrompt,
                launchIntent = { speechIntent -> voiceTypingLauncher.launch(speechIntent) },
                onUnavailable = { onVoiceTypingUnavailable(voiceTypingUnavailableHint) },
            )
        }
    }
}
