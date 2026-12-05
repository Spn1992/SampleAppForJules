package com.mysmsapp.privatesms

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.PrivateSmsTheme
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.feature.inbox.ActiveSheetMode
import com.mysmsapp.privatesms.feature.inbox.ConversationMoveRuleScreen
import com.mysmsapp.privatesms.feature.inbox.ConversationMoveUiState
import com.mysmsapp.privatesms.intelligence.extractors.PassbookExtractor
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val scorer = JointSmsScorer()
        val extractor = PassbookExtractor(scorer)
        val demoSms = listOf(
            IncomingSms(
                messageId = "msg-debit-1",
                sender = "AX-HDFCBK-S",
                body = "HDFC Bank Credit Card XX4821 used for INR 18,450.00 at AMAZON. To check EMI eligibility log on hdfcbk.io/emi T&C Apply",
                timestampEpochMs = 1_764_920_040_000L,
                formattedTime = "10:14 AM"
            ),
            IncomingSms(
                messageId = "msg-loan-2",
                sender = "AX-HDFCBK-S",
                body = "Dear Customer, Pre-approved Personal Loan of Rs. 5,00,000 on A/c XX1902. Check eligibility: hdfcbk.io/pl",
                timestampEpochMs = 1_764_925_320_000L,
                formattedTime = "11:42 AM"
            )
        )
        val initialEvaluated = demoSms.map { sms ->
            val decision = scorer.classify(sms)
            EvaluatedSmsMessage(
                sms = sms,
                decision = decision,
                passbookEntry = extractor.extract(sms, decision)
            )
        }

        setContent {
            PrivateSmsTheme {
                var uiState by remember {
                    mutableStateOf(
                        ConversationMoveUiState(
                            threadHeader = TraiHeaderParser.parse("AX-HDFCBK-S"),
                            messages = initialEvaluated,
                            selectedMessageId = "msg-loan-2",
                            activeSheetMode = ActiveSheetMode.MOVE_AND_SET_RULE,
                            selectedDestination = SmsCategory.PROMOTIONS,
                            selectedScope = RuleScope.SIMILAR_MESSAGES
                        )
                    )
                }

                ConversationMoveRuleScreen(
                    state = uiState,
                    onSelectMessage = { id ->
                        uiState = uiState.copy(
                            selectedMessageId = id,
                            activeSheetMode = ActiveSheetMode.MOVE_AND_SET_RULE
                        )
                    },
                    onSelectDestination = { dest ->
                        uiState = uiState.copy(selectedDestination = dest)
                    },
                    onSelectScope = { scope ->
                        uiState = uiState.copy(selectedScope = scope)
                    },
                    onOpenWhyIsThisHere = {
                        uiState = uiState.copy(activeSheetMode = ActiveSheetMode.WHY_IS_THIS_HERE)
                    },
                    onEditRuleFromWhySheet = {
                        uiState = uiState.copy(activeSheetMode = ActiveSheetMode.MOVE_AND_SET_RULE)
                    },
                    onDismissSheet = {
                        uiState = uiState.copy(activeSheetMode = ActiveSheetMode.NONE)
                    }
                )
            }
        }
    }
}
