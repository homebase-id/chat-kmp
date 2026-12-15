package id.homebase.core.ui.screens.card

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Shuffle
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
import id.homebase.resources.profile_card_colours_custom_edit
import id.homebase.resources.profile_card_style_custom
import id.homebase.resources.profile_card_theme_shuffle
import id.homebase.resources.profile_card_style_espresso
import id.homebase.resources.profile_card_style_linen
import id.homebase.resources.profile_card_style_onyx
import id.homebase.resources.profile_card_style_frost
import id.homebase.resources.profile_card_style_ocean
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

private val STYLE_THUMB_WIDTH = 54.dp
private val STYLE_THUMB_HEIGHT = STYLE_THUMB_WIDTH / CARD_THUMB_ASPECT
private val STYLE_CORNER = 8.dp
private val STYLE_CORNER_SELECTED = 14.dp
private val STYLE_RING = 2.dp
private val STYLE_RING_GAP = 3.dp
private val STYLE_LABEL_GAP = 4.dp
private val STYLE_SPACING = 8.dp
private val STYLE_ROW_INSET = 12.dp
private val STYLE_BADGE_INSET = 4.dp
private val STYLE_BADGE_PADDING = 3.dp
private val STYLE_BADGE_ICON = 14.dp

/** Shuffle, the themes, the design's presets, then the owner's own colours; centred when every tile fits, otherwise a scrolling row. */
@Composable
internal fun CardStyleRow(
    styles: List<ResolvedCardStyle>,
    overrides: CardOverrides,
    design: String,
    enabled: Boolean,
    designsEnabled: Boolean,
    onStyle: (ResolvedCardStyle) -> Unit,
    onTheme: (CardTheme) -> Unit,
    onShuffle: () -> Unit,
    custom: ResolvedCardStyle?,
    onCustom: () -> Unit,
) {
    val theme = remember(design, overrides) { CARD_THEMES.firstOrNull { overrides.isTheme(it, design) }?.id }
    val matched = remember(styles, overrides) { styles.firstOrNull { it.matches(overrides) } }
    val customTile = custom ?: customTile(overrides, design)
    // A theme sets the colours too, so only its tile is marked while it is in use.
    val ownColours = theme == null && overrides.palette?.customColours() != null
    val selectedId = if (theme != null || ownColours) null else matched?.id
    val shuffle = stringResource(MR.string.profile_card_theme_shuffle)
    val themeLabels = CARD_THEMES.map { stringResource(it.label) }
    val customLabel = stringResource(styleLabel(customTile, design))
    val labels = styles.map { stringResource(styleLabel(it, design)) }
    val labelStyle = MaterialTheme.typography.labelMedium
    val widths = tileWidths(listOf(shuffle, customLabel) + themeLabels + labels, labelStyle)
    ScrollableChoiceRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = STYLE_ROW_INSET,
        horizontalArrangement = Arrangement.spacedBy(STYLE_SPACING, Alignment.CenterHorizontally),
    ) {
        val colors = MaterialTheme.colorScheme
        StyleTile(shuffle, labelStyle, selected = false, enabled, widths[0], onShuffle, Role.Button) { modifier ->
            Box(modifier.background(colors.secondaryContainer), contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.Shuffle, contentDescription = null, tint = colors.onSecondaryContainer)
            }
        }
        StyleTile(customLabel, labelStyle, selected = ownColours, enabled, widths[1], onCustom, Role.Button) { modifier ->
            Column(modifier.background(colors.secondaryContainer), Arrangement.spacedBy(6.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
                Icon(Icons.Outlined.Palette, contentDescription = null, tint = colors.onSecondaryContainer)
                if (ownColours) Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    listOfNotNull(customTile.ground, customTile.ink, customTile.accent).forEach {
                        InkDot(Color(hexToArgb(it)), CUSTOM_DOT_SIZE, edge = colors.outline)
                    }
                }
            }
        }
        CARD_THEMES.forEachIndexed { i, it ->
            StyleTile(
                label = themeLabels[i],
                labelStyle = labelStyle,
                selected = it.id == theme,
                enabled = enabled && (designsEnabled || it.design == design),
                width = widths[i + 2],
                onClick = { onTheme(it) },
            ) { modifier -> StyleThumbnail(THEME_TILES[i], it.design, modifier) }
        }
        styles.forEachIndexed { i, style ->
            StyleTile(
                label = labels[i],
                labelStyle = labelStyle,
                selected = style.id == selectedId,
                enabled = enabled,
                width = widths[CARD_THEMES.size + 2 + i],
                onClick = { onStyle(style) },
            ) { StyleThumbnail(style, design, it) }
        }
    }
}

// A tile widens to its own name so none is cut; the drawing stays one size so the row's height is known.
@Composable
private fun tileWidths(labels: List<String>, labelStyle: TextStyle): List<Dp> {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(labels, labelStyle, density) {
        labels.map { maxOf(STYLE_THUMB_WIDTH + STYLE_RING_GAP * 2, with(density) { measurer.measure(it, labelStyle).size.width.toDp() }) }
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
    labelStyle: TextStyle,
    selected: Boolean,
    enabled: Boolean,
    width: Dp,
    onClick: () -> Unit,
    role: Role = Role.RadioButton,
    thumbnail: @Composable BoxScope.(Modifier) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val spatial = MaterialTheme.motionScheme.fastSpatialSpec<Dp>()
    val corner by animateDpAsState(if (selected) STYLE_CORNER_SELECTED else STYLE_CORNER, spatial)
    val ring by animateColorAsState(if (selected) colors.primary else Color.Transparent, MaterialTheme.motionScheme.fastEffectsSpec())
    val shape = RoundedCornerShape(corner)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(width)
            .revealWhenSelected(selected)
            .selectable(selected = selected, enabled = enabled, role = role, onClick = onClick)
            .handCursor(enabled),
    ) {
        Box(
            Modifier
                .border(STYLE_RING, ring, RoundedCornerShape(corner + STYLE_RING_GAP))
                .padding(STYLE_RING_GAP),
        ) {
            thumbnail(Modifier.size(STYLE_THUMB_WIDTH, STYLE_THUMB_HEIGHT).clip(shape).border(1.dp, colors.outlineVariant, shape))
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

// With no accent of its own the tile draws the design's preset accent, as the card does.
@Composable
private fun BoxScope.StyleThumbnail(style: ResolvedCardStyle, design: String, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    CardDesignThumbnail(
        design = design,
        groundOverride = Color(hexToArgb(style.ground)),
        inkOverride = Color(hexToArgb(style.ink)),
        accentOverride = style.accent?.let { Color(hexToArgb(it)) },
        portrait = style.portrait,
        blocks = style.blocks,
        socials = style.socials,
        modifier = modifier,
    )
    if (style.id == CUSTOM_STYLE_ID) {
        Icon(
            imageVector = Icons.Outlined.Palette,
            contentDescription = stringResource(MR.string.profile_card_colours_custom_edit),
            tint = colors.onPrimaryContainer,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(STYLE_BADGE_INSET)
                .background(colors.primaryContainer, CircleShape)
                .padding(STYLE_BADGE_PADDING)
                .size(STYLE_BADGE_ICON),
        )
    }
}
