package dev.cpa.android.feature.remote

import dev.cpa.android.data.repository.*

internal sealed interface BotBodySegment {
    val text: String
    data class Text(override val text: String) : BotBodySegment
    data class Notify(val id: String, override val text: String) : BotBodySegment
    data class Ask(val id: String, override val text: String) : BotBodySegment
}

internal fun RemoteTurn.Assistant.botBodySegments(): List<BotBodySegment> {
    val segments = mutableListOf<BotBodySegment>()
    val text = StringBuilder()
    var paragraph = false
    fun flushText() {
        if (text.isNotEmpty()) segments += BotBodySegment.Text(text.toString())
        text.clear()
        paragraph = false
    }
    for (message in messages) for (block in message.details.content) {
        when (block) {
            is RemoteContent.Text -> {
                if (block.text.isBlank()) {
                    if (text.isNotEmpty() && !paragraph) text.append(block.text)
                    continue
                }
                if (paragraph) {
                    if (!text.endsWith("\n")) text.append('\n')
                    if (!text.endsWith("\n\n")) text.append('\n')
                }
                text.append(block.text)
                paragraph = false
            }
            is RemoteContent.ToolCall -> {
                val result = results[message.id]?.get(normalizedToolId(block.id))
                if (isBotVisibleTool(block.name) && result?.details?.isError == true) continue
                val display = block.displayText(result)
                if (display == null) paragraph = text.isNotEmpty()
                else {
                    flushText()
                    segments += if (block.name == "ask") BotBodySegment.Ask(block.id, display)
                        else BotBodySegment.Notify(block.id, display)
                }
            }
            else -> paragraph = text.isNotEmpty()
        }
    }
    flushText()
    return segments
}

/** Results belong only to the immediately preceding assistant, even when call IDs repeat. */
internal fun remoteBotTurns(entries: List<RemoteEntry>, running: Boolean, visibility: (RemoteEntry) -> String? = { it.details.visibility }): List<RemoteTurn> {
    val turns = mutableListOf<RemoteTurn>()
    val items = mutableListOf<RemoteEntry>()
    val results = mutableMapOf<String, Map<String, RemoteEntry>>()
    var start: Double? = null
    var resultTime: Double? = null
    var paused = 0.0
    var legacy = false
    var wakeupId: String? = null
    var boundary: String? = null
    fun flush() {
        val first = items.firstOrNull() ?: return
        if (items.any { it.kind == "assistant" }) {
            val turn = RemoteTurn.Assistant(items.toList(), results.toMap(), start ?: first.details.createdAt,
                paused.takeIf { it > 0 } ?: first.details.pausedMs, resultCompletedAt = resultTime)
            if (turn.status == "error" || turn.error != null || turn.messages.any { it.details.status == "streaming" } ||
                turn.botBodySegments().isNotEmpty()) turns += turn
        } else items.forEach { turns += RemoteTurn.Entry(it) }
        items.clear()
        results.clear()
        resultTime = null
        paused = 0.0
        boundary = null
    }
    for ((index, entry) in entries.withIndex()) {
        val flag = visibility(entry)
        when (entry.kind) {
            "user" -> when {
                flag == null && entry.isWakeup() -> {
                    legacy = true
                    wakeupId = entry.id
                }
                flag == "internal" -> if (!entry.isNotice()) {
                    legacy = false
                    wakeupId = entry.id
                }
                flag == null && (entry.isNotice() || entry.singleText().startsWith("[Legacy system context]\n")) -> continue
                else -> {
                    legacy = false
                    wakeupId = null
                    flush()
                    start = entry.details.createdAt.takeIf { entry.pendingStatus == null }
                    paused = if (entry.pendingStatus == null) entry.details.pausedMs else 0.0
                    turns += RemoteTurn.Entry(entry)
                }
            }
            "assistant" -> {
                val projected = if (flag == "internal" || (flag == null && legacy)) {
                    val tools = entry.details.content.filter { it is RemoteContent.ToolCall && isBotVisibleTool(it.name) }
                    if (tools.isEmpty()) continue
                    entry.copy(text = "", images = emptyList(), details = entry.details.copy(content = tools))
                } else entry
                val next = if (flag == "visible" && wakeupId != null) entry.id else wakeupId
                if (items.isNotEmpty() && boundary != next) {
                    flush()
                    start = null
                }
                if (items.isEmpty()) {
                    boundary = next
                    if (start == null) start = entry.details.createdAt
                }
                items += projected
                val attached = entries.followingResults(index)
                if (attached.isNotEmpty()) {
                    results[entry.id] = attached.byCallId()
                    for (result in attached) result.details.createdAt?.takeIf(Double::isFinite)?.let {
                        resultTime = maxOf(resultTime ?: it, it)
                    }
                }
            }
            "compaction" -> if (flag != "internal" && !(flag == null && legacy)) items += entry
        }
    }
    flush()
    return finishRemoteTurns(turns, running && !isSilentInternalTurn(entries, running, visibility), null)
}
