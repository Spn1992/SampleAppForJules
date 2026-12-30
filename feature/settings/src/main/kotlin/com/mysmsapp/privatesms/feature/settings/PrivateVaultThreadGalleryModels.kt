package com.mysmsapp.privatesms.feature.settings

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import com.mysmsapp.privatesms.core.model.EncryptedAttachmentMetadata
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.regex.Pattern
import kotlin.math.max

internal const val VAULT_GALLERY_THUMBNAIL_MAX_DIMENSION_PX = 480

private const val GALLERY_BYTES_PER_KIB = 1024
private const val GALLERY_FALLBACK_BYTES_PER_PIXEL = 4
private const val GALLERY_MIN_CACHE_KIB = 2 * 1024
private const val GALLERY_MAX_CACHE_KIB = 12 * 1024
private const val GALLERY_HEAP_FRACTION_DIVISOR = 20L
private const val GALLERY_MAX_SINGLE_ENTRY_DIVISOR = 4
private const val GALLERY_DEFAULT_MAX_CONCURRENT_DECODES = 2
private const val GALLERY_SNIPPET_MAX_CHARS = 120

internal enum class PrivateVaultGalleryTab {
    MEDIA,
    FILES,
    LINKS,
}

@Immutable
internal data class PrivateVaultGalleryMediaItem(
    val messageMetaId: Long,
    val attachmentIndex: Int,
    val attachment: VaultAttachmentMetadata,
    val timestampMillis: Long,
    val displayName: String,
    val caption: String?,
) {
    val stableKey: String
        get() = "media_${messageMetaId}_${attachmentIndex}_${attachment.encryptedAttachment?.relativeFilePath.orEmpty()}"

    val isVideo: Boolean
        get() = attachment.isVideoAttachment
}

@Immutable
internal data class PrivateVaultGalleryFileItem(
    val messageMetaId: Long,
    val attachmentIndex: Int,
    val attachment: VaultAttachmentMetadata,
    val timestampMillis: Long,
    val displayName: String,
    val mimeType: String,
    val byteSize: Long?,
) {
    val stableKey: String
        get() = "file_${messageMetaId}_${attachmentIndex}_${attachment.encryptedAttachment?.relativeFilePath.orEmpty()}"
}

@Immutable
internal data class PrivateVaultGalleryLinkItem(
    val messageMetaId: Long,
    val linkIndex: Int,
    val rawUrl: String,
    val normalizedUrl: String,
    val displayUrl: String,
    val timestampMillis: Long,
    val messageSnippet: String?,
) {
    val stableKey: String
        get() = "link_${messageMetaId}_${linkIndex}_$normalizedUrl"
}

@Immutable
internal data class PrivateVaultThreadGalleryContent(
    val media: List<PrivateVaultGalleryMediaItem> = emptyList(),
    val files: List<PrivateVaultGalleryFileItem> = emptyList(),
    val links: List<PrivateVaultGalleryLinkItem> = emptyList(),
)

/**
 * Deterministic, 100% offline, in-memory extractor that projects a Private Vault thread's
 * [PrivateVaultConversationItem] list into newest-first Media, Files, and Links collections.
 *
 * Performs zero network calls, zero DNS lookups, and zero disk writes.
 */
internal object PrivateVaultThreadGalleryExtractor {
    private val ignoredFileMimeTypes = setOf("application/smil")
    private const val PREFIX = """(?:^|[\s(\["'<:=])"""
    private const val USERINFO = """(?:[^\s@/?#<>()\[\]"']{1,128}@)?"""
    private const val HOST_LABEL = """[\p{L}\p{N}](?:[\p{L}\p{N}-]{0,61}[\p{L}\p{N}])?"""
    private const val TLD = """(?:xn--[a-z0-9-]{2,59}|\p{L}{2,24})"""
    private const val IPV6_HOST = """\[[0-9a-f:.]+\]"""
    private const val OPTIONAL_PORT_AND_PATH = """(?::\d{1,5})?(?:/[^\s<>()\[\]"']*)?"""

    private val URL_TOKEN_PATTERN: Pattern =
        Pattern.compile(
            """($PREFIX)(https?://$USERINFO(?:$HOST_LABEL(?:\.$HOST_LABEL)+|$IPV6_HOST)$OPTIONAL_PORT_AND_PATH""" +
                """|www\.(?:$HOST_LABEL\.)+$TLD$OPTIONAL_PORT_AND_PATH""" +
                """|(?:$HOST_LABEL\.)+$TLD/[^\s<>()\[\]"']+)""",
            Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CHARACTER_CLASS,
        )

