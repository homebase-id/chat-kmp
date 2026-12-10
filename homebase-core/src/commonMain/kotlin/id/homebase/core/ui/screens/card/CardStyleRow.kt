@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package id.homebase.core.ui.screens.card

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Shuffle
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.background
import id.homebase.resources.MR
import id.homebase.resources.profile_card_colours_custom_edit
import id.homebase.resources.profile_card_style_espresso
import id.homebase.resources.profile_card_style_frost
import id.homebase.resources.profile_card_style_linen
import id.homebase.resources.profile_card_style_ocean
import id.homebase.resources.profile_card_style_onyx
import id.homebase.resources.profile_card_theme_edited
import id.homebase.resources.profile_card_theme_shuffle
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

private val PALETTE_TILE = 64.dp
private val THEME_TILE = 96.dp
private const val PALETTE_ASPECT = 1.2f
private val THEMES_BY_LAYOUT = CARD_THEMES.groupBy { it.design }

@Composable
internal fun CardStyleRow(styles: List<ResolvedCardStyle>, overrides: CardOverrides, design: String, enabled: Boolean, onStyle: (ResolvedCardStyle) -> Unit) {
    val selectedId = remember(styles, overrides) { styles.firstOrNull { it.matches(overrides) }?.id }
    val presetAccent = CardDesignSpecs.of(design)?.accent?.takeIf { it.isNotEmpty() }
    TileGrid(styles.size, PALETTE_TILE) { i, modifier ->
        val style = styles[i]
        val ground = Color(hexToArgb(style.ground))
        val ink = Color(hexToArgb(style.ink))
        val accent = (style.accent ?: presetAccent)?.let { Color(hexToArgb(it)) }
        OptionTile(stringResource(styleLabel(style, design)), style.id == selectedId, enabled, { onStyle(style) }, modifier, PALETTE_ASPECT) {
            Canvas(Modifier.fillMaxSize()) {
                drawRect(ground)
                val radius = size.minDimension * 0.2f
                val y = size.height / 2
                val inkAt = Offset(size.width / 2 - if (accent == null) 0f else radius * 0.7f, y)
                drawCircle(ink, radius, inkAt)
                if (accent != null) {
                    val accentAt = Offset(size.width / 2 + radius * 0.7f, y)
                    drawCircle(accent, radius, accentAt)
                    drawCircle(ground, radius, accentAt, style = Stroke(radius * 0.18f))
                }
            }
        }
    }
}

@Composable
internal fun PickYourOwnColours(colours: CardPalette, picked: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = MaterialTheme.shapes.large,
        color = if (picked) colors.secondaryContainer else colors.surfaceContainerHighest,
        contentColor = if (picked) colors.onSecondaryContainer else colors.onSurface,
        border = if (picked) BorderStroke(2.dp, colors.primary) else null,
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).handCursor(enabled).semantics { selected = picked },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Icon(Icons.Outlined.Palette, contentDescription = null)
            Text(stringResource(MR.string.profile_card_colours_custom_edit), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
            Row(horizontalArrangement = Arrangement.spacedBy((-6).dp)) {
                listOf(colours.ground, colours.ink, colours.surface, colours.surfaceInk).forEach { hex ->
                    InkDot(Color(hexToArgb(hex!!)), 20.dp, edge = colors.outline)
                }
            }
        }
    }
}

@Composable
internal fun CardThemeRow(
    design: String,
    enabled: Boolean,
    designsEnabled: Boolean,
    hasPhoto: Boolean,
    selected: String?,
    startTheme: String?,
    onTheme: (CardTheme) -> Unit,
    onShuffle: () -> Unit,
) {
    val edited = startTheme.takeIf { selected == null }
    val labelStyle = MaterialTheme.typography.labelLarge
    val editedNote = stringResource(MR.string.profile_card_theme_edited)
    FilledTonalButton(onClick = onShuffle, enabled = enabled, shapes = ButtonDefaults.shapes(), modifier = Modifier.handCursor(enabled)) {
        Icon(Icons.Outlined.Shuffle, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
        Spacer(Modifier.size(ButtonDefaults.IconSpacing))
        Text(stringResource(MR.string.profile_card_theme_shuffle))
    }
    // Under the layout each one uses, so it's plain that picking a theme can change the layout.
    for ((layout, themes) in THEMES_BY_LAYOUT) {
        PaneSection(stringResource(designLabel(layout))) {
            TileGrid(themes.size, THEME_TILE) { i, modifier ->
                val theme = themes[i]
                OptionTile(
                    label = stringResource(theme.label),
                    selected = theme.id == selected,
                    enabled = enabled && (designsEnabled || theme.design == design) && (hasPhoto || !theme.needsPhoto),
                    onClick = { onTheme(theme) },
                    modifier = modifier,
                    aspectRatio = CARD_THUMB_ASPECT,
                    // Each theme's name set in its own heading face, as the card sets the owner's name.
                    labelStyle = labelStyle.copy(fontFamily = cardFontFamily(theme.overrides.type?.display) ?: labelStyle.fontFamily),
                ) {
                    ThemePreview(theme)
                    if (theme.id == edited) EditedNote(editedNote)
                }
            }
        }
    }
}

@Composable
private fun BoxScope.EditedNote(text: String) {
    val colors = MaterialTheme.colorScheme
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = colors.onSecondaryContainer,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .align(Alignment.TopStart)
            .padding(6.dp)
            .background(colors.secondaryContainer, CircleShape)
            .padding(horizontal = 8.dp, vertical = 2.dp),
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
    else -> schemeLabel(style.id)
}
