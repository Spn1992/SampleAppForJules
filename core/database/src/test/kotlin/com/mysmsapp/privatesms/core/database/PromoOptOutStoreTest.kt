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
            assertEquals("SWIGGY", muteRecord!!.normalizedSenderKey)
            assertEquals("vm-swiggy-p", muteRecord.rawSender)
            assertEquals(PromoOptOutMode.LOCAL_PROMO_MUTE, muteRecord.mode)
            assertEquals(muteTimestamp, muteRecord.optedOutAtEpochMillis)
            assertNotNull(db.appMetadataDao().getByKey("promo_opt_out:SWIGGY"))
            assertNull(db.appMetadataDao().getByKey("promo_opt_out:VM-SWIGGY-P"))

            // Normalized lookup works regardless of casing/whitespace and across rotated TRAI prefixes
            assertTrue(store.isOptedOut("56161"))
            assertTrue(store.isOptedOut("VM-SWIGGY-P"))
            assertTrue(store.isOptedOut("AD-SWIGGY-P"))
            assertTrue(store.isOptedOut("VM-SWIGGY"))
            assertTrue(store.isOptedOut("SWIGGY"))
            assertTrue(store.isOptedOut("  vm-swiggy-p "))
            assertEquals(muteRecord, store.getOptOut("AD-SWIGGY-P"))
            assertEquals(muteRecord, store.observeOptOut("AD-SWIGGY-P").first())
            assertTrue(PromoOptOutStore.isSenderOptedOut(db.appMetadataDao(), "VM-SWIGGY-P"))
            assertTrue(PromoOptOutStore.isSenderOptedOut(db.appMetadataDao(), "AD-SWIGGY-P"))
            assertFalse(PromoOptOutStore.isSenderOptedOut(db.appMetadataDao(), "AX-HDFCBK-S"))
            assertFalse(PromoOptOutStore.isSenderOptedOut(null, "VM-SWIGGY-P"))

            // Reactive flows reflect persisted records under canonical keys
            assertEquals(stopRecord, store.observeOptOut("56161").first())
            val allOptOuts = store.observeAllOptOuts().first()
            assertEquals(2, allOptOuts.size)
            assertEquals(stopRecord, allOptOuts["56161"])
            assertEquals(muteRecord, allOptOuts["SWIGGY"])

            // Undo clears opt-out cleanly across rotated prefix without affecting other opted-out senders
            store.clearOptOut("AD-SWIGGY-P")
            assertNull(store.getOptOut("VM-SWIGGY-P"))
            assertNull(store.getOptOut("AD-SWIGGY-P"))
            assertFalse(store.isOptedOut("VM-SWIGGY-P"))
            assertNull(store.observeOptOut("AD-SWIGGY-P").first())
            assertTrue(store.isOptedOut("56161"))
        }

    @Test
    fun `legacy prefixed promo_opt_out rows match rotated TRAI prefixes and are cleaned up on clearOptOut`() =
        runTest {
            val legacyTimestamp = 1_766_000_120_000L
            db.appMetadataDao().upsertValue(
                key = "promo_opt_out:VM-SWIGGY-P",
                value = """{"rawSender":"VM-SWIGGY-P","mode":"LOCAL_PROMO_MUTE","optedOutAtEpochMillis":$legacyTimestamp}""",
                nowMillis = legacyTimestamp,
            )
            db.appMetadataDao().upsertValue(
                key = "promo_opt_out:56161",
                value = """{"rawSender":"56161","mode":"STOP_SMS_SENT","optedOutAtEpochMillis":$legacyTimestamp}""",
                nowMillis = legacyTimestamp,
            )

            // Fallback reads match rotated prefix AD-SWIGGY-P and expose canonical key SWIGGY
            assertTrue(PromoOptOutStore.isSenderOptedOut(db.appMetadataDao(), "AD-SWIGGY-P"))
            val fetched = store.getOptOut("AD-SWIGGY-P")
            assertNotNull(fetched)
            assertEquals("SWIGGY", fetched!!.normalizedSenderKey)
            assertEquals("VM-SWIGGY-P", fetched.rawSender)
            assertEquals(PromoOptOutMode.LOCAL_PROMO_MUTE, fetched.mode)
            assertEquals(legacyTimestamp, fetched.optedOutAtEpochMillis)

            assertEquals(fetched, store.observeOptOut("AD-SWIGGY-P").first())

            val allOptOuts = store.observeAllOptOuts().first()
            assertEquals(2, allOptOuts.size)
            assertEquals(fetched, allOptOuts["SWIGGY"])
            assertNotNull(allOptOuts["56161"])

            // clearOptOut removes legacy row as well as canonical key
            store.clearOptOut("AD-SWIGGY-P")
            assertNull(db.appMetadataDao().getByKey("promo_opt_out:VM-SWIGGY-P"))
            assertNull(db.appMetadataDao().getByKey("promo_opt_out:SWIGGY"))
            assertFalse(PromoOptOutStore.isSenderOptedOut(db.appMetadataDao(), "AD-SWIGGY-P"))
            assertNull(store.getOptOut("AD-SWIGGY-P"))
            assertNull(store.observeOptOut("AD-SWIGGY-P").first())
            assertTrue(store.isOptedOut("56161"))
        }

    @Test
    fun `recordOptOut removes stale legacy prefixed rows for the same TRAI entity`() =
        runTest {
            val oldTimestamp = 1_766_000_100_000L
            val newTimestamp = 1_766_000_200_000L
            db.appMetadataDao().upsertValue(
                key = "promo_opt_out:VM-SWIGGY-P",
                value = """{"rawSender":"VM-SWIGGY-P","mode":"LOCAL_PROMO_MUTE","optedOutAtEpochMillis":$oldTimestamp}""",
                nowMillis = oldTimestamp,
            )

            store.recordOptOut(
                senderAddress = "AD-SWIGGY-P",
                mode = PromoOptOutMode.LOCAL_PROMO_MUTE,
                nowMillis = newTimestamp,
            )

            assertNull(db.appMetadataDao().getByKey("promo_opt_out:VM-SWIGGY-P"))
            assertNotNull(db.appMetadataDao().getByKey("promo_opt_out:SWIGGY"))
            assertEquals(newTimestamp, store.getOptOut("VM-SWIGGY-P")?.optedOutAtEpochMillis)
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
