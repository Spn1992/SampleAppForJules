@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholder
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholderKind
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveHeaderRow
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSearchField
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveMaxLines
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveTextOverflow
import com.mysmsapp.privatesms.core.designsystem.component.shouldReflowAdaptiveLayout
import com.mysmsapp.privatesms.core.designsystem.localizedAttachmentMediaLabel
import com.mysmsapp.privatesms.core.designsystem.localizedAttachmentSize
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.EncryptedAttachmentMetadata
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val GALLERY_GRID_COLUMNS = 3
private const val GALLERY_GRID_REFLOW_COLUMNS = 2
private const val SHOW_IN_CHAT_BADGE_ALPHA = 0.62f

private data class ExtractedVaultGalleryState(
    val content: PrivateVaultThreadGalleryContent = PrivateVaultThreadGalleryContent(),
    val hasCompletedInitialExtraction: Boolean = false,
)

/**
 * Full-screen `FLAG_SECURE` thread gallery modal for Private Vault conversations.
 *
 * - Extracts encrypted photos, non-image file attachments, and offline URLs on demand in memory
 *   from [messages] in newest-first order.
 * - Decrypts photo thumbnails strictly in memory using [PrivateVaultGalleryThumbnailCache]
 *   (backed by [onDecodeVaultImage], which reuses `decodeEncryptedVaultImage` with bounded
 *   power-of-two sampling) and recycles all cached bitmaps on dismissal or vault lock.
 * - Enforces [FlagSecureScreenEffect] and [SecureFlagPolicy.SecureOn], omits Save/Share export
 *   actions, keeps all transient tab/search state strictly in memory (never `rememberSaveable`),
 *   and dismisses immediately when [isVaultUnlocked] becomes `false`.
 */
