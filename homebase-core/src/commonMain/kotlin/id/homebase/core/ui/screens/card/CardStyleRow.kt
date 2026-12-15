package id.homebase.core.ui.screens.card

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.material3.toShape
import androidx.compose.material3.MaterialShapes
import androidx.compose.material.icons.filled.Check
import androidx.compose.foundation.Canvas
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.indication
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material3.Icon
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import id.homebase.resources.MR
import id.homebase.resources.profile_card_colour_set
import id.homebase.resources.profile_card_style_custom
import id.homebase.resources.profile_card_style_espresso
import id.homebase.resources.profile_card_style_linen
import id.homebase.resources.profile_card_style_onyx
import id.homebase.resources.profile_card_style_frost
import id.homebase.resources.profile_card_style_ocean
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

private val SWATCH_SIZE = 52.dp
private val STYLE_RING = 2.dp
private val STYLE_RING_GAP = 3.dp
private val STYLE_LABEL_GAP = 4.dp
private val STYLE_SPACING = 8.dp
private val STYLE_ROW_INSET = 12.dp
private val STYLE_BADGE = 20.dp
private val STYLE_BADGE_ICON = 12.dp

/** The owner's own colours, then every colour set that reads on [design]; colours only, never the layout. */
@Composable
internal fun CardStyleRow(
    styles: List<ResolvedCardStyle>,
    overrides: CardOverrides,
    design: String,
    enabled: Boolean,
    onStyle: (ResolvedCardStyle) -> Unit,
    custom: ResolvedCardStyle?,
    onCustom: () -> Unit,
) {
    val matched = remember(styles, overrides) { styles.firstOrNull { it.matches(overrides) } }
    val customTile = custom ?: customTile(overrides, design)
    val ownColours = overrides.palette?.customColours() != null
    val selectedId = if (ownColours) null else matched?.id
    val customLabel = stringResource(styleLabel(customTile, design))
    val labels = styles.map { stringResource(styleLabel(it, design)) }
    val labelStyle = MaterialTheme.typography.labelMedium
    val widths = tileWidths(listOf(customLabel) + labels, labelStyle)
    ScrollableChoiceRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = STYLE_ROW_INSET,
        horizontalArrangement = Arrangement.spacedBy(STYLE_SPACING, Alignment.CenterHorizontally),
    ) {
        val colors = MaterialTheme.colorScheme
        StyleTile(customLabel, null, labelStyle, selected = ownColours, enabled, widths[0], onCustom, Role.Button) { modifier ->
            Column(modifier.background(colors.secondaryContainer), Arrangement.spacedBy(6.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
                Icon(Icons.Outlined.Palette, contentDescription = null, tint = colors.onSecondaryContainer)
                if (ownColours) Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    listOfNotNull(customTile.ground, customTile.ink, customTile.accent).forEach {
                        InkDot(Color(hexToArgb(it)), CUSTOM_DOT_SIZE, edge = colors.outline)
                    }
                }
            }
        }
        styles.forEachIndexed { i, style ->
            StyleTile(
                label = labels[i],
                description = stringResource(MR.string.profile_card_colour_set, labels[i]),
                labelStyle = labelStyle,
                selected = style.id == selectedId,
                enabled = enabled,
                width = widths[1 + i],
                onClick = { onStyle(style) },
            ) { ColourSetSwatch(style, design, it) }
        }
    }
}

// A tile widens to its own name so none is cut; the drawing stays one size so the row's height is known.
@Composable
private fun tileWidths(labels: List<String>, labelStyle: TextStyle): List<Dp> {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(labels, labelStyle, density) {
        labels.map { maxOf(SWATCH_SIZE + STYLE_RING_GAP * 2, with(density) { measurer.measure(it, labelStyle).size.width.toDp() }) }
    }
}

private val CUSTOM_DOT_SIZE = 8.dp

