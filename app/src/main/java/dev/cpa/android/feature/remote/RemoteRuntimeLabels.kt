package dev.cpa.android.feature.remote

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.cpa.android.R
import dev.cpa.android.data.repository.RemoteReasoningOption
import dev.cpa.android.data.repository.RemoteModel

@Composable
internal fun reasoningLabel(effort: String, model: RemoteModel?): String {
    val option = model?.reasoningLevels?.find { it.matches(effort) }
    return reasoningLabel(option ?: RemoteReasoningOption(effort))
}

@Composable
internal fun reasoningLabel(option: RemoteReasoningOption): String {
    val id = option.id.trim().lowercase()
    if (option.labelKey == null && option.label.isNotBlank() && option.label.trim().lowercase() != id) return option.label
    val key = when (option.labelKey) {
        "composer.reasoning.persistent" -> "persistent"
        "composer.reasoning.max" -> "max"
        else -> id
    }
    return when (key) {
        "off" -> stringResource(R.string.reasoning_off)
        "minimal" -> stringResource(R.string.reasoning_minimal)
        "low" -> stringResource(R.string.reasoning_low)
        "medium" -> stringResource(R.string.reasoning_medium)
        "high" -> stringResource(R.string.reasoning_high)
        "xhigh" -> stringResource(R.string.reasoning_xhigh)
        "max" -> stringResource(R.string.reasoning_max)
        "persistent" -> stringResource(R.string.reasoning_persistent)
        "ultra" -> "Ultra"
        else -> option.label.ifBlank { option.id }
    }
}

@Composable
internal fun speedLabel(id: String): String = when (id) {
    "standard" -> stringResource(R.string.speed_standard)
    "fast" -> stringResource(R.string.speed_fast)
    else -> id
}
