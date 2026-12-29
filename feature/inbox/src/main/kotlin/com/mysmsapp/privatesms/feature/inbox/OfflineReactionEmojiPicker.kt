package com.mysmsapp.privatesms.feature.inbox

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSearchField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSingleSelectChipGroup
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import java.util.Locale

const val PREF_RECENT_REACTION_EMOJIS = "pref_recent_reaction_emojis"
const val MAX_RECENT_REACTION_EMOJIS = 12

enum class ReactionEmojiCategory(
    @param:StringRes val labelRes: Int,
    val searchAlias: String,
) {
    SMILEYS(R.string.inbox_emoji_picker_category_smileys, "smileys faces emotion"),
    GESTURES(R.string.inbox_emoji_picker_category_gestures, "gestures hands"),
    HEARTS(R.string.inbox_emoji_picker_category_hearts, "hearts love"),
    CELEBRATION(R.string.inbox_emoji_picker_category_celebration, "celebration party"),
    OBJECTS(R.string.inbox_emoji_picker_category_objects, "objects food nature"),
    SYMBOLS(R.string.inbox_emoji_picker_category_symbols, "symbols signs"),
}

@Immutable
data class ReactionEmojiEntry(
    val emoji: String,
    val name: String,
    val keywords: List<String>,
    val category: ReactionEmojiCategory,
)

/**
 * 100% offline curated Unicode emoji catalog and local keyword search index for SMS/MMS reactions.
 */
