package com.mysmsapp.privatesms

import android.telephony.SubscriptionManager
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.feature.offers.OfferStopSimTarget
import com.mysmsapp.privatesms.feature.offers.parseOfferSourceSmsMessageId
import kotlinx.coroutines.CancellationException

/**
 * Resolves the active receiving SIM subscription and label for an offer's `sourceSmsId` so
 * Offers STOP replies are displayed and dispatched from the SIM that received the offer SMS,
 * falling back cleanly to the default SMS SIM when metadata is missing or the SIM is inactive.
 */
class OfferStopSimResolver(
    private val vaultTrashDao: VaultTrashDao,
    private val passbookDao: PassbookDao,
    private val activeSimProvider: ActiveSimProvider,
) {
    suspend fun resolve(sourceSmsId: String?): OfferStopSimTarget {
        val activeSims = readActiveSimsSafely()
        val defaultSubId = readDefaultSmsSubscriptionIdSafely()
        val fallback = buildDefaultFallbackTarget(activeSims = activeSims, defaultSubId = defaultSubId)

        if (activeSims.isEmpty()) return fallback

        val trimmedSourceSmsId = sourceSmsId?.trim()?.takeIf { it.isNotEmpty() } ?: return fallback
        val parsedSmsId = parseOfferSourceSmsMessageId(trimmedSourceSmsId) ?: return fallback

        val messageMeta =
            runCatching {
                vaultTrashDao.findByProviderMessage(
                    protocol = MessageProtocol.SMS,
                    providerMessageId = parsedSmsId,
                )
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
            }.getOrNull()

        val matchedFromMeta =
            matchActiveSim(
                activeSims = activeSims,
                subscriptionId = messageMeta?.subscriptionId,
                simSlot = messageMeta?.simSlot,
            )
        if (matchedFromMeta != null) {
            return OfferStopSimTarget(
                subscriptionId = matchedFromMeta.subscriptionId,
                simLabel = matchedFromMeta.chipLabel,
            )
        }

        val smsMeta = findPassbookSmsMeta(rawSourceSmsId = trimmedSourceSmsId, parsedSmsId = parsedSmsId)
        val matchedFromPassbook =
            matchActiveSim(
                activeSims = activeSims,
                subscriptionId = null,
                simSlot = smsMeta?.simSlot,
            )
        if (matchedFromPassbook != null) {
            return OfferStopSimTarget(
                subscriptionId = matchedFromPassbook.subscriptionId,
                simLabel = matchedFromPassbook.chipLabel,
            )
        }

        return fallback
    }

    suspend fun resolveDispatchSubscriptionId(
        resolvedSubscriptionId: Int?,
        sourceSmsId: String?,
    ): Int {
        val activeSims = readActiveSimsSafely()
        val defaultSubId = readDefaultSmsSubscriptionIdSafely()

        if (resolvedSubscriptionId != null && isValidSubscriptionId(resolvedSubscriptionId)) {
            if (activeSims.any { it.subscriptionId == resolvedSubscriptionId }) {
                return resolvedSubscriptionId
            }
            return defaultSubId
        }

        val resolved = resolve(sourceSmsId)
        val candidateSubId = resolved.subscriptionId
        if (candidateSubId != null && isValidSubscriptionId(candidateSubId)) {
            if (activeSims.isEmpty() || activeSims.any { it.subscriptionId == candidateSubId }) {
                return candidateSubId
            }
        }
        return defaultSubId
    }

    private suspend fun findPassbookSmsMeta(
        rawSourceSmsId: String,
        parsedSmsId: Long,
    ) = runCatching {
        val candidateIds =
            linkedSetOf(
                rawSourceSmsId,
                "sms:$parsedSmsId",
                parsedSmsId.toString(),
            )
        var found = null as com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity?
        for (candidateId in candidateIds) {
            val row = passbookDao.getSmsById(candidateId)
            if (row != null) {
                found = row
                break
            }
        }
        found
    }.onFailure { throwable ->
        if (throwable is CancellationException) throw throwable
    }.getOrNull()

    private fun matchActiveSim(
        activeSims: List<ActiveSimSlot>,
        subscriptionId: Int?,
        simSlot: Int?,
    ): ActiveSimSlot? {
        if (subscriptionId != null && isValidSubscriptionId(subscriptionId)) {
            val matchedBySubId = activeSims.firstOrNull { it.subscriptionId == subscriptionId }
            if (matchedBySubId != null) return matchedBySubId
        }
        if (simSlot != null && simSlot > 0) {
            val matchedBySlot = activeSims.firstOrNull { it.slotNumber == simSlot }
            if (matchedBySlot != null) return matchedBySlot
        }
        return null
    }

    private fun buildDefaultFallbackTarget(
        activeSims: List<ActiveSimSlot>,
        defaultSubId: Int,
    ): OfferStopSimTarget {
        val defaultSim =
            activeSims.firstOrNull { isValidSubscriptionId(defaultSubId) && it.subscriptionId == defaultSubId }
                ?: activeSims.firstOrNull { it.isDefaultSms }
                ?: activeSims.firstOrNull()
        return if (defaultSim != null) {
            OfferStopSimTarget(
                subscriptionId = defaultSim.subscriptionId,
                simLabel = defaultSim.chipLabel,
            )
        } else {
            OfferStopSimTarget(
                subscriptionId = defaultSubId.takeIf { isValidSubscriptionId(it) },
                simLabel = null,
            )
        }
    }

    private fun readActiveSimsSafely(): List<ActiveSimSlot> =
        runCatching { activeSimProvider.getActiveSims() }
            .onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
            }.getOrElse { emptyList() }

    private fun readDefaultSmsSubscriptionIdSafely(): Int =
        runCatching { activeSimProvider.getDefaultSmsSubscriptionId() }
            .onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
            }.getOrElse { SubscriptionManager.INVALID_SUBSCRIPTION_ID }

    private fun isValidSubscriptionId(subscriptionId: Int): Boolean =
        subscriptionId >= 0 && subscriptionId != SubscriptionManager.INVALID_SUBSCRIPTION_ID
}