    private val WHITESPACE_REGEX = Regex("\\s+")
    private val TRAILING_PUNCTUATION = setOf('.', ',', ';', ':', '!', '?', ']', '}', '\'', '"')
    private val SHORT_DATE_FORMATTERS = ConcurrentHashMap<Locale, DateTimeFormatter>()

    private data class FallbackAttachmentNames(
        val photo: String,
        val video: String,
        val file: String,
    )

    fun extract(
        messages: List<PrivateVaultConversationItem>,
        fallbackPhotoName: String = "Encrypted photo",
        fallbackFileName: String = "Encrypted file",
        fallbackVideoName: String = "Encrypted video",
    ): PrivateVaultThreadGalleryContent {
        if (messages.isEmpty()) return PrivateVaultThreadGalleryContent()
        val ordered = orderMessagesNewestFirst(messages)
        val media = ArrayList<PrivateVaultGalleryMediaItem>()
        val files = ArrayList<PrivateVaultGalleryFileItem>()
        val links = ArrayList<PrivateVaultGalleryLinkItem>()
        val fallbackNames =
            FallbackAttachmentNames(
                photo = fallbackPhotoName,
                video = fallbackVideoName,
                file = fallbackFileName,
            )

        for (item in ordered) {
            extractAttachmentsForMessage(
                item = item,
                fallbackNames = fallbackNames,
                mediaOut = media,
                filesOut = files,
            )
            extractLinksForMessage(
                item = item,
                linksOut = links,
            )
        }

        return PrivateVaultThreadGalleryContent(
            media = media,
            files = files,
            links = links,
        )
    }

    private fun extractAttachmentsForMessage(
        item: PrivateVaultConversationItem,
        fallbackNames: FallbackAttachmentNames,
        mediaOut: MutableList<PrivateVaultGalleryMediaItem>,
        filesOut: MutableList<PrivateVaultGalleryFileItem>,
    ) {
        val messageMetaId = item.meta.messageMetaId
        val timestampMillis = item.timestampMillis
        val caption = item.bodyText.trim().takeIf { it.isNotEmpty() }

        item.attachments.forEachIndexed { index, attachment ->
            val normalizedMime =
                attachment.mimeType
                    .substringBefore(';')
                    .trim()
                    .lowercase(Locale.ROOT)
            when {
                attachment.isImageAttachment || attachment.isVideoAttachment -> {
                    val defaultName =
                        if (attachment.isVideoAttachment) fallbackNames.video else fallbackNames.photo
                    val name = attachment.displayName?.trim()?.takeIf { it.isNotEmpty() } ?: defaultName
                    mediaOut +=
                        PrivateVaultGalleryMediaItem(
                            messageMetaId = messageMetaId,
                            attachmentIndex = index,
                            attachment = attachment,
                            timestampMillis = timestampMillis,
                            displayName = name,
                            caption = caption,
                        )
                }

                normalizedMime.isNotBlank() && normalizedMime !in ignoredFileMimeTypes -> {
                    val name = attachment.displayName?.trim()?.takeIf { it.isNotEmpty() } ?: fallbackNames.file
                    filesOut +=
                        PrivateVaultGalleryFileItem(
                            messageMetaId = messageMetaId,
                            attachmentIndex = index,
                            attachment = attachment,
                            timestampMillis = timestampMillis,
                            displayName = name,
                            mimeType = attachment.mimeType,
                            byteSize = attachment.byteSize,
                        )
                }
            }
        }
    }

    private fun extractLinksForMessage(
        item: PrivateVaultConversationItem,
        linksOut: MutableList<PrivateVaultGalleryLinkItem>,
    ) {
        val searchableText =
            listOfNotNull(
                item.subject?.trim()?.takeIf { it.isNotEmpty() },
                item.bodyText.trim().takeIf { it.isNotEmpty() },
            ).joinToString(separator = "\n")
        if (searchableText.isEmpty()) return

        val extractedUrls = extractUrlsOffline(searchableText)
        if (extractedUrls.isEmpty()) return

        val snippet =
            searchableText
                .replace(WHITESPACE_REGEX, " ")
                .take(GALLERY_SNIPPET_MAX_CHARS)
                .takeIf { it.isNotBlank() }
        extractedUrls.forEachIndexed { linkIndex, extracted ->
            linksOut +=
                PrivateVaultGalleryLinkItem(
                    messageMetaId = item.meta.messageMetaId,
                    linkIndex = linkIndex,
                    rawUrl = extracted.rawUrl,
                    normalizedUrl = extracted.normalizedUrl,
                    displayUrl = extracted.displayUrl,
                    timestampMillis = item.timestampMillis,
                    messageSnippet = snippet,
                )
        }
    }

