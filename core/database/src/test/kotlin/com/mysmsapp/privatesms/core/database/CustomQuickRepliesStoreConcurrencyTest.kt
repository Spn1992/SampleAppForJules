package com.mysmsapp.privatesms.core.database

import com.mysmsapp.privatesms.core.common.QuickReplyDefaults
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CustomQuickRepliesStoreConcurrencyTest {
    @Test
    fun `concurrent addTemplate calls preserve every template without lost updates`() =
        runTest {
            val dao = DelayedAppMetadataDao(readDelayMs = 15L, writeDelayMs = 15L)
            dao.seed(CustomQuickRepliesStore.encodeTemplates(listOf("Base")))
            val store = CustomQuickRepliesStore(dao)

            val additions = (1..6).map { index -> "Reply $index" }
            val results =
                additions
                    .mapIndexed { index, text ->
                        async { store.addTemplate(rawText = text, nowMillis = 100L + index) }
                    }.awaitAll()

            assertTrue(results.all { it.isSuccess })
            val finalTemplates = store.getTemplates()
            assertEquals(listOf("Base") + additions, finalTemplates)
            assertEquals(1, dao.maxConcurrentMutations)
        }

    @Test
    fun `overlapping add update reorder delete and reset serialize with zero lost updates`() =
        runTest {
            val dao = DelayedAppMetadataDao(readDelayMs = 10L, writeDelayMs = 10L)
            dao.seed(CustomQuickRepliesStore.encodeTemplates(listOf("Alpha", "Beta", "Gamma")))
            val store = CustomQuickRepliesStore(dao)

            val updateJob = async { store.updateTemplate(index = 0, rawText = "Alpha Edited", nowMillis = 10L) }
            val addJob = async { store.addTemplate(rawText = "Delta", nowMillis = 20L) }
            val reorderJob = async { store.reorderTemplate(fromIndex = 3, toIndex = 0, nowMillis = 30L) }
            val deleteJob = async { store.deleteTemplate(index = 2, nowMillis = 40L) }

            assertTrue(updateJob.await().isSuccess)
            assertTrue(addJob.await().isSuccess)
            assertTrue(reorderJob.await().isSuccess)
            assertEquals(listOf("Delta", "Alpha Edited", "Gamma"), deleteJob.await())
            assertEquals(listOf("Delta", "Alpha Edited", "Gamma"), store.getTemplates())

            val resetJob = async { store.resetToDefaults() }
            val postResetAddJob = async { store.addTemplate(rawText = "Post Reset", nowMillis = 50L) }
            assertEquals(QuickReplyDefaults.DEFAULT_TEMPLATES, resetJob.await())
            val postResetResult = postResetAddJob.await()
            assertTrue(postResetResult.isSuccess)
            assertEquals(QuickReplyDefaults.DEFAULT_TEMPLATES + "Post Reset", store.getTemplates())
        }

    @Test
    fun `canceling a queued mutation waiting for mutex leaves persisted templates intact`() =
        runTest {
            val firstWriteStarted = CompletableDeferred<Unit>()
            val releaseFirstWrite = CompletableDeferred<Unit>()
            val dao =
                DelayedAppMetadataDao(
                    readDelayMs = 5L,
                    writeDelayMs = 5L,
                    onFirstUpsert = {
                        firstWriteStarted.complete(Unit)
                        releaseFirstWrite.await()
                    },
                )
            dao.seed(CustomQuickRepliesStore.encodeTemplates(listOf("Base")))
            val store = CustomQuickRepliesStore(dao)

            val firstJob = launch { store.addTemplate(rawText = "First", nowMillis = 1L) }
            firstWriteStarted.await()

            val canceledJob = launch { store.addTemplate(rawText = "Canceled", nowMillis = 2L) }
            delay(1L)
            canceledJob.cancel()

            releaseFirstWrite.complete(Unit)
            firstJob.join()
            advanceUntilIdle()

            val followUp = store.addTemplate(rawText = "Second", nowMillis = 3L)
            assertTrue(followUp.isSuccess)
            assertEquals(listOf("Base", "First", "Second"), store.getTemplates())
        }

    private class DelayedAppMetadataDao(
        private val readDelayMs: Long,
        private val writeDelayMs: Long,
        private val onFirstUpsert: (suspend () -> Unit)? = null,
    ) : AppMetadataDao {
        private val entries = MutableStateFlow<Map<String, AppMetadataEntity>>(emptyMap())
        private var activeMutations = 0
        private var upsertCount = 0
        var maxConcurrentMutations: Int = 0
            private set

        fun seed(json: String) {
            entries.value =
                mapOf(
                    CustomQuickRepliesStore.KEY_CUSTOM_QUICK_REPLIES to
                        AppMetadataEntity(
                            metadataKey = CustomQuickRepliesStore.KEY_CUSTOM_QUICK_REPLIES,
                            metadataValue = json,
                            createdAtEpochMillis = 0L,
                            updatedAtEpochMillis = 0L,
                        ),
                )
        }

        override fun observeByKey(key: String): Flow<AppMetadataEntity?> = entries.map { it[key] }

        override suspend fun getByKey(key: String): AppMetadataEntity? {
            delay(readDelayMs)
            return entries.value[key]
        }

        override suspend fun upsert(entity: AppMetadataEntity) {
            activeMutations += 1
            if (activeMutations > maxConcurrentMutations) {
                maxConcurrentMutations = activeMutations
            }
            try {
                upsertCount += 1
                if (upsertCount == 1) {
                    onFirstUpsert?.invoke()
                }
                delay(writeDelayMs)
                entries.value = entries.value + (entity.metadataKey to entity)
            } finally {
                activeMutations -= 1
            }
        }

        override suspend fun deleteByKey(key: String) {
            delay(writeDelayMs)
            entries.value = entries.value - key
        }
    }
}
