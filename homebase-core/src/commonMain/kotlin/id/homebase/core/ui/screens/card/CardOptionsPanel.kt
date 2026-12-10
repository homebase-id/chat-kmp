@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalUuidApi::class)

package id.homebase.core.ui.screens.card

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DragIndicator
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalToggleButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph
import id.homebase.core.image.HomebaseImage
import id.homebase.core.image.HomebaseImageData
import id.homebase.core.widget.MorphShape
import id.homebase.core.widget.connectedButtonShapes
import id.homebase.resources.MR
import id.homebase.resources.profile_card_block_chat
import id.homebase.resources.profile_card_block_links
import id.homebase.resources.profile_card_block_moments
import id.homebase.resources.profile_card_button_corners
import id.homebase.resources.profile_card_button_corners_pill
import id.homebase.resources.profile_card_button_corners_rounded
import id.homebase.resources.profile_card_button_corners_slight
import id.homebase.resources.profile_card_button_corners_square
import id.homebase.resources.profile_card_button_fill
import id.homebase.resources.profile_card_button_fill_glass
import id.homebase.resources.profile_card_button_fill_outline
import id.homebase.resources.profile_card_button_fill_solid
import id.homebase.resources.profile_card_button_shadow
import id.homebase.resources.profile_card_button_shadow_hard
import id.homebase.resources.profile_card_button_shadow_none
import id.homebase.resources.profile_card_button_shadow_soft
import id.homebase.resources.profile_card_button_shadow_strong
import id.homebase.resources.profile_card_colours_blue
import id.homebase.resources.profile_card_colours_blueprint
import id.homebase.resources.profile_card_colours_blush
import id.homebase.resources.profile_card_colours_butter
import id.homebase.resources.profile_card_colours_charcoal
import id.homebase.resources.profile_card_colours_cobalt
import id.homebase.resources.profile_card_colours_forest
import id.homebase.resources.profile_card_colours_graphite
import id.homebase.resources.profile_card_colours_ink
import id.homebase.resources.profile_card_colours_kraft
import id.homebase.resources.profile_card_colours_lavender
import id.homebase.resources.profile_card_colours_lemon
import id.homebase.resources.profile_card_colours_lilac
import id.homebase.resources.profile_card_colours_midnight
import id.homebase.resources.profile_card_colours_mint
import id.homebase.resources.profile_card_colours_mist
import id.homebase.resources.profile_card_colours_mono
import id.homebase.resources.profile_card_colours_moss
import id.homebase.resources.profile_card_colours_navy
import id.homebase.resources.profile_card_colours_night
import id.homebase.resources.profile_card_colours_oxblood
import id.homebase.resources.profile_card_colours_paper
import id.homebase.resources.profile_card_colours_peach
import id.homebase.resources.profile_card_colours_pine
import id.homebase.resources.profile_card_colours_plum
import id.homebase.resources.profile_card_colours_purple
import id.homebase.resources.profile_card_colours_rose
import id.homebase.resources.profile_card_colours_rust
import id.homebase.resources.profile_card_colours_sage
import id.homebase.resources.profile_card_colours_sand
import id.homebase.resources.profile_card_colours_sky
import id.homebase.resources.profile_card_colours_slate
import id.homebase.resources.profile_card_colours_terracotta
import id.homebase.resources.profile_card_colours_wine
import id.homebase.resources.profile_card_font_archivo_black
import id.homebase.resources.profile_card_font_caveat
import id.homebase.resources.profile_card_font_montserrat
import id.homebase.resources.profile_card_font_montserrat_alt
import id.homebase.resources.profile_card_font_newsreader
import id.homebase.resources.profile_card_font_sample
import id.homebase.resources.profile_card_font_space_mono
import id.homebase.resources.profile_card_gradient_across
import id.homebase.resources.profile_card_gradient_diagonal
import id.homebase.resources.profile_card_gradient_down
import id.homebase.resources.profile_card_gradient_glow
import id.homebase.resources.profile_card_gradient_swatch
import id.homebase.resources.profile_card_gradient_unreadable
import id.homebase.resources.profile_card_header_banner
import id.homebase.resources.profile_card_header_classic
import id.homebase.resources.profile_card_header_hero
import id.homebase.resources.profile_card_header_source_cover
import id.homebase.resources.profile_card_header_source_photo
import id.homebase.resources.profile_card_option_accent
import id.homebase.resources.profile_card_option_accent_swatch
import id.homebase.resources.profile_card_option_background
import id.homebase.resources.profile_card_background_pattern
import id.homebase.resources.profile_card_option_block_order
import id.homebase.resources.profile_card_option_block_style
import id.homebase.resources.profile_card_option_colours
import id.homebase.resources.profile_card_option_display_font
import id.homebase.resources.profile_card_option_drag
import id.homebase.resources.profile_card_option_header_layout
import id.homebase.resources.profile_card_option_header_source
import id.homebase.resources.profile_card_option_move_down
import id.homebase.resources.profile_card_option_move_up
import id.homebase.resources.profile_card_option_portrait_shape
import id.homebase.resources.profile_card_option_portrait_size
import id.homebase.resources.profile_card_option_presets
import id.homebase.resources.profile_card_option_socials_style
import id.homebase.resources.profile_card_option_text_font
import id.homebase.resources.profile_card_pattern_bold
import id.homebase.resources.profile_card_pattern_medium
import id.homebase.resources.profile_card_pattern_subtle
import id.homebase.resources.profile_card_photo_dim_light
import id.homebase.resources.profile_card_photo_dim_medium
import id.homebase.resources.profile_card_photo_dim_sample
import id.homebase.resources.profile_card_photo_dim_strong
import id.homebase.resources.profile_card_photo_source_header
import id.homebase.resources.profile_card_photo_source_photo
import id.homebase.resources.profile_card_presentation_bare
import id.homebase.resources.profile_card_presentation_boxed
import id.homebase.resources.profile_card_presentation_button
import id.homebase.resources.profile_card_presentation_label
import id.homebase.resources.profile_card_presentation_row
import id.homebase.resources.profile_card_shape_circle
import id.homebase.resources.profile_card_shape_ellipse
import id.homebase.resources.profile_card_shape_rounded
import id.homebase.resources.profile_card_shape_square
import id.homebase.resources.profile_card_size_large
import id.homebase.resources.profile_card_size_medium
import id.homebase.resources.profile_card_size_small
import id.homebase.resources.profile_card_socials_bar
import id.homebase.resources.profile_card_socials_glyphs
import id.homebase.resources.profile_card_socials_handles
import id.homebase.resources.profile_card_socials_wordmark
import kotlin.uuid.ExperimentalUuidApi
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import sh.calvin.reorderable.ReorderableRow

