package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.Telephony
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.notifications.PerThreadNotificationChannelManager
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min
import android.graphics.Color as AndroidColor

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class ConversationWallpaperTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        ConversationWallpaperStorage.wallpaperDirectory(context).deleteRecursively()
        ConversationWallpaperBitmapCache.clear()
    }

    @After
    fun tearDown() {
        ConversationWallpaperStorage.wallpaperDirectory(context).deleteRecursively()
        ConversationWallpaperBitmapCache.clear()
        db.close()
    }

    @Test
    fun `ChatWallpaperConfig JSON round-trips presets photo and dim bounds and rejects unsafe filenames`() {
        val solid = ChatWallpaperConfig.solid(ChatWallpaperSolidPreset.SAGE, dimInDarkTheme = true, dimAmount = 0.42f)
        assertEquals(solid, ChatWallpaperConfig.fromStorageJson(solid.toStorageJson()))

        val gradient = ChatWallpaperConfig.gradient(ChatWallpaperGradientPreset.SEAFOAM, dimInDarkTheme = false, dimAmount = 0.6f)
        assertEquals(gradient, ChatWallpaperConfig.fromStorageJson(gradient.toStorageJson()))

        val pattern = ChatWallpaperConfig.pattern(ChatWallpaperPatternPreset.DIAMONDS, dimInDarkTheme = true, dimAmount = 1.8f)
        val decodedPattern = ChatWallpaperConfig.fromStorageJson(pattern.toStorageJson())
        assertEquals(ChatWallpaperKind.PATTERN, decodedPattern.kind)
        assertEquals(ChatWallpaperPatternPreset.DIAMONDS.storageId, decodedPattern.presetId)
        assertEquals(ChatWallpaperConfig.MAX_DARK_DIM_AMOUNT, decodedPattern.dimAmount, 0.001f)

        val photo = ChatWallpaperConfig.photo("wp_abc123.jpg", dimInDarkTheme = true, dimAmount = 0.25f)
        assertEquals(photo, ChatWallpaperConfig.fromStorageJson(photo.toStorageJson()))
        assertFalse(photo.isBackupEligible)
        assertTrue(solid.isBackupEligible)
        assertTrue(gradient.isBackupEligible)
        assertTrue(pattern.isBackupEligible)

        val traversal = ChatWallpaperConfig.fromStorageJson("""{"v":1,"kind":"PHOTO","photoFileName":"../secret.jpg"}""")
        assertEquals(ChatWallpaperConfig.DEFAULT, traversal)
        assertEquals(ChatWallpaperConfig.DEFAULT, ChatWallpaperConfig.fromStorageJson("not-json"))
    }

    @Test
    fun `wallpaper persists in encrypted AppMetadataDao across ViewModel rebind without overwriting ChatThemeColor`() {
        runBlocking {
            val threadId = 91L
            val sender = "+919900112244"
            val vm = createViewModel(threadRecords = listOf(sampleIncomingRecord(threadId, sender, "Hello")))
            vm.bindConversation(senderAddress = sender, threadId = threadId)
            composeRule.waitForIdle()

            vm.setChatThemeColor(ChatThemeColor.FOREST)
            val chosenWallpaper =
                ChatWallpaperConfig.pattern(
                    preset = ChatWallpaperPatternPreset.WAVES,
                    dimInDarkTheme = true,
                    dimAmount = 0.45f,
                )
            vm.setChatWallpaper(chosenWallpaper)
            composeRule.waitForIdle()

            assertEquals(ChatThemeColor.FOREST, vm.uiState.value.chatThemeColor)
            assertEquals(chosenWallpaper, vm.uiState.value.chatWallpaper)

            val canonicalKey =
                PerThreadNotificationChannelManager.canonicalThreadKey(threadId = threadId, sender = sender)
                    ?: "thread:$threadId"
            val storedWallpaper = db.appMetadataDao().getByKey("${LiveConversationViewModel.CHAT_WALLPAPER_METADATA_PREFIX}$canonicalKey")
            assertNotNull("Expected wallpaper metadata row in AppMetadataDao", storedWallpaper)

            val vmRebound = createViewModel(threadRecords = listOf(sampleIncomingRecord(threadId, sender, "Hello")))
            vmRebound.bindConversation(senderAddress = sender, threadId = threadId)
            composeRule.waitForIdle()

            assertEquals(ChatThemeColor.FOREST, vmRebound.uiState.value.chatThemeColor)
            assertEquals(chosenWallpaper, vmRebound.uiState.value.chatWallpaper)
        }
    }

    @Test
    fun `custom photo wallpaper downsamples into app-private storage cleans up obsolete copies and falls back when deleted`() {
        runBlocking {
            val threadId = 92L
            val sender = "+919900112255"
            val vm = createViewModel(threadRecords = listOf(sampleIncomingRecord(threadId, sender, "Photo test")))
            vm.bindConversation(senderAddress = sender, threadId = threadId)
            composeRule.waitForIdle()

            val firstSource =
                writeTestJpeg(name = "gallery_photo_1.jpg", width = 2400, height = 1800, color = AndroidColor.rgb(40, 120, 180))
            val secondSource =
                writeTestJpeg(name = "gallery_photo_2.jpg", width = 1600, height = 1200, color = AndroidColor.rgb(180, 90, 50))

            vm.setChatWallpaperPhoto(Uri.fromFile(firstSource))
            composeRule.waitForIdle()

            val firstConfig = vm.uiState.value.chatWallpaper
            assertEquals(ChatWallpaperKind.PHOTO, firstConfig.kind)
            val firstPrivateName = firstConfig.photoFileName
            assertNotNull(firstPrivateName)
            val firstPrivateFile = ConversationWallpaperStorage.resolvePhotoFile(context, firstPrivateName)
            assertNotNull("Private wallpaper copy should exist", firstPrivateFile)
            assertTrue(firstPrivateFile!!.exists())

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(firstPrivateFile.absolutePath, bounds)
            assertTrue(
                "Downsampled wallpaper max side should be <= ${ConversationWallpaperStorage.MAX_WALLPAPER_DIMENSION_PX}px, got ${bounds.outWidth}x${bounds.outHeight}",
                max(bounds.outWidth, bounds.outHeight) <= ConversationWallpaperStorage.MAX_WALLPAPER_DIMENSION_PX,
            )

            // Replace with a second photo -> first private file must be deleted (zero orphans)
            vm.setChatWallpaperPhoto(Uri.fromFile(secondSource))
            composeRule.waitForIdle()

            val secondConfig = vm.uiState.value.chatWallpaper
            val secondPrivateName = secondConfig.photoFileName
            assertNotNull(secondPrivateName)
            assertFalse("Replacement photo should have a distinct filename", firstPrivateName == secondPrivateName)
            assertFalse("Obsolete first photo file must be deleted", firstPrivateFile.exists())
            val secondPrivateFile = ConversationWallpaperStorage.resolvePhotoFile(context, secondPrivateName)
            assertNotNull(secondPrivateFile)
            assertEquals(1, ConversationWallpaperStorage.wallpaperDirectory(context).listFiles()?.size ?: 0)

            // Simulate missing/deleted photo file on disk -> reload must gracefully fall back to DEFAULT
            assertTrue(secondPrivateFile!!.delete())
            val vmAfterDelete = createViewModel(threadRecords = listOf(sampleIncomingRecord(threadId, sender, "Photo test")))
            vmAfterDelete.bindConversation(senderAddress = sender, threadId = threadId)
            composeRule.waitForIdle()
            assertEquals(ChatWallpaperConfig.DEFAULT, vmAfterDelete.uiState.value.chatWallpaper)

            // Re-import and reset to default -> deletes private file and metadata row
            vm.setChatWallpaperPhoto(Uri.fromFile(firstSource))
            composeRule.waitForIdle()
            val thirdPrivateName = vm.uiState.value.chatWallpaper.photoFileName
            assertNotNull(ConversationWallpaperStorage.resolvePhotoFile(context, thirdPrivateName))

            vm.resetChatWallpaper()
            composeRule.waitForIdle()

            assertEquals(ChatWallpaperConfig.DEFAULT, vm.uiState.value.chatWallpaper)
            assertNull(ConversationWallpaperStorage.resolvePhotoFile(context, thirdPrivateName))
            assertEquals(0, ConversationWallpaperStorage.wallpaperDirectory(context).listFiles()?.size ?: 0)

            firstSource.delete()
            secondSource.delete()
        }
    }

    @Test
    fun `ChatThemeColorPickerSheet wallpaper tab exposes TalkBack semantics preview dim controls and actions`() {
        var currentWallpaper by mutableStateOf(ChatWallpaperConfig.DEFAULT)
        var photoPickerClicked = false
        var resetClicked = false

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.DARK) {
                ChatThemeColorPickerSheet(
                    selectedThemeColor = ChatThemeColor.OCEAN,
                    onSelectThemeColor = {},
                    onDismiss = {},
                    selectedWallpaper = currentWallpaper,
                    onSelectWallpaper = { currentWallpaper = it },
                    onChooseWallpaperPhoto = { photoPickerClicked = true },
                    onResetWallpaper = {
                        resetClicked = true
                        currentWallpaper = ChatWallpaperConfig.DEFAULT
                    },
                )
            }
        }
        composeRule.waitForIdle()

        // Default tab is Bubble color (preserving existing tests)
        composeRule
            .onNodeWithTag("chat_appearance_tab_bubble_color")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
            .assertIsSelected()
        composeRule
            .onNodeWithTag("chat_appearance_tab_wallpaper")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
            .assertIsNotSelected()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("chat_wallpaper_preview").assertIsDisplayed()
        composeRule
            .onNodeWithTag("chat_wallpaper_choose_photo_button")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription))
            .performClick()
        assertTrue(photoPickerClicked)

        composeRule.onNodeWithTag("chat_wallpaper_reset_button").assertIsNotEnabled()
        composeRule
            .onNodeWithTag("chat_wallpaper_default")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription))
            .assertIsSelected()

        assertWallpaperDimPatternAndResetFlow(
            currentWallpaperProvider = { currentWallpaper },
            resetClickedProvider = { resetClicked },
        )
    }

    private fun assertWallpaperDimPatternAndResetFlow(
        currentWallpaperProvider: () -> ChatWallpaperConfig,
        resetClickedProvider: () -> Boolean,
    ) {
        composeRule
            .onNodeWithTag("chat_wallpaper_solid_SAGE")
            .performScrollTo()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription))
            .performClick()
        composeRule.waitForIdle()

        assertEquals(ChatWallpaperKind.SOLID, currentWallpaperProvider().kind)
        assertEquals(ChatWallpaperSolidPreset.SAGE.storageId, currentWallpaperProvider().presetId)
        composeRule.onNodeWithTag("chat_wallpaper_solid_SAGE").assertIsSelected()
        composeRule.onNodeWithTag("chat_wallpaper_reset_button").assertIsEnabled()

        composeRule
            .onNodeWithTag("chat_wallpaper_dim_toggle")
            .performScrollTo()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assertIsOn()
            .performClick()
        composeRule.waitForIdle()

        assertFalse(currentWallpaperProvider().dimInDarkTheme)
        composeRule.onNodeWithTag("chat_wallpaper_dim_toggle").assertIsOff()
        composeRule
            .onNodeWithTag("chat_wallpaper_dim_slider")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.StateDescription))

        composeRule
            .onNodeWithTag("chat_wallpaper_pattern_DOTS")
            .performScrollTo()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .performClick()
        composeRule.waitForIdle()
        assertEquals(ChatWallpaperKind.PATTERN, currentWallpaperProvider().kind)

        composeRule
            .onNodeWithTag("chat_wallpaper_reset_button")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        assertTrue(resetClickedProvider())
        assertEquals(ChatWallpaperConfig.DEFAULT, currentWallpaperProvider())
    }

    @Test
    fun `ConversationMoveRuleScreen renders wallpaper and dark-theme dim scrim behind message list in AMOLED mode`() {
        val threadId = 93L
        val sender = "+919900112266"
        val vm = createViewModel(threadRecords = listOf(sampleIncomingRecord(threadId, sender, "Dark dim check")))
        vm.bindConversation(senderAddress = sender, threadId = threadId)
        vm.setChatWallpaper(
            ChatWallpaperConfig.gradient(
                preset = ChatWallpaperGradientPreset.TWILIGHT,
                dimInDarkTheme = true,
                dimAmount = 0.5f,
            ),
        )

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.AMOLED) {
                val state by vm.uiState.collectAsState()
                ConversationMoveRuleScreen(state = state)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_wallpaper_layer").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_wallpaper_gradient_TWILIGHT").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_wallpaper_dim_scrim").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_message_list").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_date_separator").assertIsDisplayed()
    }

    @Test
    fun `message bubbles and date pills maintain WCAG AA 4_5 to 1 contrast across themes and wallpapers`() {
        val themes = listOf(ThemePreference.LIGHT, ThemePreference.DARK, ThemePreference.AMOLED)
        val ratios = mutableListOf<Pair<String, Double>>()
        composeRule.setContent {
            themes.forEach { preference ->
                MySmsTheme(themePreference = preference) {
                    val colors = androidx.compose.material3.MaterialTheme.colorScheme
                    ratios += "date_pill_$preference" to contrastRatio(colors.onSurface, colors.surfaceContainerHigh)
                    ratios += "sender_label_pill_$preference" to contrastRatio(colors.primary, colors.surfaceContainerHigh)
                    ratios += "empty_state_title_$preference" to contrastRatio(colors.onSurface, colors.surfaceContainerHigh)
                    ratios += "empty_state_body_$preference" to contrastRatio(colors.onSurfaceVariant, colors.surfaceContainerHigh)
                    ratios +=
                        "scheduled_card_subtitle_$preference" to
                        contrastRatio(colors.onSecondaryContainer, colors.secondaryContainer)
                    ratios += "scheduled_card_icon_$preference" to contrastRatio(colors.primary, colors.secondaryContainer)
                    ratios += "scheduled_card_body_$preference" to contrastRatio(colors.onSurface, colors.secondaryContainer)
                    ratios += "scheduled_card_cancel_$preference" to contrastRatio(colors.error, colors.secondaryContainer)
                    ChatThemeColor.entries.forEach { themeColor ->
                        val palette = resolveChatBubblePalette(themeColor)
                        ratios += "outbound_${preference}_${themeColor.name}" to
                            contrastRatio(palette.outboundContent, palette.outboundContainer)
                        ratios += "incoming_${preference}_${themeColor.name}" to
                            contrastRatio(colors.onSurface, palette.incomingContainer)
                    }
                }
            }
        }
        composeRule.waitForIdle()
        assertTrue(ratios.isNotEmpty())
        ratios.forEach { (label, ratio) ->
            assertTrue("Expected >= 4.5:1 contrast for $label, got $ratio", ratio >= 4.5)
        }
    }

    @Test
    fun `ConversationEmptyState renders opaque card over active photo wallpaper`() {
        val photoConfig = installTestPhotoWallpaper("wp_empty_state_photo.jpg")
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+14155550101"),
                dateLabel = "Today",
                messages = emptyList(),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                isInitialLoading = false,
                chatWallpaper = photoConfig,
            )

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                ConversationMoveRuleScreen(state = state)
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("conversation_wallpaper_photo").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("conversation_wallpaper_layer").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_wallpaper_photo").assertIsDisplayed()
        composeRule
            .onNodeWithTag("conversation_empty_state")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithText(context.getString(R.string.inbox_conversation_empty_title), useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.inbox_conversation_empty_body), useUnmergedTree = true)
            .assertIsDisplayed()
    }

    @Test
    fun `sender attribution pill and inline scheduled card render cleanly over active photo wallpaper`() {
        val photoConfig = installTestPhotoWallpaper("wp_thread_contrast_photo.jpg")
        val longSenderName = "Alexandria Montgomery-Smythe (Principal Systems Architect)"
        val messageId = "mms:photo-1"
        val scheduledUuid = "sched-photo-1"
        val messages =
            runBlocking {
                ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined).evaluateAndPersistBatch(
                    listOf(
                        IncomingSms(
                            messageId = messageId,
                            sender = "+14155550101",
                            body = "Confirming arrival over bright photo wallpaper.",
                            timestampEpochMs = 1_730_000_100_000L,
                            formattedTime = "6:45 PM",
                        ),
                    ),
                )
            }
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+14155550101"),
                dateLabel = "Today",
                messages = messages,
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                isGroupMmsThread = true,
                groupParticipants =
                    listOf(
                        GroupParticipantUiModel(address = "+14155550101", displayName = longSenderName),
                        GroupParticipantUiModel(address = "+14155550102", displayName = "Maya Patel"),
                    ),
                senderDisplayNamesByAddress = mapOf("+14155550101" to longSenderName),
                pendingScheduledMessages =
                    listOf(
                        InlineScheduledMessageUiModel(
                            scheduleUuid = scheduledUuid,
                            bodyText = "Scheduled follow-up over photo wallpaper",
                            scheduledForEpochMillis = System.currentTimeMillis() + 3_600_000L,
                            simLabel = "SIM 1",
                        ),
                    ),
                chatWallpaper = photoConfig,
            )

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.DARK) {
                ConversationMoveRuleScreen(state = state)
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("conversation_wallpaper_photo").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("conversation_wallpaper_layer").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_wallpaper_photo").assertIsDisplayed()
        composeRule.onNodeWithTag("incoming_sender_label_$messageId").assertIsDisplayed()
        composeRule.onNodeWithText(longSenderName, useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("inline_scheduled_message_$scheduledUuid").assertIsDisplayed()
        composeRule.onNodeWithText("Scheduled follow-up over photo wallpaper").assertIsDisplayed()
    }

    private fun installTestPhotoWallpaper(fileName: String): ChatWallpaperConfig {
        val dir = ConversationWallpaperStorage.wallpaperDirectory(context).apply { mkdirs() }
        val file = File(dir, fileName)
        val bitmap = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(AndroidColor.WHITE)
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
        }
        bitmap.recycle()
        return ChatWallpaperConfig.photo(fileName = fileName, dimInDarkTheme = false, dimAmount = 0f)
    }

    private fun createViewModel(threadRecords: List<ThreadSmsRecord>): LiveConversationViewModel {
        val threadId = threadRecords.firstOrNull()?.threadId ?: 1L
        return LiveConversationViewModel(
            scopedInboxRepository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined),
            telephonyThreadRepository = FakeInMemoryTelephonyThreadRepository(threadRecords, threadId),
            outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
            appMetadataDao = db.appMetadataDao(),
            threadTriageStateDao = db.threadTriageStateDao(),
            conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
            appContext = context,
            ioDispatcher = Dispatchers.Unconfined,
            draftSaveDebounceMs = 0L,
        )
    }

    private fun sampleIncomingRecord(
        threadId: Long,
        sender: String,
        body: String,
    ): ThreadSmsRecord =
        ThreadSmsRecord(
            providerId = 1001L,
            threadId = threadId,
            address = sender,
            body = body,
            timestampEpochMs = System.currentTimeMillis() - 60_000L,
            smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
            subId = 1,
            isRead = true,
        )

    private fun writeTestJpeg(
        name: String,
        width: Int,
        height: Int,
        color: Int,
    ): File {
        val file = File(context.cacheDir, name)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
        }
        bitmap.recycle()
        return file
    }

    private fun contrastRatio(
        foreground: Color,
        background: Color,
    ): Double {
        val l1 = foreground.luminance().toDouble()
        val l2 = background.luminance().toDouble()
        val lighter = max(l1, l2)
        val darker = min(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w320dp-h900dp-xxhdpi")
class ChatThemeColorPickerSheetAdaptiveScaleTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h900dp-xxhdpi", fontScale = 2.0f)
    fun `theme picker tabs and wallpaper action buttons stack cleanly without clipping at 200 percent scale and 320dp`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        renderWallpaperSheet(fontScale = 2.0f)

        val bubbleTab =
            composeRule
                .onNodeWithTag("chat_appearance_tab_bubble_color")
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
        val wallpaperTab =
            composeRule
                .onNodeWithTag("chat_appearance_tab_wallpaper")
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
        val bubbleTabBounds = bubbleTab.getUnclippedBoundsInRoot()
        val wallpaperTabBounds = wallpaperTab.getUnclippedBoundsInRoot()
        assertTrue("Expected Bubble color tab height >= 48dp, got ${bubbleTabBounds.height}", bubbleTabBounds.height >= 48.dp)
        assertTrue("Expected Wallpaper tab height >= 48dp, got ${wallpaperTabBounds.height}", wallpaperTabBounds.height >= 48.dp)
        assertTrue("Expected tabs to stack vertically at 200% scale / 320dp", wallpaperTabBounds.top >= bubbleTabBounds.bottom)

        composeRule
            .onNodeWithText(context.getString(R.string.inbox_chat_appearance_tab_bubble_color), useUnmergedTree = true)
            .assertNoVisualTextOverflow("Bubble color tab")
        composeRule
            .onNodeWithText(context.getString(R.string.inbox_chat_appearance_tab_wallpaper), useUnmergedTree = true)
            .assertNoVisualTextOverflow("Wallpaper tab")

        val choosePhotoBtn =
            composeRule
                .onNodeWithTag("chat_wallpaper_choose_photo_button")
                .performScrollTo()
                .assertIsDisplayed()
                .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription))
        val resetBtn =
            composeRule
                .onNodeWithTag("chat_wallpaper_reset_button")
                .performScrollTo()
                .assertIsDisplayed()
                .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription))
        val choosePhotoBounds = choosePhotoBtn.getUnclippedBoundsInRoot()
        val resetBounds = resetBtn.getUnclippedBoundsInRoot()
        assertTrue("Expected Choose photo button height >= 48dp, got ${choosePhotoBounds.height}", choosePhotoBounds.height >= 48.dp)
        assertTrue("Expected Reset button height >= 48dp, got ${resetBounds.height}", resetBounds.height >= 48.dp)
        assertTrue("Expected wallpaper action buttons to stack vertically", resetBounds.top >= choosePhotoBounds.bottom)

        composeRule
            .onNodeWithText(context.getString(R.string.inbox_wallpaper_choose_photo), useUnmergedTree = true)
            .assertNoVisualTextOverflow("Choose photo button")
        composeRule
            .onNodeWithText(context.getString(R.string.inbox_wallpaper_reset_default), useUnmergedTree = true)
            .assertNoVisualTextOverflow("Reset to default button")
    }

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h900dp-xxhdpi", fontScale = 2.0f)
    fun `theme picker live preview grows and swatch grids reflow without clipping at 200 percent scale and 320dp`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        renderWallpaperSheet(fontScale = 2.0f)

        val previewBounds =
            composeRule
                .onNodeWithTag("chat_wallpaper_preview")
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
        assertTrue("Expected preview to grow beyond 148dp at 200% scale, got ${previewBounds.height}", previewBounds.height > 148.dp)

        composeRule
            .onNodeWithText(context.getString(R.string.inbox_wallpaper_preview_incoming), useUnmergedTree = true)
            .assertIsDisplayed()
            .assertNoVisualTextOverflow("Preview incoming bubble")
        composeRule
            .onNodeWithText(context.getString(R.string.inbox_wallpaper_preview_outgoing), useUnmergedTree = true)
            .assertIsDisplayed()
            .assertNoVisualTextOverflow("Preview outgoing bubble")

        assertStackedSwatches(
            firstTag = "chat_wallpaper_solid_SAND",
            secondTag = "chat_wallpaper_solid_SAGE",
            labelToVerify = context.getString(R.string.inbox_wallpaper_solid_lavender),
            labelTag = "chat_wallpaper_solid_LAVENDER",
        )
        assertStackedSwatches(
            firstTag = "chat_wallpaper_gradient_DAWN",
            secondTag = "chat_wallpaper_gradient_SEAFOAM",
            labelToVerify = context.getString(R.string.inbox_wallpaper_gradient_twilight),
            labelTag = "chat_wallpaper_gradient_TWILIGHT",
        )
        assertStackedSwatches(
            firstTag = "chat_wallpaper_pattern_DOTS",
            secondTag = "chat_wallpaper_pattern_DIAGONAL_LINES",
            labelToVerify = context.getString(R.string.inbox_wallpaper_pattern_diamonds),
            labelTag = "chat_wallpaper_pattern_DIAMONDS",
        )
    }

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h900dp-xxhdpi", fontScale = 2.0f)
    fun `dim controls header stacks cleanly without crushing or clipping percentage readout at 200 percent scale and 320dp`() {
        renderWallpaperSheet(fontScale = 2.0f)

        val labelNode =
            composeRule
                .onNodeWithTag("chat_wallpaper_dim_slider_label", useUnmergedTree = true)
                .performScrollTo()
                .assertIsDisplayed()
        val percentNode =
            composeRule
                .onNodeWithTag("chat_wallpaper_dim_percent", useUnmergedTree = true)
                .performScrollTo()
                .assertIsDisplayed()

        val labelBounds = labelNode.getUnclippedBoundsInRoot()
        val percentBounds = percentNode.getUnclippedBoundsInRoot()
        assertTrue(
            "Expected dim percentage to stack below dim label at 320dp / 200% scale, got label=$labelBounds percent=$percentBounds",
            percentBounds.top >= labelBounds.bottom,
        )
        labelNode.assertNoVisualTextOverflow("Dim slider label")
        percentNode.assertNoVisualTextOverflow("Dim percentage readout", requireSingleLine = true)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w360dp-h900dp-xxhdpi")
    fun `wallpaper picker buttons preserve visible labels in contentDescription and deduplicate importing indicator semantics`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var importing by mutableStateOf(false)
        renderWallpaperSheet(fontScale = 1.0f, isImportingProvider = { importing })

        val chooseVisible = context.getString(R.string.inbox_wallpaper_choose_photo)
        val chooseCd = context.getString(R.string.inbox_wallpaper_choose_photo_cd)
        val resetVisible = context.getString(R.string.inbox_wallpaper_reset_default)
        val resetCd = context.getString(R.string.inbox_wallpaper_reset_default_cd)

        val chooseButtonConfig = composeRule.onNodeWithTag("chat_wallpaper_choose_photo_button").fetchSemanticsNode().config
        assertEquals(listOf(chooseCd), chooseButtonConfig[SemanticsProperties.ContentDescription])
        assertTrue(
            "Choose photo contentDescription must include visible label '$chooseVisible'",
            chooseCd.contains(chooseVisible, ignoreCase = true),
        )
        assertFalse(SemanticsProperties.LiveRegion in chooseButtonConfig)

        val resetButtonConfig = composeRule.onNodeWithTag("chat_wallpaper_reset_button").fetchSemanticsNode().config
        assertEquals(listOf(resetCd), resetButtonConfig[SemanticsProperties.ContentDescription])
        assertTrue(
            "Reset contentDescription must include visible label '$resetVisible'",
            resetCd.contains(resetVisible, ignoreCase = true),
        )

        importing = true
        composeRule.waitForIdle()

        val importingVisible = context.getString(R.string.inbox_wallpaper_importing_photo).trimEnd('…')
        val importingCd = context.getString(R.string.inbox_wallpaper_importing_photo_cd)
        val importingButtonConfig = composeRule.onNodeWithTag("chat_wallpaper_choose_photo_button").fetchSemanticsNode().config
        assertEquals(listOf(importingCd), importingButtonConfig[SemanticsProperties.ContentDescription])
        assertTrue(
            "Importing photo contentDescription must include visible label '$importingVisible'",
            importingCd.contains(importingVisible, ignoreCase = true),
        )
        assertEquals(LiveRegionMode.Polite, importingButtonConfig[SemanticsProperties.LiveRegion])

        val indicatorConfig =
            composeRule
                .onNodeWithTag("chat_wallpaper_importing_photo_indicator", useUnmergedTree = true)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .config
        assertTrue(SemanticsProperties.HideFromAccessibility in indicatorConfig)
        assertFalse(SemanticsProperties.ContentDescription in indicatorConfig)
        assertFalse(SemanticsProperties.LiveRegion in indicatorConfig)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w360dp-h900dp-xxhdpi")
    fun `theme picker preserves inline tabs action row and multi-column swatch grids at 100 percent scale and 360dp`() {
        renderWallpaperSheet(fontScale = 1.0f)

        val bubbleTabBounds = composeRule.onNodeWithTag("chat_appearance_tab_bubble_color").getUnclippedBoundsInRoot()
        val wallpaperTabBounds = composeRule.onNodeWithTag("chat_appearance_tab_wallpaper").getUnclippedBoundsInRoot()
        assertTrue("Expected side-by-side tabs at 360dp / 1.0x", wallpaperTabBounds.left >= bubbleTabBounds.right)

        val choosePhotoBounds = composeRule.onNodeWithTag("chat_wallpaper_choose_photo_button").getUnclippedBoundsInRoot()
        val resetBounds = composeRule.onNodeWithTag("chat_wallpaper_reset_button").getUnclippedBoundsInRoot()
        assertTrue("Expected side-by-side action buttons at 360dp / 1.0x", resetBounds.left >= choosePhotoBounds.right)

        val dimLabelNode = composeRule.onNodeWithTag("chat_wallpaper_dim_slider_label", useUnmergedTree = true).performScrollTo()
        val dimPercentNode = composeRule.onNodeWithTag("chat_wallpaper_dim_percent", useUnmergedTree = true).performScrollTo()
        assertTrue(
            "Expected side-by-side dim label and percentage at 360dp / 1.0x",
            dimPercentNode.getUnclippedBoundsInRoot().left >= dimLabelNode.getUnclippedBoundsInRoot().right,
        )
        dimLabelNode.assertNoVisualTextOverflow("Dim slider label inline")
        dimPercentNode.assertNoVisualTextOverflow("Dim percentage inline", requireSingleLine = true)

        val sandBounds = composeRule.onNodeWithTag("chat_wallpaper_solid_SAND").performScrollTo().getUnclippedBoundsInRoot()
        val sageBounds = composeRule.onNodeWithTag("chat_wallpaper_solid_SAGE").performScrollTo().getUnclippedBoundsInRoot()
        val mistBounds = composeRule.onNodeWithTag("chat_wallpaper_solid_MIST").performScrollTo().getUnclippedBoundsInRoot()
        assertTrue(
            "Expected 3-column solid swatches at 360dp / 1.0x",
            sageBounds.left >= sandBounds.right && mistBounds.left >= sageBounds.right,
        )

        val dawnBounds = composeRule.onNodeWithTag("chat_wallpaper_gradient_DAWN").performScrollTo().getUnclippedBoundsInRoot()
        val seafoamBounds = composeRule.onNodeWithTag("chat_wallpaper_gradient_SEAFOAM").performScrollTo().getUnclippedBoundsInRoot()
        assertTrue("Expected 2-column gradient swatches at 360dp / 1.0x", seafoamBounds.left >= dawnBounds.right)

        val dotsBounds = composeRule.onNodeWithTag("chat_wallpaper_pattern_DOTS").performScrollTo().getUnclippedBoundsInRoot()
        val linesBounds = composeRule.onNodeWithTag("chat_wallpaper_pattern_DIAGONAL_LINES").performScrollTo().getUnclippedBoundsInRoot()
        assertTrue("Expected 2-column pattern swatches at 360dp / 1.0x", linesBounds.left >= dotsBounds.right)
    }

    private fun renderWallpaperSheet(
        fontScale: Float,
        isImportingProvider: () -> Boolean = { false },
    ) {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = fontScale),
            ) {
                MySmsTheme(themePreference = ThemePreference.DARK) {
                    ChatThemeColorPickerSheet(
                        selectedThemeColor = ChatThemeColor.OCEAN,
                        onSelectThemeColor = {},
                        onDismiss = {},
                        selectedWallpaper = ChatWallpaperConfig.solid(ChatWallpaperSolidPreset.LAVENDER),
                        onSelectWallpaper = {},
                        onChooseWallpaperPhoto = {},
                        onResetWallpaper = {},
                        isImportingWallpaperPhoto = isImportingProvider(),
                        initialSection = ChatAppearanceSection.WALLPAPER,
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun assertStackedSwatches(
        firstTag: String,
        secondTag: String,
        labelToVerify: String,
        labelTag: String,
    ) {
        val firstNode =
            composeRule
                .onNodeWithTag(firstTag)
                .performScrollTo()
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        val secondNode =
            composeRule
                .onNodeWithTag(secondTag)
                .performScrollTo()
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        val firstBounds = firstNode.getUnclippedBoundsInRoot()
        val secondBounds = secondNode.getUnclippedBoundsInRoot()
        assertTrue("Expected $secondTag to stack below $firstTag during reflow", secondBounds.top >= firstBounds.bottom)
        assertTrue("Expected $firstTag height > 56dp at 200% scale, got ${firstBounds.height}", firstBounds.height > 56.dp)

        val labelCardBounds =
            composeRule
                .onNodeWithTag(labelTag)
                .performScrollTo()
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
                .getUnclippedBoundsInRoot()
        assertTrue("Expected $labelTag height > 56dp at 200% scale, got ${labelCardBounds.height}", labelCardBounds.height > 56.dp)
        composeRule
            .onNodeWithText(labelToVerify, useUnmergedTree = true)
            .assertNoVisualTextOverflow(labelTag)
    }

    private fun SemanticsNodeInteraction.assertNoVisualTextOverflow(
        label: String,
        requireSingleLine: Boolean = false,
    ) {
        val node = fetchSemanticsNode()
        val action = node.config[SemanticsActions.GetTextLayoutResult].action
        val results = mutableListOf<TextLayoutResult>()
        action?.invoke(results)
        assertTrue("Expected text layout result for $label", results.isNotEmpty())
        val hasClipping =
            results.any { result ->
                result.didOverflowHeight ||
                    (requireSingleLine && result.lineCount > 1) ||
                    (0 until result.lineCount).any { line ->
                        result.isLineEllipsized(line) || result.getLineRight(line) > result.size.width + 1f
                    }
            }
        assertFalse("$label must not clip or ellipsize text at 200% fontScale / 320dp width", hasClipping)
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class ConversationPatternWallpaperCacheTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `ConversationWallpaperLayer renders all four pattern presets with preserved test tags and visible pattern strokes`() {
        var activePreset by mutableStateOf(ChatWallpaperPatternPreset.DOTS)

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                Box(modifier = Modifier.size(160.dp)) {
                    ConversationWallpaperLayer(
                        wallpaper = ChatWallpaperConfig.pattern(preset = activePreset),
                    )
                }
            }
        }

        ChatWallpaperPatternPreset.entries.forEach { preset ->
            activePreset = preset
            composeRule.waitForIdle()

            val tag = "conversation_wallpaper_pattern_${preset.name}"
            composeRule.onNodeWithTag("conversation_wallpaper_layer").assertIsDisplayed()
            val bitmap =
                composeRule
                    .onNodeWithTag(tag)
                    .assertIsDisplayed()
                    .captureToImage()
                    .asAndroidBitmap()
            val (basePixels, patternPixels) =
                countBaseAndPatternPixels(
                    bitmap = bitmap,
                    baseArgb = preset.resolvedBase(isDarkTheme = false).toArgb(),
                )
            assertTrue("Expected base color pixels for $preset", basePixels > 0)
            assertTrue("Expected drawn pattern pixels for $preset", patternPixels > 0)
        }
    }

    @Test
    fun `ConversationPatternCanvas caches geometry across redraws and rebuilds on preset or size changes`() {
        var preset by mutableStateOf(ChatWallpaperPatternPreset.DIAMONDS)
        var widthDp by mutableStateOf(160.dp)
        var heightDp by mutableStateOf(200.dp)
        var redrawTick by mutableIntStateOf(0)
        var drawPasses = 0
        var geometryBuilds = 0
        val onGeometryBuilt: () -> Unit = { geometryBuilds++ }

        composeRule.setContent {
            Box(
                modifier =
                    Modifier
                        .size(width = widthDp, height = heightDp)
                        .drawWithContent {
                            @Suppress("UNUSED_EXPRESSION")
                            redrawTick
                            drawPasses++
                            drawContent()
                        },
            ) {
                ConversationPatternCanvas(
                    preset = preset,
                    isDarkTheme = false,
                    modifier =
                        Modifier
                            .size(width = widthDp, height = heightDp)
                            .testTag("cached_pattern_canvas"),
                    onGeometryBuilt = onGeometryBuilt,
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("cached_pattern_canvas").captureToImage()
        assertEquals("Initial draw should build geometry once", 1, geometryBuilds)
        val initialDrawPasses = drawPasses

        // Trigger multiple redraws with unchanged size, density, and preset.
        repeat(4) {
            redrawTick++
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("cached_pattern_canvas").captureToImage()
        }
        assertTrue("Expected additional draw passes after invalidation", drawPasses > initialDrawPasses)
        assertEquals("Redraws with unchanged size, density, and preset must not rebuild geometry", 1, geometryBuilds)

        // Changing preset must invalidate cache and rebuild geometry.
        preset = ChatWallpaperPatternPreset.WAVES
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("cached_pattern_canvas").captureToImage()
        assertEquals("Preset change must rebuild cached geometry", 2, geometryBuilds)

        // Changing size must invalidate cache and rebuild geometry.
        widthDp = 220.dp
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("cached_pattern_canvas").captureToImage()
        assertEquals("Size change must rebuild cached geometry", 3, geometryBuilds)
    }

    @Test
    fun `ConversationPatternCanvas updates theme colors immediately without rebuilding geometry`() {
        var isDarkTheme by mutableStateOf(false)
        var geometryBuilds = 0
        val onGeometryBuilt: () -> Unit = { geometryBuilds++ }

        composeRule.setContent {
            ConversationPatternCanvas(
                preset = ChatWallpaperPatternPreset.DOTS,
                isDarkTheme = isDarkTheme,
                modifier =
                    Modifier
                        .size(120.dp)
                        .testTag("theme_switch_pattern_canvas"),
                onGeometryBuilt = onGeometryBuilt,
            )
        }
        composeRule.waitForIdle()

        val lightBitmap = composeRule.onNodeWithTag("theme_switch_pattern_canvas").captureToImage().asAndroidBitmap()
        assertEquals(1, geometryBuilds)
        assertTrue(
            "Expected light base color before theme switch",
            containsColor(lightBitmap, ChatWallpaperPatternPreset.DOTS.resolvedBase(isDarkTheme = false).toArgb()),
        )

        isDarkTheme = true
        composeRule.waitForIdle()

        val darkBitmap = composeRule.onNodeWithTag("theme_switch_pattern_canvas").captureToImage().asAndroidBitmap()
        assertEquals("Theme color switch with unchanged size, density, and preset should reuse geometry", 1, geometryBuilds)
        assertTrue(
            "Expected dark base color immediately after theme switch",
            containsColor(darkBitmap, ChatWallpaperPatternPreset.DOTS.resolvedBase(isDarkTheme = true).toArgb()),
        )
    }

    @Test
    fun `ConversationPatternCanvas skips pattern geometry for zero-sized layout and builds once resized`() {
        var boxSize by mutableStateOf(0.dp)
        var geometryBuilds = 0
        val onGeometryBuilt: () -> Unit = { geometryBuilds++ }

        composeRule.setContent {
            Box(modifier = Modifier.size(96.dp).testTag("zero_size_pattern_host")) {
                ConversationPatternCanvas(
                    preset = ChatWallpaperPatternPreset.DIAGONAL_LINES,
                    isDarkTheme = false,
                    modifier = Modifier.size(boxSize).testTag("zero_size_pattern_canvas"),
                    onGeometryBuilt = onGeometryBuilt,
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("zero_size_pattern_host").captureToImage()
        assertEquals("Zero-sized layout must skip pattern loops", 0, geometryBuilds)

        boxSize = 96.dp
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("zero_size_pattern_canvas").captureToImage()
        assertEquals("Resizing from zero to non-zero must build geometry once", 1, geometryBuilds)
    }

    private fun countBaseAndPatternPixels(
        bitmap: Bitmap,
        baseArgb: Int,
    ): Pair<Int, Int> {
        var basePixels = 0
        var patternPixels = 0
        for (y in 0 until bitmap.height step 2) {
            for (x in 0 until bitmap.width step 2) {
                if (bitmap.getPixel(x, y) == baseArgb) basePixels++ else patternPixels++
            }
        }
        return basePixels to patternPixels
    }

    private fun containsColor(
        bitmap: Bitmap,
        targetArgb: Int,
    ): Boolean {
        for (y in 0 until bitmap.height step 2) {
            for (x in 0 until bitmap.width step 2) {
                if (bitmap.getPixel(x, y) == targetArgb) return true
            }
        }
        return false
    }
}
