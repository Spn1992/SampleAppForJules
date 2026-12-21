package com.mysmsapp.privatesms.core.telephony

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.InboxSortingState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN68FilteredTelephonySearchTest {
    private lateinit var context: Context
    private lateinit var smsProvider: RecordingSmsSearchContentProvider
    private lateinit var mmsProvider: RecordingMmsContentProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        smsProvider = Robolectric.setupContentProvider(RecordingSmsSearchContentProvider::class.java, "sms")
        mmsProvider = Robolectric.setupContentProvider(RecordingMmsContentProvider::class.java, "mms")
    }

    @Test
    fun `searchSmsMatchesForThread uses parameterized BODY LIKE ESCAPE minimal projection and zero MMS queries`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val repo = createRepository(dispatcher)

            smsProvider.addRow(
                id = 10L,
                threadId = 42L,
                address = "+15550001111",
                body = "Discount 50%_off\\promo applied",
                dateMs = 1_765_000_010_000L,
            )
            smsProvider.addRow(
                id = 11L,
                threadId = 42L,
                address = "+15550001111",
                body = "Discount 5000Xoff promo (must not match escaped wildcards)",
                dateMs = 1_765_000_011_000L,
            )
            smsProvider.addRow(
                id = 12L,
                threadId = 99L,
                address = "+15550002222",
                body = "Discount 50%_off\\promo in another thread",
                dateMs = 1_765_000_012_000L,
            )

            val page =
                repo.searchSmsMatchesForThread(
                    threadId = 42L,
                    fallbackAddress = "+15550001111",
                    query = "50%_off\\promo",
                    limit = 50,
                )

            assertEquals(listOf("sms:10"), page.matches.map { it.stableMessageId })
            assertFalse(page.hasMoreOlder)
            assertNull(page.nextCursor)
            assertEquals(0, mmsProvider.queryCount)
            assertEquals(1, smsProvider.recordedQueries.size)

            val recorded = smsProvider.recordedQueries.single()
            assertEquals(
                listOf(Telephony.Sms._ID, Telephony.Sms.DATE, Telephony.Sms.BODY),
                recorded.projection.toList(),
            )
            assertTrue(
                "Expected BODY LIKE ? ESCAPE '\\' selection, got: ${recorded.selection}",
                recorded.selection.contains("${Telephony.Sms.BODY} LIKE ? ESCAPE '\\'"),
            )
            assertTrue(
                "Expected escaped LIKE pattern in selectionArgs, got: ${recorded.selectionArgs.toList()}",
                recorded.selectionArgs.contains("%50\\%\\_off\\\\promo%"),
            )
        }

    @Test
    fun `searchSmsMatchesForThread respects keyset cursor pagination and access guard`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            smsProvider.addRow(
                id = 1L,
                threadId = 42L,
                address = "+15550001111",
                body = "Invoice January",
                dateMs = 1_765_000_001_000L,
            )
            smsProvider.addRow(
                id = 2L,
                threadId = 42L,
                address = "+15550001111",
                body = "Invoice February",
                dateMs = 1_765_000_002_000L,
            )
            smsProvider.addRow(
                id = 3L,
                threadId = 42L,
                address = "+15550001111",
                body = "Invoice March",
                dateMs = 1_765_000_003_000L,
            )

            // Guard blocks unauthorized access completely
            val unauthorizedRepo = createRepository(dispatcher, roleHeld = false)
            val blockedPage =
                unauthorizedRepo.searchSmsMatchesForThread(
                    threadId = 42L,
                    query = "Invoice",
                    limit = 10,
                )
            assertTrue(blockedPage.matches.isEmpty())
            assertEquals(0, smsProvider.recordedQueries.size)

            // Authorized paginated search
            val repo = createRepository(dispatcher, roleHeld = true)
            val page1 =
                repo.searchSmsMatchesForThread(
                    threadId = 42L,
                    query = "Invoice",
                    limit = 2,
                )
            assertEquals(listOf("sms:3", "sms:2"), page1.matches.map { it.stableMessageId })
            assertTrue(page1.hasMoreOlder)
            assertNotNull(page1.nextCursor)

            val page2 =
                repo.searchSmsMatchesForThread(
                    threadId = 42L,
                    query = "Invoice",
                    beforeCursor = page1.nextCursor,
                    limit = 2,
                )
            assertEquals(listOf("sms:1"), page2.matches.map { it.stableMessageId })
            assertFalse(page2.hasMoreOlder)
            assertNull(page2.nextCursor)
            assertEquals(0, mmsProvider.queryCount)
        }

    private fun createRepository(
        dispatcher: CoroutineDispatcher,
        roleHeld: Boolean = true,
    ): AndroidTelephonyThreadRepository {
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

                override fun isSmsRoleHeld(): Boolean = roleHeld

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        val guard = TelephonyAccessGuard(onboardingStore, roleController)
        val sorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit
            }
        return AndroidTelephonyThreadRepository(
            context = context,
            accessGuard = guard,
            backgroundInboxSorter = sorter,
            ioDispatcher = dispatcher,
        )
    }

    data class RecordedSmsQuery(
        val projection: Array<String>,
        val selection: String,
        val selectionArgs: Array<String>,
        val sortOrder: String?,
    )

    class RecordingSmsSearchContentProvider : ContentProvider() {
        private data class SmsRow(
            val id: Long,
            val threadId: Long,
            val address: String,
            val body: String,
            val dateMs: Long,
            val type: Int = Telephony.Sms.MESSAGE_TYPE_INBOX,
        )

        private val rows = mutableListOf<SmsRow>()
        val recordedQueries = mutableListOf<RecordedSmsQuery>()

        fun addRow(
            id: Long,
            threadId: Long,
            address: String,
            body: String,
            dateMs: Long,
        ) {
            rows += SmsRow(id = id, threadId = threadId, address = address, body = body, dateMs = dateMs)
        }

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val cols = projection?.map { it }?.toTypedArray() ?: AndroidTelephonyThreadRepository.SMS_SEARCH_MINIMAL_PROJECTION
            val sel = selection.orEmpty()
            val args = selectionArgs?.map { it }?.toTypedArray() ?: emptyArray()
            recordedQueries += RecordedSmsQuery(cols, sel, args, sortOrder)

            val threadIdArg = parseThreadIdArg(sel, args)
            val likePattern = args.firstOrNull { it.startsWith("%") && it.endsWith("%") }
            val filtered =
                rows
                    .filter { row -> matchesRow(row, threadIdArg, likePattern) }
                    .sortedWith(compareByDescending<SmsRow> { it.dateMs }.thenByDescending { it.id })

            val cursor = MatrixCursor(cols)
            for (row in filtered) {
                cursor.addRow(cols.map { col -> readColumnValue(row, col) })
            }
            return cursor
        }

        private fun parseThreadIdArg(
            selection: String,
            args: Array<String>,
        ): Long? =
            if (selection.contains("${Telephony.Sms.THREAD_ID} = ?") && args.isNotEmpty()) {
                args[0].toLongOrNull()
            } else {
                null
            }

        private fun matchesRow(
            row: SmsRow,
            threadIdArg: Long?,
            likePattern: String?,
        ): Boolean =
            (threadIdArg == null || row.threadId == threadIdArg) &&
                row.type != Telephony.Sms.MESSAGE_TYPE_DRAFT &&
                (likePattern == null || matchesEscapedLike(row.body, likePattern))

        private fun readColumnValue(
            row: SmsRow,
            col: String,
        ): Any? =
            when (col) {
                Telephony.Sms._ID -> row.id
                Telephony.Sms.THREAD_ID -> row.threadId
                Telephony.Sms.ADDRESS -> row.address
                Telephony.Sms.BODY -> row.body
                Telephony.Sms.DATE -> row.dateMs
                Telephony.Sms.TYPE -> row.type
                else -> null
            }

        private fun matchesEscapedLike(
            text: String,
            pattern: String,
        ): Boolean {
            val regexBuilder = StringBuilder("^")
            var idx = 0
            while (idx < pattern.length) {
                val ch = pattern[idx]
                when {
                    ch == '\\' && idx + 1 < pattern.length -> {
                        regexBuilder.append(Regex.escape(pattern[idx + 1].toString()))
                        idx += 2
                    }
                    ch == '%' -> {
                        regexBuilder.append(".*")
                        idx++
                    }
                    ch == '_' -> {
                        regexBuilder.append(".")
                        idx++
                    }
                    else -> {
                        regexBuilder.append(Regex.escape(ch.toString()))
                        idx++
                    }
                }
            }
            regexBuilder.append("$")
            return Regex(regexBuilder.toString(), setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).matches(text)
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

    class RecordingMmsContentProvider : ContentProvider() {
        var queryCount: Int = 0
            private set

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            queryCount++
            return MatrixCursor(arrayOf("_id"))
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
}