private val CHIP_HEIGHT = 40.dp
// Past this text scale, chips stop growing.
private const val LARGE_TEXT_SCALE = 1.3f
private val SWATCH_SIZE = 40.dp
private val SWATCH_TARGET = 52.dp
private val INK_DOT_SIZE = 14.dp
private val ACCENT_DOT_SIZE = 24.dp
private val FADE_LENGTH = 24.dp
private const val REVEAL_MARGIN = 0.6f
private val BLOCK_TILE_SPACING = 6.dp
private val BLOCK_TILE_CORNER = 12.dp
private val PANE_INSET = 20.dp
private val PANE_SECTION_GAP = 28.dp
// Floors, not sizes: a wider pane fits more tiles to a row rather than bigger ones.
private val CARD_TILE = 96.dp
private val BACKGROUND_TILE = 72.dp
private val SAMPLE_TILE = 96.dp
private val GLYPH_TILE = 64.dp
private val FONT_TILE = 80.dp
private val SMALL_TILE = 56.dp
// The style row's own id for "any pattern"; never sent.
private const val PATTERN_STYLE = "pattern"
private const val SAMPLE_ASPECT = 1.45f

@Composable
internal fun CardOptionsPanel(
    design: String,
    overrides: CardOverrides,
    enabled: Boolean,
    onOption: (CardOption, String?) -> Unit,
    onBlockOrder: (List<String>) -> Unit,
    hasLinks: Boolean,
    styles: List<ResolvedCardStyle>,
    custom: ResolvedCardStyle?,
    onStyle: (ResolvedCardStyle) -> Unit,
    onCustomColours: (CardPalette) -> Unit,
    onSelect: (String) -> Unit,
    designsEnabled: Boolean,
    onTheme: (CardTheme) -> Unit,
    onShuffle: () -> Unit,
    hasPhoto: Boolean,
    wide: Boolean,
    category: String?,
    onCategory: (String) -> Unit,
    modifier: Modifier = Modifier,
    images: Map<String, HomebaseImageData> = emptyMap(),
    onBackdrop: (String, CardBackdrop) -> Unit = { _, _ -> },
    coverAvailable: Boolean = false,
    startTheme: String? = null,
) {
    val spec = CardDesignSpecs.of(design)
    val orderable = spec?.reorderable(hasLinks).orEmpty()
    val options = CardOption.entries.filter { spec != null && it in spec.options && (it != CardOption.BLOCK_ORDER || orderable.size > 1) }
    val categories = remember(options, styles.isEmpty()) { cardCategories(options, styles.isNotEmpty()) }
    val current = categories.firstOrNull { it.key == category } ?: categories.first()
    var pickingColours by rememberSaveable(design) { mutableStateOf(false) }
    // Beside the card, a dialog would cover the card being coloured.
    val pickInPanel = wide
    if (pickingColours && !pickInPanel) CardColourSheet(design, overrides, enabled, onCustomColours, onDismiss = { pickingColours = false })
    val pick = { category: CardCategory ->
        onCategory(category.key)
        pickingColours = false
    }
    val motion = MaterialTheme.motionScheme
    val body: @Composable (Modifier) -> Unit = { bodyModifier ->
        if (pickingColours && pickInPanel && current == CardCategory.COLOURS) {
            @OptIn(ExperimentalComposeUiApi::class) @Suppress("DEPRECATION") BackHandler { pickingColours = false }
            CardColourPicker(
                design, overrides, enabled, onCustomColours,
                bodyModifier.verticalScroll(rememberScrollState()).padding(PANE_INSET),
                onDone = { pickingColours = false },
            )
        } else {
            AnimatedContent(
                targetState = current,
                transitionSpec = {
                    (fadeIn(motion.defaultEffectsSpec()) + scaleIn(motion.defaultSpatialSpec(), initialScale = 0.98f))
                        .togetherWith(fadeOut(motion.fastEffectsSpec()))
                },
                contentAlignment = Alignment.TopStart,
                modifier = bodyModifier,
            ) { shown ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(PANE_INSET)
                        .then(if (wide) Modifier else Modifier.navigationBarsPadding()),
                    verticalArrangement = Arrangement.spacedBy(PANE_SECTION_GAP),
                ) {
                    if (wide) {
                        Text(
                            text = stringResource(shown.label),
                            style = MaterialTheme.typography.headlineSmallEmphasized,
                            modifier = Modifier.semantics { heading() },
                        )
                    }
                    when (shown) {
                        CardCategory.THEME -> CardThemeRow(design, overrides, enabled, designsEnabled, hasPhoto, startTheme, onTheme, onShuffle)
                        CardCategory.LAYOUT -> {
                            PaneSection(null) { DesignGrid(design, enabled = designsEnabled && enabled, onSelect = onSelect) }
                            OptionSections(shown, options, design, overrides, enabled, orderable, coverAvailable, onOption, onBlockOrder)
                        }
                        CardCategory.COLOURS -> {
                            if (styles.isNotEmpty()) {
                                PaneSection(stringResource(MR.string.profile_card_option_presets)) {
                                    CardStyleRow(styles, overrides, design, enabled, onStyle)
                                    PickYourOwnColours(overrides.pickedColours(design), picked = custom != null, enabled) { pickingColours = true }
                                }
                            }
                            if (CardOption.ACCENT in options) {
                                PaneSection(stringResource(MR.string.profile_card_option_accent)) {
                                    SwatchRow(design, overrides, enabled) { onOption(CardOption.ACCENT, it) }
                                }
                            }
                        }
                        CardCategory.BACKGROUND -> BackgroundSections(design, overrides, enabled, images, { onOption(CardOption.BACKGROUND, it) }, onBackdrop)
                        else -> OptionSections(shown, options, design, overrides, enabled, orderable, coverAvailable, onOption, onBlockOrder)
                    }
                }
            }
        }
    }
    if (wide) {
        Row(modifier = modifier) {
            CardCategoryRail(categories, current, pick, Modifier.fillMaxHeight())
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = MaterialTheme.shapes.extraLargeIncreased,
                modifier = Modifier.weight(1f).fillMaxHeight(),
            ) { body(Modifier.fillMaxSize()) }
        }
    } else {
        Column(modifier = modifier) {
            CardCategoryTabs(categories, current, pick, Modifier.fillMaxWidth())
            body(Modifier.weight(1f).fillMaxWidth())
        }
    }
}

@Composable
private fun OptionSections(
    category: CardCategory,
    options: List<CardOption>,
    design: String,
    overrides: CardOverrides,
    enabled: Boolean,
    orderable: List<String>,
    coverAvailable: Boolean,
    onOption: (CardOption, String?) -> Unit,
    onBlockOrder: (List<String>) -> Unit,
) {
    for (option in category.options) {
        if (option in options && overrides.showsRow(design, option, coverAvailable)) {
            PaneSection(stringResource(sectionLabel(option))) {
                OptionControl(option, design, overrides, enabled, orderable, onOption, onBlockOrder)
            }
        }
    }
}

