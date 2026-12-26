package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.TrustedSenderDao
import com.mysmsapp.privatesms.core.database.TrustedSenderEntity
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BlocklistTransferCodecAndRepositoryTest {
    private lateinit var database: PrivateSmsDatabase
    private lateinit var repository: BlockingRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository =
            BlockingRepository(
                blockRuleDao = database.blockRuleDao(),
                passbookDao = database.passbookDao(),
                singleMessageOverrideDao = database.singleMessageOverrideDao(),
                blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao()),
                appMetadataDao = database.appMetadataDao(),
                trustedSenderDao = database.trustedSenderDao(),
                database = database,
            )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun jsonRoundTrip_preservesAllSevenRuleKindsAndTrustedSenders() =
        runTest {
            repository.addRule(BlockingRuleKind.SENDER, "+919876543210", nowEpochMillis = 1_000L)
            repository.addRule(BlockingRuleKind.HEADER, "VM-SPAMCO-P", nowEpochMillis = 2_000L)
            repository.addRule(BlockingRuleKind.PREFIX, "140", nowEpochMillis = 3_000L)
            repository.addRule(BlockingRuleKind.KEYWORD, "instant loan", nowEpochMillis = 4_000L)
            repository.addRule(BlockingRuleKind.WILDCARD, "+1800*", nowEpochMillis = 5_000L)
            repository.addRule(BlockingRuleKind.NON_NUMERIC, "", nowEpochMillis = 6_000L)
            repository.addRule(BlockingRuleKind.INTERNATIONAL_PREFIX, "+44", nowEpochMillis = 7_000L)
            repository.addRule(BlockingRuleKind.REGEX, "promo\\d+", nowEpochMillis = 7_500L)
            repository.addTrustedSender("+919900112233", nowEpochMillis = 8_000L)
            repository.addTrustedSender("HDFCBK", nowEpochMillis = 9_000L)

            val snapshotRules = repository.getAllRulesSnapshot()
            val snapshotTrusted = repository.getTrustedSenders()
            assertEquals(8, snapshotRules.size)
            assertEquals(2, snapshotTrusted.size)

            val json =
                BlocklistTransferCodec.encodeToJson(
                    rules = snapshotRules,
                    trustedSenders = snapshotTrusted,
                    exportedAtEpochMillis = 123_456_789L,
                )
            val root = JSONObject(json)
            assertEquals(BlocklistTransferCodec.CURRENT_SCHEMA_VERSION, root.getInt("schemaVersion"))
            assertEquals(123_456_789L, root.getLong("exportedAtEpochMillis"))
            assertEquals(8, root.getJSONArray("blockRules").length())
            assertEquals(2, root.getJSONArray("trustedSenders").length())

            val parsedResult =
                BlocklistTransferCodec.parseStream(
                    ByteArrayInputStream(json.toByteArray(StandardCharsets.UTF_8)),
                    fileNameHint = "backup.json",
                )
            assertTrue(parsedResult is BlocklistParseResult.Success)
            val parsed = (parsedResult as BlocklistParseResult.Success).parsed
            assertEquals(BlocklistImportFormat.JSON, parsed.format)
            assertEquals(8, parsed.rules.size)
            assertEquals(BlockingRuleKind.entries.toSet(), parsed.rules.map { it.kind }.toSet())
            assertEquals(2, parsed.trustedSenders.size)
            assertEquals(0, parsed.inFileDuplicateCount)
            assertEquals(0, parsed.skippedInvalidCount)

            val previewAgainstSame =
                BlocklistTransferCodec.computePreview(
                    parsed = parsed,
                    existingRules = snapshotRules,
                    existingTrustedSenders = snapshotTrusted,
                )
            assertEquals(0, previewAgainstSame.mergeCounts.newRulesCount)
            assertEquals(0, previewAgainstSame.mergeCounts.newTrustedSendersCount)
            assertEquals(10, previewAgainstSame.mergeCounts.duplicateCount)
        }

    @Test
    fun parseTxt_fossifyFormatParsesValidSkipsBlankCommentsAndInvalidAndDeduplicates() {
        val txt =
            """
            # Fossify exported blocked numbers
            +15551234567

            +1 (555) 123-4567
            +1800*
            ---
            VM-PROMO-P
            *
            """.trimIndent()

        val result =
            BlocklistTransferCodec.parseStream(
                ByteArrayInputStream(txt.toByteArray(StandardCharsets.UTF_8)),
                fileNameHint = "blocked_numbers.txt",
            )
        assertTrue(result is BlocklistParseResult.Success)
        val parsed = (result as BlocklistParseResult.Success).parsed
        assertEquals(BlocklistImportFormat.TXT, parsed.format)
        assertEquals(3, parsed.rules.size)
        assertEquals(1, parsed.inFileDuplicateCount)
        assertEquals(2, parsed.skippedInvalidCount)
        assertEquals(0, parsed.trustedSenders.size)
    }

    @Test
    fun parseCsv_callsBlacklistFormatParsesBlacklistWhitelistAndRuleTypes() {
        val csv =
            """
            number,type
            +15550001111,blacklist
            "+91 98765 43210",whitelist
            140,prefix
            "win cash now",keyword
            VM-SPAM-P,header
            +44,international_prefix
            *,non_numeric
            +15550001111,blacklist
            ,blacklist
            x,keyword
            """.trimIndent()

        val result =
            BlocklistTransferCodec.parseStream(
                ByteArrayInputStream(csv.toByteArray(StandardCharsets.UTF_8)),
                fileNameHint = "calls_blacklist.csv",
            )
        assertTrue(result is BlocklistParseResult.Success)
        val parsed = (result as BlocklistParseResult.Success).parsed
        assertEquals(BlocklistImportFormat.CSV, parsed.format)
        assertEquals(6, parsed.rules.size)
        assertEquals(1, parsed.trustedSenders.size)
        assertEquals(1, parsed.inFileDuplicateCount)
        assertEquals(2, parsed.skippedInvalidCount)
    }

    @Test
    fun parseStream_rejectsOversizedEmptyTooManyRowsUnsupportedVersionAndMalformedJson() {
        val oversized = ByteArray(BlocklistTransferCodec.MAX_IMPORT_BYTES + 1) { '1'.code.toByte() }
        assertEquals(
            BlocklistParseResult.Failure(BlocklistTransferErrorReason.FILE_TOO_LARGE),
            BlocklistTransferCodec.parseStream(ByteArrayInputStream(oversized)),
        )

        assertEquals(
            BlocklistParseResult.Failure(BlocklistTransferErrorReason.EMPTY_FILE),
            BlocklistTransferCodec.parseStream(ByteArrayInputStream("   \n ".toByteArray(StandardCharsets.UTF_8))),
        )

        val tooManyRows = (1..12).joinToString("\n") { "+1555000%04d".format(it) }
        assertEquals(
            BlocklistParseResult.Failure(BlocklistTransferErrorReason.TOO_MANY_ROWS),
            BlocklistTransferCodec.parseText(tooManyRows, maxRows = 10),
        )

        val futureSchemaJson = """{"schemaVersion": 99, "blockRules": [], "trustedSenders": []}"""
        assertEquals(
            BlocklistParseResult.Failure(BlocklistTransferErrorReason.UNSUPPORTED_SCHEMA_VERSION),
            BlocklistTransferCodec.parseText(futureSchemaJson),
        )

        assertEquals(
            BlocklistParseResult.Failure(BlocklistTransferErrorReason.MALFORMED_JSON),
            BlocklistTransferCodec.parseText("""{"broken": [1, 2"""),
        )
    }

    @Test
    fun mergeMode_preservesExistingAndAddsOnlyNonDuplicates() =
        runTest {
            repository.addRule(BlockingRuleKind.SENDER, "+15550001111")
            repository.addTrustedSender("HDFCBK")

            val importJson =
                """
                {
                  "schemaVersion": 1,
                  "exportedAtEpochMillis": 1000,
                  "blockRules": [
                    {"ruleType": "SENDER", "pattern": "+1 (555) 000-1111"},
                    {"ruleType": "KEYWORD", "pattern": "free lottery"}
                  ],
                  "trustedSenders": ["HDFCBK", "+15559998888"]
                }
                """.trimIndent()
            val parsed = (BlocklistTransferCodec.parseText(importJson) as BlocklistParseResult.Success).parsed

            val applyResult = repository.applyBlocklistImport(parsed, BlocklistImportMode.MERGE)
            assertEquals(BlocklistImportMode.MERGE, applyResult.mode)
            assertEquals(1, applyResult.appliedRulesCount)
            assertEquals(1, applyResult.appliedTrustedSendersCount)
            assertEquals(2, applyResult.duplicateCount)
            assertEquals(0, applyResult.skippedInvalidCount)

            val rules = repository.getAllRulesSnapshot()
            val trusted = repository.getTrustedSenders()
            assertEquals(2, rules.size)
            assertEquals(2, trusted.size)
            assertTrue(rules.any { it.kind == BlockingRuleKind.SENDER && it.pattern == "+15550001111" })
            assertTrue(rules.any { it.kind == BlockingRuleKind.KEYWORD && it.pattern == "free lottery" })
            assertTrue("HDFCBK" in trusted)
            assertTrue("+15559998888" in trusted)
        }

    @Test
    fun replaceMode_swapsAtomicallyAndRollsBackOnMidTransactionFailure() =
        runTest {
            repository.addRule(BlockingRuleKind.SENDER, "+15551110000")
            repository.addRule(BlockingRuleKind.HEADER, "VM-OLD-P")
            repository.addTrustedSender("OLDTRUSTED")

            val failingTrustedDao =
                object : TrustedSenderDao by database.trustedSenderDao() {
                    override suspend fun upsert(entity: TrustedSenderEntity) {
                        error("Simulated mid-transaction disk failure")
                    }

                    override suspend fun upsertAll(entities: List<TrustedSenderEntity>) {
                        error("Simulated mid-transaction disk failure")
                    }

                    override suspend fun replaceAll(entities: List<TrustedSenderEntity>) {
                        deleteAll()
                        if (entities.isNotEmpty()) {
                            upsertAll(entities)
                        }
                    }
                }
            val failingRepository =
                BlockingRepository(
                    blockRuleDao = database.blockRuleDao(),
                    passbookDao = database.passbookDao(),
                    singleMessageOverrideDao = database.singleMessageOverrideDao(),
                    blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao()),
                    appMetadataDao = database.appMetadataDao(),
                    trustedSenderDao = failingTrustedDao,
                    database = database,
                )

            val replacementJson =
                """
                {
                  "schemaVersion": 1,
                  "exportedAtEpochMillis": 2000,
                  "blockRules": [
                    {"ruleType": "PREFIX", "pattern": "140"}
                  ],
                  "trustedSenders": ["NEWTRUSTED"]
                }
                """.trimIndent()
            val parsed = (BlocklistTransferCodec.parseText(replacementJson) as BlocklistParseResult.Success).parsed

            val failed =
                runCatching {
                    failingRepository.applyBlocklistImport(parsed, BlocklistImportMode.REPLACE)
                }
            assertTrue(failed.isFailure)

            // Room transaction must have rolled back both block_rules and trusted_senders.
            assertEquals(2, repository.getAllRulesSnapshot().size)
            assertEquals(listOf("OLDTRUSTED"), repository.getTrustedSenders())

            // Now apply with healthy repository and verify clean atomic replacement.
            val applied = repository.applyBlocklistImport(parsed, BlocklistImportMode.REPLACE)
            assertEquals(BlocklistImportMode.REPLACE, applied.mode)
            assertEquals(1, applied.appliedRulesCount)
            assertEquals(1, applied.appliedTrustedSendersCount)
            val finalRules = repository.getAllRulesSnapshot()
            assertEquals(1, finalRules.size)
            assertEquals(BlockingRuleKind.PREFIX, finalRules.first().kind)
            assertEquals("140", finalRules.first().pattern)
            assertEquals(listOf("NEWTRUSTED"), repository.getTrustedSenders())
        }

    @Test
    fun jsonRoundTrip_preservesPauseStateAndFallsBackToEnabledForLegacyOrInvalidValues() =
        runTest {
            val activeRule = repository.addRule(BlockingRuleKind.SENDER, "+15550001111", nowEpochMillis = 1_000L)
            val pausedRule = repository.addRule(BlockingRuleKind.KEYWORD, "flash sale", nowEpochMillis = 2_000L)
            assertTrue(repository.setRuleEnabled(pausedRule.ruleId, enabled = false, nowEpochMillis = 2_500L))

            val json =
                BlocklistTransferCodec.encodeToJson(
                    rules = repository.getAllRulesSnapshot(),
                    trustedSenders = emptyList(),
                    exportedAtEpochMillis = 3_000L,
                )
            val root = JSONObject(json)
            assertEquals(BlocklistTransferCodec.CURRENT_SCHEMA_VERSION, root.getInt("schemaVersion"))
            val parsed = (BlocklistTransferCodec.parseText(json) as BlocklistParseResult.Success).parsed
            assertEquals(0, parsed.skippedInvalidCount)
            assertTrue(parsed.rules.first { it.displayPattern == activeRule.pattern }.isEnabled)
            assertFalse(parsed.rules.first { it.displayPattern == pausedRule.pattern }.isEnabled)

            val legacyAndFallbackJson =
                """
                {
                  "schemaVersion": 1,
                  "exportedAtEpochMillis": 4000,
                  "blockRules": [
                    {"ruleType": "SENDER", "pattern": "+15550002222"},
                    {"ruleType": "KEYWORD", "pattern": "null flag", "isEnabled": null},
                    {"ruleType": "PREFIX", "pattern": "140", "isEnabled": "not-a-bool"},
                    {"ruleType": "HEADER", "pattern": "VM-PAUSED-P", "isEnabled": false}
                  ],
                  "trustedSenders": []
                }
                """.trimIndent()
            val fallbackParsed =
                (BlocklistTransferCodec.parseText(legacyAndFallbackJson) as BlocklistParseResult.Success).parsed
            assertEquals(0, fallbackParsed.skippedInvalidCount)
            assertTrue(fallbackParsed.rules.first { it.kind == BlockingRuleKind.SENDER }.isEnabled)
            assertTrue(fallbackParsed.rules.first { it.kind == BlockingRuleKind.KEYWORD }.isEnabled)
            assertTrue(fallbackParsed.rules.first { it.kind == BlockingRuleKind.PREFIX }.isEnabled)
            assertFalse(fallbackParsed.rules.first { it.kind == BlockingRuleKind.HEADER }.isEnabled)
        }

    @Test
    fun importMergeAndReplace_persistPauseStateWithoutOverwritingExistingDuplicatesOnMerge() =
        runTest {
            val localPaused = repository.addRule(BlockingRuleKind.SENDER, "+15550001111", nowEpochMillis = 1_000L)
            assertTrue(repository.setRuleEnabled(localPaused.ruleId, enabled = false, nowEpochMillis = 1_500L))

            val importJson =
                """
                {
                  "schemaVersion": 1,
                  "exportedAtEpochMillis": 2000,
                  "blockRules": [
                    {"ruleType": "SENDER", "pattern": "+15550001111", "isEnabled": true},
                    {"ruleType": "KEYWORD", "pattern": "paused import", "isEnabled": false},
                    {"ruleType": "PREFIX", "pattern": "140", "isEnabled": true}
                  ],
                  "trustedSenders": []
                }
                """.trimIndent()
            val parsed = (BlocklistTransferCodec.parseText(importJson) as BlocklistParseResult.Success).parsed

            repository.applyBlocklistImport(parsed, BlocklistImportMode.MERGE, nowEpochMillis = 3_000L)
            val mergedRules = repository.getAllRulesSnapshot()
            assertEquals(3, mergedRules.size)
            assertFalse(mergedRules.first { it.kind == BlockingRuleKind.SENDER }.isEnabled)
            assertFalse(mergedRules.first { it.kind == BlockingRuleKind.KEYWORD }.isEnabled)
            assertTrue(mergedRules.first { it.kind == BlockingRuleKind.PREFIX }.isEnabled)

            repository.applyBlocklistImport(parsed, BlocklistImportMode.REPLACE, nowEpochMillis = 4_000L)
            val replacedRules = repository.getAllRulesSnapshot()
            assertEquals(3, replacedRules.size)
            assertTrue(replacedRules.first { it.kind == BlockingRuleKind.SENDER }.isEnabled)
            assertFalse(replacedRules.first { it.kind == BlockingRuleKind.KEYWORD }.isEnabled)
            assertTrue(replacedRules.first { it.kind == BlockingRuleKind.PREFIX }.isEnabled)
        }
}