object OfflineReactionEmojiCatalog {
    val allEntries: List<ReactionEmojiEntry> =
        listOf(
            // Smileys
            ReactionEmojiEntry(
                "😂",
                "Face with tears of joy",
                listOf("laugh", "lol", "haha", "funny", "joy"),
                ReactionEmojiCategory.SMILEYS,
            ),
            ReactionEmojiEntry(
                "🤣",
                "Rolling on the floor laughing",
                listOf("rofl", "lmao", "laugh", "funny"),
                ReactionEmojiCategory.SMILEYS,
            ),
            ReactionEmojiEntry("😊", "Smiling face", listOf("smile", "happy", "blush", "warm"), ReactionEmojiCategory.SMILEYS),
            ReactionEmojiEntry(
                "😍",
                "Smiling face with heart eyes",
                listOf("love", "adore", "crush", "heart"),
                ReactionEmojiCategory.SMILEYS,
            ),
            ReactionEmojiEntry(
                "🥰",
                "Smiling face with hearts",
                listOf("love", "affection", "sweet", "cute"),
                ReactionEmojiCategory.SMILEYS,
            ),
            ReactionEmojiEntry("😘", "Face blowing a kiss", listOf("kiss", "love", "muah"), ReactionEmojiCategory.SMILEYS),
            ReactionEmojiEntry(
                "😎",
                "Smiling face with sunglasses",
                listOf("cool", "chill", "shades", "awesome"),
                ReactionEmojiCategory.SMILEYS,
            ),
            ReactionEmojiEntry("🤩", "Star-struck", listOf("wow", "amazing", "star", "excited"), ReactionEmojiCategory.SMILEYS),
            ReactionEmojiEntry("🤔", "Thinking face", listOf("think", "hmm", "wonder", "question"), ReactionEmojiCategory.SMILEYS),
            ReactionEmojiEntry("😮", "Face with open mouth", listOf("surprised", "wow", "shock", "gasp"), ReactionEmojiCategory.SMILEYS),
            ReactionEmojiEntry("🤯", "Exploding head", listOf("mindblown", "wow", "shock", "crazy"), ReactionEmojiCategory.SMILEYS),
            ReactionEmojiEntry("😢", "Crying face", listOf("sad", "cry", "tear", "sorry"), ReactionEmojiCategory.SMILEYS),
            ReactionEmojiEntry("😭", "Loudly crying face", listOf("sob", "cry", "sad", "tears"), ReactionEmojiCategory.SMILEYS),
            ReactionEmojiEntry("😡", "Enraged face", listOf("angry", "mad", "furious", "rage"), ReactionEmojiCategory.SMILEYS),
            ReactionEmojiEntry(
                "😅",
                "Grinning face with sweat",
                listOf("phew", "nervous", "awkward", "relief"),
                ReactionEmojiCategory.SMILEYS,
            ),
            ReactionEmojiEntry("😉", "Winking face", listOf("wink", "flirt", "joke"), ReactionEmojiCategory.SMILEYS),
            ReactionEmojiEntry("🥳", "Partying face", listOf("party", "celebrate", "birthday", "woohoo"), ReactionEmojiCategory.SMILEYS),
            ReactionEmojiEntry("😴", "Sleeping face", listOf("sleep", "tired", "zzz", "nap"), ReactionEmojiCategory.SMILEYS),
            // Gestures
            ReactionEmojiEntry("👍", "Thumbs up", listOf("like", "yes", "ok", "agree", "good", "approve"), ReactionEmojiCategory.GESTURES),
            ReactionEmojiEntry("👎", "Thumbs down", listOf("dislike", "no", "bad", "disagree"), ReactionEmojiCategory.GESTURES),
            ReactionEmojiEntry(
                "🙏",
                "Folded hands",
                listOf("thanks", "thank you", "please", "pray", "namaste", "grateful"),
                ReactionEmojiCategory.GESTURES,
            ),
            ReactionEmojiEntry("👏", "Clapping hands", listOf("clap", "bravo", "applause", "congrats"), ReactionEmojiCategory.GESTURES),
            ReactionEmojiEntry("🙌", "Raising hands", listOf("hooray", "yay", "celebrate", "praise"), ReactionEmojiCategory.GESTURES),
            ReactionEmojiEntry("👌", "OK hand", listOf("ok", "perfect", "nice", "got it"), ReactionEmojiCategory.GESTURES),
            ReactionEmojiEntry("✌️", "Victory hand", listOf("peace", "victory", "v"), ReactionEmojiCategory.GESTURES),
            ReactionEmojiEntry("🤞", "Crossed fingers", listOf("luck", "hope", "fingers crossed"), ReactionEmojiCategory.GESTURES),
            ReactionEmojiEntry("🤝", "Handshake", listOf("deal", "agree", "thanks", "partner"), ReactionEmojiCategory.GESTURES),
            ReactionEmojiEntry("💪", "Flexed biceps", listOf("strong", "gym", "power", "you got this"), ReactionEmojiCategory.GESTURES),
            ReactionEmojiEntry("👋", "Waving hand", listOf("hi", "hello", "bye", "wave"), ReactionEmojiCategory.GESTURES),
            ReactionEmojiEntry("🫡", "Saluting face", listOf("salute", "yes sir", "respect", "copy"), ReactionEmojiCategory.GESTURES),
            // Hearts
            ReactionEmojiEntry("❤️", "Red heart", listOf("heart", "love", "like", "favorite"), ReactionEmojiCategory.HEARTS),
            ReactionEmojiEntry("🧡", "Orange heart", listOf("heart", "orange", "love", "warm"), ReactionEmojiCategory.HEARTS),
            ReactionEmojiEntry("💛", "Yellow heart", listOf("heart", "yellow", "friendship", "gold"), ReactionEmojiCategory.HEARTS),
            ReactionEmojiEntry("💚", "Green heart", listOf("heart", "green", "nature"), ReactionEmojiCategory.HEARTS),
            ReactionEmojiEntry("💙", "Blue heart", listOf("heart", "blue", "trust"), ReactionEmojiCategory.HEARTS),
            ReactionEmojiEntry("💜", "Purple heart", listOf("heart", "purple", "love"), ReactionEmojiCategory.HEARTS),
            ReactionEmojiEntry("🤍", "White heart", listOf("heart", "white", "pure"), ReactionEmojiCategory.HEARTS),
            ReactionEmojiEntry("💔", "Broken heart", listOf("heartbreak", "sad", "broken"), ReactionEmojiCategory.HEARTS),
            ReactionEmojiEntry("💖", "Sparkling heart", listOf("heart", "sparkle", "love"), ReactionEmojiCategory.HEARTS),
            ReactionEmojiEntry("💯", "Hundred points", listOf("100", "perfect", "agree", "facts", "true"), ReactionEmojiCategory.HEARTS),
            // Celebration
            ReactionEmojiEntry("🔥", "Fire", listOf("fire", "lit", "hot", "flame", "awesome"), ReactionEmojiCategory.CELEBRATION),
            ReactionEmojiEntry(
                "🎉",
                "Party popper",
                listOf("party", "celebrate", "tada", "congrats", "hooray"),
                ReactionEmojiCategory.CELEBRATION,
            ),
            ReactionEmojiEntry("🎊", "Confetti ball", listOf("confetti", "party", "celebrate"), ReactionEmojiCategory.CELEBRATION),
            ReactionEmojiEntry("✨", "Sparkles", listOf("sparkle", "magic", "shine", "clean", "nice"), ReactionEmojiCategory.CELEBRATION),
            ReactionEmojiEntry("🌟", "Glowing star", listOf("star", "awesome", "great", "gold"), ReactionEmojiCategory.CELEBRATION),
            ReactionEmojiEntry("🏆", "Trophy", listOf("win", "winner", "champion", "award", "best"), ReactionEmojiCategory.CELEBRATION),
            ReactionEmojiEntry("🎈", "Balloon", listOf("birthday", "party", "celebrate"), ReactionEmojiCategory.CELEBRATION),
            ReactionEmojiEntry("🎂", "Birthday cake", listOf("cake", "birthday", "happy birthday"), ReactionEmojiCategory.CELEBRATION),
            ReactionEmojiEntry("🎁", "Wrapped gift", listOf("gift", "present", "birthday"), ReactionEmojiCategory.CELEBRATION),
            ReactionEmojiEntry("🚀", "Rocket", listOf("launch", "fast", "ship", "go", "moon"), ReactionEmojiCategory.CELEBRATION),
            // Objects
            ReactionEmojiEntry("☕", "Hot beverage", listOf("coffee", "tea", "chai", "morning", "cafe"), ReactionEmojiCategory.OBJECTS),
            ReactionEmojiEntry("🍕", "Pizza", listOf("pizza", "food", "dinner", "hungry"), ReactionEmojiCategory.OBJECTS),
            ReactionEmojiEntry("🍔", "Hamburger", listOf("burger", "food", "lunch"), ReactionEmojiCategory.OBJECTS),
            ReactionEmojiEntry("🥂", "Clinking glasses", listOf("cheers", "toast", "drinks", "celebrate"), ReactionEmojiCategory.OBJECTS),
            ReactionEmojiEntry("🎵", "Musical note", listOf("music", "song", "tune", "vibe"), ReactionEmojiCategory.OBJECTS),
            ReactionEmojiEntry("📸", "Camera with flash", listOf("photo", "camera", "pic", "picture"), ReactionEmojiCategory.OBJECTS),
            ReactionEmojiEntry("💡", "Light bulb", listOf("idea", "smart", "tip", "bright"), ReactionEmojiCategory.OBJECTS),
            ReactionEmojiEntry("📌", "Pushpin", listOf("pin", "save", "remember", "note"), ReactionEmojiCategory.OBJECTS),
            ReactionEmojiEntry("⏰", "Alarm clock", listOf("time", "alarm", "reminder", "late", "schedule"), ReactionEmojiCategory.OBJECTS),
            ReactionEmojiEntry("🏠", "House", listOf("home", "house", "safe"), ReactionEmojiCategory.OBJECTS),
            // Symbols
            ReactionEmojiEntry(
                "‼️",
                "Double exclamation mark",
                listOf("emphasis", "emphasized", "important", "urgent", "exclamation"),
                ReactionEmojiCategory.SYMBOLS,
            ),
            ReactionEmojiEntry(
                "❓",
                "Red question mark",
                listOf("question", "questioned", "what", "confused", "ask"),
                ReactionEmojiCategory.SYMBOLS,
            ),
            ReactionEmojiEntry(
                "✅",
                "Check mark button",
                listOf("check", "done", "yes", "confirmed", "approved"),
                ReactionEmojiCategory.SYMBOLS,
            ),
            ReactionEmojiEntry("❌", "Cross mark", listOf("no", "cancel", "wrong", "nope"), ReactionEmojiCategory.SYMBOLS),
            ReactionEmojiEntry("⚡", "High voltage", listOf("fast", "zap", "lightning", "energy", "quick"), ReactionEmojiCategory.SYMBOLS),
            ReactionEmojiEntry("👀", "Eyes", listOf("look", "looking", "see", "watching", "curious"), ReactionEmojiCategory.SYMBOLS),
            ReactionEmojiEntry("💬", "Speech balloon", listOf("chat", "talk", "reply", "message"), ReactionEmojiCategory.SYMBOLS),
            ReactionEmojiEntry("🔔", "Bell", listOf("alert", "notify", "reminder", "ding"), ReactionEmojiCategory.SYMBOLS),
        )

