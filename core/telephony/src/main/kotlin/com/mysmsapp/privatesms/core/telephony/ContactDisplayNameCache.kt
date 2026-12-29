package com.mysmsapp.privatesms.core.telephony

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong

/**
 * Concurrency-safe, access-ordered LRU cache for contact display names keyed by normalized phone
 * address, synchronized with [AndroidContactsResolver.cacheGeneration] so contact changes invalidate
 * stale entries cleanly.
 *
 * Shared across telephony and feature ViewModels (e.g. Reminders, Scheduler) to avoid duplicating
 * contact display-name caching and permission-checked lookup logic.
 */
class ContactDisplayNameCache(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    init {
        require(maxEntries > 0) { "maxEntries must be positive" }
    }

    private val lock = Any()
    private val entries =
        object : LinkedHashMap<String, String?>(INITIAL_CAPACITY, LOAD_FACTOR, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String?>?): Boolean = size > maxEntries
        }
    private val trackedGeneration = AtomicLong(Long.MIN_VALUE)

    /**
     * Synchronizes the cache against [currentGeneration]. If the generation has changed, clears all
     * cached entries and updates the tracked generation.
     */
    fun syncGeneration(currentGeneration: Long) {
        if (trackedGeneration.get() == currentGeneration) return
        synchronized(lock) {
            if (trackedGeneration.get() != currentGeneration) {
                entries.clear()
                trackedGeneration.set(currentGeneration)
            }
        }
    }

    /**
     * Returns the cached display name for [key] if present, or `null` on a cache miss.
     * Note: a cached negative hit (`null` display name) is distinguished via [containsKey] or
     * [getOrDefault].
     */
    fun getIfPresent(key: String): CachedDisplayNameResult =
        synchronized(lock) {
            if (entries.containsKey(key)) {
                CachedDisplayNameResult.Hit(entries[key])
            } else {
                CachedDisplayNameResult.Miss
            }
        }

    /**
     * Stores [value] under [key] only if the tracked generation still equals [expectedGeneration].
     */
    fun putIfGenerationUnchanged(
        key: String,
        value: String?,
        expectedGeneration: Long,
    ) {
        synchronized(lock) {
            if (trackedGeneration.get() == expectedGeneration) {
                entries[key] = value
            }
        }
    }

    /**
     * Stores all [values] in a single critical section only if the tracked generation still equals
     * [expectedGeneration].
     */
    fun putAllIfGenerationUnchanged(
        values: Map<String, String?>,
        expectedGeneration: Long,
    ) {
        if (values.isEmpty()) return
        synchronized(lock) {
            if (trackedGeneration.get() == expectedGeneration) {
                entries.putAll(values)
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
            trackedGeneration.set(Long.MIN_VALUE)
        }
    }

    val size: Int
        get() = synchronized(lock) { entries.size }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 256
        private const val INITIAL_CAPACITY = 32
        private const val LOAD_FACTOR = 0.75f
    }
}

sealed interface CachedDisplayNameResult {
    data class Hit(
        val displayName: String?,
    ) : CachedDisplayNameResult

    data object Miss : CachedDisplayNameResult
}

/**
 * Resolves a recipient's display name with `READ_CONTACTS` permission checks, generation-aware LRU
 * caching via [displayNameCache], and optional per-emission deduplication via [emissionCache].
 *
 * Clears [displayNameCache] immediately if `READ_CONTACTS` permission has been revoked.
 */
fun ContactsResolver.resolveDisplayNameCached(
    address: String,
    displayNameCache: ContactDisplayNameCache,
    emissionCache: MutableMap<String, String?>? = null,
): String? {
    val trimmed = address.trim()
    if (trimmed.isEmpty()) return null
    val hasPermission = runCatching { hasReadContactsPermission() }.getOrDefault(false)
    if (!hasPermission) {
        displayNameCache.clear()
        return null
    }

    val generation = (this as? AndroidContactsResolver)?.cacheGeneration ?: 0L
    displayNameCache.syncGeneration(generation)

    val cacheKey = AndroidContactsResolver.normalizeLookupKey(trimmed)
    if (emissionCache != null && emissionCache.containsKey(cacheKey)) {
        return emissionCache[cacheKey]
    }

    when (val cached = displayNameCache.getIfPresent(cacheKey)) {
        is CachedDisplayNameResult.Hit -> {
            emissionCache?.put(cacheKey, cached.displayName)
            return cached.displayName
        }

        CachedDisplayNameResult.Miss -> Unit
    }

    val resolved =
        runCatching {
            lookupByPhoneNumber(trimmed)?.displayName?.trim()?.takeIf { it.isNotEmpty() }
        }.getOrNull()

    val stillHasPermission = runCatching { hasReadContactsPermission() }.getOrDefault(false)
    if (!stillHasPermission) {
        displayNameCache.clear()
        return null
    }

    displayNameCache.putIfGenerationUnchanged(
        key = cacheKey,
        value = resolved,
        expectedGeneration = generation,
    )
    emissionCache?.put(cacheKey, resolved)
    return resolved
}

