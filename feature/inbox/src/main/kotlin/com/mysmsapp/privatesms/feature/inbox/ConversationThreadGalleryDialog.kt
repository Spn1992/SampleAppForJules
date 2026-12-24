@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.PlayCircleOutline
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalDialog
import com.mysmsapp.privatesms.core.designsystem.component.SelectableActionCard
import com.mysmsapp.privatesms.core.designsystem.component.SelectionStateHolder
import com.mysmsapp.privatesms.core.designsystem.component.decodeSampledLocalImage
import com.mysmsapp.privatesms.core.designsystem.component.getCachedSampledLocalImage
import com.mysmsapp.privatesms.core.designsystem.component.rememberSelectionStateHolder
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduStagingStore
import com.mysmsapp.privatesms.intelligence.extractors.DeterministicOtpExtractor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

enum class ThreadGalleryTab {
    MEDIA,
    LINKS,
    FILES,
    STARRED,
}

data class ThreadGalleryStarredItem(
    val messageId: String,
    val body: String,
    val senderLabel: String,
    val timestampEpochMs: Long,
    val isOutbound: Boolean = false,
)

data class ThreadGalleryMediaItem(
    val messageId: String,
    val part: ThreadMmsPart,
    val timestampEpochMs: Long,
    val isVideo: Boolean,
    val sizeBytes: Long? = null,
)

data class ThreadGalleryLinkItem(
    val messageId: String,
    val rawUrl: String,
    val normalizedUrl: String,
    val displayUrl: String,
    val timestampEpochMs: Long,
    val isOtpMessage: Boolean,
    val requiresConfirmation: Boolean,
)

data class ThreadGalleryFileItem(
    val messageId: String,
    val part: ThreadMmsPart,
    val timestampEpochMs: Long,
    val displayName: String,
    val typeLabel: String,
    val sizeBytes: Long? = null,
)

data class ThreadGalleryContent(
    val media: List<ThreadGalleryMediaItem> = emptyList(),
    val links: List<ThreadGalleryLinkItem> = emptyList(),
    val files: List<ThreadGalleryFileItem> = emptyList(),
    val starred: List<ThreadGalleryStarredItem> = emptyList(),
    val storageSummary: ThreadGalleryStorageSummary = ThreadGalleryStorageSummary(),
    val hasTextCaptionByMessageId: Map<String, Boolean> = emptyMap(),
)

internal object ThreadGalleryExtractor {
    private val otpExtractor = DeterministicOtpExtractor()
    private val ignoredFileMimeTypes = setOf("text/plain", "application/smil")
    private const val GALLERY_DATE_PATTERN = "d MMM yyyy"

    private data class LinkSafetyFlags(
        val isSavedContact: Boolean,
        val hasPhishingBanner: Boolean,
    )

    private data class PartExtractionTarget(
        val outMedia: MutableList<ThreadGalleryMediaItem>,
        val outFiles: MutableList<ThreadGalleryFileItem>,
        val context: Context?,
    )

    fun extractFromRecords(
        records: List<ThreadSmsRecord>,
        isSavedContact: Boolean,
        hasPhishingBanner: Boolean,
        starredMessageIds: Set<String> = emptySet(),
        context: Context? = null,
    ): ThreadGalleryContent =
        extractFromRecordsInternal(
            records = records,
            safetyFlags = LinkSafetyFlags(isSavedContact = isSavedContact, hasPhishingBanner = hasPhishingBanner),
            starredMessageIds = starredMessageIds,
            context = context,
            isOtpBody = { otpExtractor.extract(it) != null },
        )

    internal fun extractFromRecordsWithOtpDetector(
        records: List<ThreadSmsRecord>,
        isSavedContact: Boolean = false,
        hasPhishingBanner: Boolean = false,
        isOtpBody: (String) -> Boolean,
    ): ThreadGalleryContent =
        extractFromRecordsInternal(
            records = records,
            safetyFlags = LinkSafetyFlags(isSavedContact = isSavedContact, hasPhishingBanner = hasPhishingBanner),
            starredMessageIds = emptySet(),
            context = null,
            isOtpBody = isOtpBody,
        )

    private fun extractFromRecordsInternal(
        records: List<ThreadSmsRecord>,
        safetyFlags: LinkSafetyFlags,
        starredMessageIds: Set<String>,
        context: Context?,
        isOtpBody: (String) -> Boolean,
    ): ThreadGalleryContent {
        val orderedRecords = recordsNewestFirst(records)
        val media = ArrayList<ThreadGalleryMediaItem>()
        val links = ArrayList<ThreadGalleryLinkItem>()
        val files = ArrayList<ThreadGalleryFileItem>()
        val starred = ArrayList<ThreadGalleryStarredItem>()
        val hasTextCaptionByMessageId = LinkedHashMap<String, Boolean>()
        val selfLabel = context?.getString(R.string.inbox_group_participants_you) ?: "You"

        val partTarget = PartExtractionTarget(outMedia = media, outFiles = files, context = context)

        for (record in orderedRecords) {
            if (record.isMms) {
                hasTextCaptionByMessageId[record.stableMessageId] = record.body.isNotBlank()
            }
            links +=
                extractLinksForMessage(
                    messageId = record.stableMessageId,
                    body = record.body,
                    timestampEpochMs = record.timestampEpochMs,
                    safetyFlags = safetyFlags,
                    resolveIsOtpMessage = { isOtpBody(record.body) },
                )
            extractPartsForMessage(
                messageId = record.stableMessageId,
                parts = record.mmsParts,
                timestampEpochMs = record.timestampEpochMs,
                target = partTarget,
            )
            if (record.stableMessageId in starredMessageIds) {
                starred +=
                    ThreadGalleryStarredItem(
                        messageId = record.stableMessageId,
                        body = record.body,
                        senderLabel = if (record.isOutbound) selfLabel else record.address,
                        timestampEpochMs = record.timestampEpochMs,
                        isOutbound = record.isOutbound,
                    )
            }
        }
        return ThreadGalleryContent(
            media = media,
            links = links,
            files = files,
            starred = starred,
            hasTextCaptionByMessageId = hasTextCaptionByMessageId,
        )
    }

