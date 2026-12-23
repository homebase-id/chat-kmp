@file:OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3ExpressiveApi::class)

package id.homebase.chat.agentui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import id.homebase.api.util.truncateToCodePoints
import id.homebase.chat.widget.ChatMarkdown
import id.homebase.chat.widget.SelectableOnDesktop
import id.homebase.core.util.onSecondaryPress
import id.homebase.core.clipboard.clipEntryOf
import id.homebase.core.image.HomebaseImage
import id.homebase.core.image.HomebaseImageData
import id.homebase.core.image.uprightAspect
import id.homebase.core.ui.theme.Dimens
import id.homebase.core.ui.theme.HomebaseTheme
import id.homebase.resources.MR
import id.homebase.resources.chat_agent_ui_chosen
import id.homebase.resources.chat_agent_ui_open_image
import id.homebase.resources.chat_agent_ui_opens_link
import id.homebase.resources.chat_image_unavailable
import id.homebase.resources.copied
import id.homebase.resources.error
import co.touchlab.kermit.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/** [rollback] restores the inputs this action changed locally if the send fails. */
data class AgentUiActionRequest(
    val actionId: String,
    val label: String,
    val values: Map<String, String>,
    val rollback: Map<String, String> = emptyMap(),
)

private val ListItemWidth = 260.dp
private val TrailingMaxWidth = 160.dp

private const val UnknownImageAspect = 16f / 9f
private val ImageAspects = 9f / 16f..3f

private val FactGap = 12.dp
private const val FactLabelMaxShare = 0.4f

private const val CopiedMillis = 2000L

private class Env(
    val tree: AgentUiTree,
    val inputs: AgentUiInputState,
    val imageData: (String) -> HomebaseImageData?,
    val onImageClick: ((payloadKey: String) -> Unit)?,
    val onLongClick: (() -> Unit)?,
    val onImageSecondaryPress: ((payloadKey: String) -> Unit)?,
    val enabled: Boolean,
    val copyEnabled: Boolean,
    val pending: Set<String>,
    val answered: Set<String>,
    val onAction: (AgentUiActionRequest) -> Unit,
) {
    fun usable(action: AgentUiNodeAction?): Boolean = enabled && action?.id !in pending

    fun fire(action: AgentUiNodeAction, nodeId: String, label: String, rollback: Map<String, String> = emptyMap()) {
        onAction(AgentUiActionRequest(action.id, label, tree.collectValues(action, nodeId, inputs.snapshot()), rollback))
    }
}

