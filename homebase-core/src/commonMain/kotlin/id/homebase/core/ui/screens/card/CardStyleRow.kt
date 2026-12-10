package id.homebase.core.ui.screens.card

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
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

private val STYLE_TILE = 80.dp
private val THEME_TILE = 96.dp
private val STYLE_BADGE_INSET = 4.dp
private val STYLE_BADGE_PADDING = 3.dp
private val STYLE_BADGE_ICON = 14.dp

/** The design's own colours, then its schemes, as small cards; the first tile opens the owner's own colours. */
@Composable
internal fun CardStyleRow(
    styles: List<ResolvedCardStyle>,
    overrides: CardOverrides,
    design: String,
    enabled: Boolean,
    onStyle: (ResolvedCardStyle) -> Unit,
    custom: ResolvedCardStyle? = null,
    onCustom: () -> Unit = {},
) {
    val matched = remember(styles, overrides) { styles.firstOrNull { it.matches(overrides) } }
    val tiles = listOf(custom ?: customTile(overrides, design)) + styles
    val selectedId = if (custom != null) CUSTOM_STYLE_ID else matched?.id
    TileGrid(tiles.size, STYLE_TILE) { i, modifier ->
        val style = tiles[i]
        OptionTile(
            label = stringResource(styleLabel(style, design)),
            selected = style.id == selectedId,
            enabled = enabled,
            onClick = { if (style.id == CUSTOM_STYLE_ID) onCustom() else onStyle(style) },
            modifier = modifier,
            aspectRatio = CARD_THUMB_ASPECT,
            role = if (style.id == CUSTOM_STYLE_ID) Role.Button else Role.RadioButton,
        ) { StyleThumbnail(style, design) }
    }
}

@Composable
internal fun CardThemeRow(
    design: String,
    overrides: CardOverrides,
    enabled: Boolean,
    designsEnabled: Boolean,
    hasPhoto: Boolean,
    onTheme: (CardTheme) -> Unit,
    onShuffle: () -> Unit,
) {
    val selected = remember(design, overrides) { CARD_THEMES.firstOrNull { overrides.isTheme(it, design) }?.id }
    val colors = MaterialTheme.colorScheme
    val labelStyle = MaterialTheme.typography.labelLarge
    TileGrid(CARD_THEMES.size + 1, THEME_TILE) { i, modifier ->
        if (i == 0) {
            OptionTile(stringResource(MR.string.profile_card_theme_shuffle), false, enabled, onShuffle, modifier, CARD_THUMB_ASPECT, role = Role.Button, labelStyle = labelStyle) {
                Box(Modifier.fillMaxSize().background(colors.secondaryContainer), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Shuffle, contentDescription = null, tint = colors.onSecondaryContainer, modifier = Modifier.size(32.dp))
                }
            }
        } else {
            val theme = CARD_THEMES[i - 1]
            OptionTile(
                label = stringResource(theme.label),
                selected = theme.id == selected,
                enabled = enabled && (designsEnabled || theme.design == design) && (hasPhoto || !theme.needsPhoto),
                onClick = { onTheme(theme) },
                modifier = modifier,
                aspectRatio = CARD_THUMB_ASPECT,
                // Each theme's name set in its own heading face, as the card sets the owner's name.
                labelStyle = labelStyle.copy(fontFamily = cardFontFamily(theme.overrides.type?.display) ?: labelStyle.fontFamily),
            ) { ThemePreview(theme) }
        }
    }
}

// A photo backdrop draws under its own dark palette (odin-js overrides.ts PHOTO_PALETTE); a gradient shows its first stop.
private fun CardTheme.tile(): ResolvedCardStyle {
    val photo = overrides.background == CardBackgrounds.PHOTO
    val colours = overrides.pickedColours(design)
    val gradient = overrides.backdrop?.from?.takeIf { overrides.background == CardBackgrounds.GRADIENT }
    return ResolvedCardStyle(
        id = id,
        ground = if (photo) "#141414" else gradient ?: colours.ground!!,
        ink = if (photo) "#FFFFFF" else colours.ink!!,
        accent = overrides.valueOf(CardOption.ACCENT),
        portrait = overrides.valueOf(CardOption.PORTRAIT_SHAPE),
        socials = overrides.valueOf(CardOption.SOCIALS_STYLE),
        blocks = overrides.valueOf(CardOption.BLOCK_STYLE),
    )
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
private fun BoxScope.StyleThumbnail(style: ResolvedCardStyle, design: String) {
    val colors = MaterialTheme.colorScheme
    CardDesignThumbnail(
        design = design,
        groundOverride = Color(hexToArgb(style.ground)),
        inkOverride = Color(hexToArgb(style.ink)),
        accentOverride = style.accent?.let { Color(hexToArgb(it)) },
        portrait = style.portrait,
        blocks = style.blocks,
        socials = style.socials,
        modifier = Modifier.fillMaxSize(),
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
