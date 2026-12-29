package com.mysmsapp.privatesms.core.database

import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

private const val GROUP_MMS_TOKEN = "Group MMS"
private const val FIELD_NORMALIZED_ADDRESS = "normalizedAddress"
private const val FIELD_DISPLAY_ADDRESS = "displayAddress"
private const val FIELD_DISPLAY_NAME = "displayName"
private const val FIELD_CREATED_AT_MILLIS = "createdAtMillis"

/**
 * A contact or phone number pre-registered inside Private Vault so future incoming and outgoing
 * messages auto-lock into `VAULT_OWNED` before any provider thread exists.
 */
data class VaultPreRegisteredContact(
    val normalizedAddress: String,
    val displayAddress: String,
    val displayName: String? = null,
    val createdAtMillis: Long = 0L,
) {
    val displayTitle: String
        get() =
            displayName
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: displayAddress.trim().ifEmpty { normalizedAddress }
}

enum class VaultContactValidationError {
    EMPTY,
    GROUP_NOT_SUPPORTED,
    INVALID_ADDRESS,
}

data class VaultPreRegisteredContactSaveResult(
    val contact: VaultPreRegisteredContact? = null,
    val error: VaultContactValidationError? = null,
) {
    val isSuccess: Boolean get() = error == null && contact != null
}

/**
 * Validates and canonicalizes a user-entered or contact-picked recipient address for Private Vault
 * pre-registration using [SenderAddressNormalizer]. Group MMS addresses are rejected because group
 * creation inside Private Vault is out of scope.
 */
fun validateAndCanonicalizeVaultContactAddress(
    rawAddress: String,
    normalizer: SenderAddressNormalizer = SenderAddressNormalizer.DEFAULT,
): Pair<String?, VaultContactValidationError?> {
    val trimmed = rawAddress.trim()
    if (trimmed.isEmpty()) {
        return null to VaultContactValidationError.EMPTY
    }
    if (',' in trimmed || ';' in trimmed || trimmed.contains(GROUP_MMS_TOKEN, ignoreCase = true)) {
        return null to VaultContactValidationError.GROUP_NOT_SUPPORTED
    }
    val normalized = normalizer.normalize(trimmed)
    if (normalized.isEmpty()) {
        return null to VaultContactValidationError.INVALID_ADDRESS
    }
    val hasUsableRecipientChars = normalized.any { it.isDigit() || it.isLetter() }
    if (!hasUsableRecipientChars) {
        return null to VaultContactValidationError.INVALID_ADDRESS
    }
    return normalized to null
}

/**
 * Encrypted local persistence store for pre-registered Private Vault contact addresses backed by
 * [AppMetadataDao] inside SQLCipher (zero Room schema migrations).
 */