/** Renders a validated tree; the validator bounds depth, so the recursion is bounded too. */
@Composable
fun AgentUiTreeView(
    tree: AgentUiTree,
    inputs: AgentUiInputState,
    imageData: (String) -> HomebaseImageData?,
    enabled: Boolean,
    pendingActionIds: Set<String>,
    onAction: (AgentUiActionRequest) -> Unit,
    modifier: Modifier = Modifier,
    onImageClick: ((payloadKey: String) -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    /** Actions already sent at this rev: their buttons show a check and stay disabled. */
    answeredActionIds: Set<String> = emptySet(),
    /** Right-click on an image: the message menu for that image, as on a photo bubble. */
    onImageSecondaryPress: ((payloadKey: String) -> Unit)? = null,
    /** Copy buttons act on the device only, so they also work where actions cannot be sent (your own card). */
    copyEnabled: Boolean = enabled,
) {
    val currentImageData by rememberUpdatedState(imageData)
    val currentOnAction by rememberUpdatedState(onAction)
    val currentOnImageClick by rememberUpdatedState(onImageClick)
    val currentOnLongClick by rememberUpdatedState(onLongClick)
    val currentOnImageSecondaryPress by rememberUpdatedState(onImageSecondaryPress)
    val imageMenu = onImageSecondaryPress != null
    val imagesOpen = onImageClick != null
    val longPress = onLongClick != null
    // Remembered so an unchanged card skips recomposing its nodes when the bubble around it recomposes.
    val env = remember(tree, inputs, enabled, copyEnabled, pendingActionIds, answeredActionIds, imagesOpen, longPress, imageMenu) {
        val openImage: ((String) -> Unit)? = if (imagesOpen) { key -> currentOnImageClick?.invoke(key) } else null
        val menu: (() -> Unit)? = if (longPress) { { currentOnLongClick?.invoke() } } else null
        val imageSecondary: ((String) -> Unit)? = if (imageMenu) { key -> currentOnImageSecondaryPress?.invoke(key) } else null
        Env(tree, inputs, { currentImageData(it) }, openImage, menu, imageSecondary, enabled, copyEnabled, pendingActionIds, answeredActionIds) { currentOnAction(it) }
    }
    val root = tree.root
    Box(modifier) {
        if (root is AgentUiNode.Card) CardBody(root.children, env, Arrangement.spacedBy(12.dp)) else NodeView(root, env)
    }
}

@Composable
private fun nestedContainerColor(tone: Tone): Color = when (tone) {
    Tone.Default -> MaterialTheme.colorScheme.surfaceContainerHighest
    Tone.Primary -> MaterialTheme.colorScheme.primaryContainer
    Tone.Secondary -> MaterialTheme.colorScheme.secondaryContainer
    Tone.Error -> MaterialTheme.colorScheme.errorContainer
}

private fun Spacing.dp(): Dp = when (this) {
    Spacing.None -> 0.dp
    Spacing.Small -> 8.dp
    Spacing.Medium -> 16.dp
}

@Composable
private fun toneColor(tone: Tone): Color = when (tone) {
    Tone.Default -> LocalContentColor.current
    Tone.Primary -> MaterialTheme.colorScheme.primary
    Tone.Secondary -> MaterialTheme.colorScheme.onSurfaceVariant
    Tone.Error -> MaterialTheme.colorScheme.error
}

@Composable
private fun NodeView(node: AgentUiNode, env: Env, modifier: Modifier = Modifier) {
    when (node) {
        is AgentUiNode.Column -> Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(node.spacing.dp())) {
            Children(node.children, env, divideListItems = true)
        }
        is AgentUiNode.Row -> FlowRow(
            modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(node.spacing.dp()),
            verticalArrangement = Arrangement.spacedBy(node.spacing.dp()),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) { Children(node.children, env, divideListItems = false) }
        is AgentUiNode.Card -> CardView(node, env, modifier)
        // Selectable on a pointer device like a text bubble's body; not in a preview, where nothing may take the press.
        is AgentUiNode.Text -> SelectableOnDesktop(enabled = env.onLongClick != null) {
            ChatMarkdown(
                content = node.markdown,
                modifier = modifier,
                color = toneColor(node.tone),
                style = when (node.style) {
                    TextStyleKind.Title -> MaterialTheme.typography.titleMedium
                    TextStyleKind.Body -> MaterialTheme.typography.bodyMedium
                    TextStyleKind.Label -> MaterialTheme.typography.labelLarge
                    TextStyleKind.Caption -> MaterialTheme.typography.bodySmall
                },
            )
        }
        is AgentUiNode.Image -> ImageView(node, env, modifier)
        is AgentUiNode.Chip -> AgentChip(node.label, node.selected, modifier)
        is AgentUiNode.Divider -> HorizontalDivider(modifier, color = MaterialTheme.colorScheme.outlineVariant)
        is AgentUiNode.ListNode -> when (node.direction) {
            ListDirection.Vertical -> Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Children(node.children, env, divideListItems = true)
            }
            // Not lazy: the row is as tall as its tallest child from the start, so scrolling never resizes the card.
            ListDirection.Horizontal -> Row(
                modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CompositionLocalProvider(LocalInScrollingRow provides true) {
                    node.children.forEach { child ->
                        key(child.id) {
                            Box(if (child is AgentUiNode.Image) Modifier.widthIn(max = ListItemWidth) else Modifier.width(ListItemWidth)) { NodeView(child, env) }
                        }
                    }
                }
            }
        }
        is AgentUiNode.Table -> SelectableOnDesktop(enabled = env.onLongClick != null) { TableView(node, modifier) }
        is AgentUiNode.Progress -> Column(modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            node.label?.let { Text(it, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (node.value == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else LinearProgressIndicator(progress = { node.value }, modifier = Modifier.fillMaxWidth())
        }
        is AgentUiNode.ListItem -> ListItemView(node, env, modifier)
        is AgentUiNode.Facts -> SelectableOnDesktop(enabled = env.onLongClick != null) { FactsView(node, modifier) }
        is AgentUiNode.Badge -> BadgeView(node, modifier)
        is AgentUiNode.Button -> ButtonView(node, env, modifier)
        is AgentUiNode.Toggle -> ToggleView(node, env, modifier)
        is AgentUiNode.TextInput -> TextInputView(node, env, modifier)
        is AgentUiNode.Select -> SelectView(node, env, modifier)
        is AgentUiNode.MultiSelect -> MultiSelectView(node, env, modifier)
        is AgentUiNode.Unknown -> node.fallback?.let {
            Text(it, modifier, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Children(children: List<AgentUiNode>, env: Env, divideListItems: Boolean) {
    children.forEachIndexed { i, child ->
        key(child.id) {
            if (divideListItems && child is AgentUiNode.ListItem && children.getOrNull(i - 1) is AgentUiNode.ListItem) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
            NodeView(child, env)
        }
    }
}

@Composable
private fun ListItemView(node: AgentUiNode.ListItem, env: Env, modifier: Modifier) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // The weight goes on a Box: inside SelectableOnDesktop the Column is not the Row's child.
        Box(Modifier.weight(1f)) {
            SelectableOnDesktop(enabled = env.onLongClick != null) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (node.title.isNotBlank()) Text(node.title, style = MaterialTheme.typography.titleSmall)
                    val muted = MaterialTheme.colorScheme.onSurfaceVariant
                    node.subtitle?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = muted) }
                    node.caption?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = muted) }
                }
            }
        }
        node.trailing?.let { NodeView(it, env, Modifier.widthIn(max = TrailingMaxWidth)) }
    }
}

