package com.mysmsapp.privatesms.core.telephony

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.provider.BaseColumns
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.InboxSortingState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class TelephonyObserverConsolidationAndFilteringTest {
    private lateinit var context: Context
    private lateinit var smsProvider: FakeThreadLookupProvider
    private lateinit var mmsProvider: FakeThreadLookupProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        smsProvider = Robolectric.setupContentProvider(FakeThreadLookupProvider::class.java, "sms")
        mmsProvider = Robolectric.setupContentProvider(FakeThreadLookupProvider::class.java, "mms")
    }

    @Test
    fun `shared observer registers only one ContentObserver across app listener and repository and unregisters when all close`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val sharedObserver = SharedTelephonyContentObserver(context)
            val repo =
                createRepository(
                    dispatcher = dispatcher,
                    observerDebounceMs = 0L,
                    sharedContentObserver = sharedObserver,
                )

            val appReceivedUris = mutableListOf<String?>()
            val appHandle = sharedObserver.registerListener { uri -> appReceivedUris += uri?.toString() }

            val repoBatches = mutableListOf<TelephonyChangeBatch>()
            val repoJob =
                backgroundScope.launch(dispatcher) {
                    repo.observeTelephonyChanges().collect { batch -> repoBatches += batch }
                }

            val shadowResolver = Shadows.shadowOf(context.contentResolver)
            assertEquals(1, shadowResolver.getContentObservers(Telephony.Sms.CONTENT_URI).size)
            assertEquals(1, shadowResolver.getContentObservers(Telephony.Mms.CONTENT_URI).size)
            assertEquals(2, sharedObserver.activeListenerCount())

            val singleObserver = shadowResolver.getContentObservers(Telephony.Sms.CONTENT_URI).first()
            singleObserver.onChange(false, Uri.parse("content://sms/501"))
            singleObserver.onChange(false, Uri.parse("content://mms/601"))

            assertEquals(listOf("content://sms/501", "content://mms/601"), appReceivedUris)
            assertEquals(
                listOf(
                    TelephonyChangeBatch.Targeted(listOf("content://sms/501")),
                    TelephonyChangeBatch.Targeted(listOf("content://mms/601")),
                ),
                repoBatches,
            )

            // Closing the repository collector keeps the single observer registered for the app listener
            repoJob.cancel()
            assertEquals(1, sharedObserver.activeListenerCount())
            assertEquals(1, shadowResolver.getContentObservers(Telephony.Sms.CONTENT_URI).size)
            assertEquals(1, shadowResolver.getContentObservers(Telephony.Mms.CONTENT_URI).size)

            // Closing the app listener unregisters the underlying observer completely
            appHandle.close()
            appHandle.close() // idempotent
            assertEquals(0, sharedObserver.activeListenerCount())
            assertEquals(0, shadowResolver.getContentObservers(Telephony.Sms.CONTENT_URI).size)
            assertEquals(0, shadowResolver.getContentObservers(Telephony.Mms.CONTENT_URI).size)
        }

    @Test
    fun `observeTelephonyChanges batches targeted URIs during debounce window and escalates coarse URIs`() {
        val dispatcher = StandardTestDispatcher()
        runTest(dispatcher) {
            val sharedObserver = SharedTelephonyContentObserver(context)
            val repo =
                createRepository(
                    dispatcher = dispatcher,
                    observerDebounceMs = 200L,
                    sharedContentObserver = sharedObserver,
                )

            val batches = mutableListOf<TelephonyChangeBatch>()
            val collectJob =
                backgroundScope.launch(dispatcher) {
                    repo.observeTelephonyChanges().collect { batches += it }
                }
            runCurrent()

            val shadowResolver = Shadows.shadowOf(context.contentResolver)
            val observer = shadowResolver.getContentObservers(Telephony.Sms.CONTENT_URI).first()

            // Burst of targeted SMS + MMS URIs coalesces into a single Targeted batch
            observer.onChange(false, Uri.parse("content://sms/101"))
            advanceTimeBy(50L)
            runCurrent()
            observer.onChange(false, Uri.parse("content://mms/202"))
            advanceTimeBy(50L)
            runCurrent()
            observer.onChange(false, Uri.parse("content://sms/101"))
            advanceTimeBy(250L)
            runCurrent()

            assertEquals(
                listOf(TelephonyChangeBatch.Targeted(listOf("content://sms/101", "content://mms/202"))),
                batches,
            )

            // Coarse/null URI in a burst escalates to Coarse
            observer.onChange(false, Uri.parse("content://sms/103"))
            observer.onChange(false, null)
            advanceTimeBy(250L)
            runCurrent()

            assertEquals(TelephonyChangeBatch.Coarse, batches.last())

            collectJob.cancel()
        }
    }

    @Test
    fun `isChangeBatchRelevantToThread filters thread-scoped and unrelated single-row URIs`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val repo = createRepository(dispatcher = dispatcher, observerDebounceMs = 0L)

            smsProvider.threadByRowId[501L] = 99L
            mmsProvider.threadByRowId[601L] = 99L

            // Unrelated thread-scoped URIs skip provider queries completely
            assertFalse(
                repo.isChangeBatchRelevantToThread(
                    batch = TelephonyChangeBatch.Targeted(listOf("content://sms/conversations/99")),
                    threadId = 42L,
                ),
            )
            assertFalse(
                repo.isChangeBatchRelevantToThread(
                    batch = TelephonyChangeBatch.Targeted(listOf("content://mms-sms/conversations/99")),
                    threadId = 42L,
                ),
            )
            assertEquals(0, smsProvider.queryCount.get())
            assertEquals(0, mmsProvider.queryCount.get())

            // Matching thread-scoped URI is relevant with 0 provider queries
            assertTrue(
                repo.isChangeBatchRelevantToThread(
                    batch = TelephonyChangeBatch.Targeted(listOf("content://sms/conversations/42")),
                    threadId = 42L,
                ),
            )
            assertEquals(0, smsProvider.queryCount.get())

            // Unrelated single-row SMS and MMS URIs return false
            assertFalse(
                repo.isChangeBatchRelevantToThread(
                    batch = TelephonyChangeBatch.Targeted(listOf("content://sms/501", "content://mms/601")),
                    threadId = 42L,
                    loadedSmsIds = setOf(10L),
                    loadedMmsIds = setOf(20L),
                ),
            )
            assertEquals(1, smsProvider.queryCount.get())
            assertEquals(1, mmsProvider.queryCount.get())
        }

    @Test
    fun `isChangeBatchRelevantToThread keeps matching loaded deleted and coarse URIs`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val repo = createRepository(dispatcher = dispatcher, observerDebounceMs = 0L)

            smsProvider.threadByRowId[501L] = 99L
            smsProvider.threadByRowId[502L] = 42L
            mmsProvider.threadByRowId[602L] = 42L

            assertTrue(
                repo.isChangeBatchRelevantToThread(
                    batch = TelephonyChangeBatch.Targeted(listOf("content://sms/501", "content://sms/502")),
                    threadId = 42L,
                ),
            )
            assertTrue(
                repo.isChangeBatchRelevantToThread(
                    batch = TelephonyChangeBatch.Targeted(listOf("content://mms/602")),
                    threadId = 42L,
                ),
            )

            // Already-loaded message ID short-circuits to true without extra provider queries
            val smsQueriesBefore = smsProvider.queryCount.get()
            assertTrue(
                repo.isChangeBatchRelevantToThread(
                    batch = TelephonyChangeBatch.Targeted(listOf("content://sms/10")),
                    threadId = 42L,
                    loadedSmsIds = setOf(10L),
                ),
            )
            assertEquals(smsQueriesBefore, smsProvider.queryCount.get())

            // Missing/deleted row ID fails open so deletions still trigger a signature check
            assertTrue(
                repo.isChangeBatchRelevantToThread(
                    batch = TelephonyChangeBatch.Targeted(listOf("content://sms/9999")),
                    threadId = 42L,
                ),
            )
            assertTrue(
                repo.isChangeBatchRelevantToThread(
                    batch = TelephonyChangeBatch.Coarse,
                    threadId = 42L,
                ),
            )
        }

    @Test
    fun `conflateTelephonyChangeBatches merges overlapping batches without dropping earlier relevant URIs`() {
        val dispatcher = StandardTestDispatcher()
        runTest(dispatcher) {
            val upstream = MutableSharedFlow<TelephonyChangeBatch>(extraBufferCapacity = 8)
            val firstStarted = CompletableDeferred<Unit>()
            val releaseFirst = CompletableDeferred<Unit>()
            val received = mutableListOf<TelephonyChangeBatch>()

            val collectJob =
                backgroundScope.launch(dispatcher) {
                    upstream.conflateTelephonyChangeBatches().collect { batch ->
                        received += batch
                        if (received.size == 1) {
                            firstStarted.complete(Unit)
                            releaseFirst.await()
                        }
                    }
                }
            runCurrent()

            upstream.tryEmit(TelephonyChangeBatch.Targeted(listOf("content://sms/1")))
            runCurrent()
            firstStarted.await()

            // While collector is busy on batch 1, emit a relevant URI followed by an unrelated URI
            upstream.tryEmit(TelephonyChangeBatch.Targeted(listOf("content://sms/42")))
            upstream.tryEmit(TelephonyChangeBatch.Targeted(listOf("content://sms/99")))
            runCurrent()

            releaseFirst.complete(Unit)
            runCurrent()

            assertEquals(
                listOf(
                    TelephonyChangeBatch.Targeted(listOf("content://sms/1")),
                    TelephonyChangeBatch.Targeted(listOf("content://sms/42", "content://sms/99")),
                ),
                received,
            )
            collectJob.cancel()
        }
    }

    private fun createRepository(
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        observerDebounceMs: Long,
        sharedContentObserver: SharedTelephonyContentObserver = SharedTelephonyContentObserver(context),
    ): AndroidTelephonyThreadRepository {
        val onboardingStore =
            object : OnboardingStateStore {
                override val completionState: StateFlow<OnboardingCompletionState> =
                    MutableStateFlow(OnboardingCompletionState.Completed)

                override suspend fun markOnboardingCompleted() = Unit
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
        val noOpSorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit
            }
        return AndroidTelephonyThreadRepository(
            context = context,
            accessGuard = TelephonyAccessGuard(onboardingStore, roleController),
            backgroundInboxSorter = noOpSorter,
            ioDispatcher = dispatcher,
            observerDebounceMs = observerDebounceMs,
            sharedContentObserver = sharedContentObserver,
        )
    }
}

internal class FakeThreadLookupProvider : ContentProvider() {
    val threadByRowId = LinkedHashMap<Long, Long>()
    val queryCount = AtomicInteger(0)

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        queryCount.incrementAndGet()
        val cursor = MatrixCursor(arrayOf(BaseColumns._ID, Telephony.Sms.THREAD_ID))
        val requestedIds =
            selectionArgs
                ?.mapNotNull { it.toLongOrNull() }
                ?.toSet()
                .orEmpty()
        for ((rowId, threadId) in threadByRowId) {
            if (requestedIds.isEmpty() || rowId in requestedIds) {
                cursor.addRow(arrayOf<Any>(rowId, threadId))
            }
        }
        return cursor
    }

    override fun getType(uri: Uri): String? = null

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri? = null

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0
}
