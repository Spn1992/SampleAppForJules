package com.mysmsapp.privatesms.core.telephony.mms.carrier

import android.content.Context
import android.os.UserManager
import android.telephony.SubscriptionManager
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Canonical `AppMetadataDao` keys, storage values, and normalization helpers for outgoing
 * long-SMS conversion and multi-recipient send-mode preferences.
 *
 * Key names and storage values are preserved verbatim for backward compatibility with
 * `BackupOrganizationModels` export/restore and existing encrypted `app_metadata` rows.
 */
object OutgoingSendModeContract {
    const val KEY_LONG_SMS_TO_MMS_MODE: String = "long_sms_to_mms_mode"
    const val KEY_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD: String = "long_sms_to_mms_custom_threshold"
    const val KEY_MULTI_RECIPIENT_SEND_MODE: String = "multi_recipient_send_mode"

    val ALL_METADATA_KEYS: List<String> =
        listOf(
            KEY_LONG_SMS_TO_MMS_MODE,
            KEY_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD,
            KEY_MULTI_RECIPIENT_SEND_MODE,
        )

    const val LONG_SMS_MODE_CARRIER_DEFAULT: String = "CARRIER_DEFAULT"
    const val LONG_SMS_MODE_CUSTOM_THRESHOLD: String = "CUSTOM_THRESHOLD"
    const val LONG_SMS_MODE_ALWAYS_SMS: String = "ALWAYS_SMS"

    const val MIN_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD: Int = 2
    const val MAX_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD: Int = 10
    const val DEFAULT_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD: Int = 4

    const val MULTI_RECIPIENT_MODE_GROUP_MMS: String = "GROUP_MMS"
    const val MULTI_RECIPIENT_MODE_MASS_SMS: String = "MASS_SMS"
    const val DEFAULT_MULTI_RECIPIENT_SEND_MODE: String = MULTI_RECIPIENT_MODE_GROUP_MMS

    fun normalizeLongSmsToMmsModeStorageValue(raw: String?): String {
        val trimmed = raw?.trim()
        return when {
            trimmed.equals(LONG_SMS_MODE_CUSTOM_THRESHOLD, ignoreCase = true) -> LONG_SMS_MODE_CUSTOM_THRESHOLD
            trimmed.equals(LONG_SMS_MODE_ALWAYS_SMS, ignoreCase = true) -> LONG_SMS_MODE_ALWAYS_SMS
            else -> LONG_SMS_MODE_CARRIER_DEFAULT
        }
    }

    fun normalizeLongSmsToMmsCustomThreshold(raw: Int): Int =
        raw.coerceIn(
            MIN_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD,
            MAX_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD,
        )

    fun normalizeLongSmsToMmsCustomThreshold(raw: String?): Int =
        raw
            ?.trim()
            ?.toIntOrNull()
            ?.let(::normalizeLongSmsToMmsCustomThreshold)
            ?: DEFAULT_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD

    fun normalizeMultiRecipientSendModeStorageValue(raw: String?): String {
        val trimmed = raw?.trim()
        return when {
            trimmed.equals(MULTI_RECIPIENT_MODE_MASS_SMS, ignoreCase = true) -> MULTI_RECIPIENT_MODE_MASS_SMS
            trimmed.equals(MULTI_RECIPIENT_MODE_GROUP_MMS, ignoreCase = true) -> MULTI_RECIPIENT_MODE_GROUP_MMS
            else -> DEFAULT_MULTI_RECIPIENT_SEND_MODE
        }
    }

    fun resolveLongSmsToMmsConversionMode(
        rawMode: String?,
        rawCustomThreshold: String?,
    ): LongSmsToMmsConversionMode =
        when (normalizeLongSmsToMmsModeStorageValue(rawMode)) {
            LONG_SMS_MODE_ALWAYS_SMS -> LongSmsToMmsConversionMode.AlwaysSms
            LONG_SMS_MODE_CUSTOM_THRESHOLD ->
                LongSmsToMmsConversionMode.CustomSegmentThreshold(
                    segmentThreshold = normalizeLongSmsToMmsCustomThreshold(rawCustomThreshold),
                )
            else -> LongSmsToMmsConversionMode.CarrierDefault
        }