@Composable
private fun FactsView(node: AgentUiNode.Facts, modifier: Modifier) {
    Layout(
        content = {
            for (fact in node.items) {
                Text(fact.label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(fact.value, style = MaterialTheme.typography.bodyMedium)
            }
        },
        modifier = modifier.fillMaxWidth(),
    ) { measurables, constraints ->
        val gap = FactGap.roundToPx()
        val rowGap = 8.dp.roundToPx()
        val available = (constraints.maxWidth - gap).coerceAtLeast(0)
        val cells = measurables.chunked(2)
        val widestLabel = cells.maxOfOrNull { (label) -> label.maxIntrinsicWidth(Constraints.Infinity) } ?: 0
        val labelWidth = widestLabel.coerceAtMost((available * FactLabelMaxShare).toInt())
        val rows = cells.map { (label, value) ->
            FactRow(label.measure(Constraints(maxWidth = labelWidth)), value.measure(Constraints(maxWidth = available - labelWidth)))
        }
        layout(constraints.maxWidth, rows.sumOf { it.height } + rowGap * (rows.size - 1).coerceAtLeast(0)) {
            var y = 0
            for (row in rows) {
                row.label.placeRelative(0, y + row.labelTop)
                row.value.placeRelative(labelWidth + gap, y + row.valueTop)
                y += row.height + rowGap
            }
        }
    }
}

private class FactRow(val label: Placeable, val value: Placeable) {
    val labelTop = (value[FirstBaseline] - label[FirstBaseline]).coerceAtLeast(0)
    val valueTop = (label[FirstBaseline] - value[FirstBaseline]).coerceAtLeast(0)
    val height = maxOf(labelTop + label.height, valueTop + value.height)
}

// Translucent tints read on any card container in light and dark; primary and error use their M3 container roles.
@Composable
private fun BadgeView(node: AgentUiNode.Badge, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    val tint = LocalContentColor.current
    val (container, content) = when (node.tone) {
        BadgeTone.Neutral -> scheme.onSurfaceVariant.copy(alpha = 0.12f) to tint
        BadgeTone.Primary -> scheme.primaryContainer to scheme.onPrimaryContainer
        BadgeTone.Success -> HomebaseTheme.extendedColors.success.copy(alpha = 0.24f) to tint
        BadgeTone.Warning -> HomebaseTheme.extendedColors.warning.copy(alpha = 0.24f) to tint
        BadgeTone.Error -> scheme.errorContainer to scheme.onErrorContainer
    }
    Surface(modifier, shape = CircleShape, color = container, contentColor = content) {
        Text(
            node.label,
            Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun CardBody(children: List<AgentUiNode>, env: Env, spacing: Arrangement.Vertical, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), verticalArrangement = spacing) { Children(children, env, divideListItems = true) }
}

@Composable
private fun CardView(node: AgentUiNode.Card, env: Env, modifier: Modifier) {
    val container = nestedContainerColor(node.tone)
    Card(
        modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = container, contentColor = contentColorFor(container)),
    ) {
        CompositionLocalProvider(LocalAgentUiContainer provides container) {
            if (node.tone == Tone.Error) {
                Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Outlined.ErrorOutline, contentDescription = stringResource(MR.string.error), modifier = Modifier.size(20.dp).testTag(ErrorIconTag))
                    CardBody(node.children, env, Arrangement.spacedBy(8.dp), Modifier.weight(1f))
                }
            } else {
                CardBody(node.children, env, Arrangement.spacedBy(8.dp), Modifier.padding(16.dp))
            }
        }
    }
}