@Composable
internal fun PrivateVaultThreadGalleryDialog(
    threadKey: String,
    threadTitle: String,
    messages: List<PrivateVaultConversationItem>,
    isVaultUnlocked: Boolean,
    onDismiss: () -> Unit,
    onShowInChat: (Long) -> Unit,
    onUserInteraction: () -> Unit,
    onOpenPhoto: ((List<VaultAttachmentMetadata>, Int) -> Unit)? = null,
    onDecodeVaultImage: (suspend (EncryptedAttachmentMetadata, Int) -> DecodedVaultBitmap?)? = null,
    onLoadVaultThumbnail: (suspend (EncryptedAttachmentMetadata, Int) -> ImageBitmap?)? = null,
    initialTab: PrivateVaultGalleryTab = PrivateVaultGalleryTab.MEDIA,
    thumbnailCache: PrivateVaultGalleryThumbnailCache? = null,
    extractionDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    FlagSecureScreenEffect(enabled = true)
    val colors = MaterialTheme.colorScheme
    val fallbackPhotoName = stringResource(R.string.private_vault_photo_lightbox_default_title)
    val fallbackVideoName = stringResource(R.string.private_vault_gallery_video_badge_cd)
    val fallbackFileName = stringResource(R.string.private_vault_gallery_unnamed_file)
    val latestIsVaultUnlocked by rememberUpdatedState(isVaultUnlocked)
    val latestOnDismiss by rememberUpdatedState(onDismiss)
    val latestOnUserInteraction by rememberUpdatedState(onUserInteraction)

    val effectiveCache =
        thumbnailCache ?: remember(threadKey) {
            PrivateVaultGalleryThumbnailCache()
        }

    // Strictly in-memory transient state (never rememberSaveable).
    var selectedTab by remember(threadKey, initialTab) { mutableStateOf(initialTab) }
    var isSearchExpanded by remember(threadKey) { mutableStateOf(false) }
    var searchQuery by remember(threadKey) { mutableStateOf("") }
    val searchFocusRequester = remember { FocusRequester() }

    DisposableEffect(effectiveCache) {
        onDispose {
            effectiveCache.clearAndRecycle()
        }
    }

    LaunchedEffect(isVaultUnlocked) {
        if (!isVaultUnlocked) {
            isSearchExpanded = false
            searchQuery = ""
            effectiveCache.clearAndRecycle()
            latestOnDismiss()
        }
    }

    LaunchedEffect(isSearchExpanded) {
        if (isSearchExpanded) {
            runCatching { searchFocusRequester.requestFocus() }
        }
    }

    if (!isVaultUnlocked) return

    val extractionState by
        produceState(
            initialValue =
                if (messages.isEmpty()) {
                    ExtractedVaultGalleryState(hasCompletedInitialExtraction = true)
                } else {
                    ExtractedVaultGalleryState()
                },
            messages,
            fallbackPhotoName,
            fallbackVideoName,
            fallbackFileName,
            extractionDispatcher,
        ) {
            if (messages.isEmpty()) {
                value =
                    ExtractedVaultGalleryState(
                        content = PrivateVaultThreadGalleryContent(),
                        hasCompletedInitialExtraction = true,
                    )
            } else {
                val extracted =
                    withContext(extractionDispatcher) {
                        PrivateVaultThreadGalleryExtractor.extract(
                            messages = messages,
                            fallbackPhotoName = fallbackPhotoName,
                            fallbackFileName = fallbackFileName,
                            fallbackVideoName = fallbackVideoName,
                        )
                    }
                value =
                    ExtractedVaultGalleryState(
                        content = extracted,
                        hasCompletedInitialExtraction = true,
                    )
            }
        }
    val content = extractionState.content
    val isInitialExtractionLoading =
        messages.isNotEmpty() && !extractionState.hasCompletedInitialExtraction

    val filteredMedia =
        remember(content.media, searchQuery) {
            PrivateVaultThreadGalleryFilterHelpers.filterMedia(content.media, searchQuery)
        }
    val filteredPreviewableMedia =
        remember(filteredMedia) {
            filteredMedia.filter { it.attachment.isPreviewableImage }
        }
    val filteredPreviewablePhotos =
        remember(filteredPreviewableMedia) {
            filteredPreviewableMedia.map { it.attachment }
        }
    val filteredFiles =
        remember(content.files, searchQuery) {
            PrivateVaultThreadGalleryFilterHelpers.filterFiles(content.files, searchQuery)
        }
    val filteredLinks =
        remember(content.links, searchQuery) {
            PrivateVaultThreadGalleryFilterHelpers.filterLinks(content.links, searchQuery)
        }

    val hasSearchQuery = searchQuery.isNotBlank()
    val (activeTabVisibleCount, activeTabTotalCount) =
        resolveVaultGalleryTabCounts(
            selectedTab = selectedTab,
            content = content,
            filteredMediaCount = filteredMedia.size,
            filteredFilesCount = filteredFiles.size,
            filteredLinksCount = filteredLinks.size,
        )

    val closeSearch: () -> Unit = {
        latestOnUserInteraction()
        isSearchExpanded = false
        searchQuery = ""
    }
    val clearSearchQuery: () -> Unit = {
        latestOnUserInteraction()
        searchQuery = ""
    }
    val dismissOrCloseSearch: () -> Unit = {
        if (isSearchExpanded) {
            closeSearch()
        } else {
            latestOnUserInteraction()
            onDismiss()
        }
    }

    val loadGalleryThumbnail =
        rememberVaultGalleryThumbnailLoader(
            cache = effectiveCache,
            isVaultUnlocked = { latestIsVaultUnlocked },
            onDecodeVaultImage = onDecodeVaultImage,
            onLoadVaultThumbnail = onLoadVaultThumbnail,
        )

    val handleRetryThumbnail: (EncryptedAttachmentMetadata, Int) -> Unit =
        remember(effectiveCache) {
            { metadata, maxDim ->
                latestOnUserInteraction()
                effectiveCache.evict(metadata, maxDim)
            }
        }

    val handleMediaClick: (PrivateVaultGalleryMediaItem) -> Unit =
        remember(filteredPreviewableMedia, filteredPreviewablePhotos, onOpenPhoto) {
            { item ->
                latestOnUserInteraction()
                openPreviewableGalleryPhoto(
                    item = item,
                    previewableMedia = filteredPreviewableMedia,
                    previewablePhotos = filteredPreviewablePhotos,
                    onOpenPhoto = onOpenPhoto,
                )
            }
        }

    MySmsModalDialog(
        onDismissRequest = dismissOrCloseSearch,
        fullScreen = true,
        securePolicy = SecureFlagPolicy.SecureOn,
        containerColor = colors.surface,
        contentColor = colors.onSurface,
        testTag = "vault_thread_gallery_dialog",
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(colors.surface)
                    .navigationBarsPadding(),
        ) {
            VaultGalleryTopBar(
                threadTitle = threadTitle,
                isSearchExpanded = isSearchExpanded,
                searchQuery = searchQuery,
                searchFocusRequester = searchFocusRequester,
                onBackClick = dismissOrCloseSearch,
                onToggleSearch = {
                    latestOnUserInteraction()
                    isSearchExpanded = !isSearchExpanded
                    if (!isSearchExpanded) searchQuery = ""
                },
                onSearchQueryChange = { updated ->
                    latestOnUserInteraction()
                    searchQuery = updated
                },
                onClearSearchQuery = clearSearchQuery,
            )

            VaultGalleryTabRow(
                selectedTab = selectedTab,
                mediaCount = content.media.size,
                filesCount = content.files.size,
                linksCount = content.links.size,
                onSelectTab = { tab ->
                    latestOnUserInteraction()
                    selectedTab = tab
                },
            )

            if (hasSearchQuery) {
                Text(
                    text =
                        stringResource(
                            R.string.private_vault_gallery_filter_count_format,
                            activeTabVisibleCount,
                            activeTabTotalCount,
                        ),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("vault_gallery_filter_count"),
                )
            }

            Box(
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxWidth(),
            ) {
                if (isInitialExtractionLoading) {
                    AccessibleStatePlaceholder(
                        kind = AccessibleStatePlaceholderKind.Loading,
                        title = stringResource(R.string.private_vault_gallery_loading_title),
                        message = stringResource(R.string.private_vault_gallery_loading_body),
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .testTag("vault_gallery_loading"),
                    )
                } else {
                    VaultGalleryTabContent(
                        selectedTab = selectedTab,
                        filteredMedia = filteredMedia,
                        filteredFiles = filteredFiles,
                        filteredLinks = filteredLinks,
                        hasSearchQuery = hasSearchQuery,
                        canOpenPhoto = onOpenPhoto != null,
                        onLoadThumbnail = loadGalleryThumbnail,
                        onRetryThumbnail = handleRetryThumbnail,
                        onMediaClick = handleMediaClick,
                        onShowInChat = { messageMetaId ->
                            latestOnUserInteraction()
                            onShowInChat(messageMetaId)
                        },
                        onClearSearch = clearSearchQuery,
                    )
                }
            }
        }
    }
}

