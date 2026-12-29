package com.mysmsapp.privatesms.feature.settings

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.util.LruCache
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.OpenInFull
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.designsystem.localizedAttachmentMediaLabel
import com.mysmsapp.privatesms.core.designsystem.localizedAttachmentSize
import com.mysmsapp.privatesms.core.model.EncryptedAttachmentMetadata
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max

internal const val VAULT_PHOTO_THUMBNAIL_MAX_DIMENSION_PX = 640
internal val VAULT_INLINE_THUMBNAIL_HEIGHT = 172.dp

private const val BYTES_PER_KIB = 1024
private const val FALLBACK_BYTES_PER_PIXEL = 4
private const val MIN_THUMBNAIL_CACHE_KIB = 4 * 1024
private const val MAX_THUMBNAIL_CACHE_KIB = 16 * 1024
private const val HEAP_MEMORY_FRACTION_DIVISOR = 16L
private const val MAX_SINGLE_ENTRY_BUDGET_DIVISOR = 4
private const val DEFAULT_MAX_CONCURRENT_DECODES = 2
private const val EXPAND_BADGE_BACKGROUND_ALPHA = 0.78f
private val EXPAND_BADGE_PADDING = 8.dp
private val EXPAND_BADGE_SIZE = 28.dp
private val EXPAND_BADGE_ICON_SIZE = 16.dp
private val LOADING_PLACEHOLDER_ICON_SIZE = 28.dp
private const val FALLBACK_SURFACE_ALPHA = 0.65f

internal data class VaultPhotoThumbnailCacheKey(
    val relativeFilePath: String,
    val ciphertextSha256: String,
    val maxDimensionPx: Int,
) {
    init {
        require(maxDimensionPx >= 1) { "maxDimensionPx must be >= 1" }
    }
}

/**
 * Wraps a cached thumbnail [ImageBitmap] or a negative-result marker (`imageBitmap == null`)
 * so missing or corrupted encrypted attachments do not trigger repeated decryption attempts
 * during the current unlock session.
 */
internal data class CachedVaultThumbnailEntry(
    val imageBitmap: ImageBitmap?,
) {
    val isNegative: Boolean
        get() = imageBitmap == null
}

/**
 * Bounded, session-scoped in-memory LRU cache for decrypted Private Vault photo thumbnails.
 *
 * - Enforces a KiB memory budget derived from heap size and caps individual entry sizes.
 * - Limits concurrent background decodes on [decodeDispatcher] via a [Semaphore].
 * - Caches negative decode failures for the current unlock session.
 * - Never writes cleartext bytes to disk and never calls `Bitmap.recycle()` on eviction so
 *   Compose cannot observe a recycled bitmap while drawing.
 */