/** The row composes children nobody has scrolled to, so its pictures never load their full payload. */
private val LocalInScrollingRow = compositionLocalOf { false }

/** The container the current card draws, so a selected chip can pick a colour that stands out from it. */
internal val LocalAgentUiContainer = compositionLocalOf { Color.Unspecified }

/** One chip for display chips and select and multiSelect options. */
@Composable
private fun AgentChip(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    role: Role = Role.RadioButton,
    onClick: (() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val onSecondary = LocalAgentUiContainer.current == scheme.secondaryContainer
    val selectedContainer = if (onSecondary) scheme.secondary else scheme.secondaryContainer
    val selectedContent = if (onSecondary) scheme.onSecondary else scheme.onSecondaryContainer
    val text: @Composable () -> Unit = { Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    val check: (@Composable () -> Unit)? = if (selected) {
        { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(FilterChipDefaults.IconSize)) }
    } else null
    if (onClick == null) {
        if (selected) {
            Surface(
                modifier.semantics(mergeDescendants = true) { this.selected = true },
                shape = FilterChipDefaults.shape,
                color = selectedContainer,
                contentColor = selectedContent,
            ) {
                Row(
                    Modifier.height(ChipHeight).padding(start = 8.dp, end = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    check?.invoke()
                    text()
                }
            }
        } else {
            Box(modifier.height(ChipHeight).semantics(mergeDescendants = true) { this.selected = false }, contentAlignment = Alignment.CenterStart) {
                CompositionLocalProvider(LocalContentColor provides scheme.onSurfaceVariant) { text() }
            }
        }
    } else {
        FilterChip(
            selected = selected,
            onClick = onClick,
            label = text,
            modifier = modifier.trimTouchTarget(ChipHeight).semantics { this.role = role },
            enabled = enabled,
            leadingIcon = check,
            colors = FilterChipDefaults.filterChipColors(
                selectedContainerColor = selectedContainer,
                selectedLabelColor = selectedContent,
                selectedLeadingIconColor = selectedContent,
            ),
        )
    }
}

internal const val ErrorIconTag = "agentui-error-icon"
internal const val ChosenIconTag = "agentui-chosen-icon"
internal const val CopiedIconTag = "agentui-copied-icon"
internal const val LinkIconTag = "agentui-link-icon"

private val ChipHeight = 32.dp

/** Lays out a control at its visual height; its 48dp touch target bleeds into the surrounding gap. */
private fun Modifier.trimTouchTarget(visualHeight: Dp): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    val trim = ((placeable.height - visualHeight.roundToPx()) / 2).coerceAtLeast(0)
    layout(placeable.width, placeable.height - 2 * trim) { placeable.place(0, -trim) }
}

@Composable
private fun ImageView(node: AgentUiNode.Image, env: Env, modifier: Modifier) {
    val shape = MaterialTheme.shapes.large
    val data = env.imageData(node.payloadKey)
    val aspect = remember(data) { (data?.uprightAspect() ?: UnknownImageAspect).coerceIn(ImageAspects) }
    val frame = modifier.heightIn(max = Dimens.MediaBubble.maxHeight).aspectRatio(aspect).clip(shape)
    if (data == null) {
        AltBox(node.alt, frame)
    } else {
        val open = env.onImageClick
        val menu = env.onImageSecondaryPress
        val clickable = if (open == null) frame else frame.combinedClickable(
            onClickLabel = stringResource(MR.string.chat_agent_ui_open_image),
            role = Role.Image,
            // The image takes the press, so it also carries the card's long-press menu.
            onLongClick = env.onLongClick,
        ) { open(node.payloadKey) }
        HomebaseImage(
            imageData = data,
            modifier = if (menu == null) clickable else clickable.onSecondaryPress { menu(node.payloadKey) },
            contentDescription = node.alt,
            contentScale = ContentScale.Crop,
            stepUpToPayload = !LocalInScrollingRow.current,
            error = { AltBox(node.alt, Modifier, stringResource(MR.string.chat_image_unavailable)) },
        )
    }
}

@Composable
private fun AltBox(alt: String, modifier: Modifier, note: String? = null) {
    val scheme = MaterialTheme.colorScheme
    // On a Secondary card the usual secondaryContainer box would vanish into the card.
    val onSecondary = LocalAgentUiContainer.current == scheme.secondaryContainer
    val container = if (onSecondary) scheme.surfaceContainerHighest else scheme.secondaryContainer
    val onColor = if (onSecondary) scheme.onSurfaceVariant else scheme.onSecondaryContainer
    Box(modifier.background(container), contentAlignment = Alignment.TopStart) {
        Column(Modifier.fillMaxHeight().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Outlined.BrokenImage, contentDescription = null, tint = onColor)
            Text(alt, style = MaterialTheme.typography.bodyMedium, color = onColor, maxLines = 4, overflow = TextOverflow.Ellipsis)
            note?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = onColor) }
        }
    }
}

