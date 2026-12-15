package id.homebase.core.ui.screens.card

import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.Role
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
    modifier: Modifier = Modifier,
) {
    val matched = remember(styles, overrides) { styles.firstOrNull { it.matches(overrides) } }
    val customTile = custom ?: customTile(overrides, design)
    val ownColours = overrides.palette?.customColours() != null
    val selectedId = if (ownColours) null else matched?.id
    val selectedIndex = if (ownColours) 0 else styles.indexOfFirst { it.id == selectedId }.let { if (it < 0) -1 else it + 1 }
    val colors = MaterialTheme.colorScheme
    CardTileStrip(count = 1 + styles.size, selectedIndex = selectedIndex, modifier = modifier) { index, labelHeight, tileModifier ->
        val style = styles.getOrNull(index - 1)
        if (style == null) {
            DesignTile(
                label = stringResource(styleLabel(customTile, design)),
                selected = ownColours,
                enabled = enabled,
                dimmed = false,
                labelHeight = labelHeight,
                onClick = onCustom,
                modifier = tileModifier,
                role = Role.Button,
            ) {
                Column(it.background(colors.secondaryContainer), Arrangement.spacedBy(6.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
                    Icon(Icons.Outlined.Palette, contentDescription = null, tint = colors.onSecondaryContainer)
                    if (ownColours) Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        listOfNotNull(customTile.ground, customTile.ink, customTile.accent).forEach {
                            InkDot(Color(hexToArgb(it)), CUSTOM_DOT_SIZE, edge = colors.outline)
                        }
                    }
                }
            }
        } else {
            val label = stringResource(styleLabel(style, design))
            DesignTile(
                label = label,
                description = stringResource(MR.string.profile_card_colour_set, label),
                selected = style.id == selectedId,
                enabled = enabled,
                dimmed = false,
                labelHeight = labelHeight,
                onClick = { onStyle(style) },
                modifier = tileModifier,
            ) { ColourSetSwatch(style, design, it) }
        }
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
        // Drawn on a square at the tile's middle, so a tall tile keeps the same drawing.
        translate(top = (size.height - size.width) / 2) {
            // The accent leads on the left: the selected tick sits on the top end.
            accent?.let { drawCircle(it, unit * 1.3f, Offset(unit * 2.8f, unit * 3)) }
            drawLine(ink, Offset(unit * 5.2f, unit * 3), Offset(unit * 7.5f, unit * 3), stroke, StrokeCap.Round)
            drawRoundRect(surface, Offset(unit * 1.5f, unit * 6.5f), Size(unit * 9, unit * 3.5f), CornerRadius(unit * 1.75f))
            drawLine(surfaceInk, Offset(unit * 3.5f, unit * 8.25f), Offset(unit * 7f, unit * 8.25f), stroke, StrokeCap.Round)
        }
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
