package com.mysmsapp.privatesms.feature.blocking

import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Pure matching helper for Trusted Senders Allowlist.
 *
 * Trusted senders bypass block rules, spam classification, and unknown-sender quarantine.
 */
object TrustedSenderMatcher {
    fun normalizeForStorage(raw: String): String = raw.trim()

    fun normalizeComparisonKey(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val digitsOnly = trimmed.filter { it.isDigit() }
        val hasLetters = trimmed.any { it.isLetter() }
        if (!hasLetters && digitsOnly.isNotEmpty()) {
            return if (digitsOnly.length >= 10) {
                digitsOnly.takeLast(10)
            } else {
                digitsOnly
            }
        }
        return trimmed.replace(Regex("\\s+"), "").uppercase(Locale.ROOT)
    }

    fun isTrusted(
        senderAddress: String?,
        trustedSenders: Collection<String>,
    ): Boolean {
        if (senderAddress.isNullOrBlank() || trustedSenders.isEmpty()) return false
        val candidateKey = normalizeComparisonKey(senderAddress)
        if (candidateKey.isEmpty()) return false
        val candidateHeaderSuffix = extractHeaderSuffix(senderAddress)
        return trustedSenders.any { trusted ->
            val trustedKey = normalizeComparisonKey(trusted)
            if (trustedKey.isEmpty()) {
                false
            } else if (trustedKey == candidateKey) {
                true
            } else {
                candidateHeaderSuffix != null && trustedKey == candidateHeaderSuffix
            }
        }
    }

    private fun extractHeaderSuffix(senderAddress: String): String? {
        val dashIndex = senderAddress.indexOf('-')
        if (dashIndex < 0 || dashIndex >= senderAddress.lastIndex) return null
        val suffix = senderAddress.substring(dashIndex + 1).trim()
        return suffix.takeIf { it.isNotEmpty() }?.uppercase(Locale.ROOT)
    }
}

/**
 * Persists user-managed trusted senders allowlist inside encrypted [AppMetadataDao].
 */
@Singleton
class TrustedSenderAllowlistStore private constructor(
    private val appMetadataDao: AppMetadataDao?,
    @Suppress("UNUSED_PARAMETER")
    marker: Unit,
) {
    @Inject
    constructor(
        appMetadataDao: AppMetadataDao,
    ) : this(appMetadataDao = appMetadataDao, marker = Unit)

    internal constructor() : this(appMetadataDao = null, marker = Unit)

    private val fallbackSenders = MutableStateFlow<List<String>>(emptyList())

    fun observeTrustedSenders(): Flow<List<String>> =
        appMetadataDao
            ?.observeByKey(KEY_TRUSTED_SENDERS)
            ?.map { entity -> decodeList(entity?.metadataValue) }
            ?: fallbackSenders.asStateFlow()

    suspend fun getTrustedSenders(): List<String> =
        appMetadataDao
            ?.getByKey(KEY_TRUSTED_SENDERS)
            ?.let { decodeList(it.metadataValue) }
            ?: fallbackSenders.value

    suspend fun addTrustedSender(
        rawSender: String,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): Boolean {
        val normalizedDisplay = TrustedSenderMatcher.normalizeForStorage(rawSender)
        val key = TrustedSenderMatcher.normalizeComparisonKey(normalizedDisplay)
        if (normalizedDisplay.isEmpty() || key.isEmpty()) return false

        val current = getTrustedSenders()
        if (current.any { TrustedSenderMatcher.normalizeComparisonKey(it) == key }) {
            return false
        }
        val updated = (current + normalizedDisplay).sortedBy { it.lowercase(Locale.ROOT) }
        persist(updated, nowEpochMillis)
        return true
    }

    suspend fun removeTrustedSender(
        rawSender: String,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): Boolean {
        val key = TrustedSenderMatcher.normalizeComparisonKey(rawSender)
        val current = getTrustedSenders()
        val updated =
            current.filterNot {
                it == rawSender || (key.isNotEmpty() && TrustedSenderMatcher.normalizeComparisonKey(it) == key)
            }
        if (updated.size == current.size) return false
        persist(updated, nowEpochMillis)
        return true
    }

    private suspend fun persist(
        senders: List<String>,
        nowEpochMillis: Long,
    ) {
        val encoded = encodeList(senders)
        val dao = appMetadataDao
        if (dao != null) {
            val existing = dao.getByKey(KEY_TRUSTED_SENDERS)
            dao.upsert(
                AppMetadataEntity(
                    metadataKey = KEY_TRUSTED_SENDERS,
                    metadataValue = encoded,
                    createdAtEpochMillis = existing?.createdAtEpochMillis ?: nowEpochMillis,
                    updatedAtEpochMillis = nowEpochMillis,
                ),
            )
        }
        fallbackSenders.value = senders
    }

    companion object {
        const val KEY_TRUSTED_SENDERS = "blocking_trusted_senders_allowlist"

        internal fun encodeList(senders: List<String>): String {
            val array = JSONArray()
            senders.forEach { array.put(it) }
            return array.toString()
        }

        internal fun decodeList(raw: String?): List<String> {
            if (raw.isNullOrBlank()) return emptyList()
            return runCatching {
                val array = JSONArray(raw)
                buildList {
                    for (index in 0 until array.length()) {
                        val item = array.optString(index).trim()
                        if (item.isNotEmpty()) {
                            add(item)
                        }
                    }
                }
            }.getOrDefault(emptyList())
        }
    }
}
