package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.PromoOptOutMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class PromoOptOutStoreResilienceTest {
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `observeOptOut hydrates and canonicalizes legacy rows without calling getByKey`() =
        runTest {
            val dao = db.appMetadataDao()
            dao.upsert(
                AppMetadataEntity(
                    metadataKey = "promo_opt_out:VM-SWIGGY-P",
                    metadataValue = """{"rawSender":"VM-SWIGGY-P","mode":"LOCAL_PROMO_MUTE","optedOutAtEpochMillis":1500}""",
                    createdAtEpochMillis = 1_500L,
                    updatedAtEpochMillis = 1_500L,
                ),
            )
            val countingDao = GetByKeyCountingDao(dao)
            val store = PromoOptOutStore(countingDao)

            val observed = store.observeOptOut("AD-SWIGGY-P").first()
            assertNotNull(observed)
            assertEquals("SWIGGY", observed!!.normalizedSenderKey)
            assertEquals("VM-SWIGGY-P", observed.rawSender)
            assertEquals(PromoOptOutMode.LOCAL_PROMO_MUTE, observed.mode)
            assertEquals("observeOptOut must not call getByKey during hydration/canonicalization", 0, countingDao.getByKeyCalls.get())
            assertNotNull(dao.getByKey("promo_opt_out:SWIGGY"))
            assertNull(dao.getByKey("promo_opt_out:VM-SWIGGY-P"))
            assertNotNull(dao.getByKey(PromoOptOutStore.CANONICALIZATION_MARKER_KEY))
        }

    @Test
    fun `observeOptOut and getOptOut survive DAO write failures during legacy canonicalization`() =
        runTest {
            val dao = db.appMetadataDao()
            dao.upsert(
                AppMetadataEntity(
                    metadataKey = "promo_opt_out:VM-SWIGGY-P",
                    metadataValue = """{"rawSender":"VM-SWIGGY-P","mode":"LOCAL_PROMO_MUTE","optedOutAtEpochMillis":2500}""",
                    createdAtEpochMillis = 2_500L,
                    updatedAtEpochMillis = 2_500L,
                ),
            )
            val failingWriteDao = WriteFailingAppMetadataDao(dao)
            val store = PromoOptOutStore(failingWriteDao)

            val observed = store.observeOptOut("AD-SWIGGY-P").first()
            assertNotNull(observed)
            assertEquals("SWIGGY", observed!!.normalizedSenderKey)
            assertEquals(2_500L, observed.optedOutAtEpochMillis)

            val fetched = store.getOptOut("BX-SWIGGY-P")
            assertEquals(observed, fetched)
            assertNull(
                "Canonicalization marker must not be persisted when row migration failed",
                dao.getByKey(PromoOptOutStore.CANONICALIZATION_MARKER_KEY),
            )
        }

    @Test
    fun `observeOptOut survives marker write failure on empty database`() =
        runTest {
            val failingWriteDao = WriteFailingAppMetadataDao(db.appMetadataDao())
            val store = PromoOptOutStore(failingWriteDao)

            assertNull(store.observeOptOut("AD-UNKNOWN-P").first())
            assertNull(store.getOptOut("AD-UNKNOWN-P"))
        }

    private class GetByKeyCountingDao(
        private val delegate: AppMetadataDao,
    ) : AppMetadataDao by delegate {
        val getByKeyCalls = AtomicInteger(0)

        override suspend fun getByKey(key: String): AppMetadataEntity? {
            getByKeyCalls.incrementAndGet()
            return delegate.getByKey(key)
        }
    }

    private class WriteFailingAppMetadataDao(
        private val delegate: AppMetadataDao,
    ) : AppMetadataDao by delegate {
        override suspend fun upsert(entity: AppMetadataEntity) {
            error("disk full")
        }

        override suspend fun upsertValue(
            key: String,
            value: String,
            nowMillis: Long,
        ) {
            error("disk full")
        }

        override suspend fun upsertAll(entities: List<AppMetadataEntity>) {
            error("disk full")
        }

        override suspend fun deleteByKey(key: String) {
            error("disk full")
        }

        override suspend fun deleteByKeys(keys: List<String>) {
            error("disk full")
        }

        override fun observeByKey(key: String): Flow<AppMetadataEntity?> = delegate.observeByKey(key)
    }
}
