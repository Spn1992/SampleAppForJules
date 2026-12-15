package com.mysmsapp.privatesms

import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class ConversationNavigationAndThreadingTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<android.content.Context>()
                val info =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `AppRoutes conversationRoute navigates reliably for all sender formats and threadId edge cases without double decoding`() {
        val testCases =
            listOf(
                "+919876543210" to 101L,
                "+91 98765 43210" to 102L,
                "AX-HDFCBK-S" to 103L,
                "A/B?C#D&E=F%20G" to 104L,
                "100% Cashback" to 105L,
                "" to 42L,
                "   " to -1L,
                "567676" to 0L,
            )
        val received = mutableListOf<Pair<String, Long>>()
        lateinit var controller: androidx.navigation.NavHostController

        composeRule.setContent {
            val navController = rememberNavController()
            controller = navController
            NavHost(
                navController = navController,
                startDestination = AppRoutes.INBOX,
            ) {
                composable(AppRoutes.INBOX) {}
                composable(
                    route = AppRoutes.CONVERSATION_PATTERN,
                    arguments =
                        listOf(
                            navArgument(AppRoutes.CONVERSATION_ARG_SENDER) {
                                type = NavType.StringType
                                defaultValue = ""
                            },
                            navArgument(AppRoutes.CONVERSATION_ARG_THREAD_ID) {
                                type = NavType.LongType
                                defaultValue = -1L
                            },
                        ),
                ) { backStackEntry ->
                    val sender =
                        backStackEntry.arguments
                            ?.getString(AppRoutes.CONVERSATION_ARG_SENDER)
                            .orEmpty()
                    val threadId =
                        backStackEntry.arguments
                            ?.getLong(AppRoutes.CONVERSATION_ARG_THREAD_ID)
                            ?: -1L
                    LaunchedEffect(sender, threadId) {
                        received += sender to threadId
                    }
                }
            }
        }

        for ((index, expected) in testCases.withIndex()) {
            val (sender, tid) = expected
            composeRule.runOnIdle {
                controller.navigate(
                    AppRoutes.conversationRoute(senderAddress = sender, threadId = tid),
                ) {
                    launchSingleTop = true
                }
            }
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                received.size == index + 1
            }
            assertEquals("Failed for sender='$sender', threadId=$tid", expected, received.last())
        }
        assertEquals(testCases, received)
    }
}