private fun resolveVaultGalleryTabCounts(
    selectedTab: PrivateVaultGalleryTab,
    content: PrivateVaultThreadGalleryContent,
    filteredMediaCount: Int,
    filteredFilesCount: Int,
    filteredLinksCount: Int,
): Pair<Int, Int> =
    when (selectedTab) {
        PrivateVaultGalleryTab.MEDIA -> filteredMediaCount to content.media.size
        PrivateVaultGalleryTab.FILES -> filteredFilesCount to content.files.size
        PrivateVaultGalleryTab.LINKS -> filteredLinksCount to content.links.size
    }

@Composable
private fun rememberVaultGalleryThumbnailLoader(
    cache: PrivateVaultGalleryThumbnailCache,
    isVaultUnlocked: () -> Boolean,
    onDecodeVaultImage: (suspend (EncryptedAttachmentMetadata, Int) -> DecodedVaultBitmap?)?,
    onLoadVaultThumbnail: (suspend (EncryptedAttachmentMetadata, Int) -> ImageBitmap?)?,
): (suspend (EncryptedAttachmentMetadata, Int) -> ImageBitmap?)? =
    remember(cache, onDecodeVaultImage, onLoadVaultThumbnail) {
        when {
            onDecodeVaultImage != null -> { metadata, maxDim ->
                cache.getOrLoad(
                    metadata = metadata,
                    maxDimensionPx = maxDim,
                    isAllowed = isVaultUnlocked,
                    decode = onDecodeVaultImage,
                )
            }

            onLoadVaultThumbnail != null -> { metadata, maxDim ->
                if (!isVaultUnlocked()) null else onLoadVaultThumbnail(metadata, maxDim)
            }

            else -> null
        }
    }

private fun openPreviewableGalleryPhoto(
    item: PrivateVaultGalleryMediaItem,
    previewableMedia: List<PrivateVaultGalleryMediaItem>,
    previewablePhotos: List<VaultAttachmentMetadata>,
    onOpenPhoto: ((List<VaultAttachmentMetadata>, Int) -> Unit)?,
) {
    if (!item.attachment.isPreviewableImage || onOpenPhoto == null || previewablePhotos.isEmpty()) return
    val idx =
        previewableMedia
            .indexOfFirst {
                it.messageMetaId == item.messageMetaId &&
                    it.attachmentIndex == item.attachmentIndex
            }.coerceAtLeast(0)
    onOpenPhoto(previewablePhotos, idx)
}

