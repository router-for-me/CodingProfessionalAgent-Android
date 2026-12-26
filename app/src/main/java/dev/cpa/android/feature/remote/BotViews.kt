package dev.cpa.android.feature.remote

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import dev.cpa.android.R
import dev.cpa.android.core.designsystem.*
import dev.cpa.android.data.repository.*

internal const val BotsCollapseKey = "__cpa_bots_section__"

internal data class HomeBot(val connectionId: String, val bot: RemoteBot, val createdAt: Double,
    val pausedByFailure: Boolean, val detail: String? = null, val unread: String = "read")

internal fun LazyListScope.botSection(bots: List<HomeBot>, collapsed: Boolean, onToggle: () -> Unit,
    onCreate: () -> Unit, onOpen: (HomeBot) -> Unit, onTogglePause: (HomeBot) -> Unit,
    onEdit: (HomeBot) -> Unit, onDelete: (HomeBot) -> Unit) {
    item(key = "bots-header") {
        val c = Cpa.colors
        val state = stringResource(if (collapsed) R.string.ui_home_collapsed else R.string.ui_home_expanded)
        val create = stringResource(R.string.bot_new)
        Row(Modifier.fillMaxWidth().height(48.dp).padding(start = 20.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).fillMaxHeight().pressable(onClick = onToggle).semantics { stateDescription = state },
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.bot_title), style = cpaText(17, FontWeight.SemiBold), color = c.label)
                if (bots.isNotEmpty()) Text(bots.size.toString(), Modifier.background(c.chipBackground, CircleShape)
                    .padding(horizontal = 7.dp, vertical = 2.dp), style = cpaText(12, FontWeight.Medium), color = c.secondaryLabel)
                Disclosure(!collapsed, size = 11.dp)
            }
            Box(Modifier.size(44.dp).pressable(onClick = onCreate), contentAlignment = Alignment.Center) {
                CpaIcon(CpaIcons.Plus, create, size = 20.dp, tint = c.secondaryLabel)
            }
        }
    }
    if (collapsed) return
    if (bots.isEmpty()) item(key = "bots-empty") {
        val c = Cpa.colors
        Text(stringResource(R.string.bot_empty), Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 10.dp)
            .pressable(onClick = onCreate).drawBehind {
                drawRoundRect(c.separator, cornerRadius = CornerRadius(12.dp.toPx()), style = Stroke(1.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))))
            }.padding(horizontal = 14.dp, vertical = 12.dp), style = cpaText(15), color = c.secondaryLabel)
    }
    items(bots.sortedWith(compareByDescending<HomeBot> { it.createdAt }.thenBy { it.bot.id }),
        key = { homeKey("bot", it.connectionId, it.bot.id) }) { item ->
        BotRow(item, { onOpen(item) }, { onTogglePause(item) }, { onEdit(item) }, { onDelete(item) })
    }
}

private fun botIcon(path: String, circled: Boolean = false) = ImageVector.Builder("BotAction", 24.dp, 24.dp, 24f, 24f).apply {
    if (circled) addPath(addPathNodes("M2 12a10 10 0 1 1 20 0a10 10 0 1 1-20 0"),
        stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f)
    addPath(addPathNodes(path), fill = SolidColor(Color.Black))
}.build()

private val pausedMark by lazy { botIcon("M5 3h5v18H5z M14 3h5v18h-5z") }
private val pauseAction by lazy { botIcon("M8 7h3v10H8z M13 7h3v10h-3z", circled = true) }
private val resumeAction by lazy { botIcon("M9 7v10l8-5z", circled = true) }

