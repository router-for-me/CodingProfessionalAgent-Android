package dev.cpa.android.feature.remote

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import dev.cpa.android.R
import dev.cpa.android.core.designsystem.*
import dev.cpa.android.data.repository.RemoteBot

private fun botStatusIcon(symbol: String) = ImageVector.Builder("BotStatus", 24.dp, 24.dp, 24f, 24f).apply {
    addPath(addPathNodes("M12 2a10 10 0 1 1 0 20a10 10 0 1 1 0-20Z"), stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f)
    addPath(addPathNodes(symbol), fill = SolidColor(Color.Black))
}.build()

private val pauseIcon by lazy { botStatusIcon("M8.5 7.5h2.5v9H8.5Z M13 7.5h2.5v9H13Z") }
private val resumeIcon by lazy { botStatusIcon("M9 7v10l8-5Z") }

@Composable
internal fun BotThreadMenu(bot: RemoteBot?, title: String, busy: Boolean, onEdit: () -> Unit,
    onToggle: () -> Unit, onCopy: () -> Unit, onDelete: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    var confirming by rememberSaveable(bot?.id) { mutableStateOf(false) }
    Box {
        GlassIconButton(CpaIcons.Ellipsis, stringResource(R.string.ui_x_more), { expanded = true }, modifier = Modifier.testTag("thread-more"))
        CpaMenu(expanded, { expanded = false }, offset = DpOffset(0.dp, 6.dp)) {
            if (bot != null) {
                CpaMenuItem(stringResource(if (bot.isPaused) R.string.bot_resume else R.string.bot_pause),
                    if (bot.isPaused) resumeIcon else pauseIcon, enabled = !busy) { expanded = false; onToggle() }
                CpaMenuItem(stringResource(R.string.bot_edit), CpaIcons.Pencil, enabled = !busy) {
                    expanded = false; onEdit()
                }
            }
            CpaMenuItem(stringResource(R.string.ui_thread_copy_thread_id), CpaIcons.Copy) { expanded = false; onCopy() }
            if (bot != null) {
                CpaMenuDivider()
                CpaMenuItem(stringResource(R.string.bot_delete), CpaIcons.Trash, destructive = true, enabled = !busy) {
                    expanded = false; confirming = true
                }
            }
        }
    }
    if (confirming && bot != null) CpaAlert(stringResource(R.string.bot_delete),
        stringResource(R.string.bot_delete_message, title), listOf(
            DialogAction(stringResource(R.string.ui_common_cancel), cancel = true) { confirming = false },
            DialogAction(stringResource(R.string.bot_confirm_delete), destructive = true, enabled = !busy) {
                confirming = false; onDelete()
            }), onDismiss = { confirming = false })
}

@Composable
internal fun BotPausedBanner(bot: RemoteBot, enabled: Boolean, onResume: () -> Unit) {
    val c = Cpa.colors
    val error = bot.lastError
    val pausedByFailure = bot.pausedByFailure
    val message = when {
        !pausedByFailure -> stringResource(R.string.bot_paused)
        error.isNullOrBlank() -> stringResource(R.string.bot_failed)
        else -> stringResource(R.string.thread_bot_paused_detail, error)
    }
    Row(Modifier.fillMaxWidth().background(c.secondaryBackground).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        CpaIcon(if (pausedByFailure) CpaIcons.Warning else pauseIcon, null, size = 16.dp, tint = if (pausedByFailure) c.orange else c.secondaryLabel)
        Text(message, Modifier.weight(1f), style = cpaText(13), color = c.label, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(stringResource(R.string.bot_resume), Modifier.background(if (enabled) c.accent else c.fill, CircleShape)
            .pressable(enabled, onClick = onResume).padding(horizontal = 12.dp, vertical = 6.dp), style = cpaText(13, FontWeight.SemiBold),
            color = if (enabled) Color.White else c.tertiaryLabel)
    }
    Spacer(Modifier.fillMaxWidth().height(0.5.dp).background(c.separator))
}

@Composable
internal fun BotThreadComposer(field: @Composable (ComposerMenuState) -> Unit, attachments: (@Composable () -> Unit)?,
    hasContent: Boolean, canSend: Boolean, sending: Boolean, onAttach: () -> Unit, attachEnabled: Boolean, onSubmit: () -> Unit) {
    val menu = remember { ComposerMenuState() }
    BoxWithConstraints(Modifier.fillMaxWidth().testTag("thread-composer-card")) {
        Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(30.dp), 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (attachments != null) Box(Modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp)) { attachments() }
            Box(Modifier.padding(start = 18.dp, end = 18.dp, top = if (attachments != null) 0.dp else 16.dp)) { field(menu) }
            Row(Modifier.fillMaxWidth().padding(start = 2.dp, end = 2.dp, bottom = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                ComposerIconButton(CpaIcons.Plus, stringResource(R.string.ui_composer_add_attachment), onAttach,
                    enabled = attachEnabled, modifier = Modifier.testTag("composer-attach"))
                ComposerActionButton(hasContent, canSend, running = false, canResume = false, onSubmit = onSubmit, sending = sending)
            }
        }
        if (menu.items.isNotEmpty()) ComposerSuggestionPopup(menu.items, menu.onSelect, Modifier.width(maxWidth),
            gapPx = with(LocalDensity.current) { 10.dp.roundToPx() })
    }
}
