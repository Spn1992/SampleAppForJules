package com.mysmsapp.privatesms

import android.content.Context
import android.content.Intent
import androidx.activity.result.ActivityResultLauncher
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import com.mysmsapp.privatesms.core.common.SensitiveClipboardCopier
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.ThreadDraftSummary
import com.mysmsapp.privatesms.feature.inbox.InboxMessagesRepository
import com.mysmsapp.privatesms.feature.settings.ChatFontSizeOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal const val METADATA_KEY_CHAT_FONT_SCALE = "chat_font_scale"
internal const val APP_CHAT_FONT_SCALE_MIN = 0.85f
internal const val APP_CHAT_FONT_SCALE_MAX = 1.6f
internal const val APP_CHAT_FONT_SCALE_DEFAULT = 1.0f

private const val CHAT_FONT_SCALE_SMALL = 0.85f
private const val CHAT_FONT_SCALE_NORMAL = 1.0f
private const val CHAT_FONT_SCALE_LARGE = 1.2f
private const val CHAT_FONT_SCALE_EXTRA_LARGE = 1.4f

internal fun ChatFontSizeOption.toChatFontScale(): Float =
    when (this) {
        ChatFontSizeOption.SMALL -> CHAT_FONT_SCALE_SMALL
        ChatFontSizeOption.NORMAL -> CHAT_FONT_SCALE_NORMAL
        ChatFontSizeOption.LARGE -> CHAT_FONT_SCALE_LARGE
        ChatFontSizeOption.EXTRA_LARGE -> CHAT_FONT_SCALE_EXTRA_LARGE
    }

internal fun sanitizeAppChatFontScale(scale: Float): Float =
    if (scale.isFinite()) {
        scale.coerceIn(APP_CHAT_FONT_SCALE_MIN, APP_CHAT_FONT_SCALE_MAX)
    } else {
        APP_CHAT_FONT_SCALE_DEFAULT
    }

/**
 * Reconciles Settings' discrete `chat_font_size_option` preference with Conversation's
 * pinch-to-zoom `chat_font_scale` preference using update timestamps so whichever the user
 * changed most recently takes effect, while keeping active in-session pinch adjustments
 * responsive without snap-back.
 */
internal fun resolveEffectiveChatFontScale(
    fontSizeMeta: AppMetadataEntity?,
    fontScaleMeta: AppMetadataEntity?,
    liveFontScale: Float,
    hasLocalPinch: Boolean,
): Float {
    if (hasLocalPinch) {
        return sanitizeAppChatFontScale(liveFontScale)
    }
    val parsedPinchScale =
        fontScaleMeta
            ?.metadataValue
            ?.toFloatOrNull()
            ?.let(::sanitizeAppChatFontScale)
    val settingsScale =
        fontSizeMeta
            ?.metadataValue
            ?.let { ChatFontSizeOption.fromStorageValue(it).toChatFontScale() }
    return when {
        settingsScale != null &&
            (parsedPinchScale == null || fontSizeMeta.updatedAtEpochMillis >= fontScaleMeta.updatedAtEpochMillis) ->
            settingsScale
        parsedPinchScale != null -> parsedPinchScale
        else -> sanitizeAppChatFontScale(liveFontScale)
    }
}

/**
 * Caches in-memory draft merging with [remember] keyed on [threads] and [draftsByThreadKey]
 * so unrelated root recompositions do not re-map every thread on the main thread, then
 * hydrates fallback database drafts asynchronously only when inputs change.
 */
@Composable
internal fun rememberHydratedThreadDraftPreviews(
    threads: List<InboxThreadSummary>,
    draftsByThreadKey: Map<String, ThreadDraftSummary>,
    isRoleHeld: Boolean,
    mergeInMemory: (List<InboxThreadSummary>, Map<String, ThreadDraftSummary>) -> List<InboxThreadSummary> =
        { currentThreads, currentDrafts ->
            mergeThreadDraftPreviews(
                threads = currentThreads,
                draftsByThreadKey = currentDrafts,
            )
        },
    hydrateFallback: suspend (List<InboxThreadSummary>, Map<String, ThreadDraftSummary>) -> List<InboxThreadSummary>,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
): State<List<InboxThreadSummary>> {
    val inMemoryMerged =
        remember(threads, draftsByThreadKey) {
            mergeInMemory(threads, draftsByThreadKey)
        }
    return produceState(
        initialValue = inMemoryMerged,
        key1 = threads,
        key2 = draftsByThreadKey,
        key3 = isRoleHeld,
    ) {
        value = inMemoryMerged
        if (threads.isEmpty()) return@produceState
        val hydrated =
            withContext(ioDispatcher) {
                hydrateFallback(threads, draftsByThreadKey)
            }
        if (hydrated != inMemoryMerged) {
            value = hydrated
        }
    }
}

