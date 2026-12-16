package dev.cpa.android.data.repository

import kotlinx.serialization.json.*

internal enum class UnreadOutcome { Completed, Error, Incomplete, Pending }

/** Matches iOS's terminal classification; a trailing tool/compaction is not a completed answer. */
internal fun classifyUnreadOutcome(entries: List<RemoteEntry>, baseline: Double): UnreadOutcome {
    val entry = entries.lastOrNull { it.isConversationActivity() || it.kind == "compaction" }
        ?: return UnreadOutcome.Pending
    val details = entry.details
    if (baseline > 0 && maxOf(details.createdAt ?: 0.0, details.completedAt ?: 0.0) <= baseline) return UnreadOutcome.Pending
    if (entry.kind != "assistant") return UnreadOutcome.Pending
    if (details.status == "aborted" || details.stopReason == "aborted" || details.interrupted ||
        details.errorMessage in setOf("Response stream ended prematurely before completion", "Interrupted by session restart")) return UnreadOutcome.Incomplete
    if (details.status == "error" || details.stopReason == "error" || !details.errorMessage.isNullOrEmpty()) return UnreadOutcome.Error
    return if (details.status == "done" && details.stopReason !in setOf("toolUse", "pending")) UnreadOutcome.Completed else UnreadOutcome.Pending
}

internal data class UnreadWrite(val outcome: UnreadOutcome, val updatedAt: Long)

internal class UnreadRun(val id: String, var baseline: Double, val explicitCompact: Boolean = false, var initialUnread: String = "read") {
    var idle = false
    var settled = false
    var pendingWrite: UnreadWrite? = null
    var suppressed = false
    var viewEpoch = 0L
    var latestTimestamp = 0.0
    var completed = false
    var error = false
    var aborted = false
    var assistantActivity = false
    var compaction = false
    var retries = 2
    fun outcome(): UnreadOutcome = when {
        aborted || explicitCompact || (compaction && !assistantActivity && !error && !completed) -> UnreadOutcome.Incomplete
        error -> UnreadOutcome.Error
        completed -> UnreadOutcome.Completed
        else -> UnreadOutcome.Pending
    }
    fun consume(event: JsonObject) {
        when ((event["type"] as? JsonPrimitive)?.contentOrNull) {
            "assistant-start", "tool-start" -> { assistantActivity = true; completed = false }
            "assistant-delta", "tool-end" -> assistantActivity = true
            "compaction-start", "compaction-end" -> compaction = true
            "assistant-end" -> {
                assistantActivity = true
                val entry = (event["entry"] as? JsonObject)?.let(::parseRemoteEntry) ?: return
                latestTimestamp = maxOf(latestTimestamp, entry.details.createdAt ?: 0.0, entry.details.completedAt ?: 0.0)
                // Live events follow iOS's run tracker; offline snapshots use the stricter classifier above.
                val details = entry.details
                when {
                    details.status == "aborted" || details.stopReason == "aborted" -> { aborted = true; completed = false }
                    details.status == "error" || !details.errorMessage.isNullOrEmpty() -> { error = true; completed = false }
                    details.status == "done" && details.stopReason != "toolUse" -> completed = true
                    details.stopReason == "toolUse" -> completed = false
                }
            }
            "aborted" -> { aborted = true; completed = false }
            "error" -> { error = true; completed = false }
        }
    }
}

internal fun isBotEnhancementFailure(code: String?) = code == "system_prompt_enhancement_failed" ||
    code == "system_prompt_enhancement_no_model"

internal fun isBotVisibleTool(name: String) = name == "bot_notify_user" || name == "ask"

internal fun botToolDisplayText(name: String, details: JsonElement?, arguments: JsonElement? = null): String? {
    val keys = when (name) {
        "bot_notify_user" -> listOf("message")
        "ask" -> listOf("question", "prompt", "query", "text")
        else -> return null
    }
    for (source in listOf(details, arguments)) {
        if (source !is JsonObject) continue
        for (key in keys) source.string(key)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    }
    return null
}

/** A local Bot unread update, or null to preserve both the unread state and the read watermark. */
internal fun botStreamUnread(event: JsonObject, currentUnread: String, viewed: Boolean): String? {
    if (viewed) return null
    val raw = event["entry"] as? JsonObject
    when (event.string("type")) {
        "assistant-end" -> {
            if (raw == null || raw.string("visibility") == "internal") return null
            val entry = parseRemoteEntry(raw) ?: return null
            if (entry.kind != "assistant") return null
            if (entry.details.status == "error" || !entry.details.errorMessage.isNullOrBlank()) return "error"
            if (entry.details.content.none { it is RemoteContent.Text && it.text.isNotBlank() }) return null
        }
        "tool-end" -> {
            val result = event["result"] as? JsonObject
            if (listOf(event, result, raw).any { it?.get("isError") == JsonPrimitive(true) }) return null
            val metadata = result?.get("displayMetadata") ?: raw?.get("displayMetadata") ?: result?.get("details")
            if (botToolDisplayText(event.string("toolName").orEmpty(), metadata) == null) return null
        }
        "error" -> return if (isBotEnhancementFailure(event.string("preflightCode"))) "error" else null
        else -> return null
    }
    return if (currentUnread == "error") null else "unread"
}
