@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package id.homebase.core.ui.screens.card

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material3.ButtonDefaults
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import id.homebase.core.widget.AdaptiveSheetEdge
import id.homebase.core.widget.homebaseFieldColors
import id.homebase.core.widget.HomebaseFieldShape
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonShapes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import id.homebase.common.util.formatDecimal
import id.homebase.core.ui.screens.profile.PanelHeader
import id.homebase.core.widget.AdaptiveSheet
import id.homebase.core.widget.connectedButtonShapes
import id.homebase.resources.MR
import id.homebase.resources.decimal_separator
import id.homebase.resources.done
import id.homebase.resources.profile_card_colours_custom_title
import id.homebase.resources.profile_card_colours_fix
import id.homebase.resources.profile_card_colours_hex
import id.homebase.resources.profile_card_colours_hex_invalid
import id.homebase.resources.profile_card_colours_suggested
import id.homebase.resources.close
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.IconButton
import id.homebase.resources.profile_card_gradient_custom_title
import id.homebase.resources.profile_card_gradient_end
import id.homebase.resources.profile_card_gradient_start
import id.homebase.resources.profile_card_colours_contrast_description
import id.homebase.resources.profile_card_colours_contrast_status
import id.homebase.resources.profile_card_colours_fix_short
import id.homebase.resources.profile_card_colours_readable
import id.homebase.resources.profile_card_colours_too_faint
import id.homebase.resources.profile_card_colours_poster_dark
import id.homebase.resources.profile_card_colours_swatch
import id.homebase.resources.profile_card_colours_target_ground
import id.homebase.resources.profile_card_colours_target_ink
import id.homebase.resources.profile_card_colours_target_surface
import id.homebase.resources.profile_card_colours_target_surface_ink
import id.homebase.resources.profile_card_tool_accent
import kotlin.math.floor
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

internal enum class ColourTarget(val label: StringResource) {
    GROUND(MR.string.profile_card_colours_target_ground),
    INK(MR.string.profile_card_colours_target_ink),
    SURFACE(MR.string.profile_card_colours_target_surface),
    SURFACE_INK(MR.string.profile_card_colours_target_surface_ink),
    ACCENT(MR.string.profile_card_tool_accent),
    GRADIENT_START(MR.string.profile_card_gradient_start),
    GRADIENT_END(MR.string.profile_card_gradient_end),
}

private val PALETTE_TARGETS = listOf(ColourTarget.GROUND, ColourTarget.INK, ColourTarget.SURFACE, ColourTarget.SURFACE_INK)
private val GRADIENT_TARGETS = listOf(ColourTarget.GRADIENT_START, ColourTarget.GRADIENT_END)

internal fun CardPalette.of(target: ColourTarget): String = when (target) {
    ColourTarget.GROUND -> ground
    ColourTarget.INK -> ink
    ColourTarget.SURFACE -> surface
    ColourTarget.SURFACE_INK -> surfaceInk
    ColourTarget.ACCENT -> accent
    ColourTarget.GRADIENT_START, ColourTarget.GRADIENT_END -> null
}!!

private fun CardPalette.with(target: ColourTarget, hex: String): CardPalette = when (target) {
    ColourTarget.GROUND -> copy(ground = hex)
    ColourTarget.INK -> copy(ink = hex)
    ColourTarget.SURFACE -> copy(surface = hex)
    ColourTarget.SURFACE_INK -> copy(surfaceInk = hex)
    ColourTarget.ACCENT -> copy(accent = hex)
    ColourTarget.GRADIENT_START, ColourTarget.GRADIENT_END -> this
}

// Floored, so a ratio just short of the bar never reads as reaching it.
@Composable
private fun ratioText(ratio: Double): String =
    formatDecimal(floor(ratio * 10) / 10, 1).let { if ('.' in it) it else "$it.0" }.replace(".", stringResource(MR.string.decimal_separator))

@Composable
internal fun CardColourSheet(
    design: String,
    overrides: CardOverrides,
    enabled: Boolean,
    onColours: (CardPalette) -> Unit,
    onAccent: (String) -> Unit,
    initial: ColourTarget,
    edge: AdaptiveSheetEdge?,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    onBackdrop: (String, CardBackdrop) -> Unit = { _, _ -> },
) {
    // Scrim-free and a fixed height, so the top of the card stays in view above it while its colours change.
    val height = with(LocalDensity.current) { (LocalWindowInfo.current.containerSize.height * SHEET_HEIGHT_FRACTION).toDp() }
    AdaptiveSheet(onDismiss = onDismiss, expandFully = true, scrimColor = Color.Transparent, edge = edge) {
        CardColourPicker(
            design, overrides, enabled, onColours, onAccent, initial,
            modifier = Modifier.height(height).padding(start = 24.dp, end = 24.dp),
            scrollBody = true,
            onBackdrop = onBackdrop,
            onConfirm = { dismiss(then = onConfirm) },
            onCancel = { dismiss() },
        )
    }
}