    fun resolveMultiRecipientSendMode(rawMode: String?): OutgoingMultiRecipientSendMode =
        if (normalizeMultiRecipientSendModeStorageValue(rawMode) == MULTI_RECIPIENT_MODE_MASS_SMS) {
            OutgoingMultiRecipientSendMode.MASS_SMS
        } else {
            OutgoingMultiRecipientSendMode.GROUP_MMS
        }
}

/**
 * Persisted user default for multi-recipient messages without attachments or subject.
 */
enum class OutgoingMultiRecipientSendMode(
    val storageValue: String,
) {
    GROUP_MMS(storageValue = OutgoingSendModeContract.MULTI_RECIPIENT_MODE_GROUP_MMS),
    MASS_SMS(storageValue = OutgoingSendModeContract.MULTI_RECIPIENT_MODE_MASS_SMS),
}

/**
 * Snapshot of user-persisted outgoing send-mode preferences from [AppMetadataDao].
 */
data class OutgoingSendModePreferences(
    val longSmsToMmsMode: LongSmsToMmsConversionMode = LongSmsToMmsConversionMode.CarrierDefault,
    val defaultMultiRecipientSendMode: OutgoingMultiRecipientSendMode = OutgoingMultiRecipientSendMode.GROUP_MMS,
)

/**
 * Combined per-SIM carrier MMS capabilities and user outgoing send-mode preferences.
 */
data class OutgoingSendModeSnapshot(
    val subscriptionId: Int = SubscriptionManager.DEFAULT_SUBSCRIPTION_ID,
    val carrierConfig: MmsCarrierConfig = MmsCarrierConfig(subscriptionId = SubscriptionManager.DEFAULT_SUBSCRIPTION_ID),
    val preferences: OutgoingSendModePreferences = OutgoingSendModePreferences(),
) {
    val isCarrierGroupMmsEnabled: Boolean
        get() = carrierConfig.groupMmsEnabled

    val effectiveDefaultMultiRecipientSendMode: OutgoingMultiRecipientSendMode
        get() =
            if (!carrierConfig.groupMmsEnabled) {
                OutgoingMultiRecipientSendMode.MASS_SMS
            } else {
                preferences.defaultMultiRecipientSendMode
            }

    fun evaluateLongSms(body: String): LongSmsToMmsDecision =
        LongSmsToMmsPolicy.evaluate(
            body = body,
            carrierConfig = carrierConfig,
            mode = preferences.longSmsToMmsMode,
        )
}

/**
 * Shared coordinator that observes outgoing long-SMS and multi-recipient send preferences from
 * encrypted [AppMetadataDao] and combines them with per-SIM [MmsCarrierConfig] from
 * [MmsCarrierConfigResolver].
 *
 * Fails safely to [LongSmsToMmsConversionMode.CarrierDefault] and
 * [OutgoingMultiRecipientSendMode.GROUP_MMS] (or [OutgoingMultiRecipientSendMode.MASS_SMS] when
 * carrier `groupMmsEnabled` is `false`) if database reads fail or Direct Boot storage is locked.
 */