    internal data class ExtractedOfflineUrl(
        val rawUrl: String,
        val normalizedUrl: String,
        val displayUrl: String,
    )

    internal fun extractUrlsOffline(text: String): List<ExtractedOfflineUrl> {
        if (text.isBlank() || !mayContainUrlToken(text)) return emptyList()
        val matcher = URL_TOKEN_PATTERN.matcher(text)
        val seenNormalized = HashSet<String>()
        val results = ArrayList<ExtractedOfflineUrl>()
        while (matcher.find()) {
            val rawCandidate = matcher.group(2) ?: continue
            val urlStart = matcher.start(2)
            // Guard against email addresses (e.g., user@example.com/path) when no explicit http(s) scheme is present.
            if (urlStart > 0 && text[urlStart - 1] == '@') continue
            val trimmed = trimTrailingUrlPunctuation(rawCandidate)
            if (trimmed.isEmpty()) continue
            val normalized = normalizeOfflineUrl(trimmed)
            val dedupeKey = normalized.lowercase(Locale.ROOT)
            if (seenNormalized.add(dedupeKey)) {
                results +=
                    ExtractedOfflineUrl(
                        rawUrl = trimmed,
                        normalizedUrl = normalized,
                        displayUrl = trimmed,
                    )
            }
        }
        return results
    }

    private fun mayContainUrlToken(text: String): Boolean = text.contains('.') || text.contains("://")

    private fun normalizeOfflineUrl(trimmed: String): String {
        val hasScheme =
            trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true)
        return if (hasScheme) trimmed else "https://$trimmed"
    }

    internal fun formatShortDate(
        timestampMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String {
        if (timestampMillis <= 0L) return ""
        val formatter =
            SHORT_DATE_FORMATTERS.computeIfAbsent(locale) { targetLocale ->
                DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(targetLocale)
            }
        return runCatching {
            Instant.ofEpochMilli(timestampMillis).atZone(zoneId).format(formatter)
        }.getOrDefault("")
    }

    private fun trimTrailingUrlPunctuation(raw: String): String {
        var end = raw.length
        while (end > 0) {
            val lastChar = raw[end - 1]
            if (lastChar in TRAILING_PUNCTUATION) {
                end -= 1
            } else if (lastChar == ')') {
                val slice = raw.substring(0, end)
                val openCount = slice.count { it == '(' }
                val closeCount = slice.count { it == ')' }
                if (closeCount > openCount) {
                    end -= 1
                } else {
                    break
                }
            } else {
                break
            }
        }
        return raw.substring(0, end)
    }

    private fun orderMessagesNewestFirst(messages: List<PrivateVaultConversationItem>): List<PrivateVaultConversationItem> {
        if (messages.size <= 1) return messages
        var isDescending = true
        var isStrictlyAscending = true
        for (index in 1 until messages.size) {
            val cmp = compareMessageOrder(messages[index - 1], messages[index])
            if (cmp < 0) isDescending = false
            if (cmp >= 0) isStrictlyAscending = false
            if (!isDescending && !isStrictlyAscending) break
        }
        return when {
            isDescending -> messages
            isStrictlyAscending -> messages.asReversed()
            else ->
                messages.sortedWith(
                    compareByDescending<PrivateVaultConversationItem> { it.timestampMillis }
                        .thenByDescending { it.meta.messageMetaId },
                )
        }
    }

    private fun compareMessageOrder(
        a: PrivateVaultConversationItem,
        b: PrivateVaultConversationItem,
    ): Int {
        val tsCmp = a.timestampMillis.compareTo(b.timestampMillis)
        return if (tsCmp != 0) tsCmp else a.meta.messageMetaId.compareTo(b.meta.messageMetaId)
    }
}

internal object PrivateVaultThreadGalleryFilterHelpers {
    fun filterMedia(
        items: List<PrivateVaultGalleryMediaItem>,
        query: String,
    ): List<PrivateVaultGalleryMediaItem> {
        val normalized = query.trim()
        if (normalized.isEmpty()) return items
        return items.filter { item ->
            item.displayName.contains(normalized, ignoreCase = true) ||
                item.attachment.mimeType.contains(normalized, ignoreCase = true) ||
                item.caption?.contains(normalized, ignoreCase = true) == true
        }
    }

