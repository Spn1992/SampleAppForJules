package com.mysmsapp.privatesms.feature.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mysmsapp.privatesms.core.database.VaultContactValidationError
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContact
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactSaveResult
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.validateAndCanonicalizeVaultContactAddress
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusText
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PickPhoneNumberContract
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveMaxLines
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveTextOverflow
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.security.VaultSessionMode
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface VaultDirectChatEntryPoint {
    fun preRegisteredContactsStore(): VaultPreRegisteredContactsStore

    fun contactsResolver(): ContactsResolver
}

internal data class VaultDirectChatControls(
    val store: VaultPreRegisteredContactsStore? = null,
    val contactsResolver: ContactsResolver? = null,
    val preRegisteredContacts: List<VaultPreRegisteredContact> = emptyList(),
)

@Composable
internal fun rememberVaultDirectChatControls(
    preRegisteredContactsStore: VaultPreRegisteredContactsStore?,
    contactsResolver: ContactsResolver?,
    destination: VaultSettingsDestination,
    vaultSessionMode: VaultSessionMode,
): VaultDirectChatControls {
    val context = LocalContext.current
    val entryPoint =
        remember(context) {
            runCatching {
                EntryPointAccessors.fromApplication(
                    context.applicationContext,
                    VaultDirectChatEntryPoint::class.java,
                )
            }.getOrNull()
        }
    val effectiveStore = preRegisteredContactsStore ?: entryPoint?.preRegisteredContactsStore()
    val effectiveContactsResolver = contactsResolver ?: entryPoint?.contactsResolver()
    val canObserveRealContacts =
        destination == VaultSettingsDestination.PRIVATE_VAULT &&
            vaultSessionMode == VaultSessionMode.UNLOCKED_REAL
    val contactsFlow =
        remember(effectiveStore, canObserveRealContacts) {
            if (canObserveRealContacts) {
                effectiveStore?.observeContacts() ?: flowOf(emptyList())
            } else {
                flowOf(emptyList())
            }
        }
    val observedContacts by contactsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val visibleContacts = if (canObserveRealContacts) observedContacts else emptyList()
    return VaultDirectChatControls(
        store = effectiveStore,
        contactsResolver = effectiveContactsResolver,
        preRegisteredContacts = visibleContacts,
    )
}

internal fun resolveVaultContactValidationMessage(
    error: VaultContactValidationError,
    emptyMessage: String,
    groupMessage: String,
    invalidMessage: String,
): String =
    when (error) {
        VaultContactValidationError.EMPTY -> emptyMessage
        VaultContactValidationError.GROUP_NOT_SUPPORTED -> groupMessage
        VaultContactValidationError.INVALID_ADDRESS -> invalidMessage
    }