// Low contrast warns and offers a fix, but is allowed.
@Composable
internal fun CardColourPicker(
    design: String,
    overrides: CardOverrides,
    enabled: Boolean,
    onColours: (CardPalette) -> Unit,
    onAccent: (String) -> Unit,
    initial: ColourTarget,
    modifier: Modifier = Modifier,
    onConfirm: (() -> Unit)? = null,
    onCancel: (() -> Unit)? = null,
    scrollBody: Boolean = false,
    onBackdrop: (String, CardBackdrop) -> Unit = { _, _ -> },
) {
    val spec = CardDesignSpecs.of(design)
    val accent = overrides.shownAccent(design) ?: CardDesignSpecs.accentsFor(design, overrides.valueOf(CardOption.COLOURS)).firstOrNull()
    val colours = overrides.pickedColours(design).copy(accent = accent)
    if (initial in GRADIENT_TARGETS) return GradientPicker(design, overrides, colours, enabled, initial, modifier, onConfirm, onCancel, scrollBody, onBackdrop)
    // The accent opens alone, from its own chip, so the four colours keep the shade square and hue slider in the half-open sheet.
    val targets = if (initial == ColourTarget.ACCENT && accent != null && CardOption.ACCENT in spec?.options.orEmpty()) listOf(ColourTarget.ACCENT)
    else PALETTE_TARGETS
    var target by rememberSaveable { mutableStateOf(initial.takeIf { it in targets } ?: ColourTarget.GROUND) }
    // Fixed per colour being edited, so a swatch doesn't move under the finger as the colours change.
    val swatches = remember(design, target) { suggestedColours(target, colours) }
    // The accent is its own option, so it never rides along with the four colours.
    val pick = { edited: CardPalette ->
        if (edited.accent != colours.accent) edited.accent?.let(onAccent)
        else if (edited != colours) onColours(edited.copy(accent = null))
    }
    ColourEditor(
        title = stringResource(targets.singleOrNull()?.label ?: MR.string.profile_card_colours_custom_title),
        targets = targets.map { it to colours.of(it) },
        target = target,
        onTarget = { target = it },
        swatches = swatches,
        enabled = enabled,
        onHex = { pick(colours.with(target, it)) },
        modifier = modifier,
        onConfirm = onConfirm,
        onCancel = onCancel,
        scrollBody = scrollBody,
        note = if (design == CardDesign.POSTER && target == ColourTarget.GROUND) MR.string.profile_card_colours_poster_dark else null,
    ) { dragging ->
        ContrastLine(ColourTarget.INK.label, colours.ink!!, colours.ground!!, dragging, enabled) {
            nearestShade(colours.ink) { contrastRatio(it, colours.ground) >= READABLE_CONTRAST }?.let { pick(colours.copy(ink = it)) }
        }
        ContrastLine(ColourTarget.SURFACE_INK.label, colours.surfaceInk!!, colours.surface!!, dragging, enabled) {
            nearestShade(colours.surfaceInk) { contrastRatio(it, colours.surface) >= READABLE_CONTRAST }?.let { pick(colours.copy(surfaceInk = it)) }
        }
    }
}