@Composable
private fun BotRow(item: HomeBot, onOpen: () -> Unit, onTogglePause: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit) {
    val c = Cpa.colors
    val bot = item.bot
    var menu by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    val label = listOfNotNull(bot.name, item.detail,
        if (bot.isPaused) stringResource(if (item.pausedByFailure) R.string.bot_failed else R.string.bot_paused) else null,
        if (item.unread != "read") stringResource(if (item.unread == "error") R.string.ui_home_unread_error else R.string.ui_home_unread) else null)
        .joinToString(stringResource(R.string.ui_home_accessibility_list_separator))
    Box(Modifier.padding(bottom = 6.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).pressable(onClick = onOpen, onLongClick = {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            menu = true
        }).semantics { contentDescription = label }.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            if (bot.isPaused) {
                Box(Modifier.width(20.dp), contentAlignment = Alignment.Center) {
                    if (item.pausedByFailure) CpaIcon(CpaIcons.Warning, null, size = 17.dp, tint = c.orange)
                    else CpaIcon(pausedMark, null, size = 16.dp, tint = c.secondaryLabel)
                }
                Spacer(Modifier.width(10.dp))
            }
            Row(Modifier.weight(1f).padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(bot.name, Modifier.weight(1f, fill = false), style = cpaText(17), color = c.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (item.detail != null) Text(item.detail, Modifier.padding(start = 10.dp).widthIn(max = 130.dp),
                    style = cpaText(13), color = c.secondaryLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (item.unread != "read") Box(Modifier.size(8.dp).background(if (item.unread == "error") c.red else c.blue, CircleShape))
        }
        CpaMenu(menu, { menu = false }, offset = DpOffset(20.dp, 0.dp)) {
            CpaMenuItem(stringResource(if (bot.isPaused) R.string.bot_resume else R.string.bot_pause),
                if (bot.isPaused) resumeAction else pauseAction) { menu = false; onTogglePause() }
            CpaMenuItem(stringResource(R.string.bot_edit), CpaIcons.Pencil) { menu = false; onEdit() }
            CpaMenuDivider()
            CpaMenuItem(stringResource(R.string.bot_delete), CpaIcons.Trash, destructive = true) { menu = false; deleting = true }
        }
    }
    if (deleting) CpaAlert(stringResource(R.string.bot_delete), stringResource(R.string.bot_delete_message, bot.name),
        listOf(DialogAction(stringResource(R.string.ui_common_cancel), cancel = true) { deleting = false },
            DialogAction(stringResource(R.string.bot_confirm_delete), destructive = true) { deleting = false; onDelete() }),
        onDismiss = { deleting = false })
}

// available = connected && (editing ? supportsBots : isBotSectionVisible).
internal data class BotDesktop(val id: String, val name: String, val capabilities: RemoteCapabilities, val available: Boolean)

private fun RemoteCapabilities.defaultBotModel() = preferredModel()?.id ?: defaults.modelId.orEmpty()

@Composable
internal fun BotFormSheet(desktops: List<BotDesktop>, defaultClientId: String?, bot: RemoteBot?,
    submitting: Boolean, error: String?, onDismiss: () -> Unit, onClearError: () -> Unit,
    onSubmit: (connectionId: String, input: BotInput, patchReasoning: Boolean) -> Unit) {
    val editing = bot != null
    val originalModel = rememberSaveable { bot?.modelId.orEmpty() }
    // Resolve the initial target once. Never silently redirect a prompt when a desktop disappears.
    var clientId by rememberSaveable { mutableStateOf(if (editing) defaultClientId else
        desktops.find { it.id == defaultClientId }?.id ?: desktops.firstOrNull()?.id) }
    val active = desktops.find { it.id == clientId }
    val caps = active?.capabilities ?: RemoteCapabilities()
    var name by rememberSaveable { mutableStateOf(bot?.name.orEmpty()) }
    var prompt by rememberSaveable { mutableStateOf(bot?.systemPrompt.orEmpty()) }
    var model by rememberSaveable { mutableStateOf(if (editing) bot.modelId.orEmpty() else caps.defaultBotModel()) }
    var reasoning by rememberSaveable { mutableStateOf(if (editing) bot.reasoning else caps.preferredReasoning(model, forBot = true)) }
    var editedReasoning by rememberSaveable { mutableStateOf(false) }
    val choices = caps.reasoningChoices(model, forBot = true)
    val revoked = editing && model == originalModel && reasoning == "persistent" && caps.persistentRevoked(model)
    val resolved = caps.preferredReasoning(model, reasoning, forBot = true)
    val known = caps.models.find { it.id == model }
    val fallback = stringResource(R.string.ui_common_default_model)
    val models = caps.availableModels.map { MenuOption(it.id, it.label) }.toMutableList()
    if (editing && model.isEmpty()) models.add(0, MenuOption("", fallback))
    if (active != null && model.isNotEmpty() && models.none { it.value == model }) models.add(0, MenuOption(model, known?.label ?: model))
    val available = active?.available == true
    val canSubmit = !submitting && available && name.isNotBlank() && model.isNotBlank()
    val unavailable = stringResource(R.string.bot_unavailable)
    val c = Cpa.colors
    CpaSheet(onDismiss, grouped = true, dismissible = !submitting) {
        SheetTopBar(stringResource(if (editing) R.string.bot_edit else R.string.bot_new), leading = {
            GlassTextButton(stringResource(R.string.ui_common_cancel), onDismiss, enabled = !submitting)
        }, trailing = {
            if (submitting) Spinner() else GlassTextButton(stringResource(if (editing) R.string.bot_save else R.string.bot_create), {
                if (active == null || !canSubmit) return@GlassTextButton
                // An omitted reasoning patch preserves an unknown or inherited desktop value; null can also mean clear.
                val patch = !editing || ((model.trim() != originalModel || editedReasoning) && known != null)
                val level = if (!patch) bot.reasoning else resolved
                onSubmit(active.id, BotInput(name.trim(), model.trim(), level, prompt), patch)
            }, enabled = canSubmit, emphasized = true)
        })
        Column(Modifier.imePadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(bottom = 32.dp)) {
            if (!editing && (desktops.size > 1 || !available)) {
                val title = stringResource(R.string.bot_desktop)
                FormSectionHeader(title)
                FormGroup {
                    FormMenuRow(title, active?.name ?: unavailable, desktops.map { MenuOption(it.id, it.name) }, clientId, { id ->
                        val target = desktops.find { it.id == id } ?: return@FormMenuRow
                        clientId = id
                        model = target.capabilities.defaultBotModel()
                        reasoning = target.capabilities.preferredReasoning(model, forBot = true)
                        onClearError()
                    }, enabled = !submitting && desktops.isNotEmpty())
                }
            }
            if (!available) FormFooter(unavailable, color = c.red)
            FormSectionHeader(stringResource(R.string.bot_name))
            FormGroup { BotField(name, { name = it }, stringResource(R.string.bot_name_placeholder), !submitting) }
            FormGroup(Modifier.padding(top = 22.dp)) {
                FormMenuRow(stringResource(R.string.bot_model), models.find { it.value == model }?.title ?: fallback, models, model, { next ->
                    if (model != next) {
                        model = next
                        if (caps.models.any { it.id == next }) reasoning = caps.preferredReasoning(next, reasoning, forBot = true)
                    }
                }, enabled = !submitting && models.any { it.value.isNotBlank() })
                if (choices.isNotEmpty() || revoked) {
                    FormDivider()
                    val options = choices.map { MenuOption(it.id, reasoningLabel(it)) }.toMutableList()
                    if (revoked) options.add(0, MenuOption("persistent", stringResource(R.string.reasoning_persistent)))
                    if (editing && (reasoning.isNullOrEmpty() || choices.isEmpty())) options.add(0, MenuOption("", stringResource(R.string.ui_common_default)))
                    val selected = options.find { it.value == reasoning.orEmpty() } ?: options.find { it.value == resolved } ?: options.first()
                    FormMenuRow(stringResource(R.string.bot_reasoning), selected.title, options, selected.value, {
                        reasoning = it
                        editedReasoning = true
                    }, enabled = !submitting)
                }
            }
            if (revoked) FormFooter(stringResource(R.string.bot_persistent_unavailable), color = c.red)
            FormSectionHeader(stringResource(R.string.bot_prompt))
            FormGroup { BotField(prompt, { prompt = it }, stringResource(R.string.bot_prompt_placeholder), !submitting, multiline = true) }
            if (error != null) Text(error, Modifier.padding(horizontal = 32.dp, vertical = 14.dp), style = cpaText(14), color = c.red)
        }
    }
}

@Composable
private fun BotField(value: String, change: (String) -> Unit, placeholder: String, enabled: Boolean, multiline: Boolean = false) {
    val c = Cpa.colors
    val style = cpaText(if (multiline) 16 else 17)
    BasicTextField(value, change, Modifier.fillMaxWidth().semantics { contentDescription = placeholder },
        enabled = enabled, singleLine = !multiline, textStyle = style.copy(color = c.label), cursorBrush = SolidColor(c.accent),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences), decorationBox = { inner ->
            Box(Modifier.heightIn(min = if (multiline) 150.dp else 52.dp).padding(horizontal = 20.dp, vertical = 14.dp),
                contentAlignment = if (multiline) Alignment.TopStart else Alignment.CenterStart) {
                if (value.isEmpty()) Text(placeholder, style = style, color = c.tertiaryLabel)
                inner()
            }
        })
}
