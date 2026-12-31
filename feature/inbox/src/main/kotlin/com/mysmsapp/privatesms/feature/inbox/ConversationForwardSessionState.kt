package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import com.mysmsapp.privatesms.core.database.VaultMembershipSnapshot
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import org.json.JSONArray
import org.json.JSONObject

enum class ForwardSheetPhase {
    PICKING,
    VAULT_BOUNDARY_CONFIRM,
    SIM_SELECTION,
    COUNTDOWN,
    DISPATCHING,
    PARTIAL_FAILURE,
}

@Immutable
data class ForwardCountdownUiState(
    val remainingSeconds: Int,
    val totalSeconds: Int,
    val targetCount: Int,
)

@Immutable
data class ForwardProgressUiState(
    val completedCount: Int,
    val totalCount: Int,
    val sentCount: Int = 0,
    val failedCount: Int = 0,
)

@Immutable
data class ForwardFailedTargetUiItem(
    val target: ForwardRecentChatItem,
    val reason: ForwardFanOutFailureReason,
    val localizedReason: String,
)

@Immutable
data class ConversationForwardSessionState(
    val payload: PendingForwardPayload,
    val searchQuery: String = "",
    val selectedChats: List<ForwardRecentChatItem> = emptyList(),
    val phase: ForwardSheetPhase = ForwardSheetPhase.PICKING,
    val isSourceVaultOwnedThread: Boolean = false,
    val vaultBoundaryConfirmed: Boolean = false,
    val selectedSubscriptionId: Int? = null,
    val availableSims: List<ActiveSimSlot> = emptyList(),
    val countdown: ForwardCountdownUiState? = null,
    val progress: ForwardProgressUiState? = null,
    val sentCount: Int = 0,
    val totalTargetCount: Int = 0,
    val abortedFailureReason: ForwardFanOutFailureReason? = null,
    val abortedErrorMessage: String? = null,
    val failedTargets: List<ForwardFailedTargetUiItem> = emptyList(),
    val showInFlightDismissWarning: Boolean = false,
) {
    val isDispatching: Boolean
        get() = phase == ForwardSheetPhase.DISPATCHING
}

internal fun resolveForwardFailureReasonMessage(
    context: Context?,
    reason: ForwardFanOutFailureReason,
): String {
    val resId = forwardFailureReasonStringRes(reason)
    return context?.getString(resId) ?: fallbackForwardFailureReasonMessage(reason)
}

@StringRes
private fun forwardFailureReasonStringRes(reason: ForwardFanOutFailureReason): Int =
    when (reason) {
        ForwardFanOutFailureReason.ATTACHMENT_UNREADABLE -> R.string.inbox_forward_reason_attachment_unreadable
        ForwardFanOutFailureReason.VAULT_LOCKED_OR_BLOCKED -> R.string.inbox_forward_reason_vault_blocked
        ForwardFanOutFailureReason.VAULT_STATE_UNAVAILABLE -> R.string.inbox_forward_reason_vault_unavailable
        ForwardFanOutFailureReason.EMPTY_RECIPIENTS -> R.string.inbox_forward_reason_empty_recipients
        ForwardFanOutFailureReason.MMS_UNAVAILABLE -> R.string.inbox_forward_reason_mms_unavailable
        ForwardFanOutFailureReason.GROUP_MMS_UNSUPPORTED -> R.string.inbox_forward_reason_group_mms_unsupported
        ForwardFanOutFailureReason.PERMISSION_DENIED -> R.string.inbox_forward_reason_permission_denied
        ForwardFanOutFailureReason.SMS_SEND_FAILED -> R.string.inbox_forward_reason_sms_failed
        ForwardFanOutFailureReason.MMS_REJECTED -> R.string.inbox_forward_reason_mms_rejected
        ForwardFanOutFailureReason.MMS_SEND_FAILED -> R.string.inbox_forward_reason_mms_failed
        ForwardFanOutFailureReason.VAULT_MMS_FAILED -> R.string.inbox_forward_reason_vault_mms_failed
    }

private fun fallbackForwardFailureReasonMessage(reason: ForwardFanOutFailureReason): String =
    when (reason) {
        ForwardFanOutFailureReason.ATTACHMENT_UNREADABLE -> "Could not read forwarded attachment."
        ForwardFanOutFailureReason.VAULT_LOCKED_OR_BLOCKED -> "Blocked by Private Vault while locked."
        ForwardFanOutFailureReason.VAULT_STATE_UNAVAILABLE -> "Could not verify Private Vault status."
        ForwardFanOutFailureReason.EMPTY_RECIPIENTS -> "Recipient address is missing."
        ForwardFanOutFailureReason.MMS_UNAVAILABLE -> "MMS sending is unavailable."
        ForwardFanOutFailureReason.GROUP_MMS_UNSUPPORTED -> "Group MMS is not supported on this SIM."
        ForwardFanOutFailureReason.PERMISSION_DENIED -> "SMS permission is required to send."
        ForwardFanOutFailureReason.SMS_SEND_FAILED -> "SMS failed to send."
        ForwardFanOutFailureReason.MMS_REJECTED -> "MMS was rejected by the carrier."
        ForwardFanOutFailureReason.MMS_SEND_FAILED -> "MMS failed to send."
        ForwardFanOutFailureReason.VAULT_MMS_FAILED -> "Private Vault MMS failed to send."
    }

