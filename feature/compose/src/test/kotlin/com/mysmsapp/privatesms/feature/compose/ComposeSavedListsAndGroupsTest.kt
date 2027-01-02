package com.mysmsapp.privatesms.feature.compose

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.designsystem.component.assertSubtreeVoiceLabelAndToggleSemantics
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactLabelGroup
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ComposeSavedListsAndGroupsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private class InMemoryAppMetadataDao : AppMetadataDao {
        private val store = MutableStateFlow<Map<String, AppMetadataEntity>>(emptyMap())

        override fun observeByKey(key: String): Flow<AppMetadataEntity?> = store.map { it[key] }

        override suspend fun getByKey(key: String): AppMetadataEntity? = store.value[key]

        override suspend fun upsert(entity: AppMetadataEntity) {
            store.value = store.value + (entity.metadataKey to entity)
        }

        override suspend fun deleteByKey(key: String) {
            store.value = store.value - key
        }
    }

    private class FakeSmsRoleController(
        override val packageName: String,
    ) : SmsRoleController {
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = true

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent()

        override fun createAppInfoSettingsIntent(): Intent = Intent()
    }

    private class NoOpSmsTransportGateway : SmsTransportGateway {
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

    private val noOpNotifications =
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

    private val noOpSorter =
        object : BackgroundInboxSorter {
            override val sortingState: StateFlow<InboxSortingState> =
                MutableStateFlow(InboxSortingState.UpToDate(0))

            override fun syncAuthorizationState() = Unit

            override fun startInitialSortIfAuthorized() = Unit

            override fun refreshInboxIfAuthorized() = Unit
        }

    private class FakeContactsResolver(
        private val granted: Boolean,
        private val labels: List<ContactLabelGroup> = emptyList(),
    ) : ContactsResolver {
        override fun hasReadContactsPermission(): Boolean = granted

        override fun lookupByPhoneNumber(address: String): ContactSummary? = null

        override fun searchContacts(
            query: String,
            limit: Int,
        ): List<ContactSummary> = emptyList()

        override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()

        override fun queryContactLabels(limit: Int): List<ContactLabelGroup> = if (granted) labels.take(limit) else emptyList()
    }

    private fun buildViewModel(
        metadataDao: AppMetadataDao,
        contactsResolver: ContactsResolver,
        carrierGroupMmsEnabled: Boolean = true,
    ): ComposeViewModel {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val custody =
            OutboundSmsCustodyHandler(
                context = context,
                smsTransportGateway = NoOpSmsTransportGateway(),
                notificationDispatcher = noOpNotifications,
                backgroundInboxSorter = noOpSorter,
            )
        val carrierResolver =
            object : MmsCarrierConfigResolver {
                override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig =
                    MmsCarrierConfig(
                        subscriptionId = subscriptionId,
                        groupMmsEnabled = carrierGroupMmsEnabled,
                    )
            }
        return ComposeViewModel(
            savedStateHandle = SavedStateHandle(),
            smsRoleController = FakeSmsRoleController(context.packageName),
            outboundSmsCustodyHandler = custody,
            mmsCarrierConfigResolver = carrierResolver,
            appMetadataDao = metadataDao,
            contactsResolver = contactsResolver,
            ioDispatcher = Dispatchers.Unconfined,
        )
    }

    @Test
    fun serializerRoundTripsAndHandlesCorruptionAndBoundsSafely() {
        val sample =
            listOf(
                SavedRecipientList(
                    id = "list-1",
                    name = "Family",
                    defaultSendMode = MultiRecipientSendMode.MASS_SMS,
                    members =
                        listOf(
                            SavedRecipientListMember("+91 98201 44510", "Ananya"),
                            SavedRecipientListMember("9820144510", "Duplicate"),
                            SavedRecipientListMember("+91 98112 77320", "Anand"),
                        ),
                    updatedAtEpochMillis = 1_700_000_000_000L,
                ),
            )

        val encoded = ComposeSavedListsStorage.encode(sample)
        val decoded = ComposeSavedListsStorage.decode(encoded)
        assertEquals(1, decoded.size)
        assertEquals("Family", decoded.single().name)
        assertEquals(MultiRecipientSendMode.MASS_SMS, decoded.single().defaultSendMode)
        assertEquals(2, decoded.single().members.size)

        // Corrupted JSON, blank string, and unknown schema version all degrade cleanly to emptyList
        assertTrue(ComposeSavedListsStorage.decode(null).isEmpty())
        assertTrue(ComposeSavedListsStorage.decode("").isEmpty())
        assertTrue(ComposeSavedListsStorage.decode("{not-valid-json").isEmpty())
        assertTrue(ComposeSavedListsStorage.decode("""{"v":99,"lists":[]}""").isEmpty())

        // Enforce 50-list cap and 100-member cap
        val tooManyMembers =
            (1..130).map { idx ->
                SavedRecipientListMember(phoneNumber = "+9198000%05d".format(idx), displayName = "Member $idx")
            }
        val oversizedLists =
            (1..60).map { idx ->
                SavedRecipientList(
                    id = "id-$idx",
                    name = "List $idx",
                    defaultSendMode = MultiRecipientSendMode.GROUP_MMS,
                    members = tooManyMembers,
                )
            }
        val bounded = ComposeSavedListsStorage.decode(ComposeSavedListsStorage.encode(oversizedLists))
        assertEquals(ComposeSavedListsStorage.MAX_SAVED_LISTS, bounded.size)
        assertEquals(ComposeSavedListsStorage.MAX_MEMBERS_PER_LIST, bounded.first().members.size)
    }

    @Test
    fun groupsSheetDisplaysAndroidContactLabelsAndDeduplicatesExpandedRecipients() {
        val dao = InMemoryAppMetadataDao()
        val contacts =
            FakeContactsResolver(
                granted = true,
                labels =
                    listOf(
                        ContactLabelGroup(
                            groupId = 7L,
                            title = "Family",
                            members =
                                listOf(
                                    ContactSummary(displayName = "Ananya Sharma", phoneNumber = "+91 98201 44510"),
                                    ContactSummary(displayName = "Anand Verma", phoneNumber = "+91 98112 77320"),
                                ),
                        ),
                    ),
            )
        val viewModel = buildViewModel(metadataDao = dao, contactsResolver = contacts)
        // Pre-select one overlapping number in different format to verify deduplication
        viewModel.onRecipientQueryChanged("9820144510,")

        composeRule.setContent {
            val state by viewModel.uiState.collectAsState()
            MySmsTheme {
                ComposeScreen(
                    uiState = state,
                    onRecipientsChanged = viewModel::onRecipientsChanged,
                    onRecipientQueryChanged = viewModel::onRecipientQueryChanged,
                    onCommitRecipientQuery = viewModel::onCommitRecipientQuery,
                    onRemoveRecipientChip = viewModel::onRemoveRecipientChip,
                    onBodyChanged = viewModel::onBodyChanged,
                    onSendClick = viewModel::onSendClicked,
                    onBackClick = {},
                    onSelectMultiRecipientSendMode = viewModel::setMultiRecipientSendMode,
                    onOpenRecipientGroupsClick = viewModel::onOpenRecipientGroupsSheet,
                    onDismissRecipientGroupsSheet = viewModel::onDismissRecipientGroupsSheet,
                    onSelectContactLabelGroup = viewModel::onApplyContactLabelGroup,
                    onSelectSavedRecipientList = viewModel::onApplySavedRecipientList,
                    onOpenSaveListDialog = { viewModel.onOpenSaveListDialog() },
                    onRenameSavedRecipientList = { viewModel.onOpenSaveListDialog(it.id) },
                    onOverwriteSavedRecipientList = { viewModel.onOverwriteSavedRecipientList(it.id) },
                    onDeleteSavedRecipientList = { viewModel.onDeleteSavedRecipientList(it.id) },
                    onConfirmSaveRecipientList = viewModel::onConfirmSaveRecipientList,
                    onDismissSaveListDialog = viewModel::onDismissSaveListDialog,
                )
            }
        }

        composeRule.onNodeWithTag(ComposeTestTags.GROUPS_BUTTON).assertIsDisplayed().performClick()
        composeRule.onNodeWithTag(ComposeTestTags.RECIPIENT_GROUPS_SHEET).assertIsDisplayed()
        composeRule
            .onNodeWithTag(ComposeRecipientGroupsTestTags.contactLabelRow(7L))
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .performClick()

        val selected = viewModel.uiState.value.selectedRecipients
        assertEquals(2, selected.size)
        assertEquals("Ananya Sharma", selected[0].displayName)
        assertEquals("+91 98112 77320", selected[1].phoneNumber)
    }

    @Test
    fun savedListsWorkOfflineWhenContactsDeniedAndPersistAcrossRestarts() {
        val dao = InMemoryAppMetadataDao()
        val deniedContacts = FakeContactsResolver(granted = false)
        val firstViewModel = buildViewModel(metadataDao = dao, contactsResolver = deniedContacts)
        firstViewModel.onRecipientQueryChanged("+919820100101, +919820100202,")
        firstViewModel.setMultiRecipientSendMode(MultiRecipientSendMode.MASS_SMS)

        composeRule.setContent {
            val state by firstViewModel.uiState.collectAsState()
            MySmsTheme {
                ComposeScreen(
                    uiState = state,
                    onRecipientsChanged = firstViewModel::onRecipientsChanged,
                    onRecipientQueryChanged = firstViewModel::onRecipientQueryChanged,
                    onCommitRecipientQuery = firstViewModel::onCommitRecipientQuery,
                    onRemoveRecipientChip = firstViewModel::onRemoveRecipientChip,
                    onBodyChanged = firstViewModel::onBodyChanged,
                    onSendClick = firstViewModel::onSendClicked,
                    onBackClick = {},
                    onSelectMultiRecipientSendMode = firstViewModel::setMultiRecipientSendMode,
                    onOpenRecipientGroupsClick = firstViewModel::onOpenRecipientGroupsSheet,
                    onDismissRecipientGroupsSheet = firstViewModel::onDismissRecipientGroupsSheet,
                    onSelectContactLabelGroup = firstViewModel::onApplyContactLabelGroup,
                    onSelectSavedRecipientList = firstViewModel::onApplySavedRecipientList,
                    onOpenSaveListDialog = { firstViewModel.onOpenSaveListDialog() },
                    onRenameSavedRecipientList = { firstViewModel.onOpenSaveListDialog(it.id) },
                    onOverwriteSavedRecipientList = { firstViewModel.onOverwriteSavedRecipientList(it.id) },
                    onDeleteSavedRecipientList = { firstViewModel.onDeleteSavedRecipientList(it.id) },
                    onConfirmSaveRecipientList = firstViewModel::onConfirmSaveRecipientList,
                    onDismissSaveListDialog = firstViewModel::onDismissSaveListDialog,
                )
            }
        }

        // Save current recipients as "Weekend Broadcast"
        assertSaveListButtonSemanticsAndClick()
        composeRule.onNodeWithTag(ComposeTestTags.SAVE_LIST_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(ComposeTestTags.SAVE_LIST_NAME_INPUT).performTextInput("Weekend Broadcast")
        composeRule.onNodeWithTag(ComposeTestTags.SAVE_LIST_CONFIRM_BUTTON).performClick()

        assertEquals(1, firstViewModel.uiState.value.savedRecipientLists.size)
        val savedId =
            firstViewModel.uiState.value.savedRecipientLists
                .single()
                .id

        // Open Groups sheet while READ_CONTACTS is denied: system labels degrade cleanly, saved list is visible
        composeRule.onNodeWithTag(ComposeTestTags.GROUPS_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(ComposeTestTags.GROUPS_SHEET_CONTACTS_PERMISSION_ROW).assertIsDisplayed()
        composeRule.onNodeWithTag(ComposeRecipientGroupsTestTags.savedListRow(savedId)).assertIsDisplayed()
        composeRule.onNodeWithText("Weekend Broadcast").assertIsDisplayed()

        // Simulate app restart with a fresh ViewModel reading from the same encrypted AppMetadataDao
        val restartedViewModel = buildViewModel(metadataDao = dao, contactsResolver = deniedContacts)
        assertEquals(1, restartedViewModel.uiState.value.savedRecipientLists.size)
        val reloaded =
            restartedViewModel.uiState.value.savedRecipientLists
                .single()
        assertEquals("Weekend Broadcast", reloaded.name)
        assertEquals(MultiRecipientSendMode.MASS_SMS, reloaded.defaultSendMode)

        // Apply reloaded list and verify recipients + send mode restoration
        restartedViewModel.onApplySavedRecipientList(reloaded)
        assertEquals(2, restartedViewModel.uiState.value.selectedRecipients.size)
        assertEquals(MultiRecipientSendMode.MASS_SMS, restartedViewModel.uiState.value.effectiveMultiRecipientSendMode)

        assertRenameOverwriteAndDelete(restartedViewModel, reloaded.id)
    }

    private fun assertRenameOverwriteAndDelete(
        viewModel: ComposeViewModel,
        listId: String,
    ) {
        viewModel.onOpenSaveListDialog(targetListId = listId)
        viewModel.onConfirmSaveRecipientList("Updated Broadcast")
        assertEquals(
            "Updated Broadcast",
            viewModel.uiState.value.savedRecipientLists
                .single()
                .name,
        )

        viewModel.onRecipientQueryChanged("+919820100303,")
        viewModel.onOverwriteSavedRecipientList(listId)
        assertEquals(
            3,
            viewModel.uiState.value.savedRecipientLists
                .single()
                .memberCount,
        )

        viewModel.onDeleteSavedRecipientList(listId)
        assertTrue(
            viewModel.uiState.value.savedRecipientLists
                .isEmpty(),
        )
    }

    @Test
    fun applyingSavedListRespectsCarrierGroupMmsDisabledAndMmsSubjectConstraints() {
        val dao = InMemoryAppMetadataDao()
        val contacts = FakeContactsResolver(granted = false)

        // Carrier Group MMS disabled: applying a GROUP_MMS saved list degrades to MASS_SMS
        val carrierDisabledVm =
            buildViewModel(
                metadataDao = dao,
                contactsResolver = contacts,
                carrierGroupMmsEnabled = false,
            )
        val groupMmsList =
            SavedRecipientList(
                id = "grp-1",
                name = "Project Team",
                defaultSendMode = MultiRecipientSendMode.GROUP_MMS,
                members =
                    listOf(
                        SavedRecipientListMember("+919820100101", "Aarav"),
                        SavedRecipientListMember("+919820100202", "Meera"),
                    ),
            )
        carrierDisabledVm.onApplySavedRecipientList(groupMmsList)
        assertFalse(carrierDisabledVm.uiState.value.isCarrierGroupMmsEnabled)
        assertEquals(
            MultiRecipientSendMode.MASS_SMS,
            carrierDisabledVm.uiState.value.effectiveMultiRecipientSendMode,
        )

        // MMS subject present: applying a MASS_SMS saved list still respects subject -> GROUP_MMS constraint
        val subjectVm =
            buildViewModel(
                metadataDao = dao,
                contactsResolver = contacts,
                carrierGroupMmsEnabled = true,
            )
        subjectVm.onSubjectChanged("Quarterly update")
        val massSmsList = groupMmsList.copy(id = "mass-1", defaultSendMode = MultiRecipientSendMode.MASS_SMS)
        subjectVm.onApplySavedRecipientList(massSmsList)
        assertTrue(subjectVm.uiState.value.hasSubject)
        assertEquals(
            MultiRecipientSendMode.GROUP_MMS,
            subjectVm.uiState.value.effectiveMultiRecipientSendMode,
        )
    }

    private fun assertSaveListButtonSemanticsAndClick() {
        composeRule
            .onNodeWithTag(ComposeTestTags.MULTI_RECIPIENT_MODE_ROW)
            .fetchSemanticsNode()
            .assertSubtreeVoiceLabelAndToggleSemantics()
        composeRule
            .onNodeWithTag(ComposeTestTags.SAVE_LIST_BUTTON)
            .performScrollTo()
            .assertIsDisplayed()
            .assertContentDescriptionEquals("Save list, current recipients for reuse")
            .performClick()
    }
}
