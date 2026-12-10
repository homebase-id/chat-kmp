@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package id.homebase.core.ui.screens.card

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.SmartButton
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import id.homebase.resources.MR
import id.homebase.resources.card_font_archivo_black
import id.homebase.resources.card_font_caveat
import id.homebase.resources.card_font_newsreader
import id.homebase.resources.card_font_space_mono
import id.homebase.resources.montserrat_alternates_light
import id.homebase.resources.montserrat_regular
import id.homebase.resources.profile_card_category_buttons
import id.homebase.resources.profile_card_category_fonts
import id.homebase.resources.profile_card_category_header
import id.homebase.resources.profile_card_option_colours
import id.homebase.resources.profile_card_tool_background
import id.homebase.resources.profile_card_tool_design
import id.homebase.resources.profile_card_tool_themes
import org.jetbrains.compose.resources.Font
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

internal val CATEGORY_RAIL_WIDTH = 96.dp
private val TILE_SPACING = 12.dp
private val TILE_RING = 2.dp
private val TILE_RING_GAP = 3.dp
private val TILE_CORNER = 14.dp
private val TILE_CORNER_SELECTED = 20.dp
private val TILE_BADGE = 22.dp
private const val DISABLED_TILE_ALPHA = 0.38f
private const val MAX_TILE_GROWTH = 1.6f

/** The editor's sections, in the order the rail and the tabs list them; the key names each one's test tag. */
internal enum class CardCategory(val key: String, val icon: ImageVector, val label: StringResource, val options: Set<CardOption>) {
    LAYOUT("design", Icons.Outlined.Dashboard, MR.string.profile_card_tool_design, setOf(CardOption.BLOCK_ORDER)),
    THEMES("themes", Icons.Outlined.AutoAwesome, MR.string.profile_card_tool_themes, emptySet()),
    COLOURS("colours", Icons.Outlined.Palette, MR.string.profile_card_option_colours, setOf(CardOption.COLOURS, CardOption.ACCENT)),
    HEADER(
        "header", Icons.Outlined.AccountCircle, MR.string.profile_card_category_header,
        setOf(CardOption.HEADER_LAYOUT, CardOption.HEADER_SOURCE, CardOption.PORTRAIT_SIZE, CardOption.PORTRAIT_SHAPE),
    ),
    BACKGROUND("background", Icons.Outlined.Wallpaper, MR.string.profile_card_tool_background, setOf(CardOption.BACKGROUND)),
    BUTTONS(
        "buttons", Icons.Outlined.SmartButton, MR.string.profile_card_category_buttons,
        setOf(CardOption.BLOCK_STYLE, CardOption.BUTTON_FILL, CardOption.BUTTON_CORNERS, CardOption.BUTTON_SHADOW, CardOption.SOCIALS_STYLE),
    ),
    FONTS("fonts", Icons.Outlined.TextFields, MR.string.profile_card_category_fonts, setOf(CardOption.DISPLAY_FONT, CardOption.TEXT_FONT)),
}

internal fun cardCategories(options: List<CardOption>, hasStyles: Boolean): List<CardCategory> = CardCategory.entries.filter { category ->
    when (category) {
        CardCategory.LAYOUT, CardCategory.THEMES -> true
        CardCategory.COLOURS -> hasStyles || category.options.any { it in options }
        else -> category.options.any { it in options }
    }
}

@Composable
internal fun CardCategoryRail(categories: List<CardCategory>, current: CardCategory, onPick: (CardCategory) -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.width(CATEGORY_RAIL_WIDTH).verticalScroll(rememberScrollState()).padding(vertical = 4.dp).selectableGroup(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val colors = MaterialTheme.colorScheme
        categories.forEach { category ->
            val label = stringResource(category.label)
            NavigationRailItem(
                selected = category == current,
                onClick = { onPick(category) },
                icon = { Icon(category.icon, contentDescription = null) },
                label = { CategoryLabel(label) },
                colors = NavigationRailItemDefaults.colors(
                    selectedIconColor = colors.onSecondaryContainer,
                    selectedTextColor = colors.onSurface,
                    indicatorColor = colors.secondaryContainer,
                    unselectedIconColor = colors.onSurfaceVariant,
                    unselectedTextColor = colors.onSurfaceVariant,
                ),
                modifier = Modifier.width(CATEGORY_RAIL_WIDTH).handCursor().testTag(categoryTag(category)),
            )
        }
    }
}

@Composable
internal fun CardCategoryTabs(categories: List<CardCategory>, current: CardCategory, onPick: (CardCategory) -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    PrimaryScrollableTabRow(
        selectedTabIndex = categories.indexOf(current).coerceAtLeast(0),
        edgePadding = 8.dp,
        containerColor = Color.Transparent,
        contentColor = colors.onSurface,
        divider = { HorizontalDivider(color = colors.outlineVariant) },
        modifier = modifier,
    ) {
        categories.forEach { category ->
            Tab(
                selected = category == current,
                onClick = { onPick(category) },
                text = { CategoryLabel(stringResource(category.label)) },
                icon = { Icon(category.icon, contentDescription = null) },
                selectedContentColor = colors.primary,
                unselectedContentColor = colors.onSurfaceVariant,
                modifier = Modifier.handCursor().testTag(categoryTag(category)),
            )
        }
    }
}

