package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.PromoOptOutMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class PromoOptOutStoreTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var store: PromoOptOutStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        store = PromoOptOutStore(db.appMetadataDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `recordOptOut persists STOP_SMS_SENT and LOCAL_PROMO_MUTE with timestamps and supports undo`() =
        runTest {
            val stopTimestamp = 1_766_000_000_000L
            val muteTimestamp = 1_766_000_060_000L

            val stopRecord =
                store.recordOptOut(
                    senderAddress = " 56161 ",
                    mode = PromoOptOutMode.STOP_SMS_SENT,
                    nowMillis = stopTimestamp,
                )
            assertNotNull(stopRecord)
            assertEquals("56161", stopRecord!!.normalizedSenderKey)
            assertEquals(PromoOptOutMode.STOP_SMS_SENT, stopRecord.mode)
            assertEquals(stopTimestamp, stopRecord.optedOutAtEpochMillis)

            val muteRecord =
                store.recordOptOut(
                    senderAddress = "vm-swiggy-p",
                    mode = PromoOptOutMode.LOCAL_PROMO_MUTE,
                    nowMillis = muteTimestamp,
                )
            assertNotNull(muteRecord)
            assertEquals("VM-SWIGGY-P", muteRecord!!.normalizedSenderKey)
            assertEquals(PromoOptOutMode.LOCAL_PROMO_MUTE, muteRecord.mode)
            assertEquals(muteTimestamp, muteRecord.optedOutAtEpochMillis)

            // Normalized lookup works regardless of casing/whitespace
            assertTrue(store.isOptedOut("56161"))
            assertTrue(store.isOptedOut("VM-SWIGGY-P"))
            assertTrue(store.isOptedOut("  vm-swiggy-p "))
            assertTrue(PromoOptOutStore.isSenderOptedOut(db.appMetadataDao(), "VM-SWIGGY-P"))
            assertFalse(PromoOptOutStore.isSenderOptedOut(db.appMetadataDao(), "AX-HDFCBK-S"))
            assertFalse(PromoOptOutStore.isSenderOptedOut(null, "VM-SWIGGY-P"))

            // Reactive flows reflect persisted records
            assertEquals(stopRecord, store.observeOptOut("56161").first())
            val allOptOuts = store.observeAllOptOuts().first()
            assertEquals(2, allOptOuts.size)
            assertEquals(stopRecord, allOptOuts["56161"])
            assertEquals(muteRecord, allOptOuts["VM-SWIGGY-P"])

            // Undo clears opt-out cleanly without affecting other opted-out senders
            store.clearOptOut("vm-swiggy-p")
            assertNull(store.getOptOut("VM-SWIGGY-P"))
            assertFalse(store.isOptedOut("VM-SWIGGY-P"))
            assertNull(store.observeOptOut("VM-SWIGGY-P").first())
            assertTrue(store.isOptedOut("56161"))
        }

    @Test
    fun `blank sender addresses are safely ignored`() =
        runTest {
            assertNull(store.recordOptOut("   ", PromoOptOutMode.LOCAL_PROMO_MUTE))
            assertNull(store.getOptOut("   "))
            assertFalse(store.isOptedOut(""))
            assertNull(store.observeOptOut("").first())
        }
}