internal class VaultPhotoThumbnailMemoryCache(
    val maxSizeKiB: Int = defaultThumbnailBudgetKiB(),
    maxConcurrentDecodes: Int = DEFAULT_MAX_CONCURRENT_DECODES,
    private val decodeDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val entrySizeKiBEstimator: (CachedVaultThumbnailEntry) -> Int = ::estimateEntryKiB,
) {
    private val safeMaxSizeKiB = max(1, maxSizeKiB)
    private val safeMaxConcurrentDecodes = max(1, maxConcurrentDecodes)
    private val decodeSemaphore = Semaphore(permits = safeMaxConcurrentDecodes)
    private val cacheLock = Any()
    private val sessionGeneration = AtomicLong(0L)

    private val cache =
        object : LruCache<VaultPhotoThumbnailCacheKey, CachedVaultThumbnailEntry>(safeMaxSizeKiB) {
            override fun sizeOf(
                key: VaultPhotoThumbnailCacheKey,
                value: CachedVaultThumbnailEntry,
            ): Int = max(1, entrySizeKiBEstimator(value))
        }

    val sizeKiB: Int
        get() = cache.size()

    val maxEntryKiB: Int
        get() = max(1, safeMaxSizeKiB / MAX_SINGLE_ENTRY_BUDGET_DIVISOR)

    fun get(key: VaultPhotoThumbnailCacheKey): CachedVaultThumbnailEntry? = cache.get(key)

    fun put(
        key: VaultPhotoThumbnailCacheKey,
        imageBitmap: ImageBitmap?,
    ): Boolean {
        val entry = CachedVaultThumbnailEntry(imageBitmap)
        val entryKiB = max(1, entrySizeKiBEstimator(entry))
        if (imageBitmap != null && entryKiB > maxEntryKiB) {
            return false
        }
        cache.put(key, entry)
        return true
    }

    suspend fun getOrLoad(
        metadata: EncryptedAttachmentMetadata,
        maxDimensionPx: Int = VAULT_PHOTO_THUMBNAIL_MAX_DIMENSION_PX,
        isAllowed: () -> Boolean = { true },
        decode: suspend (EncryptedAttachmentMetadata, Int) -> DecodedVaultBitmap?,
    ): ImageBitmap? {
        if (!isAllowed()) return null
        val key = buildCacheKey(metadata = metadata, maxDimensionPx = maxDimensionPx)
        cache.get(key)?.let { cached ->
            return cached.imageBitmap
        }
        val startGeneration = sessionGeneration.get()
        return decodeSemaphore.withPermit {
            if (!isAllowed() || sessionGeneration.get() != startGeneration) {
                return@withPermit null
            }
            cache.get(key)?.let { cached ->
                return@withPermit cached.imageBitmap
            }
            val decoded =
                withContext(decodeDispatcher) {
                    if (!isAllowed() || sessionGeneration.get() != startGeneration) {
                        null
                    } else {
                        decode(metadata, key.maxDimensionPx)
                    }
                }
            val imageBitmap = decoded?.imageBitmap
            val committed =
                synchronized(cacheLock) {
                    if (!isAllowed() || sessionGeneration.get() != startGeneration) {
                        false
                    } else {
                        put(key = key, imageBitmap = imageBitmap)
                        true
                    }
                }
            if (!committed) {
                return@withPermit null
            }
            imageBitmap
        }
    }

    fun evictAll() {
        synchronized(cacheLock) {
            sessionGeneration.incrementAndGet()
            cache.evictAll()
        }
    }

    fun handleTrimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            evictAll()
        }
    }

    companion object {
        internal fun buildCacheKey(
            metadata: EncryptedAttachmentMetadata,
            maxDimensionPx: Int,
        ): VaultPhotoThumbnailCacheKey =
            VaultPhotoThumbnailCacheKey(
                relativeFilePath = metadata.relativeFilePath,
                ciphertextSha256 = metadata.ciphertextSha256,
                maxDimensionPx = max(1, maxDimensionPx),
            )

        internal fun estimateEntryKiB(entry: CachedVaultThumbnailEntry): Int {
            val bitmap = entry.imageBitmap ?: return 1
            val bytes =
                runCatching { bitmap.asAndroidBitmap().allocationByteCount }
                    .getOrElse { bitmap.width * bitmap.height * FALLBACK_BYTES_PER_PIXEL }
            return max(1, bytes / BYTES_PER_KIB)
        }

        internal fun defaultThumbnailBudgetKiB(): Int {
            val heapFractionKiB =
                (Runtime.getRuntime().maxMemory() / BYTES_PER_KIB.toLong() / HEAP_MEMORY_FRACTION_DIVISOR)
                    .toInt()
            return heapFractionKiB.coerceIn(MIN_THUMBNAIL_CACHE_KIB, MAX_THUMBNAIL_CACHE_KIB)
        }
    }
}

internal object VaultPhotoThumbnailCache {
    private val store = VaultPhotoThumbnailMemoryCache()
    private val erasureListenerRegistered = AtomicBoolean(false)
    private val lockListenerRegistered = AtomicBoolean(false)
    private val registeredTrimCallbackContexts =
        Collections.newSetFromMap(WeakHashMap<Context, Boolean>())

    private val memoryCallbacks =
        object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) {
                store.handleTrimMemory(level)
            }

            override fun onConfigurationChanged(newConfig: Configuration) = Unit

            @Deprecated("Deprecated in Java")
            override fun onLowMemory() {
                store.evictAll()
            }
        }

    val sizeKiB: Int
        get() = store.sizeKiB

    fun registerMemoryTrimCallbackIfNeeded(context: Context) {
        ensureListenersRegistered()
        val appContext = context.applicationContext ?: return
        val shouldRegister =
            synchronized(registeredTrimCallbackContexts) {
                registeredTrimCallbackContexts.add(appContext)
            }
        if (shouldRegister) {
            runCatching {
                appContext.registerComponentCallbacks(memoryCallbacks)
            }.getOrNull()
        }
    }

    fun getCached(
        metadata: EncryptedAttachmentMetadata,
        maxDimensionPx: Int = VAULT_PHOTO_THUMBNAIL_MAX_DIMENSION_PX,
    ): CachedVaultThumbnailEntry? = store.get(VaultPhotoThumbnailMemoryCache.buildCacheKey(metadata, maxDimensionPx))

    suspend fun getOrLoad(
        metadata: EncryptedAttachmentMetadata,
        maxDimensionPx: Int = VAULT_PHOTO_THUMBNAIL_MAX_DIMENSION_PX,
        isAllowed: () -> Boolean = { true },
        decode: suspend (EncryptedAttachmentMetadata, Int) -> DecodedVaultBitmap?,
    ): ImageBitmap? {
        ensureListenersRegistered()
        return store.getOrLoad(
            metadata = metadata,
            maxDimensionPx = maxDimensionPx,
            isAllowed = isAllowed,
            decode = decode,
        )
    }

    fun handleTrimMemory(level: Int) {
        store.handleTrimMemory(level)
    }

    fun evictAll() {
        store.evictAll()
    }

    private fun ensureListenersRegistered() {
        if (erasureListenerRegistered.compareAndSet(false, true)) {
            DatabaseDataErasureNotifier.registerListener {
                store.evictAll()
            }
        }
        if (lockListenerRegistered.compareAndSet(false, true)) {
            VaultAuthSessionManager.registerLockListener {
                store.evictAll()
            }
        }
    }
}

