package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.net.Uri
import android.provider.Telephony
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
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
import kotlin.math.abs
import android.graphics.Color as AndroidColor

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class ConversationWallpaperExifAndDimTest {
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
    fun `importing landscape JPEG with ORIENTATION_ROTATE_90 produces upright portrait wallpaper`() {
        val source =
            writeFourQuadrantJpegWithExif(
                name = "exif_rotate_90.jpg",
                width = 200,
                height = 100,
                orientation = ExifInterface.ORIENTATION_ROTATE_90,
            )
        try {
            val fileName = ConversationWallpaperStorage.importWallpaperPhoto(context, Uri.fromFile(source), "thread:90")
            assertNotNull("Expected imported wallpaper filename", fileName)
            val privateFile = ConversationWallpaperStorage.resolvePhotoFile(context, fileName)
            assertNotNull("Expected imported wallpaper file on disk", privateFile)

            val decoded = BitmapFactory.decodeFile(privateFile!!.absolutePath)
            assertNotNull("Expected decodable imported wallpaper", decoded)
            try {
                assertEquals(100, decoded.width)
                assertEquals(200, decoded.height)
                assertQuadrantColors(
                    bitmap = decoded,
                    expected = WallpaperQuadrantColors(AndroidColor.BLUE, AndroidColor.RED, AndroidColor.YELLOW, AndroidColor.GREEN),
                    label = "ORIENTATION_ROTATE_90",
                )
            } finally {
                decoded.recycle()
            }

            val outputOrientation =
                ExifInterface(privateFile.absolutePath).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            assertTrue(
                "Re-encoded wallpaper should not keep rotated EXIF tag, got $outputOrientation",
                outputOrientation == ExifInterface.ORIENTATION_NORMAL ||
                    outputOrientation == ExifInterface.ORIENTATION_UNDEFINED,
            )
        } finally {
            source.delete()
        }
    }

    @Test
    fun `importing JPEGs with rotate 180 rotate 270 and mirror EXIF orientations produces upright pixels`() {
        for (case in exifOrientationCases) {
            val source =
                writeFourQuadrantJpegWithExif(
                    name = "exif_${case.orientation}.jpg",
                    width = 200,
                    height = 100,
                    orientation = case.orientation,
                )
            try {
                val fileName =
                    ConversationWallpaperStorage.importWallpaperPhoto(
                        context,
                        Uri.fromFile(source),
                        "thread:${case.orientation}",
                    )
                assertNotNull("Expected imported filename for orientation=${case.orientation}", fileName)
                val privateFile = ConversationWallpaperStorage.resolvePhotoFile(context, fileName)!!
                val decoded = BitmapFactory.decodeFile(privateFile.absolutePath)
                try {
                    assertEquals("Width mismatch for orientation=${case.orientation}", case.expectedWidth, decoded.width)
                    assertEquals("Height mismatch for orientation=${case.orientation}", case.expectedHeight, decoded.height)
                    assertQuadrantColors(decoded, case.colors, "orientation=${case.orientation}")
                } finally {
                    decoded.recycle()
                }
            } finally {
                source.delete()
            }
        }
    }

    private val exifOrientationCases =
        listOf(
            ExifCase(
                ExifInterface.ORIENTATION_ROTATE_180,
                200,
                100,
                WallpaperQuadrantColors(AndroidColor.YELLOW, AndroidColor.BLUE, AndroidColor.GREEN, AndroidColor.RED),
            ),
            ExifCase(
                ExifInterface.ORIENTATION_ROTATE_270,
                100,
                200,
                WallpaperQuadrantColors(AndroidColor.GREEN, AndroidColor.YELLOW, AndroidColor.RED, AndroidColor.BLUE),
            ),
            ExifCase(
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL,
                200,
                100,
                WallpaperQuadrantColors(AndroidColor.GREEN, AndroidColor.RED, AndroidColor.YELLOW, AndroidColor.BLUE),
            ),
            ExifCase(
                ExifInterface.ORIENTATION_FLIP_VERTICAL,
                200,
                100,
                WallpaperQuadrantColors(AndroidColor.BLUE, AndroidColor.YELLOW, AndroidColor.RED, AndroidColor.GREEN),
            ),
            ExifCase(
                ExifInterface.ORIENTATION_TRANSPOSE,
                100,
                200,
                WallpaperQuadrantColors(AndroidColor.RED, AndroidColor.BLUE, AndroidColor.GREEN, AndroidColor.YELLOW),
            ),
            ExifCase(
                ExifInterface.ORIENTATION_TRANSVERSE,
                100,
                200,
                WallpaperQuadrantColors(AndroidColor.YELLOW, AndroidColor.GREEN, AndroidColor.BLUE, AndroidColor.RED),
            ),
        )

    @Test
    fun `setChatWallpaperPhoto toggles isImportingWallpaperPhoto on both success and failure`() {
        val testDispatcher = StandardTestDispatcher()
        val threadId = 104L
        val sender = "+919900112277"
        val vm = createViewModel(threadRecords = listOf(sampleIncomingRecord(threadId, sender)), ioDispatcher = testDispatcher)
        vm.bindConversation(senderAddress = sender, threadId = threadId)
        testDispatcher.scheduler.advanceUntilIdle()
        assertFalse(vm.uiState.value.isImportingWallpaperPhoto)

        val validSource =
            writeFourQuadrantJpegWithExif(
                name = "import_progress_valid.jpg",
                width = 120,
                height = 120,
                orientation = ExifInterface.ORIENTATION_NORMAL,
            )
        val missingSource = File(context.cacheDir, "does_not_exist_wallpaper.jpg").apply { delete() }
        try {
            vm.setChatWallpaperPhoto(Uri.fromFile(validSource))
            assertTrue("Expected isImportingWallpaperPhoto=true while import is pending", vm.uiState.value.isImportingWallpaperPhoto)
            testDispatcher.scheduler.advanceUntilIdle()
            assertFalse("Expected isImportingWallpaperPhoto=false after success", vm.uiState.value.isImportingWallpaperPhoto)
            assertEquals(ChatWallpaperKind.PHOTO, vm.uiState.value.chatWallpaper.kind)

            vm.setChatWallpaperPhoto(Uri.fromFile(missingSource))
            assertTrue(
                "Expected isImportingWallpaperPhoto=true while failing import is pending",
                vm.uiState.value.isImportingWallpaperPhoto,
            )
            testDispatcher.scheduler.advanceUntilIdle()
            assertFalse("Expected isImportingWallpaperPhoto=false after decode failure", vm.uiState.value.isImportingWallpaperPhoto)
            assertEquals(
                context.getString(R.string.inbox_feedback_chat_wallpaper_photo_error),
                vm.uiState.value.actionFeedbackMessage,
            )
        } finally {
            validSource.delete()
        }
    }

    @Test
    fun `ChatThemeColorPickerSheet disables Choose photo button and shows progress indicator while importing`() {
        var importing by mutableStateOf(true)

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.DARK) {
                ChatThemeColorPickerSheet(
                    selectedThemeColor = ChatThemeColor.OCEAN,
                    onSelectThemeColor = {},
                    onDismiss = {},
                    selectedWallpaper = ChatWallpaperConfig.DEFAULT,
                    onSelectWallpaper = {},
                    onChooseWallpaperPhoto = {},
                    onResetWallpaper = {},
                    isImportingWallpaperPhoto = importing,
                    initialSection = ChatAppearanceSection.WALLPAPER,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("chat_wallpaper_choose_photo_button").assertIsNotEnabled()
        composeRule.onNodeWithTag("chat_wallpaper_importing_photo_indicator", useUnmergedTree = true).assertIsDisplayed()

        importing = false
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("chat_wallpaper_choose_photo_button").assertIsEnabled()
        assertTrue(
            composeRule
                .onAllNodesWithTag("chat_wallpaper_importing_photo_indicator", useUnmergedTree = true)
                .fetchSemanticsNodes()
                .isEmpty(),
        )
    }

    @Test
    fun `dragging dim slider updates live preview and semantics during drag and commits once on release`() {
        var currentWallpaper by mutableStateOf(
            ChatWallpaperConfig.solid(ChatWallpaperSolidPreset.SAGE, dimInDarkTheme = true, dimAmount = 0.2f),
        )
        val committedUpdates = mutableListOf<ChatWallpaperConfig>()

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.DARK) {
                ChatThemeColorPickerSheet(
                    selectedThemeColor = ChatThemeColor.OCEAN,
                    onSelectThemeColor = {},
                    onDismiss = {},
                    selectedWallpaper = currentWallpaper,
                    onSelectWallpaper = { updated ->
                        committedUpdates += updated
                        currentWallpaper = updated
                    },
                    onChooseWallpaperPhoto = {},
                    onResetWallpaper = {},
                    initialSection = ChatAppearanceSection.WALLPAPER,
                )
            }
        }
        composeRule.waitForIdle()

        val sliderNode = composeRule.onNodeWithTag("chat_wallpaper_dim_slider").performScrollTo()
        val initialStateDesc = sliderNode.fetchSemanticsNode().config[SemanticsProperties.StateDescription]
        assertEquals("20%", initialStateDesc)

        sliderNode.performTouchInput {
            down(Offset(width * 0.27f, centerY))
            moveTo(Offset(width * 0.55f, centerY))
            moveTo(Offset(width * 0.80f, centerY))
        }
        composeRule.waitForIdle()

        assertEquals("Expected zero commits while slider drag is in progress", 0, committedUpdates.size)
        val draggingStateDesc = sliderNode.fetchSemanticsNode().config[SemanticsProperties.StateDescription]
        assertNotEquals("Expected live stateDescription update during drag", initialStateDesc, draggingStateDesc)
        composeRule.onNodeWithTag("conversation_wallpaper_dim_scrim", useUnmergedTree = true).assertIsDisplayed()

        sliderNode.performTouchInput { up() }
        composeRule.waitForIdle()

        assertEquals("Expected exactly one commit when slider drag finishes", 1, committedUpdates.size)
        assertTrue(
            "Expected committed dimAmount > 0.2f, got ${committedUpdates.single().dimAmount}",
            committedUpdates.single().dimAmount > 0.2f,
        )
    }

    @Test
    fun `ChatWallpaperDarkDimControls shows caption in Light Theme and hides it in Dark and AMOLED themes`() {
        var themePreference by mutableStateOf(ThemePreference.LIGHT)
        val wallpaper = ChatWallpaperConfig.solid(ChatWallpaperSolidPreset.MIST, dimInDarkTheme = true, dimAmount = 0.35f)

        composeRule.setContent {
            MySmsTheme(themePreference = themePreference) {
                ChatWallpaperDarkDimControls(
                    wallpaper = wallpaper,
                    onUpdateWallpaper = {},
                    controlBorder = LocalPrivateSmsExtendedColors.current.controlBorder,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("chat_wallpaper_dim_light_theme_caption")
            .assertIsDisplayed()
            .assertTextEquals(context.getString(R.string.inbox_wallpaper_dim_light_theme_note))

        themePreference = ThemePreference.DARK
        composeRule.waitForIdle()
        assertTrue(
            "Expected Light Theme dim caption hidden in Dark Theme",
            composeRule.onAllNodesWithTag("chat_wallpaper_dim_light_theme_caption").fetchSemanticsNodes().isEmpty(),
        )

        themePreference = ThemePreference.AMOLED
        composeRule.waitForIdle()
        assertTrue(
            "Expected Light Theme dim caption hidden in AMOLED Theme",
            composeRule.onAllNodesWithTag("chat_wallpaper_dim_light_theme_caption").fetchSemanticsNodes().isEmpty(),
        )
    }

    private fun createViewModel(
        threadRecords: List<ThreadSmsRecord>,
        ioDispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
    ): LiveConversationViewModel {
        val threadId = threadRecords.firstOrNull()?.threadId ?: 1L
        return LiveConversationViewModel(
            scopedInboxRepository = ScopedInboxRepository(db, ioDispatcher = ioDispatcher),
            telephonyThreadRepository = FakeInMemoryTelephonyThreadRepository(threadRecords, threadId),
            outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
            appMetadataDao = db.appMetadataDao(),
            threadTriageStateDao = db.threadTriageStateDao(),
            conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
            appContext = context,
            ioDispatcher = ioDispatcher,
            draftSaveDebounceMs = 0L,
        )
    }

    private fun sampleIncomingRecord(
        threadId: Long,
        sender: String,
    ): ThreadSmsRecord =
        ThreadSmsRecord(
            providerId = 2001L,
            threadId = threadId,
            address = sender,
            body = "Wallpaper EXIF test",
            timestampEpochMs = System.currentTimeMillis() - 60_000L,
            smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
            subId = 1,
            isRead = true,
        )

    private fun writeFourQuadrantJpegWithExif(
        name: String,
        width: Int,
        height: Int,
        orientation: Int,
    ): File {
        val file = File(context.cacheDir, name)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val midX = width / 2
        val midY = height / 2
        for (y in 0 until height) {
            for (x in 0 until width) {
                val color =
                    when {
                        x < midX && y < midY -> AndroidColor.RED
                        x >= midX && y < midY -> AndroidColor.GREEN
                        x < midX && y >= midY -> AndroidColor.BLUE
                        else -> AndroidColor.YELLOW
                    }
                bitmap.setPixel(x, y, color)
            }
        }
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 100, out)
        }
        bitmap.recycle()
        val exif = ExifInterface(file.absolutePath)
        exif.setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
        exif.saveAttributes()
        return file
    }

    private fun assertQuadrantColors(
        bitmap: Bitmap,
        expected: WallpaperQuadrantColors,
        label: String,
    ) {
        val x1 = bitmap.width / 4
        val x2 = (bitmap.width * 3) / 4
        val y1 = bitmap.height / 4
        val y2 = (bitmap.height * 3) / 4
        assertColorClose(expected.topLeft, bitmap.getPixel(x1, y1), "$label TL")
        assertColorClose(expected.topRight, bitmap.getPixel(x2, y1), "$label TR")
        assertColorClose(expected.bottomLeft, bitmap.getPixel(x1, y2), "$label BL")
        assertColorClose(expected.bottomRight, bitmap.getPixel(x2, y2), "$label BR")
    }

    private fun assertColorClose(
        expected: Int,
        actual: Int,
        label: String,
    ) {
        val dr = abs(AndroidColor.red(expected) - AndroidColor.red(actual))
        val dg = abs(AndroidColor.green(expected) - AndroidColor.green(actual))
        val db = abs(AndroidColor.blue(expected) - AndroidColor.blue(actual))
        assertTrue(
            "$label color mismatch: expected=#${Integer.toHexString(expected)} actual=#${Integer.toHexString(actual)}",
            dr <= 40 && dg <= 40 && db <= 40,
        )
    }

    private data class WallpaperQuadrantColors(
        val topLeft: Int,
        val topRight: Int,
        val bottomLeft: Int,
        val bottomRight: Int,
    )

    private data class ExifCase(
        val orientation: Int,
        val expectedWidth: Int,
        val expectedHeight: Int,
        val colors: WallpaperQuadrantColors,
    )
}
