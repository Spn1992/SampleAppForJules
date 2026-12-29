@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms

import android.content.Context
import android.content.Intent
import androidx.activity.result.ActivityResultLauncher
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.mysmsapp.privatesms.core.common.SensitiveClipboardCopier
import com.mysmsapp.privatesms.core.common.runSuspendCatching
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.ThreadDraftSummary
import com.mysmsapp.privatesms.feature.settings.ChatFontSizeOption
import com.mysmsapp.privatesms.feature.settings.SettingsExperiencePreferencesStore
import dagger.Lazy
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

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

@Immutable
internal data class EffectiveChatFontScaleState(
    val fontScale: Float,
    val markLocalPinch: () -> Unit,
)

/**
 * Observes both Settings' `chat_font_size_option` and Conversation's pinch-to-zoom
 * `chat_font_scale` metadata rows off the main thread, resets in-session pinch overrides
 * whenever Settings writes a newer font size, and resolves the effective chat font scale.
 */
@Composable
internal fun rememberEffectiveChatFontScaleState(
    privateSmsDatabase: Lazy<PrivateSmsDatabase>?,
    liveFontScale: Float,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
): EffectiveChatFontScaleState {
    var hasLocalChatFontPinch by remember(privateSmsDatabase) { mutableStateOf(false) }
    var hasObservedInitialSettingsFontSize by remember(privateSmsDatabase) { mutableStateOf(false) }
    var lastSeenSettingsFontSizeUpdatedAt by remember(privateSmsDatabase) { mutableStateOf<Long?>(null) }
    val fontMetadataPair by
        produceState<Pair<AppMetadataEntity?, AppMetadataEntity?>>(
            initialValue = null to null,
            key1 = privateSmsDatabase,
            key2 = ioDispatcher,
        ) {
            val databaseProvider = privateSmsDatabase ?: return@produceState
            val dao = withContext(ioDispatcher) { databaseProvider.get().appMetadataDao() }
            combine(
                dao.observeByKey(SettingsExperiencePreferencesStore.KEY_CHAT_FONT_SIZE),
                dao.observeByKey(METADATA_KEY_CHAT_FONT_SCALE),
            ) { fontSizeMeta, fontScaleMeta ->
                fontSizeMeta to fontScaleMeta
            }.flowOn(ioDispatcher).collect { pair ->
                val updatedAt = pair.first?.updatedAtEpochMillis
                if (hasObservedInitialSettingsFontSize &&
                    updatedAt != null &&
                    updatedAt != lastSeenSettingsFontSizeUpdatedAt
                ) {
                    hasLocalChatFontPinch = false
                }
                hasObservedInitialSettingsFontSize = true
                lastSeenSettingsFontSizeUpdatedAt = updatedAt
                value = pair
            }
        }
    val markLocalPinch =
        remember(privateSmsDatabase) {
            {
                hasLocalChatFontPinch = true
            }
        }
    val effectiveChatFontScale =
        resolveEffectiveChatFontScale(
            fontSizeMeta = fontMetadataPair.first,
            fontScaleMeta = fontMetadataPair.second,
            liveFontScale = liveFontScale,
            hasLocalPinch = hasLocalChatFontPinch,
        )
    return EffectiveChatFontScaleState(
        fontScale = effectiveChatFontScale,
        markLocalPinch = markLocalPinch,
    )
}

/**
 * Defers resolving a lazily-injected database-backed [Flow] provider onto [ioDispatcher] so
 * synchronous Keystore unwrap, SQLCipher native library loading, and Room database creation
 * never run on the main thread during Compose startup.
 */
internal fun <T> lazyIoFlow(
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    provider: () -> Flow<T>,
): Flow<T> = flow { emitAll(provider()) }.flowOn(ioDispatcher)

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
    draftHydrationRevision: Int = 0,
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
        key3 = isRoleHeld to draftHydrationRevision,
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