internal sealed interface VaultThumbnailLoadState {
    data object Loading : VaultThumbnailLoadState

    data class Loaded(
        val imageBitmap: ImageBitmap,
    ) : VaultThumbnailLoadState

    data object Failed : VaultThumbnailLoadState
}

@Composable
internal fun rememberVaultThumbnailState(
    metadata: EncryptedAttachmentMetadata?,
    onLoadVaultThumbnail: (suspend (EncryptedAttachmentMetadata, Int) -> ImageBitmap?)?,
): VaultThumbnailLoadState {
    if (metadata == null || onLoadVaultThumbnail == null) {
        return VaultThumbnailLoadState.Failed
    }
    val state by produceState<VaultThumbnailLoadState>(
        initialValue = VaultThumbnailLoadState.Loading,
        key1 = metadata.relativeFilePath,
        key2 = metadata.ciphertextSha256,
        key3 = onLoadVaultThumbnail,
    ) {
        value = VaultThumbnailLoadState.Loading
        val loaded = onLoadVaultThumbnail(metadata, VAULT_PHOTO_THUMBNAIL_MAX_DIMENSION_PX)
        value =
            if (loaded != null) {
                VaultThumbnailLoadState.Loaded(loaded)
            } else {
                VaultThumbnailLoadState.Failed
            }
    }
    return state
}

@Composable
internal fun VaultInlinePhotoThumbnailBox(
    state: VaultThumbnailLoadState,
    imageContentDescription: String?,
    loadingContentDescription: String?,
    showExpandBadge: Boolean,
    imageTestTag: String,
    loadingTestTag: String,
    modifier: Modifier = Modifier,
    expandBadgeTestTag: String? = null,
) {
    val colors = MaterialTheme.colorScheme
    when (state) {
        is VaultThumbnailLoadState.Loaded -> {
            Box(
                modifier =
                    modifier
                        .fillMaxWidth()
                        .height(VAULT_INLINE_THUMBNAIL_HEIGHT)
                        .clip(MaterialTheme.shapes.medium),
            ) {
                Image(
                    bitmap = state.imageBitmap,
                    contentDescription = imageContentDescription,
                    contentScale = ContentScale.Crop,
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .testTag(imageTestTag),
                )
                if (showExpandBadge) {
                    Surface(
                        color = colors.inverseSurface.copy(alpha = EXPAND_BADGE_BACKGROUND_ALPHA),
                        shape = CircleShape,
                        modifier =
                            Modifier
                                .align(Alignment.BottomEnd)
                                .padding(EXPAND_BADGE_PADDING)
                                .size(EXPAND_BADGE_SIZE)
                                .then(
                                    if (expandBadgeTestTag != null) {
                                        Modifier.testTag(expandBadgeTestTag)
                                    } else {
                                        Modifier
                                    },
                                ),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Outlined.OpenInFull,
                                contentDescription = null,
                                tint = colors.inverseOnSurface,
                                modifier = Modifier.size(EXPAND_BADGE_ICON_SIZE),
                            )
                        }
                    }
                }
            }
        }

        VaultThumbnailLoadState.Loading -> {
            Surface(
                color = colors.surfaceContainerLow,
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, colors.outlineVariant),
                modifier =
                    modifier
                        .fillMaxWidth()
                        .height(VAULT_INLINE_THUMBNAIL_HEIGHT)
                        .then(
                            if (loadingContentDescription != null) {
                                Modifier.semantics { contentDescription = loadingContentDescription }
                            } else {
                                Modifier
                            },
                        ).testTag(loadingTestTag),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Outlined.Image,
                        contentDescription = null,
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(LOADING_PLACEHOLDER_ICON_SIZE),
                    )
                }
            }
        }

        VaultThumbnailLoadState.Failed -> Unit
    }
}

