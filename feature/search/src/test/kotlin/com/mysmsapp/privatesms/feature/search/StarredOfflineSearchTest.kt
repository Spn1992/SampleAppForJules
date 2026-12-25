package com.mysmsapp.privatesms.feature.search

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ClassificationAuditEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.StarredMessageEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StarredOfflineSearchTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var db: PrivateSmsDatabase

    private val dualSimProvider =
        object : ActiveSimProvider {
            override fun hasReadPhoneStatePermission(): Boolean = true

            override fun getActiveSims(): List<ActiveSimSlot> =
                listOf(
                    ActiveSimSlot(subscriptionId = 11, simSlotIndex = 0, carrierName = "Jio", displayName = "SIM 1"),
                    ActiveSimSlot(subscriptionId = 22, simSlotIndex = 1, carrierName = "Airtel", displayName = "SIM 2"),
                )

            override fun getDefaultSmsSubscriptionId(): Int = 11
        }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    @Suppress("LongMethod")
    fun `fallback repository filters starred SMS and MMS when boundedQueryDao is null and excludes Vault and Trash`() =
        runTest {
            val now = 1_765_800_000_000L
            seedMessage(
                providerId = 101L,
                protocol = MessageProtocol.SMS,
                body = "Flight PNR ABC123 Rs. 4,500 paid",
                simSlot = 1,
                category = SmsCategory.TRANSACTIONS,
                starred = true,
                timestampMillis = now - 1_000L,
            )
            seedMessage(
                providerId = 102L,
                protocol = MessageProtocol.MMS,
                body = "Boarding pass photo attached",
                simSlot = 2,
                category = SmsCategory.PERSONAL,
                starred = true,
                timestampMillis = now - 2_000L,
            )
            seedMessage(
                providerId = 103L,
                protocol = MessageProtocol.SMS,
                body = "Unstarred flight PNR XYZ999 Rs. 2,000 paid",
                simSlot = 1,
                category = SmsCategory.TRANSACTIONS,
                starred = false,
                timestampMillis = now - 500L,
            )
            seedMessage(
                providerId = 900L,
                protocol = MessageProtocol.SMS,
                body = "Vaulted starred PNR SECRET Rs. 9,999",
                simSlot = 1,
                storageState = MessageStorageState.VAULT_OWNED,
                category = SmsCategory.TRANSACTIONS,
                starred = true,
                timestampMillis = now + 1_000L,
            )
            seedMessage(
                providerId = 901L,
                protocol = MessageProtocol.MMS,
                body = "Trashed starred boarding pass",
                simSlot = 2,
                storageState = MessageStorageState.TRASH_OWNED,
                category = SmsCategory.PERSONAL,
                starred = true,
                timestampMillis = now + 2_000L,
            )

            // Fallback repo (boundedQueryDao = null) with StarredMessageDao
            val fallbackRepo =
                MessageSearchRepository(
                    dao = db.vaultTrashDao(),
                    recentSearchQueryDao = db.recentSearchQueryDao(),
                    classificationAuditDao = db.classificationAuditDao(),
                    activeSimProvider = dualSimProvider,
                    starredMessageDao = db.starredMessageDao(),
                )

            val allStarred =
                fallbackRepo
                    .searchFilteredInboxMessagesWithMetadata(
                        rawQuery = "",
                        filters = SearchFilterCriteria(starredOnly = true),
                        nowMillis = now + 5_000L,
                    ).records
            assertEquals(listOf(101L, 102L), allStarred.map { it.providerMessageId })
            assertTrue(allStarred.all { it.storageState == MessageStorageState.PROVIDER_BACKED })

            val starredWithQueryAndCategory =
                fallbackRepo
                    .searchFilteredInboxMessagesWithMetadata(
                        rawQuery = "PNR",
                        filters =
                            SearchFilterCriteria(
                                starredOnly = true,
                                category = SmsCategory.TRANSACTIONS,
                                amountOnly = true,
                            ),
                        nowMillis = now + 5_000L,
                    ).records
            assertEquals(listOf(101L), starredWithQueryAndCategory.map { it.providerMessageId })

            // Unstarring immediately removes the message in fallback mode
            db.starredMessageDao().unstar("sms:101")
            val afterUnstar =
                fallbackRepo
                    .searchFilteredInboxMessagesWithMetadata(
                        rawQuery = "",
                        filters = SearchFilterCriteria(starredOnly = true),
                        nowMillis = now + 5_000L,
                    ).records
            assertEquals(listOf(102L), afterUnstar.map { it.providerMessageId })

            // Legacy caller without StarredMessageDao safely returns empty for starredOnly
            val repoWithoutStarredDao = MessageSearchRepository(dao = db.vaultTrashDao())
            val noDaoStarred =
                repoWithoutStarredDao
                    .searchFilteredInboxMessagesWithMetadata(
                        rawQuery = "",
                        filters = SearchFilterCriteria(starredOnly = true),
                        nowMillis = now + 5_000L,
                    ).records
            assertTrue(noDaoStarred.isEmpty())
        }

    @Test
    @Suppress("LongMethod")
    fun `viewModel toggleStarredOnly supports empty-query browsing, combined filters, and clearFilters`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val now = System.currentTimeMillis()
                seedMessage(
                    providerId = 201L,
                    protocol = MessageProtocol.SMS,
                    body = "Hotel booking code HTL88 Rs. 3,200 paid",
                    simSlot = 1,
                    category = SmsCategory.TRANSACTIONS,
                    starred = true,
                    timestampMillis = now - 2 * 60 * 60 * 1000L,
                )
                seedMessage(
                    providerId = 202L,
                    protocol = MessageProtocol.MMS,
                    body = "Hotel voucher photo attached",
                    simSlot = 2,
                    category = SmsCategory.PERSONAL,
                    starred = true,
                    timestampMillis = now - 10 * 24 * 60 * 60 * 1000L,
                )
                seedMessage(
                    providerId = 203L,
                    protocol = MessageProtocol.SMS,
                    body = "Unstarred hotel promo Rs. 999",
                    simSlot = 1,
                    category = SmsCategory.TRANSACTIONS,
                    starred = false,
                    timestampMillis = now - 1 * 60 * 60 * 1000L,
                )
                seedMessage(
                    providerId = 990L,
                    protocol = MessageProtocol.SMS,
                    body = "Vaulted hotel booking Rs. 9,999",
                    simSlot = 1,
                    storageState = MessageStorageState.VAULT_OWNED,
                    category = SmsCategory.TRANSACTIONS,
                    starred = true,
                    timestampMillis = now - 30 * 60 * 1000L,
                )

                val repo =
                    MessageSearchRepository(
                        dao = db.vaultTrashDao(),
                        boundedQueryDao = db.boundedMessageQueryDao(),
                        recentSearchQueryDao = db.recentSearchQueryDao(),
                        classificationAuditDao = db.classificationAuditDao(),
                        activeSimProvider = dualSimProvider,
                        starredMessageDao = db.starredMessageDao(),
                    )
                val vm =
                    OfflineSearchViewModel(
                        repository = repo,
                        activeSimProvider = dualSimProvider,
                        ioDispatcher = dispatcher,
                        debounceMillis = 0L,
                    )
                advanceUntilIdle()

                assertFalse(vm.uiState.value.filters.starredOnly)
                assertFalse(vm.uiState.value.filters.hasActiveFilters)
                assertTrue(
                    vm.uiState.value.results
                        .isEmpty(),
                )

                // Toggle Starred with empty query -> returns both starred PROVIDER_BACKED messages
                vm.toggleStarredOnly()
                advanceUntilIdle()
                assertTrue(vm.uiState.value.filters.starredOnly)
                assertTrue(vm.uiState.value.filters.hasActiveFilters)
                assertEquals(
                    listOf(201L, 202L),
                    vm.uiState.value.results
                        .map { it.providerMessageId },
                )

                // Combine Starred with text query, category, date range (LAST_7_DAYS), SIM 1, and amountOnly
                vm.onQueryChange("Hotel")
                vm.toggleCategoryFilter(SmsCategory.TRANSACTIONS)
                vm.cycleDateRange() // LAST_7_DAYS
                vm.cycleSimFilter() // SIM_1
                vm.toggleAmountOnly()
                advanceUntilIdle()
                assertEquals(
                    listOf(201L),
                    vm.uiState.value.results
                        .map { it.providerMessageId },
                )

                // Clear filters resets starredOnly to false
                vm.clearFilters()
                advanceUntilIdle()
                assertFalse(vm.uiState.value.filters.starredOnly)
                assertFalse(vm.uiState.value.filters.hasActiveFilters)
                // Text query "Hotel" is still active so all 3 PROVIDER_BACKED hotel messages appear (no Vault)
                assertEquals(
                    listOf(203L, 201L, 202L),
                    vm.uiState.value.results
                        .map { it.providerMessageId },
                )

                // Combine Starred + attachments media filter with empty query -> only starred MMS 202L
                vm.clearQuery()
                vm.toggleStarredOnly()
                vm.setMediaFilter(SearchMediaFilter.ATTACHMENTS)
                advanceUntilIdle()
                assertEquals(
                    listOf(202L),
                    vm.uiState.value.results
                        .map { it.providerMessageId },
                )
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `offlineSearchTab exposes Starred chip, navigates with highlightSmsId, and captures screenshot`() {
        var starredToggled = 0
        var openedResult: Triple<String, Long, String?>? = null
        val starredRecords =
            listOf(
                MessageMetaRecord(
                    messageMetaId = 1L,
                    threadId = 41L,
                    address = "AX-INDIGO-S",
                    protocol = MessageProtocol.SMS,
                    providerMessageId = 801L,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    originBeforeTrash = null,
                    timestampMillis = 1_765_840_320_000L,
                    isRead = true,
                    displayTitle = "IndiGo Airlines",
                    previewSummary = "Booking confirmed! PNR 6E9K2P BLR-DEL departs 07:30 AM. Paid Rs. 5,420.",
                    attachmentCount = 0,
                    mmsPhotoCount = 0,
                    trashedAtMillis = null,
                    purgeEligibleAtMillis = null,
                    subscriptionId = 11,
                    simSlot = 1,
                ),
                MessageMetaRecord(
                    messageMetaId = 2L,
                    threadId = 42L,
                    address = "+919876543210",
                    protocol = MessageProtocol.MMS,
                    providerMessageId = 802L,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    originBeforeTrash = null,
                    timestampMillis = 1_765_700_000_000L,
                    isRead = true,
                    displayTitle = "Priya Sharma",
                    previewSummary = "Attached the boarding pass and hotel receipt photo.",
                    attachmentCount = 1,
                    mmsPhotoCount = 1,
                    trashedAtMillis = null,
                    purgeEligibleAtMillis = null,
                    subscriptionId = 22,
                    simSlot = 2,
                ),
            )
        var hostView: View? = null

        composeRule.setContent {
            hostView = LocalView.current
            MySmsTheme {
                Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                    OfflineSearchTab(
                        results = starredRecords,
                        query = "",
                        onQueryChange = {},
                        onOpenConversation = {},
                        onOpenConversationResult = { address, threadId, highlightId ->
                            openedResult = Triple(address, threadId, highlightId)
                        },
                        categoriesByMetaId =
                            mapOf(
                                1L to SmsCategory.TRANSACTIONS,
                                2L to SmsCategory.PERSONAL,
                            ),
                        filters = SearchFilterCriteria(starredOnly = true),
                        onToggleStarredOnly = { starredToggled++ },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("search_active_filter_starred")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ToggleableState))
        composeRule.onNodeWithText("Showing 2 matches across full inbox history").assertIsDisplayed()

        saveViewScreenshot(checkNotNull(hostView), "/tmp/offline_search_starred_filter.png")

        composeRule.onNodeWithTag("search_active_filter_starred").performClick()
        assertEquals(1, starredToggled)

        composeRule.onNodeWithTag("offline_search_result_1").performClick()
        assertEquals(Triple("AX-INDIGO-S", 41L, "sms:801"), openedResult)

        composeRule.onNodeWithTag("offline_search_result_2").performClick()
        assertEquals(Triple("+919876543210", 42L, "mms:802"), openedResult)
    }

    private fun saveViewScreenshot(
        view: View,
        path: String,
    ) {
        if (view.width <= 0 || view.height <= 0) return
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        val outFile = File(path)
        FileOutputStream(outFile).use { stream ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
        }
        assertTrue(outFile.exists() && outFile.length() > 0L)
    }

    @Suppress("LongParameterList", "LongMethod")
    private suspend fun seedMessage(
        providerId: Long,
        protocol: MessageProtocol,
        body: String,
        simSlot: Int,
        storageState: MessageStorageState = MessageStorageState.PROVIDER_BACKED,
        category: SmsCategory? = null,
        starred: Boolean = false,
        timestampMillis: Long,
    ): Long {
        val metaId =
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = providerId,
                    address = "VM-TRAVEL-S",
                    protocol = protocol,
                    providerMessageId = providerId,
                    storageState = storageState,
                    timestampMillis = timestampMillis,
                    isRead = true,
                    displayTitle = "Travel",
                    previewSummary = body,
                    attachmentCount = if (protocol == MessageProtocol.MMS) 1 else 0,
                    mmsPhotoCount = if (protocol == MessageProtocol.MMS) 1 else 0,
                    simSlot = simSlot,
                    subscriptionId = simSlot * 11,
                    createdAtMillis = timestampMillis,
                    updatedAtMillis = timestampMillis,
                ),
            )
        db.vaultTrashDao().upsertFtsEntry(
            MessageSearchFtsEntity(
                rowId = metaId,
                senderAddress = "VM-TRAVEL-S",
                displayTitle = "Travel",
                searchableBody = body,
            ),
        )
        val canonicalId = if (protocol == MessageProtocol.MMS) "mms:$providerId" else "sms:$providerId"
        if (starred) {
            db.starredMessageDao().star(
                StarredMessageEntity(
                    messageId = canonicalId,
                    starredAtEpochMillis = timestampMillis,
                ),
            )
        }
        if (category != null) {
            db.classificationAuditDao().upsertAll(
                listOf(
                    ClassificationAuditEntity(
                        messageId = canonicalId,
                        category = category.name,
                        customFolderName = null,
                        labelsCsv = "",
                        transactionScore = 0.9,
                        promotionScore = 0.1,
                        confidence = 0.9,
                        traiSuffix = "S",
                        traiPriorWeight = 0.5,
                        winningRuleId = "test",
                        rulePackVersion = "v1",
                        normalizedTemplateHash = "hash-$canonicalId",
                        phishingFlagged = false,
                        passbookEligible = category == SmsCategory.TRANSACTIONS,
                        visibleInAllMessages = true,
                        evaluatedAtEpochMs = timestampMillis,
                    ),
                ),
            )
        }
        return metaId
    }
}