internal fun forwardSelectionKey(chat: ForwardRecentChatItem): String =
    chat.threadKey.ifBlank {
        chat.recipientAddresses
            .map { address ->
                com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
                    .normalizePhoneKey(address)
                    .ifEmpty { address.trim().lowercase() }
            }.sorted()
            .joinToString("|")
    }

internal fun isVaultSensitiveForwardSession(state: ConversationForwardSessionState): Boolean =
    state.isSourceVaultOwnedThread ||
        state.vaultBoundaryConfirmed ||
        state.phase == ForwardSheetPhase.VAULT_BOUNDARY_CONFIRM ||
        state.payload.attachmentUris.any(::isVaultAttachmentUri) ||
        state.selectedChats.any { it.isVaultOwned } ||
        state.failedTargets.any { item ->
            item.target.isVaultOwned ||
                item.reason == ForwardFanOutFailureReason.VAULT_LOCKED_OR_BLOCKED ||
                item.reason == ForwardFanOutFailureReason.VAULT_MMS_FAILED
        }

private fun isVaultAttachmentUri(uri: String): Boolean {
    val normalized = uri.trim().lowercase()
    return normalized.contains("vault_attachments") ||
        normalized.contains("vault_media") ||
        normalized.endsWith(".tink")
}

internal suspend fun resolveVaultTagSnapshot(
    isPrivateVaultLocked: Boolean,
    vaultSnapshot: VaultMembershipSnapshot,
    loadLockedSnapshot: suspend () -> VaultMembershipSnapshot?,
): VaultMembershipSnapshot =
    if (isPrivateVaultLocked) {
        vaultSnapshot
    } else {
        loadLockedSnapshot() ?: VaultMembershipSnapshot.EMPTY
    }

internal object ForwardSessionSavedStateCodec {
    private const val SAVED_STATE_KEY = "conversation_forward_session_json"

    fun save(
        savedStateHandle: SavedStateHandle?,
        state: ConversationForwardSessionState?,
    ) {
        if (savedStateHandle == null) return
        if (state == null || isVaultSensitiveForwardSession(state)) {
            savedStateHandle.remove<String>(SAVED_STATE_KEY)
            return
        }
        val json = encode(state)
        savedStateHandle[SAVED_STATE_KEY] = json
    }

    fun restore(
        savedStateHandle: SavedStateHandle?,
        context: Context?,
    ): ConversationForwardSessionState? {
        val raw = savedStateHandle?.get<String>(SAVED_STATE_KEY) ?: return null
        val decoded = runCatching { decode(raw, context) }.getOrNull()
        if (decoded == null) {
            savedStateHandle.remove<String>(SAVED_STATE_KEY)
        }
        return decoded
    }

    internal fun encode(state: ConversationForwardSessionState): String {
        val root = JSONObject()
        root.put("body", state.payload.body)
        root.put("attachmentUris", JSONArray(state.payload.attachmentUris))
        root.put("searchQuery", state.searchQuery)
        root.put("selectedChats", encodeChats(state.selectedChats))
        root.put("phase", state.phase.name)
        root.put("isSourceVaultOwnedThread", state.isSourceVaultOwnedThread)
        root.put("vaultBoundaryConfirmed", state.vaultBoundaryConfirmed)
        if (state.selectedSubscriptionId != null) {
            root.put("selectedSubscriptionId", state.selectedSubscriptionId)
        }
        root.put("sentCount", state.sentCount)
        root.put("totalTargetCount", state.totalTargetCount)
        if (state.abortedFailureReason != null) {
            root.put("abortedFailureReason", state.abortedFailureReason.name)
        }
        root.put("failedTargets", encodeFailedTargets(state.failedTargets))
        return root.toString()
    }

