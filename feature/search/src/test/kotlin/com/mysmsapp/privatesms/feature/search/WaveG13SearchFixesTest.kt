package com.mysmsapp.privatesms.feature.search

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BoundedMessageQueryDao
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ProviderBackedSearchRow
import com.mysmsapp.privatesms.core.database.StarredMessageEntity
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WaveG13SearchFixesTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var db: PrivateSmsDatabase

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
    fun boundedStarredOnlySearch_usesDirectIdLookupWithoutScanningProviderPages() =
        runTest {
            val now = 1_765_900_000_000L
            for (i in 1L..25L) {
                seedMessage(
                    SeedMessageSpec(
                        providerId = i,
                        protocol = MessageProtocol.SMS,
                        body = "Regular inbox message $i",
                        timestampMillis = now - i * 1_000L,
                    ),
                )
            }
            seedMessage(
                SeedMessageSpec(
                    providerId = 101L,
                    protocol = MessageProtocol.SMS,
                    body = "Starred invoice Rs. 1,250 paid",
                    starred = true,
                    timestampMillis = now + 100L,
                ),
            )
            seedMessage(
                SeedMessageSpec(
                    providerId = 102L,
                    protocol = MessageProtocol.MMS,
                    body = "Starred photo receipt",
                    starred = true,
                    timestampMillis = now + 200L,
                ),
            )
            seedMessage(
                SeedMessageSpec(
                    providerId = 103L,
                    protocol = MessageProtocol.SMS,
                    body = "Hidden vaulted starred Rs. 9,999",
                    storageState = MessageStorageState.VAULT_OWNED,
                    starred = true,
                    timestampMillis = now + 300L,
                ),
            )

            val countingBoundedDao = CountingBoundedMessageQueryDao(db.boundedMessageQueryDao())
            val repo =
                MessageSearchRepository(
                    dao = db.vaultTrashDao(),
                    boundedQueryDao = countingBoundedDao,
                    recentSearchQueryDao = db.recentSearchQueryDao(),
                    classificationAuditDao = db.classificationAuditDao(),
                    activeSimProvider = EmptyActiveSimProvider,
                    starredMessageDao = db.starredMessageDao(),
                )

            val starredResults =
                repo
                    .searchFilteredInboxMessagesWithMetadata(
                        rawQuery = "",
                        filters = SearchFilterCriteria(starredOnly = true),
                        nowMillis = now,
                    ).records
            assertEquals(listOf(102L, 101L), starredResults.map { it.providerMessageId })
            assertEquals(0, countingBoundedDao.fullPageScanCount)
            assertTrue(countingBoundedDao.directLookupCount > 0)

            val starredAmountResults =
                repo
                    .searchFilteredInboxMessagesWithMetadata(
                        rawQuery = "",
                        filters = SearchFilterCriteria(starredOnly = true, amountOnly = true),
                        nowMillis = now,
                    ).records
            assertEquals(listOf(101L), starredAmountResults.map { it.providerMessageId })
            assertEquals(0, countingBoundedDao.fullBodyPageScanCount)
            assertTrue(countingBoundedDao.directWithBodyLookupCount > 0)
        }

    @Test
    fun unboundedStarredOnlySearch_doesNotScanAllProviderBackedRows() =
        runTest {
            val now = 1_765_900_000_000L
            seedMessage(SeedMessageSpec(providerId = 201L, body = "Unstarred", timestampMillis = now))
            seedMessage(SeedMessageSpec(providerId = 202L, body = "Starred", starred = true, timestampMillis = now + 1L))

            val realDao = db.vaultTrashDao()
            var getByStateCalls = 0
            val countingDao =
                object : VaultTrashDao by realDao {
                    override suspend fun getMessagesByState(state: MessageStorageState): List<MessageMetaEntity> {
                        getByStateCalls++
                        return realDao.getMessagesByState(state)
                    }
                }

            val repo = MessageSearchRepository(dao = countingDao, starredMessageDao = db.starredMessageDao())
            val results =
                repo
                    .searchFilteredInboxMessagesWithMetadata(
                        rawQuery = "",
                        filters = SearchFilterCriteria(starredOnly = true),
                        nowMillis = now,
                    ).records
            assertEquals(listOf(202L), results.map { it.providerMessageId })
            assertEquals(0, getByStateCalls)
        }

    @Test
    fun offlineSearch_at200PercentFontScaleOn320dp_rendersFilterBarAndResultCardCleanly() {
        val sampleRecord =
            MessageMetaRecord(
                messageMetaId = 1L,
                threadId = 10L,
                address = "+15551234567",
                protocol = MessageProtocol.SMS,
                providerMessageId = 500L,
                storageState = MessageStorageState.PROVIDER_BACKED,
                originBeforeTrash = null,
                timestampMillis = 1_765_900_000_000L,
                isRead = true,
                displayTitle = "Very Long Sender Display Name For Scaling Verification",
                previewSummary = "Your statement for INR 4,500.00 is ready to view.",
                attachmentCount = 0,
                mmsPhotoCount = 0,
                trashedAtMillis = null,
                purgeEligibleAtMillis = null,
                simSlot = 1,
            )

        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 2f, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp).height(640.dp)) {
                        OfflineSearchTab(
                            results = listOf(sampleRecord),
                            query = "statement",
                            onQueryChange = {},
                            onOpenConversation = {},
                            categoriesByMetaId = mapOf(1L to SmsCategory.TRANSACTIONS),
                            filters =
                                SearchFilterCriteria(
                                    starredOnly = true,
                                    category = SmsCategory.TRANSACTIONS,
                                    unreadOnly = true,
                                ),
                            onToggleStarredOnly = {},
                            onToggleCategoryFilter = {},
                            onToggleUnreadOnly = {},
                            onClearFilters = {},
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithTag("search_filters_trigger").assertIsDisplayed()
        composeRule.onNodeWithTag("search_active_filter_starred").assertIsDisplayed()
        composeRule.onNodeWithTag("search_clear_filters_button").assertIsDisplayed()
        composeRule.onNodeWithTag("offline_search_result_1").assertIsDisplayed()
    }

    private data class SeedMessageSpec(
        val providerId: Long,
        val protocol: MessageProtocol = MessageProtocol.SMS,
        val body: String,
        val storageState: MessageStorageState = MessageStorageState.PROVIDER_BACKED,
        val starred: Boolean = false,
        val timestampMillis: Long,
    )

    private suspend fun seedMessage(spec: SeedMessageSpec) {
        val metaId =
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = 10L,
                    address = "+15551234567",
                    protocol = spec.protocol,
                    providerMessageId = spec.providerId,
                    storageState = spec.storageState,
                    timestampMillis = spec.timestampMillis,
                    isRead = true,
                    displayTitle = "Sender",
                    previewSummary = spec.body,
                    createdAtMillis = spec.timestampMillis,
                    updatedAtMillis = spec.timestampMillis,
                ),
            )
        db.vaultTrashDao().upsertFtsEntry(
            MessageSearchFtsEntity(
                rowId = metaId,
                senderAddress = "+15551234567",
                displayTitle = "Sender",
                searchableBody = spec.body,
            ),
        )
        if (spec.starred) {
            val prefix = if (spec.protocol == MessageProtocol.SMS) "sms:" else "mms:"
            db.starredMessageDao().star(
                StarredMessageEntity(
                    messageId = "$prefix${spec.providerId}",
                    starredAtEpochMillis = spec.timestampMillis,
                ),
            )
        }
    }

    private class CountingBoundedMessageQueryDao(
        private val delegate: BoundedMessageQueryDao,
    ) : BoundedMessageQueryDao by delegate {
        var fullPageScanCount = 0
            private set
        var fullBodyPageScanCount = 0
            private set
        var directLookupCount = 0
            private set
        var directWithBodyLookupCount = 0
            private set

        @Suppress("LongParameterList")
        override suspend fun queryProviderBackedFilteredPage(
            minTimestampMillis: Long?,
            maxTimestampMillis: Long?,
            simSlot: Int?,
            hasFallbackSubIds: Boolean,
            fallbackSubIds: List<Int>,
            hasExcludedVaultAddresses: Boolean,
            excludedVaultAddresses: List<String>,
            attachmentsOnly: Boolean,
            imagesOnly: Boolean,
            unreadOnly: Boolean,
            contactFilterPattern: String?,
            isOutbound: Boolean?,
            category: String?,
            customFolderName: String?,
            starredOnly: Boolean,
            archiveFilterMode: Int,
            archivedThreadIds: List<Long>,
            cursorTimestampMillis: Long?,
            cursorMessageMetaId: Long,
            limit: Int,
        ): List<MessageMetaEntity> {
            fullPageScanCount++
            return delegate.queryProviderBackedFilteredPage(
                minTimestampMillis,
                maxTimestampMillis,
                simSlot,
                hasFallbackSubIds,
                fallbackSubIds,
                hasExcludedVaultAddresses,
                excludedVaultAddresses,
                attachmentsOnly,
                imagesOnly,
                unreadOnly,
                contactFilterPattern,
                isOutbound,
                category,
                customFolderName,
                starredOnly,
                archiveFilterMode,
                archivedThreadIds,
                cursorTimestampMillis,
                cursorMessageMetaId,
                limit,
            )
        }

        @Suppress("LongParameterList")
        override suspend fun queryProviderBackedFilteredWithBodyPage(
            minTimestampMillis: Long?,
            maxTimestampMillis: Long?,
            simSlot: Int?,
            hasFallbackSubIds: Boolean,
            fallbackSubIds: List<Int>,
            hasExcludedVaultAddresses: Boolean,
            excludedVaultAddresses: List<String>,
            attachmentsOnly: Boolean,
            imagesOnly: Boolean,
            unreadOnly: Boolean,
            contactFilterPattern: String?,
            isOutbound: Boolean?,
            amountOnly: Boolean,
            linksOnly: Boolean,
            category: String?,
            customFolderName: String?,
            starredOnly: Boolean,
            archiveFilterMode: Int,
            archivedThreadIds: List<Long>,
            cursorTimestampMillis: Long?,
            cursorMessageMetaId: Long,
            limit: Int,
        ): List<ProviderBackedSearchRow> {
            fullBodyPageScanCount++
            return delegate.queryProviderBackedFilteredWithBodyPage(
                minTimestampMillis,
                maxTimestampMillis,
                simSlot,
                hasFallbackSubIds,
                fallbackSubIds,
                hasExcludedVaultAddresses,
                excludedVaultAddresses,
                attachmentsOnly,
                imagesOnly,
                unreadOnly,
                contactFilterPattern,
                isOutbound,
                amountOnly,
                linksOnly,
                category,
                customFolderName,
                starredOnly,
                archiveFilterMode,
                archivedThreadIds,
                cursorTimestampMillis,
                cursorMessageMetaId,
                limit,
            )
        }

        override suspend fun getProviderBackedByProtocolAndProviderIds(
            protocol: MessageProtocol,
            providerIds: List<Long>,
        ): List<MessageMetaEntity> {
            directLookupCount++
            return delegate.getProviderBackedByProtocolAndProviderIds(protocol, providerIds)
        }

        override suspend fun getProviderBackedWithBodyByProtocolAndProviderIds(
            protocol: MessageProtocol,
            providerIds: List<Long>,
        ): List<ProviderBackedSearchRow> {
            directWithBodyLookupCount++
            return delegate.getProviderBackedWithBodyByProtocolAndProviderIds(protocol, providerIds)
        }
    }
}
