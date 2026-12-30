package com.mysmsapp.privatesms.core.telephony

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Resources
import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.OperationCanceledException
import android.os.Process
import android.provider.ContactsContract
import android.util.LruCache
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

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
        get() =
            if (!phoneTypeLabel.isNullOrBlank()) {
                "$phoneNumber · $phoneTypeLabel"
            } else {
                phoneNumber
            }

    fun formatAsPlainText(): String = formatAsPlainText(displayName = displayName, phoneNumber = phoneNumber)

    companion object {
        private val INITIALS_WORD_SPLIT_REGEX = Regex("[\\s\\-_]+")

        fun formatAsPlainText(
            displayName: String,
            phoneNumber: String,
        ): String {
            val cleanNumber = phoneNumber.trim()
            if (cleanNumber.isEmpty()) return ""
            val cleanName = displayName.trim()
            return if (cleanName.isNotEmpty() && cleanName != cleanNumber) {
                "$cleanName: $cleanNumber"
            } else {
                cleanNumber
            }
        }

        fun computeContactInitials(name: String): String {
            val cleaned = name.trim()
            if (cleaned.isEmpty()) return "#"
            val words = cleaned.split(INITIALS_WORD_SPLIT_REGEX).filter { it.isNotEmpty() }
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
 * Read-only summary of an Android contact label (`ContactsContract.Groups`) and its phone-bearing members.
 */
data class ContactLabelGroup(
    val groupId: Long,
    val title: String,
    val members: List<ContactSummary>,
) {
    val memberCount: Int
        get() = members.size
}

/**
 * Resolves saved Android contacts by phone number, search query, or picked contact URI
 * when `READ_CONTACTS` is granted, degrading safely to no-op when permission is denied.
 */
@Suppress("TooManyFunctions")
interface ContactsResolver {
    fun hasReadContactsPermission(): Boolean

    fun lookupByPhoneNumber(address: String): ContactSummary?

    fun searchContacts(
        query: String,
        limit: Int = DEFAULT_SEARCH_LIMIT,
    ): List<ContactSummary>

    /**
     * Cancellable suspend variant of [searchContacts] that wires coroutine cancellation into
     * `ContentResolver.query(..., CancellationSignal)` so superseded Binder IPC scans abort promptly.
     */
    suspend fun searchContactsCancellable(
        query: String,
        limit: Int = DEFAULT_SEARCH_LIMIT,
    ): List<ContactSummary> = searchContacts(query, limit)

    fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary>

    /**
     * Queries non-empty Android contact labels (`ContactsContract.Groups`) and their phone-bearing
     * members via read-only `ContactsContract.CommonDataKinds.GroupMembership` queries when
     * `READ_CONTACTS` is granted. Degrades safely to an empty list when permission is denied.
     */
    fun queryContactLabels(limit: Int = DEFAULT_CONTACT_LABELS_LIMIT): List<ContactLabelGroup> = emptyList()

    /**
     * Lists phone-bearing saved contacts sorted alphabetically by display name (case-insensitive)
     * when `READ_CONTACTS` is granted. Preserves distinct phone numbers for multi-number contacts
     * while deduplicating identical `(contact, normalizedNumber)` pairs. Degrades safely to an
     * empty list when permission is denied.
     */
    fun listAllContacts(limit: Int = DEFAULT_LIST_ALL_CONTACTS_LIMIT): List<ContactSummary> = emptyList()

    fun clearCache() {}

    /**
     * Emits monotonically increasing generation tokens whenever Contacts data changes.
     */
    val contactsChangeFlow: Flow<Long>
        get() = emptyFlow()

    /**
     * Returns `true` when `READ_CONTACTS` is granted and [address] resolves to a saved contact.
     * Safely returns `false` when permission is denied or for blank / non-phone senders.
     */
    fun isSavedContact(address: String): Boolean {
        if (!hasReadContactsPermission()) return false
        val trimmed = address.trim()
        if (!AndroidContactsResolver.isPhoneLookupCandidate(trimmed)) return false
        return lookupByPhoneNumber(trimmed) != null
    }

    /**
     * Batch-resolves [addresses] into [ContactSummary] entries, deduplicating repeated phone numbers
     * by normalized lookup key and skipping non-phone senders (such as TRAI DLT headers and
     * short codes). Degrades safely to null-mapped entries when `READ_CONTACTS` is denied.
     */
    fun lookupBatchByPhoneNumbers(addresses: Collection<String>): Map<String, ContactSummary?> {
        if (addresses.isEmpty()) return emptyMap()
        if (!hasReadContactsPermission()) {
            return addresses.associateWith { null }
        }
        val resolvedByKey = HashMap<String, ContactSummary?>()
        val result = LinkedHashMap<String, ContactSummary?>(addresses.size)
        for (raw in addresses) {
            val trimmed = raw.trim()
            if (!AndroidContactsResolver.isPhoneLookupCandidate(trimmed)) {
                result[raw] = null
                continue
            }
            val key = AndroidContactsResolver.normalizeLookupKey(trimmed)
            val summary =
                if (resolvedByKey.containsKey(key)) {
                    resolvedByKey[key]
                } else {
                    lookupByPhoneNumber(trimmed).also { resolvedByKey[key] = it }
                }
            result[raw] = summary
        }
        return result
    }

    /**
     * Batch-resolves whether each address in [addresses] belongs to a saved contact (`isSavedContact`),
     * deduplicating normalized phone numbers so batch ingestion and conversation callers avoid
     * redundant provider queries.
     */
    fun resolveSavedContactStatus(addresses: Collection<String>): Map<String, Boolean> {
        if (addresses.isEmpty()) return emptyMap()
        return lookupBatchByPhoneNumbers(addresses).mapValues { (_, summary) -> summary != null }
    }

    companion object {
        const val DEFAULT_SEARCH_LIMIT = 5
        const val DEFAULT_CONTACT_LABELS_LIMIT = 100
        const val DEFAULT_LIST_ALL_CONTACTS_LIMIT = 5_000
    }
}

object EmptyContactsResolver : ContactsResolver {
    override fun hasReadContactsPermission(): Boolean = false

    override fun lookupByPhoneNumber(address: String): ContactSummary? = null

    override fun searchContacts(
        query: String,
        limit: Int,
    ): List<ContactSummary> = emptyList()

    override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
}

@Singleton
@Suppress("TooManyFunctions")
class AndroidContactsResolver internal constructor(
    private val context: Context,
    observerHandlerOverride: Handler?,
    changeDebounceMs: Long = DEFAULT_CHANGE_DEBOUNCE_MS,
) : ContactsResolver {
    private val changeDebounceMs: Long = changeDebounceMs.coerceAtLeast(0L)

    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(
        context = context,
        observerHandlerOverride = null,
        changeDebounceMs = DEFAULT_CHANGE_DEBOUNCE_MS,
    )

    private data class CachedLookup(
        val summary: ContactSummary?,
    )

    private val lookupCache = LruCache<String, CachedLookup>(MAX_CACHE_ENTRIES)
    private val cacheKeysByLookupKey = HashMap<String, MutableSet<String>>()
    private val negativeCacheKeys = HashSet<String>()
    private val allContactsCache = AllContactsSnapshotCache()
    private val cacheGenerationCounter = AtomicLong(0L)
    private val _contactsChangeFlow = MutableStateFlow(0L)
    override val contactsChangeFlow: Flow<Long> = _contactsChangeFlow.asStateFlow()
    private val lastContactsDeltaTimestampMs = AtomicLong(System.currentTimeMillis())
    private val observerRegistered = AtomicBoolean(false)
    private val observerHandler: Handler = observerHandlerOverride ?: Handler(sharedObserverLooper())
    private val pendingChangeLock = Any()
    private val pendingChangedUris = LinkedHashSet<Uri>()
    private var pendingFullDelta = false
    private val debouncedChangeRunnable =
        Runnable {
            processDebouncedContactsChanges()
        }
    private val contactsObserver =
        object : ContentObserver(observerHandler) {
            override fun onChange(selfChange: Boolean) {
                enqueueContactsChange(null)
            }

            override fun onChange(
                selfChange: Boolean,
                uri: Uri?,
            ) {
                enqueueContactsChange(uri)
            }
        }

    internal val observerLooper: Looper
        get() = observerHandler.looper

    val cacheGeneration: Long
        get() = cacheGenerationCounter.get()

    init {
        ensureContactsObserverRegistered()
    }

    override fun hasReadContactsPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS,
        ) == PackageManager.PERMISSION_GRANTED

    override fun lookupByPhoneNumber(address: String): ContactSummary? {
        if (!hasReadContactsPermission()) {
            return null
        }
        ensureContactsObserverRegistered()
        val trimmed = address.trim()
        if (!isPhoneLookupCandidate(trimmed)) {
            return null
        }
        val cacheKey = normalizeLookupKey(trimmed)
        val generationBeforeQuery = cacheGenerationCounter.get()
        synchronized(lookupCache) {
            lookupCache.get(cacheKey)?.let { cached ->
                return cached.summary
            }
        }

        val resolved = queryPhoneLookupSafely(trimmed)
        synchronized(lookupCache) {
            if (cacheGenerationCounter.get() == generationBeforeQuery) {
                cacheLookupLocked(cacheKey, resolved)
            }
        }
        return resolved
    }

    override fun lookupBatchByPhoneNumbers(addresses: Collection<String>): Map<String, ContactSummary?> {
        if (addresses.isEmpty()) return emptyMap()
        if (!hasReadContactsPermission()) {
            return LinkedHashMap<String, ContactSummary?>(addresses.size).apply {
                for (address in addresses) {
                    put(address, null)
                }
            }
        }
        ensureContactsObserverRegistered()

        val results = LinkedHashMap<String, ContactSummary?>(addresses.size)
        val candidateKeysByAddress = LinkedHashMap<String, String>()
        val missedByKey = LinkedHashMap<String, String>()
        val resolvedByKey = HashMap<String, ContactSummary?>()
        val generationBeforeQuery = cacheGenerationCounter.get()

        synchronized(lookupCache) {
            for (address in addresses) {
                val trimmed = address.trim()
                if (!isPhoneLookupCandidate(trimmed)) {
                    results[address] = null
                    continue
                }
                val cacheKey = normalizeLookupKey(trimmed)
                candidateKeysByAddress[address] = cacheKey
                val cached = lookupCache.get(cacheKey)
                if (cached != null) {
                    resolvedByKey[cacheKey] = cached.summary
                } else if (!missedByKey.containsKey(cacheKey)) {
                    missedByKey[cacheKey] = trimmed
                }
            }
        }

        if (missedByKey.isNotEmpty()) {
            val bulkResolved = queryPhoneNumbersBatchSafely(missedByKey)
            resolvedByKey.putAll(bulkResolved)
            synchronized(lookupCache) {
                if (cacheGenerationCounter.get() == generationBeforeQuery) {
                    for ((key, summary) in bulkResolved) {
                        cacheLookupLocked(key, summary)
                    }
                }
            }
        }

        for ((address, key) in candidateKeysByAddress) {
            results[address] = resolvedByKey[key]
        }
        return results
    }

    override fun searchContacts(
        query: String,
        limit: Int,
    ): List<ContactSummary> {
        if (!hasReadContactsPermission()) {
            return emptyList()
        }
        val trimmed = query.trim()
        if (trimmed.isEmpty() || limit <= 0) {
            return emptyList()
        }
        return executeSearchContactsQuery(
            context = context,
            projection = PHONE_SEARCH_PROJECTION,
            trimmed = trimmed,
            limit = limit,
            cancellationSignal = null,
        )
    }

    override suspend fun searchContactsCancellable(
        query: String,
        limit: Int,
    ): List<ContactSummary> {
        currentCoroutineContext().ensureActive()
        if (!hasReadContactsPermission()) {
            return emptyList()
        }
        val trimmed = query.trim()
        if (trimmed.isEmpty() || limit <= 0) {
            return emptyList()
        }
        return suspendCancellableCoroutine { continuation ->
            val cancellationSignal = CancellationSignal()
            continuation.invokeOnCancellation {
                cancellationSignal.cancel()
            }
            try {
                cancellationSignal.throwIfCanceled()
                val results =
                    executeSearchContactsQuery(
                        context = context,
                        projection = PHONE_SEARCH_PROJECTION,
                        trimmed = trimmed,
                        limit = limit,
                        cancellationSignal = cancellationSignal,
                    )
                if (continuation.isActive) {
                    continuation.resume(results)
                }
            } catch (oce: OperationCanceledException) {
                if (continuation.isActive) {
                    continuation.resumeWithException(CancellationException("Contact search cancelled", oce))
                }
            }
        }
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

        val cursor =
            try {
                context.contentResolver.query(
                    contactUri,
                    CONTACT_URI_PROJECTION,
                    null,
                    null,
                    null,
                )
            } catch (_: SecurityException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: RuntimeException) {
                null
            } ?: return emptyList()

        cursor.use { c ->
            if (c.moveToFirst()) {
                contactId =
                    c
                        .getStringOrEmpty(ContactsContract.Contacts._ID)
                        .takeIf { it.isNotBlank() }
                displayName = c.getStringOrEmpty(ContactsContract.Contacts.DISPLAY_NAME).trim()
                photoUri =
                    c
                        .getStringOrEmpty(ContactsContract.Contacts.PHOTO_THUMBNAIL_URI)
                        .takeIf { it.isNotBlank() }
                lookupKey =
                    c
                        .getStringOrEmpty(ContactsContract.Contacts.LOOKUP_KEY)
                        .takeIf { it.isNotBlank() }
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

    override fun queryContactLabels(limit: Int): List<ContactLabelGroup> {
        if (!hasReadContactsPermission() || limit <= 0) {
            return emptyList()
        }
        return ContactLabelQueryHelper.queryContactLabels(context, limit)
    }

    override fun listAllContacts(limit: Int): List<ContactSummary> {
        if (!hasReadContactsPermission() || limit <= 0) {
            return emptyList()
        }
        ensureContactsObserverRegistered()
        val generationBeforeQuery = cacheGenerationCounter.get()
        allContactsCache.get(generationBeforeQuery, limit)?.let { return it }

        val resolved = context.queryAllContactsSafely(PHONE_SEARCH_PROJECTION, limit) ?: return emptyList()
        allContactsCache.put(
            generation = generationBeforeQuery,
            limit = limit,
            contacts = resolved,
            currentGenerationProvider = cacheGenerationCounter::get,
        )
        return resolved
    }

    override fun clearCache() {
        synchronized(lookupCache) {
            lookupCache.evictAll()
            cacheKeysByLookupKey.clear()
            negativeCacheKeys.clear()
        }
        val nextGeneration = cacheGenerationCounter.incrementAndGet()
        allContactsCache.invalidate()
        lastContactsDeltaTimestampMs.set(System.currentTimeMillis())
        _contactsChangeFlow.value = nextGeneration
    }

    private fun cacheLookupLocked(
        cacheKey: String,
        summary: ContactSummary?,
    ) {
        lookupCache.put(cacheKey, CachedLookup(summary))
        if (summary == null) {
            negativeCacheKeys.add(cacheKey)
        } else {
            negativeCacheKeys.remove(cacheKey)
            val contactKey = summary.lookupKey?.takeIf { it.isNotBlank() } ?: summary.displayName
            cacheKeysByLookupKey.getOrPut(contactKey) { HashSet() }.add(cacheKey)
        }
    }

    private fun enqueueContactsChange(changedUri: Uri?) {
        synchronized(pendingChangeLock) {
            if (changedUri == null || pendingFullDelta) {
                pendingFullDelta = true
                pendingChangedUris.clear()
            } else if (pendingChangedUris.size >= MAX_PENDING_CHANGED_URIS) {
                pendingFullDelta = true
                pendingChangedUris.clear()
            } else {
                pendingChangedUris.add(changedUri)
            }
        }
        observerHandler.removeCallbacks(debouncedChangeRunnable)
        if (changeDebounceMs > 0L) {
            observerHandler.postDelayed(debouncedChangeRunnable, changeDebounceMs)
        } else {
            observerHandler.post(debouncedChangeRunnable)
        }
    }

    private fun processDebouncedContactsChanges() {
        val urisToProcess: List<Uri>
        val runFullDelta: Boolean
        synchronized(pendingChangeLock) {
            runFullDelta = pendingFullDelta || pendingChangedUris.isEmpty()
            urisToProcess = if (runFullDelta) emptyList() else pendingChangedUris.toList()
            pendingFullDelta = false
            pendingChangedUris.clear()
        }
        if (runFullDelta) {
            handleContactsChanged(null)
        } else {
            handleContactsChangedBatch(urisToProcess)
        }
    }

    private fun handleContactsChangedBatch(changedUris: List<Uri>) {
        if (changedUris.size == 1) {
            handleContactsChanged(changedUris.single())
            return
        }
        val nowMs = System.currentTimeMillis()
        val cacheEmpty = synchronized(lookupCache) { lookupCache.size() == 0 }
        if (cacheEmpty || !hasReadContactsPermission()) {
            val nextGeneration = cacheGenerationCounter.incrementAndGet()
            allContactsCache.invalidate()
            lastContactsDeltaTimestampMs.set(nowMs)
            _contactsChangeFlow.value = nextGeneration
            return
        }

        val mergedKeys = HashSet<String>()
        for (uri in changedUris) {
            val keys = resolveChangedLookupKeys(uri)
            if (keys == null) {
                clearCache()
                return
            }
            mergedKeys.addAll(keys)
        }
        evictChangedLookupKeys(changedLookupKeys = mergedKeys, nowMs = nowMs)
    }

    private fun handleContactsChanged(changedUri: Uri?) {
        val nowMs = System.currentTimeMillis()
        val cacheEmpty = synchronized(lookupCache) { lookupCache.size() == 0 }
        if (cacheEmpty || !hasReadContactsPermission()) {
            val nextGeneration = cacheGenerationCounter.incrementAndGet()
            allContactsCache.invalidate()
            lastContactsDeltaTimestampMs.set(nowMs)
            _contactsChangeFlow.value = nextGeneration
            return
        }

        val changedLookupKeys = resolveChangedLookupKeys(changedUri)
        if (changedLookupKeys == null) {
            clearCache()
            return
        }
        evictChangedLookupKeys(changedLookupKeys = changedLookupKeys, nowMs = nowMs)
    }

    private fun evictChangedLookupKeys(
        changedLookupKeys: Set<String>,
        nowMs: Long,
    ) {
        synchronized(lookupCache) {
            for (lookupKey in changedLookupKeys) {
                val keys = cacheKeysByLookupKey.remove(lookupKey) ?: continue
                for (cacheKey in keys) {
                    lookupCache.remove(cacheKey)
                }
            }
            if (negativeCacheKeys.isNotEmpty()) {
                for (negKey in negativeCacheKeys) {
                    lookupCache.remove(negKey)
                }
                negativeCacheKeys.clear()
            }
        }
        val nextGeneration = cacheGenerationCounter.incrementAndGet()
        allContactsCache.invalidate()
        lastContactsDeltaTimestampMs.set(nowMs)
        _contactsChangeFlow.value = nextGeneration
    }

    private fun resolveChangedLookupKeys(changedUri: Uri?): Set<String>? {
        val specificId = changedUri?.let { runCatching { ContentUris.parseId(it) }.getOrNull() }
        if (specificId != null && specificId >= 0L) {
            return queryContactLookupKeys(
                selection = "${ContactsContract.Contacts._ID} = ?",
                selectionArgs = arrayOf(specificId.toString()),
            )
        }
        val sinceMs = lastContactsDeltaTimestampMs.get()
        val updatedKeys =
            queryContactLookupKeys(
                selection = "${ContactsContract.Contacts.CONTACT_LAST_UPDATED_TIMESTAMP} >= ?",
                selectionArgs = arrayOf(sinceMs.toString()),
            ) ?: return null
        if (hasDeletedContactsSince(sinceMs)) {
            return null
        }
        return updatedKeys
    }

    @Suppress("NestedBlockDepth")
    private fun queryContactLookupKeys(
        selection: String,
        selectionArgs: Array<String>,
    ): Set<String>? =
        try {
            context.contentResolver
                .query(
                    ContactsContract.Contacts.CONTENT_URI,
                    DELTA_LOOKUP_KEY_PROJECTION,
                    selection,
                    selectionArgs,
                    null,
                )?.use { cursor ->
                    val keys = HashSet<String>()
                    while (cursor.moveToNext()) {
                        val key =
                            cursor
                                .getStringOrEmpty(ContactsContract.Contacts.LOOKUP_KEY)
                                .trim()
                                .ifEmpty { cursor.getStringOrEmpty(ContactsContract.Contacts.DISPLAY_NAME).trim() }
                        if (key.isNotEmpty()) {
                            keys += key
                        }
                    }
                    keys
                }
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: RuntimeException) {
            null
        }

    private fun hasDeletedContactsSince(sinceMs: Long): Boolean =
        try {
            context.contentResolver
                .query(
                    ContactsContract.DeletedContacts.CONTENT_URI,
                    arrayOf(ContactsContract.DeletedContacts.CONTACT_ID),
                    "${ContactsContract.DeletedContacts.CONTACT_DELETED_TIMESTAMP} > ?",
                    arrayOf(sinceMs.toString()),
                    null,
                )?.use { cursor -> cursor.moveToFirst() } == true
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        } catch (_: RuntimeException) {
            false
        }

    private fun queryPhoneNumbersBatchSafely(missedByKey: Map<String, String>): Map<String, ContactSummary?> {
        val resolved = HashMap<String, ContactSummary?>(missedByKey.size)
        val entries = missedByKey.entries.toList()
        for (chunk in entries.chunked(BATCH_QUERY_CHUNK_SIZE)) {
            val chunkMatches = queryPhoneChunkSafely(chunk)
            if (chunkMatches == null) {
                for ((key, rawAddress) in chunk) {
                    resolved[key] = queryPhoneLookupSafely(rawAddress)
                }
            } else {
                for ((key, _) in chunk) {
                    resolved[key] = chunkMatches[key]
                }
            }
        }
        return resolved
    }

    private fun queryPhoneChunkSafely(chunk: List<Map.Entry<String, String>>): Map<String, ContactSummary>? {
        val queryValues = LinkedHashSet<String>()
        val wantedKeys = HashSet<String>(chunk.size)
        for ((key, raw) in chunk) {
            wantedKeys += key
            queryValues += raw
            queryValues += key
            val digits = raw.filter { it.isDigit() }
            if (digits.isNotEmpty()) {
                queryValues += digits
                queryValues += "+$digits"
            }
        }
        val argsList = queryValues.toList()
        val placeholders = argsList.joinToString(",") { "?" }
        val selection =
            "(${ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER} IN ($placeholders) OR " +
                "${ContactsContract.CommonDataKinds.Phone.NUMBER} IN ($placeholders))"
        val selectionArgs = (argsList + argsList).toTypedArray()
        return try {
            context.contentResolver
                .query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    PHONE_SEARCH_PROJECTION,
                    selection,
                    selectionArgs,
                    null,
                )?.use { cursor -> cursor.collectBatchPhoneMatches(context.resources, wantedKeys) }
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun ensureContactsObserverRegistered() {
        if (observerRegistered.get() || !hasReadContactsPermission()) {
            return
        }
        if (observerRegistered.compareAndSet(false, true)) {
            try {
                context.contentResolver.registerContentObserver(
                    ContactsContract.Contacts.CONTENT_URI,
                    true,
                    contactsObserver,
                )
            } catch (_: SecurityException) {
                observerRegistered.set(false)
            } catch (_: IllegalArgumentException) {
                observerRegistered.set(false)
            } catch (_: RuntimeException) {
                observerRegistered.set(false)
            }
        }
    }

    @Suppress("NestedBlockDepth")
    private fun queryPhoneLookupSafely(address: String): ContactSummary? {
        val lookupUri =
            Uri.withAppendedPath(
                ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                Uri.encode(address),
            )
        return try {
            context.contentResolver
                .query(
                    lookupUri,
                    PHONE_LOOKUP_PROJECTION,
                    null,
                    null,
                    null,
                )?.use { cursor -> cursor.readFirstPhoneLookupMatch(context.resources, address) }
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: RuntimeException) {
            null
        }
    }

    @Suppress("NestedBlockDepth")
    private fun queryDirectPhoneDataUri(uri: Uri): List<ContactSummary> =
        try {
            context.contentResolver
                .query(
                    uri,
                    PHONE_SEARCH_PROJECTION,
                    null,
                    null,
                    null,
                )?.use { cursor -> cursor.collectDirectPhoneMatches(context.resources) }
                .orEmpty()
        } catch (_: SecurityException) {
            emptyList()
        } catch (_: IllegalArgumentException) {
            emptyList()
        } catch (_: RuntimeException) {
            emptyList()
        }

    @Suppress("NestedBlockDepth")
    private fun queryPhonesByContactId(
        contactId: String,
        fallbackDisplayName: String,
        fallbackPhotoUri: String?,
        fallbackLookupKey: String?,
    ): List<ContactSummary> {
        val fallback =
            ContactSummaryFallback(
                displayName = fallbackDisplayName,
                photoThumbnailUri = fallbackPhotoUri,
                lookupKey = fallbackLookupKey,
            )
        return try {
            context.contentResolver
                .query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    PHONE_SEARCH_PROJECTION,
                    "${ContactsContract.CommonDataKinds.Phone.CONTACT_ID} = ?",
                    arrayOf(contactId),
                    null,
                )?.use { cursor -> cursor.collectContactPhoneMatches(context.resources, fallback) }
                .orEmpty()
        } catch (_: SecurityException) {
            emptyList()
        } catch (_: IllegalArgumentException) {
            emptyList()
        } catch (_: RuntimeException) {
            emptyList()
        }
    }

    companion object {
        private const val MAX_CACHE_ENTRIES = 4096
        private const val MIN_PHONE_DIGITS = 5
        private const val BATCH_QUERY_CHUNK_SIZE = 50
        private const val MAX_PENDING_CHANGED_URIS = 32
        internal const val DEFAULT_CHANGE_DEBOUNCE_MS = 300L

        private val sharedObserverThread: HandlerThread by lazy {
            HandlerThread("ContactsObserverThread", Process.THREAD_PRIORITY_BACKGROUND).apply {
                isDaemon = true
                start()
            }
        }

        private fun sharedObserverLooper(): Looper = sharedObserverThread.looper

        private val DELTA_LOOKUP_KEY_PROJECTION =
            arrayOf(
                ContactsContract.Contacts.LOOKUP_KEY,
                ContactsContract.Contacts.DISPLAY_NAME,
            )

        private val PHONE_LOOKUP_PROJECTION =
            arrayOf(
                ContactsContract.PhoneLookup.DISPLAY_NAME,
                ContactsContract.PhoneLookup.NUMBER,
                ContactsContract.PhoneLookup.PHOTO_THUMBNAIL_URI,
                ContactsContract.PhoneLookup.LOOKUP_KEY,
                ContactsContract.PhoneLookup.TYPE,
                ContactsContract.PhoneLookup.LABEL,
            )

        private val PHONE_SEARCH_PROJECTION =
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER,
                ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI,
                ContactsContract.CommonDataKinds.Phone.TYPE,
                ContactsContract.CommonDataKinds.Phone.LABEL,
                ContactsContract.CommonDataKinds.Phone.LOOKUP_KEY,
            )

        private val CONTACT_URI_PROJECTION =
            arrayOf(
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

@Suppress("NestedBlockDepth")
private fun executeSearchContactsQuery(
    context: Context,
    projection: Array<String>,
    trimmed: String,
    limit: Int,
    cancellationSignal: CancellationSignal?,
): List<ContactSummary> {
    val queryDigits = trimmed.filter { it.isDigit() }

    return try {
        val selection =
            "(${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ? OR " +
                "${ContactsContract.CommonDataKinds.Phone.NUMBER} LIKE ?)"
        val likePattern = "%$trimmed%"
        context.contentResolver
            .query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                selection,
                arrayOf(likePattern, likePattern),
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC",
                cancellationSignal,
            )?.use { cursor ->
                cursor.collectSearchMatches(
                    resources = context.resources,
                    trimmed = trimmed,
                    queryDigits = queryDigits,
                    limit = limit,
                    cancellationSignal = cancellationSignal,
                )
            }.orEmpty()
    } catch (oce: OperationCanceledException) {
        if (cancellationSignal != null) throw oce
        emptyList()
    } catch (_: SecurityException) {
        emptyList()
    } catch (_: IllegalArgumentException) {
        emptyList()
    } catch (_: RuntimeException) {
        emptyList()
    }
}

private fun Cursor.collectSearchMatches(
    resources: Resources,
    trimmed: String,
    queryDigits: String,
    limit: Int,
    cancellationSignal: CancellationSignal? = null,
): List<ContactSummary> {
    val results = ArrayList<ContactSummary>(limit)
    val seenKeys = HashSet<String>()
    while (results.size < limit) {
        cancellationSignal?.throwIfCanceled()
        if (!moveToNext()) break
        readMatchingSearchRow(resources, trimmed, queryDigits, seenKeys)?.let { results += it }
    }
    return results
}

private fun Cursor.readMatchingSearchRow(
    resources: Resources,
    trimmed: String,
    queryDigits: String,
    seenKeys: MutableSet<String>,
): ContactSummary? {
    val number = getStringOrEmpty(PHONE_COLUMNS.number).trim()
    if (number.isEmpty()) return null
    val displayName =
        getStringOrEmpty(PHONE_COLUMNS.displayName)
            .trim()
            .ifEmpty { number }

    val matchesName = displayName.contains(trimmed, ignoreCase = true)
    val numberDigits = number.filter { it.isDigit() }
    val matchesNumber =
        number.contains(trimmed, ignoreCase = true) ||
            (queryDigits.isNotEmpty() && numberDigits.contains(queryDigits))
    if (!matchesName && !matchesNumber) return null

    val dedupeKey = "${displayName.lowercase(Locale.ROOT)}|${AndroidContactsResolver.normalizeLookupKey(number)}"
    if (!seenKeys.add(dedupeKey)) return null

    return readContactSummary(
        resources = resources,
        phoneNumber = number,
        displayName = displayName,
        columns = PHONE_COLUMNS,
    )
}

private fun Cursor.readFirstPhoneLookupMatch(
    resources: Resources,
    fallbackAddress: String,
): ContactSummary? {
    while (moveToNext()) {
        val displayName = getStringOrEmpty(PHONE_LOOKUP_COLUMNS.displayName).trim()
        if (displayName.isEmpty()) continue
        val number =
            getStringOrEmpty(PHONE_LOOKUP_COLUMNS.number)
                .trim()
                .ifEmpty { fallbackAddress }
        return readContactSummary(
            resources = resources,
            phoneNumber = number,
            displayName = displayName,
            columns = PHONE_LOOKUP_COLUMNS,
        )
    }
    return null
}

private fun Cursor.collectDirectPhoneMatches(resources: Resources): List<ContactSummary> {
    val numberIndex = getColumnIndex(PHONE_COLUMNS.number)
    if (numberIndex < 0) return emptyList()
    val results = ArrayList<ContactSummary>()
    val seenNumbers = HashSet<String>()
    while (moveToNext()) {
        val number = getStringOrEmpty(numberIndex).trim()
        if (number.isEmpty() || !seenNumbers.add(AndroidContactsResolver.normalizeLookupKey(number))) continue
        results +=
            readContactSummary(
                resources = resources,
                phoneNumber = number,
                columns = PHONE_COLUMNS,
            )
    }
    return results
}

private fun Cursor.collectContactPhoneMatches(
    resources: Resources,
    fallback: ContactSummaryFallback,
): List<ContactSummary> {
    val results = ArrayList<ContactSummary>()
    val seenNumbers = HashSet<String>()
    while (moveToNext()) {
        val number = getStringOrEmpty(PHONE_COLUMNS.number).trim()
        if (number.isEmpty() || !seenNumbers.add(AndroidContactsResolver.normalizeLookupKey(number))) continue
        results +=
            readContactSummary(
                resources = resources,
                phoneNumber = number,
                columns = PHONE_COLUMNS,
                fallback = fallback,
            )
    }
    return results
}

private fun Cursor.collectBatchPhoneMatches(
    resources: Resources,
    wantedKeys: Set<String>,
): Map<String, ContactSummary> {
    val matches = HashMap<String, ContactSummary>()
    while (moveToNext()) {
        val number = getStringOrEmpty(PHONE_COLUMNS.number).trim()
        if (number.isEmpty()) continue
        val key = AndroidContactsResolver.normalizeLookupKey(number)
        if (key !in wantedKeys || matches.containsKey(key)) continue
        val displayName = getStringOrEmpty(PHONE_COLUMNS.displayName).trim()
        if (displayName.isEmpty()) continue
        matches[key] =
            readContactSummary(
                resources = resources,
                phoneNumber = number,
                displayName = displayName,
                columns = PHONE_COLUMNS,
            )
    }
    return matches
}

private fun Cursor.collectAllContacts(
    resources: Resources,
    limit: Int,
): List<ContactSummary> {
    val results = ArrayList<ContactSummary>()
    val seenKeys = HashSet<String>()
    while (moveToNext() && results.size < limit) {
        val number = getStringOrEmpty(PHONE_COLUMNS.number).trim()
        if (number.isEmpty()) continue
        val displayName =
            getStringOrEmpty(PHONE_COLUMNS.displayName)
                .trim()
                .ifEmpty { number }
        val lookupKey = getStringOrEmpty(PHONE_COLUMNS.lookupKey).trim()
        val contactKey = lookupKey.ifEmpty { displayName.lowercase(Locale.ROOT) }
        val dedupeKey = "$contactKey|${AndroidContactsResolver.normalizeLookupKey(number)}"
        if (!seenKeys.add(dedupeKey)) continue
        results +=
            readContactSummary(
                resources = resources,
                phoneNumber = number,
                displayName = displayName,
                columns = PHONE_COLUMNS,
            )
    }
    results.sortWith(
        compareBy<ContactSummary>(
            { it.displayName.lowercase(Locale.ROOT) },
            { it.phoneNumber },
        ),
    )
    return results
}

private class AllContactsSnapshotCache {
    private data class Snapshot(
        val generation: Long,
        val requestedLimit: Int,
        val contacts: List<ContactSummary>,
    )

    private val lock = Any()
    private var snapshot: Snapshot? = null

    fun get(
        generation: Long,
        limit: Int,
    ): List<ContactSummary>? =
        synchronized(lock) {
            val cached = snapshot
            if (cached != null && cached.generation == generation && cached.requestedLimit >= limit) {
                if (cached.contacts.size <= limit) cached.contacts else cached.contacts.take(limit)
            } else {
                null
            }
        }

    fun put(
        generation: Long,
        limit: Int,
        contacts: List<ContactSummary>,
        currentGenerationProvider: () -> Long,
    ) {
        synchronized(lock) {
            if (currentGenerationProvider() != generation) return
            val existing = snapshot
            if (existing == null || existing.generation != generation || limit >= existing.requestedLimit) {
                snapshot = Snapshot(generation = generation, requestedLimit = limit, contacts = contacts)
            }
        }
    }

    fun invalidate() {
        synchronized(lock) {
            snapshot = null
        }
    }
}

private fun Context.queryAllContactsSafely(
    projection: Array<String>,
    limit: Int,
): List<ContactSummary>? =
    try {
        contentResolver
            .query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} COLLATE NOCASE ASC",
            )?.use { cursor ->
                cursor.collectAllContacts(resources, limit)
            }
    } catch (_: SecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: RuntimeException) {
        null
    }