    fun filterFiles(
        items: List<PrivateVaultGalleryFileItem>,
        query: String,
    ): List<PrivateVaultGalleryFileItem> {
        val normalized = query.trim()
        if (normalized.isEmpty()) return items
        return items.filter { item ->
            item.displayName.contains(normalized, ignoreCase = true) ||
                item.mimeType.contains(normalized, ignoreCase = true)
        }
    }

    fun filterLinks(
        items: List<PrivateVaultGalleryLinkItem>,
        query: String,
    ): List<PrivateVaultGalleryLinkItem> {
        val normalized = query.trim()
        if (normalized.isEmpty()) return items
        return items.filter { item ->
            item.displayUrl.contains(normalized, ignoreCase = true) ||
                item.rawUrl.contains(normalized, ignoreCase = true) ||
                item.normalizedUrl.contains(normalized, ignoreCase = true) ||
                item.messageSnippet?.contains(normalized, ignoreCase = true) == true
        }
    }
}

internal data class CachedGalleryThumbnailEntry(
    val decoded: DecodedVaultBitmap?,
) {
    val isNegative: Boolean
        get() = decoded == null
}

/**
 * Dialog-scoped bounded in-memory LRU cache for decrypted Private Vault gallery thumbnails.
 *
 * - Enforces a KiB memory budget and caps single-entry size.
 * - Limits concurrent background decodes via a [Semaphore] on [decodeDispatcher].
 * - Negative-caches missing or corrupt `.tink` failures so they are not repeatedly retried.
 * - Keeps strong bitmap ownership bounded strictly to active [LruCache] entries (dropping evicted
 *   entries without calling `Bitmap.recycle()` during eviction so Compose cannot draw a recycled
 *   bitmap while a tile is still mounted), while maintaining a weak-reference session registry so
 *   [clearAndRecycle] deterministically recycles all live session bitmaps on dialog dismissal or
 *   vault lock.
 */
