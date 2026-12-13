package com.mysmsapp.privatesms.core.telephony

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.provider.ContactsContract
import android.util.LruCache
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Lightweight contact record resolved from Android's `ContactsContract` for inbox rows,
 * conversation headers, and compose recipient autocomplete.
 */
data class ContactSummary(
    val displayName: String,
    val phoneNumber: String,
    val photoThumbnailUri: String? = null,
    val phoneTypeLabel: String? = null,
    val lookupKey: String? = null,
) {
    val avatarInitials: String
        get() = computeContactInitials(displayName.ifBlank { phoneNumber })

    val formattedSubtitle: String
        get() = if (!phoneTypeLabel.isNullOrBlank()) {
            "$phoneNumber · $phoneTypeLabel"
        } else {
            phoneNumber
        }

    companion object {
        fun computeContactInitials(name: String): String {
            val cleaned = name.trim()
            if (cleaned.isEmpty()) return "#"
            val words = cleaned.split(Regex("[\\s\\-_]+")).filter { it.isNotEmpty() }
            val letters = cleaned.filter { it.isLetter() }
            return when {
                words.size >= 2 && words[0].first().isLetter() && words[1].first().isLetter() ->
                    "${words[0].first()}${words[1].first()}".uppercase(Locale.ROOT)
                letters.length >= 2 -> letters.take(2).uppercase(Locale.ROOT)
                letters.length == 1 -> letters.uppercase(Locale.ROOT)
                else -> cleaned.filter { it.isDigit() }.takeLast(2).ifEmpty { "#" }
            }
        }
    }
}

/**
 * Resolves saved Android contacts by phone number, search query, or picked contact URI
 * when `READ_CONTACTS` is granted, degrading safely to no-op when permission is denied.
 */
interface ContactsResolver {
    fun hasReadContactsPermission(): Boolean
    fun lookupByPhoneNumber(address: String): ContactSummary?
    fun searchContacts(query: String, limit: Int = DEFAULT_SEARCH_LIMIT): List<ContactSummary>
    fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary>
    fun clearCache() {}

    companion object {
        const val DEFAULT_SEARCH_LIMIT = 5
    }
}

object EmptyContactsResolver : ContactsResolver {
    override fun hasReadContactsPermission(): Boolean = false
    override fun lookupByPhoneNumber(address: String): ContactSummary? = null
    override fun searchContacts(query: String, limit: Int): List<ContactSummary> = emptyList()
    override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
}

