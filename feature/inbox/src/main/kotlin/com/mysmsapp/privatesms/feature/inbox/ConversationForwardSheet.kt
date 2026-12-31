package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.BoundedMessageQueryDao
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryDao
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryEntity
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultMembershipSnapshot
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultedThreadLookupDao
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSearchField
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.AndroidContactsResolver
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal const val FORWARD_CONTACT_SEARCH_DEBOUNCE_MS = 150L

object ConversationForwardSheetTestTags {
    const val SHEET = "conversation_forward_bottom_sheet"
    const val PREVIEW_CARD = "conversation_forward_preview_card"
    const val SEARCH_FIELD = "conversation_forward_search_field"
    const val NEW_MESSAGE_BUTTON = "conversation_forward_new_message_button"
    const val CHAT_LIST = "conversation_forward_chat_list"
    const val EMPTY_STATE = "conversation_forward_empty_state"
    const val MULTI_SELECT_BAR = "conversation_forward_multi_select_bar"
    const val SELECTED_CHIPS_CONTAINER = "conversation_forward_selected_chips"
    const val SELECTION_CAP_NOTICE = "conversation_forward_selection_cap_notice"
    const val EDIT_IN_COMPOSE_BUTTON = "conversation_forward_edit_in_compose_button"
    const val CONFIRM_FORWARD_BUTTON = "conversation_forward_confirm_button"
    const val VAULT_WARNING_STEP = "conversation_forward_vault_warning_step"
    const val VAULT_WARNING_CONFIRM_BUTTON = "conversation_forward_vault_warning_confirm_button"
    const val VAULT_WARNING_CANCEL_BUTTON = "conversation_forward_vault_warning_cancel_button"
    const val SIM_SELECTION_STEP = "conversation_forward_sim_selection_step"
    const val SIM_SELECTION_EMPTY_STATE = "conversation_forward_sim_selection_empty_state"
    const val SIM_SELECTION_CANCEL_BUTTON = "conversation_forward_sim_selection_cancel_button"
    const val COUNTDOWN_STEP = "conversation_forward_countdown_step"
    const val COUNTDOWN_TEXT = "conversation_forward_countdown_text"
    const val COUNTDOWN_SEND_NOW_BUTTON = "conversation_forward_countdown_send_now_button"
    const val COUNTDOWN_CANCEL_BUTTON = "conversation_forward_countdown_cancel_button"
    const val PROGRESS_STEP = "conversation_forward_progress_step"
    const val PROGRESS_TEXT = "conversation_forward_progress_text"
    const val IN_FLIGHT_DISMISS_WARNING = "conversation_forward_in_flight_dismiss_warning"
    const val IN_FLIGHT_DISMISS_ANYWAY_BUTTON = "conversation_forward_in_flight_dismiss_anyway_button"
    const val FAILURE_STEP = "conversation_forward_failure_step"
    const val FAILURE_LIST = "conversation_forward_failure_list"
    const val RETRY_FAILED_BUTTON = "conversation_forward_retry_failed_button"
    const val DISMISS_FAILURE_BUTTON = "conversation_forward_dismiss_failure_button"

    fun chatRow(threadKey: String): String = "conversation_forward_chat_row_$threadKey"

    fun chatCheckbox(threadKey: String): String = "conversation_forward_chat_checkbox_$threadKey"

    fun selectedChip(threadKey: String): String = "conversation_forward_selected_chip_$threadKey"

    fun simOption(subscriptionId: Int): String = "conversation_forward_sim_option_$subscriptionId"

    fun failedTargetRow(threadKey: String): String = "conversation_forward_failed_target_$threadKey"
}

@Immutable
data class ForwardRecentChatItem(
    val threadKey: String,
    val threadId: Long,
    val recipientAddresses: List<String>,
    val displayLabel: String,
    val subtitle: String? = null,
    val isGroup: Boolean = false,
    val timestampEpochMs: Long = 0L,
    val isVaultOwned: Boolean = false,
) {
    val recipientsArg: String
        get() = recipientAddresses.joinToString(", ")
}

