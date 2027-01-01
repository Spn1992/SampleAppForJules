package com.mysmsapp.privatesms.core.telephony.autoreply

import android.content.Context
import android.telephony.SubscriptionManager
import com.mysmsapp.privatesms.core.common.OtpCodeExtractor
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.SenderKind
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.custody.CellularRoamingChecker
import com.mysmsapp.privatesms.core.telephony.custody.DirectBootGuard
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.custody.runCatchingNonCancellation
import com.mysmsapp.privatesms.core.telephony.mms.persistence.resolveActiveSimSelfNumbers
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Inbound SMS metadata supplied by `InboundMessagePostPersistenceCoordinator` to evaluate
 * Away Mode auto-reply eligibility.
 */
data class AwayModeInboundCandidate(
    val senderAddress: String?,
    val body: String,
    val subId: Int,
    val threadId: Long?,
    val receivedAtEpochMs: Long,
    val isOneToOneSms: Boolean = true,
    val isSavedContact: Boolean = false,
    val isVaulted: Boolean = false,
    val isQuarantined: Boolean = false,
    val isMuted: Boolean = false,
    val category: SmsCategory? = null,
    val isOtpMessage: Boolean = false,
    val isScamFlagged: Boolean = false,
    val vaultPreVerified: Boolean = false,
    val blocklistPreVerified: Boolean = false,
)

/**
 * Evaluates inbound 1-to-1 SMS messages against offline Away Mode settings and strict anti-loop
 * safety guards, persisting per-sender cooldown timestamps *before* dispatching outbound replies.
 */
