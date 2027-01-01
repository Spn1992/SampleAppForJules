package com.mysmsapp.privatesms.core.notifications

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1319NotificationSafeSenderExemptionTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var filter: MessageNotificationPrivacyFilter
    private val savedContacts = setOf("+919876543210")

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        val matcher = BlockRuleMatcher(db.blockRuleDao(), db.trustedSenderDao())
        filter =
            MessageNotificationPrivacyFilter(
                dao = db.vaultTrashDao(),
                threadTriageStateDao = db.threadTriageStateDao(),
                blockRuleMatcher = matcher,
                conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                appMetadataDao = db.appMetadataDao(),
                savedContactMembershipChecker = SavedContactMembershipChecker { sender -> sender in savedContacts },
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `incoming notification filter exempts saved contacts from KEYWORD rules but enforces SENDER rules`() =
        runTest {
            val now = 1_800_000_000_000L
            db.blockRuleDao().upsertRule(
                BlockRuleEntity(
                    ruleId = "kw-vote",
                    ruleType = BlockRuleType.KEYWORD.name,
                    pattern = "cast your vote",
                    normalizedPattern = "cast your vote",
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                    isEnabled = true,
                ),
            )

            // Saved contact is NOT suppressed by body-only KEYWORD rule
            assertTrue(
                filter.shouldPostIncomingNotification(
                    threadId = 10L,
                    senderAddress = "+919876543210",
                    messageBody = "Remember to cast your vote today",
                ),
            )

            // Non-contact IS suppressed by body-only KEYWORD rule
            assertFalse(
                filter.shouldPostIncomingNotification(
                    threadId = 11L,
                    senderAddress = "+919000000001",
                    messageBody = "Remember to cast your vote today",
                ),
            )

            // Explicit SENDER rule still suppresses saved contact
            db.blockRuleDao().upsertRule(
                BlockRuleEntity(
                    ruleId = "sender-explicit",
                    ruleType = BlockRuleType.SENDER.name,
                    pattern = "+919876543210",
                    normalizedPattern = "+919876543210",
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                    isEnabled = true,
                ),
            )
            assertFalse(
                filter.shouldPostIncomingNotification(
                    threadId = 10L,
                    senderAddress = "+919876543210",
                    messageBody = "Hello",
                ),
            )
        }

    @Test
    fun `batched notification evaluator exempts saved contacts from KEYWORD rules`() =
        runTest {
            val now = 1_800_000_000_000L
            db.blockRuleDao().upsertRule(
                BlockRuleEntity(
                    ruleId = "kw-loan",
                    ruleType = BlockRuleType.KEYWORD.name,
                    pattern = "instant loan",
                    normalizedPattern = "instant loan",
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                    isEnabled = true,
                ),
            )

            val decisions =
                filter.evaluateIncomingNotifications(
                    candidates =
                        listOf(
                            IncomingNotificationCandidate(
                                threadId = 20L,
                                senderAddress = "+919876543210",
                                messageBody = "Did you hear about that instant loan scam?",
                            ),
                            IncomingNotificationCandidate(
                                threadId = 21L,
                                senderAddress = "+919111111111",
                                messageBody = "Get an instant loan right now",
                            ),
                        ),
                )

            assertEqualsBoolean(true, decisions[0])
            assertEqualsBoolean(false, decisions[1])
        }

    private fun assertEqualsBoolean(
        expected: Boolean,
        actual: Boolean,
    ) {
        if (expected) assertTrue(actual) else assertFalse(actual)
    }
}
