package com.mysmsapp.privatesms.feature.blocking

import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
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
class BlockingContactPickerTest {
    @get:Rule
    val composeRule = createComposeRule()

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun blockingViewModel_contactPickerHandlesSingleMultiAndNullCancellation() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val singleUri = Uri.parse("content://contacts/1")
                val multiUri = Uri.parse("content://contacts/2")
                val resolver =
                    FakeContactsResolver(
                        granted = true,
                        uriResults =
                            mutableMapOf(
                                singleUri to listOf(ContactSummary("Alice", "+919876543210", "Mobile")),
                                multiUri to
                                    listOf(
                                        ContactSummary("Bob", "+919811112222", "Mobile"),
                                        ContactSummary("Bob", "+919833334444", "Work"),
                                    ),
                            ),
                    )
                val viewModel = createContactPickerTestViewModel(resolver, dispatcher)
                advanceUntilIdle()

                viewModel.openAddRuleOverlay(BlockingRuleKind.SENDER)
                viewModel.onPickedContactUri(singleUri, BlockingContactPickTarget.SENDER_RULE)
                advanceUntilIdle()
                assertEquals(
                    "+919876543210",
                    (viewModel.uiState.value.activeOverlay as BlockingOverlayState.AddRule).draftPattern,
                )

                viewModel.onPickedContactUri(null, BlockingContactPickTarget.SENDER_RULE)
                advanceUntilIdle()
                assertEquals(
                    "+919876543210",
                    (viewModel.uiState.value.activeOverlay as BlockingOverlayState.AddRule).draftPattern,
                )