@Suppress("LongMethod", "LongParameterList")
@Composable
internal fun VaultConversationAttachmentItem(
    messageMetaId: Long,
    index: Int,
    attachment: VaultAttachmentMetadata,
    previewablePhotos: List<VaultAttachmentMetadata>,
    onUserInteraction: () -> Unit,
    onOpenPhotoPreview: ((List<VaultAttachmentMetadata>, Int) -> Unit)?,
    onLoadVaultThumbnail: (suspend (EncryptedAttachmentMetadata, Int) -> ImageBitmap?)?,
    isMultiSelectMode: Boolean = false,
    onToggleSelect: () -> Unit = {},
    onEnterMultiSelect: () -> Unit = {},
) {
    val photoIndex =
        if (attachment.isPreviewableImage) {
            previewablePhotos.indexOf(attachment)
        } else {
            -1
        }
    val canPreview = photoIndex >= 0 && onOpenPhotoPreview != null
    val displayName =
        attachment.displayName?.takeIf { it.isNotBlank() }
            ?: stringResource(R.string.private_vault_reader_attachment_unnamed)
    val previewActionLabel =
        stringResource(
            R.string.private_vault_reader_attachment_preview_cd,
            displayName,
        )
    val toggleActionLabel = stringResource(R.string.private_vault_multiselect_toggle_action_label)
    val longPressActionLabel = stringResource(R.string.private_vault_multiselect_long_press_label)
    val thumbnailState =
        if (attachment.isPreviewableImage) {
            rememberVaultThumbnailState(
                metadata = attachment.encryptedAttachment,
                onLoadVaultThumbnail = onLoadVaultThumbnail,
            )
        } else {
            VaultThumbnailLoadState.Failed
        }

    val clickableModifier =
        vaultAttachmentInteractionModifier(
            isMultiSelectMode = isMultiSelectMode,
            canPreview = canPreview,
            previewActionLabel = previewActionLabel,
            toggleActionLabel = toggleActionLabel,
            longPressActionLabel = longPressActionLabel,
            onToggleSelect = onToggleSelect,
            onEnterMultiSelect = onEnterMultiSelect,
            onUserInteraction = onUserInteraction,
            onOpenPreview = { onOpenPhotoPreview?.invoke(previewablePhotos, photoIndex) },
        )

    if (attachment.isPreviewableImage && thumbnailState !is VaultThumbnailLoadState.Failed) {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(MaterialTheme.shapes.medium)
                    .then(clickableModifier)
                    .testTag("vault_thread_attachment_${messageMetaId}_$index"),
        ) {
            VaultInlinePhotoThumbnailBox(
                state = thumbnailState,
                imageContentDescription = displayName,
                loadingContentDescription = stringResource(R.string.private_vault_photo_lightbox_loading_cd),
                showExpandBadge = canPreview && !isMultiSelectMode,
                imageTestTag = "vault_thread_attachment_thumbnail_${messageMetaId}_$index",
                loadingTestTag = "vault_thread_attachment_loading_${messageMetaId}_$index",
                expandBadgeTestTag = "vault_thread_attachment_expand_badge_${messageMetaId}_$index",
            )
        }
        return
    }

    val mediaLabel = localizedAttachmentMediaLabel(attachment.mimeType)
    val sizeLabel =
        attachment.byteSize?.let { localizedAttachmentSize(it) }
            ?: stringResource(R.string.private_vault_reader_attachment_size_unknown)
    val attachmentSummary =
        stringResource(
            R.string.private_vault_reader_attachment_item_format,
            displayName,
            mediaLabel,
            sizeLabel,
        )
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surface.copy(alpha = FALLBACK_SURFACE_ALPHA),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .then(clickableModifier)
                .testTag("vault_thread_attachment_${messageMetaId}_$index"),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Image,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = attachmentSummary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (canPreview && !isMultiSelectMode) {
                    Text(
                        text = stringResource(R.string.private_vault_reader_attachment_preview_hint),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}

@Suppress("LongParameterList")
private fun vaultAttachmentInteractionModifier(
    isMultiSelectMode: Boolean,
    canPreview: Boolean,
    previewActionLabel: String,
    toggleActionLabel: String,
    longPressActionLabel: String,
    onToggleSelect: () -> Unit,
    onEnterMultiSelect: () -> Unit,
    onUserInteraction: () -> Unit,
    onOpenPreview: () -> Unit,
): Modifier =
    when {
        isMultiSelectMode ->
            Modifier.combinedClickable(
                role = Role.Checkbox,
                onClickLabel = toggleActionLabel,
                onClick = onToggleSelect,
                onLongClick = onToggleSelect,
            )
        canPreview ->
            Modifier.combinedClickable(
                role = Role.Button,
                onClickLabel = previewActionLabel,
                onLongClickLabel = longPressActionLabel,
                onClick = {
                    onUserInteraction()
                    onOpenPreview()
                },
                onLongClick = onEnterMultiSelect,
            )
        else ->
            Modifier.combinedClickable(
                onLongClickLabel = longPressActionLabel,
                onClick = onUserInteraction,
                onLongClick = onEnterMultiSelect,
            )
    }
