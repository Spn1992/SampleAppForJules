package com.mysmsapp.privatesms.core.telephony

import android.content.ContentProvider
import android.content.ContentProviderOperation
import android.content.ContentProviderResult
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.OperationApplicationException
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.BlockedNumberContract
import android.provider.BlockedNumberContract.BlockedNumbers
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SystemBlockedNumbersProviderTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun `returns SMS_ROLE_NOT_HELD and skips provider calls when ROLE_SMS is not held`() =
        runTest {
            var queried = false
            var inserted = false
            var deleted = false
            val provider =
                AndroidSystemBlockedNumbersProvider(
                    context = context,
                    smsRoleController = FakeSmsRoleController(held = false),
                    canCurrentUserBlock = { true },
                    queryEntries = {
                        queried = true
                        emptyList()
                    },
                    insertBlockedNumber = { _, _ -> inserted = true },
                    deleteBlockedNumber = { _, _ -> deleted = true },
                )

            assertFalse(provider.isAvailable())
            assertEquals(SystemBlocklistUnavailableReason.SMS_ROLE_NOT_HELD, provider.unavailableReason())
            assertEquals(
                SystemBlocklistReadResult.Unavailable(SystemBlocklistUnavailableReason.SMS_ROLE_NOT_HELD),
                provider.queryBlockedNumbers(),
            )
            assertEquals(
                SystemBlocklistWriteResult.Unavailable(SystemBlocklistUnavailableReason.SMS_ROLE_NOT_HELD),
                provider.blockNumber("+919876543210"),
            )
            assertEquals(
                SystemBlocklistWriteResult.Unavailable(SystemBlocklistUnavailableReason.SMS_ROLE_NOT_HELD),
                provider.unblockNumber("+919876543210"),
            )
            assertFalse(queried)
            assertFalse(inserted)
            assertFalse(deleted)
        }

    @Test
    fun `returns USER_CANNOT_BLOCK for secondary user profiles`() =
        runTest {
            val provider =
                AndroidSystemBlockedNumbersProvider(
                    context = context,
                    smsRoleController = FakeSmsRoleController(held = true),
                    canCurrentUserBlock = { false },
                    queryEntries = { emptyList() },
                    insertBlockedNumber = { _, _ -> },
                    deleteBlockedNumber = { _, _ -> },
                )

            assertFalse(provider.isAvailable())
            assertEquals(SystemBlocklistUnavailableReason.USER_CANNOT_BLOCK, provider.unavailableReason())
            assertEquals(
                SystemBlocklistReadResult.Unavailable(SystemBlocklistUnavailableReason.USER_CANNOT_BLOCK),
                provider.queryBlockedNumbers(),
            )
            assertEquals(
                SystemBlocklistWriteResult.Unavailable(SystemBlocklistUnavailableReason.USER_CANNOT_BLOCK),
                provider.blockNumber("+15551234567"),
            )
        }

    @Test
    fun `maps SecurityException from check query insert and delete to SECURITY_EXCEPTION`() =
        runTest {
            val checkDenied =
                AndroidSystemBlockedNumbersProvider(
                    context = context,
                    smsRoleController = FakeSmsRoleController(held = true),
                    canCurrentUserBlock = { throw SecurityException("denied") },
                    queryEntries = { emptyList() },
                    insertBlockedNumber = { _, _ -> },
                    deleteBlockedNumber = { _, _ -> },
                )
            assertEquals(SystemBlocklistUnavailableReason.SECURITY_EXCEPTION, checkDenied.unavailableReason())

            val opsDenied =
                AndroidSystemBlockedNumbersProvider(
                    context = context,
                    smsRoleController = FakeSmsRoleController(held = true),
                    canCurrentUserBlock = { true },
                    queryEntries = { throw SecurityException("query denied") },
                    insertBlockedNumber = { _, _ -> throw SecurityException("insert denied") },
                    deleteBlockedNumber = { _, _ -> throw SecurityException("delete denied") },
                )
            assertEquals(
                SystemBlocklistReadResult.Unavailable(SystemBlocklistUnavailableReason.SECURITY_EXCEPTION),
                opsDenied.queryBlockedNumbers(),
            )
            assertEquals(
                SystemBlocklistWriteResult.Unavailable(SystemBlocklistUnavailableReason.SECURITY_EXCEPTION),
                opsDenied.blockNumber("+919876543210"),
            )
            assertEquals(
                SystemBlocklistWriteResult.Unavailable(SystemBlocklistUnavailableReason.SECURITY_EXCEPTION),
                opsDenied.unblockNumber("+919876543210"),
            )
        }

    @Test
    fun `queries inserts and deletes when role is held and user can block`() =
        runTest {
            val blocked = mutableListOf<String>()
            val unblocked = mutableListOf<String>()
            val expectedEntries =
                listOf(
                    SystemBlockedNumberEntry(originalNumber = "9876543210", e164Number = "+919876543210"),
                )
            val provider =
                AndroidSystemBlockedNumbersProvider(
                    context = context,
                    smsRoleController = FakeSmsRoleController(held = true),
                    canCurrentUserBlock = { true },
                    queryEntries = { expectedEntries },
                    insertBlockedNumber = { _, number -> blocked.add(number) },
                    deleteBlockedNumber = { _, number -> unblocked.add(number) },
                )

            assertTrue(provider.isAvailable())
            assertNull(provider.unavailableReason())
            assertEquals(SystemBlocklistReadResult.Success(expectedEntries), provider.queryBlockedNumbers())
            assertEquals(SystemBlocklistWriteResult.Applied, provider.blockNumber(" +919876543210 "))
            assertEquals(SystemBlocklistWriteResult.Applied, provider.unblockNumber(" +919876543210 "))
            assertEquals(SystemBlocklistWriteResult.Applied, provider.blockNumber("   "))
            assertEquals(listOf("+919876543210"), blocked)
            assertEquals(listOf("+919876543210"), unblocked)
        }

    @Test
    fun `maps unexpected provider RuntimeException to PROVIDER_ERROR`() =
        runTest {
            val provider =
                AndroidSystemBlockedNumbersProvider(
                    context = context,
                    smsRoleController = FakeSmsRoleController(held = true),
                    canCurrentUserBlock = { true },
                    queryEntries = { throw IllegalStateException("provider unavailable") },
                    insertBlockedNumber = { _, _ -> },
                    deleteBlockedNumber = { _, _ -> },
                )

            assertEquals(
                SystemBlocklistReadResult.Unavailable(SystemBlocklistUnavailableReason.PROVIDER_ERROR),
                provider.queryBlockedNumbers(),
            )
        }

    @Test
    fun `blockNumbers checks availability once reuses snapshot and chunks bulkInsert`() =
        runTest {
            var canBlockChecks = 0
            var queryCalls = 0
            val bulkChunks = mutableListOf<List<String>>()
            val singleInserts = mutableListOf<String>()
            val provider =
                AndroidSystemBlockedNumbersProvider(
                    context = context,
                    smsRoleController = FakeSmsRoleController(held = true),
                    ops =
                        SystemBlockedNumbersProviderOps(
                            canCurrentUserBlock = {
                                canBlockChecks++
                                true
                            },
                            queryEntries = {
                                queryCalls++
                                listOf(SystemBlockedNumberEntry(originalNumber = "+15550000001", e164Number = "+15550000001"))
                            },
                            insertBlockedNumber = { _, number -> singleInserts.add(number) },
                        ),
                    batchOps =
                        SystemBlockedNumbersProviderBatchOps(
                            bulkInsertBlockedNumbers = { _, chunk ->
                                bulkChunks.add(chunk)
                                chunk.size
                            },
                        ),
                )

            val fiftyNumbers = (1..50).map { i -> "+1555000${i.toString().padStart(4, '0')}" }
            val resultWithQuery = provider.blockNumbers(fiftyNumbers)
            assertEquals(SystemBlocklistBatchWriteResult(appliedCount = 50, failedCount = 0), resultWithQuery)
            assertEquals(1, canBlockChecks)
            assertEquals(1, queryCalls)
            assertEquals(1, bulkChunks.size)
            assertEquals(49, bulkChunks.single().size)
            assertTrue(singleInserts.isEmpty())

            // Reusing an existing snapshot skips queryEntries completely and chunks at 100 rows.
            bulkChunks.clear()
            val twoHundredFifty = (1..250).map { i -> "+1555100${i.toString().padStart(4, '0')}" }
            val snapshot = listOf(SystemBlockedNumberEntry(originalNumber = "+15551000001", e164Number = "+15551000001"))
            val resultWithSnapshot = provider.blockNumbers(twoHundredFifty, existingSnapshot = snapshot)
            assertEquals(SystemBlocklistBatchWriteResult(appliedCount = 250, failedCount = 0), resultWithSnapshot)
            assertEquals(2, canBlockChecks)
            assertEquals(1, queryCalls)
            assertEquals(listOf(100, 100, 49), bulkChunks.map { it.size })
        }

    @Test
    fun `unblockNumbers checks availability once skips absent rows and chunks applyBatch`() =
        runTest {
            var canBlockChecks = 0
            var queryRowCalls = 0
            val batchDeleteChunks = mutableListOf<List<Long>>()
            val singleDeletes = mutableListOf<String>()
            val existingRows =
                (1..40).map { i ->
                    val number = "+1555200${i.toString().padStart(4, '0')}"
                    SystemBlockedNumberRow(
                        rowId = i.toLong(),
                        entry = SystemBlockedNumberEntry(originalNumber = number, e164Number = number),
                    )
                }
            val provider =
                AndroidSystemBlockedNumbersProvider(
                    context = context,
                    smsRoleController = FakeSmsRoleController(held = true),
                    ops =
                        SystemBlockedNumbersProviderOps(
                            canCurrentUserBlock = {
                                canBlockChecks++
                                true
                            },
                            deleteBlockedNumber = { _, number -> singleDeletes.add(number) },
                        ),
                    batchOps =
                        SystemBlockedNumbersProviderBatchOps(
                            queryRows = {
                                queryRowCalls++
                                existingRows
                            },
                            batchDeleteBlockedRowIds = { _, rowIds -> batchDeleteChunks.add(rowIds) },
                        ),
                )

            val fiftyNumbers = (1..50).map { i -> "+1555200${i.toString().padStart(4, '0')}" }
            val result = provider.unblockNumbers(fiftyNumbers)
            assertEquals(SystemBlocklistBatchWriteResult(appliedCount = 50, failedCount = 0), result)
            assertEquals(1, canBlockChecks)
            assertEquals(1, queryRowCalls)
            assertEquals(1, batchDeleteChunks.size)
            assertEquals(40, batchDeleteChunks.single().size)
            assertTrue(singleDeletes.isEmpty())
        }

    @Test
    fun `falls back to single-row writes on OEM bulkInsert and applyBatch exceptions without rechecking availability`() =
        runTest {
            var canBlockChecks = 0
            val fallbackInserts = mutableListOf<String>()
            val fallbackDeletes = mutableListOf<String>()
            val provider =
                AndroidSystemBlockedNumbersProvider(
                    context = context,
                    smsRoleController = FakeSmsRoleController(held = true),
                    ops =
                        SystemBlockedNumbersProviderOps(
                            canCurrentUserBlock = {
                                canBlockChecks++
                                true
                            },
                            queryEntries = { emptyList() },
                            insertBlockedNumber = { _, number -> fallbackInserts.add(number) },
                            deleteBlockedNumber = { _, number -> fallbackDeletes.add(number) },
                        ),
                    batchOps =
                        SystemBlockedNumbersProviderBatchOps(
                            queryRows = {
                                listOf(
                                    SystemBlockedNumberRow(
                                        rowId = 10L,
                                        entry = SystemBlockedNumberEntry("+15553000001", "+15553000001"),
                                    ),
                                    SystemBlockedNumberRow(
                                        rowId = 11L,
                                        entry = SystemBlockedNumberEntry("+15553000002", "+15553000002"),
                                    ),
                                )
                            },
                            bulkInsertBlockedNumbers = { _, _ -> throw UnsupportedOperationException("OEM bulkInsert unsupported") },
                            batchDeleteBlockedRowIds = { _, _ -> throw OperationApplicationException("OEM applyBatch failed") },
                        ),
                )

            val blockResult = provider.blockNumbers(listOf("+15553000001", "+15553000002"))
            assertEquals(SystemBlocklistBatchWriteResult(appliedCount = 2, failedCount = 0), blockResult)
            assertEquals(listOf("+15553000001", "+15553000002"), fallbackInserts)
            assertEquals(1, canBlockChecks)

            val unblockResult = provider.unblockNumbers(listOf("+15553000001", "+15553000002"))
            assertEquals(SystemBlocklistBatchWriteResult(appliedCount = 2, failedCount = 0), unblockResult)
            assertEquals(listOf("+15553000001", "+15553000002"), fallbackDeletes)
            assertEquals(2, canBlockChecks)
        }

    @Test
    fun `contentResolver bulkInsert and applyBatch execute batched IPCs against BlockedNumberContract authority`() =
        runTest {
            val contentProvider =
                Robolectric
                    .buildContentProvider(FakeBlockedNumberContentProvider::class.java)
                    .create(BlockedNumberContract.AUTHORITY)
                    .get()
            var canBlockChecks = 0
            val provider =
                AndroidSystemBlockedNumbersProvider(
                    context = context,
                    smsRoleController = FakeSmsRoleController(held = true),
                    ops =
                        SystemBlockedNumbersProviderOps(
                            canCurrentUserBlock = {
                                canBlockChecks++
                                true
                            },
                        ),
                )

            val numbers = (1..50).map { i -> "+1555400${i.toString().padStart(4, '0')}" }
            val blockResult = provider.blockNumbers(numbers)
            assertEquals(SystemBlocklistBatchWriteResult(appliedCount = 50, failedCount = 0), blockResult)
            assertEquals(1, canBlockChecks)
            assertEquals(1, contentProvider.bulkInsertCalls)
            assertEquals(50, contentProvider.storedRows.size)

            val unblockResult = provider.unblockNumbers(numbers)
            assertEquals(SystemBlocklistBatchWriteResult(appliedCount = 50, failedCount = 0), unblockResult)
            assertEquals(2, canBlockChecks)
            assertEquals(1, contentProvider.applyBatchCalls)
            assertTrue(contentProvider.storedRows.isEmpty())
        }

    @Test
    fun `UnavailableSystemBlockedNumbersProvider returns SMS_ROLE_NOT_HELD for non-empty batch calls`() =
        runTest {
            assertEquals(
                SystemBlocklistBatchWriteResult(appliedCount = 0, failedCount = 0),
                UnavailableSystemBlockedNumbersProvider.blockNumbers(emptyList()),
            )
            assertEquals(
                SystemBlocklistBatchWriteResult(
                    appliedCount = 0,
                    failedCount = 2,
                    firstFailureReason = SystemBlocklistUnavailableReason.SMS_ROLE_NOT_HELD,
                ),
                UnavailableSystemBlockedNumbersProvider.blockNumbers(listOf("+15550001111", "+15550002222")),
            )
            assertEquals(
                SystemBlocklistBatchWriteResult(
                    appliedCount = 0,
                    failedCount = 2,
                    firstFailureReason = SystemBlocklistUnavailableReason.SMS_ROLE_NOT_HELD,
                ),
                UnavailableSystemBlockedNumbersProvider.unblockNumbers(listOf("+15550001111", "+15550002222")),
            )
        }

    @Test
    fun `offloads queryBlockedNumbers blockNumber and unblockNumber IPC onto ioDispatcher`() =
        runTest {
            val ioExecutor =
                Executors.newSingleThreadExecutor { runnable ->
                    Thread(runnable, "test-system-blocklist-io")
                }
            try {
                val canBlockThreads = mutableListOf<String>()
                val queryThread = AtomicReference<String?>()
                val insertThread = AtomicReference<String?>()
                val deleteThread = AtomicReference<String?>()
                val provider =
                    AndroidSystemBlockedNumbersProvider(
                        context = context,
                        smsRoleController = FakeSmsRoleController(held = true),
                        canCurrentUserBlock = {
                            canBlockThreads.add(Thread.currentThread().name)
                            true
                        },
                        queryEntries = {
                            queryThread.set(Thread.currentThread().name)
                            emptyList()
                        },
                        insertBlockedNumber = { _, _ -> insertThread.set(Thread.currentThread().name) },
                        deleteBlockedNumber = { _, _ -> deleteThread.set(Thread.currentThread().name) },
                        ioDispatcher = ioExecutor.asCoroutineDispatcher(),
                    )

                assertEquals(SystemBlocklistReadResult.Success(emptyList()), provider.queryBlockedNumbers())
                assertEquals(SystemBlocklistWriteResult.Applied, provider.blockNumber("+919876543210"))
                assertEquals(SystemBlocklistWriteResult.Applied, provider.unblockNumber("+919876543210"))

                assertEquals(3, canBlockThreads.size)
                assertTrue(canBlockThreads.all { it.startsWith("test-system-blocklist-io") })
                assertTrue(queryThread.get()?.startsWith("test-system-blocklist-io") == true)
                assertTrue(insertThread.get()?.startsWith("test-system-blocklist-io") == true)
                assertTrue(deleteThread.get()?.startsWith("test-system-blocklist-io") == true)
            } finally {
                ioExecutor.shutdownNow()
            }
        }

    @Test
    fun `blank numbers short-circuit before dispatching onto ioDispatcher`() =
        runTest {
            val dispatchCount = AtomicInteger(0)
            val countingDispatcher =
                object : CoroutineDispatcher() {
                    override fun dispatch(
                        context: CoroutineContext,
                        block: Runnable,
                    ) {
                        dispatchCount.incrementAndGet()
                        block.run()
                    }
                }
            val provider =
                AndroidSystemBlockedNumbersProvider(
                    context = context,
                    smsRoleController = FakeSmsRoleController(held = true),
                    canCurrentUserBlock = { true },
                    queryEntries = { emptyList() },
                    insertBlockedNumber = { _, _ -> fail("insert should not be called for blank number") },
                    deleteBlockedNumber = { _, _ -> fail("delete should not be called for blank number") },
                    ioDispatcher = countingDispatcher,
                )

            assertEquals(SystemBlocklistWriteResult.Applied, provider.blockNumber("   "))
            assertEquals(SystemBlocklistWriteResult.Applied, provider.unblockNumber("   "))
            assertEquals(
                SystemBlocklistBatchWriteResult(appliedCount = 0, failedCount = 0),
                provider.blockNumbers(listOf(" ", "")),
            )
            assertEquals(
                SystemBlocklistBatchWriteResult(appliedCount = 0, failedCount = 0),
                provider.unblockNumbers(listOf(" ", "")),
            )
            assertEquals(0, dispatchCount.get())
        }

    @Test
    fun `propagates CancellationException from IPC callbacks without mapping to PROVIDER_ERROR`() =
        runTest {
            val provider =
                AndroidSystemBlockedNumbersProvider(
                    context = context,
                    smsRoleController = FakeSmsRoleController(held = true),
                    canCurrentUserBlock = { true },
                    queryEntries = { throw CancellationException("query cancelled") },
                    insertBlockedNumber = { _, _ -> throw CancellationException("insert cancelled") },
                    deleteBlockedNumber = { _, _ -> throw CancellationException("delete cancelled") },
                )

            try {
                provider.queryBlockedNumbers()
                fail("Expected CancellationException from queryBlockedNumbers")
            } catch (_: CancellationException) {
                // Expected
            }

            try {
                provider.blockNumber("+919876543210")
                fail("Expected CancellationException from blockNumber")
            } catch (_: CancellationException) {
                // Expected
            }

            try {
                provider.unblockNumber("+919876543210")
                fail("Expected CancellationException from unblockNumber")
            } catch (_: CancellationException) {
                // Expected
            }
        }

    class FakeBlockedNumberContentProvider : ContentProvider() {
        val storedRows = LinkedHashMap<Long, String>()
        var nextId = 1L
        var bulkInsertCalls = 0
        var applyBatchCalls = 0

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val cols =
                projection ?: arrayOf(
                    BlockedNumbers.COLUMN_ID,
                    BlockedNumbers.COLUMN_ORIGINAL_NUMBER,
                    BlockedNumbers.COLUMN_E164_NUMBER,
                )
            val cursor = MatrixCursor(cols)
            for ((id, number) in storedRows) {
                val row =
                    cols.map { col ->
                        when (col) {
                            BlockedNumbers.COLUMN_ID -> id
                            BlockedNumbers.COLUMN_ORIGINAL_NUMBER -> number
                            BlockedNumbers.COLUMN_E164_NUMBER -> number
                            else -> null
                        }
                    }
                cursor.addRow(row)
            }
            return cursor
        }

        override fun bulkInsert(
            uri: Uri,
            values: Array<out ContentValues>,
        ): Int {
            bulkInsertCalls++
            for (cv in values) {
                val number = cv.getAsString(BlockedNumbers.COLUMN_ORIGINAL_NUMBER) ?: continue
                storedRows[nextId++] = number
            }
            return values.size
        }

        override fun applyBatch(operations: ArrayList<ContentProviderOperation>): Array<ContentProviderResult> {
            applyBatchCalls++
            return Array(operations.size) { index ->
                val op = operations[index]
                val deleted = delete(op.uri, null, null)
                ContentProviderResult(deleted)
            }
        }

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = null

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            val id = uri.lastPathSegment?.toLongOrNull() ?: return 0
            return if (storedRows.remove(id) != null) 1 else 0
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun getType(uri: Uri): String? = null
    }

    private class FakeSmsRoleController(
        private val held: Boolean,
    ) : SmsRoleController {
        override val sdkInt: Int = 34
        override val packageName: String = "com.mysmsapp.privatesms"

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = held

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent()

        override fun createAppInfoSettingsIntent(): Intent = Intent()
    }
}