// The card's text and accent sit on both ends, so each end is held to the bars the ground is.
@Composable
private fun GradientPicker(
    design: String,
    overrides: CardOverrides,
    colours: CardPalette,
    enabled: Boolean,
    initial: ColourTarget,
    modifier: Modifier,
    onConfirm: (() -> Unit)?,
    onCancel: (() -> Unit)?,
    scrollBody: Boolean,
    onBackdrop: (String, CardBackdrop) -> Unit,
) {
    val ink = colours.ink!!
    val accent = colours.accent
    val saved = overrides.backdrop?.takeIf { overrides.background == CardBackgrounds.GRADIENT && it.from != null && it.to != null }
    // A first custom gradient starts from the first ready-made one that reads, or the plain ground.
    val opening = remember(design) {
        saved ?: gradientsReadableWith(Color(hexToArgb(ink)), accent?.let { Color(hexToArgb(it)) }).firstOrNull()
            ?.let { (from, to) -> CardBackdrop(from = from, to = to) } ?: CardBackdrop(from = colours.ground, to = colours.ground)
    }
    val gradient = saved ?: opening
    val from = gradient.from!!
    val to = gradient.to!!
    val apply = { edited: CardBackdrop -> onBackdrop(CardBackgrounds.GRADIENT, edited.copy(direction = gradient.direction ?: CardBackgrounds.DEFAULT_DIRECTION)) }
    var target by rememberSaveable { mutableStateOf(initial) }
    val value = if (target == ColourTarget.GRADIENT_START) from else to
    val swatches = remember(design, target) { suggestedColours(ColourTarget.GROUND, colours.copy(ground = value)) }
    val edit = { hex: String -> apply(if (target == ColourTarget.GRADIENT_START) gradient.copy(from = hex) else gradient.copy(to = hex)) }
    val readable = { hex: String -> contrastRatio(ink, hex) >= READABLE_CONTRAST && (accent == null || contrastRatio(accent, hex) >= ACCENT_CONTRAST) }
    val fix = { apply(gradient.copy(from = nearestShade(from, readable) ?: from, to = nearestShade(to, readable) ?: to)) }
    ColourEditor(
        title = stringResource(MR.string.profile_card_gradient_custom_title),
        targets = GRADIENT_TARGETS.map { it to if (it == ColourTarget.GRADIENT_START) from else to },
        target = target,
        onTarget = { target = it },
        swatches = swatches,
        enabled = enabled,
        onHex = edit,
        modifier = modifier,
        onConfirm = onConfirm,
        onCancel = onCancel,
        scrollBody = scrollBody,
    ) { dragging ->
        ContrastLine(ColourTarget.INK.label, ink, listOf(from, to).minBy { contrastRatio(ink, it) }, dragging, enabled, onFix = fix)
        accent?.let { ContrastLine(ColourTarget.ACCENT.label, it, listOf(from, to).minBy { end -> contrastRatio(it, end) }, dragging, enabled, ACCENT_CONTRAST, fix) }
    }
}

@Composable
private fun ColourEditor(
    title: String,
    targets: List<Pair<ColourTarget, String>>,
    target: ColourTarget,
    onTarget: (ColourTarget) -> Unit,
    swatches: List<String>,
    enabled: Boolean,
    onHex: (String) -> Unit,
    modifier: Modifier,
    onConfirm: (() -> Unit)?,
    onCancel: (() -> Unit)?,
    scrollBody: Boolean,
    note: StringResource? = null,
    contrast: @Composable (dragging: Boolean) -> Unit,
) {
    val value = targets.first { it.first == target }.second
    // In the sheet everything scrolls as one, the header and role buttons included; the picker keeps its own drags.
    val scroll = if (scrollBody) Modifier.verticalScroll(rememberScrollState()).imePadding().padding(bottom = 24.dp) else Modifier
    Column(modifier = modifier.fillMaxWidth().then(scroll), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (onCancel != null) IconButton(onClick = onCancel) { Icon(Icons.Outlined.Close, contentDescription = stringResource(MR.string.close)) }
            PanelHeader(icon = Icons.Outlined.Palette, title = title, modifier = Modifier.weight(1f))
            if (onConfirm != null) IconButton(onClick = onConfirm) { Icon(Icons.Outlined.Check, contentDescription = stringResource(MR.string.done)) }
        }
        // Two by two keeps the shade square in the half-open sheet on a phone, with room for the longest label at a large font.
        if (targets.size > 1) Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
            targets.chunked(2).forEach { pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
                    pair.forEachIndexed { index, (entry, hex) ->
                        TargetButton(
                            label = stringResource(entry.label),
                            hex = hex,
                            selected = entry == target,
                            shapes = connectedButtonShapes(index, pair.size),
                            onClick = { onTarget(entry) },
                        )
                    }
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            var dragging by remember { mutableStateOf(false) }
            HsvColourPicker(value, enabled, onHex = onHex, onDragging = { dragging = it })
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(MR.string.profile_card_colours_suggested),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ScrollableChoiceRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    swatches.forEach { hex ->
                        Swatch(
                            fill = Color(hexToArgb(hex)),
                            selected = hex.equals(value, ignoreCase = true),
                            enabled = enabled,
                            description = stringResource(MR.string.profile_card_colours_swatch, hex),
                            onClick = { onHex(hex) },
                        )
                    }
                }
            }
            note?.let {
                Text(
                    text = stringResource(it),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            key(target) { HexField(value, enabled, onHex) }
            // Last, and holding their room while hidden, so a warning never moves the picker or the field.
            Column { contrast(dragging) }
        }
    }
}

@Composable
private fun RowScope.TargetButton(label: String, hex: String, selected: Boolean, shapes: ToggleButtonShapes, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    ToggleButton(
        checked = selected,
        onCheckedChange = { onClick() },
        shapes = shapes,
        colors = quietToggleColors(),
        contentPadding = PaddingValues(horizontal = 8.dp),
        modifier = Modifier.weight(1f).heightIn(min = 48.dp).handCursor().semantics { role = Role.RadioButton },
    ) {
        InkDot(Color(hexToArgb(hex)), 16.dp, edge = colors.outline)
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
    }
}