    fun extractFromUiState(
        state: ConversationMoveUiState,
        context: Context? = null,
    ): ThreadGalleryContent {
        val safetyFlags =
            LinkSafetyFlags(
                isSavedContact = !state.contactDisplayName.isNullOrBlank() || !state.contactLookupKey.isNullOrBlank(),
                hasPhishingBanner = state.messages.any { it.decision.phishingBanner != null },
            )
        val orderedMessages = messagesNewestFirst(state.messages)
        val media = ArrayList<ThreadGalleryMediaItem>()
        val links = ArrayList<ThreadGalleryLinkItem>()
        val files = ArrayList<ThreadGalleryFileItem>()
        val starred = ArrayList<ThreadGalleryStarredItem>()
        val hasTextCaptionByMessageId = LinkedHashMap<String, Boolean>()
        val selfLabel = context?.getString(R.string.inbox_group_participants_you) ?: "You"

        val partTarget = PartExtractionTarget(outMedia = media, outFiles = files, context = context)

        for (item in orderedMessages) {
            val messageId = item.sms.messageId
            hasTextCaptionByMessageId[messageId] = item.sms.body.isNotBlank()
            links +=
                extractLinksForMessage(
                    messageId = messageId,
                    body = item.sms.body,
                    timestampEpochMs = item.sms.timestampEpochMs,
                    safetyFlags = safetyFlags,
                    resolveIsOtpMessage = { MessageLabel.OTP in item.decision.labels },
                )
            val parts = state.mmsMetaByMessageId[messageId]?.parts.orEmpty()
            extractPartsForMessage(
                messageId = messageId,
                parts = parts,
                timestampEpochMs = item.sms.timestampEpochMs,
                target = partTarget,
            )
            if (messageId in state.starredMessageIds) {
                val isOutbound = messageId in state.outboundMetaByMessageId
                starred +=
                    ThreadGalleryStarredItem(
                        messageId = messageId,
                        body = item.sms.body,
                        senderLabel =
                            if (isOutbound) {
                                selfLabel
                            } else {
                                state.contactDisplayName?.takeIf { it.isNotBlank() } ?: item.sms.sender
                            },
                        timestampEpochMs = item.sms.timestampEpochMs,
                        isOutbound = isOutbound,
                    )
            }
        }
        return ThreadGalleryContent(
            media = media,
            links = links,
            files = files,
            starred = starred,
            hasTextCaptionByMessageId = hasTextCaptionByMessageId,
        )
    }

    private fun compareRecordKey(
        a: ThreadSmsRecord,
        b: ThreadSmsRecord,
    ): Int {
        val tsCmp = a.timestampEpochMs.compareTo(b.timestampEpochMs)
        return if (tsCmp != 0) tsCmp else a.providerId.compareTo(b.providerId)
    }

    private fun recordsNewestFirst(records: List<ThreadSmsRecord>): List<ThreadSmsRecord> {
        if (records.size <= 1) return records
        var isDescending = true
        var isStrictlyAscending = true
        for (index in 1 until records.size) {
            val cmp = compareRecordKey(records[index - 1], records[index])
            if (cmp < 0) isDescending = false
            if (cmp >= 0) isStrictlyAscending = false
            if (!isDescending && !isStrictlyAscending) break
        }
        return when {
            isDescending -> records
            isStrictlyAscending -> records.asReversed()
            else ->
                records.sortedWith(
                    compareByDescending<ThreadSmsRecord> { it.timestampEpochMs }
                        .thenByDescending { it.providerId },
                )
        }
    }

    private fun messagesNewestFirst(messages: List<EvaluatedSmsMessage>): List<EvaluatedSmsMessage> {
        if (messages.size <= 1) return messages
        var isDescending = true
        var isStrictlyAscending = true
        for (index in 1 until messages.size) {
            val prevTs = messages[index - 1].sms.timestampEpochMs
            val currTs = messages[index].sms.timestampEpochMs
            if (prevTs < currTs) isDescending = false
            if (prevTs >= currTs) isStrictlyAscending = false
            if (!isDescending && !isStrictlyAscending) break
        }
        return when {
            isDescending -> messages
            isStrictlyAscending -> messages.asReversed()
            else -> messages.sortedByDescending { it.sms.timestampEpochMs }
        }
    }

    private fun extractLinksForMessage(
        messageId: String,
        body: String,
        timestampEpochMs: Long,
        safetyFlags: LinkSafetyFlags,
        resolveIsOtpMessage: () -> Boolean,
    ): List<ThreadGalleryLinkItem> {
        if (body.isBlank()) return emptyList()
        val detected = ConversationLinkDetector.detectUrlLinks(body)
        if (detected.isEmpty()) return emptyList()
        val isOtpMessage = resolveIsOtpMessage()
        val result = ArrayList<ThreadGalleryLinkItem>(detected.size)
        for (span in detected) {
            val assessment =
                ConversationLinkDetector.assessUrlSafety(
                    url = span.normalizedTarget,
                    isSavedContact = safetyFlags.isSavedContact,
                    isOtpMessage = isOtpMessage,
                    hasPhishingBanner = safetyFlags.hasPhishingBanner,
                )
            result +=
                ThreadGalleryLinkItem(
                    messageId = messageId,
                    rawUrl = span.rawText,
                    normalizedUrl = assessment.normalizedUrl,
                    displayUrl = assessment.displayUrl,
                    timestampEpochMs = timestampEpochMs,
                    isOtpMessage = isOtpMessage,
                    requiresConfirmation = assessment.requiresConfirmation,
                )
        }
        return result
    }

    private fun extractPartsForMessage(
        messageId: String,
        parts: List<ThreadMmsPart>,
        timestampEpochMs: Long,
        target: PartExtractionTarget,
    ) {
        for (part in parts) {
            val normalizedMime = MmsPduStagingStore.normalizeBaseMimeType(part.contentType)
            when {
                normalizedMime.startsWith("image/") -> {
                    target.outMedia +=
                        ThreadGalleryMediaItem(
                            messageId = messageId,
                            part = part,
                            timestampEpochMs = timestampEpochMs,
                            isVideo = false,
                        )
                }

                normalizedMime.startsWith("video/") -> {
                    target.outMedia +=
                        ThreadGalleryMediaItem(
                            messageId = messageId,
                            part = part,
                            timestampEpochMs = timestampEpochMs,
                            isVideo = true,
                        )
                }

                normalizedMime !in ignoredFileMimeTypes && normalizedMime.isNotBlank() -> {
                    val label = friendlyMediaTypeLabel(normalizedMime, target.context)
                    val fallbackName =
                        target.context?.getString(R.string.inbox_gallery_attachment_fallback, label)
                            ?: "Attachment ($label)"
                    target.outFiles +=
                        ThreadGalleryFileItem(
                            messageId = messageId,
                            part = part,
                            timestampEpochMs = timestampEpochMs,
                            displayName = part.filename?.takeIf { it.isNotBlank() } ?: fallbackName,
                            typeLabel = label.replaceFirstChar { it.titlecase(Locale.getDefault()) },
                        )
                }
            }
        }
    }

