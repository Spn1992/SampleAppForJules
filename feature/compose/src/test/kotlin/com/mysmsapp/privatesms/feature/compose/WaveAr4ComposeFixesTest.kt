package com.mysmsapp.privatesms.feature.compose

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendPreset
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.SmsSegmentCounter
import com.mysmsapp.privatesms.core.telephony.SmsSimpleCharacterTransliterator
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveAr4ComposeFixesTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun simpleCharacterConverter_normalizesSmartPunctuationAndDiacriticsToGsm7() {
        val original = "“Café” — naïve résumé… it’s €5"
        assertTrue(SmsSimpleCharacterTransliterator.hasConvertibleCharacters(original))
        val converted = SmsSimpleCharacterTransliterator.transliterate(original)
        assertEquals("\"Café\" - naive résumé... it's €5", converted)
        assertEquals(
            SmsSegmentWarningLevel.NONE,
            resolveSmsSegmentWarningLevel(SmsSegmentCounter.calculate(converted)),
        )
        assertFalse(SmsSimpleCharacterTransliterator.hasConvertibleCharacters("Plain GSM-7 message"))
    }

    @Test
    fun resolveSmsSegmentWarningLevel_distinguishesNormalMultipartAndUcs2() {
        assertEquals(
            SmsSegmentWarningLevel.NONE,
            resolveSmsSegmentWarningLevel(SmsSegmentCounter.calculate("")),
        )
        assertEquals(
            SmsSegmentWarningLevel.NONE,
            resolveSmsSegmentWarningLevel(SmsSegmentCounter.calculate("Hello world")),
        )
        assertEquals(
            SmsSegmentWarningLevel.MULTIPART,
            resolveSmsSegmentWarningLevel(SmsSegmentCounter.calculate("A".repeat(170))),
        )
        assertEquals(
            SmsSegmentWarningLevel.UCS2,
            resolveSmsSegmentWarningLevel(SmsSegmentCounter.calculate("Hello \u201Cworld\u201D")),
        )
    }

    @Test
    fun mergePersistedPerSimSignatures_respectsInMemoryOverrides() {
        val merged =
            mergePersistedPerSimSignatures(
                current = mapOf(1 to "In-memory SIM 1"),
                persisted = mapOf(1 to "Persisted SIM 1", 2 to "Persisted SIM 2", 3 to "Persisted SIM 3"),
                overriddenSubscriptionIds = setOf(2),
            )
        assertEquals(mapOf(1 to "In-memory SIM 1", 3 to "Persisted SIM 3"), merged)
    }

    @Test
    fun sharedSchedulePresetValidator_rejectsPastCustomTimestampAndAcceptsFuture() {
        val now = 1_700_000_000_000L
        val futureState =
            SharedSchedulePresetValidator.selectPreset(
                preset = ScheduleSendPreset.TOMORROW_MORNING,
                currentCustomEpochMillis = null,
                nowEpochMillis = now,
            )
        assertNull(futureState.validationError)

        val pastState =
            SharedSchedulePresetValidator.adjustCustomSchedule(
                currentCustomEpochMillis = now + 60_000L,
                deltaDays = -1L,
                deltaMinutes = 0L,
                nowEpochMillis = now,
            )
        assertNotNull(pastState.validationError)
        assertEquals(ScheduleSendPreset.CUSTOM, pastState.selectedPreset)
    }

    @Test
    fun loadMmsAttachmentsStrict_blocksSendWhenAnyAttachmentIsUnreadable() {
        val goodUri = "content://media/external/images/media/1"
        val badUri = "content://media/external/images/media/2"
        val loader =
            object : MmsAttachmentUriLoader {
                override fun inspectUri(uri: Uri): DraftMmsAttachment? = null

                override fun readAttachmentInput(uri: Uri): MmsAttachmentInput? =
                    if (uri.toString() == goodUri) {
                        MmsAttachmentInput(
                            contentType = "image/jpeg",
                            bytes = byteArrayOf(1, 2, 3),
                            filename = "good.jpg",
                        )
                    } else {
                        null
                    }
            }
        val attachments =
            listOf(
                DraftMmsAttachment(
                    uri = goodUri,
                    displayName = "good.jpg",
                    contentType = "image/jpeg",
                    sizeBytes = 3L,
                ),
                DraftMmsAttachment(
                    uri = badUri,
                    displayName = "missing.jpg",
                    contentType = "image/jpeg",
                    sizeBytes = 10L,
                ),
            )

        val result = loadMmsAttachmentsStrict(attachments, loader)
        assertTrue(result is StrictMmsAttachmentLoadResult.Unreadable)
        val unreadable = result as StrictMmsAttachmentLoadResult.Unreadable
        assertEquals(listOf("missing.jpg"), unreadable.unreadableAttachments.map { it.displayName })
        assertTrue(unreadable.formatErrorMessage().contains("missing.jpg"))
    }

    @Test
    fun composeScreen_exposesQuickReplyToggleableStateAndSimpleCharactersChip() {
        var toggledSimpleChars: Boolean? = null
        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState =
                        ComposeUiState(
                            body = "Smart \u201Cquotes\u201D test",
                            simpleCharactersEnabled = false,
                        ),
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                    onBackClick = {},
                    onToggleSimpleCharacters = { toggledSimpleChars = it },
                )
            }
        }

        composeRule
            .onNodeWithTag("compose_quick_reply_toggle_button")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
            .performClick()
        composeRule
            .onNodeWithTag("compose_quick_reply_toggle_button")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))

        composeRule
            .onNodeWithTag("compose_segment_counter")
            .assertIsDisplayed()
            .assertTextContains("Unicode", substring = true)

        composeRule
            .onNodeWithTag("compose_simple_chars_toggle")
            .assertIsDisplayed()
            .performClick()
        assertEquals(true, toggledSimpleChars)
    }

    @Test
    fun composeScreen_switchesSegmentCounterToGsm7WhenSimpleCharactersEnabled() {
        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState =
                        ComposeUiState(
                            body = "Smart \u201Cquotes\u201D test",
                            simpleCharactersEnabled = true,
                        ),
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                    onBackClick = {},
                    onToggleSimpleCharacters = {},
                )
            }
        }

        composeRule
            .onNodeWithTag("compose_segment_counter")
            .assertIsDisplayed()
            .assertTextContains("Standard", substring = true)
    }

    @Test
    fun simpleCharacterConverter_normalizesNfdCombiningMarksBeforeConversion() {
        assertEquals("é", SmsSimpleCharacterTransliterator.transliterate("e\u0301"))
        assertTrue(SmsSimpleCharacterTransliterator.hasConvertibleCharacters("e\u0301"))

        assertEquals("i", SmsSimpleCharacterTransliterator.transliterate("i\u0308"))
        assertTrue(SmsSimpleCharacterTransliterator.hasConvertibleCharacters("i\u0308"))

        assertEquals("Café naive", SmsSimpleCharacterTransliterator.transliterate("Cafe\u0301 nai\u0308ve"))
    }

    @Test
    fun composeScreen_showsSimpleCharactersChipWhenActiveSignatureHasConvertibleChars() {
        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState =
                        ComposeUiState(
                            body = "Plain GSM-7 body",
                            isSignatureEnabled = true,
                            globalSignature = "Best \u2014 Team",
                            simpleCharactersEnabled = false,
                        ),
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                    onBackClick = {},
                    onToggleSimpleCharacters = {},
                )
            }
        }

        composeRule
            .onNodeWithTag("compose_simple_chars_toggle")
            .assertIsDisplayed()
    }

    @Test
    fun composeViewModel_loadSimpleCharactersPreference_doesNotClobberUserToggle() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val loadGate = CompletableDeferred<AppMetadataEntity?>()
            val dao =
                object : AppMetadataDao {
                    override fun observeByKey(key: String): Flow<AppMetadataEntity?> = flowOf(null)

                    override suspend fun getByKey(key: String): AppMetadataEntity? =
                        if (key == KEY_SIMPLE_CHARACTERS_ENABLED) {
                            loadGate.await()
                        } else {
                            null
                        }

                    override suspend fun upsert(entity: AppMetadataEntity) = Unit

                    override suspend fun deleteByKey(key: String) = Unit
                }
            val noOpGateway =
                object : SmsTransportGateway {
                    override fun sendTextSms(
                        subId: Int,
                        destinationAddress: String,
                        body: String,
                        sentIntent: PendingIntent?,
                    ) = Unit

                    override fun downloadMultimediaMessage(
                        subId: Int,
                        contentLocation: String,
                        destinationContentUri: Uri,
                        downloadedIntent: PendingIntent?,
                    ) = Unit
                }
            val noOpNotifications =
                object : SmsNotificationDispatcher {
                    override fun ensureChannelsRegistered() = Unit

                    override fun notifyIncomingSms(
                        messageUri: Uri?,
                        sender: String,
                        body: String,
                        subId: Int,
                        threadId: Long?,
                    ) = Unit

                    override fun notifyIncomingMms(
                        mmsUri: Uri?,
                        sender: String?,
                        subject: String?,
                        retryableDownloadPending: Boolean,
                        subId: Int,
                        threadId: Long?,
                    ) = Unit

                    override fun notifyFailedMessage(
                        messageUri: Uri?,
                        recipient: String,
                    ) = Unit
                }
            val noOpSorter =
                object : BackgroundInboxSorter {
                    override val sortingState: StateFlow<InboxSortingState> =
                        MutableStateFlow(InboxSortingState.UpToDate(0))

                    override fun syncAuthorizationState() = Unit

                    override fun startInitialSortIfAuthorized() = Unit

                    override fun refreshInboxIfAuthorized() = Unit
                }
            val roleController =
                object : SmsRoleController {
                    override val packageName: String = context.packageName
                    override val sdkInt: Int = 34

                    override fun isSmsRoleAvailable(): Boolean = true

                    override fun isSmsRoleHeld(): Boolean = true

                    override fun isNotificationsPermissionGranted(): Boolean = true

                    override fun createRequestSmsRoleIntent(): Intent = Intent()

                    override fun createAppInfoSettingsIntent(): Intent = Intent()
                }
            val custody =
                OutboundSmsCustodyHandler(
                    context = context,
                    smsTransportGateway = noOpGateway,
                    notificationDispatcher = noOpNotifications,
                    backgroundInboxSorter = noOpSorter,
                )
            val viewModel =
                ComposeViewModel(
                    savedStateHandle = SavedStateHandle(),
                    smsRoleController = roleController,
                    outboundSmsCustodyHandler = custody,
                    appMetadataDao = dao,
                    ioDispatcher = Dispatchers.Unconfined,
                )

            viewModel.setSimpleCharactersEnabled(true)
            assertTrue(viewModel.uiState.value.simpleCharactersEnabled)

            loadGate.complete(
                AppMetadataEntity(
                    metadataKey = KEY_SIMPLE_CHARACTERS_ENABLED,
                    metadataValue = "false",
                    createdAtEpochMillis = 1L,
                    updatedAtEpochMillis = 1L,
                ),
            )
            composeRule.waitForIdle()

            assertTrue(viewModel.uiState.value.simpleCharactersEnabled)
        }

    @Test
    fun composeViewModel_setSimpleCharactersEnabled_usesUpsertValueAndPreservesCreatedAt() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val entries =
                MutableStateFlow(
                    mapOf(
                        KEY_SIMPLE_CHARACTERS_ENABLED to
                            AppMetadataEntity(
                                metadataKey = KEY_SIMPLE_CHARACTERS_ENABLED,
                                metadataValue = "false",
                                createdAtEpochMillis = 1_000L,
                                updatedAtEpochMillis = 1_000L,
                            ),
                    ),
                )
            val upsertValueCalls = mutableListOf<Pair<String, String>>()
            val dao =
                object : AppMetadataDao {
                    override fun observeByKey(key: String): Flow<AppMetadataEntity?> = flowOf(entries.value[key])

                    override suspend fun getByKey(key: String): AppMetadataEntity? = entries.value[key]

                    override suspend fun upsert(entity: AppMetadataEntity) {
                        entries.value = entries.value + (entity.metadataKey to entity)
                    }

                    override suspend fun upsertValue(
                        key: String,
                        value: String,
                        nowMillis: Long,
                    ) {
                        upsertValueCalls += key to value
                        super.upsertValue(key, value, nowMillis)
                    }

                    override suspend fun deleteByKey(key: String) {
                        entries.value = entries.value - key
                    }
                }
            val viewModel =
                createComposeViewModelForSimpleCharsTest(
                    context = context,
                    dao = dao,
                )

            viewModel.setSimpleCharactersEnabled(true)
            composeRule.waitForIdle()

            assertEquals(listOf(KEY_SIMPLE_CHARACTERS_ENABLED to "true"), upsertValueCalls)
            val afterEnable = dao.getByKey(KEY_SIMPLE_CHARACTERS_ENABLED)
            assertEquals("true", afterEnable?.metadataValue)
            assertEquals(1_000L, afterEnable?.createdAtEpochMillis)
            assertTrue((afterEnable?.updatedAtEpochMillis ?: 0L) >= 1_000L)

            viewModel.setSimpleCharactersEnabled(false)
            composeRule.waitForIdle()

            assertEquals(
                listOf(
                    KEY_SIMPLE_CHARACTERS_ENABLED to "true",
                    KEY_SIMPLE_CHARACTERS_ENABLED to "false",
                ),
                upsertValueCalls,
            )
            val afterDisable = dao.getByKey(KEY_SIMPLE_CHARACTERS_ENABLED)
            assertEquals("false", afterDisable?.metadataValue)
            assertEquals(1_000L, afterDisable?.createdAtEpochMillis)
            assertTrue((afterDisable?.updatedAtEpochMillis ?: 0L) >= (afterEnable?.updatedAtEpochMillis ?: 0L))
        }

    private fun createComposeViewModelForSimpleCharsTest(
        context: Context,
        dao: AppMetadataDao,
    ): ComposeViewModel {
        val noOpGateway =
            object : SmsTransportGateway {
                override fun sendTextSms(
                    subId: Int,
                    destinationAddress: String,
                    body: String,
                    sentIntent: PendingIntent?,
                ) = Unit

                override fun downloadMultimediaMessage(
                    subId: Int,
                    contentLocation: String,
                    destinationContentUri: Uri,
                    downloadedIntent: PendingIntent?,
                ) = Unit
            }
        val noOpNotifications =
            object : SmsNotificationDispatcher {
                override fun ensureChannelsRegistered() = Unit

                override fun notifyIncomingSms(
                    messageUri: Uri?,
                    sender: String,
                    body: String,
                    subId: Int,
                    threadId: Long?,
                ) = Unit

                override fun notifyIncomingMms(
                    mmsUri: Uri?,
                    sender: String?,
                    subject: String?,
                    retryableDownloadPending: Boolean,
                    subId: Int,
                    threadId: Long?,
                ) = Unit

                override fun notifyFailedMessage(
                    messageUri: Uri?,
                    recipient: String,
                ) = Unit
            }
        val noOpSorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit

                override fun refreshInboxIfAuthorized() = Unit
            }
        val roleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = 34

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        val custody =
            OutboundSmsCustodyHandler(
                context = context,
                smsTransportGateway = noOpGateway,
                notificationDispatcher = noOpNotifications,
                backgroundInboxSorter = noOpSorter,
            )
        return ComposeViewModel(
            savedStateHandle = SavedStateHandle(),
            smsRoleController = roleController,
            outboundSmsCustodyHandler = custody,
            appMetadataDao = dao,
            ioDispatcher = Dispatchers.Unconfined,
        )
    }
}