@Composable
private fun DesignGrid(selected: String, enabled: Boolean, onSelect: (String) -> Unit) {
    val designs = CardDesign.all
    TileGrid(designs.size, CARD_TILE) { index, modifier ->
        val design = designs[index]
        OptionTile(
            label = stringResource(designLabel(design)),
            selected = design == selected,
            enabled = enabled,
            onClick = { onSelect(design) },
            modifier = modifier,
            aspectRatio = CARD_THUMB_ASPECT,
        ) { CardDesignThumbnail(design = design, modifier = Modifier.fillMaxSize()) }
    }
}

@Composable
private fun OptionControl(
    option: CardOption,
    design: String,
    overrides: CardOverrides,
    enabled: Boolean,
    orderable: List<String>,
    onOption: (CardOption, String?) -> Unit,
    onBlockOrder: (List<String>) -> Unit,
) {
    val preset = CardDesignSpecs.of(design)?.defaults?.get(option)
    val chipHeight = CHIP_HEIGHT * LocalDensity.current.fontScale.coerceIn(1f, LARGE_TEXT_SCALE)
    val selected = CardDesignSpecs.selectedValue(design, option, overrides.valueOf(option))
    val pickPreset = { value: String? -> onOption(option, value.takeIf { it != preset }) }
    val colours = overrides.pickedColours(design)
    val ground = Color(hexToArgb(colours.ground!!))
    val ink = Color(hexToArgb(colours.ink!!))
    val accent = Color(cardAccentArgb(design, overrides))
    when (option) {
        CardOption.COLOURS, CardOption.BACKGROUND, CardOption.ACCENT -> Unit
        CardOption.BLOCK_ORDER -> BlockOrderRow(overrides.blockOrder().filter { it in orderable }, enabled, chipHeight) {
            onBlockOrder(overrides.withShownBlockOrder(orderable, it).blockOrder())
        }
        CardOption.PORTRAIT_SHAPE -> GlyphTiles(CardDesignSpecs.presetFirst(design, option, CardDesignSpecs.PORTRAIT_SHAPES), selected, enabled, { shapeLabel(it) }, pickPreset) { shape, color ->
            val pad = size.minDimension * 0.24f
            inset(pad) { drawPortraitShape(shape, color) }
        }
        CardOption.PORTRAIT_SIZE -> {
            val shape = CardDesignSpecs.selectedValue(design, CardOption.PORTRAIT_SHAPE, overrides.valueOf(CardOption.PORTRAIT_SHAPE)).orEmpty()
            GlyphTiles(CardDesignSpecs.PORTRAIT_SIZES, selected, enabled, { sizeLabel(it) }, pickPreset) { size, color ->
                val scale = when (size) {
                    "small" -> 0.3f
                    "large" -> 0.62f
                    else -> 0.45f
                }
                inset(this.size.minDimension * (1 - scale) / 2) { drawPortraitShape(shape, color) }
            }
        }
        CardOption.HEADER_LAYOUT -> GlyphTiles(CardHeaders.LAYOUTS, selected, enabled, { headerLayoutLabel(it) }, pickPreset, aspectRatio = 0.8f) { layout, color ->
            inset(size.width * 0.2f, size.height * 0.14f) { drawHeaderLayout(layout, color) }
        }
        CardOption.HEADER_SOURCE -> SegmentedChoices(
            values = CardHeaders.SOURCES,
            selected = selected,
            enabled = enabled,
            chipHeight = chipHeight,
            onSelect = pickPreset,
        ) { source -> SegmentLabel(stringResource(headerSourceLabel(source.orEmpty()))) }
        CardOption.BLOCK_STYLE -> {
            val values = CardDesignSpecs.presetFirst(design, option, CardDesignSpecs.PRESENTATIONS)
            TileGrid(values.size, SAMPLE_TILE) { index, modifier ->
                val style = values[index]
                OptionTile(stringResource(presentationLabel(style)), style == selected, enabled, { pickPreset(style) }, modifier, SAMPLE_ASPECT) {
                    Canvas(Modifier.fillMaxSize()) {
                        drawRect(ground)
                        blockRow(style, 0.14f, 0.24f, 0.72f, 0.2f, ink, accent)
                        blockRow(style, 0.14f, 0.56f, 0.72f, 0.2f, ink, accent)
                    }
                }
            }
        }
        CardOption.BUTTON_FILL, CardOption.BUTTON_CORNERS, CardOption.BUTTON_SHADOW -> {
            val values = when (option) {
                CardOption.BUTTON_FILL -> CardDesignSpecs.BUTTON_FILLS
                CardOption.BUTTON_CORNERS -> CardDesignSpecs.BUTTON_CORNERS
                else -> CardDesignSpecs.BUTTON_SHADOWS
            }
            val current = overrides.valueOf(option)
            val surface = Color(hexToArgb(colours.surface!!))
            val surfaceInk = Color(hexToArgb(colours.surfaceInk!!))
            val fill = overrides.valueOf(CardOption.BUTTON_FILL)
            val corners = overrides.valueOf(CardOption.BUTTON_CORNERS)
            val shadow = overrides.valueOf(CardOption.BUTTON_SHADOW)
            TileGrid(values.size, SAMPLE_TILE) { index, modifier ->
                val value = values[index]
                OptionTile(
                    label = stringResource(buttonLabel(option, value)),
                    selected = value == current,
                    enabled = enabled,
                    // Picking the chosen look again hands it back to the style's own.
                    onClick = { onOption(option, value.takeUnless { it == current }) },
                    modifier = modifier,
                    aspectRatio = SAMPLE_ASPECT,
                ) {
                    Canvas(Modifier.fillMaxSize()) {
                        drawRect(ground)
                        drawCardButton(
                            Rect(Offset(size.width * 0.14f, size.height * 0.32f), Size(size.width * 0.72f, size.height * 0.34f)),
                            fill = if (option == CardOption.BUTTON_FILL) value else fill,
                            corners = if (option == CardOption.BUTTON_CORNERS) value else corners,
                            shadow = if (option == CardOption.BUTTON_SHADOW) value else shadow,
                            surface = surface,
                            surfaceInk = surfaceInk,
                            ink = ink,
                        )
                    }
                }
            }
        }
        CardOption.SOCIALS_STYLE -> SegmentedChoices(
            values = CardDesignSpecs.presetFirst(design, option, CardDesignSpecs.SOCIALS_STYLES),
            selected = selected,
            enabled = enabled,
            chipHeight = chipHeight,
            onSelect = pickPreset,
        ) { style -> SegmentLabel(stringResource(socialsLabel(style.orEmpty()))) }
        CardOption.DISPLAY_FONT, CardOption.TEXT_FONT -> {
            val values = CardDesignSpecs.presetFirst(design, option, CardDesignSpecs.FONTS)
            val sample = stringResource(MR.string.profile_card_font_sample)
            TileGrid(values.size, FONT_TILE) { index, modifier ->
                val font = values[index]
                val family = cardFontFamily(font)
                val picked = font == selected
                OptionTile(stringResource(fontLabel(font)), picked, enabled, { pickPreset(font) }, modifier, aspectRatio = 1.15f) {
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
                        Text(
                            text = sample,
                            style = MaterialTheme.typography.headlineMedium.copy(fontFamily = family),
                            color = if (picked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.clearAndSetSemantics {},
                        )
                    }
                }
            }
        }
    }
}