@Composable
private fun VaultGalleryTabRow(
    selectedTab: PrivateVaultGalleryTab,
    mediaCount: Int,
    filesCount: Int,
    linksCount: Int,
    onSelectTab: (PrivateVaultGalleryTab) -> Unit,
) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val availableWidth = maxWidth
        val useScrollableTabs =
            shouldReflowAdaptiveLayout(
                maxWidth = availableWidth,
                fontScale = fontScale,
            )
        val tabs: @Composable () -> Unit = {
            VaultGalleryTabItem(
                selected = selectedTab == PrivateVaultGalleryTab.MEDIA,
                label =
                    if (mediaCount > 0) {
                        stringResource(R.string.private_vault_gallery_tab_media_count, mediaCount)
                    } else {
                        stringResource(R.string.private_vault_gallery_tab_media)
                    },
                testTag = "vault_gallery_tab_media",
                availableWidth = availableWidth,
                onClick = { onSelectTab(PrivateVaultGalleryTab.MEDIA) },
            )
            VaultGalleryTabItem(
                selected = selectedTab == PrivateVaultGalleryTab.FILES,
                label =
                    if (filesCount > 0) {
                        stringResource(R.string.private_vault_gallery_tab_files_count, filesCount)
                    } else {
                        stringResource(R.string.private_vault_gallery_tab_files)
                    },
                testTag = "vault_gallery_tab_files",
                availableWidth = availableWidth,
                onClick = { onSelectTab(PrivateVaultGalleryTab.FILES) },
            )
            VaultGalleryTabItem(
                selected = selectedTab == PrivateVaultGalleryTab.LINKS,
                label =
                    if (linksCount > 0) {
                        stringResource(R.string.private_vault_gallery_tab_links_count, linksCount)
                    } else {
                        stringResource(R.string.private_vault_gallery_tab_links)
                    },
                testTag = "vault_gallery_tab_links",
                availableWidth = availableWidth,
                onClick = { onSelectTab(PrivateVaultGalleryTab.LINKS) },
            )
        }
        if (useScrollableTabs) {
            PrimaryScrollableTabRow(
                selectedTabIndex = selectedTab.ordinal,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                edgePadding = 8.dp,
                tabs = tabs,
            )
        } else {
            PrimaryTabRow(
                selectedTabIndex = selectedTab.ordinal,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                tabs = tabs,
            )
        }
    }
}

@Composable
private fun VaultGalleryTabContent(
    selectedTab: PrivateVaultGalleryTab,
    filteredMedia: List<PrivateVaultGalleryMediaItem>,
    filteredFiles: List<PrivateVaultGalleryFileItem>,
    filteredLinks: List<PrivateVaultGalleryLinkItem>,
    hasSearchQuery: Boolean,
    canOpenPhoto: Boolean,
    onLoadThumbnail: (suspend (EncryptedAttachmentMetadata, Int) -> ImageBitmap?)?,
    onRetryThumbnail: (EncryptedAttachmentMetadata, Int) -> Unit,
    onMediaClick: (PrivateVaultGalleryMediaItem) -> Unit,
    onShowInChat: (Long) -> Unit,
    onClearSearch: () -> Unit,
) {
    when (selectedTab) {
        PrivateVaultGalleryTab.MEDIA ->
            VaultGalleryMediaTab(
                items = filteredMedia,
                hasActiveFilter = hasSearchQuery,
                canOpenPhoto = canOpenPhoto,
                onLoadThumbnail = onLoadThumbnail,
                onRetryThumbnail = onRetryThumbnail,
                onMediaClick = onMediaClick,
                onShowInChat = onShowInChat,
                onClearSearch = onClearSearch,
            )

        PrivateVaultGalleryTab.FILES ->
            VaultGalleryFilesTab(
                items = filteredFiles,
                hasActiveFilter = hasSearchQuery,
                onShowInChat = onShowInChat,
                onClearSearch = onClearSearch,
            )

        PrivateVaultGalleryTab.LINKS ->
            VaultGalleryLinksTab(
                items = filteredLinks,
                hasActiveFilter = hasSearchQuery,
                onShowInChat = onShowInChat,
                onClearSearch = onClearSearch,
            )
    }
}

@Composable
private fun VaultGalleryTabItem(
    selected: Boolean,
    label: String,
    testTag: String,
    availableWidth: Dp,
    onClick: () -> Unit,
) {
    Tab(
        selected = selected,
        onClick = onClick,
        text = {
            Text(
                text = label,
                maxLines = adaptiveMaxLines(standardMaxLines = 2, availableWidth = availableWidth),
                overflow = adaptiveTextOverflow(availableWidth = availableWidth),
            )
        },
        modifier =
            Modifier
                .heightIn(min = 48.dp)
                .testTag(testTag),
    )
}