    private val entryByNormalizedEmoji: Map<String, ReactionEmojiEntry> =
        allEntries.associateBy { normalizeReactionEmoji(it.emoji) }

    fun nameForEmoji(emoji: String): String = entryByNormalizedEmoji[normalizeReactionEmoji(emoji)]?.name ?: emoji

    fun filter(
        query: String,
        category: ReactionEmojiCategory? = null,
    ): List<ReactionEmojiEntry> {
        val normalizedQuery = query.trim().lowercase(Locale.ROOT)
        if (normalizedQuery.isEmpty()) {
            return if (category == null) allEntries else allEntries.filter { it.category == category }
        }
        return allEntries.filter { entry ->
            entry.emoji.contains(normalizedQuery) ||
                entry.name.lowercase(Locale.ROOT).contains(normalizedQuery) ||
                entry.category.searchAlias.contains(normalizedQuery) ||
                entry.keywords.any { it.contains(normalizedQuery) }
        }
    }
}

/**
 * Local persistence helper for recently used reaction emojis backed by [AppMetadataDao].
 */
object RecentReactionEmojiStore {
    private const val DELIMITER = ","

    fun parse(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        val result = ArrayList<String>(MAX_RECENT_REACTION_EMOJIS)
        val seen = HashSet<String>(MAX_RECENT_REACTION_EMOJIS)
        for (token in raw.split(DELIMITER)) {
            val normalized = normalizeReactionEmoji(token)
            if (normalized.isNotEmpty() && seen.add(normalized)) {
                result += normalized
                if (result.size >= MAX_RECENT_REACTION_EMOJIS) break
            }
        }
        return result
    }