private const val HEX_DIGITS = 6
private val HEX_DOT_SIZE = 22.dp

private fun hexDigitsOf(text: String) = text.uppercase().filter { it in '0'..'9' || it in 'A'..'F' }.take(HEX_DIGITS)

@Composable
private fun HexField(value: String, enabled: Boolean, onHex: (String) -> Unit) {
    var digits by remember { mutableStateOf(hexDigitsOf(value)) }
    // Rewriting what was just typed into its normal form would move the caret.
    LaunchedEffect(value) { if ("#$digits" != value) digits = hexDigitsOf(value) }
    val complete = digits.length == HEX_DIGITS
    val focus = LocalFocusManager.current
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    OutlinedTextField(
        value = digits,
        onValueChange = { typed ->
            digits = hexDigitsOf(typed)
            if (digits.length == HEX_DIGITS) onHex("#$digits")
        },
        label = { Text(stringResource(MR.string.profile_card_colours_hex)) },
        prefix = { Text(HEX_PREFIX) },
        leadingIcon = {
            val description = stringResource(MR.string.profile_card_colours_swatch, value)
            Box(Modifier.semantics { contentDescription = description }) {
                InkDot(Color(hexToArgb(value)), HEX_DOT_SIZE, edge = MaterialTheme.colorScheme.outline)
            }
        },
        // The line is always there, so the field keeps its height as digits are typed.
        supportingText = {
            Text(stringResource(MR.string.profile_card_colours_hex_invalid), modifier = if (complete) Modifier.alpha(0f).clearAndSetSemantics {} else Modifier)
        },
        isError = !complete,
        singleLine = true,
        enabled = enabled,
        interactionSource = interactionSource,
        shape = HomebaseFieldShape,
        colors = homebaseFieldColors(enabled, !complete, focused),
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Ascii,
            capitalization = KeyboardCapitalization.Characters,
            imeAction = ImeAction.Done,
            autoCorrectEnabled = false,
        ),
        keyboardActions = KeyboardActions(onDone = {
            if (complete) onHex("#$digits")
            focus.clearFocus()
        }),
        textStyle = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.fillMaxWidth(),
    )
}

// The style settles when the finger lifts, so a drag across 4.5:1 changes only the ratio, not the look.
@Composable
private fun ContrastLine(
    pair: StringResource,
    text: String,
    under: String,
    dragging: Boolean,
    enabled: Boolean,
    needed: Double = READABLE_CONTRAST,
    onFix: () -> Unit,
) {
    val ratio = contrastRatio(text, under)
    val readable = ratio >= needed
    var shownReadable by remember { mutableStateOf(readable) }
    LaunchedEffect(readable, dragging) { if (!dragging) shownReadable = readable }
    val colors = MaterialTheme.colorScheme
    val tint = if (shownReadable) colors.onSurfaceVariant else colors.error
    val label = stringResource(pair)
    val status = stringResource(if (shownReadable) MR.string.profile_card_colours_readable else MR.string.profile_card_colours_too_faint)
    val description = stringResource(MR.string.profile_card_colours_contrast_description, label, ratioText(ratio), status, ratioText(needed))
    // Only a faint pair is worth a line.
    Row(
        Modifier.fillMaxWidth().height(CONTRAST_LINE_HEIGHT).then(if (shownReadable) Modifier.alpha(0f).clearAndSetSemantics {} else Modifier),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.weight(1f).clearAndSetSemantics { contentDescription = description }, verticalAlignment = Alignment.CenterVertically) {
            Icon(if (shownReadable) Icons.Outlined.CheckCircle else Icons.Outlined.ErrorOutline, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = tint, maxLines = 1)
            Spacer(Modifier.width(6.dp))
            Text(
                text = stringResource(MR.string.profile_card_colours_contrast_status, ratioText(ratio), status),
                style = MaterialTheme.typography.bodyMedium,
                color = tint,
                maxLines = 1,
            )
        }
        val fix = stringResource(MR.string.profile_card_colours_fix)
        TextButton(
            onClick = onFix,
            enabled = enabled && !shownReadable,
            colors = ButtonDefaults.textButtonColors(contentColor = colors.error),
            modifier = Modifier.semantics { contentDescription = "$fix, $description" },
        ) { Text(stringResource(MR.string.profile_card_colours_fix_short), maxLines = 1) }
    }
}

private const val SHEET_HEIGHT_FRACTION = 0.45f
private val CONTRAST_LINE_HEIGHT = 56.dp

private const val HEX_PREFIX = "#"
