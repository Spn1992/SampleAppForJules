package com.mysmsapp.privatesms

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.feature.compose.ComposeDestination
import com.mysmsapp.privatesms.feature.inbox.ActiveSheetMode
import com.mysmsapp.privatesms.feature.inbox.ConversationMoveRuleScreen
import com.mysmsapp.privatesms.feature.inbox.ConversationMoveUiState
import com.mysmsapp.privatesms.feature.settings.ChatFontSizeOption
import com.mysmsapp.privatesms.feature.settings.SettingsExperiencePreferencesStore
import com.mysmsapp.privatesms.feature.settings.SettingsTestTags
import com.mysmsapp.privatesms.feature.settings.WholeAppFlagSecurePreferencesStore
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import dagger.Lazy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class AppMainActivityWiringFixesTest {
    private var openDb: PrivateSmsDatabase? = null

    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }

            override fun finished(description: Description) {
                openDb?.close()
                openDb = null
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun rememberHydratedThreadDraftPreviews_doesNotRemergeOnUnrelatedRecomposition() {
        val mergeCalls = AtomicInteger(0)
        val initialThread = sampleThread(threadKey = "thread:1", preview = "Hello")
        val updatedThread = sampleThread(threadKey = "thread:2", preview = "Updated")
        var threadsState by mutableStateOf(listOf(initialThread))
        var unrelatedTick by mutableIntStateOf(0)
        var latestRenderedCount = 0

        composeRule.setContent {
            val hydrated by rememberHydratedThreadDraftPreviews(
                threads = threadsState,
                draftsByThreadKey = emptyMap(),
                isRoleHeld = true,
                mergeInMemory = { currentThreads, currentDrafts ->
                    mergeCalls.incrementAndGet()
                    mergeThreadDraftPreviews(currentThreads, currentDrafts)
                },
                hydrateFallback = { currentThreads, _ -> currentThreads },
                ioDispatcher = Dispatchers.Unconfined,
            )
            latestRenderedCount = hydrated.size
            Text("tick=$unrelatedTick count=${hydrated.size}")
        }
        composeRule.waitForIdle()
        assertEquals(1, mergeCalls.get())
        assertEquals(1, latestRenderedCount)

        // Trigger multiple unrelated recompositions; mergeInMemory must not re-run.
        composeRule.runOnIdle { unrelatedTick = 1 }
        composeRule.waitForIdle()
        composeRule.runOnIdle { unrelatedTick = 2 }
        composeRule.waitForIdle()
        composeRule.runOnIdle { unrelatedTick = 3 }
        composeRule.waitForIdle()
        assertEquals(1, mergeCalls.get())

        // Changing threads must recompute exactly once.
        composeRule.runOnIdle { threadsState = listOf(initialThread, updatedThread) }
        composeRule.waitForIdle()
        assertEquals(2, mergeCalls.get())
        assertEquals(2, latestRenderedCount)
    }

    @Test
    fun resolveEffectiveChatFontScale_alignsSettingsOptionAndPinchToZoomScale() {
        val settingsLarge = metadataEntity("chat_font_size_option", ChatFontSizeOption.LARGE.storageValue, 2_000L)
        val olderPinch = metadataEntity(METADATA_KEY_CHAT_FONT_SCALE, "1.35", 1_500L)
        val newerPinch = metadataEntity(METADATA_KEY_CHAT_FONT_SCALE, "1.45", 3_000L)

        // Settings LARGE applies when no pinch scale exists or Settings is newer.
        assertEquals(1.2f, resolveEffectiveChatFontScale(settingsLarge, null, 1.0f, hasLocalPinch = false), 0.001f)
        assertEquals(1.2f, resolveEffectiveChatFontScale(settingsLarge, olderPinch, 1.35f, hasLocalPinch = false), 0.001f)
        // Newer pinch-to-zoom scale wins over older Settings option.
        assertEquals(1.45f, resolveEffectiveChatFontScale(settingsLarge, newerPinch, 1.0f, hasLocalPinch = false), 0.001f)
        // Active in-session pinch scale takes immediate precedence.
        assertEquals(1.55f, resolveEffectiveChatFontScale(settingsLarge, olderPinch, 1.55f, hasLocalPinch = true), 0.001f)
    }

    @Test
    fun rememberEffectiveChatFontScaleState_observesLiveFontKeysResetsPinchAndRunsOnIoDispatcher() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = PrivateSmsDatabase.buildInMemoryForTest(context).also { openDb = it }
        val workerName = "test-font-scale-io-worker"
        val ioDispatcher =
            Executors
                .newSingleThreadExecutor { runnable -> Thread(runnable, workerName) }
                .asCoroutineDispatcher()
        try {
            val providerThreadName = AtomicReference<String?>(null)
            val lazyDb =
                Lazy {
                    providerThreadName.set(Thread.currentThread().name)
                    db
                }
            var liveFontScale by mutableFloatStateOf(1.0f)
            var latestScale = 0f
            var markLocalPinchAction: (() -> Unit)? = null

            composeRule.setContent {
                val state =
                    rememberEffectiveChatFontScaleState(
                        privateSmsDatabase = lazyDb,
                        liveFontScale = liveFontScale,
                        ioDispatcher = ioDispatcher,
                    )
                latestScale = state.fontScale
                markLocalPinchAction = state.markLocalPinch
                Text("scale=${state.fontScale}")
            }
            composeRule.waitUntil(timeoutMillis = 5_000L) { providerThreadName.get() != null }
            composeRule.waitForIdle()
            assertTrue(
                "Expected database resolution on $workerName, got ${providerThreadName.get()}",
                providerThreadName.get().orEmpty().startsWith(workerName),
            )
            assertEquals(1.0f, latestScale, 0.001f)

            upsertFontMetadata(db, SettingsExperiencePreferencesStore.KEY_CHAT_FONT_SIZE, ChatFontSizeOption.LARGE.storageValue, 2_000L)
            composeRule.waitUntil(timeoutMillis = 5_000L) { kotlin.math.abs(latestScale - 1.2f) < 0.001f }

            composeRule.runOnIdle {
                markLocalPinchAction?.invoke()
                liveFontScale = 1.45f
            }
            composeRule.waitForIdle()
            assertEquals(1.45f, latestScale, 0.001f)
            upsertFontMetadata(db, METADATA_KEY_CHAT_FONT_SCALE, "1.45", 3_000L)
            composeRule.waitForIdle()
            assertEquals(1.45f, latestScale, 0.001f)

            upsertFontMetadata(db, SettingsExperiencePreferencesStore.KEY_CHAT_FONT_SIZE, ChatFontSizeOption.SMALL.storageValue, 4_000L)
            composeRule.waitUntil(timeoutMillis = 5_000L) { kotlin.math.abs(latestScale - 0.85f) < 0.001f }
            assertEquals(0.85f, latestScale, 0.001f)
        } finally {
            ioDispatcher.close()
        }
    }

    private fun upsertFontMetadata(
        db: PrivateSmsDatabase,
        key: String,
        value: String,
        nowMillis: Long,
    ) {
        runBlocking {
            db.appMetadataDao().upsertValue(key = key, value = value, nowMillis = nowMillis)
        }
    }

    @Test
    fun rememberEffectiveChatFontScaleState_fallsBackOnInvalidMetadataAndResetsPinchOnFirstSettingsWrite() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = PrivateSmsDatabase.buildInMemoryForTest(context).also { openDb = it }
        runBlocking {
            db.appMetadataDao().upsertValue(
                key = METADATA_KEY_CHAT_FONT_SCALE,
                value = "not-a-number",
                nowMillis = 1_000L,
            )
        }

        var liveFontScale by mutableFloatStateOf(1.15f)
        var latestScale = 0f
        var markLocalPinchAction: (() -> Unit)? = null

        composeRule.setContent {
            val state =
                rememberEffectiveChatFontScaleState(
                    privateSmsDatabase = Lazy { db },
                    liveFontScale = liveFontScale,
                )
            latestScale = state.fontScale
            markLocalPinchAction = state.markLocalPinch
            Text("scale=${state.fontScale}")
        }
        composeRule.waitForIdle()
        // Missing Settings row + invalid pinch row falls back to sanitized ViewModel font scale.
        assertEquals(1.15f, latestScale, 0.001f)

        // Pinch locally before Settings has ever written KEY_CHAT_FONT_SIZE.
        composeRule.runOnIdle {
            markLocalPinchAction?.invoke()
            liveFontScale = 1.5f
        }
        composeRule.waitForIdle()
        assertEquals(1.5f, latestScale, 0.001f)

        // First-ever Settings write must clear local pinch state and apply EXTRA_LARGE (1.4f).
        runBlocking {
            db.appMetadataDao().upsertValue(
                key = SettingsExperiencePreferencesStore.KEY_CHAT_FONT_SIZE,
                value = ChatFontSizeOption.EXTRA_LARGE.storageValue,
                nowMillis = 5_000L,
            )
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) { kotlin.math.abs(latestScale - 1.4f) < 0.001f }
        assertEquals(1.4f, latestScale, 0.001f)
    }

    private fun metadataEntity(
        key: String,
        value: String,
        updatedAt: Long,
    ): AppMetadataEntity =
        AppMetadataEntity(
            metadataKey = key,
            metadataValue = value,
            createdAtEpochMillis = 1_000L,
            updatedAtEpochMillis = updatedAt,
        )

    @Test
    fun conversationScreen_simpleCharactersChipIsInteractiveWhenCallbackIsWired() {
        var toggledValue: Boolean? = null
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919876543210"),
                messages = emptyList(),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                replyDraft = "“Hello” — naïve",
                isSmsRoleHeld = true,
                simpleCharactersEnabled = false,
                chatFontScale = 1.2f,
            )

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                ConversationMoveRuleScreen(
                    state = state,
                    onToggleSimpleCharacters = { enabled -> toggledValue = enabled },
                    chatFontScale = 1.2f,
                    onChatFontScaleChanged = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("conversation_simple_characters_chip")
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(true, toggledValue)
    }

    @Test
    fun mainWorkspaceShell_lostDefaultSmsBannerTriggersInlineRoleRecoveryNotSettings() {
        var settingsClicks = 0
        var inlineRoleClicks = 0

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                MainWorkspaceShell(
                    appName = "MySMSApp",
                    isSmsRoleHeld = false,
                    sortingState = InboxSortingState.PausedDefaultSmsRoleLost,
                    activeSection = PrimarySectionTab.MESSAGES,
                    onSelectSection = {},
                    onOpenSettingsClick = { settingsClicks++ },
                    onRequestDefaultSmsRole = { inlineRoleClicks++ },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(SettingsTestTags.BANNER_RESTORE_BUTTON)
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(1, inlineRoleClicks)
        assertEquals(0, settingsClicks)
    }

    @Test
    fun launchInlineDefaultSmsRolePicker_launchesRoleIntentAndFallsBackOnFailure() {
        val primaryIntent = Intent("action.PRIMARY_ROLE_REQUEST")
        val fallbackIntent = Intent("action.FALLBACK_DEFAULT_APPS")
        val controller =
            object : SmsRoleController {
                override val packageName: String = "com.mysmsapp.privatesms"
                override val sdkInt: Int = 34

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = false

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = primaryIntent

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }

        val launchedIntents = mutableListOf<Intent>()
        var settingsFallbackCalls = 0
        val recordingLauncher =
            object : ActivityResultLauncher<Intent>() {
                override fun launch(
                    input: Intent,
                    options: ActivityOptionsCompat?,
                ) {
                    launchedIntents += input
                }

                override fun unregister() = Unit

                override val contract: ActivityResultContract<Intent, *>
                    get() = throw UnsupportedOperationException()
            }

        launchInlineDefaultSmsRolePicker(
            smsRoleController = controller,
            roleLauncher = recordingLauncher,
            createFallbackPickerIntent = { fallbackIntent },
            onFallbackOpenSettings = { settingsFallbackCalls++ },
        )
        assertEquals(listOf(primaryIntent), launchedIntents)
        assertEquals(0, settingsFallbackCalls)

        // When launching both intents fails, fall back to opening Settings.
        val failingLauncher =
            object : ActivityResultLauncher<Intent>() {
                override fun launch(
                    input: Intent,
                    options: ActivityOptionsCompat?,
                ): Unit = throw IllegalStateException("No activity found")

                override fun unregister() = Unit

                override val contract: ActivityResultContract<Intent, *>
                    get() = throw UnsupportedOperationException()
            }
        launchInlineDefaultSmsRolePicker(
            smsRoleController = controller,
            roleLauncher = failingLauncher,
            createFallbackPickerIntent = { fallbackIntent },
            onFallbackOpenSettings = { settingsFallbackCalls++ },
        )
        assertEquals(1, settingsFallbackCalls)
    }

    @Test
    fun rootWarningDismissal_persistsAcrossColdRestartViaWholeAppFlagSecurePreferencesStore() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context).also { openDb = it }
            val firstSessionStore = WholeAppFlagSecurePreferencesStore(db.appMetadataDao())

            // Before hydration completes, warning must not flash.
            assertFalse(
                shouldShowDeviceIntegrityWarning(
                    isRootOrTamperDetected = true,
                    isDismissalStateHydrated = false,
                    isDismissed = false,
                ),
            )
            // Initial persisted value is false -> warning shows when hydrated.
            val initialDismissed = firstSessionStore.observeRootWarningDismissed().first()
            assertFalse(initialDismissed)
            assertTrue(
                shouldShowDeviceIntegrityWarning(
                    isRootOrTamperDetected = true,
                    isDismissalStateHydrated = true,
                    isDismissed = initialDismissed,
                ),
            )

            // Persist dismissal from Inbox.
            firstSessionStore.setRootWarningDismissed(true)

            // Cold restart simulation: fresh store reading the same persisted metadata DAO.
            val restartedStore = WholeAppFlagSecurePreferencesStore(db.appMetadataDao())
            val persistedDismissed = restartedStore.observeRootWarningDismissed().first()
            assertTrue(persistedDismissed)
            assertFalse(
                shouldShowDeviceIntegrityWarning(
                    isRootOrTamperDetected = true,
                    isDismissalStateHydrated = true,
                    isDismissed = persistedDismissed,
                ),
            )
        }

    @Test
    fun lazyIoFlow_resolvesProviderOnInjectedIoDispatcherNotCollectorThread() =
        runBlocking {
            val workerName = "test-lazy-io-worker"
            val ioDispatcher =
                Executors
                    .newSingleThreadExecutor { runnable -> Thread(runnable, workerName) }
                    .asCoroutineDispatcher()
            try {
                val collectorThread = Thread.currentThread()
                val providerThread = AtomicReference<Thread?>(null)
                val providerThreadName = AtomicReference<String?>(null)
                val upstream = MutableStateFlow("initial")

                val lazyFlow =
                    lazyIoFlow(ioDispatcher = ioDispatcher) {
                        providerThread.set(Thread.currentThread())
                        providerThreadName.set(Thread.currentThread().name)
                        upstream
                    }

                val initialCollected = CompletableDeferred<Unit>()
                val collected = mutableListOf<String>()
                val collectJob =
                    launch {
                        lazyFlow
                            .take(2)
                            .collect { value ->
                                collected += value
                                if (value == "initial") {
                                    initialCollected.complete(Unit)
                                }
                            }
                    }

                initialCollected.await()
                upstream.value = "updated"
                collectJob.join()

                val actualThreadName = providerThreadName.get().orEmpty()
                assertTrue(
                    "Expected provider to run on $workerName, but ran on $actualThreadName",
                    actualThreadName.startsWith(workerName),
                )
                assertNotEquals(collectorThread, providerThread.get())
                assertEquals(listOf("initial", "updated"), collected)
            } finally {
                ioDispatcher.close()
            }
        }

    @Test
    fun mainActivity_inboxLazyDatabaseFlowsDispatchOntoIo() {
        val mainActivityFile =
            listOf(
                File("src/main/kotlin/com/mysmsapp/privatesms/MainActivity.kt"),
                File("app/src/main/kotlin/com/mysmsapp/privatesms/MainActivity.kt"),
            ).firstOrNull(File::exists)
        assertTrue("MainActivity.kt must exist", mainActivityFile != null)
        val source = mainActivityFile!!.readText()

        assertFalse(
            "MainActivity.kt must not resolve Hilt Lazy flows via raw flow { emitAll(...) } on main thread",
            source.contains("flow { emitAll("),
        )
        assertTrue(source.contains("lazyIoFlow { swipeGesturePreferencesStore.get().observePreferences() }"))
        assertTrue(source.contains("settingsExperiencePreferencesStore.get().observePreferences()"))
        assertTrue(source.contains("lazyIoFlow { defaultInboxTabPreferencesStore.get().observeDefaultTab() }"))
        assertTrue(source.contains("customFolderDao.get().observeAllFolders()"))
    }

    @Test
    fun mainActivity_fallbackReplyDraftHydrationUsesIndexedAppMetadataDaoWithoutRawLikeScan() {
        val mainActivityFile =
            listOf(
                File("src/main/kotlin/com/mysmsapp/privatesms/MainActivity.kt"),
                File("app/src/main/kotlin/com/mysmsapp/privatesms/MainActivity.kt"),
            ).firstOrNull(File::exists)
        assertTrue("MainActivity.kt must exist", mainActivityFile != null)
        val source = mainActivityFile!!.readText()

        assertFalse(
            "MainActivity.kt must not run raw LIKE queries against app_metadata",
            source.contains("LIKE 'reply_draft:%'", ignoreCase = true) ||
                source.contains("WHERE metadata_key LIKE", ignoreCase = true),
        )
        assertTrue(source.contains("private suspend fun hydrateThreadDraftPreviews("))
        assertTrue(source.contains("private suspend fun loadFallbackReplyDraftsByKey("))
        assertTrue(source.contains("appMetadataDao().getByKeyPrefix(\"reply_draft:\")"))
    }

    @Test
    fun filterFallbackReplyDrafts_dropsBlankKeysAndBlankValuesAndIntegratesWithIndexedDao() =
        runBlocking {
            val filtered =
                filterFallbackReplyDrafts(
                    listOf(
                        metadataEntity("reply_draft:thread:1", "See you at 6", 1_000L),
                        metadataEntity("   ", "Blank key ignored", 1_000L),
                        metadataEntity("reply_draft:thread:2", "   ", 1_000L),
                        metadataEntity("reply_draft:thread:3", "", 1_000L),
                    ),
                )
            assertEquals(mapOf("reply_draft:thread:1" to "See you at 6"), filtered)

            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context).also { openDb = it }
            val dao = db.appMetadataDao()
            dao.upsertValue("reply_draft:thread:1", "Draft from metadata", 1_000L)
            dao.upsertValue("reply_draft:thread:2", "   ", 1_000L)
            dao.upsertValue("reply_draft;boundary", "Not a draft", 1_000L)
            dao.upsertValue("unrelated_key", "Ignore", 1_000L)

            val loadedDrafts = filterFallbackReplyDrafts(dao.getByKeyPrefix("reply_draft:"))
            assertEquals(mapOf("reply_draft:thread:1" to "Draft from metadata"), loadedDrafts)

            val merged =
                mergeThreadDraftPreviews(
                    threads = listOf(sampleThread(threadKey = "thread:1", preview = "Old snippet")),
                    draftsByThreadKey = emptyMap(),
                    fallbackDraftsByKey = loadedDrafts,
                )
            assertTrue(merged.single().hasDraft)
            assertEquals("Draft from metadata", merged.single().draftPreview)
        }

    @Test
    fun mainActivity_allNonOnboardingNavigationCallsSetLaunchSingleTop() {
        val mainActivityFile =
            listOf(
                File("src/main/kotlin/com/mysmsapp/privatesms/MainActivity.kt"),
                File("app/src/main/kotlin/com/mysmsapp/privatesms/MainActivity.kt"),
            ).firstOrNull(File::exists)
        assertTrue("MainActivity.kt must exist", mainActivityFile != null)
        val calls = extractNavControllerNavigateCalls(mainActivityFile!!.readText())
        assertTrue("Expected at least 38 navController.navigate calls, found ${calls.size}", calls.size >= 38)

        val onboardingPopCalls = calls.filter { it.trailingBlock.contains("popUpTo(AppRoutes.ONBOARDING)") }
        assertEquals(
            "Onboarding exit calls using popUpTo(AppRoutes.ONBOARDING) must remain intact",
            6,
            onboardingPopCalls.size,
        )

        val unprotectedCalls =
            calls.filterNot { call ->
                call.trailingBlock.contains("popUpTo(AppRoutes.ONBOARDING)") ||
                    call.trailingBlock.contains("launchSingleTop = true")
            }
        assertTrue(
            "Found non-onboarding navController.navigate calls without launchSingleTop = true:\n" +
                unprotectedCalls.joinToString("\n") { "L${it.lineNumber}: ${it.callText}" },
            unprotectedCalls.isEmpty(),
        )
    }

    @Test
    fun launchSingleTopNavigation_doubleTapsKeepSingleBackStackEntry() {
        var navControllerRef: NavHostController? = null
        composeRule.setContent {
            val navController = rememberNavController()
            navControllerRef = navController
            LaunchSingleTopTestNavHost(navController = navController)
        }
        composeRule.waitForIdle()
        val navController = requireNotNull(navControllerRef)

        assertDoubleTapKeepsSingleEntry(composeRule, navController, AppRoutes.VAULT_AND_RECYCLE_BIN, AppRoutes.VAULT_AND_RECYCLE_BIN)
        assertDoubleTapKeepsSingleEntry(composeRule, navController, AppRoutes.BACKUP, AppRoutes.BACKUP)
        assertDoubleTapKeepsSingleEntry(composeRule, navController, AppRoutes.APP_LOCK, AppRoutes.APP_LOCK)
        assertDoubleTapKeepsSingleEntry(
            composeRule = composeRule,
            navController = navController,
            route = ComposeDestination.createRoute(openSchedule = true),
            expectedPattern = AppRoutes.COMPOSE_PATTERN_WITH_ATTACHMENTS,
        ) { entry ->
            assertEquals(true, entry.arguments?.getBoolean(ComposeDestination.ARG_OPEN_SCHEDULE_SHEET))
        }
        assertDoubleTapKeepsSingleEntry(
            composeRule = composeRule,
            navController = navController,
            route = ComposeDestination.createRoute(scheduleUuid = "sched-42"),
            expectedPattern = AppRoutes.COMPOSE_PATTERN_WITH_ATTACHMENTS,
        ) { entry ->
            assertEquals("sched-42", entry.arguments?.getString(ComposeDestination.ARG_SCHEDULE_UUID))
        }
        assertDoubleTapKeepsSingleEntry(
            composeRule = composeRule,
            navController = navController,
            route =
                AppRoutes.composeRouteWithAttachments(
                    body = "Forwarded with media",
                    attachmentUris = listOf("content://media/1"),
                ),
            expectedPattern = AppRoutes.COMPOSE_PATTERN_WITH_ATTACHMENTS,
        ) { entry ->
            assertEquals("Forwarded with media", entry.arguments?.getString(ComposeDestination.ARG_BODY))
            assertEquals(
                listOf("content://media/1"),
                ComposeDestination.decodeAttachmentUris(
                    entry.arguments?.getString(ComposeDestination.ARG_ATTACHMENT_URIS),
                ),
            )
        }
    }

    private fun sampleThread(
        threadKey: String,
        preview: String,
    ): InboxThreadSummary =
        InboxThreadSummary(
            threadKey = threadKey,
            threadId = 1L,
            senderAddress = "+919876543210",
            displayTitle = "Alice",
            avatarInitials = "AL",
            snippet = preview,
            isMms = false,
            category = SmsCategory.PERSONAL,
            timestampEpochMs = 1_700_000_000_000L,
            formattedTimestamp = "10:00 AM",
            unreadCount = 0,
        )
}