@Singleton
class VaultPreRegisteredContactsStore
    @Inject
    constructor(
        private val appMetadataDao: AppMetadataDao,
    ) {
        private val mutationMutex = Mutex()

        fun observeContacts(): Flow<List<VaultPreRegisteredContact>> =
            appMetadataDao
                .observeByKey(KEY_VAULT_PRE_REGISTERED_CONTACTS)
                .map { entity -> decodeContacts(entity?.metadataValue) }
                .distinctUntilChanged()

        /**
         * Observes normalized addresses for all pre-registered Private Vault contacts using strict
         * JSON decoding so fail-closed privacy/security observers detect malformed metadata.
         */
        fun observeNormalizedAddressesStrict(): Flow<Set<String>> =
            appMetadataDao
                .observeByKey(KEY_VAULT_PRE_REGISTERED_CONTACTS)
                .map { entity -> decodeNormalizedAddressesStrict(entity?.metadataValue) }
                .distinctUntilChanged()

        suspend fun getContacts(): List<VaultPreRegisteredContact> =
            decodeContacts(appMetadataDao.getByKey(KEY_VAULT_PRE_REGISTERED_CONTACTS)?.metadataValue)

        /**
         * Returns normalized addresses for all pre-registered Private Vault contacts for
         * fail-closed privacy and security guards. Throws if `app_metadata` cannot be read or
         * contains malformed JSON.
         */
        suspend fun getNormalizedAddressesStrict(): Set<String> =
            decodeNormalizedAddressesStrict(
                appMetadataDao.getByKey(KEY_VAULT_PRE_REGISTERED_CONTACTS)?.metadataValue,
            )

        suspend fun registerContact(
            rawAddress: String,
            displayName: String? = null,
            nowMillis: Long = System.currentTimeMillis(),
            createdAtMillis: Long? = null,
        ): VaultPreRegisteredContactSaveResult =
            mutationMutex.withLock {
                val (normalized, validationError) = validateAndCanonicalizeVaultContactAddress(rawAddress)
                if (validationError != null || normalized == null) {
                    return@withLock VaultPreRegisteredContactSaveResult(
                        contact = null,
                        error = validationError ?: VaultContactValidationError.INVALID_ADDRESS,
                    )
                }
                val cleanedName = displayName?.trim()?.takeIf { it.isNotEmpty() }
                val cleanedDisplayAddress = rawAddress.trim().ifEmpty { normalized }
                val current = getContacts()
                val existing = current.firstOrNull { it.normalizedAddress == normalized }
                val saved =
                    VaultPreRegisteredContact(
                        normalizedAddress = normalized,
                        displayAddress = cleanedDisplayAddress,
                        displayName = cleanedName ?: existing?.displayName,
                        createdAtMillis = existing?.createdAtMillis ?: createdAtMillis ?: nowMillis,
                    )
                val updated =
                    buildList(current.size + 1) {
                        add(saved)
                        current.forEach { entry ->
                            if (entry.normalizedAddress != normalized) {
                                add(entry)
                            }
                        }
                    }.sortedByDescending { it.createdAtMillis }
                persistContacts(updated, nowMillis)
                VaultPreRegisteredContactSaveResult(contact = saved, error = null)
            }

        suspend fun removeContact(
            addressOrNormalized: String,
            nowMillis: Long = System.currentTimeMillis(),
        ): Boolean =
            mutationMutex.withLock {
                val normalized =
                    SenderAddressNormalizer.DEFAULT
                        .normalize(addressOrNormalized)
                        .ifEmpty { addressOrNormalized.trim() }
                if (normalized.isEmpty()) return@withLock false
                val current = getContacts()
                val remaining = current.filterNot { it.normalizedAddress == normalized }
                if (remaining.size == current.size) {
                    return@withLock false
                }
                if (remaining.isEmpty()) {
                    appMetadataDao.deleteByKey(KEY_VAULT_PRE_REGISTERED_CONTACTS)
                } else {
                    persistContacts(remaining, nowMillis)
                }
                true
            }

        private suspend fun persistContacts(
            contacts: List<VaultPreRegisteredContact>,
            nowMillis: Long,
        ) {
            appMetadataDao.upsertValue(
                key = KEY_VAULT_PRE_REGISTERED_CONTACTS,
                value = encodeContacts(contacts),
                nowMillis = nowMillis,
            )
        }

        companion object {
            const val KEY_VAULT_PRE_REGISTERED_CONTACTS = "vault_pre_registered_contacts_v1"

            internal fun encodeContacts(contacts: List<VaultPreRegisteredContact>): String {
                val array = JSONArray()
                for (contact in contacts) {
                    val obj =
                        JSONObject().apply {
                            put(FIELD_NORMALIZED_ADDRESS, contact.normalizedAddress)
                            put(FIELD_DISPLAY_ADDRESS, contact.displayAddress)
                            contact.displayName?.let { put(FIELD_DISPLAY_NAME, it) }
                            put(FIELD_CREATED_AT_MILLIS, contact.createdAtMillis)
                        }
                    array.put(obj)
                }
                return array.toString()
            }

            internal fun decodeContacts(rawJson: String?): List<VaultPreRegisteredContact> {
                if (rawJson.isNullOrBlank()) return emptyList()
                val parsed = runCatching { JSONArray(rawJson) }.getOrNull() ?: return emptyList()
                val byNormalized = LinkedHashMap<String, VaultPreRegisteredContact>()
                for (index in 0 until parsed.length()) {
                    val obj = parsed.optJSONObject(index) ?: continue
                    val rawNormalized = obj.optString(FIELD_NORMALIZED_ADDRESS, "").trim()
                    val canonical = SenderAddressNormalizer.DEFAULT.normalize(rawNormalized)
                    if (canonical.isEmpty()) continue
                    val displayAddress =
                        obj.optString(FIELD_DISPLAY_ADDRESS, "").trim().ifEmpty { canonical }
                    val displayName =
                        obj.optString(FIELD_DISPLAY_NAME, "").trim().takeIf { it.isNotEmpty() }
                    val createdAt = obj.optLong(FIELD_CREATED_AT_MILLIS, 0L)
                    if (!byNormalized.containsKey(canonical)) {
                        byNormalized[canonical] =
                            VaultPreRegisteredContact(
                                normalizedAddress = canonical,
                                displayAddress = displayAddress,
                                displayName = displayName,
                                createdAtMillis = createdAt,
                            )
                    }
                }
                return byNormalized.values.sortedByDescending { it.createdAtMillis }
            }

            /**
             * Strict decoder for security/privacy guards: throws on malformed non-blank JSON so
             * callers can fail closed instead of silently treating corrupted metadata as empty.
             */
            fun decodeNormalizedAddressesStrict(rawJson: String?): Set<String> {
                if (rawJson.isNullOrBlank()) return emptySet()
                val parsed = JSONArray(rawJson)
                val normalizedAddresses = LinkedHashSet<String>(parsed.length())
                for (index in 0 until parsed.length()) {
                    val obj = parsed.getJSONObject(index)
                    val rawNormalized = obj.optString(FIELD_NORMALIZED_ADDRESS, "").trim()
                    val canonical = SenderAddressNormalizer.DEFAULT.normalize(rawNormalized)
                    if (canonical.isNotEmpty()) {
                        normalizedAddresses += canonical
                    }
                }
                return normalizedAddresses
            }
        }
    }