@Immutable
data class ConversationForwardCallbacks(
    val onLoadRecentChats: suspend () -> List<ForwardRecentChatItem>,
    val onSearchContacts: (suspend (String, List<ForwardRecentChatItem>) -> List<ForwardRecentChatItem>)? = null,
    val onForwardToRecipients: (recipients: String, body: String, attachmentUris: List<String>) -> Unit,
    val onForwardToChats: ((chats: List<ForwardRecentChatItem>, body: String, attachmentUris: List<String>) -> Unit)? = null,
    val onSearchQueryChange: ((String) -> Unit)? = null,
    val onToggleChatSelection: ((ForwardRecentChatItem) -> Unit)? = null,
    val onRemoveSelectedChat: ((ForwardRecentChatItem) -> Unit)? = null,
    val onConfirmVaultBoundary: (() -> Unit)? = null,
    val onSelectSim: ((Int) -> Unit)? = null,
    val onCancelGuardStep: (() -> Unit)? = null,
    val onSendNow: (() -> Unit)? = null,
    val onRetryFailed: (() -> Unit)? = null,
    val onKeepOpenDuringDispatch: (() -> Unit)? = null,
    val onForceDismiss: (() -> Unit)? = null,
)

@Immutable
data class PendingForwardPayload(
    val body: String,
    val attachmentUris: List<String> = emptyList(),
)

@Composable
fun ConversationForwardSheetOverlay(
    sessionState: ConversationForwardSessionState?,
    callbacks: ConversationForwardCallbacks?,
    onDismiss: () -> Unit,
) {
    if (sessionState == null || callbacks == null) return
    val forceDismiss = callbacks.onForceDismiss ?: onDismiss
    ConversationForwardBottomSheet(
        payload = sessionState.payload,
        sessionState = sessionState,
        onLoadRecentChats = callbacks.onLoadRecentChats,
        onSearchContacts = callbacks.onSearchContacts,
        onSelectChat = { chat, targetPayload ->
            forceDismiss()
            callbacks.onForwardToRecipients(chat.recipientsArg, targetPayload.body, targetPayload.attachmentUris)
        },
        onForwardToChats =
            callbacks.onForwardToChats?.let { forwardToChats ->
                { chats, targetPayload ->
                    forwardToChats(chats, targetPayload.body, targetPayload.attachmentUris)
                }
            },
        onNewMessage = { targetPayload ->
            forceDismiss()
            callbacks.onForwardToRecipients("", targetPayload.body, targetPayload.attachmentUris)
        },
        onDismiss = onDismiss,
        onSearchQueryChange = callbacks.onSearchQueryChange,
        onToggleChatSelection = callbacks.onToggleChatSelection,
        onRemoveSelectedChat = callbacks.onRemoveSelectedChat,
        onConfirmVaultBoundary = callbacks.onConfirmVaultBoundary,
        onSelectSim = callbacks.onSelectSim,
        onCancelGuardStep = callbacks.onCancelGuardStep,
        onSendNow = callbacks.onSendNow,
        onRetryFailed = callbacks.onRetryFailed,
        onKeepOpenDuringDispatch = callbacks.onKeepOpenDuringDispatch,
        onForceDismiss = forceDismiss,
    )
}

private data class ResolvedCandidateThread(
    val summary: InboxThreadSummaryEntity,
    val recipientAddresses: List<String>,
)

object RecentForwardChatsResolver {
    const val MAX_RECENT_THREADS_TO_INSPECT = 40
    const val MAX_RECENT_CHATS_TO_DISPLAY = 25
    private const val CONTACT_SEARCH_LIMIT = 10