    internal fun formatShortDate(
        timestampEpochMs: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String {
        if (timestampEpochMs <= 0L) return ""
        return runCatching {
            Instant
                .ofEpochMilli(timestampEpochMs)
                .atZone(zoneId)
                .format(InboxFormattingCache.dateTimeFormatter(GALLERY_DATE_PATTERN, locale))
        }.getOrDefault("")
    }
}

@Composable
@Suppress("LongParameterList", "CyclomaticComplexMethod")
internal fun ConversationThreadGalleryDialog(
    threadTitle: String,
    content: ThreadGalleryContent,
    isLoading: Boolean,
    onDismiss: () -> Unit,
    onOpenPhoto: (List<ThreadMmsPart>, Int) -> Unit,
    onOpenMediaFile: (ThreadMmsPart) -> Unit,
    onOpenLink: (ThreadGalleryLinkItem) -> Unit,
    onShowInChat: (String) -> Unit,
    initialTab: ThreadGalleryTab = ThreadGalleryTab.MEDIA,
    onUnstarMessage: ((String) -> Unit)? = null,
    isSmsRoleHeld: Boolean = true,
    hasTextCaptionByMessageId: Map<String, Boolean> = emptyMap(),
    onDeleteSelectedParts: (suspend (List<ThreadMmsPart>) -> GalleryPartDeleteResult)? = null,
    onBatchExportParts: (suspend (List<ThreadMmsPart>) -> MmsMediaBatchSaveResult)? = null,
    bulkActionScope: CoroutineScope? = null,
    isEnrichingSizes: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val resources = LocalResources.current
    val locale = LocalLocale.current.platformLocale
    val dialogCoroutineScope = rememberCoroutineScope()
    val effectiveBulkScope = bulkActionScope ?: dialogCoroutineScope
    var selectedTab by remember(initialTab) { mutableStateOf(initialTab) }
    var sortOrder by remember { mutableStateOf(ThreadGallerySortOrder.NEWEST_FIRST) }
    var isSelectionMode by remember { mutableStateOf(false) }
    val selectedPartUrisState = remember { mutableStateOf<Set<String>>(emptySet()) }
    var isBulkOperationRunning by remember { mutableStateOf(false) }
    var bulkStatusMessage by remember { mutableStateOf<String?>(null) }
    var showDeleteConfirmDialog by remember { mutableStateOf(false) }

    val sortedMedia =
        remember(content.media, sortOrder) {
            ThreadGalleryStorageHelpers.sortMediaItems(content.media, sortOrder)
        }
    val sortedFiles =
        remember(content.files, sortOrder) {
            ThreadGalleryStorageHelpers.sortFileItems(content.files, sortOrder)
        }
    val imageParts =
        remember(sortedMedia) {
            sortedMedia.filterNot { it.isVideo }.map { it.part }
        }
    val effectiveStorageSummary =
        remember(content) {
            if (content.storageSummary.totalAttachmentCount > 0 || (content.media.isEmpty() && content.files.isEmpty())) {
                content.storageSummary
            } else {
                ThreadGalleryStorageHelpers.computeStorageSummary(content.media, content.files)
            }
        }
    val partByUri =
        remember(content.media, content.files) {
            buildMap<String, Pair<ThreadMmsPart, Long>> {
                content.media.forEach { put(it.part.partUri.toString(), it.part to (it.sizeBytes ?: 0L)) }
                content.files.forEach { put(it.part.partUri.toString(), it.part to (it.sizeBytes ?: 0L)) }
            }
        }
    val activeSelectedUrisState: State<Set<String>> =
        remember(partByUri, selectedPartUrisState) {
            derivedStateOf {
                selectedPartUrisState.value.filterTo(LinkedHashSet()) { it in partByUri }
            }
        }
    val activeSelectedUris = activeSelectedUrisState.value
    val selectedParts =
        remember(activeSelectedUris, partByUri) {
            activeSelectedUris.mapNotNull { partByUri[it]?.first }
        }
    val selectedBytes =
        remember(activeSelectedUris, partByUri) {
            activeSelectedUris.sumOf { (partByUri[it]?.second ?: 0L).coerceAtLeast(0L) }
        }
    val activeTabSelectableUris =
        remember(selectedTab, sortedMedia, sortedFiles) {
            when (selectedTab) {
                ThreadGalleryTab.MEDIA -> sortedMedia.map { it.part.partUri.toString() }.toSet()
                ThreadGalleryTab.FILES -> sortedFiles.map { it.part.partUri.toString() }.toSet()
                else -> emptySet()
            }
        }
    val canSelectOnCurrentTab = activeTabSelectableUris.isNotEmpty()
    val allVisibleSelected =
        activeTabSelectableUris.isNotEmpty() && activeTabSelectableUris.all { it in activeSelectedUris }

    val toggleSelection: (String) -> Unit =
        remember(activeSelectedUrisState, selectedPartUrisState) {
            { uriKey: String ->
                isSelectionMode = true
                val current = activeSelectedUrisState.value
                selectedPartUrisState.value =
                    if (uriKey in current) {
                        current - uriKey
                    } else {
                        current + uriKey
                    }
            }
        }
    val exitSelection: () -> Unit =
        remember(selectedPartUrisState) {
            {
                isSelectionMode = false
                selectedPartUrisState.value = emptySet()
            }
        }
    val onMediaClick: (ThreadGalleryMediaItem) -> Unit =
        remember(imageParts, onOpenMediaFile, onOpenPhoto) {
            { item: ThreadGalleryMediaItem ->
                if (item.isVideo) {
                    onOpenMediaFile(item.part)
                } else {
                    val idx =
                        imageParts
                            .indexOfFirst { it.partUri == item.part.partUri }
                            .coerceAtLeast(0)
                    onOpenPhoto(imageParts, idx)
                }
            }
        }
    val onFileClick: (ThreadGalleryFileItem) -> Unit =
        remember(onOpenMediaFile) {
            { item: ThreadGalleryFileItem -> onOpenMediaFile(item.part) }
        }

    MySmsModalDialog(
        onDismissRequest = {
            if (isSelectionMode) {
                exitSelection()
            } else {
                onDismiss()
            }
        },
        fullScreen = true,
        containerColor = colors.surface,
        contentColor = colors.onSurface,
        testTag = "thread_gallery_dialog",
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(colors.surface)
                    .navigationBarsPadding(),
        ) {
            if (isSelectionMode && canSelectOnCurrentTab) {
                ThreadGallerySelectionTopBar(
                    selectedCount = selectedParts.size,
                    selectedBytes = selectedBytes,
                    allVisibleSelected = allVisibleSelected,
                    onExitSelection = exitSelection,
                    onToggleSelectAll = {
                        selectedPartUrisState.value =
                            if (allVisibleSelected) {
                                activeSelectedUris - activeTabSelectableUris
                            } else {
                                activeSelectedUris + activeTabSelectableUris
                            }
                    },
                )
            } else {
                Surface(
                    color = colors.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .statusBarsPadding()
                                .padding(horizontal = 4.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = onDismiss,
                            modifier =
                                Modifier
                                    .size(48.dp)
                                    .testTag("thread_gallery_close"),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.inbox_gallery_close_cd),
                                tint = colors.onSurface,
                            )
                        }
                        Column(modifier = Modifier.weight(1f).padding(horizontal = 8.dp)) {
                            Text(
                                text = stringResource(R.string.inbox_menu_media_links_files),
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.onSurface,
                                modifier = Modifier.semantics { heading() },
                            )
                            if (threadTitle.isNotBlank()) {
                                Text(
                                    text = threadTitle,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                        }
                        if (!isLoading && canSelectOnCurrentTab) {
                            TextButton(
                                onClick = { isSelectionMode = true },
                                modifier =
                                    Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("thread_gallery_enter_selection"),
                            ) {
                                Text(text = stringResource(R.string.inbox_gallery_select_action))
                            }
                        }
                    }
                }
            }

            PrimaryScrollableTabRow(
                selectedTabIndex = selectedTab.ordinal,
                containerColor = colors.surfaceContainerLow,
                edgePadding = 8.dp,
            ) {
                Tab(
                    selected = selectedTab == ThreadGalleryTab.MEDIA,
                    onClick = { selectedTab = ThreadGalleryTab.MEDIA },
                    text = {
                        Text(
                            text =
                                if (content.media.isNotEmpty()) {
                                    stringResource(R.string.inbox_gallery_tab_media_count, content.media.size)
                                } else {
                                    stringResource(R.string.inbox_gallery_tab_media)
                                },
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("thread_gallery_tab_media"),
                )
                Tab(
                    selected = selectedTab == ThreadGalleryTab.LINKS,
                    onClick = {
                        selectedTab = ThreadGalleryTab.LINKS
                        exitSelection()
                    },
                    text = {
                        Text(
                            text =
                                if (content.links.isNotEmpty()) {
                                    stringResource(R.string.inbox_gallery_tab_links_count, content.links.size)
                                } else {
                                    stringResource(R.string.inbox_gallery_tab_links)
                                },
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("thread_gallery_tab_links"),
                )
                Tab(
                    selected = selectedTab == ThreadGalleryTab.FILES,
                    onClick = { selectedTab = ThreadGalleryTab.FILES },
                    text = {
                        Text(
                            text =
                                if (content.files.isNotEmpty()) {
                                    stringResource(R.string.inbox_gallery_tab_files_count, content.files.size)
                                } else {
                                    stringResource(R.string.inbox_gallery_tab_files)
                                },
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("thread_gallery_tab_files"),
                )
                Tab(
                    selected = selectedTab == ThreadGalleryTab.STARRED,
                    onClick = {
                        selectedTab = ThreadGalleryTab.STARRED
                        exitSelection()
                    },
                    text = {
                        Text(
                            text =
                                if (content.starred.isNotEmpty()) {
                                    stringResource(R.string.inbox_gallery_tab_starred_count, content.starred.size)
                                } else {
                                    stringResource(R.string.inbox_gallery_tab_starred)
                                },
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("thread_gallery_tab_starred"),
                )
            }

            bulkStatusMessage?.let { status ->
                Surface(
                    color = colors.secondaryContainer,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("thread_gallery_bulk_status"),
                ) {
                    Text(
                        text = status,
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }

            if (!isLoading && (selectedTab == ThreadGalleryTab.MEDIA || selectedTab == ThreadGalleryTab.FILES)) {
                ThreadGalleryStorageSummaryCard(
                    summary = effectiveStorageSummary,
                    sortOrder = sortOrder,
                    onToggleSortOrder = {
                        sortOrder =
                            if (sortOrder == ThreadGallerySortOrder.NEWEST_FIRST) {
                                ThreadGallerySortOrder.LARGEST_FIRST
                            } else {
                                ThreadGallerySortOrder.NEWEST_FIRST
                            }
                    },
                    isEnrichingSizes = isEnrichingSizes,
                )
            }

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (isLoading) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        AccessibleProgressIndicator(
                            contentDescription = stringResource(R.string.inbox_gallery_loading_cd),
                            modifier = Modifier.testTag("thread_gallery_loading"),
                        )
                    }
                } else {
                    when (selectedTab) {
                        ThreadGalleryTab.MEDIA ->
                            ThreadGalleryMediaTab(
                                items = sortedMedia,
                                isSelectionMode = isSelectionMode,
                                selectedPartUrisState = activeSelectedUrisState,
                                onToggleSelect = toggleSelection,
                                onMediaClick = onMediaClick,
                                onShowInChat = onShowInChat,
                            )

                        ThreadGalleryTab.LINKS ->
                            ThreadGalleryLinksTab(
                                items = content.links,
                                onLinkClick = onOpenLink,
                                onShowInChat = onShowInChat,
                            )

                        ThreadGalleryTab.FILES ->
                            ThreadGalleryFilesTab(
                                items = sortedFiles,
                                isSelectionMode = isSelectionMode,
                                selectedPartUrisState = activeSelectedUrisState,
                                onToggleSelect = toggleSelection,
                                onFileClick = onFileClick,
                                onShowInChat = onShowInChat,
                            )

                        ThreadGalleryTab.STARRED ->
                            ThreadGalleryStarredTab(
                                items = content.starred,
                                onShowInChat = onShowInChat,
                                onUnstarMessage = onUnstarMessage,
                            )
                    }
                }
            }

            if (isSelectionMode && canSelectOnCurrentTab) {
                ThreadGalleryBulkActionBar(
                    selectedCount = selectedParts.size,
                    isBusy = isBulkOperationRunning,
                    isSmsRoleHeld = isSmsRoleHeld,
                    canDelete = onDeleteSelectedParts != null,
                    onExportSelected = {
                        if (selectedParts.isEmpty() || isBulkOperationRunning) return@ThreadGalleryBulkActionBar
                        val partsToExport = selectedParts.toList()
                        isBulkOperationRunning = true
                        effectiveBulkScope.launch {
                            val result =
                                onBatchExportParts?.invoke(partsToExport)
                                    ?: saveMmsMediaBatchToDevice(context, partsToExport)
                            isBulkOperationRunning = false
                            if (result.cancelled) {
                                return@launch
                            }
                            bulkStatusMessage =
                                when {
                                    result.failedCount == 0 && result.savedCount > 0 ->
                                        resources.getQuantityString(
                                            R.plurals.inbox_gallery_batch_export_success,
                                            result.savedCount,
                                            result.savedCount,
                                        )
                                    result.savedCount > 0 && result.failedCount > 0 ->
                                        resources.getString(
                                            R.string.inbox_gallery_batch_export_partial,
                                            result.savedCount,
                                            result.failedCount,
                                        )
                                    else ->
                                        result.errorMessage
                                            ?: resources.getString(R.string.inbox_gallery_batch_export_failed)
                                }
                            if (result.savedCount > 0 && result.failedCount == 0) {
                                exitSelection()
                            }
                        }
                    },
                    onDeleteSelected = {
                        if (selectedParts.isNotEmpty() && isSmsRoleHeld && onDeleteSelectedParts != null) {
                            showDeleteConfirmDialog = true
                        }
                    },
                )
            }
        }

        if (showDeleteConfirmDialog && selectedParts.isNotEmpty()) {
            val mergedHasTextCaptionByMessageId =
                remember(content.hasTextCaptionByMessageId, hasTextCaptionByMessageId) {
                    content.hasTextCaptionByMessageId + hasTextCaptionByMessageId
                }
            val affectedAttachmentOnlyCount =
                remember(content, activeSelectedUris, mergedHasTextCaptionByMessageId) {
                    ThreadGalleryStorageHelpers.countAffectedAttachmentOnlyMms(
                        content = content,
                        selectedPartUris = activeSelectedUris,
                        hasTextCaptionByMessageId = mergedHasTextCaptionByMessageId,
                    )
                }
            ThreadGalleryDeleteConfirmDialog(
                selectedCount = selectedParts.size,
                selectedBytes = selectedBytes,
                affectedAttachmentOnlyMmsCount = affectedAttachmentOnlyCount,
                onDismiss = { showDeleteConfirmDialog = false },
                onConfirmDelete = {
                    showDeleteConfirmDialog = false
                    val deleter = onDeleteSelectedParts ?: return@ThreadGalleryDeleteConfirmDialog
                    val partsToDelete = selectedParts.toList()
                    val previousSelectedUris = activeSelectedUris.toSet()
                    isBulkOperationRunning = true
                    effectiveBulkScope.launch {
                        val result = deleter(partsToDelete)
                        isBulkOperationRunning = false
                        bulkStatusMessage =
                            when {
                                result.blockedBySmsRole ->
                                    resources.getString(R.string.inbox_gallery_readonly_delete_notice)
                                result.deletedCount > 0 && result.failedCount == 0 ->
                                    resources.getQuantityString(
                                        R.plurals.inbox_gallery_bulk_delete_success,
                                        result.deletedCount,
                                        result.deletedCount,
                                        ThreadGalleryStorageHelpers.formatByteSize(result.reclaimedBytes, locale),
                                    )
                                result.deletedCount > 0 ->
                                    resources.getString(
                                        R.string.inbox_gallery_bulk_delete_partial,
                                        result.deletedCount,
                                        result.failedCount,
                                    )
                                else ->
                                    resources.getString(R.string.inbox_all_messages_delete_unavailable)
                            }
                        when {
                            result.blockedBySmsRole -> Unit
                            result.deletedCount > 0 && result.failedCount == 0 -> exitSelection()
                            result.deletedPartUris.isNotEmpty() -> {
                                val remaining = previousSelectedUris - result.deletedPartUris
                                if (remaining.isEmpty()) {
                                    exitSelection()
                                } else {
                                    selectedPartUrisState.value = remaining
                                }
                            }
                        }
                    }
                },
            )
        }
    }
}

internal var onThreadGalleryMediaTileComposedForTest: ((String) -> Unit)? = null
internal var onThreadGalleryFileCardComposedForTest: ((String) -> Unit)? = null

@Composable
private fun ThreadGalleryMediaTab(
    items: List<ThreadGalleryMediaItem>,
    isSelectionMode: Boolean,
    selectedPartUrisState: State<Set<String>>,
    onToggleSelect: (String) -> Unit,
    onMediaClick: (ThreadGalleryMediaItem) -> Unit,
    onShowInChat: (String) -> Unit,
) {
    if (items.isEmpty()) {
        ThreadGalleryEmptyState(
            icon = Icons.Outlined.Image,
            message = stringResource(R.string.inbox_gallery_empty_media),
            testTag = "thread_gallery_empty_media",
        )
        return
    }
    val selectionState = rememberSelectionStateHolder(selectedPartUrisState)
    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        contentPadding = PaddingValues(12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier =
            Modifier
                .fillMaxSize()
                .testTag("thread_gallery_media_grid"),
    ) {
        itemsIndexed(
            items = items,
            key = { _, item -> ThreadGalleryItemKeys.mediaKey(item) },
        ) { index, item ->
            ThreadGalleryMediaTileSelectionSlot(
                item = item,
                index = index,
                isSelectionMode = isSelectionMode,
                selectionState = selectionState,
                onToggleSelect = onToggleSelect,
                onMediaClick = onMediaClick,
                onShowInChat = onShowInChat,
            )
        }
    }
}

@Composable
private fun ThreadGalleryMediaTileSelectionSlot(
    item: ThreadGalleryMediaItem,
    index: Int,
    isSelectionMode: Boolean,
    selectionState: SelectionStateHolder<String>,
    onToggleSelect: (String) -> Unit,
    onMediaClick: (ThreadGalleryMediaItem) -> Unit,
    onShowInChat: (String) -> Unit,
) {
    val uriKey = item.part.partUri.toString()
    val isSelected = selectionState.isSelected(uriKey)
    val onClick =
        remember(item, uriKey, isSelectionMode, onToggleSelect, onMediaClick) {
            {
                if (isSelectionMode) {
                    onToggleSelect(uriKey)
                } else {
                    onMediaClick(item)
                }
            }
        }
    val onLongClick = remember(uriKey, onToggleSelect) { { onToggleSelect(uriKey) } }
    val onShowItemInChat = remember(item.messageId, onShowInChat) { { onShowInChat(item.messageId) } }
    onThreadGalleryMediaTileComposedForTest?.invoke(uriKey)
    ThreadGalleryMediaTile(
        item = item,
        index = index,
        isSelectionMode = isSelectionMode,
        isSelected = isSelected,
        onClick = onClick,
        onLongClick = onLongClick,
        onShowInChat = onShowItemInChat,
    )
}

@Composable
@Suppress("LongParameterList")
private fun ThreadGalleryMediaTile(
    item: ThreadGalleryMediaItem,
    index: Int,
    isSelectionMode: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onShowInChat: () -> Unit,
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val locale = LocalLocale.current.platformLocale
    val selectedStateLabel = stringResource(R.string.inbox_gallery_item_selected_state)
    val notSelectedStateLabel = stringResource(R.string.inbox_gallery_item_not_selected_state)
    val uriString = item.part.partUri.toString()
    val cachedThumbnail =
        remember(uriString, item.isVideo) {
            if (item.isVideo) {
                null
            } else {
                getCachedSampledLocalImage(
                    uriString = uriString,
                    maxDimensionPx = THREAD_GALLERY_THUMBNAIL_MAX_DIMENSION_PX,
                )
            }
        }
    val thumbnail by produceState<ImageBitmap?>(
        initialValue = cachedThumbnail,
        key1 = uriString,
        key2 = item.isVideo,
    ) {
        if (item.isVideo) {
            value = null
            return@produceState
        }
        if (cachedThumbnail != null) {
            value = cachedThumbnail
            return@produceState
        }
        value = null
        value =
            withContext(Dispatchers.IO) {
                decodeSampledLocalImage(
                    context = context,
                    uriString = uriString,
                    maxDimensionPx = THREAD_GALLERY_THUMBNAIL_MAX_DIMENSION_PX,
                )
            }
    }
    val resolvedThumbnail = cachedThumbnail ?: thumbnail

    val mediaLabel =
        item.part.filename
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: stringResource(
                if (item.isVideo) {
                    R.string.inbox_gallery_video_attachment_cd
                } else {
                    R.string.inbox_gallery_shared_photo_cd
                },
            )
    val openMediaLabel =
        stringResource(
            if (item.isVideo) R.string.inbox_gallery_open_video_action else R.string.inbox_gallery_open_photo_action,
        )
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = colors.surfaceContainerHigh,
        border =
            BorderStroke(
                width = if (isSelected) 2.dp else 1.dp,
                color = if (isSelected) colors.primary else LocalPrivateSmsExtendedColors.current.controlBorder,
            ),
        modifier =
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(MaterialTheme.shapes.medium)
                .semantics {
                    contentDescription = mediaLabel
                    if (isSelectionMode) {
                        selected = isSelected
                        stateDescription = if (isSelected) selectedStateLabel else notSelectedStateLabel
                    }
                }.combinedClickable(
                    role = Role.Button,
                    onClickLabel = openMediaLabel,
                    onClick = onClick,
                    onLongClick = onLongClick,
                ).testTag("thread_gallery_media_item_$index"),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            ThreadGalleryMediaTileContent(
                thumbnail = resolvedThumbnail,
                item = item,
                mediaLabel = mediaLabel,
                index = index,
                isSelectionMode = isSelectionMode,
                isSelected = isSelected,
                locale = locale,
                onShowInChat = onShowInChat,
            )
        }
    }
}

@Composable
@Suppress("LongParameterList")
private fun androidx.compose.foundation.layout.BoxScope.ThreadGalleryMediaTileContent(
    thumbnail: ImageBitmap?,
    item: ThreadGalleryMediaItem,
    mediaLabel: String,
    index: Int,
    isSelectionMode: Boolean,
    isSelected: Boolean,
    locale: java.util.Locale,
    onShowInChat: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    if (thumbnail != null) {
        Image(
            bitmap = thumbnail,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
    } else {
        Icon(
            imageVector = if (item.isVideo) Icons.Outlined.PlayCircleOutline else Icons.Outlined.BrokenImage,
            contentDescription = null,
            tint = colors.onSurfaceVariant,
            modifier = Modifier.size(32.dp).align(Alignment.Center),
        )
    }

    if (item.isVideo) {
        Surface(
            color = Color.Black.copy(alpha = 0.55f),
            shape = CircleShape,
            modifier = Modifier.align(Alignment.Center).size(36.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Outlined.PlayCircleOutline,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(24.dp),
                )
            }
        }
    }

    item.sizeBytes?.takeIf { it > 0L }?.let { bytes ->
        Surface(
            color = Color.Black.copy(alpha = 0.65f),
            shape = MaterialTheme.shapes.extraSmall,
            modifier =
                Modifier
                    .align(Alignment.TopStart)
                    .padding(4.dp)
                    .testTag("thread_gallery_media_size_$index"),
        ) {
            Text(
                text = ThreadGalleryStorageHelpers.formatByteSize(bytes, locale),
                style = MaterialTheme.typography.labelSmall,
                color = Color.White,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
            )
        }
    }

    if (isSelectionMode) {
        Surface(
            color = Color.Black.copy(alpha = 0.55f),
            shape = CircleShape,
            modifier =
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .size(28.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = if (isSelected) Icons.Filled.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
                    contentDescription = null,
                    tint = Color.White,
                    modifier =
                        Modifier
                            .size(20.dp)
                            .testTag("thread_gallery_media_checkbox_$index"),
                )
            }
        }
    } else {
        Surface(
            color = Color.Black.copy(alpha = 0.55f),
            shape = CircleShape,
            modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp).size(48.dp),
        ) {
            IconButton(
                onClick = onShowInChat,
                modifier = Modifier.size(48.dp).testTag("thread_gallery_media_show_in_chat_$index"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.ChatBubbleOutline,
                    contentDescription = stringResource(R.string.inbox_gallery_show_item_in_chat_cd, mediaLabel),
                    tint = Color.White,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun ThreadGalleryLinksTab(
    items: List<ThreadGalleryLinkItem>,
    onLinkClick: (ThreadGalleryLinkItem) -> Unit,
    onShowInChat: (String) -> Unit,
) {
    if (items.isEmpty()) {
        ThreadGalleryEmptyState(
            icon = Icons.Outlined.Link,
            message = stringResource(R.string.inbox_gallery_empty_links),
            testTag = "thread_gallery_empty_links",
        )
        return
    }
    val colors = MaterialTheme.colorScheme
    val locale = LocalLocale.current.platformLocale
    val keyedLinks = remember(items) { ThreadGalleryItemKeys.buildKeyedLinks(items) }
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier =
            Modifier
                .fillMaxSize()
                .testTag("thread_gallery_links_list"),
    ) {
        itemsIndexed(
            items = keyedLinks,
            key = { _, keyedItem -> keyedItem.stableKey },
        ) { index, keyedItem ->
            val item = keyedItem.item
            SelectableActionCard(
                isSelected = false,
                isSelectionMode = false,
                onToggleSelect = {},
                onPrimaryClick = { onLinkClick(item) },
                primaryClickLabel = stringResource(R.string.inbox_gallery_open_link_action, item.displayUrl),
                showCheckbox = false,
                containerColor = colors.surfaceContainerLow,
                border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                sectionSpacing = 6.dp,
                contentVerticalSpacing = 6.dp,
                contentModifier = Modifier.testTag("thread_gallery_link_item_$index"),
                actions = {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(
                            onClick = { onShowInChat(item.messageId) },
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("thread_gallery_link_show_in_chat_$index"),
                        ) {
                            Text(stringResource(R.string.inbox_gallery_show_in_chat))
                        }
                    }
                },
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = if (item.requiresConfirmation) Icons.Outlined.WarningAmber else Icons.Outlined.Link,
                        contentDescription = null,
                        tint = if (item.requiresConfirmation) colors.error else colors.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = item.displayUrl,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = colors.primary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
                val dateText = ThreadGalleryExtractor.formatShortDate(item.timestampEpochMs, locale = locale)
                Text(
                    text =
                        if (item.requiresConfirmation && dateText.isNotEmpty()) {
                            stringResource(R.string.inbox_gallery_verify_before_opening_dated, dateText)
                        } else if (item.requiresConfirmation) {
                            stringResource(R.string.inbox_gallery_verify_before_opening)
                        } else {
                            dateText
                        },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (item.requiresConfirmation) colors.error else colors.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ThreadGalleryFilesTab(
    items: List<ThreadGalleryFileItem>,
    isSelectionMode: Boolean,
    selectedPartUrisState: State<Set<String>>,
    onToggleSelect: (String) -> Unit,
    onFileClick: (ThreadGalleryFileItem) -> Unit,
    onShowInChat: (String) -> Unit,
) {
    if (items.isEmpty()) {
        ThreadGalleryEmptyState(
            icon = Icons.Outlined.AttachFile,
            message = stringResource(R.string.inbox_gallery_empty_files),
            testTag = "thread_gallery_empty_files",
        )
        return
    }
    val selectionState = rememberSelectionStateHolder(selectedPartUrisState)
    val selectedStateLabel = stringResource(R.string.inbox_gallery_item_selected_state)
    val notSelectedStateLabel = stringResource(R.string.inbox_gallery_item_not_selected_state)
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier =
            Modifier
                .fillMaxSize()
                .testTag("thread_gallery_files_list"),
    ) {
        itemsIndexed(
            items = items,
            key = { _, item -> ThreadGalleryItemKeys.fileKey(item) },
        ) { index, item ->
            ThreadGalleryFileItemSelectionSlot(
                item = item,
                index = index,
                isSelectionMode = isSelectionMode,
                selectionState = selectionState,
                selectedStateLabel = selectedStateLabel,
                notSelectedStateLabel = notSelectedStateLabel,
                onToggleSelect = onToggleSelect,
                onFileClick = onFileClick,
                onShowInChat = onShowInChat,
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun ThreadGalleryFileItemSelectionSlot(
    item: ThreadGalleryFileItem,
    index: Int,
    isSelectionMode: Boolean,
    selectionState: SelectionStateHolder<String>,
    selectedStateLabel: String,
    notSelectedStateLabel: String,
    onToggleSelect: (String) -> Unit,
    onFileClick: (ThreadGalleryFileItem) -> Unit,
    onShowInChat: (String) -> Unit,
) {
    val uriKey = item.part.partUri.toString()
    val isSelected = selectionState.isSelected(uriKey)
    val onToggle = remember(uriKey, onToggleSelect) { { onToggleSelect(uriKey) } }
    val onOpenFile = remember(item, onFileClick) { { onFileClick(item) } }
    val onShowItemInChat = remember(item.messageId, onShowInChat) { { onShowInChat(item.messageId) } }
    onThreadGalleryFileCardComposedForTest?.invoke(uriKey)
    ThreadGalleryFileItemCard(
        item = item,
        index = index,
        isSelectionMode = isSelectionMode,
        isSelected = isSelected,
        selectedStateLabel = selectedStateLabel,
        notSelectedStateLabel = notSelectedStateLabel,
        onToggleSelect = onToggle,
        onFileClick = onOpenFile,
        onShowInChat = onShowItemInChat,
    )
}

@Composable
@Suppress("LongParameterList")
internal fun ThreadGalleryFileItemCard(
    item: ThreadGalleryFileItem,
    index: Int,
    isSelectionMode: Boolean,
    isSelected: Boolean,
    selectedStateLabel: String,
    notSelectedStateLabel: String,
    onToggleSelect: () -> Unit,
    onFileClick: () -> Unit,
    onShowInChat: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val locale = LocalLocale.current.platformLocale
    val normalizedMime = MmsPduStagingStore.normalizeBaseMimeType(item.part.contentType)
    val localizedMediaLabel = friendlyMediaTypeLabel(normalizedMime, context)
    val resolvedTypeLabel = localizedMediaLabel.replaceFirstChar { it.titlecase(locale) }
    val resolvedDisplayName =
        item.part.filename?.takeIf { it.isNotBlank() }
            ?: stringResource(R.string.inbox_gallery_attachment_fallback, localizedMediaLabel)
    val subtitle = formatThreadGalleryFileSubtitle(item, resolvedTypeLabel, locale)
    val openFileLabel = stringResource(R.string.inbox_gallery_open_file_action, resolvedDisplayName)
    val selectionActionLabel =
        stringResource(
            if (isSelected) {
                R.string.inbox_gallery_deselect_file_action
            } else {
                R.string.inbox_gallery_select_file_action
            },
            resolvedDisplayName,
        )
    val selectionStateDesc = if (isSelected) selectedStateLabel else notSelectedStateLabel
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val allowFullWrap = LocalDensity.current.fontScale >= 1.3f || maxWidth < 300.dp
        val stackAction = !isSelectionMode && allowFullWrap
        val showInChatButton: @Composable () -> Unit = {
            TextButton(
                onClick = onShowInChat,
                modifier = Modifier.heightIn(min = 48.dp).testTag("thread_gallery_file_show_in_chat_$index"),
            ) {
                Text(stringResource(R.string.inbox_gallery_show_in_chat))
            }
        }
        SelectableActionCard(
            isSelected = isSelected,
            isSelectionMode = isSelectionMode,
            onToggleSelect = onToggleSelect,
            onPrimaryClick = onFileClick,
            onLongClick = onToggleSelect,
            primaryClickLabel = openFileLabel,
            selectionClickLabel = selectionActionLabel,
            stateDescription = if (isSelectionMode) selectionStateDesc else null,
            showCheckbox = false,
            containerColor = if (isSelected) colors.secondaryContainer.copy(alpha = 0.45f) else colors.surfaceContainerLow,
            border =
                BorderStroke(
                    width = if (isSelected) 2.dp else 1.dp,
                    color = if (isSelected) colors.primary else LocalPrivateSmsExtendedColors.current.controlBorder,
                ),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
            sectionSpacing = 6.dp,
            contentVerticalSpacing = 0.dp,
            contentRowAlignment = if (allowFullWrap) Alignment.Top else Alignment.CenterVertically,
            contentModifier = Modifier.testTag("thread_gallery_file_item_$index"),
            trailingActions = if (!isSelectionMode && !stackAction) showInChatButton else null,
            actions =
                if (stackAction) {
                    { ThreadGalleryStackedFileActions(showInChatButton) }
                } else {
                    null
                },
        ) {
            ThreadGalleryFileItemCardBody(
                index = index,
                displayName = resolvedDisplayName,
                subtitle = subtitle,
                isSelectionMode = isSelectionMode,
                isSelected = isSelected,
                allowFullWrap = allowFullWrap,
            )
        }
    }
}

@Composable
private fun ThreadGalleryStarredTab(
    items: List<ThreadGalleryStarredItem>,
    onShowInChat: (String) -> Unit,
    onUnstarMessage: ((String) -> Unit)?,
) {
    if (items.isEmpty()) {
        ThreadGalleryEmptyState(
            icon = Icons.Outlined.StarOutline,
            message = stringResource(R.string.inbox_gallery_empty_starred),
            testTag = "thread_gallery_empty_starred",
        )
        return
    }
    val colors = MaterialTheme.colorScheme
    val extended = LocalPrivateSmsExtendedColors.current
    val locale = LocalLocale.current.platformLocale
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier =
            Modifier
                .fillMaxSize()
                .testTag("thread_gallery_starred_list"),
    ) {
        itemsIndexed(
            items = items,
            key = { _, item -> ThreadGalleryItemKeys.starredKey(item) },
        ) { index, item ->
            val senderDisplayName =
                if (item.isOutbound) {
                    stringResource(R.string.inbox_group_participants_you)
                } else {
                    item.senderLabel.trim()
                }
            val unstarContentDescription =
                if (senderDisplayName.isNotEmpty()) {
                    stringResource(R.string.inbox_gallery_unstar_from_sender_cd, senderDisplayName)
                } else {
                    stringResource(R.string.inbox_gallery_unstar_cd)
                }
            SelectableActionCard(
                isSelected = false,
                isSelectionMode = false,
                onToggleSelect = {},
                onPrimaryClick = { onShowInChat(item.messageId) },
                primaryClickLabel = stringResource(R.string.inbox_gallery_show_in_chat),
                showCheckbox = false,
                containerColor = colors.surfaceContainerLow,
                border = BorderStroke(1.dp, extended.controlBorder),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                sectionSpacing = 6.dp,
                contentVerticalSpacing = 6.dp,
                contentModifier = Modifier.testTag("thread_gallery_starred_item_$index"),
                actions = {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (onUnstarMessage != null) {
                            IconButton(
                                onClick = { onUnstarMessage(item.messageId) },
                                modifier =
                                    Modifier
                                        .size(48.dp)
                                        .testTag("thread_gallery_starred_unstar_$index"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.StarOutline,
                                    contentDescription = unstarContentDescription,
                                    tint = colors.onSurfaceVariant,
                                )
                            }
                        }
                        TextButton(
                            onClick = { onShowInChat(item.messageId) },
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("thread_gallery_starred_show_in_chat_$index"),
                        ) {
                            Text(stringResource(R.string.inbox_gallery_show_in_chat))
                        }
                    }
                },
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Star,
                            contentDescription = null,
                            tint = extended.starAccent,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = senderDisplayName,
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    val dateText = ThreadGalleryExtractor.formatShortDate(item.timestampEpochMs, locale = locale)
                    if (dateText.isNotEmpty()) {
                        Text(
                            text = dateText,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
                Text(
                    text = item.body,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurface,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ThreadGalleryEmptyState(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    message: String,
    testTag: String,
) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier =
                Modifier
                    .semantics(mergeDescendants = true) {
                        liveRegion = LiveRegionMode.Polite
                    }.testTag(testTag),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = colors.onSurfaceVariant,
                modifier = Modifier.size(40.dp),
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
}

internal const val THREAD_GALLERY_THUMBNAIL_MAX_DIMENSION_PX = 360

internal data class KeyedThreadGalleryLinkItem(
    val item: ThreadGalleryLinkItem,
    val stableKey: String,
)

internal object ThreadGalleryItemKeys {
    fun mediaKey(item: ThreadGalleryMediaItem): String = "${item.messageId}:${item.part.partId}:${item.part.partUri}"

    fun fileKey(item: ThreadGalleryFileItem): String = "${item.messageId}:${item.part.partId}:${item.part.partUri}"

    fun starredKey(item: ThreadGalleryStarredItem): String = item.messageId

    fun buildKeyedLinks(items: List<ThreadGalleryLinkItem>): List<KeyedThreadGalleryLinkItem> {
        if (items.isEmpty()) return emptyList()
        val occurrenceByMessageAndUrl = HashMap<String, Int>(items.size)
        return items.map { item ->
            val baseKey = "${item.messageId}:${item.normalizedUrl}"
            val occurrence = occurrenceByMessageAndUrl[baseKey] ?: 0
            occurrenceByMessageAndUrl[baseKey] = occurrence + 1
            KeyedThreadGalleryLinkItem(
                item = item,
                stableKey = "$baseKey:$occurrence",
            )
        }
    }
}