@Suppress("LongMethod", "LongParameterList", "CyclomaticComplexMethod")
@Composable
internal fun PrivateVaultNewChatSheet(
    contactsResolver: ContactsResolver?,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    onStartPrivateChat: (rawAddress: String, displayName: String?) -> Unit,
    onSavePrivateContactOnly: (rawAddress: String, displayName: String?) -> Unit,
    onBeginExternalPickerHandoff: () -> Unit = {},
    onEndExternalPickerHandoff: () -> Unit = {},
    inlineErrorMessage: String? = null,
    onClearInlineError: () -> Unit = {},
    onUserInteraction: () -> Unit = {},
    searchDebounceMs: Long = VAULT_SEARCH_DEBOUNCE_MS,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    val scope = rememberCoroutineScope()
    val pickerUnavailableMsg = stringResource(R.string.private_vault_contact_picker_unavailable)
    val pickerNoNumberMsg = stringResource(R.string.private_vault_contact_picker_no_number)
    val emptyErrorMsg = stringResource(R.string.private_vault_contact_error_empty)
    val groupErrorMsg = stringResource(R.string.private_vault_contact_error_group)
    val invalidErrorMsg = stringResource(R.string.private_vault_contact_error_invalid)

    var phoneInput by remember { mutableStateOf("") }
    var displayNameInput by remember { mutableStateOf("") }
    var validationError by remember { mutableStateOf<String?>(null) }
    var localSheetError by remember { mutableStateOf<String?>(null) }
    var contactSuggestions by remember { mutableStateOf<List<ContactSummary>>(emptyList()) }

    val latestContactsResolver by rememberUpdatedState(contactsResolver)
    val latestOnBeginHandoff by rememberUpdatedState(onBeginExternalPickerHandoff)
    val latestOnEndHandoff by rememberUpdatedState(onEndExternalPickerHandoff)
    val latestOnUserInteraction by rememberUpdatedState(onUserInteraction)
    val latestOnClearInlineError by rememberUpdatedState(onClearInlineError)

    val activeSheetError = inlineErrorMessage ?: localSheetError
    val clearSheetError: () -> Unit = {
        localSheetError = null
        latestOnClearInlineError()
    }

    val handlePickedUri: (Uri?) -> Unit = { uri ->
        latestOnEndHandoff()
        latestOnUserInteraction()
        if (uri != null) {
            scope.launch {
                val resolved =
                    withContext(ioDispatcher) {
                        runCatching {
                            latestContactsResolver?.resolveContactFromPickedUri(uri).orEmpty()
                        }.getOrDefault(emptyList())
                    }
                val first = resolved.firstOrNull { it.phoneNumber.isNotBlank() }
                if (first != null) {
                    phoneInput = first.phoneNumber
                    if (first.displayName.isNotBlank() && first.displayName != first.phoneNumber) {
                        displayNameInput = first.displayName
                    }
                    validationError = null
                    clearSheetError()
                } else {
                    latestOnClearInlineError()
                    localSheetError = pickerNoNumberMsg
                }
            }
        }
    }

    val contactPickerLauncher =
        rememberLauncherForActivityResult(
            contract = PickPhoneNumberContract(),
            onResult = handlePickedUri,
        )

    LaunchedEffect(phoneInput, contactsResolver, searchDebounceMs, ioDispatcher) {
        val query = phoneInput.trim()
        val resolver = contactsResolver
        if (resolver == null || query.length < 2) {
            contactSuggestions = emptyList()
            return@LaunchedEffect
        }
        if (searchDebounceMs > 0L) {
            delay(searchDebounceMs)
        }
        val matches =
            withContext(ioDispatcher) {
                runCatching {
                    if (resolver.hasReadContactsPermission()) {
                        resolver.searchContactsCancellable(query = query, limit = 5)
                    } else {
                        emptyList()
                    }
                }.onFailure { if (it is CancellationException) throw it }
                    .getOrDefault(emptyList())
            }
        contactSuggestions = matches
    }

    val (canonicalPreview, liveError) =
        remember(phoneInput) {
            validateAndCanonicalizeVaultContactAddress(phoneInput)
        }

    val submitWithValidation: (startChat: Boolean) -> Unit = { startChat ->
        onUserInteraction()
        clearSheetError()
        val (canonical, error) = validateAndCanonicalizeVaultContactAddress(phoneInput)
        if (error != null || canonical == null) {
            validationError =
                resolveVaultContactValidationMessage(
                    error = error ?: VaultContactValidationError.INVALID_ADDRESS,
                    emptyMessage = emptyErrorMsg,
                    groupMessage = groupErrorMsg,
                    invalidMessage = invalidErrorMsg,
                )
        } else {
            validationError = null
            val cleanedName = displayNameInput.trim().takeIf { it.isNotEmpty() }
            if (startChat) {
                onStartPrivateChat(canonical, cleanedName)
            } else {
                onSavePrivateContactOnly(canonical, cleanedName)
            }
        }
    }

    val suggestionMaxLines = adaptiveMaxLines(standardMaxLines = 1)
    val suggestionOverflow = adaptiveTextOverflow()

    MySmsModalBottomSheet(
        onDismissRequest = {
            onUserInteraction()
            clearSheetError()
            onDismiss()
        },
        securePolicy = SecureFlagPolicy.SecureOn,
        scrollable = true,
        testTag = "private_vault_new_chat_sheet",
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.private_vault_new_chat_sheet_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.private_vault_new_chat_sheet_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (!activeSheetError.isNullOrBlank()) {
                AccessibleStatusBanner(
                    message = activeSheetError,
                    severity = AccessibleStatusBannerSeverity.Error,
                    modifier = Modifier.testTag("private_vault_new_chat_error_banner"),
                )
            }

            PrivateSmsLabeledTextField(
                value = phoneInput,
                onValueChange = { updated ->
                    onUserInteraction()
                    phoneInput = updated
                    validationError = null
                    clearSheetError()
                },
                label = stringResource(R.string.private_vault_contact_phone_label),
                enabled = !isBusy,
                isError = validationError != null,
                errorMessage = validationError,
                errorTestTag = "private_vault_contact_phone_error",
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("private_vault_contact_phone_input"),
            )

            if (canonicalPreview != null && liveError == null) {
                Text(
                    text =
                        stringResource(
                            R.string.private_vault_contact_canonical_preview_format,
                            canonicalPreview,
                        ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier =
                        Modifier
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("private_vault_contact_canonical_preview"),
                )
            }

            if (contactSuggestions.isNotEmpty()) {
                AccessibleInlineStatusText(
                    text =
                        pluralStringResource(
                            R.plurals.private_vault_contact_suggestions_count,
                            contactSuggestions.size,
                            contactSuggestions.size,
                        ),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("private_vault_contact_suggestions_status"),
                )
                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("private_vault_contact_suggestions_list"),
                ) {
                    contactSuggestions.forEachIndexed { index, suggestion ->
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            border = BorderStroke(1.dp, extended.controlBorder),
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clickable(enabled = !isBusy, role = Role.Button) {
                                        onUserInteraction()
                                        phoneInput = suggestion.phoneNumber
                                        if (suggestion.displayName.isNotBlank() &&
                                            suggestion.displayName != suggestion.phoneNumber
                                        ) {
                                            displayNameInput = suggestion.displayName
                                        }
                                        validationError = null
                                        clearSheetError()
                                    }.testTag("private_vault_contact_suggestion_$index"),
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = suggestion.displayName.ifBlank { suggestion.phoneNumber },
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = suggestionMaxLines,
                                    overflow = suggestionOverflow,
                                )
                                Text(
                                    text = suggestion.formattedSubtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = suggestionMaxLines,
                                    overflow = suggestionOverflow,
                                )
                            }
                        }
                    }
                }
            }

            PrivateSmsLabeledTextField(
                value = displayNameInput,
                onValueChange = { updated ->
                    onUserInteraction()
                    displayNameInput = updated
                    clearSheetError()
                },
                label = stringResource(R.string.private_vault_contact_name_label),
                enabled = !isBusy,
                singleLine = true,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("private_vault_contact_name_input"),
            )

            OutlinedButton(
                onClick = {
                    onUserInteraction()
                    clearSheetError()
                    latestOnBeginHandoff()
                    runCatching {
                        contactPickerLauncher.launch(null)
                    }.onFailure {
                        latestOnEndHandoff()
                        latestOnClearInlineError()
                        localSheetError = pickerUnavailableMsg
                    }
                },
                enabled = !isBusy,
                border = BorderStroke(1.dp, extended.controlBorder),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("private_vault_pick_contact_btn"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.PersonAdd,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 8.dp),
                )
                Text(
                    text = stringResource(R.string.private_vault_contact_pick_cta),
                    style = MaterialTheme.typography.labelLarge,
                )
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = { submitWithValidation(true) },
                    enabled = !isBusy,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("private_vault_start_chat_btn"),
                ) {
                    Text(
                        text = stringResource(R.string.private_vault_start_chat_cta),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                OutlinedButton(
                    onClick = { submitWithValidation(false) },
                    enabled = !isBusy,
                    border = BorderStroke(1.dp, extended.controlBorder),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("private_vault_save_contact_only_btn"),
                ) {
                    Text(
                        text = stringResource(R.string.private_vault_save_contact_only_cta),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

@Composable
internal fun PrivateVaultPreRegisteredContactRow(
    contact: VaultPreRegisteredContact,
    onOpenChat: () -> Unit,
    onRemoveRule: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    val openCd = stringResource(R.string.private_vault_contact_open_chat_cd, contact.displayTitle)
    val removeCd = stringResource(R.string.private_vault_contact_remove_rule_cd, contact.displayTitle)
    val titleMaxLines = adaptiveMaxLines(standardMaxLines = 2)
    val addressMaxLines = adaptiveMaxLines(standardMaxLines = 1)
    val textOverflow = adaptiveTextOverflow()
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = extended.surfaceLowest,
        border = BorderStroke(1.dp, extended.controlBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("private_vault_contact_row_${contact.normalizedAddress}"),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .padding(end = if (onRemoveRule != null) 8.dp else 0.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement =
                if (onRemoveRule != null) {
                    Arrangement.spacedBy(8.dp)
                } else {
                    Arrangement.Start
                },
        ) {
            Column(
                modifier =
                    Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("private_vault_open_contact_btn_${contact.normalizedAddress}")
                        .clickable(role = Role.Button, onClick = onOpenChat)
                        .clearAndSetSemantics {
                            role = Role.Button
                            contentDescription = openCd
                        }.padding(
                            start = 16.dp,
                            top = 12.dp,
                            bottom = 12.dp,
                            end = if (onRemoveRule != null) 8.dp else 16.dp,
                        ),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = contact.displayTitle,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = titleMaxLines,
                    overflow = textOverflow,
                )
                if (contact.displayTitle != contact.normalizedAddress) {
                    Text(
                        text = contact.normalizedAddress,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = addressMaxLines,
                        overflow = textOverflow,
                    )
                }
                Text(
                    text = stringResource(R.string.private_vault_contact_ready_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (onRemoveRule != null) {
                IconButton(
                    onClick = onRemoveRule,
                    modifier =
                        Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("private_vault_remove_contact_btn_${contact.normalizedAddress}"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = removeCd,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * Builds an empty vault-scoped [PrivateVaultThreadSummary] for a pre-registered private contact
 * before any provider thread or vaulted message exists. Its `threadKey` (`"addr:<normalized>"`)
 * matches [groupVaultMessagesByThread] once the first outbound message is persisted with
 * `threadId = 0L`, enabling a seamless transition from draft to active conversation.
 */
fun buildPreRegisteredVaultThreadSummary(contact: VaultPreRegisteredContact): PrivateVaultThreadSummary {
    val normalized =
        SenderAddressNormalizer.DEFAULT
            .normalize(contact.normalizedAddress)
            .ifEmpty { contact.normalizedAddress }
    val replyAddress =
        resolveSingleSmsReplyAddress(contact.normalizedAddress)
            ?: resolveSingleSmsReplyAddress(contact.displayAddress)
    return PrivateVaultThreadSummary(
        threadKey = "addr:$normalized",
        threadId = 0L,
        address = contact.displayAddress.ifBlank { normalized },
        normalizedAddress = normalized,
        displayTitle = contact.displayTitle,
        latestMessage = null,
        messages = emptyList(),
        replyAddress = replyAddress,
    )
}

@Suppress("LongParameterList")
@Composable
internal fun PrivateVaultNewChatSheetHost(
    contactsResolver: ContactsResolver?,
    isBusy: Boolean,
    contactSavedStatusMsg: String,
    contactSaveFailedMsg: String,
    onRegisterPrivateContact: (suspend (rawAddress: String, displayName: String?) -> VaultPreRegisteredContactSaveResult)?,
    onSetBusy: (Boolean) -> Unit,
    onDismiss: () -> Unit,
    onOpenComposerForContact: (VaultPreRegisteredContact) -> Unit,
    onBeginExternalPickerHandoff: () -> Unit,
    onEndExternalPickerHandoff: () -> Unit,
    onShowTransientMessage: ((String) -> Unit)?,
    onUserInteraction: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var sheetErrorMessage by remember { mutableStateOf<String?>(null) }
    val completeSaved: (VaultPreRegisteredContact, Boolean) -> Unit = { saved, startChat ->
        sheetErrorMessage = null
        onDismiss()
        if (startChat) {
            onOpenComposerForContact(saved)
        } else {
            onShowTransientMessage?.invoke(contactSavedStatusMsg)
        }
    }
    val submitContact: (String, String?, Boolean) -> Unit = { rawAddress, displayName, startChat ->
        sheetErrorMessage = null
        val registrar = onRegisterPrivateContact
        if (registrar == null) {
            val (canonical, error) = validateAndCanonicalizeVaultContactAddress(rawAddress)
            if (error == null && canonical != null) {
                val fallbackContact =
                    VaultPreRegisteredContact(
                        normalizedAddress = canonical,
                        displayAddress = rawAddress.trim().ifEmpty { canonical },
                        displayName = displayName,
                    )
                completeSaved(fallbackContact, startChat)
            } else {
                sheetErrorMessage = contactSaveFailedMsg
            }
        } else {
            onSetBusy(true)
            scope.launch {
                val saved =
                    try {
                        val result = registrar(rawAddress, displayName)
                        if (result.isSuccess) result.contact else null
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (
                        @Suppress("TooGenericExceptionCaught") _: Throwable,
                    ) {
                        null
                    } finally {
                        onSetBusy(false)
                    }
                if (saved != null) {
                    completeSaved(saved, startChat)
                } else {
                    sheetErrorMessage = contactSaveFailedMsg
                }
            }
        }
    }
    PrivateVaultNewChatSheet(
        contactsResolver = contactsResolver,
        isBusy = isBusy,
        onDismiss = {
            sheetErrorMessage = null
            onDismiss()
        },
        onStartPrivateChat = { rawAddress, displayName -> submitContact(rawAddress, displayName, true) },
        onSavePrivateContactOnly = { rawAddress, displayName -> submitContact(rawAddress, displayName, false) },
        onBeginExternalPickerHandoff = onBeginExternalPickerHandoff,
        onEndExternalPickerHandoff = onEndExternalPickerHandoff,
        inlineErrorMessage = sheetErrorMessage,
        onClearInlineError = { sheetErrorMessage = null },
        onUserInteraction = onUserInteraction,
    )
}