internal class PrivateVaultGalleryThumbnailCache(
    val maxSizeKiB: Int = defaultGalleryBudgetKiB(),
    maxConcurrentDecodes: Int = GALLERY_DEFAULT_MAX_CONCURRENT_DECODES,
    private val decodeDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val entrySizeKiBEstimator: (CachedGalleryThumbnailEntry) -> Int = ::estimateEntryKiB,
) {
    private val safeMaxSizeKiB = max(1, maxSizeKiB)
    private val decodeSemaphore = Semaphore(permits = max(1, maxConcurrentDecodes))
    private val cacheLock = Any()
    private val sessionGeneration = AtomicLong(0L)
    private val strongCachedBitmaps = HashMap<VaultPhotoThumbnailCacheKey, Bitmap>()
    private val sessionBitmaps = WeakHashMap<Bitmap, Boolean>()

    private val cache =
        object : LruCache<VaultPhotoThumbnailCacheKey, CachedGalleryThumbnailEntry>(safeMaxSizeKiB) {
            override fun sizeOf(
                key: VaultPhotoThumbnailCacheKey,
                value: CachedGalleryThumbnailEntry,
            ): Int = max(1, entrySizeKiBEstimator(value))

            override fun entryRemoved(
                evicted: Boolean,
                key: VaultPhotoThumbnailCacheKey,
                oldValue: CachedGalleryThumbnailEntry,
                newValue: CachedGalleryThumbnailEntry?,
            ) {
                // Drop evicted/removed entries from strong tracking without calling Bitmap.recycle()
                // so Compose cannot observe a recycled bitmap while a tile is still mounted.
                val replacementBitmap = newValue?.decoded?.bitmap
                if (replacementBitmap == null) {
                    strongCachedBitmaps.remove(key)
                } else {
                    strongCachedBitmaps[key] = replacementBitmap
                }
            }
        }

    val sizeKiB: Int
        get() = synchronized(cacheLock) { cache.size() }

    val maxEntryKiB: Int
        get() = max(1, safeMaxSizeKiB / GALLERY_MAX_SINGLE_ENTRY_DIVISOR)

    val trackedBitmapCount: Int
        get() = synchronized(cacheLock) { strongCachedBitmaps.size }

    fun get(key: VaultPhotoThumbnailCacheKey): CachedGalleryThumbnailEntry? =
        synchronized(cacheLock) {
            val entry = cache.get(key)
            if (entry?.decoded?.bitmap?.isRecycled == true) {
                cache.remove(key)
                null
            } else {
                entry
            }
        }

    /**
     * Evicts the cached entry (including negative-cached failures) for [metadata] and
     * [maxDimensionPx] under [cacheLock] so a subsequent [getOrLoad] call retries decryption.
     */
    fun evict(
        metadata: EncryptedAttachmentMetadata,
        maxDimensionPx: Int = VAULT_GALLERY_THUMBNAIL_MAX_DIMENSION_PX,
    ): Boolean {
        val key = VaultPhotoThumbnailMemoryCache.buildCacheKey(metadata, maxDimensionPx)
        return synchronized(cacheLock) {
            cache.remove(key) != null
        }
    }

    suspend fun getOrLoad(
        metadata: EncryptedAttachmentMetadata,
        maxDimensionPx: Int = VAULT_GALLERY_THUMBNAIL_MAX_DIMENSION_PX,
        isAllowed: () -> Boolean = { true },
        decode: suspend (EncryptedAttachmentMetadata, Int) -> DecodedVaultBitmap?,
    ): ImageBitmap? {
        if (!isAllowed()) return null
        val key = VaultPhotoThumbnailMemoryCache.buildCacheKey(metadata, maxDimensionPx)
        get(key)?.let { cached ->
            return cached.decoded?.imageBitmap
        }
        val startGeneration = sessionGeneration.get()
        return decodeSemaphore.withPermit {
            if (!isSessionActive(startGeneration, isAllowed)) {
                return@withPermit null
            }
            get(key)?.let { cached ->
                return@withPermit cached.decoded?.imageBitmap
            }
            val decoded =
                withContext(decodeDispatcher) {
                    if (isSessionActive(startGeneration, isAllowed)) {
                        decode(metadata, key.maxDimensionPx)
                    } else {
                        null
                    }
                }
            commitDecodedResult(
                key = key,
                decoded = decoded,
                startGeneration = startGeneration,
                isAllowed = isAllowed,
            )
        }
    }

    private fun isSessionActive(
        startGeneration: Long,
        isAllowed: () -> Boolean,
    ): Boolean = isAllowed() && sessionGeneration.get() == startGeneration

    private fun commitDecodedResult(
        key: VaultPhotoThumbnailCacheKey,
        decoded: DecodedVaultBitmap?,
        startGeneration: Long,
        isAllowed: () -> Boolean,
    ): ImageBitmap? {
        var shouldReleaseLateDecode = false
        val committed =
            synchronized(cacheLock) {
                if (!isSessionActive(startGeneration, isAllowed)) {
                    shouldReleaseLateDecode = true
                    false
                } else {
                    if (decoded != null) {
                        sessionBitmaps[decoded.bitmap] = true
                    }
                    val entry = CachedGalleryThumbnailEntry(decoded)
                    val entryKiB = max(1, entrySizeKiBEstimator(entry))
                    if (decoded == null) {
                        cache.put(key, entry)
                    } else if (entryKiB <= maxEntryKiB) {
                        strongCachedBitmaps[key] = decoded.bitmap
                        cache.put(key, entry)
                    }
                    true
                }
            }
        if (shouldReleaseLateDecode) {
            decoded?.release()
            return null
        }
        return if (committed) decoded?.imageBitmap else null
    }

    /**
     * Evicts all cached entries, invalidates any in-flight decodes, and deterministically recycles
     * every live decoded native [android.graphics.Bitmap] held by this gallery session.
     */
    fun clearAndRecycle() {
        val bitmapsToRecycle = LinkedHashSet<Bitmap>()
        synchronized(cacheLock) {
            sessionGeneration.incrementAndGet()
            bitmapsToRecycle.addAll(strongCachedBitmaps.values)
            sessionBitmaps.keys.filterNotNullTo(bitmapsToRecycle)
            cache.evictAll()
            strongCachedBitmaps.clear()
            sessionBitmaps.clear()
        }
        for (bitmap in bitmapsToRecycle) {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }

    companion object {
        internal fun estimateEntryKiB(entry: CachedGalleryThumbnailEntry): Int {
            val imageBitmap = entry.decoded?.imageBitmap ?: return 1
            val bytes =
                runCatching { imageBitmap.asAndroidBitmap().allocationByteCount }
                    .getOrElse { imageBitmap.width * imageBitmap.height * GALLERY_FALLBACK_BYTES_PER_PIXEL }
            return max(1, bytes / GALLERY_BYTES_PER_KIB)
        }

        internal fun defaultGalleryBudgetKiB(): Int {
            val heapFractionKiB =
                (Runtime.getRuntime().maxMemory() / GALLERY_BYTES_PER_KIB.toLong() / GALLERY_HEAP_FRACTION_DIVISOR)
                    .toInt()
            return heapFractionKiB.coerceIn(GALLERY_MIN_CACHE_KIB, GALLERY_MAX_CACHE_KIB)
        }
    }
}