internal fun filterFallbackReplyDrafts(rows: List<AppMetadataEntity>): Map<String, String> {
    if (rows.isEmpty()) return emptyMap()
    return buildMap(rows.size) {
        for (row in rows) {
            if (row.metadataKey.isNotBlank() && row.metadataValue.isNotBlank()) {
                put(row.metadataKey, row.metadataValue)
            }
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

internal inline fun <T> runCatchingNonCancellation(block: () -> T): Result<T> = runSuspendCatching(block)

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

private const val VAULTED_THREAD_DELETE_CHUNK_SIZE = 500

/**
 * Reconciles `vaulted_thread_rule` rows against remaining protected Vault messages (`VAULT_OWNED`
 * and Vault-originated `TRASH_OWNED`) and pre-registered Private Contacts after leaving Vault &
 * Recycle Bin so genuinely orphaned rules are removed in batched queries without revoking
 * protection for trashed or pre-registered Private Contacts.
 */
internal suspend fun cleanupOrphanedVaultedThreadRules(
    vaultTrashDao: VaultTrashDao,
    preRegisteredContactsStore: VaultPreRegisteredContactsStore,
): Int {
    val vaultedRules = vaultTrashDao.getAllVaultedThreads()
    if (vaultedRules.isEmpty()) return 0
    val activeVaultThreadIds = vaultTrashDao.getDistinctVaultOwnedThreadIds().toHashSet()
    val candidateRules = vaultedRules.filter { rule -> rule.threadId !in activeVaultThreadIds }
    if (candidateRules.isEmpty()) return 0

    // Fail closed if pre-registered Private Contacts metadata cannot be read or decoded.
    val preRegisteredAddresses = preRegisteredContactsStore.getNormalizedAddressesStrict()
    val vaultOriginatedTrash = loadVaultOriginatedTrashProtection(vaultTrashDao)
    val orphaned =
        collectOrphanedVaultedRuleKeys(
            candidateRules = candidateRules,
            preRegisteredAddresses = preRegisteredAddresses,
            vaultOriginatedTrash = vaultOriginatedTrash,
            vaultTrashDao = vaultTrashDao,
        )
    if (orphaned.threadIds.isEmpty()) return 0

    val protectedThreadIds = activeVaultThreadIds + vaultOriginatedTrash.threadIds
    val idsToDelete =
        vaultedRules
            .filter { rule ->
                shouldDeleteOrphanedVaultedRule(
                    rule = rule,
                    protectedThreadIds = protectedThreadIds,
                    preRegisteredAddresses = preRegisteredAddresses,
                    orphaned = orphaned,
                )
            }.map { it.threadId }
            .distinct()

    if (idsToDelete.isEmpty()) return 0
    for (chunk in idsToDelete.chunked(VAULTED_THREAD_DELETE_CHUNK_SIZE)) {
        vaultTrashDao.deleteVaultedThreadsByIds(chunk)
    }
    return idsToDelete.size
}

private data class OrphanedVaultedRuleKeys(
    val threadIds: Set<Long>,
    val trimmedKeysLower: Set<String>,
    val normalizedKeys: Set<String>,
)

private suspend fun collectOrphanedVaultedRuleKeys(
    candidateRules: List<com.mysmsapp.privatesms.core.database.VaultedThreadEntity>,
    preRegisteredAddresses: Set<String>,
    vaultOriginatedTrash: VaultOriginatedTrashProtection,
    vaultTrashDao: VaultTrashDao,
): OrphanedVaultedRuleKeys {
    var activeVaultAddresses: Set<String>? = null
    val orphanedThreadIds = HashSet<Long>()
    val orphanedTrimmedKeysLower = HashSet<String>()
    val orphanedNormalizedKeys = HashSet<String>()
    for (rule in candidateRules) {
        if (rule.threadId in vaultOriginatedTrash.threadIds) continue
        val ruleKey = rule.normalizedAddressKey.trim()
        val normalizedRuleKey =
            if (ruleKey.isNotEmpty()) SenderAddressNormalizer.DEFAULT.normalize(ruleKey) else ""
        val isProtectedByAddress =
            normalizedRuleKey.isNotEmpty() &&
                (
                    normalizedRuleKey in preRegisteredAddresses ||
                        normalizedRuleKey in vaultOriginatedTrash.normalizedAddresses ||
                        normalizedRuleKey in (
                            activeVaultAddresses ?: loadNormalizedVaultedAddresses(vaultTrashDao).also {
                                activeVaultAddresses = it
                            }
                        )
                )
        if (!isProtectedByAddress) {
            orphanedThreadIds += rule.threadId
            if (ruleKey.isNotEmpty()) orphanedTrimmedKeysLower += ruleKey.lowercase()
            if (normalizedRuleKey.isNotEmpty()) orphanedNormalizedKeys += normalizedRuleKey
        }
    }
    return OrphanedVaultedRuleKeys(
        threadIds = orphanedThreadIds,
        trimmedKeysLower = orphanedTrimmedKeysLower,
        normalizedKeys = orphanedNormalizedKeys,
    )
}

private fun shouldDeleteOrphanedVaultedRule(
    rule: com.mysmsapp.privatesms.core.database.VaultedThreadEntity,
    protectedThreadIds: Set<Long>,
    preRegisteredAddresses: Set<String>,
    orphaned: OrphanedVaultedRuleKeys,
): Boolean {
    if (rule.threadId in protectedThreadIds) return false
    val trimmed = rule.normalizedAddressKey.trim()
    val normalizedRuleKey = if (trimmed.isNotEmpty()) SenderAddressNormalizer.DEFAULT.normalize(trimmed) else ""
    if (normalizedRuleKey.isNotEmpty() && normalizedRuleKey in preRegisteredAddresses) {
        return false
    }
    return rule.threadId in orphaned.threadIds ||
        matchesOrphanedSenderKey(
            rawAddressKey = rule.normalizedAddressKey,
            orphanedTrimmedKeysLower = orphaned.trimmedKeysLower,
            orphanedNormalizedKeys = orphaned.normalizedKeys,
        )
}

private data class VaultOriginatedTrashProtection(
    val threadIds: Set<Long> = emptySet(),
    val normalizedAddresses: Set<String> = emptySet(),
)

private suspend fun loadVaultOriginatedTrashProtection(vaultTrashDao: VaultTrashDao): VaultOriginatedTrashProtection {
    if (vaultTrashDao.getHiddenMessageSummaryCounts().vaultOriginatedTrashCount <= 0) {
        return VaultOriginatedTrashProtection()
    }
    val threadIds = HashSet<Long>()
    val normalizedAddresses = HashSet<String>()
    var afterMessageMetaId = 0L
    while (true) {
        val page = vaultTrashDao.getHiddenMessageMetasPage(afterMessageMetaId, VAULTED_THREAD_DELETE_CHUNK_SIZE)
        if (page.isEmpty()) break
        for (row in page) {
            if (row.storageState != MessageStorageState.TRASH_OWNED ||
                row.originBeforeTrash != MessageStorageState.VAULT_OWNED
            ) {
                continue
            }
            threadIds += row.threadId
            val normalized =
                row.address
                    .trim()
                    .takeIf { it.isNotEmpty() }
                    ?.let(SenderAddressNormalizer.DEFAULT::normalize)
                    .orEmpty()
                    .ifEmpty { row.normalizedAddress.trim() }
            if (normalized.isNotEmpty()) {
                normalizedAddresses += normalized
            }
        }
        if (page.size < VAULTED_THREAD_DELETE_CHUNK_SIZE) break
        afterMessageMetaId = page.last().messageMetaId
    }
    return VaultOriginatedTrashProtection(
        threadIds = threadIds,
        normalizedAddresses = normalizedAddresses,
    )
}

private suspend fun loadNormalizedVaultedAddresses(vaultTrashDao: VaultTrashDao): Set<String> =
    vaultTrashDao
        .getDistinctVaultedAddresses()
        .mapNotNull { address ->
            address.trim().takeIf { it.isNotEmpty() }?.let(SenderAddressNormalizer.DEFAULT::normalize)
        }.toHashSet()

private fun matchesOrphanedSenderKey(
    rawAddressKey: String,
    orphanedTrimmedKeysLower: Set<String>,
    orphanedNormalizedKeys: Set<String>,
): Boolean {
    val trimmed = rawAddressKey.trim()
    if (trimmed.isEmpty()) return false
    val lowered = trimmed.lowercase()
    if (lowered in orphanedTrimmedKeysLower) return true
    if (orphanedNormalizedKeys.isEmpty()) return false
    val normalized = SenderAddressNormalizer.DEFAULT.normalize(trimmed)
    return normalized.isNotEmpty() &&
        (normalized.lowercase() in orphanedTrimmedKeysLower || normalized in orphanedNormalizedKeys)
}

/**
 * Coordinates off-main-thread default SMS role checks and [BackgroundInboxSorter.syncAuthorizationState]
 * calls while cancelling and discarding stale in-flight resume refreshes across rapid pause/resume cycles.
 */
internal class AsyncRoleRefreshCoordinator(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
) {
    private val lock = Any()
    private val latestGeneration = AtomicLong(0L)
    private var activeResumeJob: Job? = null

    fun launchResumeRefresh(
        readRoleAndSync: () -> Boolean,
        onResultOnMain: (currentlyHeld: Boolean) -> Unit,
    ): Job {
        val requestGeneration = latestGeneration.incrementAndGet()
        val job: Job
        synchronized(lock) {
            activeResumeJob?.cancel()
            job =
                scope.launch(ioDispatcher) {
                    val currentlyHeld = readRoleAndSync()
                    if (!isActive || latestGeneration.get() != requestGeneration) {
                        return@launch
                    }
                    withContext(mainDispatcher) {
                        if (latestGeneration.get() == requestGeneration) {
                            onResultOnMain(currentlyHeld)
                        }
                    }
                }
            activeResumeJob = job
        }
        return job
    }

    fun cancelResumeRefresh() {
        latestGeneration.incrementAndGet()
        synchronized(lock) {
            activeResumeJob?.cancel()
            activeResumeJob = null
        }
    }

    fun launchRolePickerReturn(
        readRoleAndSync: () -> Boolean,
        onResultOnMain: (currentlyHeld: Boolean, isLatestGeneration: Boolean) -> Unit,
    ): Job {
        val requestGeneration = latestGeneration.incrementAndGet()
        synchronized(lock) {
            activeResumeJob?.cancel()
            activeResumeJob = null
        }
        return scope.launch(ioDispatcher) {
            val currentlyHeld = readRoleAndSync()
            withContext(mainDispatcher) {
                onResultOnMain(currentlyHeld, latestGeneration.get() == requestGeneration)
            }
        }
    }
}

/**
 * Host-level foreground resume effect that offloads `smsRoleController.isSmsRoleHeld()` and
 * `backgroundInboxSorter.syncAuthorizationState()` onto [ioDispatcher], cancelling stale
 * in-flight refreshes on pause or disposal.
 */
@Composable
@Suppress("LongParameterList")
internal fun HostRoleResumeRefreshEffect(
    onboardingState: OnboardingCompletionState,
    smsRoleController: SmsRoleController,
    backgroundInboxSorter: BackgroundInboxSorter,
    roleRefreshCoordinator: AsyncRoleRefreshCoordinator,
    currentIsRoleHeld: () -> Boolean,
    onRoleStateUpdated: (currentlyHeld: Boolean, previouslyHeld: Boolean) -> Unit,
) {
    val latestCurrentIsRoleHeld by rememberUpdatedState(currentIsRoleHeld)
    val latestOnRoleStateUpdated by rememberUpdatedState(onRoleStateUpdated)

    LifecycleResumeEffect(onboardingState, smsRoleController, backgroundInboxSorter, roleRefreshCoordinator) {
        val previouslyHeld = latestCurrentIsRoleHeld()
        roleRefreshCoordinator.launchResumeRefresh(
            readRoleAndSync = {
                val currentlyHeld = smsRoleController.isSmsRoleHeld()
                backgroundInboxSorter.syncAuthorizationState()
                currentlyHeld
            },
            onResultOnMain = { currentlyHeld ->
                latestOnRoleStateUpdated(currentlyHeld, previouslyHeld)
            },
        )
        onPauseOrDispose {
            roleRefreshCoordinator.cancelResumeRefresh()
        }
    }
}