@Composable
private fun LaunchSingleTopTestNavHost(navController: NavHostController) {
    NavHost(
        navController = navController,
        startDestination = AppRoutes.SETTINGS,
    ) {
        composable(AppRoutes.SETTINGS) { Text("Settings") }
        composable(AppRoutes.VAULT_AND_RECYCLE_BIN) { Text("Vault") }
        composable(AppRoutes.BACKUP) { Text("Backup") }
        composable(AppRoutes.APP_LOCK) { Text("App Lock") }
        composable(
            route = AppRoutes.COMPOSE_PATTERN_WITH_ATTACHMENTS,
            arguments =
                listOf(
                    navArgument(ComposeDestination.ARG_RECIPIENTS) {
                        type = NavType.StringType
                        defaultValue = ""
                    },
                    navArgument(ComposeDestination.ARG_BODY) {
                        type = NavType.StringType
                        defaultValue = ""
                    },
                    navArgument(ComposeDestination.ARG_SCHEDULE_UUID) {
                        type = NavType.StringType
                        defaultValue = ""
                    },
                    navArgument(ComposeDestination.ARG_OPEN_SCHEDULE_SHEET) {
                        type = NavType.BoolType
                        defaultValue = false
                    },
                    navArgument(ComposeDestination.ARG_ATTACHMENT_URIS) {
                        type = NavType.StringType
                        defaultValue = ""
                    },
                ),
        ) { Text("Compose") }
    }
}

