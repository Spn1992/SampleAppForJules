package com.mysmsapp.privatesms.feature.onboarding

import android.content.Intent
import android.net.Uri
import app.cash.turbine.test
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WaveEOnboardingContactsTest {
    private val testDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class FakeOnboardingStore : OnboardingStateStore {
        private val state = MutableStateFlow<OnboardingCompletionState>(OnboardingCompletionState.Incomplete)
        override val completionState: StateFlow<OnboardingCompletionState> = state
        var completedCount = 0

        override fun isOnboardingCompletedSync(): Boolean = state.value == OnboardingCompletionState.Completed

        override suspend fun markOnboardingCompleted() {
            completedCount++
            state.value = OnboardingCompletionState.Completed
        }

        override suspend fun resetOnboarding() {
            state.value = OnboardingCompletionState.Incomplete
        }
    }

    private class FakeInstallSourceDetector : InstallSourceDetector {
        override fun classifyInstallSource(): InstallSourceClassification =
            InstallSourceClassification.fromApi33InstallSource(sdkInt = 34, rawPackageSource = 2)

        override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
    }

    private class FakeRoleController(
        var roleHeld: Boolean = true,
        var notifGranted: Boolean = false,
        override val sdkInt: Int = 34,
    ) : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = roleHeld

        override fun isNotificationsPermissionGranted(): Boolean = notifGranted

        override fun createRequestSmsRoleIntent(): Intent = Intent()

        override fun createAppInfoSettingsIntent(): Intent = Intent()
    }

    private class FakeInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.BlockedUntilOnboardingComplete)
        override val threads: StateFlow<List<InboxThreadSummary>> = MutableStateFlow(emptyList())
        var refreshCount = 0

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() {
            refreshCount++
        }

        override fun refreshInboxIfAuthorized() {
            refreshCount++
        }
    }

    private class FakeContactsResolver(
        var permissionGranted: Boolean,
    ) : ContactsResolver {
        var clearCacheCount = 0

        override fun hasReadContactsPermission(): Boolean = permissionGranted

        override fun lookupByPhoneNumber(address: String): ContactSummary? = null

        override fun searchContacts(
            query: String,
            limit: Int,
        ): List<ContactSummary> = emptyList()

        override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()

        override fun clearCache() {
            clearCacheCount++
        }
    }

    @Test
    fun `advances from notifications to optional contacts step and clears cache on grant`() =
        runTest {
            val store = FakeOnboardingStore()
            val role = FakeRoleController(roleHeld = true, notifGranted = false)
            val contacts = FakeContactsResolver(permissionGranted = false)
            val sorter = FakeInboxSorter()

            val vm =
                OnboardingViewModel(
                    installSourceDetector = FakeInstallSourceDetector(),
                    smsRoleController = role,
                    onboardingStateStore = store,
                    backgroundInboxSorter = sorter,
                    contactsResolver = contacts,
                    ioDispatcher = testDispatcher,
                )

            assertEquals(OnboardingStep.NOTIFICATIONS, vm.uiState.value.step)
            assertEquals(
                OnboardingUiText.Resource(R.string.onboarding_step_label_format, listOf(2, 5)),
                vm.uiState.value.stepLabel,
            )

            vm.onSkipNotificationsClicked()
            assertEquals(OnboardingStep.CONTACTS, vm.uiState.value.step)
            assertEquals(
                OnboardingUiText.Resource(R.string.onboarding_step_optional_label_format, listOf(3, 5)),
                vm.uiState.value.stepLabel,
            )

            vm.effects.test {
                vm.onPrimaryContactsActionClicked()
                assertEquals(OnboardingEffect.RequestContactsPermission, awaitItem())
            }

            contacts.permissionGranted = true
            vm.onContactsPermissionResult(granted = true)

            assertEquals(1, contacts.clearCacheCount)
            assertEquals(OnboardingStep.BACKUP_RESTORE, vm.uiState.value.step)
            assertEquals(
                OnboardingUiText.Resource(R.string.onboarding_step_optional_label_format, listOf(4, 5)),
                vm.uiState.value.stepLabel,
            )
            assertEquals(0, store.completedCount)

            vm.onSkipBackupRestoreClicked()
            assertEquals(OnboardingStep.QUICK_SETUP, vm.uiState.value.step)
            assertEquals(
                OnboardingUiText.Resource(R.string.onboarding_step_optional_label_format, listOf(5, 5)),
                vm.uiState.value.stepLabel,
            )
            assertEquals(0, store.completedCount)

            vm.onSkipQuickSetupClicked()
            assertEquals(OnboardingStep.COMPLETED, vm.uiState.value.step)
            assertEquals(1, store.completedCount)
        }

    @Test
    fun `skipping contacts step advances to backup restore, then quick setup, and completes onboarding when skipped`() =
        runTest {
            val store = FakeOnboardingStore()
            val contacts = FakeContactsResolver(permissionGranted = false)
            val vm =
                OnboardingViewModel(
                    installSourceDetector = FakeInstallSourceDetector(),
                    smsRoleController = FakeRoleController(roleHeld = true, notifGranted = true),
                    onboardingStateStore = store,
                    backgroundInboxSorter = FakeInboxSorter(),
                    contactsResolver = contacts,
                    ioDispatcher = testDispatcher,
                )

            vm.onSkipNotificationsClicked()
            assertEquals(OnboardingStep.CONTACTS, vm.uiState.value.step)

            vm.onSkipContactsClicked()

            assertEquals(0, contacts.clearCacheCount)
            assertEquals(OnboardingStep.BACKUP_RESTORE, vm.uiState.value.step)
            assertEquals(0, store.completedCount)

            vm.onSkipBackupRestoreClicked()
            assertEquals(OnboardingStep.QUICK_SETUP, vm.uiState.value.step)
            assertEquals(0, store.completedCount)

            vm.onSkipQuickSetupClicked()
            assertEquals(OnboardingStep.COMPLETED, vm.uiState.value.step)
            assertEquals(1, store.completedCount)
        }

    @Test
    fun `auto-skips contacts step when READ_CONTACTS is already granted and advances to backup restore`() =
        runTest {
            val store = FakeOnboardingStore()
            val contacts = FakeContactsResolver(permissionGranted = true)
            val vm =
                OnboardingViewModel(
                    installSourceDetector = FakeInstallSourceDetector(),
                    smsRoleController = FakeRoleController(roleHeld = true, notifGranted = true),
                    onboardingStateStore = store,
                    backgroundInboxSorter = FakeInboxSorter(),
                    contactsResolver = contacts,
                    ioDispatcher = testDispatcher,
                )

            vm.onSkipNotificationsClicked()

            assertEquals(OnboardingStep.BACKUP_RESTORE, vm.uiState.value.step)
            assertEquals(0, store.completedCount)

            vm.onSkipBackupRestoreClicked()
            assertEquals(OnboardingStep.QUICK_SETUP, vm.uiState.value.step)
            assertEquals(0, store.completedCount)

            vm.onSkipQuickSetupClicked()
            assertEquals(OnboardingStep.COMPLETED, vm.uiState.value.step)
            assertEquals(1, store.completedCount)
        }

    @Test
    fun `back navigation moves from backup restore to contacts and from contacts to notifications`() =
        runTest {
            val store = FakeOnboardingStore()
            val contacts = FakeContactsResolver(permissionGranted = false)
            val vm =
                OnboardingViewModel(
                    installSourceDetector = FakeInstallSourceDetector(),
                    smsRoleController = FakeRoleController(roleHeld = true, notifGranted = false),
                    onboardingStateStore = store,
                    backgroundInboxSorter = FakeInboxSorter(),
                    contactsResolver = contacts,
                    ioDispatcher = testDispatcher,
                )

            vm.onSkipNotificationsClicked()
            assertEquals(OnboardingStep.CONTACTS, vm.uiState.value.step)

            vm.onSkipContactsClicked()
            assertEquals(OnboardingStep.BACKUP_RESTORE, vm.uiState.value.step)

            // Contacts was skipped (not granted), so back returns to CONTACTS
            vm.onBackFromBackupRestoreClicked()
            assertEquals(OnboardingStep.CONTACTS, vm.uiState.value.step)

            // Back from CONTACTS returns to NOTIFICATIONS
            vm.onBackFromContactsClicked()
            assertEquals(OnboardingStep.NOTIFICATIONS, vm.uiState.value.step)
        }

    @Test
    fun `back from backup restore returns to notifications when contacts were already granted`() =
        runTest {
            val store = FakeOnboardingStore()
            val contacts = FakeContactsResolver(permissionGranted = false)
            val vm =
                OnboardingViewModel(
                    installSourceDetector = FakeInstallSourceDetector(),
                    smsRoleController = FakeRoleController(roleHeld = true, notifGranted = false),
                    onboardingStateStore = store,
                    backgroundInboxSorter = FakeInboxSorter(),
                    contactsResolver = contacts,
                    ioDispatcher = testDispatcher,
                )

            vm.onSkipNotificationsClicked()
            contacts.permissionGranted = true
            vm.onContactsPermissionResult(granted = true)
            assertEquals(OnboardingStep.BACKUP_RESTORE, vm.uiState.value.step)

            // Contacts is now granted, so back skips CONTACTS and returns to NOTIFICATIONS
            vm.onBackFromBackupRestoreClicked()
            assertEquals(OnboardingStep.NOTIFICATIONS, vm.uiState.value.step)
        }

    @Test
    fun `fast exit from contacts step skips backup restore and completes onboarding`() =
        runTest {
            val store = FakeOnboardingStore()
            val contacts = FakeContactsResolver(permissionGranted = false)
            val sorter = FakeInboxSorter()
            val vm =
                OnboardingViewModel(
                    installSourceDetector = FakeInstallSourceDetector(),
                    smsRoleController = FakeRoleController(roleHeld = true, notifGranted = false),
                    onboardingStateStore = store,
                    backgroundInboxSorter = sorter,
                    contactsResolver = contacts,
                    ioDispatcher = testDispatcher,
                )

            vm.onSkipNotificationsClicked()
            assertEquals(OnboardingStep.CONTACTS, vm.uiState.value.step)

            vm.effects.test {
                vm.onSkipToInboxClicked()
                assertEquals(OnboardingEffect.NavigateToInbox, awaitItem())
            }
            assertEquals(OnboardingStep.COMPLETED, vm.uiState.value.step)
            assertEquals(1, store.completedCount)
            assertEquals(1, sorter.refreshCount)
        }
}
