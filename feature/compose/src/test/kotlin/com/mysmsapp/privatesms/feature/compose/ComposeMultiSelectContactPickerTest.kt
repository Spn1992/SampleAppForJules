@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.compose

import android.app.Activity
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Looper
import android.provider.ContactsContract
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.designsystem.component.QuickReplyManagerTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class ComposeMultiSelectContactPickerTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun groupAndFilterContacts_handlesMultiNumberDisambiguationAndNormalizedPhoneSearch() {
        val raw =
            listOf(
                ContactSummary("Zoya Khan", "+91 98201 00001", lookupKey = "k-zoya"),
                ContactSummary("Aarav Sharma", "+91 98201 11111", phoneTypeLabel = "Mobile", lookupKey = "k-aarav"),
                ContactSummary("Aarav Sharma", "9820111111", phoneTypeLabel = "Mobile", lookupKey = "k-aarav"),
                ContactSummary("Aarav Sharma", "+91 98201 22222", phoneTypeLabel = "Work", lookupKey = "k-aarav"),
            )

        val groups = MultiSelectContactPickerHelpers.groupContacts(raw)
        assertEquals(2, groups.size)
        assertEquals("Aarav Sharma", groups[0].displayName)
        assertTrue(groups[0].hasMultipleNumbers)
        assertEquals(listOf("+91 98201 11111", "+91 98201 22222"), groups[0].phoneEntries.map { it.phoneNumber })
        assertEquals("Zoya Khan", groups[1].displayName)
        assertFalse(groups[1].hasMultipleNumbers)

        val byName = MultiSelectContactPickerHelpers.filterContactGroups(groups, "aarav")
        assertEquals(1, byName.size)
        assertEquals(2, byName[0].phoneEntries.size)

        val byNormalizedDigits = MultiSelectContactPickerHelpers.filterContactGroups(groups, "9820122222")
        assertEquals(1, byNormalizedDigits.size)
        assertEquals(listOf("+91 98201 22222"), byNormalizedDigits[0].phoneEntries.map { it.phoneNumber })
    }

    @Test
    fun mergeSelectedChips_deduplicatesAndEnrichesMetadata() {
        val merged =
            ComposeRecipientChipHelpers.mergeSelectedChips(
                listOf(
                    SelectedRecipientChip(phoneNumber = "+91 98201 11111", displayName = null),
                    SelectedRecipientChip(phoneNumber = "9820111111", displayName = "Aarav Sharma"),
                    SelectedRecipientChip(phoneNumber = "+91 98201 22222", displayName = "Meera Nair"),
                ),
            )

        assertEquals(2, merged.size)
        assertEquals("Aarav Sharma", merged[0].displayName)
        assertEquals("+91 98201 11111", merged[0].phoneNumber)
        assertEquals("Meera Nair", merged[1].displayName)
    }

    @Test
    fun pickContactButton_withPermissionGranted_opensMultiSelectSheetAndCommitsBatch() {
        val contacts =
            listOf(
                ContactSummary("Aarav Sharma", "+91 98201 10001", phoneTypeLabel = "Mobile", lookupKey = "k-aarav"),
                ContactSummary("Bhavna Rao", "+91 98201 10002", phoneTypeLabel = "Mobile", lookupKey = "k-bhavna"),
                ContactSummary("Chirag Patel", "+91 98201 10003", phoneTypeLabel = "Work", lookupKey = "k-chirag"),
            )
        val viewModel = createViewModel(granted = true, contacts = contacts)
        setContactPickerScreenContent(viewModel)
        composeRule.onNodeWithTag(ComposeTestTags.PICK_CONTACT_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ComposeTestTags.CONTACT_PICKER_SHEET).assertIsDisplayed()
        composeRule
            .onNodeWithTag(ComposeTestTags.CONTACT_PICKER_SELECTED_COUNT)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assertTextContains("0 selected")
        composeRule.onNodeWithTag(ComposeTestTags.CONTACT_PICKER_ADD_BUTTON).assertIsNotEnabled()

        // Check two contacts and verify checkbox semantics + 48dp touch target + live count
        composeRule
            .onNodeWithTag(ComposeTestTags.contactPickerRow("k-aarav"))
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assertIsOff()
            .performClick()
        composeRule.onNodeWithTag(ComposeTestTags.contactPickerRow("k-aarav")).assertIsOn()

        // Filter in real time by name and select a second contact
        composeRule.onNodeWithTag(ComposeTestTags.CONTACT_PICKER_SEARCH_INPUT).performTextInput("Chirag")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ComposeTestTags.contactPickerRow("k-chirag")).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ComposeTestTags.CONTACT_PICKER_SELECTED_COUNT).assertTextContains("2 selected")
        composeRule
            .onNodeWithTag(ComposeTestTags.CONTACT_PICKER_ADD_BUTTON)
            .assertIsEnabled()
            .assertTextContains("Add (2)")
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ComposeTestTags.CONTACT_PICKER_SHEET).assertDoesNotExist()
        assertEquals(
            listOf("+91 98201 10001", "+91 98201 10003"),
            viewModel.uiState.value.selectedRecipients
                .map { it.phoneNumber },
        )
    }

    @Test
    fun multiNumberContact_expandsInlineAndPreChecksExistingRecipientsForAddAndRemove() {
        val contacts =
            listOf(
                ContactSummary("Aarav Sharma", "+91 98201 10001", phoneTypeLabel = "Mobile", lookupKey = "k-aarav"),
                ContactSummary("Meera Nair", "+91 98112 77320", phoneTypeLabel = "Mobile", lookupKey = "k-meera"),
                ContactSummary("Meera Nair", "+91 98112 99000", phoneTypeLabel = "Work", lookupKey = "k-meera"),
            )
        val viewModel = createViewModel(granted = true, contacts = contacts)
        viewModel.onSelectContactSuggestion(contacts[0])

        composeRule.setContent {
            val state by viewModel.uiState.collectAsState()
            MySmsTheme {
                ComposeScreen(
                    uiState = state,
                    onRecipientsChanged = viewModel::onRecipientsChanged,
                    onBodyChanged = viewModel::onBodyChanged,
                    onSendClick = viewModel::onSendClicked,
                    onBackClick = {},
                    onPickContactClick = viewModel::onOpenContactPickerSheet,
                    onDismissContactPickerSheet = viewModel::onDismissContactPickerSheet,
                    onContactPickerSearchQueryChanged = viewModel::onContactPickerSearchQueryChanged,
                    onToggleContactPickerSelection = viewModel::onToggleContactPickerSelection,
                    onToggleContactPickerGroupExpanded = viewModel::onToggleContactPickerGroupExpanded,
                    onConfirmMultiSelectContacts = viewModel::onApplyMultiSelectContacts,
                )
            }
        }

        composeRule.onNodeWithTag(ComposeTestTags.PICK_CONTACT_BUTTON).performClick()
        composeRule.waitForIdle()

        // Existing recipient Aarav is pre-checked
        composeRule
            .onNodeWithTag(ComposeTestTags.contactPickerRow("k-aarav"))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
        composeRule.onNodeWithTag(ComposeTestTags.CONTACT_PICKER_ADD_BUTTON).assertTextContains("Add (1)")

        // Expand multi-number contact Meera and select only her Work number
        composeRule.onNodeWithTag(ComposeTestTags.contactPickerRow("k-meera")).performClick()
        composeRule.waitForIdle()

        val workNumberTag =
            ComposeTestTags.contactPickerNumberRow(ComposeRecipientChipHelpers.normalizeKey("+91 98112 99000"))
        composeRule.onNodeWithTag(workNumberTag).assertHeightIsAtLeast(48.dp).performClick()
        composeRule.waitForIdle()

        // Uncheck Aarav to verify deduplicated add + remove in one batch
        composeRule.onNodeWithTag(ComposeTestTags.contactPickerRow("k-aarav")).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ComposeTestTags.CONTACT_PICKER_ADD_BUTTON).assertTextContains("Add (1)").performClick()
        composeRule.waitForIdle()

        assertEquals(
            listOf("+91 98112 99000"),
            viewModel.uiState.value.selectedRecipients
                .map { it.phoneNumber },
        )
    }

    @Test
    fun permissionDenied_showsRationaleWithSystemPickerFallbackButton() {
        var systemPickerLaunched = false
        val viewModel = createViewModel(granted = false, contacts = emptyList())

        composeRule.setContent {
            val state by viewModel.uiState.collectAsState()
            MySmsTheme {
                ComposeScreen(
                    uiState = state,
                    onRecipientsChanged = viewModel::onRecipientsChanged,
                    onBodyChanged = viewModel::onBodyChanged,
                    onSendClick = viewModel::onSendClicked,
                    onBackClick = {},
                    onPickContactClick = viewModel::onRequestContactsPermissionRationale,
                    onDismissContactsPermissionRationale = viewModel::dismissContactsPermissionRationale,
                    onUseSystemContactPickerFallback = {
                        viewModel.dismissContactsPermissionRationale()
                        systemPickerLaunched = true
                    },
                )
            }
        }

        composeRule.onNodeWithTag(ComposeTestTags.PICK_CONTACT_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ComposeTestTags.CONTACTS_PERMISSION_DIALOG).assertIsDisplayed()
        composeRule
            .onNodeWithTag(ComposeTestTags.CONTACTS_RATIONALE_SYSTEM_PICKER_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertTrue(systemPickerLaunched)
        composeRule.onNodeWithTag(ComposeTestTags.CONTACTS_PERMISSION_DIALOG).assertDoesNotExist()
    }

    @Test
    fun composeRoute_openSystemContactsButton_withPermissionGranted_opensMultiSelectSheet() {
        val contacts =
            listOf(
                ContactSummary("Aarav Sharma", "+91 98201 10001", phoneTypeLabel = "Mobile", lookupKey = "k-aarav"),
                ContactSummary("Bhavna Rao", "+91 98201 10002", phoneTypeLabel = "Mobile", lookupKey = "k-bhavna"),
            )
        val viewModel = createViewModel(granted = true, contacts = contacts)

        composeRule.setContent {
            MySmsTheme {
                ComposeRoute(
                    viewModel = viewModel,
                    onBackClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ComposeTestTags.RECIPIENTS_INPUT).performTextInput("Aarav")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(COMPOSE_CONTACT_PICKER_SEARCH_DEBOUNCE_MS + 50L))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ComposeTestTags.OPEN_SYSTEM_CONTACTS_BUTTON).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ComposeTestTags.CONTACT_PICKER_SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag(ComposeTestTags.contactPickerRow("k-bhavna")).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ComposeTestTags.CONTACT_PICKER_ADD_BUTTON).assertTextContains("Add (1)").performClick()
        composeRule.waitForIdle()

        assertEquals(
            listOf("+91 98201 10002"),
            viewModel.uiState.value.selectedRecipients
                .map { it.phoneNumber },
        )
    }

    @Test
    fun composeRoute_permissionDenied_systemPickerLaunchesPhoneContentTypeAndInsertsRecipient() {
        val pickedPhoneUri = Uri.withAppendedPath(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, "501")
        val viewModel =
            createViewModel(
                granted = false,
                contacts = emptyList(),
                pickedUriResolver = { uri ->
                    if (uri == pickedPhoneUri) {
                        listOf(ContactSummary("Meera Nair", "+91 98112 77320", phoneTypeLabel = "Mobile", lookupKey = "k-meera"))
                    } else {
                        emptyList()
                    }
                },
            )
        var launchedIntent: Intent? = null
        var pendingRequestCode: Int? = null
        val registry =
            object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int,
                    contract: ActivityResultContract<I, O>,
                    input: I,
                    options: ActivityOptionsCompat?,
                ) {
                    launchedIntent = contract.createIntent(ApplicationProvider.getApplicationContext(), input)
                    pendingRequestCode = requestCode
                }
            }
        val registryOwner =
            object : ActivityResultRegistryOwner {
                override val activityResultRegistry: ActivityResultRegistry = registry
            }

        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner) {
                MySmsTheme {
                    ComposeRoute(viewModel = viewModel, onBackClick = {})
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ComposeTestTags.PICK_CONTACT_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ComposeTestTags.CONTACTS_RATIONALE_SYSTEM_PICKER_BUTTON).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(Intent.ACTION_PICK, launchedIntent?.action)
        assertEquals(ContactsContract.CommonDataKinds.Phone.CONTENT_TYPE, launchedIntent?.type)
        composeRule.onNodeWithTag(ComposeTestTags.CONTACTS_PERMISSION_DIALOG).assertDoesNotExist()

        val parsedUri = PickPhoneDataUriContract().parseResult(Activity.RESULT_OK, Intent().setData(pickedPhoneUri))
        assertEquals(pickedPhoneUri, parsedUri)
        registry.dispatchResult(requireNotNull(pendingRequestCode), parsedUri)
        composeRule.waitForIdle()

        assertEquals(
            listOf("+91 98112 77320"),
            viewModel.uiState.value.selectedRecipients
                .map { it.phoneNumber },
        )
        assertEquals(
            listOf("Meera Nair"),
            viewModel.uiState.value.selectedRecipients
                .map { it.displayName },
        )
        assertNull(viewModel.uiState.value.statusText)
    }

    @Test
    fun composeRoute_systemPickerFallback_cancelAndActivityNotFound_failSafely() {
        val viewModel = createViewModel(granted = false, contacts = emptyList())
        var throwActivityNotFound = false
        var pendingRequestCode: Int? = null
        val registry =
            object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int,
                    contract: ActivityResultContract<I, O>,
                    input: I,
                    options: ActivityOptionsCompat?,
                ) {
                    if (throwActivityNotFound) {
                        throw ActivityNotFoundException("No contacts picker installed")
                    }
                    pendingRequestCode = requestCode
                }
            }
        val registryOwner =
            object : ActivityResultRegistryOwner {
                override val activityResultRegistry: ActivityResultRegistry = registry
            }

        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner) {
                MySmsTheme {
                    ComposeRoute(viewModel = viewModel, onBackClick = {})
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ComposeTestTags.PICK_CONTACT_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ComposeTestTags.CONTACTS_RATIONALE_SYSTEM_PICKER_BUTTON).performClick()
        composeRule.waitForIdle()
        val cancelledUri =
            PickPhoneDataUriContract().parseResult(
                Activity.RESULT_CANCELED,
                Intent().setData(Uri.parse("content://ignored")),
            )
        assertNull(cancelledUri)
        registry.dispatchResult(requireNotNull(pendingRequestCode), cancelledUri)
        composeRule.waitForIdle()
        assertTrue(
            viewModel.uiState.value.selectedRecipients
                .isEmpty(),
        )
        assertNull(viewModel.uiState.value.statusText)

        throwActivityNotFound = true
        composeRule.onNodeWithTag(ComposeTestTags.PICK_CONTACT_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ComposeTestTags.CONTACTS_RATIONALE_SYSTEM_PICKER_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ComposeTestTags.CONTACTS_PERMISSION_DIALOG).assertDoesNotExist()
        assertTrue(
            viewModel.uiState.value.selectedRecipients
                .isEmpty(),
        )
        assertNull(viewModel.uiState.value.statusText)
    }

    @Test
    fun composeRoute_midSessionPermissionRevocation_keepsSystemPickerFallbackVisible() {
        var permissionGranted = true
        val viewModel =
            createViewModel(
                granted = true,
                contacts = emptyList(),
                hasReadContactsPermissionProvider = { permissionGranted },
            )
        var launchedIntent: Intent? = null
        val registry =
            object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int,
                    contract: ActivityResultContract<I, O>,
                    input: I,
                    options: ActivityOptionsCompat?,
                ) {
                    launchedIntent = contract.createIntent(ApplicationProvider.getApplicationContext(), input)
                }
            }
        val registryOwner =
            object : ActivityResultRegistryOwner {
                override val activityResultRegistry: ActivityResultRegistry = registry
            }

        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner) {
                MySmsTheme {
                    ComposeRoute(viewModel = viewModel, onBackClick = {})
                }
            }
        }
        composeRule.waitForIdle()
        assertTrue(viewModel.uiState.value.hasReadContactsPermission)

        // Revoke READ_CONTACTS mid-session while uiState still reflects the stale granted flag
        permissionGranted = false
        composeRule.onNodeWithTag(ComposeTestTags.PICK_CONTACT_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ComposeTestTags.CONTACTS_PERMISSION_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(ComposeTestTags.CONTACTS_RATIONALE_SYSTEM_PICKER_BUTTON).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(Intent.ACTION_PICK, launchedIntent?.action)
        assertEquals(ContactsContract.CommonDataKinds.Phone.CONTENT_TYPE, launchedIntent?.type)
    }

    @Test
    fun reopenContactPicker_withoutContactsChange_skipsReload_andReloadsOnContactsChange() {
        var backingContacts =
            listOf(
                ContactSummary("Aarav Sharma", "+91 98201 10001", phoneTypeLabel = "Mobile", lookupKey = "k-aarav"),
                ContactSummary("Bhavna Rao", "+91 98201 10002", phoneTypeLabel = "Mobile", lookupKey = "k-bhavna"),
            )
        val contactsChangeFlow = MutableStateFlow(0L)
        var listAllContactsCalls = 0
        val viewModel =
            createViewModel(
                granted = true,
                contacts = backingContacts,
                contactsProvider = { backingContacts },
                contactsChangeFlow = contactsChangeFlow.asStateFlow(),
                onListAllContacts = { listAllContactsCalls++ },
            )

        viewModel.onOpenContactPickerSheet()
        composeRule.waitForIdle()
        assertEquals(1, listAllContactsCalls)
        assertFalse(viewModel.uiState.value.isLoadingAllContacts)
        assertEquals(2, viewModel.uiState.value.filteredContactPickerGroups.size)

        viewModel.onDismissContactPickerSheet()
        viewModel.onOpenContactPickerSheet()
        composeRule.waitForIdle()

        assertEquals(1, listAllContactsCalls)
        assertFalse(viewModel.uiState.value.isLoadingAllContacts)
        assertEquals(2, viewModel.uiState.value.filteredContactPickerGroups.size)

        viewModel.onDismissContactPickerSheet()
        backingContacts =
            backingContacts +
            ContactSummary("Chirag Patel", "+91 98201 10003", phoneTypeLabel = "Work", lookupKey = "k-chirag")
        contactsChangeFlow.value = 1L
        composeRule.waitForIdle()

        viewModel.onOpenContactPickerSheet()
        composeRule.waitForIdle()
        assertEquals(2, listAllContactsCalls)
        assertEquals(3, viewModel.uiState.value.filteredContactPickerGroups.size)
    }

    @Test
    fun contactPickerSearch_debouncesBackgroundFilteringAndRestoresAllGroupsOnClear() {
        val contacts =
            listOf(
                ContactSummary("Aarav Sharma", "+91 98201 10001", phoneTypeLabel = "Mobile", lookupKey = "k-aarav"),
                ContactSummary("Bhavna Rao", "+91 98201 10002", phoneTypeLabel = "Mobile", lookupKey = "k-bhavna"),
                ContactSummary("Chirag Patel", "+91 98201 10003", phoneTypeLabel = "Work", lookupKey = "k-chirag"),
            )
        val viewModel =
            createViewModel(
                granted = true,
                contacts = contacts,
                contactPickerSearchDebounceMs = 120L,
            )

        viewModel.onOpenContactPickerSheet()
        composeRule.waitForIdle()
        assertEquals(3, viewModel.uiState.value.filteredContactPickerGroups.size)

        viewModel.onContactPickerSearchQueryChanged("Bhavna")
        viewModel.onContactPickerSearchQueryChanged("Chirag")
        assertEquals("Chirag", viewModel.uiState.value.contactPickerSearchQuery)
        assertEquals(3, viewModel.uiState.value.filteredContactPickerGroups.size)

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(150L))
        composeRule.waitForIdle()

        assertEquals(
            listOf("Chirag Patel"),
            viewModel.uiState.value.filteredContactPickerGroups
                .map { it.displayName },
        )

        viewModel.onContactPickerSearchQueryChanged("")
        assertEquals(3, viewModel.uiState.value.filteredContactPickerGroups.size)
    }

    @Test
    fun benchmark_5000Contacts_preIndexedFilteringMatchesBaselineAndRepeatOpenSkipsReload() {
        val largeContacts = buildLargeContactsFixture(count = 5_000)
        var listAllCalls = 0
        val viewModel =
            createViewModel(
                granted = true,
                contacts = largeContacts,
                onListAllContacts = { listAllCalls++ },
                contactPickerSearchDebounceMs = 0L,
            )

        val firstOpenNs =
            measureDurationNs {
                viewModel.onOpenContactPickerSheet()
                composeRule.waitForIdle()
            }
        assertEquals(1, listAllCalls)
        assertEquals(2_500, viewModel.uiState.value.filteredContactPickerGroups.size)

        viewModel.onDismissContactPickerSheet()
        val repeatOpenNs =
            measureDurationNs {
                viewModel.onOpenContactPickerSheet()
                composeRule.waitForIdle()
            }
        assertEquals(1, listAllCalls)
        assertTrue(
            "Expected repeat open ($repeatOpenNs ns) to avoid reload overhead compared to first open ($firstOpenNs ns)",
            repeatOpenNs <= firstOpenNs,
        )

        val groups = viewModel.uiState.value.filteredContactPickerGroups
        assertFilterParityWithBaseline(groups, listOf("Contact 2499", "9821004999", "004998", "9821000"))

        repeat(5) {
            MultiSelectContactPickerHelpers.filterContactGroups(groups, "9821004999")
            filterContactGroupsBaseline(groups, "9821004999")
        }
        val baselineNs = measureDurationNs { repeat(30) { filterContactGroupsBaseline(groups, "9821004999") } }
        val indexedNs =
            measureDurationNs {
                repeat(30) { MultiSelectContactPickerHelpers.filterContactGroups(groups, "9821004999") }
            }
        assertTrue(
            "Expected pre-indexed filtering ($indexedNs ns) to be faster than baseline ($baselineNs ns)",
            indexedNs < baselineNs,
        )
    }

    private fun setContactPickerScreenContent(viewModel: ComposeViewModel) {
        composeRule.setContent {
            val state by viewModel.uiState.collectAsState()
            MySmsTheme {
                ComposeScreen(
                    uiState = state,
                    onRecipientsChanged = viewModel::onRecipientsChanged,
                    onBodyChanged = viewModel::onBodyChanged,
                    onSendClick = viewModel::onSendClicked,
                    onBackClick = {},
                    onPickContactClick = viewModel::onOpenContactPickerSheet,
                    onOpenSystemContactsClick = viewModel::onOpenContactPickerSheet,
                    onDismissContactPickerSheet = viewModel::onDismissContactPickerSheet,
                    onContactPickerSearchQueryChanged = viewModel::onContactPickerSearchQueryChanged,
                    onToggleContactPickerSelection = viewModel::onToggleContactPickerSelection,
                    onToggleContactPickerGroupExpanded = viewModel::onToggleContactPickerGroupExpanded,
                    onConfirmMultiSelectContacts = viewModel::onApplyMultiSelectContacts,
                )
            }
        }
    }

    private fun buildLargeContactsFixture(count: Int): List<ContactSummary> =
        List(count) { index ->
            val groupIndex = index / 2
            val suffix = (1_000_000 + index).toString().takeLast(7)
            ContactSummary(
                displayName = "Contact $groupIndex",
                phoneNumber = "+91 982$suffix",
                phoneTypeLabel = if (index % 2 == 0) "Mobile" else "Work",
                lookupKey = "k-$groupIndex",
            )
        }

    private inline fun measureDurationNs(block: () -> Unit): Long {
        val start = System.nanoTime()
        block()
        return System.nanoTime() - start
    }

    private fun assertFilterParityWithBaseline(
        groups: List<MultiSelectContactGroup>,
        queries: List<String>,
    ) {
        for (query in queries) {
            val preIndexed = MultiSelectContactPickerHelpers.filterContactGroups(groups, query)
            val baseline = filterContactGroupsBaseline(groups, query)
            assertEquals(baseline.map { it.id }, preIndexed.map { it.id })
            assertEquals(
                baseline.map { g -> g.phoneEntries.map { it.phoneNumber } },
                preIndexed.map { g -> g.phoneEntries.map { it.phoneNumber } },
            )
        }
    }

    private fun filterContactGroupsBaseline(
        groups: List<MultiSelectContactGroup>,
        query: String,
    ): List<MultiSelectContactGroup> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return groups
        val queryDigits = trimmed.filter { it.isDigit() }
        val normalizedQueryKey =
            if (queryDigits.length >= 7) ComposeRecipientChipHelpers.normalizeKey(queryDigits) else ""
        val filtered = ArrayList<MultiSelectContactGroup>(groups.size)
        for (group in groups) {
            if (group.displayName.contains(trimmed, ignoreCase = true)) {
                filtered += group
                continue
            }
            val matching =
                group.phoneEntries.filter { entry ->
                    entry.phoneNumber.contains(trimmed, ignoreCase = true) ||
                        (
                            queryDigits.isNotEmpty() &&
                                (
                                    entry.phoneNumber.filter { it.isDigit() }.contains(queryDigits) ||
                                        (
                                            normalizedQueryKey.isNotEmpty() &&
                                                ComposeRecipientChipHelpers.normalizeKey(entry.phoneNumber) == normalizedQueryKey
                                        )
                                )
                        )
                }
            if (matching.isNotEmpty()) {
                filtered += group.copy(phoneEntries = matching)
            }
        }
        return filtered
    }

    @Suppress("LongParameterList")
    private fun createViewModel(
        granted: Boolean,
        contacts: List<ContactSummary>,
        hasReadContactsPermissionProvider: () -> Boolean = { granted },
        pickedUriResolver: (Uri) -> List<ContactSummary> = { emptyList() },
        contactsProvider: () -> List<ContactSummary> = { contacts },
        contactsChangeFlow: Flow<Long> = MutableStateFlow(0L).asStateFlow(),
        onListAllContacts: () -> Unit = {},
        contactPickerSearchDebounceMs: Long = 0L,
    ): ComposeViewModel =
        createContactPickerTestViewModel(
            granted = granted,
            contacts = contacts,
            hasReadContactsPermissionProvider = hasReadContactsPermissionProvider,
            pickedUriResolver = pickedUriResolver,
            contactsProvider = contactsProvider,
            contactsChangeFlow = contactsChangeFlow,
            onListAllContacts = onListAllContacts,
            contactPickerSearchDebounceMs = contactPickerSearchDebounceMs,
        )
}