// Shapes and layouts as drawings on a plain plate, the picked one in the primary colour.
@Composable
private fun GlyphTiles(
    values: List<String>,
    selected: String?,
    enabled: Boolean,
    label: (String) -> StringResource,
    onSelect: (String) -> Unit,
    aspectRatio: Float = 1f,
    glyph: DrawScope.(String, Color) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    TileGrid(values.size, GLYPH_TILE) { index, modifier ->
        val value = values[index]
        val picked = value == selected
        val ink = if (picked) colors.primary else colors.onSurfaceVariant
        OptionTile(stringResource(label(value)), picked, enabled, { onSelect(value) }, modifier, aspectRatio) {
            Canvas(Modifier.fillMaxSize().background(colors.surfaceContainerHighest)) { glyph(value, ink) }
        }
    }
}

private fun DrawScope.drawHeaderLayout(layout: String, color: Color) {
    val w = size.width
    val h = size.height
    val corner = CornerRadius(w * 0.12f)
    val photo = color.copy(alpha = 0.45f)
    when (layout) {
        CardHeaders.CLASSIC -> drawCircle(color, radius = w * 0.2f, center = Offset(w / 2, h * 0.24f))
        CardHeaders.HERO -> drawRoundRect(photo, size = Size(w, h * 0.58f), cornerRadius = corner)
        CardHeaders.BANNER -> {
            drawRoundRect(photo, size = Size(w, h * 0.3f), cornerRadius = corner)
            drawCircle(color, radius = w * 0.2f, center = Offset(w / 2, h * 0.32f))
        }
    }
    val text = color.copy(alpha = 0.8f)
    val line = h * 0.06f
    drawRoundRect(text, Offset(w * 0.15f, h * 0.68f), Size(w * 0.7f, line), CornerRadius(line / 2))
    drawRoundRect(text, Offset(w * 0.25f, h * 0.82f), Size(w * 0.5f, line), CornerRadius(line / 2))
    drawRoundRect(color, size = size, cornerRadius = corner, style = Stroke(1.5.dp.toPx()))
}

// Quiet at rest and a tonal pill when picked, so the picked tool never outweighs the step's own action.
@Composable
internal fun quietToggleColors() = FilledTonalToggleButtonDefaults.colors(
    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    checkedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
    checkedContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
)

/** Pick-one chips as one M3 connected group; when they don't fit the row scrolls. */
@Composable
private fun SegmentedChoices(
    values: List<String?>,
    selected: String?,
    enabled: Boolean,
    chipHeight: Dp,
    onSelect: (String?) -> Unit,
    content: @Composable RowScope.(String?) -> Unit,
) {
    val spacing = ButtonGroupDefaults.ConnectedSpaceBetween
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        // A group that fits shares the row out evenly, so it reads as one control rather than loose buttons.
        val even = (maxWidth - spacing * (values.size - 1)) / values.size
        ScrollableChoiceRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(spacing),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            values.forEachIndexed { index, value ->
                ToggleButton(
                    checked = value == selected,
                    onCheckedChange = { onSelect(value) },
                    enabled = enabled,
                    shapes = connectedButtonShapes(index, values.size),
                    colors = ToggleButtonDefaults.colors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    modifier = Modifier.widthIn(min = even).height(chipHeight),
                ) { content(value) }
            }
        }
    }
}

@Composable
private fun SegmentLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        textAlign = TextAlign.Center,
        maxLines = 1,
        softWrap = false,
    )
}

@Composable
internal fun InkDot(ink: Color, size: Dp = INK_DOT_SIZE, edge: Color = Color.Transparent) {
    Box(Modifier.size(size).background(ink, CircleShape).border(1.dp, edge, CircleShape))
}