    @Suppress("LongParameterList")
    suspend fun loadRecentChats(
        boundedMessageQueryDao: BoundedMessageQueryDao? = null,
        inboxThreadSummaryDao: InboxThreadSummaryDao? = null,
        vaultMembershipResolver: VaultMembershipResolver? = null,
        vaultedThreadLookupDao: VaultedThreadLookupDao? = null,
        appMetadataDao: AppMetadataDao? = null,
        isPrivateVaultLocked: Boolean = true,
        telephonyThreadRepository: TelephonyThreadRepository,
        activeSimProvider: ActiveSimProvider,
        contactsResolver: ContactsResolver,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ): List<ForwardRecentChatItem> =
        withContext(ioDispatcher) {
            val vaultSnapshot =
                loadVaultMembershipSnapshotOrNull(
                    vaultMembershipResolver = vaultMembershipResolver,
                    vaultedThreadLookupDao = vaultedThreadLookupDao,
                    appMetadataDao = appMetadataDao,
                    isPrivateVaultLocked = isPrivateVaultLocked,
                ) ?: return@withContext emptyList()

            val rawSummaries = fetchRecentThreadSummaries(boundedMessageQueryDao, inboxThreadSummaryDao)
            if (rawSummaries.isEmpty()) return@withContext emptyList()

            val selfNumbers = loadSelfNumbers(activeSimProvider)
            val candidates =
                resolveCandidateThreads(
                    summaries = rawSummaries,
                    vaultSnapshot = vaultSnapshot,
                    selfNumbers = selfNumbers,
                    telephonyThreadRepository = telephonyThreadRepository,
                )
            if (candidates.isEmpty()) return@withContext emptyList()

            val allAddresses =
                candidates
                    .asSequence()
                    .flatMap { it.recipientAddresses.asSequence() }
                    .distinct()
                    .toList()
            val vaultTagSnapshot =
                resolveVaultTagSnapshot(
                    isPrivateVaultLocked = isPrivateVaultLocked,
                    vaultSnapshot = vaultSnapshot,
                    loadLockedSnapshot = {
                        loadVaultMembershipSnapshotOrNull(
                            vaultMembershipResolver = vaultMembershipResolver,
                            vaultedThreadLookupDao = vaultedThreadLookupDao,
                            appMetadataDao = appMetadataDao,
                            isPrivateVaultLocked = true,
                        )
                    },
                )
            val contactMap =
                runCatching { contactsResolver.lookupBatchByPhoneNumbers(allAddresses) }
                    .getOrDefault(emptyMap())
            buildForwardChatItems(candidates, contactMap, vaultTagSnapshot)
        }

