package id.homebase.core.ui.screens.card

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import id.homebase.common.util.formatDecimal
import id.homebase.core.ui.screens.profile.PanelHeader
import id.homebase.core.widget.AdaptiveSheet
import id.homebase.resources.MR
import id.homebase.resources.decimal_separator
import id.homebase.resources.done
import id.homebase.resources.profile_card_colours_custom_title
import id.homebase.resources.profile_card_colours_fix
import id.homebase.resources.profile_card_colours_hex
import id.homebase.resources.profile_card_colours_hex_invalid
import id.homebase.resources.profile_card_colours_low_button
import id.homebase.resources.profile_card_colours_low_ink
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
}

private fun CardPalette.of(target: ColourTarget): String = when (target) {
    ColourTarget.GROUND -> ground
    ColourTarget.INK -> ink
    ColourTarget.SURFACE -> surface
    ColourTarget.SURFACE_INK -> surfaceInk
    ColourTarget.ACCENT -> accent
}!!

private fun CardPalette.with(target: ColourTarget, hex: String): CardPalette = when (target) {
    ColourTarget.GROUND -> copy(ground = hex)
    ColourTarget.INK -> copy(ink = hex)
    ColourTarget.SURFACE -> copy(surface = hex)
    ColourTarget.SURFACE_INK -> copy(surfaceInk = hex)
    ColourTarget.ACCENT -> copy(accent = hex)
}

// Floored, so a ratio just short of the bar never reads as reaching it.
@Composable
private fun ratioText(ratio: Double): String =
    formatDecimal(floor(ratio * 10) / 10, 1).replace(".", stringResource(MR.string.decimal_separator))

@Composable
internal fun CardColourSheet(
    design: String,
    overrides: CardOverrides,
    enabled: Boolean,
    onColours: (CardPalette) -> Unit,
    onAccent: (String) -> Unit,
    initial: ColourTarget,
    onDismiss: () -> Unit,
) {
    // Scrim-free on a phone, so the card above stays in view while its colours change.
    AdaptiveSheet(onDismiss = onDismiss, scrimColor = Color.Transparent) {
        CardColourPicker(
            design, overrides, enabled, onColours, onAccent, initial,
            modifier = Modifier.verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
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
    onDone: (() -> Unit)? = null,
) {
    val spec = CardDesignSpecs.of(design)
    val accent = overrides.palette?.accent ?: spec?.accent?.takeIf { it.isNotEmpty() } ?: CardDesignSpecs.accentsFor(design, overrides.valueOf(CardOption.COLOURS)).firstOrNull()
    val colours = overrides.pickedColours(design).copy(accent = accent)
    val targets = ColourTarget.entries.filter { it != ColourTarget.ACCENT || (accent != null && CardOption.ACCENT in spec?.options.orEmpty()) }
    // Fixed when the picker opens, so a swatch doesn't move under the finger as the colours change.
    val swatches = remember(design) {
        (listOf(colours.ground, colours.ink, colours.surface, colours.surfaceInk) +
            CardDesignSpecs.accentsFor(design, colours.ground) + listOf("#FFFFFF", "#000000"))
            .filterNotNull().distinctBy { it.uppercase() }
    }
    var target by rememberSaveable { mutableStateOf(initial.takeIf { it in targets } ?: ColourTarget.GROUND) }
    val value = colours.of(target)
    // The accent is its own option, so it never rides along with the four colours.
    val pick = { edited: CardPalette ->
        if (edited.accent != colours.accent) edited.accent?.let(onAccent)
        else if (edited != colours) onColours(edited.copy(accent = null))
    }
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PanelHeader(icon = Icons.Outlined.Palette, title = stringResource(MR.string.profile_card_colours_custom_title), modifier = Modifier.weight(1f))
            if (onDone != null) TextButton(onClick = onDone) { Text(stringResource(MR.string.done)) }
        }
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            targets.forEachIndexed { index, entry ->
                TargetRow(
                    label = stringResource(entry.label),
                    hex = colours.of(entry),
                    selected = entry == target,
                    index = index,
                    count = targets.size,
                    onClick = { target = entry },
                )
            }
        }
        ScrollableChoiceRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            swatches.forEach { hex ->
                Swatch(
                    fill = Color(hexToArgb(hex)),
                    selected = hex.equals(value, ignoreCase = true),
                    enabled = enabled,
                    description = stringResource(MR.string.profile_card_colours_swatch, hex),
                    onClick = { pick(colours.with(target, hex)) },
                )
            }
        }
        key(target) { HexField(value, enabled) { pick(colours.with(target, it)) } }
        if (design == CardDesign.POSTER && target == ColourTarget.GROUND) {
            Text(
                text = stringResource(MR.string.profile_card_colours_poster_dark),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        ContrastWarning(colours.ink!!, colours.ground!!, MR.string.profile_card_colours_low_ink, enabled) { pick(colours.copy(ink = it)) }
        ContrastWarning(colours.surfaceInk!!, colours.surface!!, MR.string.profile_card_colours_low_button, enabled) { pick(colours.copy(surfaceInk = it)) }
    }
}

@Composable
private fun TargetRow(label: String, hex: String, selected: Boolean, index: Int, count: Int, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        selected = selected,
        onClick = onClick,
        color = if (selected) colors.secondaryContainer else colors.surfaceContainerHigh,
        contentColor = if (selected) colors.onSecondaryContainer else colors.onSurface,
        shape = groupedShape(index, count),
        modifier = Modifier.fillMaxWidth().handCursor().semantics { role = Role.RadioButton },
    ) {
        Row(
            modifier = Modifier.heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            InkDot(Color(hexToArgb(hex)), 24.dp, edge = colors.outline)
            Spacer(Modifier.width(16.dp))
            Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Text(hex, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

private fun hexOf(text: String) = "#" + text.removePrefix("#").uppercase()

@Composable
private fun HexField(value: String, enabled: Boolean, onHex: (String) -> Unit) {
    var text by remember { mutableStateOf(value) }
    // Rewriting what was just typed into its normal form would move the caret.
    LaunchedEffect(value) { if (hexOf(text) != value) text = value }
    val valid = CardOverrides.HEX_COLOUR.matches(hexOf(text))
    OutlinedTextField(
        value = text,
        onValueChange = { typed ->
            text = typed.trim()
            hexOf(text).takeIf { CardOverrides.HEX_COLOUR.matches(it) }?.let(onHex)
        },
        label = { Text(stringResource(MR.string.profile_card_colours_hex)) },
        supportingText = if (valid) null else ({ Text(stringResource(MR.string.profile_card_colours_hex_invalid)) }),
        isError = !valid,
        singleLine = true,
        enabled = enabled,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Done, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun ContrastWarning(text: String, under: String, message: StringResource, enabled: Boolean, onFix: (String) -> Unit) {
    val ratio = contrastRatio(text, under)
    if (ratio >= READABLE_CONTRAST) return
    Surface(color = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer, shape = MaterialTheme.shapes.large) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(Icons.Outlined.ErrorOutline, contentDescription = null)
                Spacer(Modifier.width(12.dp))
                Text(stringResource(message, ratioText(ratio), ratioText(READABLE_CONTRAST)), style = MaterialTheme.typography.bodyMedium)
            }
            TextButton(
                onClick = { nearestShade(text) { contrastRatio(it, under) >= READABLE_CONTRAST }?.let(onFix) },
                enabled = enabled,
                modifier = Modifier.align(Alignment.End),
            ) { Text(stringResource(MR.string.profile_card_colours_fix)) }
        }
    }
}