@Composable
private fun BackgroundSections(
    design: String,
    overrides: CardOverrides,
    enabled: Boolean,
    images: Map<String, HomebaseImageData>,
    onSelect: (String?) -> Unit,
    onBackdrop: (String, CardBackdrop) -> Unit,
) {
    val colours = overrides.pickedColours(design)
    val ground = Color(hexToArgb(colours.ground!!))
    val ink = Color(hexToArgb(colours.ink!!))
    val selected = CardDesignSpecs.selectedValue(design, CardOption.BACKGROUND, overrides.background)
    val preset = CardBackgrounds.presetFor(design)
    val accent = (overrides.palette?.accent ?: CardDesignSpecs.of(design)?.accent?.takeIf { it.isNotEmpty() })?.let { Color(hexToArgb(it)) }
    val gradients = remember(ink, accent) { gradientsReadableWith(ink, accent) }
    val saved = overrides.backdrop ?: CardBackdrop()
    val gradient = saved.takeIf { it.from != null && it.to != null }
        ?: gradients.firstOrNull()?.let { (from, to) -> CardBackdrop(from = from, to = to, direction = CardBackgrounds.DEFAULT_DIRECTION) }
    // A saved photo stays shown, with its own source, even when that image is missing: the card draws it bare too.
    val photo = (images.keys.firstOrNull() ?: CardBackgrounds.PHOTO.takeIf { selected == CardBackgrounds.PHOTO })?.let { first ->
        CardBackdrop(source = saved.source ?: first, dim = saved.dim ?: CardBackgrounds.DEFAULT_DIM)
    }
    val backdrops = mapOf(CardBackgrounds.GRADIENT to gradient, CardBackgrounds.PHOTO to photo)
    val variants = CardBackgrounds.variantsFor(design)
    val patterns = variants.filter { CardBackgrounds.isPattern(it) }
    val style = when {
        CardBackgrounds.isPattern(selected) -> PATTERN_STYLE
        selected in CardBackgrounds.BACKDROPS -> selected!!
        else -> CardBackgrounds.NONE
    }
    val wallpaper = wallpaperOf(saved.id).takeIf { style == CardBackgrounds.WALLPAPER }
    val styles = listOf(CardBackgrounds.NONE, PATTERN_STYLE, CardBackgrounds.GRADIENT, CardBackgrounds.PHOTO, CardBackgrounds.WALLPAPER).filter {
        when (it) {
            PATTERN_STYLE -> patterns.isNotEmpty()
            CardBackgrounds.PHOTO -> it in variants && photo != null
            CardBackgrounds.NONE -> true
            else -> it in variants
        }
    }
    val pickPattern = { id: String -> onSelect(id.takeIf { it != preset }) }
    PaneSection(stringResource(MR.string.profile_card_option_background)) {
        TileGrid(styles.size, SAMPLE_TILE) { index, modifier ->
            val id = styles[index]
            val pattern = selected.takeIf { style == PATTERN_STYLE } ?: patterns.firstOrNull()
            val shownWallpaper = wallpaper ?: CARD_WALLPAPERS.first()
            val wallpaperBackdrop = CardBackdrop(dim = shownWallpaper.shownDim(saved.dim.takeIf { wallpaper != null }), id = shownWallpaper.id)
            OptionTile(
                label = stringResource(if (id == PATTERN_STYLE) MR.string.profile_card_background_pattern else backgroundLabel(id)),
                selected = style == id,
                enabled = enabled && (id != CardBackgrounds.GRADIENT || gradient != null),
                onClick = {
                    if (style != id) when (id) {
                        CardBackgrounds.NONE -> pickPattern(id)
                        PATTERN_STYLE -> pickPattern(pattern!!)
                        CardBackgrounds.WALLPAPER -> onBackdrop(id, wallpaperBackdrop)
                        else -> onBackdrop(id, backdrops.getValue(id)!!)
                    }
                },
                modifier = modifier,
                aspectRatio = SAMPLE_ASPECT,
            ) {
                when (id) {
                    CardBackgrounds.NONE -> Box(Modifier.fillMaxSize().background(ground))
                    PATTERN_STYLE -> PatternPreview(pattern!!, ground, ink, saved.strength.takeIf { style == PATTERN_STYLE })
                    CardBackgrounds.WALLPAPER -> BackdropPreview(id, wallpaperBackdrop, emptyMap())
                    else -> backdrops[id]?.let { BackdropPreview(id, it, images) } ?: Box(Modifier.fillMaxSize().background(ground))
                }
            }
        }
        if (CardBackgrounds.GRADIENT in styles && gradient == null) {
            Text(
                text = stringResource(MR.string.profile_card_gradient_unreadable),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    val chosen = backdrops[style]
    when {
        style == PATTERN_STYLE -> PaneSection(null) {
            TileGrid(patterns.size, BACKGROUND_TILE) { index, modifier ->
                val id = patterns[index]
                val picked = selected == id
                OptionTile(stringResource(backgroundLabel(id)), picked, enabled, { pickPattern(id) }, modifier, aspectRatio = 0.8f) {
                    PatternPreview(id, ground, ink, strength = saved.strength.takeIf { picked })
                }
            }
            if (selected != preset) {
                val strength = saved.strength ?: CardBackgrounds.DEFAULT_STRENGTH
                TileGrid(CardBackgrounds.STRENGTHS.size, BACKGROUND_TILE) { index, modifier ->
                    val option = CardBackgrounds.STRENGTHS[index]
                    OptionTile(stringResource(strengthLabel(option)), option == strength, enabled, {
                        onBackdrop(selected!!, CardBackdrop(strength = option.takeIf { it != CardBackgrounds.DEFAULT_STRENGTH }))
                    }, modifier, aspectRatio = 0.8f) { PatternPreview(selected!!, ground, ink, option) }
                }
            }
        }
        style == CardBackgrounds.GRADIENT && chosen != null -> PaneSection(null) {
            GradientChoices(chosen, gradients, enabled) { onBackdrop(style, it) }
        }
        style == CardBackgrounds.PHOTO && chosen != null -> PaneSection(null) {
            PhotoChoices(chosen, images, enabled) { onBackdrop(style, it) }
        }
        style == CardBackgrounds.WALLPAPER -> PaneSection(null) {
            TileGrid(CARD_WALLPAPERS.size, CARD_TILE) { index, modifier ->
                val option = CARD_WALLPAPERS[index]
                val backdrop = CardBackdrop(dim = option.shownDim(saved.dim.takeIf { wallpaper != null }), id = option.id)
                OptionTile(stringResource(option.label), option == wallpaper, enabled, {
                    if (option != wallpaper) onBackdrop(CardBackgrounds.WALLPAPER, backdrop)
                }, modifier, aspectRatio = CARD_THUMB_ASPECT) { BackdropPreview(CardBackgrounds.WALLPAPER, backdrop, emptyMap()) }
            }
            if (wallpaper != null) {
                DimChoices(CardBackgrounds.WALLPAPER, saved, wallpaper.readableDims, wallpaper.shownDim(saved.dim), wallpaper.veil, wallpaper.ink, emptyMap(), enabled) {
                    onBackdrop(CardBackgrounds.WALLPAPER, it)
                }
            }
        }
    }
}

@Composable
private fun PatternPreview(id: String, ground: Color, ink: Color, strength: String?) {
    Canvas(Modifier.fillMaxSize()) {
        if (id == CardBackgrounds.NONE) {
            drawRect(ground)
            drawLine(ink.copy(alpha = 0.5f), Offset(size.width * 0.2f, size.height * 0.8f), Offset(size.width * 0.8f, size.height * 0.2f), strokeWidth = 2.dp.toPx())
        } else {
            drawPatternPreview(id, ground, ink, strength)
        }
    }
}

@Composable
internal fun BackdropPreview(kind: String, backdrop: CardBackdrop, images: Map<String, HomebaseImageData>) {
    val image = backdrop.source?.let { images[it] }
    val wallpaper = wallpaperOf(backdrop.id)
    if (kind == CardBackgrounds.WALLPAPER && wallpaper != null) {
        Image(painterResource(wallpaper.thumbnail), contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        Box(Modifier.fillMaxSize().background(wallpaper.veil.copy(alpha = PHOTO_DIM.getValue(wallpaper.shownDim(backdrop.dim)))))
    } else if (kind == CardBackgrounds.PHOTO && image != null) {
        HomebaseImage(imageData = image, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = PHOTO_DIM[backdrop.dim] ?: 0f)))
    } else if (backdrop.from != null && backdrop.to != null) {
        val from = Color(hexToArgb(backdrop.from))
        val to = Color(hexToArgb(backdrop.to))
        Canvas(Modifier.fillMaxSize()) { drawGradient(from, to, backdrop.direction ?: CardBackgrounds.DEFAULT_DIRECTION) }
    } else {
        Box(Modifier.fillMaxSize().background(Color.Black))
    }
}

@Composable
private fun GradientChoices(current: CardBackdrop, gradients: List<Pair<String, String>>, enabled: Boolean, onPick: (CardBackdrop) -> Unit) {
    val direction = current.direction ?: CardBackgrounds.DEFAULT_DIRECTION
    val pairs = (listOf(current.from!! to current.to!!) + gradients).distinctBy { (f, t) -> f.uppercase() to t.uppercase() }
    val directions = CardBackgrounds.DIRECTIONS
    TileGrid(directions.size, BACKGROUND_TILE) { index, modifier ->
        val option = directions[index]
        OptionTile(stringResource(directionLabel(option)), option == direction, enabled, { onPick(current.copy(direction = option)) }, modifier, aspectRatio = 0.8f) {
            BackdropPreview(CardBackgrounds.GRADIENT, current.copy(direction = option), emptyMap())
        }
    }
    TileGrid(pairs.size, SMALL_TILE) { index, modifier ->
        val (from, to) = pairs[index]
        OptionTile(
            label = null,
            selected = from.equals(current.from, ignoreCase = true) && to.equals(current.to, ignoreCase = true),
            enabled = enabled,
            onClick = { onPick(current.copy(from = from, to = to)) },
            modifier = modifier,
            description = stringResource(MR.string.profile_card_gradient_swatch, from, to),
        ) { BackdropPreview(CardBackgrounds.GRADIENT, CardBackdrop(from = from, to = to, direction = direction), emptyMap()) }
    }
}

@Composable
private fun PhotoChoices(current: CardBackdrop, images: Map<String, HomebaseImageData>, enabled: Boolean, onPick: (CardBackdrop) -> Unit) {
    if (images.size > 1) {
        val sources = images.keys.toList()
        TileGrid(sources.size, BACKGROUND_TILE) { index, modifier ->
            val source = sources[index]
            OptionTile(
                label = stringResource(if (source == CardBackgrounds.HEADER) MR.string.profile_card_photo_source_header else MR.string.profile_card_photo_source_photo),
                selected = source == current.source,
                enabled = enabled,
                onClick = { onPick(current.copy(source = source)) },
                modifier = modifier,
                aspectRatio = 0.8f,
            ) { BackdropPreview(CardBackgrounds.PHOTO, current.copy(source = source), images) }
        }
    }
    DimChoices(CardBackgrounds.PHOTO, current, CardBackgrounds.DIMS, current.dim, Color.Black, Color.White, images, enabled, onPick)
}

@Composable
private fun DimChoices(
    kind: String,
    current: CardBackdrop,
    dims: List<String>,
    selected: String?,
    veil: Color,
    ink: Color,
    images: Map<String, HomebaseImageData>,
    enabled: Boolean,
    onPick: (CardBackdrop) -> Unit,
) = TileGrid(dims.size, BACKGROUND_TILE) { index, modifier ->
    val dim = dims[index]
    OptionTile(stringResource(dimLabel(dim)), dim == selected, enabled, { onPick(current.copy(dim = dim)) }, modifier, aspectRatio = 1.2f) {
        Box(Modifier.fillMaxSize().background(veil), contentAlignment = Alignment.Center) {
            BackdropPreview(kind, current.copy(dim = dim), images)
            Text(stringResource(MR.string.profile_card_photo_dim_sample), color = ink, style = MaterialTheme.typography.titleMedium)
        }
    }
}

private fun directionLabel(direction: String): StringResource = when (direction) {
    "diagonal" -> MR.string.profile_card_gradient_diagonal
    "across" -> MR.string.profile_card_gradient_across
    "glow" -> MR.string.profile_card_gradient_glow
    else -> MR.string.profile_card_gradient_down
}

private fun strengthLabel(strength: String): StringResource = when (strength) {
    "medium" -> MR.string.profile_card_pattern_medium
    "bold" -> MR.string.profile_card_pattern_bold
    else -> MR.string.profile_card_pattern_subtle
}

private fun dimLabel(dim: String): StringResource = when (dim) {
    "light" -> MR.string.profile_card_photo_dim_light
    "strong" -> MR.string.profile_card_photo_dim_strong
    else -> MR.string.profile_card_photo_dim_medium
}

// Accents are curated per ground and vanish on the app's own surface, so each is shown on the scheme it is meant for.
@Composable
private fun SwatchRow(design: String, overrides: CardOverrides, enabled: Boolean, onSelect: (String?) -> Unit) {
    val colours = overrides.pickedColours(design)
    val selected = overrides.valueOf(CardOption.ACCENT)
    val ground = Color(hexToArgb(colours.ground!!))
    val ink = Color(hexToArgb(colours.ink!!))
    val custom = overrides.palette?.customColours() != null
    val accents = remember(design, overrides.valueOf(CardOption.COLOURS), colours.ground, custom) {
        val curated = CardDesignSpecs.accentsFor(design, overrides.valueOf(CardOption.COLOURS))
        // Curated for a scheme's ground, so on the owner's own one each is offered at a shade that reads.
        if (!custom) curated
        else curated.map { accent -> nearestShade(accent) { contrastRatio(it, colours.ground) >= ACCENT_CONTRAST } ?: accent }.distinctBy { it.uppercase() }
    }
    val preset = CardDesignSpecs.of(design)?.accent?.takeIf { it.isNotEmpty() }
    val saved = selected?.takeIf { s -> accents.none { it.equals(s, ignoreCase = true) } && !s.equals(preset, ignoreCase = true) }
    val values = listOfNotNull(preset) + listOfNotNull(saved) + accents.filterNot { it.equals(preset, ignoreCase = true) }
    TileGrid(values.size, SWATCH_TARGET, spacing = 4.dp) { index, modifier ->
        val hex = values[index]
        val isPreset = hex.equals(preset, ignoreCase = true)
        Box(modifier, contentAlignment = Alignment.Center) {
            Swatch(
                fill = ground,
                selected = if (isPreset) selected == null || selected.equals(hex, ignoreCase = true) else selected.equals(hex, ignoreCase = true),
                enabled = enabled,
                description = stringResource(MR.string.profile_card_option_accent_swatch, hex),
                onClick = { onSelect(if (isPreset) null else hex) },
                reveal = false,
                // The ground's ink rings the dot, so a saved accent close to the ground stays visible.
            ) { InkDot(Color(hexToArgb(hex)), ACCENT_DOT_SIZE, edge = ink.copy(alpha = 0.45f)) }
        }
    }
}

@Composable
internal fun Swatch(
    fill: Color,
    selected: Boolean,
    enabled: Boolean,
    description: String,
    onClick: () -> Unit,
    // In a vertically scrolling pane, revealing would scroll the whole pane to the swatch.
    reveal: Boolean = true,
    content: @Composable () -> Unit = {},
) {
    val motion = MaterialTheme.motionScheme
    val morph = remember { Morph(MaterialShapes.Circle, MaterialShapes.Cookie9Sided) }
    val progress by animateFloatAsState(if (selected) 1f else 0f, motion.fastSpatialSpec())
    val ring = MaterialTheme.colorScheme.primary
    val outline = MaterialTheme.colorScheme.outline
    val shape = MorphShape(morph, progress)
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    Box(
        modifier = Modifier
            .size(SWATCH_TARGET)
            .then(if (reveal) Modifier.revealWhenSelected(selected) else Modifier)
            .selectable(selected, interactions, LocalIndication.current, enabled, Role.RadioButton, onClick)
            .handCursor(enabled)
            .focusRing(focused, CircleShape, MaterialTheme.colorScheme.secondary, outset = 1.dp)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(SWATCH_SIZE + 8.dp)
                .border(2.5.dp, ring.copy(alpha = progress), shape)
                .padding(4.dp)
                .clip(shape)
                .background(fill)
                .border(1.dp, outline.copy(alpha = 0.5f * (1f - progress)), shape),
            contentAlignment = Alignment.Center,
        ) { content() }
    }
}

private fun DrawScope.drawPortraitShape(shape: String, color: Color) {
    when (shape) {
        "square" -> drawRect(color)
        "rounded" -> drawRoundRect(color, cornerRadius = CornerRadius(size.minDimension * 0.18f))
        "ellipse" -> drawOval(color, topLeft = Offset(size.width * 0.18f, 0f), size = Size(size.width * 0.64f, size.height))
        else -> drawCircle(color)
    }
}

// The card's sections as tiles in the order they appear, dragged along the row; move up/down stay as accessibility actions.
// Tiles keep their full label at a fixed size; when they don't fit, the row scrolls instead of shrinking them.
@Composable
private fun BlockOrderRow(order: List<String>, enabled: Boolean, tileHeight: Dp, onChange: (List<String>) -> Unit) {
    val scroll = rememberScrollState()
    Box(modifier = Modifier.fillMaxWidth()) {
        // The list must be a new immutable instance per change: ReorderableRow keys its offsets on the instance.
        ReorderableRow(
            list = order,
            onSettle = { from, to -> if (from != to) onChange(order.toMutableList().apply { add(to, removeAt(from)) }) },
            modifier = Modifier.fillMaxWidth().fadingEdges(scroll).wheelScrollsRow(scroll).horizontalScroll(scroll),
            horizontalArrangement = Arrangement.spacedBy(BLOCK_TILE_SPACING),
        ) { index, kind, dragging ->
            key(kind) {
                ReorderableItem {
                    val name = stringResource(blockLabel(kind))
                    val moveUp = stringResource(MR.string.profile_card_option_move_up, name)
                    val moveDown = stringResource(MR.string.profile_card_option_move_down, name)
                    val drag = stringResource(MR.string.profile_card_option_drag, name)
                    val first = index == 0
                    val last = index == order.lastIndex
                    val colors = MaterialTheme.colorScheme
                    val motion = MaterialTheme.motionScheme
                    val elevation by animateDpAsState(if (dragging) 6.dp else 1.dp, motion.fastSpatialSpec())
                    val lift by animateFloatAsState(if (dragging) 1.06f else 1f, motion.fastSpatialSpec())
                    val corner by animateDpAsState(if (dragging) tileHeight / 2 else BLOCK_TILE_CORNER, motion.fastSpatialSpec())
                    Surface(
                        shape = RoundedCornerShape(corner),
                        color = if (dragging) colors.secondaryContainer else colors.surfaceContainerHighest,
                        contentColor = if (dragging) colors.onSecondaryContainer else colors.onSurface,
                        shadowElevation = elevation,
                        modifier = Modifier
                            .height(tileHeight)
                            .graphicsLayer {
                                scaleX = lift
                                scaleY = lift
                            }
                            .draggableHandle(enabled = enabled)
                            .clearAndSetSemantics {
                                contentDescription = "$name, $drag"
                                customActions = buildList {
                                    if (enabled && !first) {
                                        add(CustomAccessibilityAction(moveUp) { onChange(order.swap(index, index - 1)); true })
                                    }
                                    if (enabled && !last) {
                                        add(CustomAccessibilityAction(moveDown) { onChange(order.swap(index, index + 1)); true })
                                    }
                                }
                            },
                    ) {
                        BlockTile(name = name)
                    }
                }
            }
        }
    }
}

@Composable
private fun BlockTile(name: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
        modifier = Modifier.padding(start = 8.dp, end = 14.dp),
    ) {
        Icon(
            Icons.Outlined.DragIndicator,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
        Text(text = name, style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false)
    }
}

// Scrolls a picked item into view with some of its neighbours, both on first show and when picked.
@Composable
private fun Modifier.revealWhenSelected(selected: Boolean): Modifier {
    val requester = remember { BringIntoViewRequester() }
    var width by remember { mutableIntStateOf(0) }
    LaunchedEffect(selected, width) {
        if (selected && width > 0) requester.bringIntoView(Rect(-width * REVEAL_MARGIN, 0f, width * (1 + REVEAL_MARGIN), 1f))
    }
    return bringIntoViewRequester(requester).onSizeChanged { width = it.width }
}

@Composable
internal fun ScrollableChoiceRow(
    modifier: Modifier = Modifier,
    horizontalArrangement: Arrangement.Horizontal = Arrangement.Start,
    verticalAlignment: Alignment.Vertical = Alignment.Top,
    content: @Composable RowScope.() -> Unit,
) {
    val scroll = rememberScrollState()
    Row(
        modifier = modifier
            .fadingEdges(scroll)
            .wheelScrollsRow(scroll)
            .horizontalScroll(scroll)
            .selectableGroup(),
        horizontalArrangement = horizontalArrangement,
        verticalAlignment = verticalAlignment,
        content = content,
    )
}

// Masks content under a gradient at whichever ends can still scroll, so hidden rows read as "more this way".
@Composable
internal fun Modifier.fadingEdges(scroll: ScrollState, vertical: Boolean = false): Modifier {
    val fade = with(LocalDensity.current) { FADE_LENGTH.toPx() }
    val rtl = !vertical && LocalLayoutDirection.current == LayoutDirection.Rtl
    return graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val atStart = scroll.value > 0
            val atEnd = scroll.value < scroll.maxValue
            val extent = if (vertical) size.height else size.width
            fun mask(fromEdge: Float, towardInside: Float) = if (vertical) {
                Brush.verticalGradient(listOf(Color.Transparent, Color.Black), startY = fromEdge, endY = towardInside)
            } else {
                Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), startX = fromEdge, endX = towardInside)
            }
            // Horizontal scroll runs from the end side in RTL, so "start" is the right edge there.
            val startEdge = if (rtl) extent else 0f
            val endEdge = if (rtl) 0f else extent
            val inward = { edge: Float -> if (edge == 0f) fade else extent - fade }
            if (atStart) drawRect(mask(startEdge, inward(startEdge)), blendMode = BlendMode.DstIn)
            if (atEnd) drawRect(mask(endEdge, inward(endEdge)), blendMode = BlendMode.DstIn)
        }
}