private fun categoryTag(category: CardCategory) = "card_category_${category.key}"

@Composable
private fun CategoryLabel(text: String) {
    Text(text = text, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
}

/** A titled group of controls in the pane. */
@Composable
internal fun PaneSection(title: String?, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (title != null) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmallEmphasized,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() },
            )
        }
        content()
    }
}

/** Equal tiles, as many to a row as fit at [minTileWidth]; a short last row keeps the tiles' width. Large text widens them, so no name is cut. */
@Composable
internal fun TileGrid(count: Int, minTileWidth: Dp, modifier: Modifier = Modifier, spacing: Dp = TILE_SPACING, tile: @Composable (index: Int, Modifier) -> Unit) {
    val floor = minTileWidth * LocalDensity.current.fontScale.coerceIn(1f, MAX_TILE_GROWTH)
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val columns = ((maxWidth + spacing) / (floor + spacing)).toInt().coerceAtLeast(1)
        val width = (maxWidth - spacing * (columns - 1)) / columns
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(spacing)) {
            for (row in 0 until (count + columns - 1) / columns) {
                Row(horizontalArrangement = Arrangement.spacedBy(spacing)) {
                    for (index in row * columns until minOf(count, (row + 1) * columns)) tile(index, Modifier.width(width))
                }
            }
        }
    }
}

