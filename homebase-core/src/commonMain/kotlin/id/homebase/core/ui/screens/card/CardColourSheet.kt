@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package id.homebase.core.ui.screens.card

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import id.homebase.resources.profile_card_gradient_colour
import id.homebase.resources.profile_card_pattern_colour
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.semantics.heading
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ButtonDefaults
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import id.homebase.common.util.formatDecimal
import id.homebase.core.widget.AdaptiveSheet
import id.homebase.resources.MR
import id.homebase.resources.decimal_separator
import id.homebase.resources.profile_card_colours_custom_title
import id.homebase.resources.profile_card_colours_hex
import id.homebase.resources.profile_card_colours_hex_invalid
import id.homebase.resources.profile_card_colours_suggested
import id.homebase.resources.close
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.IconButton
import id.homebase.resources.profile_card_colours_contrast_description
import id.homebase.resources.profile_card_colours_contrast_status
import id.homebase.resources.profile_card_colours_use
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

internal enum class ColourTarget(val label: StringResource, val isButton: Boolean = false) {
    GROUND(MR.string.profile_card_colours_target_ground),
    INK(MR.string.profile_card_colours_target_ink),
    SURFACE(MR.string.profile_card_colours_target_surface, isButton = true),
    SURFACE_INK(MR.string.profile_card_colours_target_surface_ink, isButton = true),
    ACCENT(MR.string.profile_card_tool_accent),
    GRADIENT(MR.string.profile_card_gradient_colour),
    PATTERN(MR.string.profile_card_pattern_colour),
}

// The button colours live with the button style, in Links.
private val PALETTE_TARGETS = listOf(ColourTarget.GROUND, ColourTarget.INK)

internal fun CardPalette.of(target: ColourTarget): String = when (target) {
    ColourTarget.GROUND -> ground
    ColourTarget.INK -> ink
    ColourTarget.SURFACE -> surface
    ColourTarget.SURFACE_INK -> surfaceInk
    ColourTarget.ACCENT -> accent
    ColourTarget.GRADIENT, ColourTarget.PATTERN -> null
}!!

private fun CardPalette.with(target: ColourTarget, hex: String): CardPalette = when (target) {
    ColourTarget.GROUND -> copy(ground = hex)
    ColourTarget.INK -> copy(ink = hex)
    ColourTarget.SURFACE -> copy(surface = hex)
    ColourTarget.SURFACE_INK -> copy(surfaceInk = hex)
    ColourTarget.ACCENT -> copy(accent = hex)
    ColourTarget.GRADIENT, ColourTarget.PATTERN -> this
}

// Floored, so a ratio just short of the bar never reads as reaching it.
@Composable
private fun ratioText(ratio: Double): String =
    formatDecimal(floor(ratio * 10) / 10, 1).let { if ('.' in it) it else "$it.0" }.replace(".", stringResource(MR.string.decimal_separator))

// Scrim-free and short, so the card stays in view above it and changes as the colour does.
@Composable
internal fun CardColourSheet(
    design: String,
    overrides: CardOverrides,
    enabled: Boolean,
    onColours: (CardPalette) -> Unit,
    onButtonColours: (CardPalette) -> Unit,
    onAccent: (String) -> Unit,
    onGradient: (String) -> Unit,
    onPattern: (String) -> Unit,
    onColourFix: (ColourFix) -> Unit,
    picking: ColourTarget?,
    fromRows: Boolean,
    onPick: (ColourTarget?) -> Unit,
    edge: AdaptiveSheetEdge?,
    top: Float?,
    onDismiss: () -> Unit,
) {
    val density = LocalDensity.current
    val window = LocalWindowInfo.current.containerSize.height
    val chrome = with(density) { BottomSheetDefaults.modalWindowInsets.getBottom(this).toDp() }
    // Level with the panel it came from, so the card above doesn't move.
    val size = top?.let { Modifier.height(maxOf(with(density) { (window - it).toDp() } - chrome, MIN_PICKER_HEIGHT)) }
        ?: Modifier.heightIn(max = with(density) { (window * SHEET_HEIGHT_FRACTION).toDp() })
    AdaptiveSheet(onDismiss = onDismiss, expandFully = true, scrimColor = Color.Transparent, edge = edge, dragHandle = false) {
        CardColourPicker(
            design, overrides, enabled, onColours, onButtonColours, onAccent, onGradient, onPattern, onColourFix, picking, fromRows, onPick,
            onClose = { dismiss() },
            modifier = size.padding(start = 24.dp, end = 24.dp, top = 12.dp),
        )
    }
}