private fun List<String>.swap(a: Int, b: Int): List<String> {
    val moved = toMutableList()
    moved[a] = this[b]
    moved[b] = this[a]
    return moved
}

// A hero draws no portrait to size or shape, and only buttons have a fill, corners and shadow.
private fun CardOverrides.showsRow(design: String, option: CardOption, coverAvailable: Boolean): Boolean = when (option) {
    CardOption.HEADER_SOURCE -> header != null && (coverAvailable || header.source == CardHeaders.COVER)
    CardOption.PORTRAIT_SIZE, CardOption.PORTRAIT_SHAPE -> header?.layout != CardHeaders.HERO
    CardOption.BUTTON_FILL, CardOption.BUTTON_CORNERS, CardOption.BUTTON_SHADOW ->
        CardDesignSpecs.selectedValue(design, CardOption.BLOCK_STYLE, valueOf(CardOption.BLOCK_STYLE)) in CardDesignSpecs.BUTTON_PRESENTATIONS
    else -> true
}

private fun headerLayoutLabel(layout: String): StringResource = when (layout) {
    CardHeaders.HERO -> MR.string.profile_card_header_hero
    CardHeaders.BANNER -> MR.string.profile_card_header_banner
    else -> MR.string.profile_card_header_classic
}

private fun headerSourceLabel(source: String): StringResource =
    if (source == CardHeaders.COVER) MR.string.profile_card_header_source_cover else MR.string.profile_card_header_source_photo

