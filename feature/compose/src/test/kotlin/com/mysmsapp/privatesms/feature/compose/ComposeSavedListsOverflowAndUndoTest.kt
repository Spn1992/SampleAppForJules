package com.mysmsapp.privatesms.feature.compose

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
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
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ComposeSavedListsOverflowAndUndoTest {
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

    private val deniedContactsResolver =
        object : ContactsResolver {
            override fun hasReadContactsPermission(): Boolean = false

            override fun lookupByPhoneNumber(address: String): ContactSummary? = null

            override fun searchContacts(
                query: String,
                limit: Int,
            ): List<ContactSummary> = emptyList()

            override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()

            override fun queryContactLabels(limit: Int): List<ContactLabelGroup> = emptyList()
        }

    private fun buildViewModel(metadataDao: AppMetadataDao): ComposeViewModel {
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
                    MmsCarrierConfig(subscriptionId = subscriptionId, groupMmsEnabled = true)
            }
        return ComposeViewModel(
            savedStateHandle = SavedStateHandle(),
            smsRoleController = FakeSmsRoleController(context.packageName),
            outboundSmsCustodyHandler = custody,
            mmsCarrierConfigResolver = carrierResolver,
            appMetadataDao = metadataDao,
            contactsResolver = deniedContactsResolver,
            ioDispatcher = Dispatchers.Unconfined,
        )
    }

    private fun seedLists(
        dao: InMemoryAppMetadataDao,
        lists: List<SavedRecipientList>,
    ) {
        val storage = ComposeSavedListsStorage(appMetadataDao = dao, ioDispatcher = Dispatchers.Unconfined)
        runBlocking { storage.saveAll(lists) }
    }

    private fun loadPersistedLists(dao: InMemoryAppMetadataDao): List<SavedRecipientList> {
        val storage = ComposeSavedListsStorage(appMetadataDao = dao, ioDispatcher = Dispatchers.Unconfined)
        return runBlocking { storage.loadAll() }
    }

    private fun setComposeContent(viewModel: ComposeViewModel) {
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
                    onUndoDeleteSavedRecipientList = viewModel::onUndoDeleteSavedRecipientList,
                    onConsumeSavedRecipientListSheetFeedback = viewModel::onClearSavedRecipientListSheetFeedback,
                    onConfirmSaveRecipientList = viewModel::onConfirmSaveRecipientList,
                    onDismissSaveListDialog = viewModel::onDismissSaveListDialog,
                )
            }
        }
    }

    private fun sampleList(
        id: String,
        name: String,
        memberCount: Int = 2,
        mode: MultiRecipientSendMode = MultiRecipientSendMode.GROUP_MMS,
    ): SavedRecipientList =
        SavedRecipientList(
            id = id,
            name = name,
            defaultSendMode = mode,
            members =
                (1..memberCount).map { idx ->
                    SavedRecipientListMember(
                        phoneNumber = "+91982010%04d".format(idx + id.hashCode().and(0xFF)),
                        displayName = "$name Member $idx",
                    )
                },
        )

    @Test
    fun savedListRowUsesSingleOverflowButtonAndConditionallyShowsOverwriteAction() {
        val dao = InMemoryAppMetadataDao()
        seedLists(dao, listOf(sampleList(id = "weekend", name = "Weekend Crew", memberCount = 2)))
        val viewModel = buildViewModel(dao)
        setComposeContent(viewModel)

        composeRule.onNodeWithTag(ComposeTestTags.GROUPS_BUTTON).performClick()
        composeRule.onNodeWithTag(ComposeRecipientGroupsTestTags.savedListRow("weekend")).assertIsDisplayed()

        // Inline overwrite, rename, and delete buttons must not be directly on the row before opening menu
        assertEquals(
            0,
            composeRule
                .onAllNodesWithTag(ComposeRecipientGroupsTestTags.savedListOverwriteButton("weekend"))
                .fetchSemanticsNodes()
                .size,
        )
        assertEquals(
            0,
            composeRule
                .onAllNodesWithTag(ComposeRecipientGroupsTestTags.savedListRenameButton("weekend"))
                .fetchSemanticsNodes()
                .size,
        )
        assertEquals(
            0,
            composeRule
                .onAllNodesWithTag(ComposeRecipientGroupsTestTags.savedListDeleteButton("weekend"))
                .fetchSemanticsNodes()
                .size,
        )

        // Single trailing overflow button meets 48dp touch target
        composeRule
            .onNodeWithTag(ComposeRecipientGroupsTestTags.savedListOverflowButton("weekend"))
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        // Without 2+ recipients selected, Rename and Delete appear; Update with current recipients is hidden
        composeRule.onNodeWithTag(ComposeRecipientGroupsTestTags.savedListOverflowMenu("weekend")).assertIsDisplayed()
        composeRule
            .onNodeWithTag(ComposeRecipientGroupsTestTags.savedListRenameButton("weekend"))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(ComposeRecipientGroupsTestTags.savedListDeleteButton("weekend"))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        assertEquals(
            0,
            composeRule
                .onAllNodesWithTag(ComposeRecipientGroupsTestTags.savedListOverwriteButton("weekend"))
                .fetchSemanticsNodes()
                .size,
        )

        // Dismiss sheet, select 2 recipients, reopen sheet, and verify overwrite menu item now appears
        viewModel.onDismissRecipientGroupsSheet()
        viewModel.onRecipientQueryChanged("+919820190001, +919820190002,")
        composeRule.onNodeWithTag(ComposeTestTags.GROUPS_BUTTON).performClick()
        composeRule.onNodeWithTag(ComposeRecipientGroupsTestTags.savedListOverflowButton("weekend")).performClick()
        assertOverwriteMenuSemantics("weekend", "Weekend Crew")
    }

    private fun assertOverwriteMenuSemantics(
        listId: String,
        listName: String,
    ) {
        composeRule
            .onNodeWithTag(ComposeRecipientGroupsTestTags.savedListOverflowMenu(listId))
            .fetchSemanticsNode()
            .assertSubtreeVoiceLabelAndToggleSemantics()
        composeRule
            .onNodeWithTag(ComposeRecipientGroupsTestTags.savedListOverwriteButton(listId))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals("Update with current recipients, saved list $listName")
    }

    @Test
    fun overwriteRequiresConfirmationDialogAndShowsInSheetSnackbarOnConfirm() {
        val dao = InMemoryAppMetadataDao()
        seedLists(dao, listOf(sampleList(id = "weekend", name = "Weekend Crew", memberCount = 2)))
        val viewModel = buildViewModel(dao)
        viewModel.onRecipientQueryChanged("+919820190001, +919820190002, +919820190003,")
        setComposeContent(viewModel)

        composeRule.onNodeWithTag(ComposeTestTags.GROUPS_BUTTON).performClick()
        composeRule.onNodeWithTag(ComposeRecipientGroupsTestTags.savedListOverflowButton("weekend")).performClick()
        composeRule.onNodeWithTag(ComposeRecipientGroupsTestTags.savedListOverwriteButton("weekend")).performClick()

        // Confirmation dialog displays list name, current member count, and replacement count
        composeRule.onNodeWithTag(ComposeRecipientGroupsTestTags.OVERWRITE_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithText("Update saved list?").assertIsDisplayed()
        composeRule
            .onNodeWithText("Replace 2 members in “Weekend Crew” with the 3 members currently selected?")
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(ComposeRecipientGroupsTestTags.OVERWRITE_CONFIRM_BUTTON)
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(ComposeRecipientGroupsTestTags.OVERWRITE_DISMISS_BUTTON)
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        // Canceling leaves persisted storage unchanged
        assertEquals(2, loadPersistedLists(dao).single().memberCount)

        // Reopen menu and confirm overwrite
        composeRule.onNodeWithTag(ComposeRecipientGroupsTestTags.savedListOverflowButton("weekend")).performClick()
        composeRule.onNodeWithTag(ComposeRecipientGroupsTestTags.savedListOverwriteButton("weekend")).performClick()
        composeRule.onNodeWithTag(ComposeRecipientGroupsTestTags.OVERWRITE_CONFIRM_BUTTON).performClick()

        assertEquals(
            3,
            viewModel.uiState.value.savedRecipientLists
                .single()
                .memberCount,
        )
        assertEquals(3, loadPersistedLists(dao).single().memberCount)

        // In-sheet accessible snackbar confirms overwrite
        composeRule.onNodeWithTag(ComposeRecipientGroupsTestTags.SHEET_SNACKBAR_HOST).assertIsDisplayed()
        composeRule
            .onNode(
                hasText("Updated list “Weekend Crew”.") and
                    hasAnyAncestor(hasTestTag(ComposeRecipientGroupsTestTags.SHEET_SNACKBAR_HOST)),
            ).assertIsDisplayed()
    }

    @Test
    fun deleteShowsInSheetUndoSnackbarAndRestoresExactListAndOrder() {
        val dao = InMemoryAppMetadataDao()
        val first = sampleList(id = "alpha", name = "Alpha Team", memberCount = 2)
        val middle = sampleList(id = "weekend", name = "Weekend Crew", memberCount = 3, mode = MultiRecipientSendMode.MASS_SMS)
        val last = sampleList(id = "book", name = "Book Club", memberCount = 2)
        seedLists(dao, listOf(first, middle, last))
        val viewModel = buildViewModel(dao)
        setComposeContent(viewModel)

        composeRule.onNodeWithTag(ComposeTestTags.GROUPS_BUTTON).performClick()
        composeRule
            .onNodeWithTag(ComposeRecipientGroupsTestTags.savedListOverflowButton("weekend"))
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag(ComposeRecipientGroupsTestTags.savedListDeleteButton("weekend")).performClick()

        // Deleted immediately from UI state and persisted storage
        assertEquals(
            listOf("alpha", "book"),
            viewModel.uiState.value.savedRecipientLists
                .map { it.id },
        )
        assertEquals(listOf("alpha", "book"), loadPersistedLists(dao).map { it.id })

        // In-sheet undo snackbar is visible with Undo action meeting 48dp height
        composeRule.onNodeWithTag(ComposeRecipientGroupsTestTags.SHEET_SNACKBAR_HOST).assertIsDisplayed()
        composeRule.onNodeWithText("Deleted list “Weekend Crew”.").assertIsDisplayed()
        composeRule
            .onNodeWithText("Undo")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        // Exact list and original order restored and persisted
        val restoredLists = viewModel.uiState.value.savedRecipientLists
        assertEquals(listOf("alpha", "weekend", "book"), restoredLists.map { it.id })
        assertEquals(middle, restoredLists[1])
        assertEquals(listOf("alpha", "weekend", "book"), loadPersistedLists(dao).map { it.id })
        assertEquals(middle, loadPersistedLists(dao)[1])
    }

    @Test
    fun dismissingSheetDuringUndoSnackbarClearsTransientStateWithoutCorruptingPersistedLists() {
        val dao = InMemoryAppMetadataDao()
        val first = sampleList(id = "alpha", name = "Alpha Team", memberCount = 2)
        val second = sampleList(id = "beta", name = "Beta Team", memberCount = 2)
        seedLists(dao, listOf(first, second))
        val viewModel = buildViewModel(dao)
        setComposeContent(viewModel)

        composeRule.onNodeWithTag(ComposeTestTags.GROUPS_BUTTON).performClick()
        composeRule.onNodeWithTag(ComposeRecipientGroupsTestTags.savedListOverflowButton("alpha")).performClick()
        composeRule.onNodeWithTag(ComposeRecipientGroupsTestTags.savedListDeleteButton("alpha")).performClick()

        composeRule.onNodeWithText("Deleted list “Alpha Team”.").assertIsDisplayed()

        // Dismiss sheet while undo snackbar is visible
        composeRule.onNodeWithText("Close").performClick()

        assertNull(viewModel.uiState.value.savedRecipientListSheetFeedback)
        assertEquals(listOf("beta"), loadPersistedLists(dao).map { it.id })

        // Reopening sheet shows persisted lists cleanly without replaying stale snackbar
        composeRule.onNodeWithTag(ComposeTestTags.GROUPS_BUTTON).performClick()
        composeRule.onNodeWithTag(ComposeRecipientGroupsTestTags.savedListRow("beta")).assertIsDisplayed()
        composeRule.onNodeWithContentDescription("More options for Beta Team").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag(ComposeRecipientGroupsTestTags.savedListRow("alpha")).fetchSemanticsNodes().size)
        assertNull(viewModel.uiState.value.savedRecipientListSheetFeedback)
    }

    @Test
    fun savedListRow_exposesSiblingSelectButtonAndOverflowIconButtonWithoutNestedClickable() {
        val dao = InMemoryAppMetadataDao()
        val list = sampleList(id = "weekend", name = "Weekend Crew", memberCount = 3)
        seedLists(dao, listOf(list))
        val viewModel = buildViewModel(dao)
        setComposeContent(viewModel)

        composeRule.onNodeWithTag(ComposeTestTags.GROUPS_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(ComposeRecipientGroupsTestTags.savedListRow("weekend"))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        composeRule
            .onNodeWithTag(ComposeRecipientGroupsTestTags.savedListOverflowButton("weekend"))
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)

        val mergedSheetRoot =
            generateSequence(
                composeRule
                    .onNodeWithTag(
                        ComposeRecipientGroupsTestTags.savedListRow("weekend"),
                        useUnmergedTree = false,
                    ).fetchSemanticsNode(),
            ) { it.parent }.last()
        val unmergedSheetRoot =
            generateSequence(
                composeRule
                    .onNodeWithTag(
                        ComposeRecipientGroupsTestTags.savedListRow("weekend"),
                        useUnmergedTree = true,
                    ).fetchSemanticsNode(),
            ) { it.parent }.last()
        assertNoNestedClickableNodes(mergedSheetRoot)
        assertNoNestedClickableNodes(unmergedSheetRoot)
    }

    private fun assertNoNestedClickableNodes(root: SemanticsNode) {
        fun SemanticsNode.isInteractive(): Boolean = SemanticsActions.OnClick in config || SemanticsProperties.ToggleableState in config

        fun walk(
            node: SemanticsNode,
            interactiveAncestor: SemanticsNode?,
        ) {
            val currentIsInteractive = node.isInteractive()
            if (currentIsInteractive && interactiveAncestor != null) {
                fail(
                    "Nested interactive semantics node ${node.config} found inside ancestor ${interactiveAncestor.config}",
                )
            }
            val nextAncestor = if (currentIsInteractive) node else interactiveAncestor
            node.children.forEach { child -> walk(child, nextAncestor) }
        }

        walk(root, interactiveAncestor = null)
    }
}
