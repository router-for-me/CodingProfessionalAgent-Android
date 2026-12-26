package dev.cpa.android.data.repository

import dev.cpa.android.core.network.*
import dev.cpa.android.core.storage.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RemoteCapabilitiesRepositoryTest {
    private class Vault : ConnectionVault {
        override suspend fun load() = listOf(StoredConnection("c", "Desktop", "https://desktop.example/", "", false))
        override suspend fun upsert(connection: StoredConnection) = Unit
        override suspend fun remove(id: String) = Unit
    }
    private class Wire : DesktopTransport {
        lateinit var listener: DesktopTransport.Listener
        val calls = mutableListOf<JsonObject>()
        var reject = false
        var sessions = """[{"id":"s","title":"Session","modelId":"m","reasoningEffort":"medium","speed":"standard","updatedAt":123}]"""
        var runs = "[]"
        var bots: String? = null
        var botReply = "true"
        var projects = "[]"
        var snapshot = """{"entries":[]}"""
        var dropNextMeta = false
        var hold = false
        var models = """[{"id":"m","supportsFast":true,"reasoningLevels":[{"id":"medium"},{"id":"high"},{"id":"ultra"}]}]"""
        override suspend fun authenticate(password: String) = Unit
        override fun close() = Unit
        override fun openSocket(listener: DesktopTransport.Listener): DesktopTransport.Socket {
            this.listener = listener
            listener.onText("""{"type":"hello","clientId":"test"}""")
            return object : DesktopTransport.Socket {
                override fun close() = Unit
                override fun send(text: String): Boolean {
                    val call = Json.parseToJsonElement(text).jsonObject
                    calls += call
                    val method = call["method"]!!.jsonPrimitive.content
                    if (method == "session:setMeta" && dropNextMeta) {
                        dropNextMeta = false
                        return true
                    }
                    val result = when (method) {
                        "session:search" -> """[{"sessionId":"s","title":"Found","matchType":"content","snippet":"text","updatedAt":12}]"""
                        "bot:list" -> bots ?: "null"
                        "bot:create", "bot:update", "bot:pause", "bot:resume" -> botReply
                        "session:getActiveRuns" -> runs
                        "session:listSessions" -> sessions
                        "session:get" -> snapshot
                        "kvstore:get" -> when (call["args"]!!.jsonArray[0].jsonPrimitive.content) {
                            "projects" -> projects
                            "cachedModels" -> models
                            "app-state" -> """{"settings":{"modelId":"m","speed":"standard"}}"""
                            else -> "[]"
                        }
                        else -> "true"
                    }
                    if (!hold) listener.onText(if (reject || (method == "bot:list" && bots == null)) """{"type":"rpc_error","id":${call["id"]},"error":"denied"}"""
                        else """{"type":"rpc_result","id":${call["id"]},"result":$result}""")
                    return true
                }
            }
        }
        fun event(kind: String, data: String) = listener.onText(buildJsonObject {
            put("type", "event"); put("event", buildJsonObject { put("kind", kind); put("data", data) })
        }.toString())
        fun lastArgs() = calls.last()["args"]!!.jsonArray
    }
    @Test fun botLifecyclePreservesReasoningPatchAndClearsStaleSupportOnRejection() = runTest {
        val active = """{"id":"b","sessionId":"s","modelId":"m","name":"Watcher"}"""
        val wire = Wire().apply { bots = "[]"; botReply = active }
        val repo = DefaultRemoteDesktopRepository(Vault(), backgroundScope) { wire }
        runCurrent(); repo.onForeground(); runCurrent()
        fun caps() = repo.capabilities.value.getValue("c")
        assertTrue(caps().showsBots)
        val input = BotInput("Watcher", "m", null, "  keep line breaks\n")
        assertEquals("s", repo.saveBot("c", null, input, true).sessionId)
        assertFalse("reasoningEffort" in wire.lastArgs().single().jsonObject)
        repo.saveBot("c", "b", input, false)
        assertFalse("reasoningEffort" in wire.lastArgs()[1].jsonObject)
        repo.saveBot("c", "b", input, true)
        assertEquals(JsonNull, wire.lastArgs()[1].jsonObject["reasoningEffort"])
        wire.botReply = """{"id":"b","sessionId":"s","status":"paused","pauseReason":"consecutive_failures"}"""
        repo.setBotPaused("c", "b", true)
        assertTrue(caps().botFor("s")!!.pausedByFailure)
        wire.botReply = active
        repo.setBotPaused("c", "b", false)
        assertFalse(caps().botFor("s")!!.isPaused)
        wire.event("bot:settings-updated", """{"bot":{"enabled":false}}"""); runCurrent()
        assertFalse(caps().showsBots)
        wire.event("bot:settings-updated", """{"enabled":true}"""); runCurrent()
        assertTrue(caps().showsBots)
        repo.deleteBot("c", "b")
        assertTrue(caps().bots!!.isEmpty())
        wire.event("bot:updated", """{"bot":$active}"""); runCurrent()
        assertNotNull(caps().botFor("s"))
        wire.bots = null
        repo.refresh("c")
        assertNull(caps().bots)
        assertFalse(caps().showsBots)
    }

    @Test fun botRejectionRemovesOnlyUnconfirmedFollowUps() = runTest {
        val wire = Wire().apply { sessions = """[{"id":"s","botId":"b","modelId":"m"}]""" }
        val repo = DefaultRemoteDesktopRepository(Vault(), backgroundScope) { wire }
        runCurrent(); repo.onForeground(); runCurrent()
        wire.event("session:run-status", """{"sessionId":"s","runId":"r","status":"running"}"""); runCurrent()
        val thread = repo.observeThread("c", "s")
        wire.hold = true
        for (confirmed in listOf(false, true)) {
            val sent = async { runCatching { repo.sendFollowUp("c", "s", "hello", emptyList(), emptyList()) } }
            runCurrent()
            val call = wire.calls.last()
            val entry = thread.value.entries.single()
            if (confirmed) {
                wire.event("session:stream-event", """{"sessionId":"s","runId":"r","event":{"type":"follow-up-pending",
                    "userEntryId":"${entry.id}","pendingStatus":"queue","createdAt":123}}""")
                runCurrent()
            }
            wire.listener.onText("""{"type":"rpc_error","id":${call["id"]},"error":"denied"}""")
            assertTrue(sent.await().isFailure)
            if (confirmed) assertEquals("queue", thread.value.entries.single().pendingStatus)
            else assertTrue(thread.value.entries.isEmpty())
        }
    }

    @Test fun newerBotUnreadSurvivesReconnectAndMetadataAheadOfHistory() = runTest {
        fun session(time: Int) = """{"id":"s","botId":"b","unread":true,"updatedAt":$time}"""
        val wire = Wire().apply { sessions = "[${session(100)}]" }
        val repo = DefaultRemoteDesktopRepository(Vault(), backgroundScope) { wire }
        runCurrent(); repo.onForeground(); runCurrent()
        repo.onBackground()
        repo.beginViewing("c", "s"); repo.endViewing("c", "s")
        wire.sessions = "[${session(200)}]"
        repo.onForeground(); runCurrent()
        fun unread() = repo.sessions.value.getValue("c").single().unread
        fun writes() = wire.calls.count { it["method"] == JsonPrimitive("session:setMeta") }
        assertEquals("unread", unread())
        assertEquals(0, writes())

        repo.beginViewing("c", "s"); runCurrent(); repo.endViewing("c", "s")
        assertEquals("read", unread())
        assertEquals(1, writes())
        wire.event("session:meta-updated", session(300)); runCurrent()
        assertEquals("unread", unread())
        assertEquals(1, writes())

        repo.beginViewing("c", "s"); repo.endViewing("c", "s")
        wire.sessions = "[${session(400)}]"
        runCurrent()
        assertEquals(400L, repo.sessions.value.getValue("c").single().updatedAt)
        assertEquals("unread", unread())
        assertEquals(1, writes())
    }

    @Test fun persistentUsesCatalogIdsAndBotsIgnoreComposerAllowlist() {
        val models = parseRemoteModels(Json.parseToJsonElement("""[{"id":"m","reasoningLevels":[
            {"id":"persistent"},{"id":"high"},{"id":"low"},{"id":"high"},{"id":"ultra"},
            {"id":"alias","requestValue":"persistent","labelKey":"composer.reasoning.persistent"}]}]"""))
        val caps = RemoteCapabilities(models)
        assertEquals(listOf("low", "high", "persistent", "alias"), caps.reasoningChoices("m").map { it.id })
        assertEquals("high", caps.preferredReasoning("m"))
        assertEquals("alias", caps.preferredReasoning("m", "alias"))
        val limited = caps.copy(defaults = RemoteDefaults(reasoningLevel = "persistent", enableAll = false,
            enabledReasoningLevels = mapOf("m" to setOf("low"))))
        assertEquals("low", limited.preferredReasoning("m", "persistent"))
        assertEquals("persistent", limited.preferredReasoning("m", forBot = true))
    }

    @Test fun onlyPersistentIsDelegatedAndRevokedSessionEffortFallsBack() = runTest {
        val wire = Wire().apply {
            models = """[{"id":"m","reasoningLevels":[{"id":"persistent"}]}]"""
            sessions = """[{"id":"s","modelId":"m"}]"""
        }
        val repo = DefaultRemoteDesktopRepository(Vault(), backgroundScope) { wire }
        runCurrent(); repo.onForeground(); runCurrent()
        repo.send("c", "s", "first")
        assertEquals(JsonPrimitive("persistent"), wire.lastArgs().single().jsonObject["reasoningEffort"])
        wire.models = """[{"id":"m","reasoningLevels":[{"id":"low"}]}]"""
        wire.sessions = """[{"id":"s","modelId":"m","reasoningEffort":"persistent"}]"""
        repo.refresh("c")
        repo.send("c", "s", "next")
        assertEquals(JsonPrimitive("low"), wire.lastArgs().single().jsonObject["reasoningEffort"])
    }

    @Test fun revokedBotPersistentBlocksDelegationAndEditBeforeRpc() = runTest {
        val wire = Wire().apply {
            bots = """[{"id":"b","sessionId":"s","modelId":"m","reasoningEffort":"persistent"}]"""
            snapshot = """{"entries":[{"id":"u","kind":"user","text":"first"}]}"""
        }
        val repo = DefaultRemoteDesktopRepository(Vault(), backgroundScope) { wire }
        runCurrent(); repo.onForeground(); runCurrent()
        repo.openThread("c", "s")
        val count = wire.calls.size
        assertTrue(runCatching { repo.send("c", "s", "next") }.exceptionOrNull() is BotPersistentUnavailable)
        assertTrue(runCatching { repo.editMessage("c", "s", "u", "edited", emptyList()) }.exceptionOrNull() is BotPersistentUnavailable)
        assertFalse(repo.observeThread("c", "s").value.outcomeUnknown)
        assertEquals(count, wire.calls.size)
    }

    @Test fun botMessagesQueueWithoutProjectOrSpeedAndSilentRunsStayRead() = runTest {
        val wire = Wire().apply {
            bots = """[{"id":"b","sessionId":"s","modelId":"m","reasoningEffort":"high"}]"""
            sessions = """[{"id":"s","botId":"b","projectId":"p","branch":"main"}]"""
        }
        val repo = DefaultRemoteDesktopRepository(Vault(), backgroundScope) { wire }
        runCurrent(); repo.onForeground(); runCurrent()
        wire.event("session:run-status", """{"sessionId":"s","runId":"r","status":"running"}"""); runCurrent()
        repo.sendFollowUp("c", "s", "hello", emptyList(), emptyList())
        val request = wire.lastArgs().single().jsonObject
        assertEquals(JsonPrimitive("queue"), request["followUpMode"])
        assertEquals(JsonPrimitive("high"), request["reasoningEffort"])
        assertEquals(JsonNull, request["projectId"])
        assertEquals(JsonNull, request["branch"])
        assertFalse("speed" in request)
        assertEquals("queue", repo.observeThread("c", "s").value.entries.single().pendingStatus)
        fun reply(visibility: String) {
            wire.event("session:stream-event", """{"sessionId":"s","runId":"r","event":{"type":"assistant-end",
                "entry":{"id":"a","kind":"assistant","visibility":"$visibility","content":[{"type":"text","text":"done"}]}}}""")
            runCurrent()
        }
        reply("internal")
        wire.event("session:run-status", """{"sessionId":"s","runId":"r","status":"idle"}"""); runCurrent()
        assertEquals("read", repo.sessions.value.getValue("c").single().unread)
        reply("visible")
        assertEquals("unread", repo.sessions.value.getValue("c").single().unread)
        assertFalse(wire.calls.any { it["method"] == JsonPrimitive("session:setMeta") })
    }

    @Test fun archiveRequiresFreshRunSnapshotEvenWhenCachedSessionIsIdle() = runTest {
        val wire = Wire()
        val repo = DefaultRemoteDesktopRepository(Vault(), backgroundScope) { wire }
        runCurrent(); repo.onForeground(); runCurrent()
        wire.runs = """[{"sessionId":"s","runId":"r","status":"running"}]"""
        assertEquals(ArchiveResult(0, 0), repo.archiveCompleted("c", null))
        wire.runs = "null"
        assertTrue(runCatching { repo.archiveCompleted("c", null) }.isFailure)
        assertFalse(wire.calls.any { it["method"] == JsonPrimitive("session:setMeta") })
    }

    @Test fun archiveContinuesAfterLostReceiptWithoutRetrying() = runTest {
        val wire = Wire().apply { sessions = """[{"id":"a"},{"id":"b"}]""" }
        val repo = DefaultRemoteDesktopRepository(Vault(), backgroundScope) { wire }
        runCurrent(); repo.onForeground(); runCurrent()
        wire.dropNextMeta = true
        assertEquals(ArchiveResult(2, 1), repo.archiveCompleted("c", null))
        val writes = wire.calls.filter { it["method"] == JsonPrimitive("session:setMeta") }
        assertEquals(listOf("a", "b"), writes.map { it["args"]!!.jsonArray.single().jsonObject["id"]!!.jsonPrimitive.content })
        assertTrue(repo.observeThread("c", "a").value.outcomeUnknown)
    }

    @Test fun archiveDoesNotLoadUnopenedHistoriesOnRefresh() = runTest {
        val wire = Wire().apply { sessions = """[{"id":"opened"},{"id":"unopened"}]""" }
        val repo = DefaultRemoteDesktopRepository(Vault(), backgroundScope) { wire }
        runCurrent(); repo.onForeground(); runCurrent()
        repo.observeThread("c", "opened")
        assertEquals(ArchiveResult(2, 2), repo.archiveCompleted("c", null))
        wire.sessions = "[]"
        repo.refresh("c")
        val reads = wire.calls.filter { it["method"] == JsonPrimitive("session:get") }
        assertEquals(JsonPrimitive("opened"), reads.single()["args"]!!.jsonArray.first())
    }

    @Test fun archiveCompletedIncludesPinnedButSkipsBotsRunningChildrenAndOtherGroups() = runTest {
        val wire = Wire().apply {
            runs = """[{"sessionId":"busy","runId":"r","status":"running"}]"""
            sessions = """[{"id":"pin","pinned":true,"projectId":"p","updatedAt":123},
                {"id":"busy","projectId":"p"},{"id":"bot","botId":"b","projectId":"p"},
                {"id":"child","parentSessionId":"pin"},{"id":"unknown","projectId":"missing"},{"id":"free"}]"""
        }
        val repo = DefaultRemoteDesktopRepository(Vault(), backgroundScope) { wire }
        runCurrent(); repo.onForeground(); runCurrent()
        assertEquals(ArchiveResult(1, 1), repo.archiveCompleted("c", "p"))
        assertEquals(JsonPrimitive(123), wire.lastArgs().single().jsonObject["updatedAt"])
        assertEquals(ArchiveResult(0, 0), repo.archiveCompleted("c", "p"))
        assertEquals(ArchiveResult(1, 1), repo.archiveCompleted("c", null))
        assertEquals(setOf("busy", "bot", "unknown"), repo.sessions.value["c"]!!.map { it.id }.toSet())
    }
    @Test fun configuredCreationProjectsMetadataBeforeFirstSendWithoutBroadcast() = runTest {
        val wire = Wire().apply { projects = """[{"id":"p","name":"Project"}]""" }
        val repo = DefaultRemoteDesktopRepository(Vault(), backgroundScope) { wire }
        runCurrent(); repo.onForeground(); runCurrent()
        val id = java.util.UUID.randomUUID().toString()
        repo.createConfiguredSession("c", id, "New", RemoteNewSessionOptions("p", "feature", "worktree", "m", "high", "fast"))
        val meta = wire.lastArgs().single().jsonObject
        assertEquals(JsonPrimitive("worktree"), meta["workLocation"])
        assertEquals(JsonPrimitive("feature"), meta["branch"])
        repo.send("c", id, "first prompt")
        val request = wire.lastArgs().single().jsonObject
        assertEquals(JsonPrimitive("p"), request["projectId"])
        assertEquals(JsonPrimitive("feature"), request["branch"])
        assertEquals(JsonPrimitive("m"), request["modelId"])
        assertEquals(JsonPrimitive("high"), request["reasoningEffort"])
        assertEquals(JsonPrimitive("fast"), request["speed"])
        val count = wire.calls.size
        assertTrue(runCatching { repo.createConfiguredSession("c", id, "Duplicate", RemoteNewSessionOptions()) }.isFailure)
        assertEquals(count, wire.calls.size)
    }
    @Test fun configuredCreationValidatesCapabilitiesAndNormalizesUnsupportedFast() = runTest {
        val wire = Wire().apply { models = """[{"id":"plain","reasoningLevels":[]}]""" }
        val repo = DefaultRemoteDesktopRepository(Vault(), backgroundScope) { wire }
        runCurrent(); repo.onForeground(); runCurrent()
        val id = java.util.UUID.randomUUID().toString()
        val count = wire.calls.size
        assertTrue(runCatching { repo.createConfiguredSession("c", id, "Invalid", RemoteNewSessionOptions(modelId = "missing")) }.isFailure)
        assertTrue(runCatching { repo.createConfiguredSession("c", id, "Invalid", RemoteNewSessionOptions(workLocation = "invalid")) }.isFailure)
        assertEquals(count, wire.calls.size)
        repo.createConfiguredSession("c", id, "Plain", RemoteNewSessionOptions(modelId = "plain", speed = "fast"))
        assertEquals(JsonPrimitive("standard"), wire.lastArgs().single().jsonObject["speed"])
        assertEquals(JsonPrimitive("off"), wire.lastArgs().single().jsonObject["reasoningEffort"])
    }
    @Test fun searchUsesBoundedDesktopProtocolAndKeepsConnectionIdentity() = runTest {
        val wire = Wire()
        val repo = DefaultRemoteDesktopRepository(Vault(), backgroundScope) { wire }
        runCurrent(); repo.onForeground(); runCurrent()
        val result = repo.searchSessions("c", " text ").single()
        assertEquals(Json.parseToJsonElement("""["text",30]"""), wire.lastArgs())
        assertEquals(RemoteSearchResult("c", "s", "Found", 12, false, "text"), result)
    }
    @Test fun runActionsUseEmptyPromptAndRejectRunningOrUnknownSessions() = runTest {
        val wire = Wire()
        val repo = DefaultRemoteDesktopRepository(Vault(), backgroundScope) { wire }
        runCurrent(); repo.onForeground(); runCurrent()
        wire.snapshot = """{"entries":[{"id":"u","kind":"user","content":[]}]}"""
        repo.openThread("c", "s")
        for (action in RemoteRunAction.entries) {
            repo.runAction("c", "s", action)
            val call = wire.calls.last { it["method"] == JsonPrimitive("session:delegateRun") }
            val request = call["args"]!!.jsonArray.single().jsonObject
            assertEquals(JsonPrimitive(action.wireValue), request["action"])
            assertEquals(JsonPrimitive(""), request["text"])
            assertEquals(JsonPrimitive("s"), request["sessionId"])
            assertFalse(request.containsKey("userEntryId"))
            assertTrue(request["requestId"]!!.jsonPrimitive.content.startsWith(action.wireValue + "-"))
        }
        wire.event("session:run-status", """{"sessionId":"s","runId":"r","status":"running"}"""); runCurrent()
        val count = wire.calls.size
        assertTrue(runCatching { repo.runAction("c", "s", RemoteRunAction.Resume) }.isFailure)
        assertEquals(count, wire.calls.size)
        wire.event("session:run-status", """{"sessionId":"s","runId":"r","status":"idle"}"""); runCurrent()
        wire.hold = true
        val pending = launch { runCatching { repo.runAction("c", "s", RemoteRunAction.Compact) } }
        runCurrent(); pending.cancel(); runCurrent()
        assertTrue(repo.observeThread("c", "s").value.outcomeUnknown)
        wire.hold = false
        val after = wire.calls.size
        assertTrue(runCatching { repo.runAction("c", "s", RemoteRunAction.Resume) }.isFailure)
        assertEquals(after, wire.calls.size)
    }
    @Test fun resumeRejectsEmptyDoneAndOrdinaryErrorsWithoutSendingAndAcceptsInterrupted() = runTest {
        val wire = Wire(); val repo = DefaultRemoteDesktopRepository(Vault(), backgroundScope) { wire }
        runCurrent(); repo.onForeground(); runCurrent()
        for (snapshot in listOf("""{"entries":[]}""", """{"entries":[{"id":"a","kind":"assistant","status":"done"}]}""",
            """{"entries":[{"id":"a","kind":"assistant","status":"error","errorMessage":"ordinary"}]}""")) {
            wire.snapshot = snapshot; repo.openThread("c", "s")
            val count = wire.calls.size
            assertTrue(runCatching { repo.runAction("c", "s", RemoteRunAction.Resume) }.isFailure)
            assertEquals(count, wire.calls.size)
        }
        wire.snapshot = """{"entries":[{"id":"a","kind":"assistant","status":"aborted"}]}"""
        repo.openThread("c", "s"); repo.runAction("c", "s", RemoteRunAction.Resume)
        assertEquals(1, wire.calls.count { it["method"] == JsonPrimitive("session:delegateRun") })
        repo.openThread("c", "child")
        val count = wire.calls.size
        assertTrue(runCatching { repo.runAction("c", "child", RemoteRunAction.Resume) }.isFailure)
        assertEquals(count, wire.calls.size)
    }
    @Test fun stopConfirmationSetsFallbackAndNewRunClearsIt() = runTest {
        val wire = Wire(); val repo = DefaultRemoteDesktopRepository(Vault(), backgroundScope) { wire }
        runCurrent(); repo.onForeground(); runCurrent()
        wire.event("session:run-status", """{"sessionId":"s","runId":"r1","status":"running"}"""); runCurrent()
        repo.stop("c", "s")
        assertTrue(repo.observeThread("c", "s").value.wasStopped)
        wire.event("session:run-status", """{"sessionId":"s","runId":"r1","status":"idle"}"""); runCurrent()
        assertTrue(repo.observeThread("c", "s").value.canResume())
        wire.event("session:run-status", """{"sessionId":"s","runId":"r2","status":"running"}"""); runCurrent()
        assertFalse(repo.observeThread("c", "s").value.wasStopped)
        assertFalse(repo.observeThread("c", "s").value.canResume())
    }
    @Test fun runtimeAndMetadataUseDesktopWireArguments() = runTest {
        val wire = Wire()
        val repo = DefaultRemoteDesktopRepository(Vault(), backgroundScope) { wire }
        runCurrent(); repo.onForeground(); runCurrent()
        assertEquals(listOf("medium", "high"), repo.capabilities.value["c"]!!.reasoningChoices("m").map { it.id })
        repo.setSessionRuntime("c", "s", reasoningEffort = "high")
        assertEquals(Json.parseToJsonElement("""[{"id":"s","reasoningEffort":"high"}]"""), wire.lastArgs())
        repo.send("c", "s", "hello")
        val request = wire.lastArgs()[0].jsonObject
        assertEquals(JsonPrimitive("m"), request["modelId"])
        assertEquals(JsonPrimitive("high"), request["reasoningEffort"])
        assertEquals(JsonPrimitive("standard"), request["speed"])
        repo.moveSession("c", "s", null)
        assertEquals(JsonNull, wire.lastArgs()[0].jsonObject["projectId"])
        repo.setSessionUnread("c", "s", true)
        assertEquals(JsonPrimitive(123), wire.lastArgs()[0].jsonObject["updatedAt"])
        assertEquals(JsonPrimitive(true), wire.lastArgs()[0].jsonObject["unread"])
        wire.event("session:run-status", """{"sessionId":"s","runId":"r","status":"running"}"""); runCurrent()
        val count = wire.calls.size
        assertTrue(runCatching { repo.setSessionRuntime("c", "s", speed = "max") }.isFailure)
        assertTrue(runCatching { repo.setSessionRuntime("c", "s", modelId = "other") }.isFailure)
        assertTrue(runCatching { repo.setSessionRuntime("c", "s", reasoningEffort = "ultra") }.isFailure)
        assertEquals(count, wire.calls.size)
        repo.setSessionRuntime("c", "s", reasoningEffort = "high")
        repo.setSessionRuntime("c", "s", speed = "fast")
        assertEquals(Json.parseToJsonElement("""[{"id":"s","speed":"fast"}]"""), wire.lastArgs())
        repo.sendFollowUp("c", "s", "next")
        assertEquals(JsonPrimitive("fast"), wire.lastArgs().single().jsonObject["speed"])
    }
    @Test fun modelWithoutReasoningResetsToOffAndFastFallsBack() = runTest {
        val wire = Wire()
        val repo = DefaultRemoteDesktopRepository(Vault(), backgroundScope) { wire }
        runCurrent(); repo.onForeground(); runCurrent()
        // Replace the capabilities fixture via a complete refresh, preserving wire-level behavior.
        wire.models = """[{"id":"plain","reasoningLevels":[]}]"""
        repo.refresh("c")
        repo.setSessionRuntime("c", "s", modelId = "plain")
        val patch = wire.lastArgs()[0].jsonObject
        assertEquals(JsonPrimitive("off"), patch["reasoningEffort"])
        assertEquals(JsonPrimitive("standard"), patch["speed"])
        repo.send("c", "s", "hello")
        assertEquals(JsonPrimitive("plain"), wire.lastArgs()[0].jsonObject["modelId"])
        assertEquals(JsonPrimitive("off"), wire.lastArgs()[0].jsonObject["reasoningEffort"])
    }
    @Test fun emptyLegacySessionPreferencesUseDesktopDefaults() = runTest {
        val wire = Wire().apply { sessions = """[{"id":"s","title":"Legacy","modelId":"","reasoningEffort":"","speed":""}]""" }
        val repo = DefaultRemoteDesktopRepository(Vault(), backgroundScope) { wire }
        runCurrent(); repo.onForeground(); runCurrent()
        repo.send("c", "s", "hello")
        val payload = wire.lastArgs()[0].jsonObject
        assertEquals(JsonPrimitive("m"), payload["modelId"])
        assertEquals(JsonPrimitive("high"), payload["reasoningEffort"])
        assertEquals(JsonPrimitive("standard"), payload["speed"])
    }
    @Test fun successfulMetadataMutationsProjectWithoutWaitingForBroadcast() = runTest {
        val wire = Wire()
        val repo = DefaultRemoteDesktopRepository(Vault(), backgroundScope) { wire }
        runCurrent(); repo.onForeground(); runCurrent()
        repo.renameSession("c", "s", " Renamed ")
        repo.setSessionPinned("c", "s", true)
        repo.moveSession("c", "s", "project")
        repo.setSessionUnread("c", "s", true)
        val session = repo.sessions.value["c"]!!.single()
        assertEquals("Renamed", session.title)
        assertTrue(session.pinned)
        assertEquals("project", session.projectId)
        assertEquals("unread", session.unread)
        repo.archiveSession("c", "s")
        assertTrue(repo.sessions.value["c"]!!.isEmpty())
    }
    @Test fun newerMetadataEventWinsOverLateMutationConfirmation() = runTest {
        val wire = Wire()
        val repo = DefaultRemoteDesktopRepository(Vault(), backgroundScope) { wire }
        runCurrent(); repo.onForeground(); runCurrent()
        wire.hold = true
        val rename = async { repo.renameSession("c", "s", "My name") }
        runCurrent()
        val request = wire.calls.last()
        wire.event("session:meta-updated", """{"id":"s","title":"Newer desktop name"}""")
        runCurrent()
        wire.listener.onText("""{"type":"rpc_result","id":${request["id"]},"result":null}""")
        runCurrent(); rename.await()
        assertEquals("Newer desktop name", repo.sessions.value["c"]!!.single().title)
    }
    @Test fun askReadCannotReturnAcrossGenerationAndWritesAreNeverReplayed() = runTest {
        val wires = mutableListOf<Wire>()
        val repo = DefaultRemoteDesktopRepository(Vault(), backgroundScope) { Wire().also(wires::add) }
        runCurrent(); repo.onForeground(); runCurrent()
        val old = wires.single()
        old.hold = true
        val reading = async { runCatching { repo.callSessionRpc("c", "s", "ask:getRequests", listOf(buildJsonObject { put("sessionId", "s") })) } }
        runCurrent()
        val writing = async { runCatching { repo.renameSession("c", "s", "Once") } }
        runCurrent(); repo.onBackground(); runCurrent()
        assertTrue(reading.await().isFailure)
        assertTrue(writing.await().isFailure)
        repo.onForeground(); runCurrent()
        assertTrue(repo.observeThread("c", "s").value.outcomeUnknown)
        assertFalse(wires.last().calls.any { it["method"] == JsonPrimitive("session:setMeta") })
    }
    @Test fun askAllowlistFailureAndUnknownGuard() = runTest {
        val wire = Wire()
        val repo = DefaultRemoteDesktopRepository(Vault(), backgroundScope) { wire }
        runCurrent(); repo.onForeground(); runCurrent()
        val args = listOf(JsonPrimitive("s"), JsonPrimitive("tool"))
        assertTrue(runCatching { repo.callSessionRpc("c", "s", "ask:cancelCountdown", args) }.isFailure)
        assertTrue(runCatching { repo.callSessionRpc("c", "s", "session:setMeta", args, true) }.isFailure)
        assertEquals(JsonPrimitive(true), repo.callSessionRpc("c", "s", "ask:cancelCountdown", args, true))
        assertEquals(JsonArray(args), wire.lastArgs())
        wire.reject = true
        assertTrue(runCatching { repo.renameSession("c", "s", "New") }.isFailure)
        assertFalse(repo.observeThread("c", "s").value.outcomeUnknown)
        wire.reject = false; wire.hold = true
        val pending = launch { runCatching { repo.callSessionRpc("c", "s", "ask:cancelCountdown", args, true) } }
        runCurrent(); pending.cancel(); runCurrent()
        assertTrue(repo.observeThread("c", "s").value.outcomeUnknown)
        wire.hold = false
        val count = wire.calls.size
        assertTrue(runCatching { repo.callSessionRpc("c", "s", "ask:cancelCountdown", args, true) }.isFailure)
        assertEquals(count, wire.calls.size)
    }
}
