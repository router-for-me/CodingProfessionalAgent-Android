package dev.cpa.android.feature.remote

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import dev.cpa.android.core.designsystem.CpaTheme
import dev.cpa.android.core.localization.AppLocaleRule
import dev.cpa.android.data.repository.*
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class BotViewsTest {
    @get:Rule(order = 0) val language = AppLocaleRule("en")
    @get:Rule(order = 1) val compose = createComposeRule()

    private val bot = RemoteBot(id = "bot", name = "Watcher", sessionId = "session", modelId = "m",
        reasoning = null, systemPrompt = "  inspect\n", isPaused = true, lastError = null)
    private val desktop = BotDesktop("a", "Laptop", RemoteCapabilities(listOf(
        RemoteModel("m", "Primary", reasoningLevels = listOf(RemoteReasoningOption("low"), RemoteReasoningOption("high"))),
        RemoteModel("plain", "Plain")), RemoteDefaults(reasoningLevel = "high")), available = true)

    @Test fun homeShowsOnlySupportedBotsAndOpensTheirOwnSession() {
        val repo = UiFakeRepository().apply {
            sessions.value = mapOf("c" to listOf(RemoteSession("session", "Hidden duplicate", pinned = true, botId = bot.id)))
        }
        val vm = homeViewModel(repo)
        var opened: Pair<String, String>? = null
        compose.setContent { CpaTheme { RemoteHomeRoute(vm, { id, session -> opened = id to session }, {}) } }
        compose.onNodeWithText("Bot").assertDoesNotExist()
        compose.onNodeWithText("Hidden duplicate").assertDoesNotExist()
        val caps = desktop.capabilities.copy(bots = listOf(bot))
        compose.runOnIdle { repo.capabilities.value = mapOf("c" to caps) }
        compose.onNodeWithText("Watcher").performClick()
        compose.runOnIdle {
            assertEquals("c" to "session", opened)
            repo.capabilities.value = mapOf("c" to caps.copy(defaults = RemoteDefaults(botEnabled = false)))
        }
        compose.onNodeWithText("Watcher").assertDoesNotExist()
        compose.onNodeWithText("Hidden duplicate").assertDoesNotExist()
    }

    @Test fun snapshotBotHidesContextUsageEvenBeforeSessionListSyncs() {
        val repo = UiFakeRepository().apply {
            showContextUsage.value = true
            capabilities.value = mapOf("c" to RemoteCapabilities(listOf(RemoteModel("m", contextWindow = 1000.0)), RemoteDefaults(modelId = "m")))
            val details = RemoteEntryDetails(usage = buildJsonObject { put("totalTokens", 500) })
            thread("session").value = RemoteThread("c", "session", listOf(RemoteEntry("a", "assistant", "reply", details = details)))
        }
        val vm = threadViewModel(repo, "session")
        compose.setContent { CpaTheme { RemoteThreadRoute(vm) {} } }
        compose.onNodeWithText("Context used: 50%").assertExists()
        compose.runOnIdle {
            val thread = repo.thread("session")
            thread.value = thread.value.copy(snapshotBotId = bot.id)
        }
        compose.onNodeWithText("Context used: 50%").assertDoesNotExist()
    }

    @Test fun botThreadHidesInternalTextAndOpensBotSettingsInsteadOfChatControls() {
        val repo = UiFakeRepository().apply {
            connections.value = listOf(ConnectionSummary("c", "Laptop", "http://desktop:1", true, ConnectionPhase.Connected))
            capabilities.value = mapOf("c" to desktop.capabilities.copy(bots = listOf(bot)))
            sessions.value = mapOf("c" to listOf(RemoteSession("session", "Chat", botId = bot.id)))
            thread("session").value = RemoteThread("c", "session", listOf(
                RemoteEntry("u", "user", "private wakeup", details = RemoteEntryDetails(visibility = "internal")),
                RemoteEntry("q", "user", "public message", details = RemoteEntryDetails(visibility = "visible"))))
        }
        val vm = threadViewModel(repo, "session")
        compose.setContent { CpaTheme { RemoteThreadRoute(vm) {} } }
        compose.onNodeWithTag("thread-title").assertTextEquals("Watcher")
        compose.onNodeWithText("private wakeup").assertDoesNotExist()
        compose.onNodeWithText("public message").assertExists()
        compose.onNodeWithTag("thread-new").assertDoesNotExist()
        compose.onNodeWithText("Resume").assertExists()
        compose.onNodeWithTag("thread-more").performClick()
        compose.onNodeWithText("Edit Bot").performClick()
        compose.onNodeWithText("Save Changes").assertExists()
    }
    @Test fun collapsedGroupKeepsCreateAndDeleteRequiresConfirmation() {
        val collapsed = mutableStateOf(true)
        val row = HomeBot("a", bot, 1.0, true, "Laptop", "error")
        var deleted: HomeBot? = null
        compose.setContent { CpaTheme { LazyColumn {
            botSection(listOf(row), collapsed.value, { collapsed.value = !collapsed.value }, {}, {}, {}, {}, { deleted = it })
        } } }
        compose.onNodeWithText("Watcher").assertDoesNotExist()
        compose.onNodeWithContentDescription("New Bot").assertHasClickAction()
        compose.onNodeWithText("Bot").performClick()
        compose.onNodeWithContentDescription("Paused after 3 consecutive failures", substring = true)
            .performTouchInput { longClick() }
        compose.onNodeWithText("Resume").assertExists()
        compose.onNodeWithText("Delete Bot").performClick()
        compose.onNodeWithText("conversation history", substring = true).assertExists()
        compose.runOnIdle { assertNull(deleted) }
        compose.onNodeWithText("Delete").performClick()
        compose.runOnIdle { assertEquals(row, deleted) }
    }

    @Test fun revokedPersistentCanBeReplacedBeforeSavingBot() {
        var result: BotInput? = null
        compose.setContent { CpaTheme {
            BotFormSheet(listOf(desktop), "a", bot.copy(reasoning = "persistent"), false, null, {}, {}) { _, input, patch ->
                assertTrue(patch)
                result = input
            }
        } }
        compose.onNodeWithText("no longer supports Persistent", substring = true).assertExists()
        compose.onNodeWithText("Persistent").performClick()
        compose.onNodeWithText("High").performClick()
        compose.onNodeWithText("no longer supports Persistent", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Save Changes").performClick()
        compose.runOnIdle { assertEquals("high", result?.reasoning) }
    }

    @Test fun createRequiresExplicitReselectionAfterDisconnectAndUsesNewDefaults() {
        val other = desktop.copy(id = "b", name = "Studio", capabilities = desktop.capabilities.copy(defaults = RemoteDefaults()))
        val targets = mutableStateOf(listOf(desktop, other))
        var result: Pair<String, BotInput>? = null
        compose.setContent { CpaTheme {
            BotFormSheet(targets.value, "a", null, false, null, {}, {}) { id, input, _ -> result = id to input }
        } }
        compose.onNodeWithText("Create Bot").assertIsNotEnabled()
        compose.onNodeWithContentDescription("e.g. Service Health Watcher").performTextInput("  Watcher  ")
        compose.onNodeWithText("Create Bot").assertIsEnabled()
        compose.runOnIdle { targets.value = listOf(other) }
        compose.onNodeWithText("Create Bot").assertIsNotEnabled()
        compose.onNode(hasText("Desktop") and hasClickAction()).performClick()
        compose.onNodeWithText("Studio").performClick()
        compose.onNodeWithText("Create Bot").performClick()
        compose.runOnIdle { assertEquals("b" to BotInput("Watcher", "m", "low", ""), result) }
    }

    @Test fun editPreservesInheritedReasoningUnlessNewModelRequiresClear() {
        val results = mutableListOf<Pair<BotInput, Boolean>>()
        compose.setContent { CpaTheme {
            BotFormSheet(listOf(desktop), "a", bot, false, null, {}, {}) { _, input, patch -> results += input to patch }
        } }
        compose.onNodeWithText("Desktop").assertDoesNotExist()
        compose.onNodeWithText("Save Changes").performClick()
        compose.onNodeWithText("Primary").performClick()
        compose.onNodeWithText("Plain").performClick()
        compose.onNodeWithText("Reasoning Effort").assertDoesNotExist()
        compose.onNodeWithText("Save Changes").performClick()
        compose.runOnIdle { assertEquals(listOf(BotInput("Watcher", "m", null, bot.systemPrompt) to false,
            BotInput("Watcher", "plain", null, bot.systemPrompt) to true), results) }
    }
}