// No picking shows the Your colours rows; a row opens its colour, and that picker's X goes back to the rows.
// Low contrast warns and offers a fix, but is allowed; undo covers a colour regretted.
@Composable
internal fun CardColourPicker(
    design: String,
    overrides: CardOverrides,
    enabled: Boolean,
    onColours: (CardPalette) -> Unit,
    onButtonColours: (CardPalette) -> Unit,
    onAccent: (String) -> Unit,
    onGradient: (String) -> Unit,
    onPattern: (String) -> Unit,
    onColourFix: (ColourFix) -> Unit,
    picking: ColourTarget?,
    fromRows: Boolean,
    onPick: (ColourTarget?) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = overrides.shownAccent(design) ?: CardDesignSpecs.accentsFor(design, overrides.valueOf(CardOption.COLOURS)).firstOrNull()
    val forButtons = picking?.isButton == true
    val colours = (if (forButtons) overrides.buttonColours(design) else overrides.pickedColours(design)).copy(accent = accent)
    // The accent is its own option, so it never rides along with the four colours.
    val pick = { edited: CardPalette ->
        if (edited.accent != colours.accent) edited.accent?.let(onAccent)
        else if (edited != colours) (if (forButtons) onButtonColours else onColours)(edited.copy(accent = null))
    }
    if (picking == null) {
        SheetColumn(stringResource(MR.string.profile_card_colours_custom_title), onClose, 8.dp, modifier) {
            PALETTE_TARGETS.forEach { target -> ColourRow(stringResource(target.label), colours.of(target), enabled) { onPick(target) } }
            // Judged on what the text sits on, so a gradient's fix and this check agree.
            val grounds = overrides.textGrounds(design)
            val checked = overrides.checkedAccent(design)
            val fix = overrides.colourFix(design)
            val faintInk = grounds.minByOrNull { contrastRatio(colours.ink!!, it) }?.takeIf { contrastRatio(colours.ink!!, it) < READABLE_CONTRAST }
            val faintAccent = checked?.let { a -> grounds.minByOrNull { contrastRatio(a, it) }?.takeIf { contrastRatio(a, it) < ACCENT_CONTRAST } }
            val fixLabel = fix?.let { stringResource(it.label) }
            if (faintInk != null) ContrastLine(ColourTarget.INK.label, colours.ink!!, faintInk, enabled, fixLabel) { fix?.let(onColourFix) }
            else if (faintAccent != null) ContrastLine(ColourTarget.ACCENT.label, checked, faintAccent, enabled, fixLabel, needed = ACCENT_CONTRAST) { fix?.let(onColourFix) }
        }
        return
    }
    val gradient = overrides.backdrop?.from?.takeIf { overrides.background == CardBackgrounds.GRADIENT }
    val value = when (picking) {
        ColourTarget.GRADIENT -> gradient ?: colours.ground!!
        ColourTarget.PATTERN -> overrides.patternColour(design)
        else -> colours.of(picking)
    }
    val onHex: (String) -> Unit = { hex ->
        when (picking) {
            ColourTarget.GRADIENT -> onGradient(hex)
            ColourTarget.PATTERN -> onPattern(hex)
            else -> pick(colours.with(picking, hex))
        }
    }
    // Fixed per colour being edited, so a swatch doesn't move under the finger as the colours change.
    val swatches = remember(design, picking) {
        suggestedColours(picking, when (picking) {
            ColourTarget.GRADIENT -> colours.copy(ground = value)
            ColourTarget.PATTERN -> colours.copy(accent = value)
            else -> colours
        })
    }
    SheetColumn(stringResource(picking.label), { if (fromRows) onPick(null) else onClose() }, 12.dp, modifier) {
        HsvColourPicker(value, enabled, onHex = onHex)
        key(picking) { HexField(value, enabled, onHex) }
        if (design == CardDesign.POSTER && picking == ColourTarget.GROUND) Text(
            text = stringResource(MR.string.profile_card_colours_poster_dark),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        HorizontalDivider()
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
                        // Revealing it would scroll the sheet to its last row on open, past the title.
                        reveal = false,
                    )
                }
            }
        }
    }
}

