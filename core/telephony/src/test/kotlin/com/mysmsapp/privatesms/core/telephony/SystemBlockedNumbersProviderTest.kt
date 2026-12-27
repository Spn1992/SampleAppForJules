package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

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