@Composable
private fun VaultGalleryTopBar(
    threadTitle: String,
    isSearchExpanded: Boolean,
    searchQuery: String,
    searchFocusRequester: FocusRequester,
    onBackClick: () -> Unit,
    onToggleSearch: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onClearSearchQuery: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = colors.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .statusBarsPadding(),
        ) {
            AdaptiveHeaderRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                titleContent = { titleModifier ->
                    Row(
                        modifier = titleModifier,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = onBackClick,
                            modifier =
                                Modifier
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("vault_gallery_close_btn"),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription =
                                    if (isSearchExpanded) {
                                        stringResource(R.string.private_vault_thread_search_close_cd)
                                    } else {
                                        stringResource(R.string.private_vault_gallery_close_cd)
                                    },
                                tint = colors.onSurface,
                            )
                        }
                        Column(
                            modifier =
                                Modifier
                                    .weight(1f, fill = false)
                                    .padding(horizontal = 8.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.private_vault_gallery_title),
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.onSurface,
                                modifier = Modifier.semantics { heading() },
                            )
                            if (threadTitle.isNotBlank()) {
                                Text(
                                    text = threadTitle,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.onSurfaceVariant,
                                    maxLines = adaptiveMaxLines(standardMaxLines = 1),
                                    overflow = adaptiveTextOverflow(),
                                )
                            }
                        }
                    }
                },
                trailingContent = {
                    IconButton(
                        onClick = onToggleSearch,
                        modifier =
                            Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("vault_gallery_search_toggle_btn"),
                    ) {
                        Icon(
                            imageVector = if (isSearchExpanded) Icons.Filled.Close else Icons.Outlined.Search,
                            contentDescription =
                                if (isSearchExpanded) {
                                    stringResource(R.string.private_vault_thread_search_close_cd)
                                } else {
                                    stringResource(R.string.private_vault_gallery_search_open_cd)
                                },
                            tint = colors.onSurface,
                        )
                    }
                },
            )
            if (isSearchExpanded) {
                PrivateSmsSearchField(
                    value = searchQuery,
                    onValueChange = onSearchQueryChange,
                    label = stringResource(R.string.private_vault_gallery_search_label),
                    placeholder = stringResource(R.string.private_vault_gallery_search_placeholder),
                    clearButtonContentDescription = stringResource(R.string.private_vault_thread_search_clear_cd),
                    clearButtonTestTag = "vault_gallery_search_clear_btn",
                    onClear = onClearSearchQuery,
                    singleLineLabelAndPlaceholder = true,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                            .focusRequester(searchFocusRequester)
                            .testTag("vault_gallery_search_field"),
                )
            }
        }
    }
}

@Composable
private fun VaultGalleryMediaTab(
    items: List<PrivateVaultGalleryMediaItem>,
    hasActiveFilter: Boolean,
    canOpenPhoto: Boolean,
    onLoadThumbnail: (suspend (EncryptedAttachmentMetadata, Int) -> ImageBitmap?)?,
    onRetryThumbnail: (EncryptedAttachmentMetadata, Int) -> Unit,
    onMediaClick: (PrivateVaultGalleryMediaItem) -> Unit,
    onShowInChat: (Long) -> Unit,
    onClearSearch: () -> Unit,
) {
    if (items.isEmpty()) {
        if (hasActiveFilter) {
            VaultGalleryFilteredEmptyState(onClearSearch = onClearSearch)
        } else {
            VaultGalleryEmptyState(
                icon = Icons.Outlined.Image,
                title = stringResource(R.string.private_vault_gallery_empty_media_title),
                message = stringResource(R.string.private_vault_gallery_empty_media_body),
                testTag = "vault_gallery_empty_media",
            )
        }
        return
    }
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val columns =
            if (shouldReflowAdaptiveLayout(maxWidth = maxWidth, fontScale = fontScale)) {
                GALLERY_GRID_REFLOW_COLUMNS
            } else {
                GALLERY_GRID_COLUMNS
            }
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            contentPadding = PaddingValues(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier =
                Modifier
                    .fillMaxSize()
                    .testTag("vault_gallery_media_grid"),
        ) {
            itemsIndexed(
                items = items,
                key = { _, item -> item.stableKey },
            ) { index, item ->
                VaultGalleryMediaTile(
                    item = item,
                    index = index,
                    canOpenPhoto = canOpenPhoto && item.attachment.isPreviewableImage,
                    onLoadThumbnail = onLoadThumbnail,
                    onRetryThumbnail = onRetryThumbnail,
                    onOpenPhoto = { onMediaClick(item) },
                    onShowInChat = { onShowInChat(item.messageMetaId) },
                )
            }
        }
    }
}