@Composable
internal fun ButtonColourRows(design: String, overrides: CardOverrides, enabled: Boolean, onColours: (CardPalette) -> Unit, onPick: (ColourTarget) -> Unit, modifier: Modifier = Modifier) {
    val colours = overrides.buttonColours(design).copy(accent = null)
    Column(modifier) {
        listOf(ColourTarget.SURFACE, ColourTarget.SURFACE_INK).forEach { target -> ColourRow(stringResource(target.label), colours.of(target), enabled) { onPick(target) } }
        val buttonText = readableButtonText(colours.surface!!)
        if (contrastRatio(colours.surfaceInk!!, colours.surface) < READABLE_CONTRAST) {
            ContrastLine(ColourTarget.SURFACE_INK.label, colours.surfaceInk, colours.surface, enabled, buttonText?.let { stringResource(MR.string.profile_card_colours_use, it.uppercase()) }) {
                buttonText?.let { onColours(colours.copy(surfaceInk = it)) }
            }
        }
    }
}

// The title, its X and the divider stay put; only what's below them scrolls.
@Composable
private fun SheetColumn(title: String, onClose: () -> Unit, gap: Dp, modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).semantics { heading() })
            IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, contentDescription = stringResource(MR.string.close)) }
        }
        HorizontalDivider()
        Column(
            modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).imePadding().padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(gap),
            content = content,
        )
    }
}

// A label, and the colour as a swatch and its hex; the whole row opens the picker.
@Composable
internal fun ColourRow(label: String, hex: String, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val swatchShape = RoundedCornerShape(8.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(MaterialTheme.shapes.medium)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .handCursor(enabled)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Row(
            modifier = Modifier.background(colors.surfaceContainerHighest, CircleShape).padding(start = 6.dp, end = 14.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.size(28.dp).background(Color(hexToArgb(hex)), swatchShape).border(1.dp, colors.outlineVariant, swatchShape))
            Text(hex.uppercase(), style = MaterialTheme.typography.labelLarge)
        }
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

@Composable
private fun ContrastLine(
    pair: StringResource,
    text: String,
    under: String,
    enabled: Boolean,
    fix: String?,
    needed: Double = READABLE_CONTRAST,
    onFix: () -> Unit,
) {
    val ratio = contrastRatio(text, under)
    val colors = MaterialTheme.colorScheme
    val tint = colors.error
    val label = stringResource(pair)
    val status = stringResource(MR.string.profile_card_colours_too_faint)
    val description = stringResource(MR.string.profile_card_colours_contrast_description, label, ratioText(ratio), status, ratioText(needed))
    Row(
        Modifier.fillMaxWidth().height(CONTRAST_LINE_HEIGHT),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.weight(1f).clearAndSetSemantics { contentDescription = description }, verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.ErrorOutline, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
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
        if (fix != null) FixButton(fix, enabled, description, onFix)
    }
}

@Composable
internal fun FixButton(label: String, enabled: Boolean, context: String, onFix: () -> Unit) {
    TextButton(
        onClick = onFix,
        enabled = enabled,
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
        modifier = Modifier.semantics { contentDescription = "$label, $context" },
    ) { Text(label, maxLines = 1) }
}

private const val SHEET_HEIGHT_FRACTION = 0.55f
// The title, the colour square and the hue track stay in view above a short panel such as Plain's.
private val MIN_PICKER_HEIGHT = 300.dp
private val CONTRAST_LINE_HEIGHT = 56.dp

private const val HEX_PREFIX = "#"