/**
 * Launches the system default SMS role picker inline via [roleLauncher], falling back to the
 * system default apps picker intent and finally [onFallbackOpenSettings] if unavailable.
 */
internal fun launchInlineDefaultSmsRolePicker(
    smsRoleController: SmsRoleController,
    roleLauncher: ActivityResultLauncher<Intent>,
    createFallbackPickerIntent: () -> Intent?,
    onFallbackOpenSettings: () -> Unit,
) {
    val primaryLaunched =
        runCatching {
            roleLauncher.launch(smsRoleController.createRequestSmsRoleIntent())
        }.isSuccess
    if (primaryLaunched) return

    val fallbackLaunched =
        runCatching {
            val fallbackIntent = createFallbackPickerIntent() ?: error("Fallback picker intent unavailable")
            roleLauncher.launch(fallbackIntent)
        }.isSuccess
    if (!fallbackLaunched) {
        onFallbackOpenSettings()
    }
}

internal fun shouldShowDeviceIntegrityWarning(
    isRootOrTamperDetected: Boolean,
    isDismissalStateHydrated: Boolean,
    isDismissed: Boolean,
): Boolean = isRootOrTamperDetected && isDismissalStateHydrated && !isDismissed

internal inline fun <T> runCatchingNonCancellation(block: () -> T): Result<T> =
    runCatching(block).onFailure { error ->
        if (error is CancellationException) throw error
    }

/**
 * Copies a conversation message body to the clipboard via [SensitiveClipboardCopier], marking OTP
 * messages as sensitive and wiring [otpClipboardAutoClearSeconds] so copied OTP messages honor
 * clipboard auto-clear instead of bypassing it.
 */
internal fun copyConversationMessageToClipboard(
    context: Context,
    label: String,
    messageBody: String,
    isOtp: Boolean,
    otpClipboardAutoClearSeconds: Int,
): Boolean =
    SensitiveClipboardCopier.copyText(
        context = context,
        label = label,
        text = messageBody,
        isSensitive = isOtp,
        autoClearDelaySeconds = if (isOtp) otpClipboardAutoClearSeconds.coerceAtLeast(0) else 0,
    )

/**
 * Reconciles `vaulted_thread_rule` rows against remaining `VAULT_OWNED` messages after leaving
 * Vault & Recycle Bin so any thread that was unvaulted (even if Android assigned a new thread ID
 * on restore) has its stale vaulted-thread rule removed via [InboxMessagesRepository].
 */
internal suspend fun cleanupOrphanedVaultedThreadRules(
    vaultTrashDao: VaultTrashDao,
    inboxMessagesRepository: InboxMessagesRepository,
): Int {
    val vaultedRules = vaultTrashDao.getAllVaultedThreads()
    if (vaultedRules.isEmpty()) return 0
    var activeVaultAddresses: Set<String>? = null
    var cleanedCount = 0
    for (rule in vaultedRules) {
        if (vaultTrashDao.existsMessageInThreadWithState(rule.threadId, MessageStorageState.VAULT_OWNED)) {
            continue
        }
        val ruleKey = rule.normalizedAddressKey.trim()
        val normalizedRuleKey =
            if (ruleKey.isNotEmpty()) {
                SenderAddressNormalizer.DEFAULT.normalize(ruleKey)
            } else {
                ""
            }
        val stillHasVaultedAddress =
            if (normalizedRuleKey.isNotEmpty()) {
                val addresses =
                    activeVaultAddresses
                        ?: vaultTrashDao
                            .getDistinctVaultedAddresses()
                            .mapNotNull { address ->
                                val trimmed = address.trim()
                                trimmed.takeIf { it.isNotEmpty() }?.let(SenderAddressNormalizer.DEFAULT::normalize)
                            }.toSet()
                            .also { activeVaultAddresses = it }
                normalizedRuleKey in addresses
            } else {
                false
            }
        if (!stillHasVaultedAddress) {
            cleanedCount +=
                inboxMessagesRepository.cleanupVaultedThreadRulesForUnvaultedThread(
                    originalThreadId = rule.threadId,
                    senderAddress = ruleKey.ifEmpty { null },
                )
        }
    }
    return cleanedCount
}
