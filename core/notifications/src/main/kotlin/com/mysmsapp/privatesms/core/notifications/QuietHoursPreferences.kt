package com.mysmsapp.privatesms.core.notifications

import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.model.WeeklyTimeWindow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.time.DayOfWeek
import java.time.ZoneId
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * How non-exempt incoming notifications are handled while Quiet Hours are active.
 *
 * Messages are ALWAYS persisted in `TelephonyProvider` and remain visible in the inbox
 * (Golden Message Safety).
 */
enum class QuietHoursDeliveryMode {
    /** Deliver non-exempt notifications silently in the shade without sound or vibration. */
    SILENT,

    /** Suppress non-exempt notifications completely during the active Quiet Hours window. */
    SUPPRESS,
    ;

    companion object {
        val DEFAULT: QuietHoursDeliveryMode = SILENT

        fun fromStorageValue(raw: String?): QuietHoursDeliveryMode {
            val normalized = raw?.trim()?.uppercase(Locale.ROOT) ?: return DEFAULT
            return entries.firstOrNull { it.name == normalized } ?: DEFAULT
        }
    }
}

/**
 * Deterministic notification routing decision produced by evaluating [QuietHoursConfig].
 */
enum class QuietHoursDecision {
    /** Quiet Hours are inactive or the notification matches an enabled VIP/OTP exception. */
    ALLOW_NORMAL,

    /** Quiet Hours are active and configured to post non-exempt notifications silently. */
    DELIVER_SILENTLY,

    /** Quiet Hours are active and configured to suppress non-exempt notifications. */
    SUPPRESS,
}

/**
 * Encrypted app-wide Quiet Hours schedule configuration.
 *
 * Times are represented as minutes since midnight (`0..1439`) in the device local time zone.
 * Windows where `startMinutesOfDay > endMinutesOfDay` (e.g., 22:00 to 07:00) cross midnight and
 * attribute the post-midnight segment (`00:00..endMinutesOfDay`) to the preceding weekday's schedule.
 */