    internal fun decode(
        raw: String,
        context: Context?,
    ): ConversationForwardSessionState? {
        val root = JSONObject(raw)
        val isSourceVaultOwned = root.optBoolean("isSourceVaultOwnedThread", false)
        val vaultBoundaryConfirmed = root.optBoolean("vaultBoundaryConfirmed", false)
        if (isSourceVaultOwned || vaultBoundaryConfirmed) return null
        val body = root.optString("body", "")
        val attachmentsArray = root.optJSONArray("attachmentUris") ?: JSONArray()
        val attachmentUris =
            buildList(attachmentsArray.length()) {
                for (index in 0 until attachmentsArray.length()) {
                    add(attachmentsArray.optString(index, ""))
                }
            }.filter { it.isNotEmpty() }
        val selectedChats = decodeChats(root.optJSONArray("selectedChats"))
        val failedTargets = decodeFailedTargets(root.optJSONArray("failedTargets"), context)
        val rawPhase =
            runCatching { ForwardSheetPhase.valueOf(root.optString("phase", ForwardSheetPhase.PICKING.name)) }
                .getOrDefault(ForwardSheetPhase.PICKING)
        if (rawPhase == ForwardSheetPhase.VAULT_BOUNDARY_CONFIRM) return null
        val restoredPhase =
            when (rawPhase) {
                ForwardSheetPhase.DISPATCHING,
                ForwardSheetPhase.COUNTDOWN,
                -> if (failedTargets.isNotEmpty()) ForwardSheetPhase.PARTIAL_FAILURE else ForwardSheetPhase.PICKING
                else -> rawPhase
            }
        val abortedReason =
            root
                .optString("abortedFailureReason", "")
                .takeIf { it.isNotEmpty() }
                ?.let { runCatching { ForwardFanOutFailureReason.valueOf(it) }.getOrNull() }
        val selectedSubId =
            if (root.has("selectedSubscriptionId")) root.optInt("selectedSubscriptionId") else null
        val decoded =
            ConversationForwardSessionState(
                payload = PendingForwardPayload(body = body, attachmentUris = attachmentUris),
                searchQuery = root.optString("searchQuery", ""),
                selectedChats = selectedChats,
                phase = restoredPhase,
                isSourceVaultOwnedThread = false,
                vaultBoundaryConfirmed = false,
                selectedSubscriptionId = selectedSubId,
                sentCount = root.optInt("sentCount", 0),
                totalTargetCount = root.optInt("totalTargetCount", 0),
                abortedFailureReason = abortedReason,
                abortedErrorMessage = abortedReason?.let { resolveForwardFailureReasonMessage(context, it) },
                failedTargets = failedTargets,
            )
        return decoded.takeUnless(::isVaultSensitiveForwardSession)
    }

    private fun encodeChats(chats: List<ForwardRecentChatItem>): JSONArray {
        val array = JSONArray()
        for (chat in chats) {
            array.put(encodeChat(chat))
        }
        return array
    }

    private fun encodeChat(chat: ForwardRecentChatItem): JSONObject =
        JSONObject().apply {
            put("threadKey", chat.threadKey)
            put("threadId", chat.threadId)
            put("recipientAddresses", JSONArray(chat.recipientAddresses))
            put("displayLabel", chat.displayLabel)
            if (chat.subtitle != null) put("subtitle", chat.subtitle)
            put("isGroup", chat.isGroup)
            put("timestampEpochMs", chat.timestampEpochMs)
        }

    private fun decodeChats(array: JSONArray?): List<ForwardRecentChatItem> {
        if (array == null) return emptyList()
        return buildList(array.length()) {
            for (index in 0 until array.length()) {
                val obj = array.optJSONObject(index) ?: continue
                add(decodeChat(obj))
            }
        }
    }

    private fun decodeChat(obj: JSONObject): ForwardRecentChatItem {
        val recipientsArray = obj.optJSONArray("recipientAddresses") ?: JSONArray()
        val recipients =
            buildList(recipientsArray.length()) {
                for (index in 0 until recipientsArray.length()) {
                    add(recipientsArray.optString(index, ""))
                }
            }.filter { it.isNotEmpty() }
        return ForwardRecentChatItem(
            threadKey = obj.optString("threadKey", ""),
            threadId = obj.optLong("threadId", -1L),
            recipientAddresses = recipients,
            displayLabel = obj.optString("displayLabel", ""),
            subtitle = if (obj.has("subtitle")) obj.optString("subtitle") else null,
            isGroup = obj.optBoolean("isGroup", false),
            timestampEpochMs = obj.optLong("timestampEpochMs", 0L),
            isVaultOwned = obj.optBoolean("isVaultOwned", false),
        )
    }

    private fun encodeFailedTargets(items: List<ForwardFailedTargetUiItem>): JSONArray {
        val array = JSONArray()
        for (item in items) {
            val obj = JSONObject()
            obj.put("target", encodeChat(item.target))
            obj.put("reason", item.reason.name)
            array.put(obj)
        }
        return array
    }

    private fun decodeFailedTargets(
        array: JSONArray?,
        context: Context?,
    ): List<ForwardFailedTargetUiItem> {
        if (array == null) return emptyList()
        return buildList(array.length()) {
            for (index in 0 until array.length()) {
                val obj = array.optJSONObject(index) ?: continue
                val targetObj = obj.optJSONObject("target") ?: continue
                val reason =
                    runCatching {
                        ForwardFanOutFailureReason.valueOf(obj.optString("reason", ""))
                    }.getOrDefault(ForwardFanOutFailureReason.SMS_SEND_FAILED)
                add(
                    ForwardFailedTargetUiItem(
                        target = decodeChat(targetObj),
                        reason = reason,
                        localizedReason = resolveForwardFailureReasonMessage(context, reason),
                    ),
                )
            }
        }
    }
}