    fun record(
        existing: List<String>,
        emoji: String,
        maxCount: Int = MAX_RECENT_REACTION_EMOJIS,
    ): List<String> {
        val normalized = normalizeReactionEmoji(emoji)
        if (normalized.isEmpty()) return existing.take(maxCount)
        val updated = ArrayList<String>(maxCount)
        updated += normalized
        for (item in existing) {
            val itemNormalized = normalizeReactionEmoji(item)
            if (itemNormalized.isNotEmpty() && itemNormalized != normalized) {
                updated += itemNormalized
                if (updated.size >= maxCount) break
            }
        }
        return updated
    }

    suspend fun load(appMetadataDao: AppMetadataDao?): List<String> {
        val raw = appMetadataDao?.getByKey(PREF_RECENT_REACTION_EMOJIS)?.metadataValue
        return parse(raw)
    }

    suspend fun persist(
        appMetadataDao: AppMetadataDao?,
        emoji: String,
        nowMillis: Long = System.currentTimeMillis(),
    ): List<String> {
        val existing = load(appMetadataDao)
        val updated = record(existing = existing, emoji = emoji)
        appMetadataDao?.upsertValue(
            key = PREF_RECENT_REACTION_EMOJIS,
            value = updated.joinToString(DELIMITER),
            nowMillis = nowMillis,
        )
        return updated
    }
}

