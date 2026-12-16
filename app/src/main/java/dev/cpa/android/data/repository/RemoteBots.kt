package dev.cpa.android.data.repository

import kotlinx.serialization.json.*

data class RemoteBot(val id: String, val name: String, val sessionId: String, val modelId: String?,
    val reasoning: String?, val systemPrompt: String, val isPaused: Boolean, val lastError: String?,
    val pauseReason: String? = null, val createdAt: Double = 0.0) {
    val pausedByFailure get() = isPaused && pauseReason == "consecutive_failures"
}

data class BotInput(val name: String, val modelId: String, val reasoning: String?, val systemPrompt: String) {
    internal fun json(editing: Boolean, patchReasoning: Boolean) = buildJsonObject {
        require(name.isNotBlank() && modelId.isNotBlank())
        put("name", name.trim())
        put("modelId", modelId.trim())
        put("systemPrompt", systemPrompt)
        // On update, omission means unchanged; explicit null clears the override.
        if (editing && patchReasoning) put("reasoningEffort", reasoning?.takeIf { it.isNotBlank() }?.let(::JsonPrimitive) ?: JsonNull)
        if (!editing && !reasoning.isNullOrBlank()) put("reasoningEffort", reasoning)
    }
}

private val wakeups = listOf(
    "[CPA Bot Initial Wakeup] You have been started or resumed.",
    "[CPA Bot Self-Trigger Wakeup] Your scheduled self-trigger timer has fired.",
    "[CPA Bot 3-Minute Fallback Reminder] Your previous run finished without scheduling a valid future self-trigger timer.",
)

internal fun RemoteEntry.singleText() = (details.content.singleOrNull() as? RemoteContent.Text)?.text.orEmpty()
internal fun RemoteEntry.isWakeup() = wakeups.any(singleText().trimStart()::startsWith)
internal fun RemoteEntry.isNotice() = singleText().trimStart().startsWith("[System notice] ")

internal fun RemoteContent.ToolCall.displayText(result: RemoteEntry?) =
    if (result?.details?.isError == true) null else botToolDisplayText(name, result?.details?.displayMetadata, arguments)

internal fun List<RemoteEntry>.followingResults(index: Int): List<RemoteEntry> {
    var end = index + 1
    while (end < size && this[end].kind.isToolResultKind()) end++
    return subList(index + 1, end)
}

internal fun List<RemoteEntry>.byCallId(): Map<String, RemoteEntry> = buildMap {
    for (entry in this@byCallId) putIfAbsent(normalizedToolId(entry.details.toolCallId.orEmpty()), entry)
}

internal fun isSilentInternalTurn(entries: List<RemoteEntry>, running: Boolean, visibility: (RemoteEntry) -> String? = { it.details.visibility }): Boolean {
    if (!running) return false
    val index = entries.indexOfLast {
        it.kind == "assistant" || (it.kind == "user" && it.pendingStatus == null &&
            !(visibility(it) == "internal" && it.isNotice()))
    }
    val active = entries.getOrNull(index) ?: return false
    if (visibility(active) != "internal") return visibility(active) == null && active.kind == "user" && active.isWakeup()
    if (active.kind == "user") return true
    val results = entries.followingResults(index).byCallId()
    return active.details.content.none {
        it is RemoteContent.ToolCall && it.displayText(results[normalizedToolId(it.id)]) != null
    }
}

internal fun parseBot(value: JsonElement?): RemoteBot? {
    val obj = value as? JsonObject ?: return null
    val id = obj.string("id")?.takeIf { it.isNotBlank() } ?: return null
    return RemoteBot(id, obj.string("name") ?: id, obj.string("sessionId").orEmpty(), obj.string("modelId"),
        obj.string("reasoningEffort"), obj.string("systemPrompt").orEmpty(), obj.string("status") == "paused",
        obj.string("lastError"), obj.string("pauseReason"), (obj["createdAt"] as? JsonPrimitive)?.doubleOrNull ?: 0.0)
}

internal fun List<RemoteBot>.sortedBots() = distinctBy { it.id }.sortedWith(compareByDescending<RemoteBot> { it.createdAt }.thenBy { it.id })