    @Suppress("LongParameterList")
    suspend fun searchAdditionalContacts(
        query: String,
        existingChats: List<ForwardRecentChatItem>,
        contactsResolver: ContactsResolver,
        vaultMembershipResolver: VaultMembershipResolver? = null,
        vaultedThreadLookupDao: VaultedThreadLookupDao? = null,
        appMetadataDao: AppMetadataDao? = null,
        isPrivateVaultLocked: Boolean = true,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ): List<ForwardRecentChatItem> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        return withContext(ioDispatcher) {
            val vaultSnapshot =
                loadVaultMembershipSnapshotOrNull(
                    vaultMembershipResolver = vaultMembershipResolver,
                    vaultedThreadLookupDao = vaultedThreadLookupDao,
                    appMetadataDao = appMetadataDao,
                    isPrivateVaultLocked = isPrivateVaultLocked,
                ) ?: return@withContext emptyList()
            val contacts =
                runCatching { contactsResolver.searchContactsCancellable(trimmed, limit = CONTACT_SEARCH_LIMIT) }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrDefault(emptyList())
            if (contacts.isEmpty()) return@withContext emptyList()
            val existingSingleKeys =
                existingChats
                    .asSequence()
                    .filter { !it.isGroup && it.recipientAddresses.size == 1 }
                    .map { normalizeRecipientKey(it.recipientAddresses.first()) }
                    .filter { it.isNotEmpty() }
                    .toHashSet()
            val vaultTagSnapshot =
                resolveVaultTagSnapshot(
                    isPrivateVaultLocked = isPrivateVaultLocked,
                    vaultSnapshot = vaultSnapshot,
                    loadLockedSnapshot = {
                        loadVaultMembershipSnapshotOrNull(
                            vaultMembershipResolver = vaultMembershipResolver,
                            vaultedThreadLookupDao = vaultedThreadLookupDao,
                            appMetadataDao = appMetadataDao,
                            isPrivateVaultLocked = true,
                        )
                    },
                )
            val results = ArrayList<ForwardRecentChatItem>(contacts.size)
            for (contact in contacts) {
                val number = contact.phoneNumber.trim()
                val key = normalizeRecipientKey(number)
                if (number.isEmpty() || vaultSnapshot.matchesVaultedAddressOrTokens(null, number)) continue
                if (key.isNotEmpty() && !existingSingleKeys.add(key)) continue
                val label = contact.displayName.trim().ifEmpty { number }
                results +=
                    ForwardRecentChatItem(
                        threadKey = "contact:$key",
                        threadId = -1L,
                        recipientAddresses = listOf(number),
                        displayLabel = label,
                        subtitle = number.takeIf { label != number },
                        isGroup = false,
                        timestampEpochMs = 0L,
                        isVaultOwned = vaultTagSnapshot.matchesVaultedAddressOrTokens(null, number),
                    )
            }
            results
        }
    }

    fun filterRecentChats(
        chats: List<ForwardRecentChatItem>,
        query: String,
    ): List<ForwardRecentChatItem> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return chats
        return chats.filter { chat ->
            chat.displayLabel.contains(trimmed, ignoreCase = true) ||
                chat.subtitle?.contains(trimmed, ignoreCase = true) == true ||
                chat.recipientAddresses.any { address -> address.contains(trimmed, ignoreCase = true) }
        }
    }

    private suspend fun fetchRecentThreadSummaries(
        boundedMessageQueryDao: BoundedMessageQueryDao?,
        inboxThreadSummaryDao: InboxThreadSummaryDao?,
    ): List<InboxThreadSummaryEntity> {
        val fromBounded =
            runCatching {
                boundedMessageQueryDao?.getInboxThreadSummariesPage(limit = MAX_RECENT_THREADS_TO_INSPECT)
            }.getOrNull()
        if (!fromBounded.isNullOrEmpty()) {
            return fromBounded.sortedByDescending { it.timestampEpochMs }
        }
        return runCatching {
            inboxThreadSummaryDao
                ?.getAll()
                .orEmpty()
                .sortedByDescending { it.timestampEpochMs }
                .take(MAX_RECENT_THREADS_TO_INSPECT)
        }.getOrDefault(emptyList())
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun loadVaultMembershipSnapshotOrNull(
        vaultMembershipResolver: VaultMembershipResolver?,
        vaultedThreadLookupDao: VaultedThreadLookupDao?,
        appMetadataDao: AppMetadataDao?,
        isPrivateVaultLocked: Boolean,
    ): VaultMembershipSnapshot? {
        if (!isPrivateVaultLocked) {
            return VaultMembershipSnapshot.EMPTY
        }
        return try {
            when {
                vaultMembershipResolver != null -> vaultMembershipResolver.loadSnapshot()
                vaultedThreadLookupDao != null -> {
                    val vaultedThreads = vaultedThreadLookupDao.getAllVaultedThreads()
                    val preRegistered =
                        appMetadataDao
                            ?.let { VaultPreRegisteredContactsStore(it).getNormalizedAddressesStrict() }
                            .orEmpty()
                    VaultMembershipResolver.buildSnapshot(
                        vaultedThreads = vaultedThreads,
                        preRegisteredAddresses = preRegistered,
                    )
                }
                else -> null
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
    }

    private fun loadSelfNumbers(activeSimProvider: ActiveSimProvider): List<String> =
        runCatching {
            activeSimProvider
                .getActiveSims()
                .mapNotNull { sim -> sim.phoneNumber?.trim()?.takeIf(String::isNotEmpty) }
        }.getOrDefault(emptyList())

    private suspend fun resolveCandidateThreads(
        summaries: List<InboxThreadSummaryEntity>,
        vaultSnapshot: VaultMembershipSnapshot,
        selfNumbers: List<String>,
        telephonyThreadRepository: TelephonyThreadRepository,
    ): List<ResolvedCandidateThread> {
        val eligibleSummaries =
            summaries.filter { summary ->
                !summary.isOtp && !vaultSnapshot.matchesVaultedAddressOrTokens(summary.threadId, summary.senderAddress)
            }
        if (eligibleSummaries.isEmpty()) return emptyList()

        val threadIdsNeedingLookup =
            eligibleSummaries
                .asSequence()
                .filter(::needsParticipantLookup)
                .map { it.threadId }
                .distinct()
                .toList()
        val participantsByThreadId =
            if (threadIdsNeedingLookup.isNotEmpty()) {
                runCatching { telephonyThreadRepository.loadThreadParticipantsBatch(threadIdsNeedingLookup) }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrDefault(emptyMap())
            } else {
                emptyMap()
            }

        val resolved = ArrayList<ResolvedCandidateThread>(minOf(eligibleSummaries.size, MAX_RECENT_CHATS_TO_DISPLAY))
        val seenKeys = HashSet<String>()
        for (summary in eligibleSummaries) {
            if (resolved.size >= MAX_RECENT_CHATS_TO_DISPLAY) break
            val recipients = resolveThreadRecipients(summary, vaultSnapshot, selfNumbers, participantsByThreadId)
            if (recipients.isEmpty()) continue
            val dedupKey = recipients.map(::normalizeRecipientKey).sorted().joinToString("|")
            if (dedupKey.isNotEmpty() && !seenKeys.add(dedupKey)) continue
            resolved += ResolvedCandidateThread(summary = summary, recipientAddresses = recipients)
        }
        return resolved
    }

    private fun needsParticipantLookup(summary: InboxThreadSummaryEntity): Boolean {
        val trimmedSender = summary.senderAddress.trim()
        return summary.threadId > 0L &&
            (summary.latestMessageIsMms || !AndroidContactsResolver.isPhoneLookupCandidate(trimmedSender))
    }

    private fun resolveThreadRecipients(
        summary: InboxThreadSummaryEntity,
        vaultSnapshot: VaultMembershipSnapshot,
        selfNumbers: List<String>,
        participantsByThreadId: Map<Long, List<String>>,
    ): List<String> {
        val trimmedSender = summary.senderAddress.trim()
        val resolved =
            if (needsParticipantLookup(summary)) {
                val rawParticipants = participantsByThreadId[summary.threadId].orEmpty()
                ActiveSimProvider.filterOutSelfNumbers(rawParticipants, selfNumbers)
            } else {
                emptyList()
            }.ifEmpty {
                if (trimmedSender.isEmpty() || trimmedSender.equals("Group MMS", ignoreCase = true)) {
                    emptyList()
                } else {
                    ActiveSimProvider.filterOutSelfNumbers(listOf(trimmedSender), selfNumbers).ifEmpty { listOf(trimmedSender) }
                }
            }
        return if (resolved.any { address -> vaultSnapshot.matchesVaultedAddressOrTokens(null, address) }) {
            emptyList()
        } else {
            resolved
        }
    }

    private fun buildForwardChatItems(
        candidates: List<ResolvedCandidateThread>,
        contactMap: Map<String, ContactSummary?>,
        vaultTagSnapshot: VaultMembershipSnapshot = VaultMembershipSnapshot.EMPTY,
    ): List<ForwardRecentChatItem> =
        candidates.map { candidate ->
            val recipients = candidate.recipientAddresses
            val isGroup = recipients.size > 1
            val isVaultOwned =
                vaultTagSnapshot.matchesVaultedAddressOrTokens(
                    candidate.summary.threadId,
                    candidate.summary.senderAddress,
                ) ||
                    recipients.any { address -> vaultTagSnapshot.matchesVaultedAddressOrTokens(null, address) }
            if (isGroup) {
                val label =
                    recipients.joinToString(", ") { address ->
                        resolveContactName(address, contactMap) ?: address
                    }
                ForwardRecentChatItem(
                    threadKey = candidate.summary.threadKey,
                    threadId = candidate.summary.threadId,
                    recipientAddresses = recipients,
                    displayLabel = label,
                    subtitle = null,
                    isGroup = true,
                    timestampEpochMs = candidate.summary.timestampEpochMs,
                    isVaultOwned = isVaultOwned,
                )
            } else {
                val address = recipients.first()
                val contactName = resolveContactName(address, contactMap)
                ForwardRecentChatItem(
                    threadKey = candidate.summary.threadKey,
                    threadId = candidate.summary.threadId,
                    recipientAddresses = recipients,
                    displayLabel = contactName ?: address,
                    subtitle = address.takeIf { contactName != null && contactName != address },
                    isGroup = false,
                    timestampEpochMs = candidate.summary.timestampEpochMs,
                    isVaultOwned = isVaultOwned,
                )
            }
        }
}

private fun VaultMembershipSnapshot.matchesVaultedAddressOrTokens(
    threadId: Long?,
    address: String,
): Boolean {
    if (isVaulted(threadId, address)) return true
    return VaultMembershipResolver
        .extractNormalizedAddressTokens(address)
        .any { token -> isVaulted(null, token) }
}

private fun resolveContactName(
    address: String,
    contactMap: Map<String, ContactSummary?>,
): String? {
    val direct = contactMap[address]?.displayName?.trim()?.takeIf(String::isNotEmpty)
    if (direct != null) return direct
    val normalized = ActiveSimProvider.normalizePhoneKey(address)
    return contactMap[normalized]?.displayName?.trim()?.takeIf(String::isNotEmpty)
}

private fun normalizeRecipientKey(address: String): String =
    ActiveSimProvider.normalizePhoneKey(address).ifEmpty { address.trim().lowercase() }

@Suppress("LongParameterList")
@Composable
internal fun ConversationForwardBottomSheet(
    payload: PendingForwardPayload,
    onLoadRecentChats: suspend () -> List<ForwardRecentChatItem>,
    onSearchContacts: (suspend (String, List<ForwardRecentChatItem>) -> List<ForwardRecentChatItem>)? = null,
    onSelectChat: (ForwardRecentChatItem, PendingForwardPayload) -> Unit,
    onNewMessage: (PendingForwardPayload) -> Unit,
    onDismiss: () -> Unit,
    onForwardToChats: ((List<ForwardRecentChatItem>, PendingForwardPayload) -> Unit)? = null,
    maxSelectionCount: Int = MAX_MULTI_FORWARD_CHATS,
    searchDebounceMs: Long = FORWARD_CONTACT_SEARCH_DEBOUNCE_MS,
    sessionState: ConversationForwardSessionState? = null,
    onSearchQueryChange: ((String) -> Unit)? = null,
    onToggleChatSelection: ((ForwardRecentChatItem) -> Unit)? = null,
    onRemoveSelectedChat: ((ForwardRecentChatItem) -> Unit)? = null,
    onConfirmVaultBoundary: (() -> Unit)? = null,
    onSelectSim: ((Int) -> Unit)? = null,
    onCancelGuardStep: (() -> Unit)? = null,
    onSendNow: (() -> Unit)? = null,
    onRetryFailed: (() -> Unit)? = null,
    onKeepOpenDuringDispatch: (() -> Unit)? = null,
    onForceDismiss: (() -> Unit)? = null,
) {
    var recentChats by remember { mutableStateOf<List<ForwardRecentChatItem>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var localSearchQuery by remember { mutableStateOf("") }
    var contactSearchMatches by remember { mutableStateOf<List<ForwardRecentChatItem>>(emptyList()) }
    var localSelectedChats by remember(payload) { mutableStateOf<LinkedHashMap<String, ForwardRecentChatItem>>(LinkedHashMap()) }

    val activeSearchQuery = sessionState?.searchQuery ?: localSearchQuery
    val activeSelectedList = sessionState?.selectedChats ?: localSelectedChats.values.toList()
    val activeSelectedKeys =
        remember(activeSelectedList) {
            activeSelectedList.mapTo(HashSet()) { forwardSelectionKey(it) }
        }
    val activePhase = sessionState?.phase ?: ForwardSheetPhase.PICKING
    val isDispatching = activePhase == ForwardSheetPhase.DISPATCHING
    val multiSelectEnabled = onForwardToChats != null
    val effectiveCap = maxSelectionCount.coerceAtLeast(1)

    LaunchedEffect(payload) {
        isLoading = true
        recentChats = runCatching { onLoadRecentChats() }.getOrDefault(emptyList())
        isLoading = false
    }

    LaunchedEffect(activeSearchQuery, recentChats, searchDebounceMs) {
        val query = activeSearchQuery.trim()
        if (query.isEmpty() || onSearchContacts == null) {
            contactSearchMatches = emptyList()
            return@LaunchedEffect
        }
        if (searchDebounceMs > 0L) {
            delay(searchDebounceMs)
        }
        contactSearchMatches =
            runCatching { onSearchContacts(query, recentChats) }
                .onFailure { if (it is CancellationException) throw it }
                .getOrDefault(emptyList())
    }

    val displayedChats =
        remember(recentChats, activeSearchQuery, contactSearchMatches) {
            val filtered = RecentForwardChatsResolver.filterRecentChats(recentChats, activeSearchQuery)
            if (contactSearchMatches.isEmpty()) filtered else filtered + contactSearchMatches
        }

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        allowScrimDismiss = !isDispatching,
        confirmDismiss = { !isDispatching },
        scrollable = false,
        testTag = ConversationForwardSheetTestTags.SHEET,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .navigationBarsPadding(),
        ) {
            if (activePhase == ForwardSheetPhase.PICKING) {
                ForwardPickingContent(
                    payload = payload,
                    isLoading = isLoading,
                    searchQuery = activeSearchQuery,
                    onSearchQueryChange = { next ->
                        if (onSearchQueryChange != null) {
                            onSearchQueryChange(next)
                        } else {
                            localSearchQuery = next
                        }
                    },
                    displayedChats = displayedChats,
                    multiSelectEnabled = multiSelectEnabled,
                    selectedList = activeSelectedList,
                    selectedKeys = activeSelectedKeys,
                    effectiveCap = effectiveCap,
                    onNewMessage = { onNewMessage(payload) },
                    onChatRowClick = { chat ->
                        handleForwardChatRowClick(
                            chat = chat,
                            payload = payload,
                            multiSelectEnabled = multiSelectEnabled,
                            effectiveCap = effectiveCap,
                            onSelectChat = onSelectChat,
                            onToggleChatSelection = onToggleChatSelection,
                            localSelectedChats = localSelectedChats,
                            onUpdateLocalSelection = { localSelectedChats = it },
                        )
                    },
                    onRemoveSelectedChat = { chat ->
                        if (onRemoveSelectedChat != null) {
                            onRemoveSelectedChat(chat)
                        } else {
                            localSelectedChats =
                                LinkedHashMap(localSelectedChats).apply {
                                    remove(forwardSelectionKey(chat))
                                }
                        }
                    },
                    onEditSingleInCompose = { chat -> onSelectChat(chat, payload) },
                    onConfirmForward = { onForwardToChats?.invoke(activeSelectedList, payload) },
                )
            } else {
                ForwardNonPickingPhaseContent(
                    phase = activePhase,
                    sessionState = sessionState,
                    selectedCount = activeSelectedList.size,
                    onConfirmVaultBoundary = { onConfirmVaultBoundary?.invoke() },
                    onSelectSim = { subId -> onSelectSim?.invoke(subId) },
                    onCancelGuardStep = { onCancelGuardStep?.invoke() },
                    onSendNow = { onSendNow?.invoke() },
                    onRetryFailed = { onRetryFailed?.invoke() },
                    onKeepOpenDuringDispatch = { onKeepOpenDuringDispatch?.invoke() },
                    onForceDismiss = { (onForceDismiss ?: onDismiss).invoke() },
                )
            }
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun ForwardPickingContent(
    payload: PendingForwardPayload,
    isLoading: Boolean,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    displayedChats: List<ForwardRecentChatItem>,
    multiSelectEnabled: Boolean,
    selectedList: List<ForwardRecentChatItem>,
    selectedKeys: Set<String>,
    effectiveCap: Int,
    onNewMessage: () -> Unit,
    onChatRowClick: (ForwardRecentChatItem) -> Unit,
    onRemoveSelectedChat: (ForwardRecentChatItem) -> Unit,
    onEditSingleInCompose: (ForwardRecentChatItem) -> Unit,
    onConfirmForward: () -> Unit,
) {
    val hasPreview = payload.body.trim().isNotEmpty() || payload.attachmentUris.isNotEmpty()
    Column(modifier = Modifier.fillMaxWidth()) {
        LazyColumn(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .testTag(ConversationForwardSheetTestTags.CHAT_LIST),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "forward_header_title") {
                Text(
                    text = stringResource(R.string.inbox_forward_sheet_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.semantics { heading() },
                )
            }
            if (hasPreview) {
                item(key = "forward_header_preview") {
                    ForwardPayloadPreviewCard(payload = payload)
                }
            }
            item(key = "forward_header_search") {
                PrivateSmsSearchField(
                    value = searchQuery,
                    onValueChange = onSearchQueryChange,
                    label = stringResource(R.string.inbox_forward_search_label),
                    placeholder = stringResource(R.string.inbox_forward_search_placeholder),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(ConversationForwardSheetTestTags.SEARCH_FIELD),
                )
            }
            item(key = "forward_header_new_message") {
                ForwardNewMessageActionRow(onClick = onNewMessage)
            }
            item(key = "forward_header_divider") {
                HorizontalDivider()
            }
            forwardRecentChatListItems(
                isLoading = isLoading,
                searchQuery = searchQuery,
                displayedChats = displayedChats,
                multiSelectEnabled = multiSelectEnabled,
                selectedKeys = selectedKeys,
                isAtSelectionCap = selectedList.size >= effectiveCap,
                onSelectChat = onChatRowClick,
            )
            item(key = "forward_bottom_spacer") {
                Spacer(modifier = Modifier.height(8.dp))
            }
        }
        if (multiSelectEnabled && selectedList.isNotEmpty()) {
            ForwardMultiSelectBottomBar(
                selectedChats = selectedList,
                maxSelectionCount = effectiveCap,
                onRemoveChat = onRemoveSelectedChat,
                onEditSingleInCompose = onEditSingleInCompose,
                onConfirmForward = onConfirmForward,
            )
        }
    }
}

@Composable
private fun ForwardPayloadPreviewCard(payload: PendingForwardPayload) {
    val trimmedBody = payload.body.trim()
    val attachmentCount = payload.attachmentUris.size
    if (trimmedBody.isEmpty() && attachmentCount == 0) return
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(ConversationForwardSheetTestTags.PREVIEW_CARD),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (trimmedBody.isNotEmpty()) {
                Text(
                    text = trimmedBody,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            if (attachmentCount > 0) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AttachFile,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text =
                            pluralStringResource(
                                R.plurals.inbox_forward_attachment_count,
                                attachmentCount,
                                attachmentCount,
                            ),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}

@Composable
private fun ForwardNewMessageActionRow(onClick: () -> Unit) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(vertical = 6.dp)
                .testTag(ConversationForwardSheetTestTags.NEW_MESSAGE_BUTTON),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.size(40.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Outlined.Edit,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.inbox_forward_new_message),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = stringResource(R.string.inbox_forward_new_message_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Suppress("LongParameterList")
private fun LazyListScope.forwardRecentChatListItems(
    isLoading: Boolean,
    searchQuery: String,
    displayedChats: List<ForwardRecentChatItem>,
    multiSelectEnabled: Boolean,
    selectedKeys: Set<String>,
    isAtSelectionCap: Boolean,
    onSelectChat: (ForwardRecentChatItem) -> Unit,
) {
    if (isLoading) {
        item(key = "forward_loading") {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(120.dp),
                contentAlignment = Alignment.Center,
            ) {
                AccessibleProgressIndicator(
                    contentDescription = stringResource(R.string.inbox_forward_loading_cd),
                )
            }
        }
        return
    }
    if (displayedChats.isEmpty()) {
        item(key = "forward_empty") {
            ForwardEmptyStateNotice(searchQuery = searchQuery)
        }
        return
    }
    item(key = "forward_recent_heading") {
        Text(
            text = stringResource(R.string.inbox_forward_recent_chats_heading),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { heading() },
        )
    }
    items(items = displayedChats, key = { it.threadKey }) { chat ->
        val key =
            chat.threadKey.ifBlank {
                chat.recipientAddresses
                    .map(::normalizeRecipientKey)
                    .sorted()
                    .joinToString("|")
            }
        val isSelected = key in selectedKeys
        ForwardRecentChatRow(
            chat = chat,
            multiSelectEnabled = multiSelectEnabled,
            isSelected = isSelected,
            isSelectionDisabled = multiSelectEnabled && !isSelected && isAtSelectionCap,
            onClick = { onSelectChat(chat) },
        )
    }
}

@Composable
private fun ForwardRecentChatRow(
    chat: ForwardRecentChatItem,
    multiSelectEnabled: Boolean = false,
    isSelected: Boolean = false,
    isSelectionDisabled: Boolean = false,
    onClick: () -> Unit,
) {
    val resolvedSubtitle =
        if (chat.isGroup) {
            pluralStringResource(
                R.plurals.inbox_forward_group_participants,
                chat.recipientAddresses.size,
                chat.recipientAddresses.size,
            )
        } else {
            chat.subtitle
        }
    val interactionModifier =
        if (multiSelectEnabled) {
            Modifier.toggleable(
                value = isSelected,
                enabled = !isSelectionDisabled,
                role = Role.Checkbox,
                onValueChange = { onClick() },
            )
        } else {
            Modifier.clickable(role = Role.Button, onClick = onClick)
        }
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .then(interactionModifier)
                .padding(vertical = 8.dp)
                .testTag(ConversationForwardSheetTestTags.chatRow(chat.threadKey)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            shape = CircleShape,
            color =
                if (chat.isGroup) {
                    MaterialTheme.colorScheme.secondaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
            modifier = Modifier.size(40.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = if (chat.isGroup) Icons.Outlined.Groups else Icons.Outlined.Person,
                    contentDescription =
                        stringResource(
                            if (chat.isGroup) {
                                R.string.inbox_forward_group_badge_cd
                            } else {
                                R.string.inbox_forward_individual_badge_cd
                            },
                        ),
                    tint =
                        if (chat.isGroup) {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = chat.displayLabel,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (!resolvedSubtitle.isNullOrBlank()) {
                Text(
                    text = resolvedSubtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (multiSelectEnabled) {
            Spacer(modifier = Modifier.width(8.dp))
            Checkbox(
                checked = isSelected,
                onCheckedChange = null,
                enabled = !isSelectionDisabled,
                modifier = Modifier.testTag(ConversationForwardSheetTestTags.chatCheckbox(chat.threadKey)),
            )
        }
    }
}