private fun sectionLabel(option: CardOption): StringResource = when (option) {
    CardOption.COLOURS -> MR.string.profile_card_option_colours
    CardOption.BACKGROUND -> MR.string.profile_card_option_background
    CardOption.ACCENT -> MR.string.profile_card_option_accent
    CardOption.DISPLAY_FONT -> MR.string.profile_card_option_display_font
    CardOption.TEXT_FONT -> MR.string.profile_card_option_text_font
    CardOption.PORTRAIT_SHAPE -> MR.string.profile_card_option_portrait_shape
    CardOption.PORTRAIT_SIZE -> MR.string.profile_card_option_portrait_size
    CardOption.HEADER_LAYOUT -> MR.string.profile_card_option_header_layout
    CardOption.HEADER_SOURCE -> MR.string.profile_card_option_header_source
    CardOption.SOCIALS_STYLE -> MR.string.profile_card_option_socials_style
    CardOption.BLOCK_ORDER -> MR.string.profile_card_option_block_order
    CardOption.BLOCK_STYLE -> MR.string.profile_card_option_block_style
    CardOption.BUTTON_FILL -> MR.string.profile_card_button_fill
    CardOption.BUTTON_CORNERS -> MR.string.profile_card_button_corners
    CardOption.BUTTON_SHADOW -> MR.string.profile_card_button_shadow
}