@Composable
internal fun OfflineReactionEmojiPickerSheetContent(
    recentEmojis: List<String>,
    selectedSelfEmojis: Set<String> = emptySet(),
    onSelectEmoji: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    var searchQuery by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf(ReactionEmojiCategory.SMILEYS) }
    val normalizedSelected =
        remember(selectedSelfEmojis) {
            selectedSelfEmojis.mapTo(HashSet()) { normalizeReactionEmoji(it) }
        }
    val filteredEntries =
        remember(searchQuery, selectedCategory) {
            OfflineReactionEmojiCatalog.filter(
                query = searchQuery,
                category = selectedCategory,
            )
        }

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
    ) {
        Text(
            text = stringResource(R.string.inbox_emoji_picker_title),
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
            color = colors.onSurface,
            modifier =
                Modifier
                    .semantics { heading() }
                    .testTag("emoji_picker_sheet_title"),
        )
        Spacer(modifier = Modifier.height(12.dp))
        PrivateSmsSearchField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            label = stringResource(R.string.inbox_emoji_picker_search_label),
            placeholder = stringResource(R.string.inbox_emoji_picker_search_placeholder),
            clearButtonContentDescription = stringResource(R.string.inbox_emoji_picker_search_clear_cd),
            clearButtonTestTag = "emoji_picker_search_clear",
            onClear = { searchQuery = "" },
            singleLineLabelAndPlaceholder = true,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag("emoji_picker_search_field"),
        )
        Spacer(modifier = Modifier.height(12.dp))
        if (searchQuery.isBlank()) {
            PrivateSmsSingleSelectChipGroup(
                items = ReactionEmojiCategory.entries,
                key = { it.name },
                contentPadding = PaddingValues(vertical = 2.dp),
                horizontalSpacing = 8.dp,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("emoji_picker_category_tabs"),
            ) { category ->
                val label = stringResource(category.labelRes)
                RadioChip(
                    selected = selectedCategory == category,
                    onClick = { selectedCategory = category },
                    label = { Text(text = label) },
                    modifier = Modifier.testTag("emoji_picker_category_${category.name.lowercase(Locale.ROOT)}"),
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
        }
        if (searchQuery.isBlank() && recentEmojis.isNotEmpty()) {
            Text(
                text = stringResource(R.string.inbox_emoji_picker_recent_title),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurfaceVariant,
                modifier =
                    Modifier
                        .padding(bottom = 8.dp)
                        .semantics { heading() }
                        .testTag("emoji_picker_recent_header"),
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(bottom = 14.dp)
                        .testTag("emoji_picker_recent_row"),
            ) {
                recentEmojis.forEach { emoji ->
                    val normalized = normalizeReactionEmoji(emoji)
                    EmojiPickerCell(
                        emoji = normalized,
                        isSelected = normalized in normalizedSelected,
                        testTag = "emoji_picker_recent_$normalized",
                        onClick = { onSelectEmoji(normalized) },
                    )
                }
            }
        }
        if (filteredEntries.isEmpty()) {
            Text(
                text = stringResource(R.string.inbox_emoji_picker_no_results),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                modifier =
                    Modifier
                        .padding(vertical = 24.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag("emoji_picker_empty_state"),
            )
        } else {
            if (searchQuery.isBlank()) {
                Text(
                    text = stringResource(selectedCategory.labelRes),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.onSurfaceVariant,
                    modifier =
                        Modifier
                            .padding(bottom = 8.dp)
                            .semantics { heading() }
                            .testTag("emoji_picker_category_header"),
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("emoji_picker_grid"),
            ) {
                filteredEntries.forEach { entry ->
                    val normalized = normalizeReactionEmoji(entry.emoji)
                    EmojiPickerCell(
                        emoji = normalized,
                        isSelected = normalized in normalizedSelected,
                        testTag = "emoji_picker_item_$normalized",
                        onClick = { onSelectEmoji(normalized) },
                    )
                }
            }
        }
    }
}

@Composable
private fun EmojiPickerCell(
    emoji: String,
    isSelected: Boolean,
    testTag: String,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalPrivateSmsExtendedColors.current
    val itemCd =
        if (isSelected) {
            stringResource(R.string.inbox_emoji_picker_item_remove_cd, emoji)
        } else {
            stringResource(R.string.inbox_emoji_picker_item_cd, emoji)
        }
    Surface(
        color = if (isSelected) colors.primaryContainer else colors.surfaceContainerHigh,
        shape = CircleShape,
        border =
            BorderStroke(
                width = if (isSelected) 1.5.dp else 1.dp,
                color = if (isSelected) colors.primary else extended.controlBorder,
            ),
        modifier =
            Modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .semantics(mergeDescendants = true) {
                    contentDescription = itemCd
                    selected = isSelected
                }.clickable(
                    role = Role.Button,
                    onClick = onClick,
                ).testTag(testTag),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(6.dp),
        ) {
            Text(
                text = emoji,
                fontSize = 22.sp,
                modifier = Modifier.clearAndSetSemantics {},
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ConversationCustomEmojiPickerSheet(
    recentEmojis: List<String>,
    selectedSelfEmojis: Set<String>,
    onSelectEmoji: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        allowScrimDismiss = true,
        testTag = "custom_emoji_picker_bottom_sheet",
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        scrollable = false,
    ) {
        OfflineReactionEmojiPickerSheetContent(
            recentEmojis = recentEmojis,
            selectedSelfEmojis = selectedSelfEmojis,
            onSelectEmoji = onSelectEmoji,
        )
    }
}
