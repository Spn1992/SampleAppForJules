package com.mysmsapp.privatesms.feature.search

import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h920dp-xxhdpi")
class WaveN3SearchFiltersAndHistoryTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val activityInfo =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private lateinit var db: PrivateSmsDatabase
    private lateinit var repository: MessageSearchRepository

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
        repository =
            MessageSearchRepository(
                dao = db.vaultTrashDao(),
                boundedQueryDao = db.boundedMessageQueryDao(),
                recentSearchQueryDao = db.recentSearchQueryDao(),
                classificationAuditDao = db.classificationAuditDao(),
                activeSimProvider = EmptyActiveSimProvider,
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `unread, links, media, and contact filters narrow results while isolating Vault and Trash`() =
        runTest {
            val now = 1_765_500_000_000L
            seedFilterIsolationCorpus(now)

            val unread =
                repository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(unreadOnly = true),
                    nowMillis = now + 30_000L,
                )
            assertEquals(listOf(1L), unread.records.map { it.providerMessageId })

            val links =
                repository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(linksOnly = true),
                    nowMillis = now + 30_000L,
                )
            assertEquals(listOf(1L), links.records.map { it.providerMessageId })

            val images =
                repository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(mediaFilter = SearchMediaFilter.IMAGES),
                    nowMillis = now + 30_000L,
                )
            assertEquals(listOf(2L), images.records.map { it.providerMessageId })

            val aliceOnly =
                repository.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "",
                    filters = SearchFilterCriteria(contactFilter = "Alice"),
                    nowMillis = now + 30_000L,
                )
            assertEquals(listOf(1L, 3L), aliceOnly.records.map { it.providerMessageId })
            assertTrue(aliceOnly.records.all { it.storageState == MessageStorageState.PROVIDER_BACKED })
        }

    private suspend fun seedFilterIsolationCorpus(now: Long) {
        seedMessage(SeedMessageSpec(1L, "Alice", "+919876543210", "Check https://example.com/receipt.pdf", isRead = false, now = now))
        seedMessage(
            SeedMessageSpec(
                2L,
                "Bob",
                "+919111222333",
                "Sent you photo.jpg from Goa",
                isRead = true,
                isMms = true,
                now = now - 10_000L,
            ),
        )
        seedMessage(SeedMessageSpec(3L, "Alice", "+919876543210", "Dinner at 8pm?", isRead = true, now = now - 20_000L))
        seedMessage(
            SeedMessageSpec(
                providerId = 4L,
                displayTitle = "Alice",
                address = "+919876543210",
                body = "Secret https://vault.local/doc",
                isRead = false,
                storage = MessageStorageState.VAULT_OWNED,
                now = now + 10_000L,
            ),
        )
        seedMessage(
            SeedMessageSpec(
                providerId = 5L,
                displayTitle = "Bob",
                address = "+919111222333",
                body = "Trashed https://trash.local/img.png",
                isRead = false,
                isMms = true,
                storage = MessageStorageState.TRASH_OWNED,
                now = now + 20_000L,
            ),
        )
    }

    @Test
    fun `recent search history deduplicates, orders newest-first, caps at 10, and supports delete and clear`() =
        runTest {
            val inMemoryRepo = MessageSearchRepository(dao = db.vaultTrashDao())

            for (i in 1..12) {
                inMemoryRepo.recordRecentQuery("query-$i", nowMillis = 1_000L + i * 10L)
            }
            val capped = inMemoryRepo.observeRecentQueries().first()
            assertEquals(10, capped.size)
            assertEquals("query-12", capped.first())
            assertEquals("query-3", capped.last())

            // Re-recording an existing query moves it to the top case-insensitively without duplicating
            inMemoryRepo.recordRecentQuery("QUERY-5", nowMillis = 5_000L)
            val deduped = inMemoryRepo.observeRecentQueries().first()
            assertEquals(10, deduped.size)
            assertEquals("QUERY-5", deduped.first())

            inMemoryRepo.deleteRecentQuery("QUERY-5")
            assertTrue(inMemoryRepo.observeRecentQueries().first().none { it.equals("query-5", ignoreCase = true) })

            inMemoryRepo.clearRecentQueries()
            assertTrue(inMemoryRepo.observeRecentQueries().first().isEmpty())
        }

    @Test
    fun `search filter bar exposes unread, links, media, and contact filter chips and contact input`() {
        var unreadToggled = 0
        var linksToggled = 0
        var mediaCycled = 0
        var contactChanged: String? = null

        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = emptyList(),
                    query = "",
                    onQueryChange = {},
                    onOpenConversation = {},
                    recentQueries = listOf("HDFC", "Swiggy"),
                    onToggleUnreadOnly = { unreadToggled++ },
                    onToggleLinksOnly = { linksToggled++ },
                    onCycleMediaFilter = { mediaCycled++ },
                    onContactFilterChange = { contactChanged = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("recent_searches_list").assertIsDisplayed()
        composeRule.onNodeWithText("HDFC").assertIsDisplayed()
        composeRule.onNodeWithTag("search_filters_trigger").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_filter_unread").performScrollTo().performClick()
        composeRule.onNodeWithTag("search_filter_links").performScrollTo().performClick()
        composeRule.onNodeWithTag("search_filter_media_images").performScrollTo().performClick()
        composeRule.onNodeWithTag("search_contact_filter_input").performScrollTo().performTextInput("Alice")
        composeRule.waitForIdle()

        assertEquals(1, unreadToggled)
        assertEquals(1, linksToggled)
        assertEquals(1, mediaCycled)
        assertEquals("Alice", contactChanged)
    }

    @Suppress("LongParameterList")
    private data class SeedMessageSpec(
        val providerId: Long,
        val displayTitle: String,
        val address: String,
        val body: String,
        val isRead: Boolean,
        val isMms: Boolean = false,
        val storage: MessageStorageState = MessageStorageState.PROVIDER_BACKED,
        val now: Long,
    )

    private suspend fun seedMessage(spec: SeedMessageSpec) {
        val id =
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = spec.providerId,
                    address = spec.address,
                    protocol = if (spec.isMms) MessageProtocol.MMS else MessageProtocol.SMS,
                    providerMessageId = spec.providerId,
                    storageState = spec.storage,
                    timestampMillis = spec.now,
                    isRead = spec.isRead,
                    displayTitle = spec.displayTitle,
                    previewSummary = spec.body,
                    mmsPhotoCount = if (spec.isMms) 1 else 0,
                    attachmentCount = if (spec.isMms) 1 else 0,
                    createdAtMillis = spec.now,
                    updatedAtMillis = spec.now,
                ),
            )
        db.vaultTrashDao().upsertFtsEntry(
            MessageSearchFtsEntity(
                rowId = id,
                senderAddress = spec.address,
                displayTitle = spec.displayTitle,
                searchableBody = spec.body,
            ),
        )
    }
}