private val THEME_TILES = CARD_THEMES.map { theme ->
    val overrides = theme.overrides
    val tile = customTile(overrides, theme.design).copy(id = theme.id)
    val wallpaper = overrides.backdrop?.id?.let(::wallpaperOf)?.takeIf { overrides.background == CardBackgrounds.WALLPAPER }
    when {
        wallpaper != null -> tile.copy(ground = argbToHex(wallpaper.ground(overrides.backdrop?.dim).toArgb()), ink = argbToHex(wallpaper.ink.toArgb()))
        overrides.background == CardBackgrounds.GRADIENT -> tile.copy(ground = overrides.backdrop?.from ?: tile.ground)
        else -> tile
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun StyleTile(
    label: String,
    description: String?,
    labelStyle: TextStyle,
    selected: Boolean,
    enabled: Boolean,
    width: Dp,
    onClick: () -> Unit,
    role: Role = Role.RadioButton,
    thumbnail: @Composable BoxScope.(Modifier) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val ring by animateColorAsState(if (selected) colors.primary else Color.Transparent, motion.fastEffectsSpec())
    val badge by animateFloatAsState(if (selected) 1f else 0f, motion.fastSpatialSpec())
    val shape = MaterialTheme.shapes.large
    val interactions = remember { MutableInteractionSource() }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(width)
            .revealWhenSelected(selected)
            .selectable(selected, interactions, null, enabled, role, onClick)
            .handCursor(enabled)
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier),
    ) {
        // The ring sits outside the swatch with a gap, so it shows on any set's colours.
        Box(
            Modifier
                .border(STYLE_RING, ring, RoundedCornerShape(SWATCH_CORNER + STYLE_RING_GAP))
                .padding(STYLE_RING_GAP),
        ) {
            // The press and hover layer stays on the tile's shape, not the tile and its name.
            thumbnail(Modifier.size(SWATCH_SIZE).clip(shape).indication(interactions, LocalIndication.current).border(1.dp, colors.outlineVariant, shape))
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .graphicsLayer {
                        alpha = badge
                        scaleX = badge
                        scaleY = badge
                    }
                    .size(STYLE_BADGE)
                    .background(colors.primary, MaterialShapes.Cookie4Sided.toShape()),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Filled.Check, contentDescription = null, tint = colors.onPrimary, modifier = Modifier.size(STYLE_BADGE_ICON)) }
        }
        Text(
            text = label,
            style = labelStyle,
            color = if (selected) colors.primary else colors.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = STYLE_LABEL_GAP),
        )
    }
}

// MaterialTheme.shapes.large's corner, for the ring that follows it outside the gap.
private val SWATCH_CORNER = 16.dp

// Every colour of the set at a glance: the ground with an ink line, a button band with its text, and the accent.
@Composable
private fun ColourSetSwatch(style: ResolvedCardStyle, design: String, modifier: Modifier) {
    val ground = Color(hexToArgb(style.ground))
    val ink = Color(hexToArgb(style.ink))
    val surface = Color(hexToArgb(style.surface ?: style.ground))
    val surfaceInk = Color(hexToArgb(style.surfaceInk ?: style.ink))
    val accent = (style.accent ?: CardDesignSpecs.of(design)?.accent?.takeIf { it.isNotEmpty() })?.let { Color(hexToArgb(it)) }
    Canvas(modifier) {
        val unit = size.width / 12
        val stroke = unit * 0.9f
        drawRect(ground)
        // The accent leads on the left: the selected tick sits on the top end.
        accent?.let { drawCircle(it, unit * 1.3f, Offset(unit * 2.8f, unit * 3)) }
        drawLine(ink, Offset(unit * 5.2f, unit * 3), Offset(unit * 7.5f, unit * 3), stroke, StrokeCap.Round)
        drawRoundRect(surface, Offset(unit * 1.5f, unit * 6.5f), Size(unit * 9, unit * 3.5f), CornerRadius(unit * 1.75f))
        drawLine(surfaceInk, Offset(unit * 3.5f, unit * 8.25f), Offset(unit * 7f, unit * 8.25f), stroke, StrokeCap.Round)
    }
}

private fun styleLabel(style: ResolvedCardStyle, design: String): StringResource = when (style.id) {
    DEFAULT_STYLE_ID -> when (design) {
        CardDesign.POSTER -> MR.string.profile_card_style_espresso
        CardDesign.COLLAGE -> MR.string.profile_card_style_linen
        CardDesign.DOSSIER -> MR.string.profile_card_style_onyx
        CardDesign.LINKS -> MR.string.profile_card_style_frost
        else -> MR.string.profile_card_style_ocean
    }
    CUSTOM_STYLE_ID -> MR.string.profile_card_style_custom
    else -> schemeLabel(style.id)
}

@Composable
internal fun CardThemeThumbnail(theme: CardTheme, modifier: Modifier) {
    val tile = THEME_TILES[CARD_THEMES.indexOf(theme)]
    CardDesignThumbnail(
        design = theme.design,
        groundOverride = Color(hexToArgb(tile.ground)),
        inkOverride = Color(hexToArgb(tile.ink)),
        accentOverride = tile.accent?.let { Color(hexToArgb(it)) },
        portrait = tile.portrait,
        blocks = tile.blocks,
        socials = tile.socials,
        modifier = modifier,
    )
}
