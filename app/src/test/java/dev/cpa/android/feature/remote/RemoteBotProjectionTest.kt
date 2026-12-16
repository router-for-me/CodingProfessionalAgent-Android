package dev.cpa.android.feature.remote

import dev.cpa.android.data.repository.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class RemoteBotProjectionTest {
    private fun user(id: String, text: String) = RemoteEntry(id, "user", text,
        details = RemoteEntryDetails(content = listOf(RemoteContent.Text(text))))
    private fun assistant(id: String, vararg blocks: RemoteContent) = RemoteEntry(id, "assistant", "",
        details = RemoteEntryDetails(content = blocks.toList()))
    private val notify = RemoteContent.ToolCall("n|suffix", "bot_notify_user", buildJsonObject { put("message", "Alert") })
    private val result = RemoteEntry("r", "toolResult", "", details = RemoteEntryDetails(toolCallId = "n",
        displayMetadata = buildJsonObject { put("message", " Delivered ") }))

    @Test fun internalWakeupsSeparateBubblesAndOnlyExposeSuccessfulNotifications() {
        val wakeup = user("u", "wakeup")
        val message = assistant("a", RemoteContent.Text("private"), notify)
        val duplicate = result.copy(id = "duplicate", details = result.details.copy(isError = true, createdAt = 42.0))
        val entries = listOf(wakeup, message, result, duplicate, wakeup.copy(id = "u2"), message.copy(id = "b"),
            wakeup.copy(id = "u3"), assistant("c", RemoteContent.Thinking("private")))
        val turns = remoteBotTurns(entries, true) { "internal" }.map { it as RemoteTurn.Assistant }
        assertEquals(listOf("turn:a", "turn:b"), turns.map { it.id })
        assertEquals(listOf(BotBodySegment.Notify("n|suffix", "Delivered")), turns.first().botBodySegments())
        assertEquals(listOf(BotBodySegment.Notify("n|suffix", "Alert")), turns.last().botBodySegments())
        assertEquals(42.0, turns.first().completedAt)
        assertFalse(turns.last().live)
        val failed = listOf(message, result.copy(details = result.details.copy(isError = true)))
        assertTrue(remoteBotTurns(failed, true) { "internal" }.isEmpty())
        assertFalse(isSilentInternalTurn(listOf(message), true) { "internal" })
    }

    @Test fun legacyWakeupDoesNotHideExplicitReplyAndToolsSeparateParagraphs() {
        val wake = user("u", "  [CPA Bot Initial Wakeup] You have been started or resumed.\nContext")
        val ask = RemoteContent.ToolCall("q", "ask", buildJsonObject { put("query", "Question?") })
        val reply = assistant("v", RemoteContent.Text("One\n"), RemoteContent.Thinking("private"),
            RemoteContent.Text(" "), RemoteContent.Text("Two"), ask)
        val entries = listOf(wake, assistant("a", RemoteContent.Text("private")), reply)
        val turn = remoteBotTurns(entries, false) { if (it.id == "v") "visible" else null }.single() as RemoteTurn.Assistant
        assertEquals(listOf(BotBodySegment.Text("One\n\nTwo"), BotBodySegment.Ask("q", "Question?")), turn.botBodySegments())
        val pending = user("q", "later").copy(pendingStatus = "queue")
        val tail = listOf(wake, user("s", "[System notice] preparing"), pending)
        assertTrue(isSilentInternalTurn(tail, true) { if (it.id == "s") "internal" else null })
        assertFalse(isSilentInternalTurn(listOf(wake), true) { "visible" })
        assertTrue((remoteBotTurns(listOf(wake), true) { "visible" }.last() as RemoteTurn.Assistant).live)
    }

    @Test fun unreadRequiresVisibleReplyDeliveredToolOrEnhancementFailure() {
        fun unread(json: String, current: String = "read", viewed: Boolean = false) =
            botStreamUnread(Json.parseToJsonElement(json).jsonObject, current, viewed)
        val reply = """{"type":"assistant-end","entry":{"id":"a","kind":"assistant","visibility":"visible","content":[{"type":"text","text":"Hi"}]}}"""
        assertNull(unread(reply.replace("visible", "internal")))
        assertNull(unread(reply.replace("Hi", " ")))
        assertEquals("unread", unread(reply))
        assertNull(unread(reply, "error"))
        assertNull(unread(reply, viewed = true))
        assertEquals("error", unread("""{"type":"assistant-end","entry":{"id":"a","kind":"assistant","status":"error"}}"""))
        val tool = """{"type":"tool-end","toolName":"bot_notify_user","result":{"isError":false,"displayMetadata":{"message":"Hi"}}}"""
        assertNull(unread(tool.replace("false", "true")))
        assertEquals("unread", unread(tool))
        assertNull(unread(tool.replace("bot_notify_user", "read")))
        assertEquals("unread", unread("""{"type":"tool-end","toolName":"ask","result":{"details":{"text":"Question?"}}}"""))
        assertNull(unread("""{"type":"error"}"""))
        assertEquals("error", unread("""{"type":"error","preflightCode":"system_prompt_enhancement_no_model"}"""))
    }
}