@Composable
private fun rememberVaultGalleryThumbnailState(
    isVideo: Boolean,
    metadata: EncryptedAttachmentMetadata?,
    onLoadThumbnail: (suspend (EncryptedAttachmentMetadata, Int) -> ImageBitmap?)?,
    retryNonce: Int,
): VaultThumbnailLoadState {
    val canLoad = !isVideo && metadata != null && onLoadThumbnail != null
    val state by produceState<VaultThumbnailLoadState>(
        initialValue = if (canLoad) VaultThumbnailLoadState.Loading else VaultThumbnailLoadState.Failed,
        isVideo,
        metadata?.relativeFilePath,
        metadata?.ciphertextSha256,
        onLoadThumbnail,
        retryNonce,
    ) {
        if (isVideo || metadata == null || onLoadThumbnail == null) {
            value = VaultThumbnailLoadState.Failed
            return@produceState
        }
        value = VaultThumbnailLoadState.Loading
        val loaded = onLoadThumbnail(metadata, VAULT_GALLERY_THUMBNAIL_MAX_DIMENSION_PX)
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
private fun VaultGalleryMediaTile(
    item: PrivateVaultGalleryMediaItem,
    index: Int,
    canOpenPhoto: Boolean,
    onLoadThumbnail: (suspend (EncryptedAttachmentMetadata, Int) -> ImageBitmap?)?,
    onRetryThumbnail: (EncryptedAttachmentMetadata, Int) -> Unit,
    onOpenPhoto: () -> Unit,
    onShowInChat: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val isVideo = item.isVideo
    val metadata = item.attachment.encryptedAttachment
    var retryNonce by remember(metadata?.relativeFilePath, metadata?.ciphertextSha256) {
        mutableIntStateOf(0)
    }
    val thumbnailState =
        rememberVaultGalleryThumbnailState(
            isVideo = isVideo,
            metadata = metadata,
            onLoadThumbnail = onLoadThumbnail,
            retryNonce = retryNonce,
        )

    val canRetryThumbnail =
        !isVideo && metadata != null && onLoadThumbnail != null && thumbnailState is VaultThumbnailLoadState.Failed
    val handleRetry: (() -> Unit)? =
        if (canRetryThumbnail) {
            {
                onRetryThumbnail(metadata, VAULT_GALLERY_THUMBNAIL_MAX_DIMENSION_PX)
                retryNonce += 1
            }
        } else {
            null
        }

    val openPhotoLabel = stringResource(R.string.private_vault_gallery_open_photo_action, item.displayName)
    val showInChatActionLabel = stringResource(R.string.private_vault_gallery_show_in_chat_cd, item.displayName)
    val tileClickModifier =
        when {
            isVideo ->
                Modifier.clickable(
                    role = Role.Button,
                    onClickLabel = showInChatActionLabel,
                    onClick = onShowInChat,
                )

            canRetryThumbnail -> Modifier
            canOpenPhoto ->
                Modifier.clickable(
                    role = Role.Button,
                    onClickLabel = openPhotoLabel,
                    onClick = onOpenPhoto,
                )

            else -> Modifier
        }
    val tileModifier =
        Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(MaterialTheme.shapes.medium)
            .semantics {
                contentDescription = item.displayName
            }.then(tileClickModifier)
            .testTag("vault_gallery_media_item_$index")

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = colors.surfaceContainerHigh,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier = tileModifier,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            VaultGalleryMediaTileBody(
                thumbnailState = thumbnailState,
                displayName = item.displayName,
                index = index,
                isVideo = isVideo,
                onRetryThumbnail = handleRetry,
                onShowInChat = onShowInChat,
            )
        }
    }
}

@Composable
private fun BoxScope.VaultGalleryMediaTileBody(
    thumbnailState: VaultThumbnailLoadState,
    displayName: String,
    index: Int,
    isVideo: Boolean,
    onRetryThumbnail: (() -> Unit)?,
    onShowInChat: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    if (isVideo) {
        VaultGalleryVideoTilePlaceholder(
            displayName = displayName,
            index = index,
        )
    } else {
        when (thumbnailState) {
            is VaultThumbnailLoadState.Loaded -> {
                Image(
                    bitmap = thumbnailState.imageBitmap,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .testTag("vault_gallery_media_image_$index"),
                )
            }

            VaultThumbnailLoadState.Loading -> {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .testTag("vault_gallery_media_loading_$index"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Image,
                        contentDescription = null,
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(28.dp),
                    )
                }
            }

            VaultThumbnailLoadState.Failed -> {
                VaultGalleryFailedTileFallback(
                    displayName = displayName,
                    index = index,
                    onRetryThumbnail = onRetryThumbnail,
                )
            }
        }
    }

    if (isVideo) {
        VaultGalleryVideoIndicatorBadge(index = index)
    }

    VaultGalleryShowInChatOverlay(
        displayName = displayName,
        index = index,
        onShowInChat = onShowInChat,
    )
}