private fun assertDoubleTapKeepsSingleEntry(
    composeRule: ComposeContentTestRule,
    navController: NavHostController,
    route: String,
    expectedPattern: String,
    verifyArgs: (NavBackStackEntry) -> Unit = {},
) {
    composeRule.runOnIdle {
        navController.navigate(route) { launchSingleTop = true }
        navController.navigate(route) { launchSingleTop = true }
    }
    composeRule.waitForIdle()

    val matchingEntries =
        navController.currentBackStack.value.filter { it.destination.route == expectedPattern }
    assertEquals(
        "Double-tap on $route must keep a single entry for $expectedPattern",
        1,
        matchingEntries.size,
    )
    verifyArgs(matchingEntries.single())

    composeRule.runOnIdle {
        assertTrue("Single popBackStack should return to origin", navController.popBackStack())
    }
    composeRule.waitForIdle()
    assertEquals(AppRoutes.SETTINGS, navController.currentDestination?.route)
}

private data class NavigateCallSite(
    val lineNumber: Int,
    val callText: String,
    val trailingBlock: String,
)

private fun extractNavControllerNavigateCalls(source: String): List<NavigateCallSite> {
    val marker = "navController.navigate("
    val results = mutableListOf<NavigateCallSite>()
    var searchIndex = 0
    while (searchIndex < source.length) {
        val start = source.indexOf(marker, searchIndex)
        if (start == -1) break
        val lineNumber = source.substring(0, start).count { it == '\n' } + 1
        val argsEnd = findBalancedDelimiterEnd(source, start + marker.length - 1, '(', ')')
        val blockStart = skipWhitespace(source, argsEnd)
        val hasTrailingBlock = blockStart < source.length && source[blockStart] == '{'
        val end =
            if (hasTrailingBlock) {
                findBalancedDelimiterEnd(source, blockStart, '{', '}')
            } else {
                argsEnd
            }
        val trailingBlock = if (hasTrailingBlock) source.substring(blockStart, end) else ""
        results += NavigateCallSite(lineNumber, source.substring(start, end), trailingBlock)
        searchIndex = end
    }
    return results
}

private fun skipWhitespace(
    source: String,
    startIndex: Int,
): Int {
    var cursor = startIndex
    while (cursor < source.length && source[cursor].isWhitespace()) {
        cursor++
    }
    return cursor
}

private fun findBalancedDelimiterEnd(
    source: String,
    openIndex: Int,
    openChar: Char,
    closeChar: Char,
): Int {
    var depth = 1
    var cursor = openIndex + 1
    while (cursor < source.length && depth > 0) {
        if (source[cursor] == openChar) {
            depth++
        } else if (source[cursor] == closeChar) {
            depth--
        }
        cursor++
    }
    return cursor
}