private val NumericCell = Regex("""[-+]?[$€£]?\d[\d.,\s]*[kKmMbB%]?""")

@Composable
private fun TableView(node: AgentUiNode.Table, modifier: Modifier) {
    val divider = MaterialTheme.colorScheme.outlineVariant
    val columns = maxOf(node.header.size, node.rows.maxOfOrNull { it.size } ?: 0)
    val numeric = remember(node) {
        List(columns) { c ->
            val cells = node.rows.mapNotNull { it.getOrNull(c)?.trim()?.takeIf(String::isNotEmpty) }
            cells.isNotEmpty() && cells.all(NumericCell::matches)
        }
    }
    @Composable
    fun TableRow(cells: List<String>, style: TextStyle, color: Color) {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            List(columns) { cells.getOrElse(it) { "" } }.forEachIndexed { c, cell ->
                val isNumber = numeric.getOrElse(c) { false }
                Text(
                    cell,
                    Modifier.weight(if (isNumber) 1f else 2f),
                    style = style,
                    color = color,
                    textAlign = if (isNumber) TextAlign.End else TextAlign.Start,
                )
            }
        }
    }
    Column(modifier.fillMaxWidth()) {
        if (node.header.isNotEmpty()) {
            TableRow(node.header, MaterialTheme.typography.labelLarge, MaterialTheme.colorScheme.onSurfaceVariant)
            HorizontalDivider(color = divider)
        }
        node.rows.forEachIndexed { i, row ->
            if (i > 0) HorizontalDivider(color = divider)
            TableRow(row, MaterialTheme.typography.bodyMedium, LocalContentColor.current)
        }
    }
}

@Composable
private fun ButtonView(node: AgentUiNode.Button, env: Env, modifier: Modifier) {
    val copyText = node.copy
    val url = node.url
    val chosen = node.action?.id in env.answered
    val busy = !chosen && node.action?.id in env.pending
    val clipboard = LocalClipboard.current
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    var copied by remember(copyText) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(CopiedMillis)
            copied = false
        }
    }
    // Copy and link buttons act on the device only: they never send an action, so they stay usable after a send.
    val enabled = if (copyText != null || url != null) env.copyEnabled
    else node.action != null && env.usable(node.action) && env.tree.selectionCountsOk(node.action) { env.inputs[it] }
    val onClick = {
        if (url != null) {
            runCatching { uriHandler.openUri(url) }.onFailure { Logger.w(it, tag = "AgentUi") { "open link failed node=${node.id}" } }
        } else if (copyText != null) {
            scope.launch {
                try {
                    clipboard.setClipEntry(clipEntryOf(copyText))
                    copied = true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.w(e, tag = "AgentUi") { "copy failed node=${node.id}" }
                }
            }
        } else {
            node.action?.let { env.fire(it, node.id, node.label) }
        }
        Unit
    }
    val shapes = ButtonDefaults.shapes()
    val chosenLabel = stringResource(MR.string.chat_agent_ui_chosen)
    val m = modifier.trimTouchTarget(ButtonDefaults.MinHeight).then(if (chosen) Modifier.semantics { stateDescription = chosenLabel } else Modifier)
    val label: @Composable () -> Unit = {
        if (busy) {
            LoadingIndicator(Modifier.size(ButtonDefaults.IconSize + 6.dp), color = LocalContentColor.current)
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
        }
        if (copied || chosen) {
            Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize).testTag(if (copied) CopiedIconTag else ChosenIconTag))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
        }
        Text(if (copied) stringResource(MR.string.copied) else node.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (url != null) {
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Icon(
                Icons.AutoMirrored.Outlined.OpenInNew,
                contentDescription = stringResource(MR.string.chat_agent_ui_opens_link),
                modifier = Modifier.size(ButtonDefaults.IconSize).testTag(LinkIconTag),
            )
        }
    }
    // A sent action stays disabled, but keeps its colours so it reads as in progress, not unavailable.
    fun ButtonColors.busyAware() = if (busy || chosen) copy(disabledContainerColor = containerColor, disabledContentColor = contentColor) else this
    when (node.style) {
        ButtonStyle.Filled -> Button(onClick, shapes, m, enabled, ButtonDefaults.buttonColors().busyAware()) { label() }
        ButtonStyle.Tonal -> FilledTonalButton(onClick, shapes, m, enabled, ButtonDefaults.filledTonalButtonColors().busyAware()) { label() }
        ButtonStyle.Outlined -> OutlinedButton(onClick, shapes, m, enabled, ButtonDefaults.outlinedButtonColors().busyAware()) { label() }
        ButtonStyle.Text -> TextButton(onClick, shapes, m, enabled, ButtonDefaults.textButtonColors().busyAware()) { label() }
        ButtonStyle.Destructive -> OutlinedButton(
            onClick,
            shapes,
            m,
            enabled,
            ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error).busyAware(),
            border = BorderStroke(1.dp, if (enabled || busy || chosen) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outlineVariant),
        ) { label() }
    }
}

