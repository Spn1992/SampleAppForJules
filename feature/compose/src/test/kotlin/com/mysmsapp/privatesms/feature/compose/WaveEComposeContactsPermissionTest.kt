package com.mysmsapp.privatesms.feature.compose

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveEComposeContactsPermissionTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val componentActivityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(componentActivityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class FakeContactsResolver(
        var granted: Boolean,
        private val directory: Map<String, String> = emptyMap(),
    ) : ContactsResolver {
        var clearCacheCount = 0

        override fun hasReadContactsPermission(): Boolean = granted

        override fun lookupByPhoneNumber(address: String): ContactSummary? {
            if (!granted) return null
            val name = directory[address] ?: return null
            return ContactSummary(displayName = name, phoneNumber = address)
        }

        override fun searchContacts(
            query: String,
            limit: Int,
        ): List<ContactSummary> {
            if (!granted) return emptyList()
            return directory
                .entries
                .filter { it.value.contains(query, ignoreCase = true) }
                .map { ContactSummary(displayName = it.value, phoneNumber = it.key) }
        }

        override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()

        override fun clearCache() {
            clearCacheCount++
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

    @Test
    fun composeScreen_showsInlineContactsCardWhenTypingNameWithoutPermission_andOpenSettingsAfterDenial() {
        var allowClicked = false
        var settingsClicked = false

        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState =
                        ComposeUiState(
                            recipients = "Aanya",
                            hasReadContactsPermission = false,
                            contactsPermissionDeniedOnce = true,
                        ),
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                    onBackClick = {},
                    onAllowContactsClick = { allowClicked = true },
                    onOpenContactsSettingsClick = { settingsClicked = true },
                )
            }
        }

        composeRule.onNodeWithTag(ComposeTestTags.CONTACTS_PERMISSION_CARD).assertIsDisplayed()
        composeRule
            .onNodeWithTag(ComposeTestTags.CONTACTS_ALLOW_BUTTON)
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule
            .onNodeWithTag(ComposeTestTags.CONTACTS_OPEN_SETTINGS_BUTTON)
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()

        assertTrue(allowClicked)
        assertTrue(settingsClicked)
    }

    @Test
    fun composeScreen_hidesInlineContactsCardWhenTypingPhoneNumber() {
        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState =
                        ComposeUiState(
                            recipients = "+15551234567",
                            hasReadContactsPermission = false,
                            contactsPermissionDeniedOnce = false,
                        ),
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                    onBackClick = {},
                )
            }
        }

        composeRule.onNodeWithTag(ComposeTestTags.CONTACTS_PERMISSION_CARD).assertDoesNotExist()
    }

    @Test
    fun composeViewModel_clearsContactsCacheOnGrantAndTracksDenial() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val role = FakeSmsRoleController(context.packageName)
            val contacts =
                FakeContactsResolver(
                    granted = false,
                    directory = mapOf("+15551234567" to "Aanya Sharma"),
                )
            val noOpSorter =
                object : BackgroundInboxSorter {
                    override val sortingState: StateFlow<InboxSortingState> =
                        MutableStateFlow(InboxSortingState.BlockedUntilOnboardingComplete)
                    override val threads: StateFlow<List<InboxThreadSummary>> = MutableStateFlow(emptyList())

                    override fun syncAuthorizationState() = Unit

                    override fun startInitialSortIfAuthorized() = Unit

                    override fun refreshInboxIfAuthorized() = Unit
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
            val custodyHandler =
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
                    notificationDispatcher = noOpNotifications,
                    backgroundInboxSorter = noOpSorter,
                )

            val vm =
                ComposeViewModel(
                    savedStateHandle = SavedStateHandle(),
                    smsRoleController = role,
                    outboundSmsCustodyHandler = custodyHandler,
                    contactsResolver = contacts,
                    ioDispatcher = testDispatcher,
                )

            vm.onRecipientsChanged("Aanya")
            assertTrue(vm.uiState.value.shouldShowInlineContactsPermissionCard)

            vm.onContactsPermissionResult(granted = false)
            assertTrue(vm.uiState.value.contactsPermissionDeniedOnce)

            contacts.granted = true
            vm.onContactsPermissionResult(granted = true)
            advanceUntilIdle()
            assertEquals(1, contacts.clearCacheCount)
            assertFalse(vm.uiState.value.contactsPermissionDeniedOnce)
            assertFalse(vm.uiState.value.shouldShowInlineContactsPermissionCard)
            assertEquals(1, vm.uiState.value.contactSuggestions.size)
            assertEquals(
                "Aanya Sharma",
                vm.uiState.value.contactSuggestions
                    .first()
                    .displayName,
            )
        }
}