@Singleton
class OutgoingSendModeCoordinator private constructor(
    private val context: Context?,
    private val appMetadataDaoProvider: (() -> AppMetadataDao?)?,
    private val carrierConfigResolver: MmsCarrierConfigResolver?,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        appMetadataDao: Lazy<AppMetadataDao>,
        carrierConfigResolver: MmsCarrierConfigResolver,
    ) : this(
        context = context,
        appMetadataDaoProvider = { appMetadataDao.get() },
        carrierConfigResolver = carrierConfigResolver,
    )

    constructor(
        appMetadataDao: AppMetadataDao?,
        carrierConfigResolver: MmsCarrierConfigResolver?,
        context: Context? = null,
    ) : this(
        context = context,
        appMetadataDaoProvider = appMetadataDao?.let { dao -> { dao } },
        carrierConfigResolver = carrierConfigResolver,
    )

    fun observePreferences(): Flow<OutgoingSendModePreferences> {
        if (!isUserUnlockedSafely()) {
            return flowOf(OutgoingSendModePreferences())
        }
        val dao =
            runCatching { appMetadataDaoProvider?.invoke() }
                .getOrNull()
                ?: return flowOf(OutgoingSendModePreferences())
        return dao
            .observeByKeys(OutgoingSendModeContract.ALL_METADATA_KEYS)
            .map(::parsePreferences)
            .catch { throwable ->
                if (throwable is CancellationException) throw throwable
                emit(OutgoingSendModePreferences())
            }.distinctUntilChanged()
    }

    suspend fun getPreferences(): OutgoingSendModePreferences {
        if (!isUserUnlockedSafely()) {
            return OutgoingSendModePreferences()
        }
        val provider = appMetadataDaoProvider ?: return OutgoingSendModePreferences()
        return runCatching {
            val dao = provider() ?: return OutgoingSendModePreferences()
            parsePreferences(dao.getByKeys(OutgoingSendModeContract.ALL_METADATA_KEYS))
        }.getOrElse { throwable ->
            if (throwable is CancellationException) throw throwable
            OutgoingSendModePreferences()
        }
    }

    fun resolveCarrierConfig(subscriptionId: Int): MmsCarrierConfig {
        val effectiveSubId = normalizeSubscriptionId(subscriptionId)
        val resolver = carrierConfigResolver ?: return MmsCarrierConfig(subscriptionId = effectiveSubId)
        return runCatching { resolver.resolveForSubscription(effectiveSubId) }
            .getOrDefault(MmsCarrierConfig(subscriptionId = effectiveSubId))
    }

    fun resolveSnapshot(
        subscriptionId: Int,
        preferences: OutgoingSendModePreferences,
    ): OutgoingSendModeSnapshot {
        val effectiveSubId = normalizeSubscriptionId(subscriptionId)
        return OutgoingSendModeSnapshot(
            subscriptionId = effectiveSubId,
            carrierConfig = resolveCarrierConfig(effectiveSubId),
            preferences = preferences,
        )
    }

    suspend fun resolveSnapshot(subscriptionId: Int): OutgoingSendModeSnapshot =
        resolveSnapshot(
            subscriptionId = subscriptionId,
            preferences = getPreferences(),
        )

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeSendMode(subscriptionIdFlow: Flow<Int>): Flow<OutgoingSendModeSnapshot> =
        combine(
            subscriptionIdFlow.map(::normalizeSubscriptionId).distinctUntilChanged(),
            observePreferences(),
        ) { subId, preferences ->
            resolveSnapshot(subscriptionId = subId, preferences = preferences)
        }.distinctUntilChanged()

    suspend fun evaluateLongSms(
        body: String,
        subscriptionId: Int = SubscriptionManager.DEFAULT_SUBSCRIPTION_ID,
    ): LongSmsToMmsDecision = resolveSnapshot(subscriptionId).evaluateLongSms(body)

    fun evaluateLongSms(
        body: String,
        snapshot: OutgoingSendModeSnapshot,
    ): LongSmsToMmsDecision = snapshot.evaluateLongSms(body)

    private fun parsePreferences(entities: List<AppMetadataEntity>): OutgoingSendModePreferences {
        val valuesByKey = entities.associateBy({ it.metadataKey }, { it.metadataValue })
        return OutgoingSendModePreferences(
            longSmsToMmsMode =
                OutgoingSendModeContract.resolveLongSmsToMmsConversionMode(
                    rawMode = valuesByKey[OutgoingSendModeContract.KEY_LONG_SMS_TO_MMS_MODE],
                    rawCustomThreshold = valuesByKey[OutgoingSendModeContract.KEY_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD],
                ),
            defaultMultiRecipientSendMode =
                OutgoingSendModeContract.resolveMultiRecipientSendMode(
                    rawMode = valuesByKey[OutgoingSendModeContract.KEY_MULTI_RECIPIENT_SEND_MODE],
                ),
        )
    }

    private fun isUserUnlockedSafely(): Boolean {
        val ctx = context ?: return true
        return runCatching {
            val userManager = ctx.getSystemService(UserManager::class.java)
            userManager == null || userManager.isUserUnlocked
        }.getOrDefault(false)
    }

    companion object {
        fun normalizeSubscriptionId(subscriptionId: Int): Int =
            if (subscriptionId >= 0) {
                subscriptionId
            } else {
                SubscriptionManager.DEFAULT_SUBSCRIPTION_ID
            }
    }
}
