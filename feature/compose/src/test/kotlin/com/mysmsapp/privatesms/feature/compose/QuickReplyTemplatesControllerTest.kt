package com.mysmsapp.privatesms.feature.compose

import com.mysmsapp.privatesms.core.common.QuickReplyDefaults
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.CustomQuickRepliesStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class QuickReplyTemplatesControllerTest {
    private data class FakeUiState(
        val templates: List<String> = QuickReplyDefaults.DEFAULT_TEMPLATES,
        val mutationBlocked: Boolean = false,
    )

    private class FakeAppMetadataDao(
        initial: Map<String, AppMetadataEntity> = emptyMap(),
        private val throwOnObserve: Boolean = false,
    ) : AppMetadataDao {
        private val entries = MutableStateFlow(initial)

        override fun observeByKey(key: String): Flow<AppMetadataEntity?> =
            if (throwOnObserve) {
                flow { error("Simulated metadata observation failure") }
            } else {
                entries.map { it[key] }
            }

        override suspend fun getByKey(key: String): AppMetadataEntity? = entries.value[key]

        override suspend fun upsert(entity: AppMetadataEntity) {
            entries.value = entries.value + (entity.metadataKey to entity)
        }

        override suspend fun deleteByKey(key: String) {
            entries.value = entries.value - key
        }
    }

    @Test
    fun observe_returnsEarlyWhenStoreIsNull() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val initialState = FakeUiState(templates = listOf("Custom only"))
            val state = MutableStateFlow(initialState)
            val controller =
                QuickReplyTemplatesController(
                    scope = scope,
                    ioDispatcher = Dispatchers.Unconfined,
                    store = null,
                    uiState = state,
                    readTemplates = { it.templates },
                    withTemplates = { current, templates -> current.copy(templates = templates) },
                )

            controller.observe()

            assertSame(initialState, state.value)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun observe_updatesStateOnChangesAndPreservesInstanceWhenUnchanged() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val dao = FakeAppMetadataDao()
            val store = CustomQuickRepliesStore(dao)
            val initialState = FakeUiState(templates = QuickReplyDefaults.DEFAULT_TEMPLATES)
            val state = MutableStateFlow(initialState)
            val controller =
                QuickReplyTemplatesController(
                    scope = scope,
                    ioDispatcher = Dispatchers.Unconfined,
                    store = store,
                    uiState = state,
                    readTemplates = { it.templates },
                    withTemplates = { current, templates -> current.copy(templates = templates) },
                )

            controller.observe()
            assertSame(initialState, state.value)

            runBlocking {
                store.addTemplate("See you soon")
            }
            assertEquals(QuickReplyDefaults.DEFAULT_TEMPLATES + "See you soon", state.value.templates)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun observe_fallsBackToDefaultsWhenStoreFlowFails() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val dao = FakeAppMetadataDao(throwOnObserve = true)
            val store = CustomQuickRepliesStore(dao)
            val state = MutableStateFlow(FakeUiState(templates = listOf("Stale template")))
            val controller =
                QuickReplyTemplatesController(
                    scope = scope,
                    ioDispatcher = Dispatchers.Unconfined,
                    store = store,
                    uiState = state,
                    readTemplates = { it.templates },
                    withTemplates = { current, templates -> current.copy(templates = templates) },
                )

            controller.observe()

            assertEquals(QuickReplyDefaults.DEFAULT_TEMPLATES, state.value.templates)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun storeBackedMutations_addEditReorderDeleteResetAndIgnoreInvalidOps() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val dao =
                FakeAppMetadataDao(
                    initial =
                        mapOf(
                            CustomQuickRepliesStore.KEY_CUSTOM_QUICK_REPLIES to
                                AppMetadataEntity(
                                    metadataKey = CustomQuickRepliesStore.KEY_CUSTOM_QUICK_REPLIES,
                                    metadataValue = CustomQuickRepliesStore.encodeTemplates(listOf("First", "Second")),
                                    createdAtEpochMillis = 1L,
                                    updatedAtEpochMillis = 1L,
                                ),
                        ),
                )
            val store = CustomQuickRepliesStore(dao)
            val state = MutableStateFlow(FakeUiState(templates = listOf("First", "Second")))
            val controller =
                QuickReplyTemplatesController(
                    scope = scope,
                    ioDispatcher = Dispatchers.Unconfined,
                    store = store,
                    uiState = state,
                    readTemplates = { it.templates },
                    withTemplates = { current, templates -> current.copy(templates = templates) },
                )

            controller.addTemplate("  Third  ")
            assertEquals(listOf("First", "Second", "Third"), state.value.templates)

            val beforeInvalidAdd = state.value
            controller.addTemplate("   ")
            assertSame(beforeInvalidAdd, state.value)

            controller.editTemplate(index = 1, newText = "Updated Second")
            assertEquals(listOf("First", "Updated Second", "Third"), state.value.templates)

            val beforeInvalidEdit = state.value
            controller.editTemplate(index = 99, newText = "Out of bounds")
            assertSame(beforeInvalidEdit, state.value)

            controller.reorderTemplate(fromIndex = 2, toIndex = 0)
            assertEquals(listOf("Third", "First", "Updated Second"), state.value.templates)

            val beforeInvalidReorder = state.value
            controller.reorderTemplate(fromIndex = -1, toIndex = 0)
            assertSame(beforeInvalidReorder, state.value)

            controller.deleteTemplate(index = 1)
            assertEquals(listOf("Third", "Updated Second"), state.value.templates)

            controller.resetToDefaults()
            assertEquals(QuickReplyDefaults.DEFAULT_TEMPLATES, state.value.templates)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun inMemoryFallback_mutationsWorkWhenStoreIsNull() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val state = MutableStateFlow(FakeUiState(templates = listOf("Alpha", "Beta")))
            val controller =
                QuickReplyTemplatesController(
                    scope = scope,
                    ioDispatcher = Dispatchers.Unconfined,
                    store = null,
                    uiState = state,
                    readTemplates = { it.templates },
                    withTemplates = { current, templates -> current.copy(templates = templates) },
                )

            controller.addTemplate("Gamma")
            assertEquals(listOf("Alpha", "Beta", "Gamma"), state.value.templates)

            val beforeDuplicateAdd = state.value
            controller.addTemplate("alpha")
            assertSame(beforeDuplicateAdd, state.value)

            controller.editTemplate(index = 0, newText = "Alpha Edited")
            assertEquals(listOf("Alpha Edited", "Beta", "Gamma"), state.value.templates)

            controller.reorderTemplate(fromIndex = 0, toIndex = 2)
            assertEquals(listOf("Beta", "Gamma", "Alpha Edited"), state.value.templates)

            controller.deleteTemplate(index = 1)
            assertEquals(listOf("Beta", "Alpha Edited"), state.value.templates)

            controller.resetToDefaults()
            assertEquals(QuickReplyDefaults.DEFAULT_TEMPLATES, state.value.templates)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun canMutateGuard_blocksAllMutationsWhenFalse() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val dao = FakeAppMetadataDao()
            val store = CustomQuickRepliesStore(dao)
            val initialState =
                FakeUiState(
                    templates = listOf("Locked A", "Locked B"),
                    mutationBlocked = true,
                )
            val state = MutableStateFlow(initialState)
            val controller =
                QuickReplyTemplatesController(
                    scope = scope,
                    ioDispatcher = Dispatchers.Unconfined,
                    store = store,
                    uiState = state,
                    readTemplates = { it.templates },
                    withTemplates = { current, templates -> current.copy(templates = templates) },
                    canMutate = { !it.mutationBlocked },
                )

            controller.addTemplate("Should not add")
            controller.editTemplate(index = 0, newText = "Should not edit")
            controller.deleteTemplate(index = 0)
            controller.reorderTemplate(fromIndex = 0, toIndex = 1)
            controller.resetToDefaults()

            assertSame(initialState, state.value)
            assertEquals(listOf("Locked A", "Locked B"), state.value.templates)
        } finally {
            scope.cancel()
        }
    }
}