@Composable
private fun VaultGalleryVideoTilePlaceholder(
    displayName: String,
    index: Int,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier =
            Modifier
                .fillMaxSize()
                .padding(start = 8.dp, top = 36.dp, end = 8.dp, bottom = 34.dp)
                .testTag("vault_gallery_media_video_placeholder_$index"),
    ) {
        Icon(
            imageVector = Icons.Outlined.Videocam,
            contentDescription = null,
            tint = colors.onSurfaceVariant,
            modifier = Modifier.size(28.dp),
        )
        Text(
            text = displayName,
            style = MaterialTheme.typography.labelSmall,
            color = colors.onSurfaceVariant,
            maxLines = adaptiveMaxLines(standardMaxLines = 1, reflowMaxLines = 2),
            overflow = adaptiveTextOverflow(),
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun VaultGalleryFailedTileFallback(
    displayName: String,
    index: Int,
    onRetryThumbnail: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    val retryCd = stringResource(R.string.private_vault_gallery_retry_thumbnail_cd, displayName)
    val retryModifier =
        if (onRetryThumbnail != null) {
            Modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .clickable(
                    role = Role.Button,
                    onClickLabel = retryCd,
                    onClick = onRetryThumbnail,
                )
        } else {
            Modifier
        }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier =
            Modifier
                .fillMaxSize()
                .then(retryModifier)
                .padding(start = 8.dp, top = 36.dp, end = 8.dp, bottom = 8.dp)
                .testTag("vault_gallery_media_fallback_$index"),
    ) {
        Icon(
            imageVector = Icons.Outlined.BrokenImage,
            contentDescription = stringResource(R.string.private_vault_gallery_photo_unavailable_cd),
            tint = colors.onSurfaceVariant,
            modifier = Modifier.size(24.dp),
        )
        Text(
            text = displayName,
            style = MaterialTheme.typography.labelSmall,
            color = colors.onSurfaceVariant,
            maxLines = adaptiveMaxLines(standardMaxLines = 1, reflowMaxLines = 2),
            overflow = adaptiveTextOverflow(),
            textAlign = TextAlign.Center,
        )
        if (onRetryThumbnail != null) {
            Text(
                text = stringResource(R.string.private_vault_gallery_retry_thumbnail_cta),
                style = MaterialTheme.typography.labelSmall,
                color = colors.primary,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.testTag("vault_gallery_media_retry_$index"),
            )
        }
    }
}

@Composable
private fun BoxScope.VaultGalleryVideoIndicatorBadge(index: Int) {
    Surface(
        color = Color.Black.copy(alpha = SHOW_IN_CHAT_BADGE_ALPHA),
        shape = CircleShape,
        modifier =
            Modifier
                .align(Alignment.BottomStart)
                .padding(6.dp)
                .size(26.dp)
                .testTag("vault_gallery_media_video_badge_$index"),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = Icons.Filled.PlayArrow,
                contentDescription = stringResource(R.string.private_vault_gallery_video_badge_cd),
                tint = Color.White,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
private fun BoxScope.VaultGalleryShowInChatOverlay(
    displayName: String,
    index: Int,
    onShowInChat: () -> Unit,
) {
    val showInChatCd = stringResource(R.string.private_vault_gallery_show_in_chat_cd, displayName)
    Box(
        contentAlignment = Alignment.TopEnd,
        modifier =
            Modifier
                .align(Alignment.TopEnd)
                .size(48.dp)
                .semantics {
                    contentDescription = showInChatCd
                }.clickable(
                    role = Role.Button,
                    onClick = onShowInChat,
                ).testTag("vault_gallery_media_show_in_chat_$index"),
    ) {
        Surface(
            color = Color.Black.copy(alpha = SHOW_IN_CHAT_BADGE_ALPHA),
            shape = CircleShape,
            modifier =
                Modifier
                    .padding(top = 6.dp, end = 6.dp)
                    .size(28.dp)
                    .testTag("vault_gallery_media_show_in_chat_badge_$index"),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Outlined.ChatBubbleOutline,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun VaultGalleryFilesTab(
    items: List<PrivateVaultGalleryFileItem>,
    hasActiveFilter: Boolean,
    onShowInChat: (Long) -> Unit,
    onClearSearch: () -> Unit,
) {
    if (items.isEmpty()) {
        if (hasActiveFilter) {
            VaultGalleryFilteredEmptyState(onClearSearch = onClearSearch)
        } else {
            VaultGalleryEmptyState(
                icon = Icons.Outlined.AttachFile,
                title = stringResource(R.string.private_vault_gallery_empty_files_title),
                message = stringResource(R.string.private_vault_gallery_empty_files_body),
                testTag = "vault_gallery_empty_files",
            )
        }
        return
    }
    val colors = MaterialTheme.colorScheme
    val locale = LocalLocale.current.platformLocale
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier =
            Modifier
                .fillMaxSize()
                .testTag("vault_gallery_files_list"),
    ) {
        itemsIndexed(
            items = items,
            key = { _, item -> item.stableKey },
        ) { index, item ->
            val mediaLabel = localizedAttachmentMediaLabel(item.mimeType)
            val sizeLabel =
                item.byteSize?.let { localizedAttachmentSize(it) }
                    ?: stringResource(R.string.private_vault_reader_attachment_size_unknown)
            val dateLabel = PrivateVaultThreadGalleryExtractor.formatShortDate(item.timestampMillis, locale = locale)
            val metaText =
                listOf(mediaLabel, sizeLabel, dateLabel)
                    .filter { it.isNotBlank() }
                    .joinToString(separator = " · ")
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = colors.surfaceContainerLow,
                border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("vault_gallery_file_item_$index"),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.AttachFile,
                            contentDescription = null,
                            tint = colors.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = item.displayName,
                                style = MaterialTheme.typography.titleSmall,
                                color = colors.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = metaText,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        val showInChatCd =
                            item.displayName.takeIf { it.isNotBlank() }?.let {
                                stringResource(R.string.private_vault_gallery_show_in_chat_item_cd, it)
                            }
                        TextButton(
                            onClick = { onShowInChat(item.messageMetaId) },
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .then(
                                        if (showInChatCd != null) {
                                            Modifier.semantics { contentDescription = showInChatCd }
                                        } else {
                                            Modifier
                                        },
                                    ).testTag("vault_gallery_file_show_in_chat_$index"),
                        ) {
                            Text(text = stringResource(R.string.private_vault_gallery_show_in_chat))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VaultGalleryLinksTab(
    items: List<PrivateVaultGalleryLinkItem>,
    hasActiveFilter: Boolean,
    onShowInChat: (Long) -> Unit,
    onClearSearch: () -> Unit,
) {
    if (items.isEmpty()) {
        if (hasActiveFilter) {
            VaultGalleryFilteredEmptyState(onClearSearch = onClearSearch)
        } else {
            VaultGalleryEmptyState(
                icon = Icons.Outlined.Link,
                title = stringResource(R.string.private_vault_gallery_empty_links_title),
                message = stringResource(R.string.private_vault_gallery_empty_links_body),
                testTag = "vault_gallery_empty_links",
            )
        }
        return
    }
    val colors = MaterialTheme.colorScheme
    val locale = LocalLocale.current.platformLocale
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier =
            Modifier
                .fillMaxSize()
                .testTag("vault_gallery_links_list"),
    ) {
        itemsIndexed(
            items = items,
            key = { _, item -> item.stableKey },
        ) { index, item ->
            val dateLabel = PrivateVaultThreadGalleryExtractor.formatShortDate(item.timestampMillis, locale = locale)
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = colors.surfaceContainerLow,
                border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("vault_gallery_link_item_$index"),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Link,
                            contentDescription = null,
                            tint = colors.primary,
                            modifier = Modifier.padding(top = 2.dp).size(20.dp),
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = item.displayUrl,
                                style = MaterialTheme.typography.titleSmall,
                                color = colors.primary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (dateLabel.isNotBlank()) {
                                Text(
                                    text = dateLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                            item.messageSnippet?.takeIf { it != item.displayUrl }?.let { snippet ->
                                Text(
                                    text = snippet,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        val showInChatCd =
                            item.displayUrl.takeIf { it.isNotBlank() }?.let {
                                stringResource(R.string.private_vault_gallery_show_in_chat_item_cd, it)
                            }
                        TextButton(
                            onClick = { onShowInChat(item.messageMetaId) },
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .then(
                                        if (showInChatCd != null) {
                                            Modifier.semantics { contentDescription = showInChatCd }
                                        } else {
                                            Modifier
                                        },
                                    ).testTag("vault_gallery_link_show_in_chat_$index"),
                        ) {
                            Text(text = stringResource(R.string.private_vault_gallery_show_in_chat))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VaultGalleryEmptyState(
    icon: ImageVector,
    title: String,
    message: String,
    testTag: String,
) {
    AccessibleStatePlaceholder(
        kind = AccessibleStatePlaceholderKind.Empty,
        title = title,
        message = message,
        icon = icon,
        iconTint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier =
            Modifier
                .fillMaxSize()
                .testTag(testTag),
    )
}

@Composable
private fun VaultGalleryFilteredEmptyState(onClearSearch: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(
        contentAlignment = Alignment.Center,
        modifier =
            Modifier
                .fillMaxSize()
                .testTag("vault_gallery_filtered_empty"),
    ) {
        val scrollModifier =
            if (constraints.hasBoundedHeight) {
                Modifier.verticalScroll(rememberScrollState())
            } else {
                Modifier
            }
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .then(scrollModifier)
                    .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Column(
                modifier =
                    Modifier.semantics(mergeDescendants = true) {
                        liveRegion = LiveRegionMode.Polite
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Search,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(40.dp),
                )
                Text(
                    text = stringResource(R.string.private_vault_gallery_filtered_empty_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.onSurface,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 12.dp),
                )
                Text(
                    text = stringResource(R.string.private_vault_gallery_filtered_empty_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 6.dp, bottom = 16.dp),
                )
            }
            OutlinedButton(
                onClick = onClearSearch,
                shape = CircleShape,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("vault_gallery_clear_search_btn"),
            ) {
                Text(text = stringResource(R.string.private_vault_clear_search_cta))
            }
        }
    }
}