/** A picture of the choice over its name, ringed and badged when picked. */
@Composable
internal fun OptionTile(
    label: String?,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    aspectRatio: Float = 1f,
    description: String? = null,
    role: Role = Role.RadioButton,
    labelStyle: TextStyle = MaterialTheme.typography.labelMedium,
    preview: @Composable BoxScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val corner by animateDpAsState(if (selected) TILE_CORNER_SELECTED else TILE_CORNER, motion.fastSpatialSpec())
    val ring by animateColorAsState(if (selected) colors.primary else Color.Transparent, motion.fastEffectsSpec())
    val badge by animateFloatAsState(if (selected) 1f else 0f, motion.fastSpatialSpec())
    val shape = RoundedCornerShape(corner)
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier
            .graphicsLayer { alpha = if (enabled) 1f else DISABLED_TILE_ALPHA }
            .selectable(selected, interactions, LocalIndication.current, enabled, role, onClick)
            .handCursor(enabled)
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .border(TILE_RING, ring, RoundedCornerShape(corner + TILE_RING_GAP))
                .padding(TILE_RING_GAP)
                .aspectRatio(aspectRatio)
                .clip(shape)
                .border(1.dp, colors.outlineVariant, shape)
                .focusRing(focused, shape, colors.secondary),
        ) {
            preview()
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .graphicsLayer {
                        alpha = badge
                        scaleX = badge
                        scaleY = badge
                    }
                    .padding(6.dp)
                    .size(TILE_BADGE)
                    .background(colors.primary, MaterialShapes.Cookie4Sided.toShape()),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.Check, contentDescription = null, tint = colors.onPrimary, modifier = Modifier.size(13.dp))
            }
        }
        if (label != null) {
            Text(
                text = label,
                style = labelStyle,
                color = if (selected) colors.primary else colors.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** The card's own faces (Latin subsets of the web card's fonts); null for one the app doesn't bundle. */
@Composable
internal fun cardFontFamily(font: String?): FontFamily? {
    val face = when (font) {
        "montserrat" -> MR.font.montserrat_regular
        "montserrat-alt" -> MR.font.montserrat_alternates_light
        "newsreader" -> MR.font.card_font_newsreader
        "caveat" -> MR.font.card_font_caveat
        "archivo-black" -> MR.font.card_font_archivo_black
        "space-mono" -> MR.font.card_font_space_mono
        else -> return null
    }
    val loaded = Font(face)
    return remember(loaded) { FontFamily(loaded) }
}

/** A theme as a small card: its ground, photo, name and three buttons in the theme's own fill, corners and shadow. */
@Composable
internal fun BoxScope.ThemePreview(theme: CardTheme) {
    val overrides = theme.overrides
    val colours = overrides.pickedColours(theme.design)
    val ground = Color(hexToArgb(colours.ground!!))
    val ink = Color(hexToArgb(colours.ink!!))
    val surface = Color(hexToArgb(colours.surface!!))
    val surfaceInk = Color(hexToArgb(colours.surfaceInk!!))
    val accent = Color(cardAccentArgb(theme.design, overrides))
    val backdrop = overrides.backdrop
    val wallpaper = wallpaperOf(backdrop?.id)?.takeIf { overrides.background == CardBackgrounds.WALLPAPER }
    if (wallpaper != null) {
        Image(painterResource(wallpaper.thumbnail), contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        Box(Modifier.fillMaxSize().background(wallpaper.veil.copy(alpha = PHOTO_DIM.getValue(wallpaper.shownDim(backdrop?.dim)))))
    }
    val shownInk = wallpaper?.ink ?: ink
    val drawGround: DrawScope.() -> Unit = {
        when {
            wallpaper != null -> Unit
            overrides.background == CardBackgrounds.GRADIENT && backdrop?.from != null && backdrop.to != null ->
                drawGradient(Color(hexToArgb(backdrop.from)), Color(hexToArgb(backdrop.to)), backdrop.direction ?: CardBackgrounds.DEFAULT_DIRECTION)
            else -> {
                drawRect(ground)
                val pattern = overrides.background
                if (CardBackgrounds.isPattern(pattern)) backgroundPattern(pattern!!, ink.copy(alpha = PATTERN_PREVIEW_ALPHA[backdrop?.strength] ?: 0.22f))
            }
        }
    }
    if (theme.design != CardDesign.LINKS) {
        CardDesignThumbnail(
            design = theme.design,
            groundOverride = ground,
            inkOverride = ink,
            accentOverride = overrides.palette?.accent?.let { Color(hexToArgb(it)) },
            portrait = overrides.valueOf(CardOption.PORTRAIT_SHAPE),
            blocks = overrides.valueOf(CardOption.BLOCK_STYLE),
            socials = overrides.valueOf(CardOption.SOCIALS_STYLE),
            drawGround = drawGround,
            modifier = Modifier.fillMaxSize(),
        )
        return
    }
    val buttons = overrides.buttons
    Canvas(Modifier.fillMaxSize()) {
        drawGround()
        val w = size.width
        val h = size.height
        drawCircle(accent, radius = w * 0.13f, center = Offset(w / 2, h * 0.17f))
        drawCircle(shownInk.copy(alpha = 0.9f), radius = w * 0.13f, center = Offset(w / 2, h * 0.17f), style = Stroke(w * 0.015f))
        drawRoundRect(shownInk, Offset(w * 0.26f, h * 0.30f), Size(w * 0.48f, h * 0.034f), CornerRadius(h * 0.017f))
        drawRoundRect(shownInk.copy(alpha = 0.6f), Offset(w * 0.33f, h * 0.36f), Size(w * 0.34f, h * 0.022f), CornerRadius(h * 0.011f))
        listOf(0.44f, 0.56f, 0.68f).forEach { y ->
            drawCardButton(Rect(Offset(w * 0.1f, h * y), Size(w * 0.8f, h * 0.088f)), buttons?.fill, buttons?.corners, buttons?.shadow, surface, surfaceInk, shownInk)
        }
        listOf(0.38f, 0.5f, 0.62f).forEach { x -> drawCircle(shownInk.copy(alpha = 0.75f), radius = w * 0.028f, center = Offset(w * x, h * 0.86f)) }
    }
}

/** One of the card's buttons, as the web draws [fill], [corners] and [shadow], with a line of its label in it. */
internal fun DrawScope.drawCardButton(
    rect: Rect,
    fill: String?,
    corners: String?,
    shadow: String?,
    surface: Color,
    surfaceInk: Color,
    ink: Color,
) {
    val radius = CornerRadius(
        rect.height * when (corners) {
            "square" -> 0f
            "slight" -> 0.15f
            "pill" -> 0.5f
            else -> 0.3f
        },
    )
    val shadowColour = Color.Black
    when (shadow) {
        "hard" -> drawRoundRect(ink, rect.topLeft + Offset(rect.height * 0.12f, rect.height * 0.14f), rect.size, radius)
        "soft", "strong" -> {
            val steps = if (shadow == "strong") 4 else 2
            repeat(steps) { i ->
                val spread = (i + 1) * rect.height * 0.05f
                drawRoundRect(
                    shadowColour.copy(alpha = 0.28f / steps),
                    rect.topLeft + Offset(-spread / 2, spread),
                    Size(rect.width + spread, rect.height + spread / 2),
                    CornerRadius(radius.x + spread),
                )
            }
        }
    }
    val text = when (fill) {
        "outline" -> {
            val width = rect.height * 0.07f
            drawRoundRect(surface, rect.topLeft + Offset(width / 2, width / 2), Size(rect.width - width, rect.height - width), radius, style = Stroke(width))
            surface
        }
        "glass" -> {
            drawRoundRect(Color.White.copy(alpha = 0.22f), rect.topLeft, rect.size, radius)
            drawRoundRect(Color.White.copy(alpha = 0.5f), rect.topLeft, rect.size, radius, style = Stroke(rect.height * 0.05f))
            ink
        }
        else -> {
            drawRoundRect(surface, rect.topLeft, rect.size, radius)
            surfaceInk
        }
    }
    val line = rect.height * 0.16f
    drawRoundRect(text, Offset(rect.center.x - rect.width * 0.22f, rect.center.y - line / 2), Size(rect.width * 0.44f, line), CornerRadius(line / 2))
}