                viewModel.onPickedContactUri(multiUri, BlockingContactPickTarget.TRUSTED_SENDER)
                advanceUntilIdle()
                assertEquals(2, viewModel.uiState.value.multiNumberContactChoices.size)
                viewModel.onSelectMultiNumberContact(viewModel.uiState.value.multiNumberContactChoices[1])
                assertTrue(
                    viewModel.uiState.value.multiNumberContactChoices
                        .isEmpty(),
                )
                assertEquals("+919833334444", viewModel.uiState.value.trustedSenderInput)
            } finally {
                Dispatchers.resetMain()
            }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun blockingViewModel_contactPickerHandlesEmptyUnavailableAndPermissionFallback() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val emptyUri = Uri.parse("content://contacts/3")
                val gatedUri = Uri.parse("content://contacts/4")
                val resolver =
                    FakeContactsResolver(
                        granted = true,
                        uriResults = mutableMapOf(emptyUri to emptyList()),
                    )
                val viewModel = createContactPickerTestViewModel(resolver, dispatcher)
                advanceUntilIdle()

                viewModel.openAddRuleOverlay(BlockingRuleKind.SENDER)
                viewModel.onPickedContactUri(emptyUri, BlockingContactPickTarget.SENDER_RULE)
                advanceUntilIdle()
                assertEquals(
                    BlockingTextResource.Plain(R.string.blocking_contact_no_phone_number),
                    viewModel.uiState.value.statusBannerRes,
                )
                assertTrue(viewModel.uiState.value.statusBannerIsError)
                assertEquals(
                    BlockingTextResource.Plain(R.string.blocking_contact_no_phone_number),
                    (viewModel.uiState.value.activeOverlay as BlockingOverlayState.AddRule).draftErrorRes,
                )

                viewModel.onContactPickerUnavailable(BlockingContactPickTarget.TRUSTED_SENDER)
                assertEquals(
                    BlockingTextResource.Plain(R.string.blocking_contact_picker_unavailable),
                    viewModel.uiState.value.trustedSenderInputErrorRes,
                )

                resolver.granted = false
                viewModel.onPickedContactUri(gatedUri, BlockingContactPickTarget.TRUSTED_SENDER)
                advanceUntilIdle()
                assertTrue(viewModel.uiState.value.pendingContactsPermissionForContactPick)
                viewModel.onContactsPermissionForContactPickConsumed()
                assertFalse(viewModel.uiState.value.pendingContactsPermissionForContactPick)

                resolver.granted = true
                viewModel.onContactsPermissionResult(granted = true)
                advanceUntilIdle()
                assertEquals(
                    BlockingTextResource.Plain(R.string.blocking_contact_no_phone_number),
                    viewModel.uiState.value.trustedSenderInputErrorRes,
                )
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun blockingScreen_contactPickerTouchTargetsGatingAndMultiNumberDialog() {
        var selectedMultiNumber: ContactSummary? = null
        var pickSenderClicks = 0
        var pickTrustedClicks = 0
        var uiState by mutableStateOf(
            BlockingUiState(
                selectedTab = BlockingTab.BLOCK_RULES,
                contentState = BlockingContentState.Empty,
                activeOverlay = BlockingOverlayState.AddRule(draftRuleKind = BlockingRuleKind.SENDER),
            ),
        )
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state = uiState,
                    onPickSenderRuleContactClick = { pickSenderClicks += 1 },
                    onPickTrustedSenderContactClick = { pickTrustedClicks += 1 },
                    onSelectMultiNumberContact = { selectedMultiNumber = it },
                )
            }
        }

        // Sender rule shows 48dp accessible contact picker button
        composeRule
            .onNodeWithTag("add_block_rule_pick_contact_button")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, pickSenderClicks)

        // Non-SENDER rule kinds hide the contact picker button
        BlockingRuleKind.entries.filter { it != BlockingRuleKind.SENDER }.forEach { kind ->
            uiState = uiState.copy(activeOverlay = BlockingOverlayState.AddRule(draftRuleKind = kind))
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("add_block_rule_pick_contact_button").assertDoesNotExist()
        }

        // Dismiss overlay, open protection sheet, and verify TrustedSendersAllowlistCard 48dp contact picker button
        uiState = uiState.copy(activeOverlay = BlockingOverlayState.None)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("blocking_protection_summary_bar").performClick()
        composeRule.onNodeWithTag("blocking_trusted_senders_empty").performScrollTo()
        composeRule
            .onNodeWithTag("blocking_trusted_sender_pick_contact_button")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, pickTrustedClicks)
        composeRule.onNodeWithTag("blocking_protection_sheet_close_btn").performScrollTo().performClick()

        // MultiNumberContactPickerDialog renders choices and forwards selection
        val choices =
            listOf(
                ContactSummary(displayName = "Priya", phoneNumber = "+919800011111", phoneTypeLabel = "Mobile"),
                ContactSummary(displayName = "Priya", phoneNumber = "+919800022222", phoneTypeLabel = "Home"),
            )
        uiState = uiState.copy(multiNumberContactChoices = choices)
        composeRule.onNodeWithTag("blocking_multi_number_picker_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_multi_number_option_1").assertIsDisplayed().performClick()
        assertEquals(choices[1], selectedMultiNumber)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun blockingViewModel_senderRuleContactPickPermissionDenialPublishesInlineErrorAndResolvesOnReturn() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val senderUri = Uri.parse("content://contacts/5")
                val uriResults = mutableMapOf<Uri, List<ContactSummary>>()
                val resolver = FakeContactsResolver(granted = false, uriResults = uriResults)
                val viewModel = createContactPickerTestViewModel(resolver, dispatcher)
                advanceUntilIdle()

                viewModel.openAddRuleOverlay(BlockingRuleKind.SENDER)
                viewModel.onPickedContactUri(senderUri, BlockingContactPickTarget.SENDER_RULE)
                advanceUntilIdle()
                assertTrue(viewModel.uiState.value.pendingContactsPermissionForContactPick)

                viewModel.onContactsPermissionResult(granted = false, permanentlyDenied = true)
                advanceUntilIdle()
                val addRuleAfterDenial = viewModel.uiState.value.activeOverlay as BlockingOverlayState.AddRule
                assertEquals(
                    BlockingTextResource.Plain(R.string.blocking_contact_permission_required),
                    addRuleAfterDenial.draftErrorRes,
                )
                assertEquals(
                    BlockingTextResource.Plain(R.string.blocking_contact_permission_required),
                    viewModel.uiState.value.statusBannerRes,
                )
                assertTrue(viewModel.uiState.value.isContactsPermissionPermanentlyDenied)

                resolver.granted = true
                uriResults[senderUri] = listOf(ContactSummary("Alice", "+919876543210", "Mobile"))
                viewModel.refreshContactsPermission()
                advanceUntilIdle()
                val addRuleAfterReturn = viewModel.uiState.value.activeOverlay as BlockingOverlayState.AddRule
                assertEquals("+919876543210", addRuleAfterReturn.draftPattern)
                assertEquals(null, addRuleAfterReturn.draftErrorRes)
                assertFalse(viewModel.uiState.value.isContactsPermissionPermanentlyDenied)
            } finally {
                Dispatchers.resetMain()
            }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun blockingViewModel_trustedSenderContactPickPermissionDenialPublishesInlineErrorAndResolvesOnReturn() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val trustedUri = Uri.parse("content://contacts/6")
                val uriResults = mutableMapOf<Uri, List<ContactSummary>>()
                val resolver = FakeContactsResolver(granted = false, uriResults = uriResults)
                val viewModel = createContactPickerTestViewModel(resolver, dispatcher)
                advanceUntilIdle()

                viewModel.onPickedContactUri(trustedUri, BlockingContactPickTarget.TRUSTED_SENDER)
                advanceUntilIdle()
                assertTrue(viewModel.uiState.value.pendingContactsPermissionForContactPick)

                viewModel.onContactsPermissionResult(granted = false, permanentlyDenied = false)
                advanceUntilIdle()
                assertEquals(
                    BlockingTextResource.Plain(R.string.blocking_contact_permission_required),
                    viewModel.uiState.value.trustedSenderInputErrorRes,
                )
                assertEquals(
                    BlockingTextResource.Plain(R.string.blocking_contact_permission_required),
                    viewModel.uiState.value.statusBannerRes,
                )

                resolver.granted = true
                uriResults[trustedUri] = listOf(ContactSummary("Bob", "+919811112222", "Mobile"))
                viewModel.refreshContactsPermission()
                advanceUntilIdle()
                assertEquals("+919811112222", viewModel.uiState.value.trustedSenderInput)
                assertEquals(null, viewModel.uiState.value.trustedSenderInputErrorRes)
            } finally {
                Dispatchers.resetMain()
            }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun blockingRoute_launchesPhonePickerContractAndPreservesTrustedSenderTargetAcrossRecreation() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val trustedUri = Uri.parse("content://com.android.contacts/data/99")
                val resolver =
                    FakeContactsResolver(
                        granted = true,
                        uriResults =
                            mutableMapOf(
                                trustedUri to listOf(ContactSummary("Trusted", "+919900112233", "Mobile")),
                            ),
                    )
                val viewModel = createContactPickerTestViewModel(resolver, dispatcher)
                advanceUntilIdle()

                var launchedIntent: Intent? = null
                var pendingRequestCode: Int? = null
                val registry =
                    object : ActivityResultRegistry() {
                        override fun <I : Any?, O : Any?> onLaunch(
                            requestCode: Int,
                            contract: ActivityResultContract<I, O>,
                            input: I,
                            options: ActivityOptionsCompat?,
                        ) {
                            launchedIntent =
                                contract.createIntent(
                                    ApplicationProvider.getApplicationContext(),
                                    input,
                                )
                            pendingRequestCode = requestCode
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
                            BlockingRoute(
                                onBackClick = {},
                                viewModel = viewModel,
                            )
                        }
                    }
                }
                advanceUntilIdle()
                composeRule.waitForIdle()

                composeRule.onNodeWithTag("blocking_protection_summary_bar").performClick()
                composeRule.onNodeWithTag("blocking_trusted_senders_empty").performScrollTo()
                composeRule.onNodeWithTag("blocking_trusted_sender_pick_contact_button").performClick()

                assertEquals(Intent.ACTION_PICK, launchedIntent?.action)
                assertEquals(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, launchedIntent?.data)
                val requestCode = requireNotNull(pendingRequestCode)

                // Simulate Activity recreation while the external contacts app is open
                restorationTester.emulateSavedInstanceStateRestore()
                composeRule.waitForIdle()

                registry.dispatchResult(requestCode, trustedUri)
                advanceUntilIdle()
                composeRule.waitForIdle()

                assertEquals("+919900112233", viewModel.uiState.value.trustedSenderInput)
            } finally {
                Dispatchers.resetMain()
            }
        }
}

private class FakeContactsResolver(
    var granted: Boolean = true,
    private val uriResults: MutableMap<Uri, List<ContactSummary>> = mutableMapOf(),
) : ContactsResolver {
    override fun hasReadContactsPermission(): Boolean = granted

    override fun lookupByPhoneNumber(address: String): ContactSummary? = null

    override fun searchContacts(
        query: String,
        limit: Int,
    ): List<ContactSummary> = emptyList()

    override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = uriResults[contactUri].orEmpty()
}

@OptIn(ExperimentalCoroutinesApi::class)
private fun createContactPickerTestViewModel(
    resolver: FakeContactsResolver,
    dispatcher: CoroutineDispatcher,
): BlockingViewModel {
    val dao = BlockingTestInMemoryBlockRuleDao()
    val repository =
        BlockingRepository(
            blockRuleDao = dao,
            passbookDao = null,
            singleMessageOverrideDao = null,
            blockRuleMatcher = BlockRuleMatcher(dao),
            contactsResolver = resolver,
        )
    return BlockingViewModel(
        repository = repository,
        report1909Dispatcher = Report1909Dispatcher { _, _ -> Report1909DispatchResult.Queued },
        ioDispatcher = dispatcher,
        computeDispatcher = dispatcher,
    )
}