data class QuietHoursConfig(
    val enabled: Boolean = false,
    val startMinutesOfDay: Int = NotificationActionContract.DEFAULT_QUIET_HOURS_START_MINUTES,
    val endMinutesOfDay: Int = NotificationActionContract.DEFAULT_QUIET_HOURS_END_MINUTES,
    val activeDays: Set<DayOfWeek> = DayOfWeek.entries.toSet(),
    val deliveryMode: QuietHoursDeliveryMode = QuietHoursDeliveryMode.DEFAULT,
    val allowOtpExceptions: Boolean = true,
    val allowVipExceptions: Boolean = true,
) {
    private val timeWindow: WeeklyTimeWindow
        get() =
            WeeklyTimeWindow(
                startMinutesOfDay = startMinutesOfDay,
                endMinutesOfDay = endMinutesOfDay,
                activeDays = activeDays,
            )

    val normalizedStartMinutes: Int
        get() = timeWindow.normalizedStartMinutes

    val normalizedEndMinutes: Int
        get() = timeWindow.normalizedEndMinutes

    fun isActiveAt(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Boolean = enabled && timeWindow.isActiveAt(epochMillis = epochMillis, zoneId = zoneId)

    fun evaluateNotification(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        isOtp: Boolean = false,
        isVipConversation: Boolean = false,
    ): QuietHoursDecision {
        if (!isActiveAt(epochMillis = epochMillis, zoneId = zoneId)) {
            return QuietHoursDecision.ALLOW_NORMAL
        }
        val otpExempt = allowOtpExceptions && isOtp
        val vipExempt = allowVipExceptions && isVipConversation
        if (otpExempt || vipExempt) {
            return QuietHoursDecision.ALLOW_NORMAL
        }
        return when (deliveryMode) {
            QuietHoursDeliveryMode.SILENT -> QuietHoursDecision.DELIVER_SILENTLY
            QuietHoursDeliveryMode.SUPPRESS -> QuietHoursDecision.SUPPRESS
        }
    }

    companion object {
        const val MINUTES_PER_HOUR: Int = WeeklyTimeWindow.MINUTES_PER_HOUR
        const val MINUTES_PER_DAY: Int = WeeklyTimeWindow.MINUTES_PER_DAY

        fun normalizeMinutesOfDay(minutes: Int): Int = WeeklyTimeWindow.normalizeMinutesOfDay(minutes)

        fun serializeDays(days: Set<DayOfWeek>): String = WeeklyTimeWindow.serializeDays(days)

        fun parseDays(raw: String?): Set<DayOfWeek> =
            WeeklyTimeWindow.parseDays(
                raw = raw,
                defaultWhenNull = DayOfWeek.entries.toSet(),
            )
    }
}

/**
 * Encrypted preference store for [QuietHoursConfig], persisted inside SQLCipher-backed [AppMetadataDao].
 * Cleared automatically during full app data erasure (`database.clearAllTables()`).
 */
interface QuietHoursPreferencesStore {
    fun observeConfig(): Flow<QuietHoursConfig>

    suspend fun getConfig(): QuietHoursConfig

    suspend fun updateConfig(
        config: QuietHoursConfig,
        nowMillis: Long = System.currentTimeMillis(),
    )
}

@Singleton
class AppMetadataQuietHoursPreferencesStore
    @Inject
    constructor(
        private val appMetadataDao: AppMetadataDao,
    ) : QuietHoursPreferencesStore {
        override fun observeConfig(): Flow<QuietHoursConfig> =
            appMetadataDao
                .observeByKeys(ALL_KEYS)
                .map(::parseFromEntities)
                .distinctUntilChanged()

        override suspend fun getConfig(): QuietHoursConfig = parseFromEntities(appMetadataDao.getByKeys(ALL_KEYS))

        override suspend fun updateConfig(
            config: QuietHoursConfig,
            nowMillis: Long,
        ) {
            val normalizedStart = config.normalizedStartMinutes
            val normalizedEnd = config.normalizedEndMinutes
            appMetadataDao.upsertValue(
                key = NotificationActionContract.METADATA_KEY_QUIET_HOURS_ENABLED,
                value = config.enabled.toString(),
                nowMillis = nowMillis,
            )
            appMetadataDao.upsertValue(
                key = NotificationActionContract.METADATA_KEY_QUIET_HOURS_START_MINUTES,
                value = normalizedStart.toString(),
                nowMillis = nowMillis,
            )
            appMetadataDao.upsertValue(
                key = NotificationActionContract.METADATA_KEY_QUIET_HOURS_END_MINUTES,
                value = normalizedEnd.toString(),
                nowMillis = nowMillis,
            )
            appMetadataDao.upsertValue(
                key = NotificationActionContract.METADATA_KEY_QUIET_HOURS_DAYS_CSV,
                value = QuietHoursConfig.serializeDays(config.activeDays),
                nowMillis = nowMillis,
            )
            appMetadataDao.upsertValue(
                key = NotificationActionContract.METADATA_KEY_QUIET_HOURS_DELIVERY_MODE,
                value = config.deliveryMode.name,
                nowMillis = nowMillis,
            )
            appMetadataDao.upsertValue(
                key = NotificationActionContract.METADATA_KEY_QUIET_HOURS_ALLOW_OTP,
                value = config.allowOtpExceptions.toString(),
                nowMillis = nowMillis,
            )
            appMetadataDao.upsertValue(
                key = NotificationActionContract.METADATA_KEY_QUIET_HOURS_ALLOW_VIP,
                value = config.allowVipExceptions.toString(),
                nowMillis = nowMillis,
            )
        }

        companion object {
            internal val ALL_KEYS: List<String> =
                listOf(
                    NotificationActionContract.METADATA_KEY_QUIET_HOURS_ENABLED,
                    NotificationActionContract.METADATA_KEY_QUIET_HOURS_START_MINUTES,
                    NotificationActionContract.METADATA_KEY_QUIET_HOURS_END_MINUTES,
                    NotificationActionContract.METADATA_KEY_QUIET_HOURS_DAYS_CSV,
                    NotificationActionContract.METADATA_KEY_QUIET_HOURS_DELIVERY_MODE,
                    NotificationActionContract.METADATA_KEY_QUIET_HOURS_ALLOW_OTP,
                    NotificationActionContract.METADATA_KEY_QUIET_HOURS_ALLOW_VIP,
                )

            internal fun parseFromEntities(entities: List<AppMetadataEntity>): QuietHoursConfig {
                val byKey = entities.associateBy { it.metadataKey }
                return QuietHoursConfig(
                    enabled =
                        byKey[NotificationActionContract.METADATA_KEY_QUIET_HOURS_ENABLED]
                            ?.metadataValue
                            ?.trim()
                            ?.equals("true", ignoreCase = true) == true,
                    startMinutesOfDay =
                        QuietHoursConfig.normalizeMinutesOfDay(
                            byKey[NotificationActionContract.METADATA_KEY_QUIET_HOURS_START_MINUTES]
                                ?.metadataValue
                                ?.trim()
                                ?.toIntOrNull()
                                ?: NotificationActionContract.DEFAULT_QUIET_HOURS_START_MINUTES,
                        ),
                    endMinutesOfDay =
                        QuietHoursConfig.normalizeMinutesOfDay(
                            byKey[NotificationActionContract.METADATA_KEY_QUIET_HOURS_END_MINUTES]
                                ?.metadataValue
                                ?.trim()
                                ?.toIntOrNull()
                                ?: NotificationActionContract.DEFAULT_QUIET_HOURS_END_MINUTES,
                        ),
                    activeDays =
                        QuietHoursConfig.parseDays(
                            byKey[NotificationActionContract.METADATA_KEY_QUIET_HOURS_DAYS_CSV]?.metadataValue,
                        ),
                    deliveryMode =
                        QuietHoursDeliveryMode.fromStorageValue(
                            byKey[NotificationActionContract.METADATA_KEY_QUIET_HOURS_DELIVERY_MODE]?.metadataValue,
                        ),
                    allowOtpExceptions =
                        parseBooleanOrDefault(
                            raw = byKey[NotificationActionContract.METADATA_KEY_QUIET_HOURS_ALLOW_OTP]?.metadataValue,
                            defaultValue = true,
                        ),
                    allowVipExceptions =
                        parseBooleanOrDefault(
                            raw = byKey[NotificationActionContract.METADATA_KEY_QUIET_HOURS_ALLOW_VIP]?.metadataValue,
                            defaultValue = true,
                        ),
                )
            }

            private fun parseBooleanOrDefault(
                raw: String?,
                defaultValue: Boolean,
            ): Boolean {
                val normalized = raw?.trim()?.lowercase(Locale.ROOT) ?: return defaultValue
                return when (normalized) {
                    "true" -> true
                    "false" -> false
                    else -> defaultValue
                }
            }
        }
    }

internal object QuietHoursPreferencesResolver {
    suspend fun resolveSuspend(
        preferencesStore: QuietHoursPreferencesStore?,
        stores: NotificationRoutingStores?,
    ): QuietHoursConfig {
        if (preferencesStore != null) {
            return runCatching {
                preferencesStore.getConfig()
            }.getOrElse { throwable ->
                if (throwable is CancellationException) throw throwable
                QuietHoursConfig()
            }
        }
        val dao = stores?.appMetadataDaoOrNull() ?: return QuietHoursConfig()
        return runCatching {
            AppMetadataQuietHoursPreferencesStore.parseFromEntities(
                dao.getByKeys(AppMetadataQuietHoursPreferencesStore.ALL_KEYS),
            )
        }.getOrElse { throwable ->
            if (throwable is CancellationException) throw throwable
            QuietHoursConfig()
        }
    }
}