/**
 * Batch-resolves recipient display names with at most two `READ_CONTACTS` permission checks per
 * call, generation-aware LRU caching via [displayNameCache], and chunked batch contact queries for
 * uncached keys.
 *
 * Clears [displayNameCache] and returns an empty map if `READ_CONTACTS` permission is denied or
 * revoked mid-lookup. Returned map is keyed by trimmed non-blank address for O(1) caller lookup.
 */
fun ContactsResolver.resolveDisplayNamesBatchCached(
    addresses: Collection<String>,
    displayNameCache: ContactDisplayNameCache,
): Map<String, String?> {
    val hasPermission = runCatching { hasReadContactsPermission() }.getOrDefault(false)
    if (!hasPermission) {
        displayNameCache.clear()
        return emptyMap()
    }
    if (addresses.isEmpty()) return emptyMap()

    val generation = (this as? AndroidContactsResolver)?.cacheGeneration ?: 0L
    displayNameCache.syncGeneration(generation)

    val trimmedToKey = LinkedHashMap<String, String>(addresses.size)
    val resolvedByKey = HashMap<String, String?>()
    val missedByKey = LinkedHashMap<String, String>()
    collectBatchLookupCandidates(
        addresses = addresses,
        displayNameCache = displayNameCache,
        trimmedToKey = trimmedToKey,
        resolvedByKey = resolvedByKey,
        missedByKey = missedByKey,
    )
    if (trimmedToKey.isEmpty()) return emptyMap()

    if (missedByKey.isNotEmpty()) {
        val batchResolved = runCatching { lookupBatchByPhoneNumbers(missedByKey.values) }.getOrNull()
        val stillHasPermission = runCatching { hasReadContactsPermission() }.getOrDefault(false)
        if (!stillHasPermission) {
            displayNameCache.clear()
            return emptyMap()
        }
        val newlyResolved = LinkedHashMap<String, String?>(missedByKey.size)
        for ((cacheKey, trimmed) in missedByKey) {
            val displayName =
                batchResolved
                    ?.get(trimmed)
                    ?.displayName
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
            newlyResolved[cacheKey] = displayName
            resolvedByKey[cacheKey] = displayName
        }
        displayNameCache.putAllIfGenerationUnchanged(newlyResolved, generation)
    }

    return LinkedHashMap<String, String?>(trimmedToKey.size).apply {
        for ((trimmed, cacheKey) in trimmedToKey) {
            put(trimmed, resolvedByKey[cacheKey])
        }
    }
}

private fun collectBatchLookupCandidates(
    addresses: Collection<String>,
    displayNameCache: ContactDisplayNameCache,
    trimmedToKey: MutableMap<String, String>,
    resolvedByKey: MutableMap<String, String?>,
    missedByKey: MutableMap<String, String>,
) {
    for (rawAddress in addresses) {
        val trimmed = rawAddress.trim()
        if (trimmed.isEmpty() || trimmedToKey.containsKey(trimmed)) continue
        val cacheKey = AndroidContactsResolver.normalizeLookupKey(trimmed)
        trimmedToKey[trimmed] = cacheKey
        if (resolvedByKey.containsKey(cacheKey) || missedByKey.containsKey(cacheKey)) continue
        when (val cached = displayNameCache.getIfPresent(cacheKey)) {
            is CachedDisplayNameResult.Hit -> resolvedByKey[cacheKey] = cached.displayName
            CachedDisplayNameResult.Miss -> missedByKey[cacheKey] = trimmed
        }
    }
}

/**
 * Tracks `READ_CONTACTS` permission transitions across reactive UI streams, clearing
 * [displayNameCache] immediately on revocation and bumping [refreshTrigger] so contact display
 * names re-resolve without stale data.
 */
class ContactsPermissionRefreshTracker(
    private val contactsResolver: ContactsResolver,
    private val displayNameCache: ContactDisplayNameCache,
) {
    private val _refreshTrigger = MutableStateFlow(0)
    val refreshTrigger: StateFlow<Int> = _refreshTrigger.asStateFlow()

    @Volatile
    private var lastObservedContactsPermission: Boolean? = null

    fun recordCurrentPermission(): Boolean {
        val hasPermission = hasReadContactsPermissionSafely()
        lastObservedContactsPermission = hasPermission
        return hasPermission
    }

    fun syncPermissionIfChanged(): Boolean {
        val hasPermission = hasReadContactsPermissionSafely()
        val previous = lastObservedContactsPermission
        if (previous != null && previous != hasPermission) {
            lastObservedContactsPermission = hasPermission
            if (!hasPermission) {
                displayNameCache.clear()
            }
            _refreshTrigger.update { it + 1 }
            return true
        }
        return false
    }

    fun invalidateAndRefresh() {
        displayNameCache.clear()
        _refreshTrigger.update { it + 1 }
    }

    private fun hasReadContactsPermissionSafely(): Boolean =
        runCatching { contactsResolver.hasReadContactsPermission() }.getOrDefault(false)
}