@Singleton
class AndroidContactsResolver @Inject constructor(
    @ApplicationContext private val context: Context,
) : ContactsResolver {

    private data class CachedLookup(val summary: ContactSummary?)

    private val lookupCache = LruCache<String, CachedLookup>(MAX_CACHE_ENTRIES)

    override fun hasReadContactsPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS,
        ) == PackageManager.PERMISSION_GRANTED
    }

    override fun lookupByPhoneNumber(address: String): ContactSummary? {
        if (!hasReadContactsPermission()) {
            return null
        }
        val trimmed = address.trim()
        if (!isPhoneLookupCandidate(trimmed)) {
            return null
        }
        val cacheKey = normalizeLookupKey(trimmed)
        synchronized(lookupCache) {
            lookupCache.get(cacheKey)?.let { cached ->
                return cached.summary
            }
        }

        val resolved = queryPhoneLookupSafely(trimmed)
        synchronized(lookupCache) {
            lookupCache.put(cacheKey, CachedLookup(resolved))
        }
        return resolved
    }

    override fun searchContacts(query: String, limit: Int): List<ContactSummary> {
        if (!hasReadContactsPermission()) return emptyList()
        val trimmed = query.trim()
        if (trimmed.isEmpty() || limit <= 0) return emptyList()

        val selection =
            "(${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ? OR " +
                "${ContactsContract.CommonDataKinds.Phone.NUMBER} LIKE ?)"
        val likePattern = "%$trimmed%"
        val cursor = queryCursorSafely(
            uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            projection = PHONE_SEARCH_PROJECTION,
            selection = selection,
            selectionArgs = arrayOf(likePattern, likePattern),
            sortOrder = "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC",
        ) ?: return emptyList()

        val queryDigits = trimmed.filter { it.isDigit() }
        val results = ArrayList<ContactSummary>(limit)
        val seenKeys = HashSet<String>()
        cursor.use { c ->
            while (c.moveToNext() && results.size < limit) {
                readMatchingContactRow(c, trimmed, queryDigits, seenKeys)?.let { results += it }
            }
        }
        return results
    }

    private fun readMatchingContactRow(
        cursor: Cursor,
        trimmed: String,
        queryDigits: String,
        seenKeys: MutableSet<String>,
    ): ContactSummary? {
        val number = cursor.readStringOrEmpty(ContactsContract.CommonDataKinds.Phone.NUMBER).trim()
        if (number.isEmpty()) return null
        val displayName = cursor.readStringOrEmpty(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            .trim()
            .ifEmpty { number }

        val matchesName = displayName.contains(trimmed, ignoreCase = true)
        val numberDigits = number.filter { it.isDigit() }
        val matchesNumber = number.contains(trimmed, ignoreCase = true) ||
            (queryDigits.isNotEmpty() && numberDigits.contains(queryDigits))
        if (!matchesName && !matchesNumber) return null

        val dedupeKey = "${displayName.lowercase(Locale.ROOT)}|${normalizeLookupKey(number)}"
        if (!seenKeys.add(dedupeKey)) return null

        return ContactSummary(
            displayName = displayName,
            phoneNumber = number,
            photoThumbnailUri = cursor.readNonBlankOrNull(ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI),
            phoneTypeLabel = resolvePhoneTypeLabel(
                context = context,
                cursor = cursor,
                typeColumn = ContactsContract.CommonDataKinds.Phone.TYPE,
                labelColumn = ContactsContract.CommonDataKinds.Phone.LABEL,
            ),
            lookupKey = cursor.readNonBlankOrNull(ContactsContract.CommonDataKinds.Phone.LOOKUP_KEY),
        )
    }

    override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> {
        val directMatches = queryDirectPhoneDataUri(contactUri)
        if (directMatches.isNotEmpty()) {
            return directMatches
        }

        var contactId: String? = null
        var displayName = ""
        var photoUri: String? = null
        var lookupKey: String? = null

        val cursor = queryCursorSafely(
            uri = contactUri,
            projection = CONTACT_URI_PROJECTION,
        ) ?: return emptyList()

        cursor.use { c ->
            if (c.moveToFirst()) {
                contactId = c.readNonBlankOrNull(ContactsContract.Contacts._ID)
                displayName = c.readStringOrEmpty(ContactsContract.Contacts.DISPLAY_NAME).trim()
                photoUri = c.readNonBlankOrNull(ContactsContract.Contacts.PHOTO_THUMBNAIL_URI)
                lookupKey = c.readNonBlankOrNull(ContactsContract.Contacts.LOOKUP_KEY)
            }
        }

        val resolvedId = contactId ?: return emptyList()
        if (!hasReadContactsPermission()) {
            return emptyList()
        }

        return queryPhonesByContactId(
            contactId = resolvedId,
            fallbackDisplayName = displayName,
            fallbackPhotoUri = photoUri,
            fallbackLookupKey = lookupKey,
        )
    }

    override fun clearCache() {
        synchronized(lookupCache) {
            lookupCache.evictAll()
        }
    }

    private fun queryCursorSafely(
        uri: Uri,
        projection: Array<String>,
        selection: String? = null,
        selectionArgs: Array<String>? = null,
        sortOrder: String? = null,
    ): Cursor? = try {
        context.contentResolver.query(uri, projection, selection, selectionArgs, sortOrder)
    } catch (_: SecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: RuntimeException) {
        null
    }

    private fun queryPhoneLookupSafely(address: String): ContactSummary? {
        val lookupUri = Uri.withAppendedPath(
            ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
            Uri.encode(address),
        )
        val cursor = queryCursorSafely(lookupUri, PHONE_LOOKUP_PROJECTION) ?: return null
        return cursor.use { c ->
            while (c.moveToNext()) {
                val displayName = c.readStringOrEmpty(ContactsContract.PhoneLookup.DISPLAY_NAME).trim()
                if (displayName.isEmpty()) continue
                return@use ContactSummary(
                    displayName = displayName,
                    phoneNumber = c.readStringOrEmpty(ContactsContract.PhoneLookup.NUMBER).trim().ifEmpty { address },
                    photoThumbnailUri = c.readNonBlankOrNull(ContactsContract.PhoneLookup.PHOTO_THUMBNAIL_URI),
                    phoneTypeLabel = resolvePhoneTypeLabel(
                        context = context,
                        cursor = c,
                        typeColumn = ContactsContract.PhoneLookup.TYPE,
                        labelColumn = ContactsContract.PhoneLookup.LABEL,
                    ),
                    lookupKey = c.readNonBlankOrNull(ContactsContract.PhoneLookup.LOOKUP_KEY),
                )
            }
            null
        }
    }

    private fun queryDirectPhoneDataUri(uri: Uri): List<ContactSummary> {
        val cursor = queryCursorSafely(uri, PHONE_SEARCH_PROJECTION) ?: return emptyList()
        val results = ArrayList<ContactSummary>()
        val seenNumbers = HashSet<String>()
        cursor.use { c ->
            val numberIndex = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
            if (numberIndex < 0) return emptyList()
            while (c.moveToNext()) {
                val number = if (!c.isNull(numberIndex)) c.getString(numberIndex).orEmpty().trim() else ""
                if (number.isEmpty() || !seenNumbers.add(normalizeLookupKey(number))) continue
                val displayName = c.readStringOrEmpty(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                    .trim()
                    .ifEmpty { number }
                results += ContactSummary(
                    displayName = displayName,
                    phoneNumber = number,
                    photoThumbnailUri = c.readNonBlankOrNull(ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI),
                    phoneTypeLabel = resolvePhoneTypeLabel(
                        context = context,
                        cursor = c,
                        typeColumn = ContactsContract.CommonDataKinds.Phone.TYPE,
                        labelColumn = ContactsContract.CommonDataKinds.Phone.LABEL,
                    ),
                    lookupKey = c.readNonBlankOrNull(ContactsContract.CommonDataKinds.Phone.LOOKUP_KEY),
                )
            }
        }
        return results
    }

    private fun queryPhonesByContactId(
        contactId: String,
        fallbackDisplayName: String,
        fallbackPhotoUri: String?,
        fallbackLookupKey: String?,
    ): List<ContactSummary> {
        val cursor = queryCursorSafely(
            uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            projection = PHONE_SEARCH_PROJECTION,
            selection = "${ContactsContract.CommonDataKinds.Phone.CONTACT_ID} = ?",
            selectionArgs = arrayOf(contactId),
        ) ?: return emptyList()
        val results = ArrayList<ContactSummary>()
        val seenNumbers = HashSet<String>()
        cursor.use { c ->
            while (c.moveToNext()) {
                val number = c.readStringOrEmpty(ContactsContract.CommonDataKinds.Phone.NUMBER).trim()
                if (number.isEmpty() || !seenNumbers.add(normalizeLookupKey(number))) continue
                val displayName = c.readStringOrEmpty(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                    .trim()
                    .ifEmpty { fallbackDisplayName.ifEmpty { number } }
                results += ContactSummary(
                    displayName = displayName,
                    phoneNumber = number,
                    photoThumbnailUri = c.readNonBlankOrNull(ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI)
                        ?: fallbackPhotoUri,
                    phoneTypeLabel = resolvePhoneTypeLabel(
                        context = context,
                        cursor = c,
                        typeColumn = ContactsContract.CommonDataKinds.Phone.TYPE,
                        labelColumn = ContactsContract.CommonDataKinds.Phone.LABEL,
                    ),
                    lookupKey = c.readNonBlankOrNull(ContactsContract.CommonDataKinds.Phone.LOOKUP_KEY)
                        ?: fallbackLookupKey,
                )
            }
        }
        return results
    }

    companion object {
        private const val MAX_CACHE_ENTRIES = 512
        private const val MIN_PHONE_DIGITS = 5

        private val PHONE_LOOKUP_PROJECTION = arrayOf(
            ContactsContract.PhoneLookup.DISPLAY_NAME,
            ContactsContract.PhoneLookup.NUMBER,
            ContactsContract.PhoneLookup.PHOTO_THUMBNAIL_URI,
            ContactsContract.PhoneLookup.LOOKUP_KEY,
            ContactsContract.PhoneLookup.TYPE,
            ContactsContract.PhoneLookup.LABEL,
        )

        private val PHONE_SEARCH_PROJECTION = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI,
            ContactsContract.CommonDataKinds.Phone.TYPE,
            ContactsContract.CommonDataKinds.Phone.LABEL,
            ContactsContract.CommonDataKinds.Phone.LOOKUP_KEY,
        )

        private val CONTACT_URI_PROJECTION = arrayOf(
            ContactsContract.Contacts._ID,
            ContactsContract.Contacts.DISPLAY_NAME,
            ContactsContract.Contacts.PHOTO_THUMBNAIL_URI,
            ContactsContract.Contacts.LOOKUP_KEY,
        )

        /**
         * Returns `true` only for phone-like numeric addresses, skipping alphanumeric TRAI DLT
         * headers (e.g. `VM-HDFCBK-T`, `AX-HDFCBK-S`) and short codes (e.g. `1909`).
         */
        fun isPhoneLookupCandidate(address: String): Boolean {
            val trimmed = address.trim()
            if (trimmed.isEmpty()) return false
            if (trimmed.any { it.isLetter() }) return false
            val digitCount = trimmed.count { it.isDigit() }
            return digitCount >= MIN_PHONE_DIGITS
        }

        internal fun normalizeLookupKey(address: String): String {
            val trimmed = address.trim()
            val digits = trimmed.filter { it.isDigit() }
            return if (digits.length >= 10) {
                digits.takeLast(10)
            } else {
                digits.ifEmpty { trimmed.uppercase(Locale.ROOT) }
            }
        }
    }
}

private fun Cursor.readStringOrEmpty(columnName: String): String {
    val index = getColumnIndex(columnName)
    return if (index >= 0 && !isNull(index)) getString(index).orEmpty() else ""
}

private fun Cursor.readNonBlankOrNull(columnName: String): String? =
    readStringOrEmpty(columnName).takeIf { it.isNotBlank() }

private fun resolvePhoneTypeLabel(
    context: Context,
    cursor: Cursor,
    typeColumn: String,
    labelColumn: String,
): String? {
    val typeIdx = cursor.getColumnIndex(typeColumn)
    if (typeIdx < 0 || cursor.isNull(typeIdx)) return null
    val type = cursor.getInt(typeIdx)
    val customLabel = cursor.readStringOrEmpty(labelColumn)
    return runCatching {
        ContactsContract.CommonDataKinds.Phone.getTypeLabel(context.resources, type, customLabel)
            ?.toString()
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }.getOrNull()
}