@Suppress("LongParameterList")
private fun createContactPickerTestViewModel(
    granted: Boolean,
    contacts: List<ContactSummary>,
    hasReadContactsPermissionProvider: () -> Boolean = { granted },
    pickedUriResolver: (Uri) -> List<ContactSummary> = { emptyList() },
    contactsProvider: () -> List<ContactSummary> = { contacts },
    contactsChangeFlow: Flow<Long> = MutableStateFlow(0L).asStateFlow(),
    onListAllContacts: () -> Unit = {},
    contactPickerSearchDebounceMs: Long = 0L,
    savedStateHandle: SavedStateHandle = SavedStateHandle(),
    scheduledMessageLedgerDao: com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao? = null,
): ComposeViewModel {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val custody =
        OutboundSmsCustodyHandler(
            context = context,
            smsTransportGateway =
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
                },
            notificationDispatcher =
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
                },
            backgroundInboxSorter =
                object : BackgroundInboxSorter {
                    override val sortingState: StateFlow<InboxSortingState> =
                        MutableStateFlow(InboxSortingState.UpToDate(0))

                    override fun syncAuthorizationState() = Unit

                    override fun startInitialSortIfAuthorized() = Unit

                    override fun refreshInboxIfAuthorized() = Unit
                },
        )
    val resolver =
        object : ContactsResolver {
            override val contactsChangeFlow: Flow<Long> = contactsChangeFlow

            override fun hasReadContactsPermission(): Boolean = hasReadContactsPermissionProvider()

            override fun lookupByPhoneNumber(address: String): ContactSummary? = null

            override fun searchContacts(
                query: String,
                limit: Int,
            ): List<ContactSummary> = if (hasReadContactsPermission()) contactsProvider().take(limit) else emptyList()

            override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = pickedUriResolver(contactUri)

            override fun listAllContacts(limit: Int): List<ContactSummary> {
                onListAllContacts()
                return if (hasReadContactsPermission()) contactsProvider().take(limit) else emptyList()
            }
        }
    return ComposeViewModel(
        savedStateHandle = savedStateHandle,
        smsRoleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = 34

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            },
        outboundSmsCustodyHandler = custody,
        contactsResolver = resolver,
        scheduledMessageLedgerDao = scheduledMessageLedgerDao,
        ioDispatcher = Dispatchers.Unconfined,
        contactPickerSearchDebounceMs = contactPickerSearchDebounceMs,
    )
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class ComposeContactPickerPersistenceAndClearAllTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun viewModelContactPickerDraftState_initializesTogglesAppliesAndResetsOnDismiss() {
        val aarav = ContactSummary("Aarav Sharma", "+91 98201 10001", phoneTypeLabel = "Mobile", lookupKey = "k-aarav")
        val meeraMobile = ContactSummary("Meera Nair", "+91 98112 77320", phoneTypeLabel = "Mobile", lookupKey = "k-meera")
        val meeraWork = ContactSummary("Meera Nair", "+91 98112 99000", phoneTypeLabel = "Work", lookupKey = "k-meera")
        val viewModel = createContactPickerTestViewModel(granted = true, contacts = listOf(aarav, meeraMobile, meeraWork))
        viewModel.onSelectContactSuggestion(meeraMobile)

        viewModel.onOpenContactPickerSheet()
        composeRule.waitForIdle()
        val meeraMobileKey = ComposeRecipientChipHelpers.normalizeKey(meeraMobile.phoneNumber)
        val aaravKey = ComposeRecipientChipHelpers.normalizeKey(aarav.phoneNumber)
        assertEquals(setOf(meeraMobileKey), viewModel.uiState.value.contactPickerDraftSelection.keys)
        assertEquals(setOf("k-meera"), viewModel.uiState.value.contactPickerExpandedGroupIds)

        viewModel.onToggleContactPickerSelection(aarav)
        viewModel.onToggleContactPickerGroupExpanded("k-meera")
        viewModel.onToggleContactPickerGroupExpanded("k-other")
        assertEquals(setOf(meeraMobileKey, aaravKey), viewModel.uiState.value.contactPickerDraftSelection.keys)
        assertEquals(setOf("k-other"), viewModel.uiState.value.contactPickerExpandedGroupIds)

        viewModel.onDismissContactPickerSheet()
        assertDraftStateCleared(viewModel.uiState.value)
        assertEquals(
            listOf("+91 98112 77320"),
            viewModel.uiState.value.selectedRecipients
                .map { it.phoneNumber },
        )

        viewModel.onOpenContactPickerSheet()
        composeRule.waitForIdle()
        assertEquals(setOf(meeraMobileKey), viewModel.uiState.value.contactPickerDraftSelection.keys)
        assertEquals(setOf("k-meera"), viewModel.uiState.value.contactPickerExpandedGroupIds)

        viewModel.onToggleContactPickerSelection(aarav)
        viewModel.onApplyMultiSelectContacts(
            viewModel.uiState.value.contactPickerDraftSelection.values
                .toList(),
        )
        assertEquals(
            listOf("+91 98112 77320", "+91 98201 10001"),
            viewModel.uiState.value.selectedRecipients
                .map { it.phoneNumber },
        )
        assertDraftStateCleared(viewModel.uiState.value)
    }

    private fun assertDraftStateCleared(state: ComposeUiState) {
        assertTrue(state.contactPickerDraftSelection.isEmpty())
        assertTrue(state.contactPickerExpandedGroupIds.isEmpty())
        assertTrue(state.preExpandedContactGroupIds.isEmpty())
    }

    @Test
    fun contactPickerSheet_uncheckingAllExistingRecipients_showsClearAllCtaAndClearsRecipients() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clearAllLabel = context.getString(R.string.compose_contact_picker_clear_all_cta)
        val aarav = ContactSummary("Aarav Sharma", "+91 98201 10001", phoneTypeLabel = "Mobile", lookupKey = "k-aarav")
        val bhavna = ContactSummary("Bhavna Rao", "+91 98201 10002", phoneTypeLabel = "Mobile", lookupKey = "k-bhavna")
        val viewModel = createContactPickerTestViewModel(granted = true, contacts = listOf(aarav, bhavna))
        viewModel.onSelectContactSuggestion(aarav)

        composeRule.setContent {
            MySmsTheme {
                ComposeRoute(viewModel = viewModel, onBackClick = {})
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ComposeTestTags.PICK_CONTACT_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(ComposeTestTags.CONTACT_PICKER_ADD_BUTTON)
            .assertIsEnabled()
            .assertTextContains("Add (1)")

        composeRule.onNodeWithTag(ComposeTestTags.contactPickerRow("k-aarav")).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ComposeTestTags.CONTACT_PICKER_SELECTED_COUNT).assertTextContains("0 selected")
        composeRule
            .onNodeWithTag(ComposeTestTags.CONTACT_PICKER_ADD_BUTTON)
            .assertIsEnabled()
            .assertTextContains(clearAllLabel)
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ComposeTestTags.CONTACT_PICKER_SHEET).assertDoesNotExist()
        assertTrue(
            viewModel.uiState.value.selectedRecipients
                .isEmpty(),
        )
    }

    @Test
    fun contactPickerSheet_survivesConfigurationChangeWithCheckedRecipientsExpandedGroupsAndSearchQuery() {
        val contacts =
            listOf(
                ContactSummary("Aarav Sharma", "+91 98201 10001", phoneTypeLabel = "Mobile", lookupKey = "k-aarav"),
                ContactSummary("Meera Nair", "+91 98112 77320", phoneTypeLabel = "Mobile", lookupKey = "k-meera"),
                ContactSummary("Meera Nair", "+91 98112 99000", phoneTypeLabel = "Work", lookupKey = "k-meera"),
            )
        val viewModel = createContactPickerTestViewModel(granted = true, contacts = contacts)
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            MySmsTheme {
                ComposeRoute(viewModel = viewModel, onBackClick = {})
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ComposeTestTags.PICK_CONTACT_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ComposeTestTags.contactPickerRow("k-aarav")).performClick()
        composeRule.onNodeWithTag(ComposeTestTags.contactPickerRow("k-meera")).performClick()
        composeRule.waitForIdle()
        val meeraWorkTag =
            ComposeTestTags.contactPickerNumberRow(ComposeRecipientChipHelpers.normalizeKey("+91 98112 99000"))
        composeRule.onNodeWithTag(meeraWorkTag).performClick()
        composeRule.onNodeWithTag(ComposeTestTags.CONTACT_PICKER_SEARCH_INPUT).performTextInput("Meera")
        composeRule.waitForIdle()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ComposeTestTags.CONTACT_PICKER_SHEET).assertIsDisplayed()
        assertEquals("Meera", viewModel.uiState.value.contactPickerSearchQuery)
        composeRule.onNodeWithTag(meeraWorkTag).assertIsDisplayed().assertIsOn()
        composeRule.onNodeWithTag(ComposeTestTags.CONTACT_PICKER_SELECTED_COUNT).assertTextContains("2 selected")
        composeRule
            .onNodeWithTag(ComposeTestTags.CONTACT_PICKER_ADD_BUTTON)
            .assertIsEnabled()
            .assertTextContains("Add (2)")
            .performClick()
        composeRule.waitForIdle()

        assertEquals(
            listOf("+91 98201 10001", "+91 98112 99000"),
            viewModel.uiState.value.selectedRecipients
                .map { it.phoneNumber },
        )
    }

    @Test
    fun composeRoute_pendingContactPickAction_survivesConfigurationChangeAcrossPermissionPrompt() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val allowLabel = context.getString(R.string.compose_contacts_rationale_allow)
        var permissionGranted = false
        val contacts =
            listOf(
                ContactSummary("Aarav Sharma", "+91 98201 10001", phoneTypeLabel = "Mobile", lookupKey = "k-aarav"),
            )
        val viewModel =
            createContactPickerTestViewModel(
                granted = false,
                contacts = contacts,
                hasReadContactsPermissionProvider = { permissionGranted },
            )
        var pendingPermissionRequestCode: Int? = null
        val registry =
            object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int,
                    contract: ActivityResultContract<I, O>,
                    input: I,
                    options: ActivityOptionsCompat?,
                ) {
                    pendingPermissionRequestCode = requestCode
                }
            }
        val registryOwner =
            object : ActivityResultRegistryOwner {
                override val activityResultRegistry: ActivityResultRegistry = registry
            }
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner) {
                MySmsTheme {
                    ComposeRoute(viewModel = viewModel, onBackClick = {})
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ComposeTestTags.PICK_CONTACT_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ComposeTestTags.CONTACTS_PERMISSION_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithText(allowLabel).performClick()
        composeRule.waitForIdle()
        val requestCode = requireNotNull(pendingPermissionRequestCode)

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        permissionGranted = true
        registry.dispatchResult(requestCode, true)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ComposeTestTags.CONTACT_PICKER_SHEET).assertIsDisplayed()
    }

    @Test
    fun composeRoute_quickReplyStripAndManagerSheet_surviveConfigurationChange() {
        val viewModel = createContactPickerTestViewModel(granted = true, contacts = emptyList())
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            MySmsTheme {
                ComposeRoute(viewModel = viewModel, onBackClick = {})
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ComposeTestTags.QUICK_REPLY_TOGGLE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ComposeTestTags.QUICK_REPLY_STRIP).assertIsDisplayed()
        composeRule
            .onNodeWithTag(ComposeTestTags.QUICK_REPLY_MANAGE_CHIP)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.SHEET).assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ComposeTestTags.QUICK_REPLY_STRIP).assertIsDisplayed()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.SHEET).assertIsDisplayed()
    }

    @Test
    fun composeRoute_discardScheduledEditsDialog_survivesConfigurationChange() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = PrivateSmsDatabase.buildInMemoryForTest(context)
        try {
            val scheduleUuid = "sched-rotate-1"
            val scheduledFor = System.currentTimeMillis() + 3_600_000L
            runBlocking {
                db.scheduledMessageLedgerDao().upsertMessage(
                    ScheduledMessageEntity(
                        scheduleUuid = scheduleUuid,
                        conversationId = 42L,
                        recipientAddress = "+15551234567",
                        recipientDisplayName = "Aarav",
                        bodyText = "Initial scheduled body",
                        subId = 1,
                        simLabel = "SIM 1",
                        scheduledForEpochMillis = scheduledFor,
                        exactAlarmGranted = true,
                        state = "SCHEDULED",
                        attemptCount = 0,
                        createdAtEpochMillis = scheduledFor - 60_000L,
                        updatedAtEpochMillis = scheduledFor - 60_000L,
                    ),
                )
            }
            val viewModel =
                createContactPickerTestViewModel(
                    granted = true,
                    contacts = emptyList(),
                    savedStateHandle = SavedStateHandle(mapOf(ComposeDestination::scheduleUuid.name to scheduleUuid)),
                    scheduledMessageLedgerDao = db.scheduledMessageLedgerDao(),
                )
            val restorationTester = StateRestorationTester(composeRule)

            restorationTester.setContent {
                MySmsTheme {
                    ComposeRoute(viewModel = viewModel, onBackClick = {})
                }
            }
            composeRule.waitForIdle()

            viewModel.onBodyChanged("Edited scheduled body")
            composeRule.waitForIdle()
            assertTrue(viewModel.uiState.value.hasUnsavedScheduledEdits)
            composeRule.onNodeWithTag(ComposeTestTags.BACK_BUTTON).performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(ComposeTestTags.SCHEDULED_EDIT_DISCARD_DIALOG).assertIsDisplayed()

            restorationTester.emulateSavedInstanceStateRestore()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(ComposeTestTags.SCHEDULED_EDIT_DISCARD_DIALOG).assertIsDisplayed()
        } finally {
            db.close()
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class ComposeMultiSelectContactPickerReflowTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    @Config(qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 2.0f)
    fun contactPickerFooter_reflowsWithinSheetBoundsAt320dpAnd200PercentScale() {
        val contacts =
            listOf(
                ContactSummary("Aarav Sharma", "+91 98201 10001", phoneTypeLabel = "Mobile", lookupKey = "k-aarav"),
                ContactSummary("Bhavna Rao", "+91 98201 10002", phoneTypeLabel = "Work", lookupKey = "k-bhavna"),
            )
        val existing = listOf(SelectedRecipientChip(phoneNumber = "+91 98201 10001", displayName = "Aarav Sharma"))

        composeRule.setContent {
            MySmsTheme {
                ComposeMultiSelectContactPickerSheet(
                    contactGroups = MultiSelectContactPickerHelpers.groupContacts(contacts),
                    searchQuery = "",
                    onSearchQueryChange = {},
                    isLoading = false,
                    existingRecipients = existing,
                    onConfirmSelection = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        val sheetRootBounds = fetchSheetRootBounds()
        val selectedBounds =
            composeRule
                .onNodeWithTag(ComposeTestTags.CONTACT_PICKER_SELECTED_COUNT)
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .fetchSemanticsNode()
                .boundsInRoot
        assertTrue(
            "Footer selectedCount exceeded root bounds ($selectedBounds vs $sheetRootBounds)",
            selectedBounds.left >= sheetRootBounds.left - 1f && selectedBounds.right <= sheetRootBounds.right + 1f,
        )
        composeRule.onNodeWithTag(ComposeTestTags.CONTACT_PICKER_ADD_BUTTON).assertIsEnabled()
        val (cancelBounds, addBounds) = assertPinnedFooterVisibleWithin(sheetRootBounds)
        val nonOverlapping =
            addBounds.left >= cancelBounds.right - 1f || addBounds.top >= cancelBounds.bottom - 1f
        assertTrue("Cancel and Add buttons overlapped ($cancelBounds vs $addBounds)", nonOverlapping)
    }

    @Test
    @Config(qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 2.0f)
    fun recipientChips_keep48dpRemoveTargetsWithinRootAt320dpAnd200PercentScale() {
        val chips =
            listOf(
                SelectedRecipientChip(
                    phoneNumber = "+91 98201 12345",
                    displayName = "Alexandria Bartholomew-Montgomery",
                ),
                SelectedRecipientChip(
                    phoneNumber = "+91 98201 12345 67890",
                    displayName = null,
                ),
            )

        composeRule.setContent {
            MySmsTheme {
                ComposeRecipientChipsField(
                    selectedRecipients = chips,
                    queryText = "",
                    isEditingScheduledSms = false,
                    isError = false,
                    onQueryChange = {},
                    onCommitQuery = {},
                    onRemoveRecipient = {},
                    onPickContactClick = {},
                    onOpenGroupsClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        val rootBounds = composeRule.onRoot().fetchSemanticsNode().boundsInRoot
        chips.indices.forEach { index ->
            val chipBounds =
                composeRule
                    .onNodeWithTag(ComposeTestTags.recipientChip(index))
                    .assertIsDisplayed()
                    .assertHeightIsAtLeast(48.dp)
                    .fetchSemanticsNode()
                    .boundsInRoot
            val removeBounds =
                composeRule
                    .onNodeWithTag(ComposeTestTags.recipientChipRemove(index))
                    .assertIsDisplayed()
                    .assertWidthIsAtLeast(48.dp)
                    .assertHeightIsAtLeast(48.dp)
                    .fetchSemanticsNode()
                    .boundsInRoot
            assertTrue(
                "Chip $index exceeded root horizontal bounds ($chipBounds vs $rootBounds)",
                chipBounds.left >= rootBounds.left - 1f && chipBounds.right <= rootBounds.right + 1f,
            )
            assertTrue(
                "Chip $index remove button exceeded root horizontal bounds ($removeBounds vs $rootBounds)",
                removeBounds.left >= rootBounds.left - 1f && removeBounds.right <= rootBounds.right + 1f,
            )
        }
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-xxhdpi")
    fun contactPickerSheet_compactLandscape_scrollsLoadingAndEmptyStatesWithPinnedFooter() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val loadingLabel = context.getString(R.string.compose_contact_picker_loading)
        var isLoading by mutableStateOf(true)

        composeRule.setContent {
            MySmsTheme {
                ComposeMultiSelectContactPickerSheet(
                    contactGroups = emptyList(),
                    searchQuery = "",
                    onSearchQueryChange = {},
                    isLoading = isLoading,
                    existingRecipients = emptyList(),
                    onConfirmSelection = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        val sheetRootBounds = fetchSheetRootBounds()

        composeRule.onNodeWithTag(ComposeTestTags.CONTACT_PICKER_LIST).performScrollToKey("contact_picker_loading")
        composeRule.onNodeWithText(loadingLabel).assertIsDisplayed()
        assertPinnedFooterVisibleWithin(sheetRootBounds)

        isLoading = false
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ComposeTestTags.CONTACT_PICKER_LIST).performScrollToKey("contact_picker_empty")
        composeRule
            .onNodeWithTag(ComposeTestTags.CONTACT_PICKER_EMPTY_STATE)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        assertPinnedFooterVisibleWithin(sheetRootBounds)
    }

    private fun fetchSheetRootBounds(): Rect {
        val sheetNode =
            composeRule
                .onNodeWithTag(ComposeTestTags.CONTACT_PICKER_SHEET)
                .assertIsDisplayed()
                .fetchSemanticsNode()
        return generateSequence(sheetNode) { it.parent }.last().boundsInRoot
    }

    private fun assertPinnedFooterVisibleWithin(sheetBounds: Rect): Pair<Rect, Rect> {
        val cancelBounds =
            composeRule
                .onNodeWithTag(ComposeTestTags.CONTACT_PICKER_CANCEL_BUTTON)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
                .boundsInRoot
        val addBounds =
            composeRule
                .onNodeWithTag(ComposeTestTags.CONTACT_PICKER_ADD_BUTTON)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
                .boundsInRoot
        assertTrue(
            "Cancel button exceeded sheet bounds ($cancelBounds vs $sheetBounds)",
            cancelBounds.left >= sheetBounds.left - 1f &&
                cancelBounds.right <= sheetBounds.right + 1f &&
                cancelBounds.bottom <= sheetBounds.bottom + 1f,
        )
        assertTrue(
            "Add button exceeded sheet bounds ($addBounds vs $sheetBounds)",
            addBounds.left >= sheetBounds.left - 1f &&
                addBounds.right <= sheetBounds.right + 1f &&
                addBounds.bottom <= sheetBounds.bottom + 1f,
        )
        return cancelBounds to addBounds
    }
}
