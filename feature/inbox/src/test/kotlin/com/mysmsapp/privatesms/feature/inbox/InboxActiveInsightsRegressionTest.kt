package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.provider.Telephony
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ConversationAlertLevel
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.designsystem.component.PRIVATE_SMS_FILTER_CHIP_CHECK_TAG
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.core.notifications.PerThreadNotificationChannelManager
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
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
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class InboxActiveInsightsRegressionTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var scopedRepository: ScopedInboxRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        scopedRepository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `actionBridge wires mute notification mode and persistence without explicit screen callbacks`() {
        val threadId = 42L
        val sender = "+919820144120"
        val vm = createViewModel(threadRecords = listOf(sampleIncomingRecord(threadId, sender, "Hello!")))
        vm.bindConversation(senderAddress = sender, threadId = threadId)

        composeRule.setContent {
            MySmsTheme {
                val state by vm.uiState.collectAsState()
                // Intentionally omit optional callbacks (same call-site pattern as MainActivity.kt)
                ConversationMoveRuleScreen(state = state)
            }
        }
        composeRule.waitForIdle()

        // Open overflow menu -> Notification settings -> Priority mode + Mute toggle
        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_menu_notification_settings").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chat_notif_mode_PRIORITY").performClick()
        composeRule.waitForIdle()

        assertEquals(ChatNotificationMode.PRIORITY, vm.uiState.value.chatNotificationMode)
        val savedPref =
            runBlocking {
                PerThreadNotificationChannelManager.resolvePreferenceForConversation(
                    dao = db.conversationNotificationPreferenceDao(),
                    threadId = threadId,
                    sender = sender,
                )
            }
        assertNotNull(savedPref)
        assertEquals(ConversationAlertLevel.HIGH_PRIORITY.name, savedPref?.alertLevel)

        composeRule.onNodeWithTag("chat_notif_mute_switch", useUnmergedTree = true).performClick()
        composeRule.waitForIdle()
        assertTrue(vm.uiState.value.isChatMuted)
        val mutedPref =
            runBlocking {
                PerThreadNotificationChannelManager.resolvePreferenceForConversation(
                    dao = db.conversationNotificationPreferenceDao(),
                    threadId = threadId,
                    sender = sender,
                )
            }
        assertTrue(mutedPref?.isMuted == true)
    }

    @Test
    fun `expired chat snooze clears leaked muted state in both triage and notification preference DAOs on bind`() =
        runBlocking {
            val threadId = 77L
            val sender = "+919811122233"
            val now = System.currentTimeMillis()
            val expiredUntil = now - 60_000L
            val canonicalKey = PerThreadNotificationChannelManager.canonicalThreadKey(threadId, sender)!!

            db.appMetadataDao().upsertValue(
                key = "chat_snooze:thread_$threadId",
                value = expiredUntil.toString(),
                nowMillis = now - 120_000L,
            )
            db.threadTriageStateDao().upsert(
                ThreadTriageStateEntity(
                    threadKey = "thread:$threadId",
                    isMuted = true,
                    updatedAtMillis = now - 120_000L,
                ),
            )
            db.conversationNotificationPreferenceDao().upsert(
                ConversationNotificationPreferenceEntity(
                    threadKey = canonicalKey,
                    alertLevel = ConversationAlertLevel.MUTED.name,
                    isMuted = true,
                    updatedAtEpochMillis = now - 120_000L,
                ),
            )

            val vm = createViewModel(threadRecords = listOf(sampleIncomingRecord(threadId, sender, "Ping")))
            vm.bindConversation(senderAddress = sender, threadId = threadId)
            composeRule.waitForIdle()

            assertNull(vm.uiState.value.snoozedUntilEpochMillis)
            assertFalse(vm.uiState.value.isChatMuted)
            assertNull(db.appMetadataDao().getByKey("chat_snooze:thread_$threadId"))
            assertFalse(db.threadTriageStateDao().getByThreadKey("thread:$threadId")?.isMuted == true)
            assertFalse(db.conversationNotificationPreferenceDao().getByThreadKey(canonicalKey)?.isMuted == true)
        }

    @Test
    fun `chat theme color persists across ViewModel rebind and renders in overflow menu`() {
        val threadId = 88L
        val sender = "+919900112233"
        val vm = createViewModel(threadRecords = listOf(sampleIncomingRecord(threadId, sender, "Color test")))
        vm.bindConversation(senderAddress = sender, threadId = threadId)

        composeRule.setContent {
            MySmsTheme {
                val state by vm.uiState.collectAsState()
                ConversationMoveRuleScreen(state = state)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_menu_details_and_privacy").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_menu_chat_theme").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chat_theme_color_OCEAN").performClick()
        composeRule.waitForIdle()

        assertEquals(ChatThemeColor.OCEAN, vm.uiState.value.chatThemeColor)

        val vmRebound = createViewModel(threadRecords = listOf(sampleIncomingRecord(threadId, sender, "Color test")))
        vmRebound.bindConversation(senderAddress = sender, threadId = threadId)
        composeRule.waitForIdle()

        assertEquals(ChatThemeColor.OCEAN, vmRebound.uiState.value.chatThemeColor)
    }

    @Test
    fun `buildSystemNotificationSettingsIntent targets per-thread channel instead of hardcoded personal channel`() {
        val intent =
            buildSystemNotificationSettingsIntent(
                context = context,
                threadId = 55L,
                senderAddress = "+919820144120",
            )
        val channelId = intent.getStringExtra(Settings.EXTRA_CHANNEL_ID)
        assertNotNull(channelId)
        assertTrue("Expected per-thread channel ID, got $channelId", channelId!!.startsWith("thread_"))
        assertFalse(channelId == "messages_personal")
    }

    @Test
    fun `scheduleRemindMe stores canonical UUID reminder ID`() =
        runBlocking {
            val threadId = 66L
            val sender = "+919876543210"
            val vm = createViewModel(threadRecords = listOf(sampleIncomingRecord(threadId, sender, "Pay bill")))
            vm.bindConversation(senderAddress = sender, threadId = threadId)
            composeRule.waitForIdle()

            vm.scheduleRemindMe(message = null, preset = RemindMePreset.IN_ONE_HOUR)
            val reminders =
                db
                    .reminderScheduleDao()
                    .observeAllRemindersWithSchedules()
                    .first()
                    .map { it.reminder }
            assertEquals(1, reminders.size)
            val parsedUuid = UUID.fromString(reminders.first().reminderId)
            assertNotNull(parsedUuid)
        }

    @Test
    fun `all messages screen filters by dual SIM and does not fake delete when callbacks are null`() {
        val sim1 = ActiveSimSlot(subscriptionId = 1, simSlotIndex = 0, displayName = "Jio", carrierName = "Jio")
        val sim2 = ActiveSimSlot(subscriptionId = 2, simSlotIndex = 1, displayName = "Airtel", carrierName = "Airtel")
        val msg1 = samplePassbookRecord(id = "10", sender = "+919800000001", body = "SIM1 message", simSlot = 1, category = "Spam")
        val msg2 = samplePassbookRecord(id = "20", sender = "+919800000002", body = "SIM2 message", simSlot = 2, category = "Spam")

        composeRule.setContent {
            MySmsTheme {
                AllMessagesScreen(
                    messages = listOf(msg1, msg2),
                    highlightedSmsId = null,
                    availableSims = listOf(sim1, sim2),
                    messageSubIdBySmsId = mapOf("10" to 1, "20" to 2),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("all_messages_sim_filter_all").assertIsDisplayed()
        composeRule.onNodeWithTag("all_messages_sim_filter_1").assertIsDisplayed()
        composeRule.onNodeWithTag("all_messages_sim_filter_2").assertIsDisplayed()

        // Filter to SIM 1 -> only SIM1 message visible
        composeRule.onNodeWithTag("all_messages_sim_filter_1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("SIM1 message").assertIsDisplayed()
        composeRule.onNodeWithText("SIM2 message").assertDoesNotExist()

        // Back to All SIMs -> both visible, and attempting bulk delete with null callbacks keeps items & shows notice
        composeRule.onNodeWithTag("all_messages_sim_filter_all").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("all_messages_select_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("all_messages_card_10").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("all_messages_bulk_delete_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("all_messages_bulk_delete_confirm_btn").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("all_messages_persistence_notice").assertIsDisplayed()
        composeRule.onNodeWithText("SIM1 message").assertIsDisplayed()
    }

    @Test
    fun `all messages dual SIM filter row exposes SelectableGroup, RadioButton role, decorative checkmark, and 48dp targets`() {
        val sim1 = ActiveSimSlot(subscriptionId = 1, simSlotIndex = 0, displayName = "Jio", carrierName = "Jio")
        val sim2 = ActiveSimSlot(subscriptionId = 2, simSlotIndex = 1, displayName = "Airtel", carrierName = "Airtel")
        val msg1 = samplePassbookRecord(id = "10", sender = "+919800000001", body = "SIM1 message", simSlot = 1, category = "Personal")
        val msg2 = samplePassbookRecord(id = "20", sender = "+919800000002", body = "SIM2 message", simSlot = 2, category = "Personal")
        var themePref by mutableStateOf(ThemePreference.LIGHT)

        composeRule.setContent {
            MySmsTheme(themePreference = themePref) {
                AllMessagesScreen(
                    messages = listOf(msg1, msg2),
                    highlightedSmsId = null,
                    availableSims = listOf(sim1, sim2),
                    messageSubIdBySmsId = mapOf("10" to 1, "20" to 2),
                )
            }
        }
        composeRule.waitForIdle()

        val groupMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)
        val radioMatcher = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)

        listOf(ThemePreference.LIGHT, ThemePreference.DARK, ThemePreference.AMOLED).forEach { theme ->
            themePref = theme
            composeRule.waitForIdle()

            composeRule
                .onNodeWithTag("all_messages_sim_filter_row")
                .assertIsDisplayed()
                .assert(groupMatcher)

            composeRule
                .onNode(hasTestTag("all_messages_sim_filter_all") and hasAnyAncestor(groupMatcher))
                .assert(radioMatcher)
                .assertIsSelected()
                .assertHeightIsAtLeast(48.dp)

            composeRule
                .onNode(hasTestTag("all_messages_sim_filter_1") and hasAnyAncestor(groupMatcher))
                .assert(radioMatcher)
                .assertIsNotSelected()
                .assertHeightIsAtLeast(48.dp)

            composeRule
                .onNode(hasTestTag("all_messages_sim_filter_2") and hasAnyAncestor(groupMatcher))
                .assert(radioMatcher)
                .assertIsNotSelected()
                .assertHeightIsAtLeast(48.dp)

            composeRule
                .onAllNodesWithTag(PRIVATE_SMS_FILTER_CHIP_CHECK_TAG, useUnmergedTree = true)
                .assertCountEquals(1)
        }

        // Switching to SIM 1 moves selected state and decorative checkmark cleanly without polluting contentDescription
        composeRule.onNodeWithTag("all_messages_sim_filter_1").performClick()
        composeRule.waitForIdle()
        val sim1Node = composeRule.onNodeWithTag("all_messages_sim_filter_1")
        sim1Node.assertIsSelected()
        composeRule.onNodeWithTag("all_messages_sim_filter_all").assertIsNotSelected()
        composeRule
            .onAllNodesWithTag(PRIVATE_SMS_FILTER_CHIP_CHECK_TAG, useUnmergedTree = true)
            .assertCountEquals(1)
        assertNull(
            "SIM checkmark icon must be decorative with no duplicate contentDescription",
            sim1Node.fetchSemanticsNode().config.getOrElseNullable(SemanticsProperties.ContentDescription) { null },
        )
    }

    @Test
    fun `default sms role banner suppresses hidden inventory details while loading`() {
        composeRule.setContent {
            MySmsTheme {
                DefaultSmsRoleBanner(
                    isDefaultSmsApp = true,
                    inventory =
                        VaultTrashInventory(
                            vaultConversationCount = 1,
                            vaultMessageCount = 3,
                            vaultMmsPhotoCount = 0,
                            isVaultBiometricLocked = true,
                            recycleBinMessageCount = 2,
                            recycleBinMmsCount = 0,
                            recycleBinLeadItemTitle = "Deleted item",
                            hiddenThreads = emptyList(),
                        ),
                    onOpenGuidedOffboarding = {},
                    onRequestDefaultSmsRole = {},
                    isInventoryLoading = true,
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("role_banner_active_offboarding").assertDoesNotExist()
    }

    @Test
    fun `group thread contact resolution uses single batched lookup and caches misses`() {
        val threadId = 99L
        val countingResolver =
            object : ContactsResolver {
                val singleLookedUpAddresses = mutableListOf<String>()
                var batchLookupCalls = 0

                override fun hasReadContactsPermission(): Boolean = true

                override fun lookupByPhoneNumber(address: String): ContactSummary? {
                    singleLookedUpAddresses += address
                    return null
                }

                override fun searchContacts(
                    query: String,
                    limit: Int,
                ): List<ContactSummary> = emptyList()

                override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()

                override fun lookupBatchByPhoneNumbers(addresses: Collection<String>): Map<String, ContactSummary?> {
                    batchLookupCalls++
                    return addresses.associateWith { addr ->
                        if (addr.contains("1111")) {
                            ContactSummary(
                                displayName = "Alice",
                                phoneNumber = addr,
                                photoThumbnailUri = null,
                                lookupKey = "k1",
                            )
                        } else {
                            null
                        }
                    }
                }
            }

        val records =
            listOf(
                ThreadSmsRecord(
                    providerId = 1L,
                    threadId = threadId,
                    address = "+919800001111",
                    body = "Hi group",
                    timestampEpochMs = 1_000L,
                    smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                    subId = 1,
                    isRead = true,
                    isMms = true,
                    participantAddresses = listOf("+919800001111", "+919800002222"),
                ),
                ThreadSmsRecord(
                    providerId = 2L,
                    threadId = threadId,
                    address = "+919800002222",
                    body = "Hello back",
                    timestampEpochMs = 2_000L,
                    smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                    subId = 1,
                    isRead = true,
                    isMms = true,
                    participantAddresses = listOf("+919800001111", "+919800002222"),
                ),
            )

        val vm =
            createViewModel(
                threadRecords = records,
                participants = listOf("+919800001111", "+919800002222"),
                contactsResolver = countingResolver,
            )
        vm.bindConversation(senderAddress = "+919800001111", threadId = threadId)
        composeRule.waitForIdle()

        assertTrue(vm.uiState.value.isGroupMmsThread)
        assertTrue(
            "Expected bounded batched lookups (<=2), got ${countingResolver.batchLookupCalls}",
            countingResolver.batchLookupCalls in 1..2,
        )
        assertFalse(
            "Non-header participant should be resolved via batch lookup, not N+1 single lookup",
            "+919800002222" in countingResolver.singleLookedUpAddresses,
        )
        assertEquals("Alice", vm.uiState.value.senderDisplayNamesByAddress["+919800001111"])
    }

    private fun createViewModel(
        threadRecords: List<ThreadSmsRecord>,
        participants: List<String> = emptyList(),
        contactsResolver: ContactsResolver = EmptyContactsResolver,
    ): LiveConversationViewModel {
        val repo =
            object : TelephonyThreadRepository {
                override suspend fun loadMessagesForThread(
                    threadId: Long,
                    fallbackAddress: String?,
                ): List<ThreadSmsRecord> = threadRecords

                override suspend fun loadThreadParticipants(threadId: Long): List<String> = participants

                override suspend fun resolveThreadId(address: String): Long? = threadRecords.firstOrNull()?.threadId

                override suspend fun markThreadAsRead(
                    threadId: Long,
                    fallbackAddress: String?,
                ): Int = 0

                override fun observeSmsChanges(): Flow<Unit> = emptyFlow()
            }
        return LiveConversationViewModel(
            scopedInboxRepository = scopedRepository,
            telephonyThreadRepository = repo,
            outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
            appMetadataDao = db.appMetadataDao(),
            threadTriageStateDao = db.threadTriageStateDao(),
            reminderDao = db.reminderDao(),
            conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
            contactsResolver = contactsResolver,
            ioDispatcher = Dispatchers.Unconfined,
            draftSaveDebounceMs = 0L,
            appContext = context,
        )
    }

    private fun sampleIncomingRecord(
        threadId: Long,
        sender: String,
        body: String,
    ): ThreadSmsRecord =
        ThreadSmsRecord(
            providerId = 1L,
            threadId = threadId,
            address = sender,
            body = body,
            timestampEpochMs = 1_700_000_000_000L,
            smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
            subId = 1,
            isRead = true,
        )

    private fun samplePassbookRecord(
        id: String,
        sender: String,
        body: String,
        simSlot: Int = 1,
        category: String = "Personal",
    ): PassbookSmsRecord =
        PassbookSmsRecord(
            smsId = id,
            senderAddress = sender,
            body = body,
            timestampEpochMillis = 1_700_000_000_000L,
            simSlot = simSlot,
            category = category,
        )
}