private fun fontLabel(font: String): StringResource = when (font) {
    "montserrat-alt" -> MR.string.profile_card_font_montserrat_alt
    "newsreader" -> MR.string.profile_card_font_newsreader
    "caveat" -> MR.string.profile_card_font_caveat
    "archivo-black" -> MR.string.profile_card_font_archivo_black
    "space-mono" -> MR.string.profile_card_font_space_mono
    else -> MR.string.profile_card_font_montserrat
}

private fun shapeLabel(shape: String): StringResource = when (shape) {
    "square" -> MR.string.profile_card_shape_square
    "rounded" -> MR.string.profile_card_shape_rounded
    "ellipse" -> MR.string.profile_card_shape_ellipse
    else -> MR.string.profile_card_shape_circle
}

private fun sizeLabel(size: String): StringResource = when (size) {
    "small" -> MR.string.profile_card_size_small
    "large" -> MR.string.profile_card_size_large
    else -> MR.string.profile_card_size_medium
}

private fun socialsLabel(style: String): StringResource = when (style) {
    "bar" -> MR.string.profile_card_socials_bar
    "wordmark" -> MR.string.profile_card_socials_wordmark
    "handles" -> MR.string.profile_card_socials_handles
    else -> MR.string.profile_card_socials_glyphs
}

private fun presentationLabel(style: String): StringResource = when (style) {
    "boxed" -> MR.string.profile_card_presentation_boxed
    "row" -> MR.string.profile_card_presentation_row
    "button" -> MR.string.profile_card_presentation_button
    "label" -> MR.string.profile_card_presentation_label
    else -> MR.string.profile_card_presentation_bare
}

private fun buttonLabel(option: CardOption, value: String): StringResource = when (option) {
    CardOption.BUTTON_FILL -> when (value) {
        "glass" -> MR.string.profile_card_button_fill_glass
        "outline" -> MR.string.profile_card_button_fill_outline
        else -> MR.string.profile_card_button_fill_solid
    }
    CardOption.BUTTON_CORNERS -> when (value) {
        "square" -> MR.string.profile_card_button_corners_square
        "slight" -> MR.string.profile_card_button_corners_slight
        "rounded" -> MR.string.profile_card_button_corners_rounded
        else -> MR.string.profile_card_button_corners_pill
    }
    else -> when (value) {
        "soft" -> MR.string.profile_card_button_shadow_soft
        "strong" -> MR.string.profile_card_button_shadow_strong
        "hard" -> MR.string.profile_card_button_shadow_hard
        else -> MR.string.profile_card_button_shadow_none
    }
}

private fun blockLabel(kind: String): StringResource = when (kind) {
    "links" -> MR.string.profile_card_block_links
    "moments" -> MR.string.profile_card_block_moments
    else -> MR.string.profile_card_block_chat
}

internal fun schemeLabel(id: String): StringResource = when (id) {
    "wine" -> MR.string.profile_card_colours_wine
    "pine" -> MR.string.profile_card_colours_pine
    "cobalt" -> MR.string.profile_card_colours_cobalt
    "rust" -> MR.string.profile_card_colours_rust
    "slate" -> MR.string.profile_card_colours_slate
    "plum" -> MR.string.profile_card_colours_plum
    "forest" -> MR.string.profile_card_colours_forest
    "terracotta" -> MR.string.profile_card_colours_terracotta
    "charcoal" -> MR.string.profile_card_colours_charcoal
    "sky" -> MR.string.profile_card_colours_sky
    "butter" -> MR.string.profile_card_colours_butter
    "blush" -> MR.string.profile_card_colours_blush
    "purple" -> MR.string.profile_card_colours_purple
    "sage" -> MR.string.profile_card_colours_sage
    "mist" -> MR.string.profile_card_colours_mist
    "rose" -> MR.string.profile_card_colours_rose
    "lilac" -> MR.string.profile_card_colours_lilac
    "kraft" -> MR.string.profile_card_colours_kraft
    "night" -> MR.string.profile_card_colours_night
    "mono" -> MR.string.profile_card_colours_mono
    "blue" -> MR.string.profile_card_colours_blue
    "ink" -> MR.string.profile_card_colours_ink
    "moss" -> MR.string.profile_card_colours_moss
    "oxblood" -> MR.string.profile_card_colours_oxblood
    "graphite" -> MR.string.profile_card_colours_graphite
    "paper" -> MR.string.profile_card_colours_paper
    "blueprint" -> MR.string.profile_card_colours_blueprint
    "sand" -> MR.string.profile_card_colours_sand
    "mint" -> MR.string.profile_card_colours_mint
    "peach" -> MR.string.profile_card_colours_peach
    "lavender" -> MR.string.profile_card_colours_lavender
    "navy" -> MR.string.profile_card_colours_navy
    "lemon" -> MR.string.profile_card_colours_lemon
    else -> MR.string.profile_card_colours_midnight
}