@Singleton
@Suppress("LongParameterList")
class AwayModeAutoReplyEvaluator private constructor(
    private val preferencesStoreProvider: () -> AwayModePreferencesStore?,
    private val statusNotifier: AwayModeStatusNotifier,
    private val expirationScheduler: AwayModeExpirationScheduler,
    private val sendOutboundSms: suspend (recipient: String, body: String, subId: Int, timestampEpochMs: Long) -> OutboundSmsResult,
    private val cellularRoamingChecker: CellularRoamingChecker,
    private val activeSimProvider: ActiveSimProvider,
    private val blockRuleMatcherProvider: (() -> BlockRuleMatcher?)?,
    private val vaultTrashDaoProvider: (() -> VaultTrashDao?)?,
    private val vaultMembershipResolverProvider: (() -> VaultMembershipResolver?)? = null,
    private val isUserUnlocked: () -> Boolean,
    private val clockMillis: () -> Long,
    private val zoneIdProvider: () -> ZoneId,
) {
    private val cooldownMutex = Mutex()

    @Inject
    constructor(
        @ApplicationContext context: Context,
        preferencesStore: Lazy<AwayModePreferencesStore>,
        statusNotifier: AwayModeStatusNotifier,
        expirationScheduler: AwayModeExpirationScheduler,
        outboundSmsCustodyHandler: Lazy<OutboundSmsCustodyHandler>,
        cellularRoamingChecker: CellularRoamingChecker,
        activeSimProvider: ActiveSimProvider,
        blockRuleMatcher: Lazy<BlockRuleMatcher>,
        vaultTrashDao: Lazy<VaultTrashDao>,
        vaultMembershipResolver: Lazy<VaultMembershipResolver>,
    ) : this(
        preferencesStoreProvider = { preferencesStore.get() },
        statusNotifier = statusNotifier,
        expirationScheduler = expirationScheduler,
        sendOutboundSms = { recipient, body, subId, timestampEpochMs ->
            outboundSmsCustodyHandler.get().sendAndPersistSmsSuspend(
                recipients = listOf(recipient),
                body = body,
                subId = subId,
                timestampEpochMs = timestampEpochMs,
            )
        },
        cellularRoamingChecker = cellularRoamingChecker,
        activeSimProvider = activeSimProvider,
        blockRuleMatcherProvider = { blockRuleMatcher.get() },
        vaultTrashDaoProvider = { vaultTrashDao.get() },
        vaultMembershipResolverProvider = { vaultMembershipResolver.get() },
        isUserUnlocked = { DirectBootGuard.isUserUnlocked(context) },
        clockMillis = { System.currentTimeMillis() },
        zoneIdProvider = { ZoneId.systemDefault() },
    )

    internal constructor(
        preferencesStore: AwayModePreferencesStore,
        statusNotifier: AwayModeStatusNotifier = NoOpAwayModeStatusNotifier,
        expirationScheduler: AwayModeExpirationScheduler = NoOpAwayModeExpirationScheduler,
        sendOutboundSms: suspend (recipient: String, body: String, subId: Int, timestampEpochMs: Long) -> OutboundSmsResult,
        cellularRoamingChecker: CellularRoamingChecker = CellularRoamingChecker { false },
        activeSimProvider: ActiveSimProvider = com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider,
        blockRuleMatcher: BlockRuleMatcher? = null,
        vaultTrashDao: VaultTrashDao? = null,
        vaultMembershipResolver: VaultMembershipResolver? = null,
        isUserUnlocked: () -> Boolean = { true },
        clockMillis: () -> Long = { System.currentTimeMillis() },
        zoneIdProvider: () -> ZoneId = { ZoneId.systemDefault() },
    ) : this(
        preferencesStoreProvider = { preferencesStore },
        statusNotifier = statusNotifier,
        expirationScheduler = expirationScheduler,
        sendOutboundSms = sendOutboundSms,
        cellularRoamingChecker = cellularRoamingChecker,
        activeSimProvider = activeSimProvider,
        blockRuleMatcherProvider = blockRuleMatcher?.let { matcher -> { matcher } },
        vaultTrashDaoProvider = vaultTrashDao?.let { dao -> { dao } },
        vaultMembershipResolverProvider = vaultMembershipResolver?.let { resolver -> { resolver } },
        isUserUnlocked = isUserUnlocked,
        clockMillis = clockMillis,
        zoneIdProvider = zoneIdProvider,
    )

    @Suppress("ReturnCount", "CyclomaticComplexMethod", "LongMethod")
    suspend fun evaluateAndReplyIfEligible(candidate: AwayModeInboundCandidate): AwayModeEvaluationOutcome {
        if (!runCatchingNonCancellation { isUserUnlocked() }.getOrDefault(false)) {
            return AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.DIRECT_BOOT_LOCKED)
        }
        preCheckSkipReason(candidate)?.let { reason ->
            return AwayModeEvaluationOutcome.Skipped(reason)
        }

        val store =
            runCatchingNonCancellation { preferencesStoreProvider() }.getOrNull()
                ?: return AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.DISABLED)
        val nowMillis = clockMillis()
        val zoneId = zoneIdProvider()
        val loadedSettings = store.loadSettings()
        val wasManualExpired = loadedSettings.isEnabled && loadedSettings.isExpiredAt(nowMillis)
        val settings =
            if (wasManualExpired) {
                runCatchingNonCancellation { store.deactivateAwayMode(nowMillis) }
                runCatchingNonCancellation { expirationScheduler.cancelExpiration() }
                loadedSettings.copy(isEnabled = false, expiresAtEpochMillis = null)
            } else {
                loadedSettings
            }

        val activation = settings.resolveActiveActivation(nowMillis, zoneId)
        if (activation == null) {
            if (wasManualExpired) {
                statusNotifier.cancel()
                return AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.EXPIRED)
            }
            if (settings.isSchedulePausedAt(nowMillis) && settings.findMatchingScheduleRule(nowMillis, zoneId) != null) {
                return AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.SCHEDULE_PAUSED)
            }
            return AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.DISABLED)
        }

        val replyBody = settings.messageForPreset(activation.preset).trim()
        if (replyBody.isEmpty()) {
            return AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.EMPTY_REPLY)
        }
        val targetSubId = resolveTargetOutboundSubId(candidate.subId)
        if (!settings.isSimEnabled(targetSubId)) {
            return AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.SIM_DISABLED)
        }
        if (settings.pauseWhileRoaming && isRoamingSafely(targetSubId)) {
            return AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.ROAMING_PAUSED)
        }

        val rawSender = candidate.senderAddress?.trim().orEmpty()
        val normalizedSender = SenderAddressNormalizer.DEFAULT.normalize(rawSender)
        if (!isPersonalPhoneAddress(rawSender, normalizedSender)) {
            return AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.NON_PERSONAL_SENDER)
        }
        if (isSelfSimNumber(rawSender, normalizedSender)) {
            return AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.SELF_NUMBER)
        }
        if (!candidate.vaultPreVerified && isVaultedThreadInDbSuspend(candidate.threadId, normalizedSender)) {
            return AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.VAULTED_THREAD)
        }
        if (!candidate.blocklistPreVerified && isBlockedSenderSuspend(rawSender, candidate.body, candidate.isSavedContact)) {
            return AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.BLOCKED_SENDER)
        }
        if (settings.isSenderExcluded(rawSender, normalizedSender)) {
            return AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.EXCLUDED_SENDER)
        }
        if (settings.audienceScope == AwayModeAudienceScope.SAVED_CONTACTS_ONLY && !candidate.isSavedContact) {
            return AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.NOT_SAVED_CONTACT)
        }

        val claimed = claimCooldownWindowSuspend(store, normalizedSender, settings.cooldownMinutes, nowMillis)
        if (!claimed) {
            return AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.COOLDOWN_ACTIVE)
        }

        val result = sendOutboundSms(rawSender, replyBody, targetSubId, nowMillis)
        val loggedSubId =
            (result as? OutboundSmsResult.Sent)
                ?.resolvedSubId
                ?.takeIf(AwayModeSettings::isValidSubscriptionId)
                ?: targetSubId
        val deliveryOutcome =
            if (result is OutboundSmsResult.Sent) {
                AwayModeReplyDeliveryOutcome.SENT
            } else {
                AwayModeReplyDeliveryOutcome.FAILED
            }
        val ruleLabel =
            (activation as? AwayModeActivation.Scheduled)
                ?.rule
                ?.label
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        runCatchingNonCancellation {
            store.appendReplyLogEntry(
                AwayModeReplyLogEntry(
                    sentAtEpochMillis = nowMillis,
                    normalizedSender = normalizedSender,
                    preset = activation.preset,
                    ruleLabel = ruleLabel,
                    subscriptionId = loggedSubId,
                    outcome = deliveryOutcome,
                ),
            )
        }
        if (activation is AwayModeActivation.Scheduled) {
            runCatchingNonCancellation { statusNotifier.showOrUpdate(settings, nowMillis) }
            if (activation.windowEndsAtEpochMillis > nowMillis) {
                runCatchingNonCancellation {
                    expirationScheduler.scheduleExpiration(
                        expiresAtEpochMillis = activation.windowEndsAtEpochMillis,
                        nowEpochMillis = nowMillis,
                    )
                }
            }
        }
        return AwayModeEvaluationOutcome.Replied(
            normalizedSender = normalizedSender,
            subId = targetSubId,
            result = result,
        )
    }

    private fun preCheckSkipReason(candidate: AwayModeInboundCandidate): AwayModeSkipReason? =
        when {
            !candidate.isOneToOneSms -> AwayModeSkipReason.NOT_ONE_TO_ONE_SMS
            candidate.isVaulted -> AwayModeSkipReason.VAULTED_THREAD
            candidate.isQuarantined -> AwayModeSkipReason.QUARANTINED_SENDER
            candidate.isMuted -> AwayModeSkipReason.MUTED_THREAD
            candidate.isOtpMessage || OtpCodeExtractor.extractOtpCode(candidate.body) != null ->
                AwayModeSkipReason.OTP_MESSAGE
            candidate.isScamFlagged || candidate.category == SmsCategory.SPAM ->
                AwayModeSkipReason.SCAM_FLAGGED
            else -> null
        }

    private suspend fun claimCooldownWindowSuspend(
        store: AwayModePreferencesStore,
        normalizedSender: String,
        cooldownMinutes: Int,
        nowMillis: Long,
    ): Boolean =
        cooldownMutex.withLock {
            val cooldownMillis = AwayModeSettings.clampCooldownMinutes(cooldownMinutes) * MILLIS_PER_MINUTE
            val lastSentAt = store.getLastAutoReplyTimestampMillis(normalizedSender)
            if (lastSentAt != null && nowMillis >= lastSentAt && (nowMillis - lastSentAt) < cooldownMillis) {
                return@withLock false
            }
            // Write-ahead persistence before sending prevents SMS loops on rapid bursts or process restart.
            store.recordAutoReplyTimestampMillis(
                normalizedSender = normalizedSender,
                sentAtEpochMillis = nowMillis,
            )
            true
        }

    private fun resolveTargetOutboundSubId(inboundSubId: Int): Int {
        if (AwayModeSettings.isValidSubscriptionId(inboundSubId)) {
            return inboundSubId
        }
        val defaultSmsSubId =
            runCatchingNonCancellation { activeSimProvider.getDefaultSmsSubscriptionId() }
                .getOrDefault(SubscriptionManager.INVALID_SUBSCRIPTION_ID)
        val resolvedDefault = AwayModeSettings.resolveEffectiveSubscriptionId(inboundSubId, defaultSmsSubId)
        if (AwayModeSettings.isValidSubscriptionId(resolvedDefault)) {
            return resolvedDefault
        }
        val fallbackSimSubId =
            runCatchingNonCancellation { activeSimProvider.resolveUnambiguousFallbackSim()?.subscriptionId }
                .getOrNull()
                ?: SubscriptionManager.INVALID_SUBSCRIPTION_ID
        return AwayModeSettings.resolveEffectiveSubscriptionId(inboundSubId, fallbackSimSubId)
    }

    private fun isRoamingSafely(subId: Int): Boolean {
        if (!AwayModeSettings.isValidSubscriptionId(subId)) {
            return true
        }
        return runCatchingNonCancellation { cellularRoamingChecker.isNetworkRoaming(subId) }.getOrDefault(true)
    }

    private fun isSelfSimNumber(
        rawSender: String,
        normalizedSender: String,
    ): Boolean {
        val selfNumbers = runCatchingNonCancellation { resolveActiveSimSelfNumbers(activeSimProvider) }.getOrDefault(emptySet())
        if (selfNumbers.isEmpty()) return false
        val senderKey = ActiveSimProvider.normalizePhoneKey(rawSender)
        return selfNumbers.any { selfRaw ->
            val normalizedSelf = SenderAddressNormalizer.DEFAULT.normalize(selfRaw)
            (normalizedSelf.isNotEmpty() && normalizedSelf == normalizedSender) ||
                (senderKey.isNotEmpty() && ActiveSimProvider.normalizePhoneKey(selfRaw) == senderKey)
        }
    }

    private suspend fun isVaultedThreadInDbSuspend(
        threadId: Long?,
        normalizedSender: String,
    ): Boolean {
        val resolverProvider = vaultMembershipResolverProvider
        if (resolverProvider != null) {
            return runCatchingNonCancellation {
                val resolver = resolverProvider() ?: return@runCatchingNonCancellation true
                resolver.isThreadOrAddressVaulted(
                    threadId = threadId,
                    address = normalizedSender,
                    failClosed = true,
                )
            }.getOrDefault(true)
        }
        val provider = vaultTrashDaoProvider ?: return false
        return runCatchingNonCancellation {
            val dao = provider() ?: return@runCatchingNonCancellation false
            dao.isThreadOrNormalizedAddressVaulted(
                threadId = threadId,
                normalizedAddressKey = normalizedSender,
            )
        }.getOrDefault(true)
    }

    private suspend fun isBlockedSenderSuspend(
        rawSender: String,
        messageBody: String,
        isSavedContact: Boolean,
    ): Boolean {
        val matcher = blockRuleMatcherProvider?.let { runCatchingNonCancellation { it() }.getOrNull() } ?: return false
        return runCatchingNonCancellation {
            matcher.isBlocked(
                senderAddress = rawSender,
                messageBody = messageBody,
                isSavedContact = isSavedContact,
            )
        }.getOrDefault(true)
    }

    companion object {
        private const val MILLIS_PER_MINUTE: Long = 60_000L
        private const val MIN_PERSONAL_E164_DIGITS: Int = 7
        private const val MAX_PERSONAL_E164_DIGITS: Int = 15

        /**
         * Returns `true` only for personal E.164 phone numbers; strictly rejects empty addresses,
         * email gateways, alphanumeric / TRAI headers, short codes, commercial Indian numeric
         * series (140/160/1800/1860), and non-numeric symbols.
         */
        internal fun isPersonalPhoneAddress(
            rawSender: String,
            normalizedSender: String = SenderAddressNormalizer.DEFAULT.normalize(rawSender),
        ): Boolean {
            if (rawSender.isBlank() || normalizedSender.isBlank()) return false
            if ('@' in rawSender || '@' in normalizedSender) return false
            if (rawSender.any { it.isLetter() } || normalizedSender.any { it.isLetter() }) return false
            if (!normalizedSender.startsWith('+')) return false
            val digits = normalizedSender.substring(1)
            return digits.length in MIN_PERSONAL_E164_DIGITS..MAX_PERSONAL_E164_DIGITS &&
                digits.all { it in '0'..'9' } &&
                TraiHeaderParser.parse(normalizedSender).senderKind == SenderKind.PERSONAL_NUMBER
        }
    }
}
