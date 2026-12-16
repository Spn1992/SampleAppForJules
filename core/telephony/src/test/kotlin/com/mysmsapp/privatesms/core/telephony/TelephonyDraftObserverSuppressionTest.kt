package com.mysmsapp.privatesms.core.telephony

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.InboxSortingState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TelephonyDraftObserverSuppressionTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        Robolectric.setupContentProvider(FakeSmsDraftProvider::class.java, "sms")
    }

    @Test
    fun `observeSmsChanges ignores draft URI and suppresses self-initiated draft writes while emitting external changes`() =
        runTest {
            var nowMs = 1_000L
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val repo =
                AndroidTelephonyThreadRepository(
                    context = context,
                    accessGuard = allowAllGuard(),
                    backgroundInboxSorter = noOpSorter(),
                    ioDispatcher = dispatcher,
                    observerDebounceMs = 0L,
                ).apply {
                    clockMs = { nowMs }
                    draftSuppressionWindowMs = 250L
                }

            var emissions = 0
            val collectJob =
                backgroundScope.launch(dispatcher) {
                    repo.observeSmsChanges().collect {
                        emissions++
                    }
                }

            val shadowResolver = Shadows.shadowOf(context.contentResolver)
            val observers = shadowResolver.getContentObservers(Telephony.Sms.CONTENT_URI)
            assertEquals(1, observers.size)
            val smsObserver = observers.first()

            // 1. Direct draft URI notification is always ignored
            smsObserver.onChange(false, Telephony.Sms.Draft.CONTENT_URI)
            smsObserver.onChange(false, Uri.withAppendedPath(Telephony.Sms.Draft.CONTENT_URI, "12"))
            assertEquals(0, emissions)

            // 2. saveDraft suppresses immediate generic content://sms notifications within the window
            repo.saveDraft(threadId = 42L, address = "+919820144120", body = "Typing...")
            smsObserver.onChange(false, Telephony.Sms.CONTENT_URI)
            smsObserver.onChange(false, null)
            assertEquals(0, emissions)

            // 3. After the suppression window elapses, external SMS notifications are emitted normally
            nowMs += 300L
            smsObserver.onChange(false, Telephony.Sms.CONTENT_URI)
            assertEquals(1, emissions)

            collectJob.cancel()
        }

    private fun allowAllGuard(): TelephonyAccessGuard {
        val onboardingStore =
            object : OnboardingStateStore {
                override val completionState: StateFlow<OnboardingCompletionState> =
                    MutableStateFlow(OnboardingCompletionState.Completed)

                override suspend fun markOnboardingCompleted() = Unit

                override suspend fun resetOnboarding() = Unit
            }
        val roleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        return TelephonyAccessGuard(onboardingStore, roleController)
    }

    private fun noOpSorter(): BackgroundInboxSorter =
        object : BackgroundInboxSorter {
            override val sortingState: StateFlow<InboxSortingState> =
                MutableStateFlow(InboxSortingState.UpToDate(0))

            override fun syncAuthorizationState() = Unit

            override fun startInitialSortIfAuthorized() = Unit
        }

    class FakeSmsDraftProvider : ContentProvider() {
        private var nextId = 1L

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri = Uri.withAppendedPath(Telephony.Sms.Draft.CONTENT_URI, (nextId++).toString())

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 1

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 1

        override fun getType(uri: Uri): String? = null
    }
}