@Composable
private fun ToggleView(node: AgentUiNode.Toggle, env: Env, modifier: Modifier) {
    val checked = (env.inputs[node.id] ?: node.value.toString()) == "true"
    val enabled = env.usable(node.action)
    Row(
        modifier
            .fillMaxWidth()
            .toggleable(value = checked, enabled = enabled, role = Role.Switch) {
                env.inputs[node.id] = it.toString()
                node.action?.let { a -> env.fire(a, node.id, node.label, mapOf(node.id to checked.toString())) }
            }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(node.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun TextInputView(node: AgentUiNode.TextInput, env: Env, modifier: Modifier) {
    val enabled = env.usable(node.action)
    val send = !node.multiline && node.action != null
    OutlinedTextField(
        value = env.inputs[node.id] ?: node.value,
        onValueChange = {
            env.inputs[node.id] = env.tree.fitText(node.id, it.truncateToCodePoints(node.maxLength), env.inputs.snapshot())
        },
        modifier = modifier.fillMaxWidth(),
        enabled = enabled,
        label = { Text(node.label) },
        singleLine = !node.multiline,
        minLines = if (node.multiline) 2 else 1,
        maxLines = if (node.multiline) 6 else 1,
        keyboardOptions = KeyboardOptions(imeAction = if (send) ImeAction.Send else if (node.multiline) ImeAction.Default else ImeAction.Done),
        keyboardActions = KeyboardActions(onSend = { node.action?.let { env.fire(it, node.id, node.label) } }),
    )
}

@Composable
private fun SelectView(node: AgentUiNode.Select, env: Env, modifier: Modifier) {
    val enabled = env.usable(node.action)
    val current = env.inputs[node.id] ?: node.value
    ChipGroup(node.label, modifier) {
        for (option in node.options) key(option.id) {
            AgentChip(option.label, current == option.id, enabled = enabled) {
                if (current == option.id) return@AgentChip
                env.inputs[node.id] = option.id
                node.action?.let { env.fire(it, node.id, option.label, mapOf(node.id to current)) }
            }
        }
    }
}

@Composable
private fun MultiSelectView(node: AgentUiNode.MultiSelect, env: Env, modifier: Modifier) {
    val raw = env.inputs[node.id] ?: env.tree.inputs.getValue(node.id)
    val picked = remember(raw) { raw.split(MULTI_SELECT_SEPARATOR).toSet() }
    ChipGroup(node.label, modifier) {
        for (option in node.options) key(option.id) {
            val selected = option.id in picked
            AgentChip(option.label, selected, enabled = env.enabled, role = Role.Checkbox) {
                env.inputs[node.id] = node.join(if (selected) picked - option.id else picked + option.id)
            }
        }
    }
}

@Composable
private fun ChipGroup(label: String, modifier: Modifier, chips: @Composable () -> Unit) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { chips() }
    }
}
