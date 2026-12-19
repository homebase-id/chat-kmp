@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalUuidApi::class)

package id.homebase.core.ui.screens.card

import androidx.compose.material3.ToggleButtonColors
import androidx.compose.runtime.setValue
import id.homebase.resources.profile_card_background_colour
import id.homebase.resources.profile_card_photo_dim
import id.homebase.resources.profile_card_gradient_premade
import id.homebase.resources.profile_card_gradient_colour
import id.homebase.resources.profile_card_gradient_direction
import id.homebase.resources.profile_card_gradient_direction_hint
import id.homebase.resources.profile_card_gradient_style
import id.homebase.resources.profile_card_gradient_noise
import id.homebase.resources.profile_card_gradient_noise_hint
import id.homebase.resources.profile_card_gradient_animate
import id.homebase.resources.profile_card_gradient_animate_hint
import id.homebase.resources.profile_card_colours_too_faint
import id.homebase.resources.profile_card_background_category_plain
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.foundation.verticalScroll
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.material.icons.outlined.Texture
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.material.icons.outlined.FilterTiltShift
import androidx.compose.material.icons.outlined.East
import androidx.compose.material.icons.outlined.SouthEast
import androidx.compose.material.icons.outlined.South
import androidx.compose.ui.layout.layout
import id.homebase.core.image.HomebaseImage
import androidx.compose.foundation.Image
import id.homebase.core.widget.AdaptiveSheetEdge
import org.jetbrains.compose.resources.painterResource
import id.homebase.core.image.HomebaseImageData
import id.homebase.resources.profile_card_gradient_across
import id.homebase.resources.profile_card_gradient_diagonal
import id.homebase.resources.profile_card_gradient_down
import id.homebase.resources.profile_card_gradient_glow
import id.homebase.resources.profile_card_gradient_swatch
import id.homebase.resources.profile_card_photo_dim_light
import id.homebase.resources.profile_card_photo_dim_medium
import id.homebase.resources.profile_card_photo_dim_sample
import id.homebase.resources.profile_card_photo_dim_strong
import id.homebase.resources.profile_card_photo_source_header
import id.homebase.resources.profile_card_photo_source_photo
import id.homebase.resources.profile_card_own_photo
import id.homebase.resources.profile_card_own_photo_upload
import id.homebase.resources.profile_card_background_photo
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.ui.semantics.stateDescription
import kotlin.math.roundToInt
import id.homebase.resources.profile_card_pattern_strength
import id.homebase.resources.profile_card_pattern_strength_state
import id.homebase.resources.profile_card_pattern_colour
import id.homebase.resources.profile_card_background_category_gradient
import id.homebase.resources.profile_card_background_category_image
import id.homebase.resources.profile_card_background_category_pattern
import id.homebase.resources.profile_card_group_banner_image
import id.homebase.resources.profile_card_group_header
import id.homebase.resources.profile_card_group_photo_shape
import id.homebase.resources.profile_card_style_corners
import id.homebase.resources.profile_card_style_custom
import id.homebase.resources.profile_card_style_fill
import id.homebase.resources.profile_card_style_layout
import id.homebase.resources.profile_card_style_shadow
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.ToggleButtonShapes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.material.icons.outlined.DragIndicator
import androidx.compose.ui.semantics.onClick
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material3.NavigationRailItem
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.heading
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.LineHeightStyle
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
import id.homebase.resources.profile_card_colours_fern
import id.homebase.resources.profile_card_colours_amber
import id.homebase.resources.profile_card_colours_press
import id.homebase.resources.profile_card_colours_runway
import id.homebase.resources.profile_card_colours_redeye
import id.homebase.resources.profile_card_colours_archive
import id.homebase.resources.profile_card_colours_folio
import id.homebase.resources.profile_card_colours_ember
import id.homebase.resources.profile_card_colours_vellum
import id.homebase.resources.profile_card_colours_noir
import id.homebase.resources.profile_card_colours_matcha
import id.homebase.resources.profile_card_colours_custard
import id.homebase.resources.profile_card_colours_nori
import id.homebase.resources.profile_card_colours_sesame
import id.homebase.resources.profile_card_colours_evening
import id.homebase.resources.profile_card_colours_blossom
import id.homebase.resources.profile_card_colours_morning
import id.homebase.resources.profile_card_colours_claret
import id.homebase.resources.profile_card_colours_gloss
import id.homebase.resources.profile_card_colours_lagoon
import id.homebase.resources.profile_card_colours_sunrise
import id.homebase.resources.profile_card_colours_altitude
import id.homebase.resources.profile_card_colours_tarmac
import id.homebase.resources.profile_card_colours_manila
import id.homebase.resources.profile_card_colours_memo
import id.homebase.resources.profile_card_colours_cabinet
import id.homebase.resources.profile_card_colours_drawer
import id.homebase.resources.profile_card_colours_cloth
import id.homebase.resources.profile_card_colours_parchment
import id.homebase.resources.profile_card_colours_indigo
import id.homebase.resources.profile_card_colours_binding
import id.homebase.resources.profile_card_colours_petal
import id.homebase.resources.profile_card_colours_wisteria
import id.homebase.resources.profile_card_colours_velour
import id.homebase.resources.profile_card_colours_pewter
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
import id.homebase.resources.profile_card_tool_accent
import id.homebase.resources.profile_card_tool_heading
import id.homebase.resources.profile_card_tool_body
import id.homebase.resources.profile_card_tool_portrait
import id.homebase.resources.profile_card_tool_socials
import id.homebase.resources.profile_card_tool_order
import androidx.compose.material.icons.outlined.Colorize
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.FormatSize
import androidx.compose.material.icons.outlined.ViewAgenda
import id.homebase.resources.profile_card_option_colours
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.Switch
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.AlternateEmail
import androidx.compose.material.icons.outlined.Style
import androidx.compose.material.icons.outlined.Title
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.FilledTonalToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.backhandler.BackHandler
import id.homebase.core.widget.MorphShape
import id.homebase.core.widget.adaptiveSheetIsWide
import id.homebase.core.widget.connectedButtonShapes
import id.homebase.resources.MR
import id.homebase.resources.card_font_archivo_black
import id.homebase.resources.card_font_caveat
import id.homebase.resources.card_font_newsreader
import id.homebase.resources.card_font_space_mono
import id.homebase.resources.montserrat_alternates_light
import id.homebase.resources.montserrat_regular
import id.homebase.resources.profile_card_block_chat
import id.homebase.resources.profile_card_block_links
import id.homebase.resources.profile_card_block_moments
import id.homebase.resources.profile_card_font_archivo_black
import id.homebase.resources.profile_card_font_caveat
import id.homebase.resources.profile_card_font_montserrat
import id.homebase.resources.profile_card_font_montserrat_alt
import id.homebase.resources.profile_card_font_newsreader
import id.homebase.resources.profile_card_font_space_mono
import id.homebase.resources.profile_card_option_accent
import id.homebase.resources.profile_card_option_background
import id.homebase.resources.profile_card_tool_background
import id.homebase.resources.profile_card_option_accent_swatch
import id.homebase.resources.profile_card_option_block_order
import id.homebase.resources.profile_card_option_block_style
import id.homebase.resources.profile_card_tool_style
import id.homebase.resources.profile_card_tool_layout
import id.homebase.resources.profile_card_tool_themes
import id.homebase.resources.profile_card_tool_palette
import id.homebase.resources.profile_card_option_layout
import id.homebase.resources.profile_card_option_themes
import id.homebase.resources.profile_card_option_presets
import id.homebase.resources.profile_card_presentation_bare
import id.homebase.resources.profile_card_presentation_boxed
import id.homebase.resources.profile_card_presentation_row
import id.homebase.resources.profile_card_presentation_button
import id.homebase.resources.profile_card_presentation_label
import id.homebase.resources.profile_card_button_fill_solid
import id.homebase.resources.profile_card_button_fill_glass
import id.homebase.resources.profile_card_button_fill_outline
import id.homebase.resources.profile_card_button_corners_square
import id.homebase.resources.profile_card_button_corners_slight
import id.homebase.resources.profile_card_button_corners_rounded
import id.homebase.resources.profile_card_button_corners_pill
import id.homebase.resources.profile_card_button_shadow_none
import id.homebase.resources.profile_card_button_shadow_soft
import id.homebase.resources.profile_card_button_shadow_strong
import id.homebase.resources.profile_card_button_shadow_hard
import id.homebase.resources.profile_card_option_display_font
import id.homebase.resources.profile_card_option_drag
import id.homebase.resources.profile_card_option_move_down
import id.homebase.resources.profile_card_option_move_up
import id.homebase.resources.profile_card_option_portrait_shape
import id.homebase.resources.profile_card_option_portrait_size
import id.homebase.resources.profile_card_size_large
import id.homebase.resources.profile_card_size_medium
import id.homebase.resources.profile_card_size_small
import id.homebase.resources.profile_card_tool_photo
import id.homebase.resources.profile_card_header_banner
import id.homebase.resources.profile_card_header_classic
import id.homebase.resources.profile_card_header_hero
import id.homebase.resources.profile_card_header_source_cover
import id.homebase.resources.profile_card_header_source_photo
import id.homebase.resources.profile_card_header_source_none
import id.homebase.resources.profile_card_option_header_layout
import id.homebase.resources.profile_card_option_header_source
import id.homebase.resources.profile_card_option_socials_style
import id.homebase.resources.profile_card_option_text_font
import id.homebase.resources.profile_card_shape_circle
import id.homebase.resources.profile_card_shape_ellipse
import id.homebase.resources.profile_card_shape_rounded
import id.homebase.resources.profile_card_shape_square
import id.homebase.resources.profile_card_socials_bar
import id.homebase.resources.profile_card_socials_glyphs
import id.homebase.resources.profile_card_socials_handles
import id.homebase.resources.profile_card_socials_wordmark
import kotlin.uuid.ExperimentalUuidApi
import org.jetbrains.compose.resources.Font
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import sh.calvin.reorderable.ReorderableRow
import id.homebase.core.widget.WithTooltip

internal val TOOLBAR_HEIGHT = 64.dp
internal val CHIP_HEIGHT = 40.dp
// Past this text scale, controls stop growing and labels get their own line.
internal const val LARGE_TEXT_SCALE = 1.3f
private val SWATCH_SIZE = 40.dp
private val SWATCH_TARGET = 52.dp
private val INK_DOT_SIZE = 14.dp
private val ACCENT_DOT_SIZE = 24.dp
private val SHAPE_SEGMENT_MIN_WIDTH = 56.dp
private val GLYPH_SIZE = 20.dp
private val HEADER_GLYPH_SIZE = DpSize(16.dp, 24.dp)
private val TOOL_SIZE = 48.dp
private val TOOL_MIN_PADDING = 4.dp
private val TOOL_PADDING = 10.dp
private val TOOL_LABEL_GAP = 4.dp
private val FADE_LENGTH = 24.dp
private val OPTION_SIDE_INSET = 16.dp
// Eight tools plus the picked label only fit 393dp at this inset.
private val TOOLBAR_SIDE_INSET = 0.dp
private val SWATCH_ROW_INSET = OPTION_SIDE_INSET - 4.dp
private const val REVEAL_MARGIN = 0.6f
private val PHOTO_ROWS_GAP = 16.dp
// The phone panel only fits the Photo tab's rows, and Background's tiles with their tune row, this close together.
private val STYLE_ROWS_GAP = 8.dp
private val BUTTON_GLYPH_WIDTH = 26.dp
private val BUTTON_GLYPH_HEIGHT = 14.dp
private const val SOLID_FILL = "solid"
private val GROUP_TARGET = 48.dp
private val STYLE_CHIP_PADDING = 4.dp
private val BUTTON_FILL_ORDER = listOf(SOLID_FILL, "outline", "glass")
private val SIZE_GLYPH_GAP = 6.dp
private val BLOCK_TILE_SPACING = 6.dp
private val BLOCK_TILE_CORNER = 12.dp
internal val RAIL_WIDTH = 96.dp
private val PANE_EDGE = 24.dp
private val WRAPPED_ROW_GAP = 8.dp

internal val LocalWrapChoices = staticCompositionLocalOf { false }

@Composable
internal fun CardOptionsPanel(
    design: String,
    overrides: CardOverrides,
    enabled: Boolean,
    onOption: (CardOption, String?) -> Unit,
    onBlockOrder: (List<String>) -> Unit,
    gap: Dp,
    hasLinks: Boolean,
    styles: List<ResolvedCardStyle>,
    custom: ResolvedCardStyle?,
    onStyle: (ResolvedCardStyle) -> Unit,
    onCustomColours: (CardPalette) -> Unit,
    onButtonColours: (CardPalette) -> Unit,
    onColourFix: (ColourFix) -> Unit,
    onSelect: (String) -> Unit,
    designsEnabled: Boolean,
    designHeight: Dp,
    onTheme: (CardTheme) -> Unit,
    onShuffle: () -> Unit,
    modifier: Modifier = Modifier,
    shuffled: Boolean = false,
    replacedBackdrop: ReplacedBackdrop? = null,
    images: Map<String, HomebaseImageData> = emptyMap(),
    onBackdrop: (String, CardBackdrop) -> Unit = { _, _ -> },
    coverAvailable: Boolean = false,
    bannerSource: String = CardHeaders.PHOTO,
    colourSheet: AdaptiveSheetEdge? = null,
    ownPhoto: OwnPhotoUi? = null,
    panelTop: () -> Float? = { null },
    railed: Boolean = false,
) {
    val spec = CardDesignSpecs.of(design)
    val orderable = spec?.reorderable(hasLinks).orEmpty()
    val options = CardOption.entries.filter { spec != null && it in spec.options && (it != CardOption.BLOCK_ORDER || orderable.size > 1) }
    val tools = remember(options, styles.isEmpty()) {
        // The presets are the design's colour schemes, so they are the one Palette tab.
        val palette = styles.isNotEmpty()
        val shown = options.filter { !(palette && it == CardOption.COLOURS) }
        val grouped = TAB_GROUPS.map { group -> group.filter { it in shown } }.filter { it.isNotEmpty() }
        val groups = grouped + (shown - grouped.flatten().toSet()).map { listOf(it) }
        listOf(LAYOUT_TOOL, THEMES_TOOL) + listOfNotNull(PALETTE_TOOL.takeIf { palette }) + groups.map { group -> group.first().let { PanelTool(it.name, optionIcon(it), toolLabel(it), optionLabel(it), group) } }
    }
    // Not keyed on the design: a theme switches it from the Palette tab, which then stays open.
    var picked by rememberSaveable { mutableStateOf(tools.firstOrNull()?.key.orEmpty()) }
    // Your colours open as rows, each opening its picker; the accent and the gradient colour open straight to theirs.
    var yourColours by rememberSaveable(design) { mutableStateOf(false) }
    var picking by rememberSaveable(design) { mutableStateOf<ColourTarget?>(null) }
    val colouring = yourColours || picking != null
    val close = { yourColours = false; picking = null }
    val onAccent = { hex: String -> onOption(CardOption.ACCENT, hex) }
    val onGradient = { from: String -> onBackdrop(CardBackgrounds.GRADIENT, overrides.customGradient(design, from)) }
    val hasPalette = tools.any { it.key == PALETTE_TOOL.key }
    val onPattern: (String) -> Unit = { hex -> overrides.background?.takeIf(CardBackgrounds::isPattern)?.let { onBackdrop(it, (overrides.backdrop ?: CardBackdrop()).copy(colour = hex)) } }
    // Wider than a phone, a dialog would cover the card being coloured.
    val pickInPanel = adaptiveSheetIsWide()
    // Read as it opens, so the sheet keeps its height while the panel behind it changes.
    val sheetTop = remember(colouring) { panelTop() }
    if (colouring && !pickInPanel) CardColourSheet(design, overrides, enabled, onCustomColours, onButtonColours, onAccent, onGradient, onPattern, onColourFix, picking, yourColours, { picking = it }, colourSheet, sheetTop, onDismiss = close)
    val current = tools.firstOrNull { it.key == picked } ?: tools.firstOrNull() ?: return
    val motion = MaterialTheme.motionScheme
    val chipHeight = CHIP_HEIGHT * LocalDensity.current.fontScale.coerceIn(1f, LARGE_TEXT_SCALE)
    val toolBody: @Composable (String) -> Unit = { shown ->
        val group = tools.firstOrNull { it.key == shown }?.options.orEmpty()
        val stripModifier = if (railed) Modifier.fillMaxWidth().verticalScroll(rememberScrollState()) else Modifier.fillMaxWidth().height(designHeight)
        if (shown == LAYOUT_TOOL.key) LayoutStrip(design, enabled = designsEnabled, dimmed = !designsEnabled, onSelect = onSelect, modifier = stripModifier)
        else if (shown == THEMES_TOOL.key) ThemeStrip(design, overrides, enabled = designsEnabled, dimmed = !designsEnabled, onTheme = onTheme, onShuffle = onShuffle, shuffled = shuffled, modifier = stripModifier)
        else if (group.isEmpty()) CardStyleRow(
            styles, overrides, design, enabled, onStyle,
            custom = custom,
            onCustom = { yourColours = true },
            modifier = stripModifier,
        )
        else Column(
            modifier = Modifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(if (group.size > 2) STYLE_ROWS_GAP else PHOTO_ROWS_GAP),
        ) {
            for (option in group.sortedBy { it !in HEADER_ROWS }.filter { overrides.showsRow(it, design) }) {
                OptionControl(option, design, overrides, enabled, chipHeight, orderable, onOption, onBlockOrder, images, onBackdrop, coverAvailable, ownPhoto, bannerSource, { picking = ColourTarget.GROUND }.takeIf { hasPalette }, onColourFix.takeIf { hasPalette }, onButtonColours, replacedBackdrop) { picking = it }
            }
        }
    }
    val colourPicker: @Composable (Modifier) -> Unit = { pickerModifier ->
        @OptIn(ExperimentalComposeUiApi::class) @Suppress("DEPRECATION") BackHandler { close() }
        CardColourPicker(design, overrides, enabled, onCustomColours, onButtonColours, onAccent, onGradient, onPattern, onColourFix, picking, yourColours, { picking = it }, close, pickerModifier)
    }
    val crossfade: AnimatedContentTransitionScope<*>.() -> ContentTransform = { fadeIn(motion.defaultEffectsSpec()).togetherWith(fadeOut(motion.fastEffectsSpec())) }
    if (railed) {
        Row(modifier = modifier) {
            ToolRail(tools, current, onPick = { close(); picked = it.key }, Modifier.fillMaxHeight())
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = MaterialTheme.shapes.extraLargeIncreased,
                modifier = Modifier.weight(1f).fillMaxHeight(),
            ) {
                AnimatedContent(
                    targetState = colouring && pickInPanel,
                    transitionSpec = crossfade,
                ) { inPanel ->
                    if (inPanel) {
                        colourPicker(Modifier.padding(PANE_EDGE))
                        return@AnimatedContent
                    }
                    Column(Modifier.fillMaxSize().padding(vertical = PANE_EDGE), verticalArrangement = Arrangement.spacedBy(gap)) {
                        Text(
                            text = stringResource(current.label),
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.padding(horizontal = OPTION_SIDE_INSET).semantics { heading() },
                        )
                        // Rows wrap here rather than scroll: the pane is tall, and a row cut at its edge hides choices.
                        CompositionLocalProvider(LocalWrapChoices provides true) {
                            AnimatedContent(
                                targetState = current.key,
                                transitionSpec = crossfade,
                                modifier = Modifier.fillMaxWidth().weight(1f),
                                contentAlignment = Alignment.TopCenter,
                            ) { shown -> toolBody(shown) }
                        }
                    }
                }
            }
        }
        return
    }
    AnimatedContent(
        targetState = colouring && pickInPanel,
        transitionSpec = crossfade,
    ) { inPanel ->
        if (inPanel) {
            colourPicker(modifier.padding(horizontal = 24.dp))
            return@AnimatedContent
        }
        // The panel is as tall as the open tool's rows, so the card above takes the rest; a change of height animates.
        Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(gap)) {
            AnimatedContent(
                targetState = current.key,
                transitionSpec = {
                    (fadeIn(motion.defaultEffectsSpec()) + scaleIn(motion.defaultSpatialSpec(), initialScale = 0.96f))
                        .togetherWith(fadeOut(motion.fastEffectsSpec()))
                },
                // Capped by the screen, so a tall tool scrolls rather than squeezing the card above or the toolbar below.
                modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                contentAlignment = Alignment.BottomCenter,
            ) { shown ->
                // The picked tool names itself in the group below, so the control stands alone here.
                Box(modifier = Modifier.fillMaxWidth().animateContentSize(motion.defaultSpatialSpec()), contentAlignment = Alignment.Center) {
                    toolBody(shown)
                }
            }
            OptionToolbar(
                tools = tools,
                current = current,
                onPick = { picked = it.key },
                modifier = Modifier.fillMaxWidth().height(TOOLBAR_HEIGHT).padding(horizontal = TOOLBAR_SIDE_INSET),
            )
        }
    }
}

@Composable
private fun ToolRail(tools: List<PanelTool>, current: PanelTool, onPick: (PanelTool) -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.width(RAIL_WIDTH).verticalScroll(rememberScrollState()).padding(vertical = 4.dp).selectableGroup(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        tools.forEach { tool ->
            val description = stringResource(tool.description)
            val selected = tool == current
            WithTooltip(description) {
                NavigationRailItem(
                    selected = selected,
                    onClick = { onPick(tool) },
                    icon = { Icon(tool.icon, contentDescription = null) },
                    label = { Text(stringResource(tool.label), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier
                        .width(RAIL_WIDTH)
                        .handCursor()
                        .clearAndSetSemantics {
                            contentDescription = description
                            role = Role.Tab
                            this.selected = selected
                            onClick { onPick(tool); true }
                        },
                )
            }
        }
    }
}

@Composable
private fun OptionControl(
    option: CardOption,
    design: String,
    overrides: CardOverrides,
    enabled: Boolean,
    chipHeight: Dp,
    orderable: List<String>,
    onOption: (CardOption, String?) -> Unit,
    onBlockOrder: (List<String>) -> Unit,
    images: Map<String, HomebaseImageData>,
    onBackdrop: (String, CardBackdrop) -> Unit,
    coverAvailable: Boolean,
    ownPhoto: OwnPhotoUi?,
    bannerSource: String,
    onBackgroundColour: (() -> Unit)?,
    onColourFix: ((ColourFix) -> Unit)?,
    onButtonColours: (CardPalette) -> Unit,
    replacedBackdrop: ReplacedBackdrop?,
    onPickColour: (ColourTarget) -> Unit,
) {
    val preset = CardDesignSpecs.of(design)?.defaults?.get(option)
    when (option) {
        // Colours are the Palette tab; a design without COLOURS has no such tool.
        CardOption.COLOURS -> Unit
        CardOption.BACKGROUND -> BackgroundRow(design, overrides, enabled, images, ownPhoto, { onOption(option, it) }, onBackdrop, { onPickColour(ColourTarget.GRADIENT) }, onBackgroundColour, { onPickColour(ColourTarget.PATTERN) }, onColourFix, replacedBackdrop)
        CardOption.ACCENT -> SwatchRow(design, overrides, enabled, { onPickColour(ColourTarget.ACCENT) }) { onOption(option, it) }
        CardOption.BLOCK_ORDER -> BlockOrderRow(overrides.blockOrder().filter { it in orderable }, enabled, chipHeight) {
            onBlockOrder(overrides.withShownBlockOrder(orderable, it).blockOrder())
        }
        // Shapes read as glyphs, so the group stays one row of icons; the name is spoken, not printed.
        CardOption.PORTRAIT_SHAPE -> LabelledGroup(MR.string.profile_card_group_photo_shape) {
            SegmentedChoices(
                values = CardDesignSpecs.presetFirst(design, option, CardDesignSpecs.PORTRAIT_SHAPES),
                selected = CardDesignSpecs.selectedValue(design, option, overrides.valueOf(option)),
                enabled = enabled,
                chipHeight = GROUP_TARGET,
                reveal = false,
                minSegmentWidth = SHAPE_SEGMENT_MIN_WIDTH,
                description = { stringResource(shapeLabel(it.orEmpty())) },
                onSelect = { onOption(option, it.takeIf { v -> v != preset }) },
            ) { shape ->
                ShapeGlyph(shape.orEmpty())
            }
        }
        CardOption.PORTRAIT_SIZE -> {
            val portraitShape = CardDesignSpecs.selectedValue(design, CardOption.PORTRAIT_SHAPE, overrides.valueOf(CardOption.PORTRAIT_SHAPE)).orEmpty()
            // Large text needs the room; the words alone still name each size.
            val sizeGlyphs = LocalDensity.current.fontScale <= LARGE_TEXT_SCALE
            LabelledGroup(MR.string.profile_card_option_portrait_size) {
                SegmentedChoices(
                    values = CardDesignSpecs.PORTRAIT_SIZES,
                    selected = CardDesignSpecs.selectedValue(design, option, overrides.valueOf(option)),
                    enabled = enabled,
                    chipHeight = GROUP_TARGET,
                    reveal = false,
                    onSelect = { onOption(option, it.takeIf { v -> v != preset }) },
                ) { size ->
                    if (sizeGlyphs) {
                        SizeGlyph(portraitShape, size.orEmpty())
                        Spacer(Modifier.width(SIZE_GLYPH_GAP))
                    }
                    SegmentLabel(stringResource(sizeLabel(size.orEmpty())))
                }
            }
        }
        CardOption.HEADER_LAYOUT -> {
            val glyphs = LocalDensity.current.fontScale <= LARGE_TEXT_SCALE
            LabelledGroup(MR.string.profile_card_group_header) {
                SegmentedChoices(
                    values = CardHeaders.LAYOUTS,
                    selected = CardDesignSpecs.selectedValue(design, option, overrides.valueOf(option)),
                    enabled = enabled,
                    chipHeight = GROUP_TARGET,
                    reveal = false,
                    onSelect = { onOption(option, it.takeIf { v -> v != preset }) },
                ) { layout ->
                    if (glyphs) {
                        HeaderLayoutGlyph(layout.orEmpty())
                        Spacer(Modifier.width(SIZE_GLYPH_GAP))
                    }
                    SegmentLabel(stringResource(headerLayoutLabel(layout.orEmpty())))
                }
            }
        }
        CardOption.HEADER_SOURCE -> LabelledGroup(MR.string.profile_card_group_banner_image) {
            val stored = overrides.valueOf(option)
            var ownMenu by remember { mutableStateOf(false) }
            val imageBackground = overrides.background.coversColours()
            val sources = bannerSourceChoices(CardHeaders.SOURCES, coverAvailable, ownAvailable = ownPhoto != null, stored, imageBackground)
            val current = stored ?: CardDesignSpecs.selectedValue(design, option, null).takeIf { it in sources } ?: bannerSource
            SegmentedChoices(
                values = sources,
                selected = bannerSourceShown(current, imageBackground),
                enabled = enabled && ownPhoto?.uploading != true,
                chipHeight = GROUP_TARGET,
                reveal = false,
                onSelect = {
                    when {
                        it != CardHeaders.OWN -> onOption(option, it.takeIf { v -> v != preset })
                        ownPhoto?.uploaded != true -> ownPhoto?.onUpload(OwnPhotoUse.BANNER)
                        current == CardHeaders.OWN -> ownMenu = true
                        else -> onOption(option, it)
                    }
                },
            ) { source ->
                if (source == CardHeaders.OWN && ownPhoto != null) {
                    OwnPhotoLead(ownPhoto)
                    // Inside the chip, so the menu drops from it rather than from the start of the row.
                    OwnPhotoMenu(ownPhoto, expanded = ownMenu, onDismiss = { ownMenu = false }, use = OwnPhotoUse.BANNER)
                }
                SegmentLabel(stringResource(headerSourceLabel(source.orEmpty(), ownUploaded = ownPhoto?.uploaded == true)))
            }
        }
        CardOption.BLOCK_STYLE -> LabelledGroup(MR.string.profile_card_style_layout) {
            SegmentedChoices(
                values = CardDesignSpecs.presetFirst(design, option, CardDesignSpecs.PRESENTATIONS),
                selected = CardDesignSpecs.selectedValue(design, option, overrides.valueOf(option)),
                enabled = enabled,
                chipHeight = GROUP_TARGET,
                reveal = false,
                horizontalPadding = STYLE_CHIP_PADDING,
                onSelect = { onOption(option, it.takeIf { v -> v != preset }) },
            ) { SegmentLabel(stringResource(presentationLabel(it.orEmpty()))) }
        }
        CardOption.BUTTON_FILL -> if (showsButtons(design, overrides)) LabelledGroup(MR.string.profile_card_style_fill) {
            // Solid is what a button draws with no fill set (the web's SOLID is the surface), so it stands for both.
            val fill = overrides.valueOf(option) ?: SOLID_FILL
            SegmentedChoices(
                values = BUTTON_FILL_ORDER,
                selected = fill,
                enabled = enabled,
                chipHeight = GROUP_TARGET,
                reveal = false,
                horizontalPadding = STYLE_CHIP_PADDING,
                // A tap on the fill in use keeps a theme's explicit "solid", so the theme stays marked.
                onSelect = { if (it != fill) onOption(option, it.takeUnless { v -> v == SOLID_FILL }) },
            ) { SegmentLabel(stringResource(buttonFillLabel(it.orEmpty()))) }
        }
        CardOption.BUTTON_CORNERS -> if (showsButtons(design, overrides)) LabelledGroup(MR.string.profile_card_style_corners) {
            val corners = overrides.valueOf(option)
            ChoiceTiles(CardDesignSpecs.BUTTON_CORNERS, corners, enabled, { stringResource(buttonCornersLabel(it)) }, showLabel = false, onSelect = { onOption(option, it.takeUnless { v -> v == corners }) }) {
                CornerGlyph(it)
            }
        }
        CardOption.BUTTON_SHADOW -> if (showsButtons(design, overrides)) Column(verticalArrangement = Arrangement.spacedBy(STYLE_ROWS_GAP)) {
            LabelledGroup(MR.string.profile_card_style_shadow) {
                val shadow = overrides.valueOf(option)
                val colors = MaterialTheme.colorScheme
                ChoiceTiles(CardDesignSpecs.BUTTON_SHADOWS, shadow, enabled, { stringResource(buttonShadowLabel(it)) }, showLabel = true, onSelect = { onOption(option, it.takeUnless { v -> v == shadow }) }) {
                    ShadowGlyph(it, face = if (it == shadow && enabled) colors.primary else colors.surfaceContainerHighest)
                }
            }
            if (CardOption.COLOURS in CardDesignSpecs.of(design)?.options.orEmpty()) {
                ButtonColourRows(design, overrides, enabled, onButtonColours, onPickColour, Modifier.padding(horizontal = OPTION_SIDE_INSET))
            }
        }
        CardOption.SOCIALS_STYLE -> SegmentedChoices(
            values = CardDesignSpecs.presetFirst(design, option, CardDesignSpecs.SOCIALS_STYLES),
            selected = CardDesignSpecs.selectedValue(design, option, overrides.valueOf(option)),
            enabled = enabled,
            chipHeight = chipHeight,
            onSelect = { onOption(option, it.takeIf { v -> v != preset }) },
        ) { style ->
            SegmentLabel(stringResource(socialsLabel(style.orEmpty())))
        }
        // A font picker shows each face by setting its own name in it; the name is never cut.
        CardOption.DISPLAY_FONT, CardOption.TEXT_FONT -> SegmentedChoices(
            values = CardDesignSpecs.presetFirst(design, option, CardDesignSpecs.FONTS),
            selected = CardDesignSpecs.selectedValue(design, option, overrides.valueOf(option)),
            enabled = enabled,
            chipHeight = chipHeight,
            connected = false,
            onSelect = { onOption(option, it.takeIf { v -> v != preset }) },
        ) { font ->
            Text(
                text = stringResource(fontLabel(font.orEmpty())),
                style = fontPreviewStyle(font),
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

// When every tool fits it sits still and whole, naming the picked one, with what room is left around that label; otherwise the row scrolls.
@Composable
private fun OptionToolbar(
    tools: List<PanelTool>,
    current: PanelTool,
    onPick: (PanelTool) -> Unit,
    modifier: Modifier = Modifier,
) {
    val count = tools.size
    val labels = tools.map { stringResource(it.label) }
    val descriptions = tools.map { stringResource(it.description) }
    val icons = tools.map { it.icon }
    val pickedIndex = tools.indexOf(current)
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelMedium
    val density = LocalDensity.current
    BoxWithConstraints(modifier = modifier, contentAlignment = Alignment.Center) {
        val widestLabel = with(density) { labels.maxOf { measurer.measure(it, labelStyle).size.width }.toDp() }
        val rowWidth = TOOL_SIZE * (count - 1) + GLYPH_SIZE + TOOL_LABEL_GAP + widestLabel + ButtonGroupDefaults.ConnectedSpaceBetween * (count - 1)
        val fits = rowWidth + TOOL_MIN_PADDING * 2 <= maxWidth
        val padding = if (fits) ((maxWidth - rowWidth) / 2).coerceIn(TOOL_MIN_PADDING, TOOL_PADDING) else TOOL_PADDING
        val tools: @Composable RowScope.() -> Unit = {
            for (index in 0 until count) {
                ToolItem(
                    icon = icons[index],
                    label = labels[index],
                    description = descriptions[index],
                    selected = index == pickedIndex,
                    shapes = connectedButtonShapes(index, count),
                    onClick = { onPick(tools[index]) },
                    padding = padding,
                )
            }
        }
        val arrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween, Alignment.CenterHorizontally)
        if (fits) {
            Row(
                modifier = Modifier.fillMaxWidth().selectableGroup(),
                horizontalArrangement = arrangement,
                verticalAlignment = Alignment.CenterVertically,
                content = tools,
            )
        } else {
            ScrollableChoiceRow(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = OPTION_SIDE_INSET,
                horizontalArrangement = arrangement,
                verticalAlignment = Alignment.CenterVertically,
                content = tools,
            )
        }
    }
}

// Quiet at rest and a tonal pill when picked, so the picked tool never outweighs the step's own action.
@Composable
internal fun quietToggleColors() = FilledTonalToggleButtonDefaults.colors(
    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    checkedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
    checkedContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
)

@Composable
private fun ToolItem(
    icon: ImageVector,
    label: String,
    description: String,
    selected: Boolean,
    shapes: ToggleButtonShapes,
    onClick: () -> Unit,
    padding: Dp,
) {
    val motion = MaterialTheme.motionScheme
    WithTooltip(description) {
        ToggleButton(
            checked = selected,
            onCheckedChange = { onClick() },
            shapes = shapes,
            colors = quietToggleColors(),
            contentPadding = PaddingValues(horizontal = padding),
            modifier = Modifier
                .revealWhenSelected(selected)
                .height(TOOL_SIZE)
                .widthIn(min = TOOL_SIZE)
                .clearAndSetSemantics {
                    contentDescription = description
                    role = Role.Tab
                    this.selected = selected
                    onClick { onClick(); true }
                },
        ) {
            Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(GLYPH_SIZE))
            AnimatedVisibility(
                visible = selected,
                enter = expandHorizontally(motion.fastSpatialSpec()) + fadeIn(motion.fastEffectsSpec()),
                exit = shrinkHorizontally(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(start = TOOL_LABEL_GAP),
                )
            }
        }
    }
}

private val LOOSE_CHOICE_SHAPES = ToggleButtonShapes(
    shape = RoundedCornerShape(12.dp),
    pressedShape = RoundedCornerShape(8.dp),
    checkedShape = CircleShape,
)

/**
 * Pick-one chips. [connected] makes them one M3 connected group (rounded ends, tight inner corners, the checked one springs to a
 * pill); otherwise each is its own pill. Chips are as wide as their content; when they don't fit, the row scrolls under faded edges.
 */
@Composable
private fun SegmentedChoices(
    values: List<String?>,
    selected: String?,
    enabled: Boolean,
    chipHeight: Dp,
    onSelect: (String?) -> Unit,
    connected: Boolean = true,
    minSegmentWidth: Dp = 0.dp,
    description: (@Composable (String?) -> String)? = null,
    horizontalPadding: Dp = 12.dp,
    reveal: Boolean = true,
    content: @Composable RowScope.(String?) -> Unit,
) {
    val spacing = if (connected) ButtonGroupDefaults.ConnectedSpaceBetween else 8.dp
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        // A connected group that fits shares the row out evenly, so it reads as one control rather than loose buttons.
        val even = (maxWidth - OPTION_SIDE_INSET * 2 - spacing * (values.size - 1)) / values.size
        // Wrapped, an even share would cut long names.
        val segmentWidth = if (!connected) 0.dp else if (LocalWrapChoices.current) minSegmentWidth else maxOf(minSegmentWidth, even)
        ScrollableChoiceRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = OPTION_SIDE_INSET,
            horizontalArrangement = Arrangement.spacedBy(spacing),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            values.forEachIndexed { index, value ->
                ChoiceToggle(
                    checked = value == selected,
                    enabled = enabled,
                    shapes = if (connected) connectedButtonShapes(index, values.size) else LOOSE_CHOICE_SHAPES,
                    minWidth = segmentWidth,
                    chipHeight = chipHeight,
                    description = description?.invoke(value),
                    onClick = { onSelect(value) },
                    horizontalPadding = horizontalPadding,
                    reveal = reveal,
                ) { content(value) }
            }
        }
    }
}

@Composable
private fun ChoiceToggle(
    checked: Boolean,
    enabled: Boolean,
    shapes: ToggleButtonShapes,
    minWidth: Dp,
    chipHeight: Dp,
    description: String?,
    onClick: () -> Unit,
    horizontalPadding: Dp = 12.dp,
    reveal: Boolean = true,
    colors: ToggleButtonColors = ToggleButtonDefaults.colors(
        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ),
    content: @Composable RowScope.() -> Unit,
) {
    ToggleButton(
        checked = checked,
        onCheckedChange = { onClick() },
        enabled = enabled,
        shapes = shapes,
        colors = colors,
        contentPadding = PaddingValues(horizontal = horizontalPadding),
        modifier = Modifier
            .then(if (reveal) Modifier.revealWhenSelected(checked) else Modifier)
            .widthIn(min = minWidth)
            .height(chipHeight)
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier),
        content = content,
    )
}

// Its group fits the width, so its choices pass reveal = false: a reveal would scroll the stacked groups instead.
@Composable
private fun LabelledGroup(label: StringResource, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = stringResource(label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = OPTION_SIDE_INSET, end = OPTION_SIDE_INSET),
        )
        content()
    }
}

internal fun showsButtons(design: String, overrides: CardOverrides): Boolean =
    CardDesignSpecs.selectedValue(design, CardOption.BLOCK_STYLE, overrides.valueOf(CardOption.BLOCK_STYLE)) in CardDesignSpecs.BUTTON_PRESENTATIONS

/** How round [corners] are, from square at 0 to pill at 1. */
internal fun buttonCornerShare(corners: String?): Float = when (corners) {
    "square" -> 0f
    "slight" -> 0.3f
    "rounded" -> 0.6f
    else -> 1f
}

@Composable
private fun CornerGlyph(corners: String) {
    val color = LocalContentColor.current
    Canvas(modifier = Modifier.size(GLYPH_SIZE)) {
        val width = 2.dp.toPx()
        val inset = width / 2 + size.minDimension * 0.15f
        val extent = size.minDimension - inset
        val radius = (extent - inset) * buttonCornerShare(corners)
        val path = Path().apply {
            moveTo(inset, extent)
            lineTo(inset, inset + radius)
            if (radius > 0f) arcTo(Rect(inset, inset, inset + radius * 2, inset + radius * 2), 180f, 90f, false)
            lineTo(extent, inset)
        }
        drawPath(path, color, style = Stroke(width, cap = StrokeCap.Round))
    }
}

// [face] is the chip's own colour, so only the shadow outside the button shows.
@Composable
private fun ShadowGlyph(shadow: String, face: Color) {
    val color = LocalContentColor.current
    Canvas(modifier = Modifier.size(BUTTON_GLYPH_WIDTH, BUTTON_GLYPH_HEIGHT + 4.dp)) {
        val body = Size(size.width - 4.dp.toPx(), BUTTON_GLYPH_HEIGHT.toPx() - 2.dp.toPx())
        val radius = CornerRadius(4.dp.toPx())
        val origin = Offset(1.dp.toPx(), 1.dp.toPx())
        fun blur(steps: Int, drop: Float) = repeat(steps) { i ->
            val spread = (i + 1) * 1.dp.toPx()
            drawRoundRect(
                color.copy(alpha = 0.5f / steps),
                topLeft = origin + Offset(-spread / 2, drop - spread / 2 + spread),
                size = Size(body.width + spread, body.height + spread),
                cornerRadius = CornerRadius(radius.x + spread),
            )
        }
        when (shadow) {
            "soft" -> blur(2, 0.5.dp.toPx())
            "strong" -> blur(4, 1.5.dp.toPx())
            "hard" -> drawRoundRect(color, topLeft = origin + Offset(2.5.dp.toPx(), 2.5.dp.toPx()), size = body, cornerRadius = radius)
        }
        drawRoundRect(face, topLeft = origin, size = body, cornerRadius = radius)
        drawRoundRect(color, topLeft = origin, size = body, cornerRadius = radius, style = Stroke(1.5.dp.toPx()))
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

// Each name set in the card's own face (Latin subsets bundled from the web card's fonts), so look-alike names still differ.
@Composable
private fun fontPreviewStyle(font: String?): TextStyle {
    val base = MaterialTheme.typography.titleMedium
    val face = when (font) {
        "montserrat" -> MR.font.montserrat_regular
        "montserrat-alt" -> MR.font.montserrat_alternates_light
        "newsreader" -> MR.font.card_font_newsreader
        "caveat" -> MR.font.card_font_caveat
        "archivo-black" -> MR.font.card_font_archivo_black
        "space-mono" -> MR.font.card_font_space_mono
        else -> return base.copy(lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.Both))
    }
    val font = Font(face)
    val family = remember(font) { FontFamily(font) }
    // Each face has its own ascent; centring the trimmed line keeps every name on the chips' common midline.
    return base.copy(fontFamily = family, lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.Both))
}

@Composable
internal fun InkDot(ink: Color, size: Dp = INK_DOT_SIZE, edge: Color = Color.Transparent) {
    Box(Modifier.size(size).background(ink, CircleShape).border(1.dp, edge, CircleShape))
}

// Plain, patterns, gradients and images under category chips; what the picked one can tune sits in a short row under it.
@Composable
private fun BackgroundRow(
    design: String,
    overrides: CardOverrides,
    enabled: Boolean,
    shared: Map<String, HomebaseImageData>,
    ownPhoto: OwnPhotoUi?,
    onSelect: (String?) -> Unit,
    onBackdrop: (String, CardBackdrop) -> Unit,
    onCustomGradient: () -> Unit,
    onBackgroundColour: (() -> Unit)?,
    onPatternColour: () -> Unit,
    onColourFix: ((ColourFix) -> Unit)?,
    replacedBackdrop: ReplacedBackdrop?,
) {
    val images = shared + listOfNotNull(ownPhoto?.image?.let { CardBackgrounds.OWN to it })
    val colours = overrides.pickedColours(design)
    val ground = Color(hexToArgb(colours.ground!!))
    val ink = Color(hexToArgb(colours.ink!!))
    val selected = CardDesignSpecs.selectedValue(design, CardOption.BACKGROUND, overrides.background)
    val preset = CardBackgrounds.presetFor(design)
    val variants = CardBackgrounds.variantsFor(design)
    val patterns = variants - CardBackgrounds.BACKDROPS.toSet() - CardBackgrounds.NONE
    val saved = overrides.backdrop ?: CardBackdrop()
    // A saved photo stays shown, with its own source, even when that image is missing: the card draws it bare too.
    val ownPicked = selected == CardBackgrounds.PHOTO && saved.source == CardBackgrounds.OWN
    val photo = (shared.keys.firstOrNull() ?: CardBackgrounds.PHOTO.takeIf { selected == CardBackgrounds.PHOTO && !ownPicked })?.let { first ->
        CardBackdrop(source = saved.source.takeUnless { ownPicked } ?: first, dim = saved.dim ?: CardBackgrounds.DEFAULT_DIM)
    }.takeIf { CardBackgrounds.PHOTO in variants }
    val ownBackdrop = CardBackdrop(source = CardBackgrounds.OWN, dim = saved.dim ?: CardBackgrounds.DEFAULT_DIM)
    val wallpaper = wallpaperOf(saved.id).takeIf { selected == CardBackgrounds.WALLPAPER }
    val categories = listOfNotNull(
        BACKGROUND_PLAIN.takeIf { CardBackgrounds.NONE in variants },
        BACKGROUND_PATTERNS.takeIf { patterns.isNotEmpty() },
        BACKGROUND_GRADIENTS.takeIf { CardBackgrounds.GRADIENT in variants },
        BACKGROUND_IMAGES.takeIf { CardBackgrounds.WALLPAPER in variants || photo != null || (ownPhoto != null && CardBackgrounds.PHOTO in variants) },
    )
    // Opens on the current pick's category. Plain has nothing to choose, so it applies on tap; the others only filter.
    var category by remember(design) { mutableStateOf(backgroundCategoryOf(selected).takeIf { it in categories } ?: categories.first()) }
    Column(verticalArrangement = Arrangement.spacedBy(STYLE_ROWS_GAP)) {
        if (categories.size > 1) {
            SegmentedChoices(
                values = categories,
                selected = category,
                enabled = true,
                chipHeight = CATEGORY_GROUP_HEIGHT,
                onSelect = { picked ->
                    category = picked ?: categories.first()
                    if (picked == BACKGROUND_PLAIN && enabled && selected != CardBackgrounds.NONE) onSelect(CardBackgrounds.NONE.takeIf { it != preset })
                },
                horizontalPadding = 4.dp,
                reveal = false,
            ) { Text(stringResource(backgroundCategoryLabel(it)), style = MaterialTheme.typography.labelLarge, maxLines = 1) }
        }
        if (replacedBackdrop != null) Text(
            text = stringResource(replacedBackdrop.note()),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = OPTION_SIDE_INSET),
        )
        // Sized to the open category. Once it holds the applied background, rows a pick reveals hold their room so the card doesn't move.
        Column(verticalArrangement = Arrangement.spacedBy(STYLE_ROWS_GAP)) {
            when (category) {
                BACKGROUND_PLAIN -> onBackgroundColour?.let { BackgroundColourRow(colours.ground, enabled, it) }
                BACKGROUND_GRADIENTS -> GradientSection(design, overrides, selected == CardBackgrounds.GRADIENT, saved, enabled, onBackdrop, onCustomGradient, onColourFix)
                BACKGROUND_PATTERNS -> {
                    BackgroundTiles {
                        patterns.forEach { id ->
                            val picked = selected == id
                            val marks = saved.colour?.takeIf { picked }?.let { Color(hexToArgb(it)) } ?: ink
                            BackgroundTile(id, picked, enabled, ground, marks, stringResource(backgroundLabel(id)), strength = saved.strength.takeIf { picked }, modifier = Modifier.revealWhenSelected(picked)) {
                                onSelect(id.takeIf { it != preset })
                            }
                        }
                    }
                    val tunable = CardBackgrounds.isPattern(selected)
                    if (tunable) Box(Modifier.holdingRoom(selected == preset)) {
                        PatternStrength(saved.strength, CardBackgrounds.defaultStrength(selected), enabled) { onBackdrop(selected!!, saved.copy(strength = it)) }
                    }
                    onBackgroundColour?.let { BackgroundColourRow(colours.ground, enabled, it) }
                    // A statement pattern draws in a shade of the ground, never in a chosen colour.
                    if (tunable && selected !in CardBackgrounds.STATEMENTS) Box(Modifier.holdingRoom(selected == preset)) {
                        ColourRow(stringResource(MR.string.profile_card_pattern_colour), overrides.patternColour(design), enabled, Modifier.padding(horizontal = OPTION_SIDE_INSET), onPatternColour)
                    }
                }
                else -> {
                    BackgroundTiles {
                        if (ownPhoto != null && CardBackgrounds.PHOTO in variants) {
                            OwnPhotoTile(ownPhoto, ownPicked, enabled, ownBackdrop.dim, modifier = Modifier.revealWhenSelected(ownPicked)) {
                                onBackdrop(CardBackgrounds.PHOTO, ownBackdrop)
                            }
                        }
                        if (CardBackgrounds.WALLPAPER in variants) CARD_WALLPAPERS.forEach { option ->
                            val backdrop = option.backdrop(wallpaper?.let { saved.dim })
                            BackdropTile(CardBackgrounds.WALLPAPER, backdrop, emptyMap(), option.id == wallpaper?.id, enabled, stringResource(option.label)) {
                                onBackdrop(CardBackgrounds.WALLPAPER, backdrop)
                            }
                        }
                        if (photo != null) {
                            val picked = selected == CardBackgrounds.PHOTO && !ownPicked
                            BackdropTile(CardBackgrounds.PHOTO, photo, images, picked, enabled, stringResource(backgroundLabel(CardBackgrounds.PHOTO))) {
                                if (!picked) onBackdrop(CardBackgrounds.PHOTO, photo)
                            }
                        }
                    }
                    if (wallpaper != null || ownPicked || (selected == CardBackgrounds.PHOTO && photo != null)) {
                        ScrollableChoiceRow(Modifier.fillMaxWidth(), SWATCH_ROW_INSET, Arrangement.Center, Alignment.CenterVertically) {
                            if (wallpaper != null) DimChoices(CardBackgrounds.WALLPAPER, saved, wallpaper.readableDims, wallpaper.shownDim(saved.dim), wallpaper.veil, wallpaper.ink, emptyMap(), enabled) { onBackdrop(CardBackgrounds.WALLPAPER, it) }
                            else PhotoChoices(if (ownPicked) ownBackdrop else photo!!, images, enabled) { onBackdrop(CardBackgrounds.PHOTO, it) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BackgroundColourRow(ground: String, enabled: Boolean, onClick: () -> Unit) =
    ColourRow(stringResource(MR.string.profile_card_background_colour), ground, enabled, Modifier.padding(horizontal = OPTION_SIDE_INSET), onClick)

@Composable
private fun BackgroundTiles(content: @Composable RowScope.() -> Unit) = ScrollableChoiceRow(
    modifier = Modifier.fillMaxWidth(),
    contentPadding = SWATCH_ROW_INSET,
    horizontalArrangement = Arrangement.spacedBy(BLOCK_TILE_SPACING, Alignment.CenterHorizontally),
    verticalAlignment = Alignment.CenterVertically,
    content = content,
)

@Composable
private fun GradientSection(
    design: String,
    overrides: CardOverrides,
    picked: Boolean,
    saved: CardBackdrop,
    enabled: Boolean,
    onBackdrop: (String, CardBackdrop) -> Unit,
    onCustomColour: () -> Unit,
    onColourFix: ((ColourFix) -> Unit)?,
) {
    val colours = overrides.pickedColours(design)
    val savedPair = saved.from?.let { from -> saved.to?.let { from to it } }.takeIf { picked }
    val custom = savedPair != null && !saved.isPresetGradient()
    val direction = saved.direction ?: CardBackgrounds.DEFAULT_DIRECTION
    val faintness = remember(overrides, design) { overrides.faintness(design) }.takeIf { savedPair != null }
    val faint = faintness != null
    val fix = faintness?.fix?.takeIf { onColourFix != null }
    var mode by remember(design) { mutableStateOf(if (custom) GRADIENT_CUSTOM else GRADIENT_PREMADE) }
    Column(verticalArrangement = Arrangement.spacedBy(STYLE_ROWS_GAP)) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(MR.string.profile_card_gradient_style), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(horizontal = OPTION_SIDE_INSET))
            val styleLabel: @Composable (String) -> String = { stringResource(if (it == GRADIENT_CUSTOM) MR.string.profile_card_style_custom else MR.string.profile_card_gradient_premade) }
            ChoiceTiles(listOf(GRADIENT_CUSTOM, GRADIENT_PREMADE), mode, enabled, styleLabel, showLabel = false, onSelect = { value ->
                mode = value
                if (value == GRADIENT_CUSTOM && !custom) onBackdrop(CardBackgrounds.GRADIENT, overrides.customGradient(design, saved.from.takeIf { picked } ?: colours.ground!!))
            }) {
                Text(styleLabel(it), style = MaterialTheme.typography.labelLarge, maxLines = 1, modifier = Modifier.clearAndSetSemantics {})
            }
        }
        if (mode == GRADIENT_CUSTOM) {
            ColourRow(stringResource(MR.string.profile_card_gradient_colour), saved.from.takeIf { custom } ?: colours.ground!!, enabled, Modifier.padding(horizontal = OPTION_SIDE_INSET), onCustomColour)
            if (faint) Row(Modifier.fillMaxWidth().padding(horizontal = OPTION_SIDE_INSET), verticalAlignment = Alignment.CenterVertically) {
                TooFaint(fix, enabled) { onColourFix?.invoke(it) }
            }
        } else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // The warning shares the label's line, so picking a faint pair doesn't move the card.
            Row(Modifier.fillMaxWidth().heightIn(min = GROUP_TARGET).padding(horizontal = OPTION_SIDE_INSET), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(MR.string.profile_card_background_category_gradient), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                if (faint) TooFaint(fix, enabled) { onColourFix?.invoke(it) }
            }
            ScrollableChoiceRow(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = SWATCH_ROW_INSET,
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val kept = saved.takeIf { picked } ?: CardBackdrop()
                GRADIENTS.forEach { (from, to) ->
                    val backdrop = kept.copy(from = from, to = to, direction = direction, stops = null)
                    GradientSwatch(backdrop, picked && saved.stops == null && saved.gradientStops().sameColours(listOf(from, to)), enabled, onBackdrop)
                }
                MESH_GRADIENTS.forEach { mesh -> GradientSwatch(mesh.backdrop(kept), savedPair != null && saved.isMesh(mesh), enabled, onBackdrop) }
            }
        }
        if (picked) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.padding(horizontal = OPTION_SIDE_INSET)) {
                    Text(stringResource(MR.string.profile_card_gradient_direction), style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(MR.string.profile_card_gradient_direction_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                ChoiceTiles(CardBackgrounds.DIRECTIONS, direction, enabled, { stringResource(directionLabel(it)) }, showLabel = true, onSelect = { onBackdrop(CardBackgrounds.GRADIENT, saved.copy(direction = it)) }) {
                    Icon(directionGlyph(it), contentDescription = null, modifier = Modifier.size(16.dp))
                }
            }
            GradientSwitch(MR.string.profile_card_gradient_animate, MR.string.profile_card_gradient_animate_hint, saved.animate == true, enabled) {
                onBackdrop(CardBackgrounds.GRADIENT, saved.copy(animate = it.takeIf { on -> on }))
            }
            GradientSwitch(MR.string.profile_card_gradient_noise, MR.string.profile_card_gradient_noise_hint, saved.noise == true, enabled) {
                onBackdrop(CardBackgrounds.GRADIENT, saved.copy(noise = it.takeIf { on -> on }))
            }
        }
    }
}

@Composable
private fun TooFaint(fix: ColourFix?, enabled: Boolean, onFix: (ColourFix) -> Unit) {
    val status = stringResource(MR.string.profile_card_colours_too_faint)
    Icon(Icons.Outlined.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
    Spacer(Modifier.width(6.dp))
    Text(status, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.error, maxLines = 1)
    if (fix != null) FixButton(stringResource(fix.label), enabled, status) { onFix(fix) }
}

@Composable
private fun GradientSwatch(backdrop: CardBackdrop, selected: Boolean, enabled: Boolean, onBackdrop: (String, CardBackdrop) -> Unit) = Swatch(
    fill = Color(hexToArgb(backdrop.from!!)),
    selected = selected,
    enabled = enabled,
    description = stringResource(MR.string.profile_card_gradient_swatch, backdrop.from, backdrop.to!!),
    onClick = { onBackdrop(CardBackgrounds.GRADIENT, backdrop) },
) { BackdropPreview(CardBackgrounds.GRADIENT, backdrop, emptyMap()) }

@Composable
private fun GradientSwitch(title: StringResource, hint: StringResource, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = OPTION_SIDE_INSET),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
            Text(stringResource(hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

// Outlined tiles in one row, a glyph over its label; the picked one takes a strong outline.
@Composable
private fun ChoiceTiles(
    values: List<String>,
    selected: String?,
    enabled: Boolean,
    label: @Composable (String) -> String,
    showLabel: Boolean,
    onSelect: (String) -> Unit,
    glyph: @Composable (String) -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(horizontal = OPTION_SIDE_INSET).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        values.forEach { value -> ChoiceTile(label(value), value == selected, enabled, showLabel, { onSelect(value) }) { glyph(value) } }
    }
}

@Composable
private fun RowScope.ChoiceTile(label: String, selected: Boolean, enabled: Boolean, showLabel: Boolean, onClick: () -> Unit, glyph: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(BLOCK_TILE_CORNER)
    val content = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant
    // Glyph beside its label, so a row of them stays one touch target tall.
    Row(
        modifier = Modifier
            .weight(1f)
            .heightIn(min = GROUP_TARGET)
            .clip(shape)
            .background(if (selected) colors.secondaryContainer else colors.surfaceContainerHigh, shape)
            .border(if (selected) 2.dp else 1.dp, if (selected) colors.primary else colors.outlineVariant, shape)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .handCursor(enabled)
            .semantics { contentDescription = label }
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
    ) {
        CompositionLocalProvider(LocalContentColor provides content) { glyph() }
        if (showLabel) Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false, color = content, modifier = Modifier.clearAndSetSemantics {})
    }
}


// Measured but never placed: not drawn, not tappable, not read out, yet its height still counts.
private fun Modifier.holdingRoom(hidden: Boolean): Modifier =
    if (!hidden) this else clearAndSetSemantics {}.layout { measurable, constraints -> measurable.measure(constraints).let { layout(it.width, it.height) {} } }

private const val BACKGROUND_PLAIN = "plain"
private const val BACKGROUND_PATTERNS = "pattern"
private const val GRADIENT_CUSTOM = "custom"
private const val GRADIENT_PREMADE = "premade"
private const val BACKGROUND_GRADIENTS = "gradient"
private const val BACKGROUND_IMAGES = "image"
private val CATEGORY_GROUP_HEIGHT = 40.dp

private fun backgroundCategoryOf(selected: String?): String = when (selected) {
    CardBackgrounds.NONE -> BACKGROUND_PLAIN
    CardBackgrounds.GRADIENT -> BACKGROUND_GRADIENTS
    CardBackgrounds.WALLPAPER, CardBackgrounds.PHOTO -> BACKGROUND_IMAGES
    else -> BACKGROUND_PATTERNS
}

private fun backgroundCategoryLabel(category: String?): StringResource = when (category) {
    BACKGROUND_GRADIENTS -> MR.string.profile_card_background_category_gradient
    BACKGROUND_IMAGES -> MR.string.profile_card_background_category_image
    BACKGROUND_PLAIN -> MR.string.profile_card_background_category_plain
    else -> MR.string.profile_card_background_category_pattern
}

@Composable
private fun BackdropTile(
    kind: String,
    backdrop: CardBackdrop,
    images: Map<String, HomebaseImageData>,
    selected: Boolean,
    enabled: Boolean,
    description: String,
    onClick: () -> Unit,
) = BackgroundTileFrame(selected, enabled, description, onClick, Modifier.revealWhenSelected(selected)) {
    BackdropPreview(kind, backdrop, images)
}

@Composable
private fun PatternStrength(current: Double?, default: Double, enabled: Boolean, onPick: (Double?) -> Unit) {
    val value = current ?: default
    val label = stringResource(MR.string.profile_card_pattern_strength)
    val state = stringResource(MR.string.profile_card_pattern_strength_state, (value * 100).roundToInt())
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = OPTION_SIDE_INSET),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val slider = remember { SliderState(value.toFloat(), trackRange = CardBackgrounds.MIN_STRENGTH.toFloat()..1f) }
        slider.value = value.toFloat()
        Slider(
            state = slider,
            onValueChange = { moved ->
                val picked = CardBackgrounds.roundedStrength(moved.toDouble())
                if (picked != value) onPick(picked.takeIf { it != default })
            },
            enabled = enabled,
            modifier = Modifier.weight(1f).semantics {
                contentDescription = label
                stateDescription = state
            },
        )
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
        val stops = remember(backdrop) { backdrop.gradientStops().map { Color(hexToArgb(it)) } }
        Canvas(Modifier.fillMaxSize()) { drawGradient(stops, backdrop.direction ?: CardBackgrounds.DEFAULT_DIRECTION, mesh = backdrop.stops != null) }
    }
}

@Composable
private fun ChoiceDivider() {
    VerticalDivider(Modifier.padding(horizontal = 6.dp).height(SWATCH_SIZE), color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun PhotoChoices(current: CardBackdrop, images: Map<String, HomebaseImageData>, enabled: Boolean, onPick: (CardBackdrop) -> Unit) {
    if (images.size > 1) {
        images.keys.forEach { source ->
            Swatch(
                fill = Color.Black,
                selected = source == current.source,
                enabled = enabled,
                description = stringResource(
                    when (source) {
                        CardBackgrounds.HEADER -> MR.string.profile_card_photo_source_header
                        CardBackgrounds.OWN -> MR.string.profile_card_own_photo
                        else -> MR.string.profile_card_photo_source_photo
                    },
                ),
                onClick = { onPick(current.copy(source = source)) },
            ) { BackdropPreview(CardBackgrounds.PHOTO, current.copy(source = source), images) }
        }
        ChoiceDivider()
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
) {
    Text(stringResource(MR.string.profile_card_photo_dim), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(end = 12.dp))
    dims.forEach { dim ->
        Swatch(
            fill = veil,
            selected = dim == selected,
            enabled = enabled,
            description = stringResource(dimLabel(dim)),
            onClick = { onPick(current.copy(dim = dim)) },
        ) {
            BackdropPreview(kind, current.copy(dim = dim), images)
            Text(stringResource(MR.string.profile_card_photo_dim_sample), color = ink, style = MaterialTheme.typography.labelLarge)
        }
    }
}

// The card draws "across" left to right in either text direction, so its arrow doesn't mirror.
private fun directionGlyph(direction: String): ImageVector = when (direction) {
    "diagonal" -> Icons.Outlined.SouthEast
    "across" -> Icons.Outlined.East
    "glow" -> Icons.Outlined.FilterTiltShift
    else -> Icons.Outlined.South
}

private fun directionLabel(direction: String): StringResource = when (direction) {
    "diagonal" -> MR.string.profile_card_gradient_diagonal
    "across" -> MR.string.profile_card_gradient_across
    "glow" -> MR.string.profile_card_gradient_glow
    else -> MR.string.profile_card_gradient_down
}

private fun dimLabel(dim: String): StringResource = when (dim) {
    "light" -> MR.string.profile_card_photo_dim_light
    "strong" -> MR.string.profile_card_photo_dim_strong
    else -> MR.string.profile_card_photo_dim_medium
}

// Accents are curated per ground and vanish on the app's own surface, so each is shown on the scheme it is meant for.
@Composable
private fun SwatchRow(design: String, overrides: CardOverrides, enabled: Boolean, onCustom: () -> Unit, onSelect: (String?) -> Unit) {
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
    val preset = CardDesignSpecs.presetAccent(design)
    val saved = selected?.takeIf { s -> accents.none { it.equals(s, ignoreCase = true) } && !s.equals(preset, ignoreCase = true) }
    val values = listOfNotNull(preset) + listOfNotNull(saved) + accents.filterNot { it.equals(preset, ignoreCase = true) }
    ScrollableChoiceRow(modifier = Modifier.fillMaxWidth(), contentPadding = SWATCH_ROW_INSET, horizontalArrangement = Arrangement.Center) {
        Swatch(
            fill = MaterialTheme.colorScheme.surfaceContainerHighest,
            selected = false,
            enabled = enabled,
            description = stringResource(MR.string.profile_card_style_custom),
            role = Role.Button,
            onClick = onCustom,
        ) { Icon(Icons.Outlined.Palette, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp)) }
        values.forEach { hex ->
            val isPreset = hex.equals(preset, ignoreCase = true)
            Swatch(
                fill = ground,
                selected = if (isPreset) selected == null || selected.equals(hex, ignoreCase = true) else selected.equals(hex, ignoreCase = true),
                enabled = enabled,
                description = stringResource(MR.string.profile_card_option_accent_swatch, hex),
                onClick = { onSelect(if (isPreset) null else hex) },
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
    role: Role = Role.RadioButton,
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
            .selectable(selected, interactions, LocalIndication.current, enabled, role, onClick)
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

@Composable
private fun ShapeGlyph(shape: String) {
    val color = LocalContentColor.current
    Canvas(modifier = Modifier.size(GLYPH_SIZE)) {
        drawPortraitShape(shape, color)
    }
}

// The photo drawn at each size in its picked shape, so the size row previews the portrait the shape row below shapes.
@Composable
private fun SizeGlyph(shape: String, size: String) {
    val color = LocalContentColor.current
    val scale = when (size) {
        "small" -> 0.5f
        "large" -> 1f
        else -> 0.72f
    }
    Box(modifier = Modifier.size(GLYPH_SIZE), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.size(GLYPH_SIZE * scale)) {
            drawPortraitShape(shape, color)
        }
    }
}

@Composable
private fun HeaderLayoutGlyph(layout: String) {
    val color = LocalContentColor.current
    Canvas(modifier = Modifier.size(HEADER_GLYPH_SIZE)) {
        val w = size.width
        val h = size.height
        val corner = CornerRadius(w * 0.2f)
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
        val line = h * 0.08f
        drawRoundRect(text, Offset(w * 0.15f, h * 0.66f), Size(w * 0.7f, line), CornerRadius(line / 2))
        drawRoundRect(text, Offset(w * 0.25f, h * 0.82f), Size(w * 0.5f, line), CornerRadius(line / 2))
        drawRoundRect(color, size = size, cornerRadius = corner, style = Stroke(1.dp.toPx()))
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
// A scroll clips to its bounds, so the row leaves room inside it for a tile's shadow and its lift while dragged.
private val BLOCK_LIFT_ROOM = 8.dp

@Composable
private fun BlockOrderRow(order: List<String>, enabled: Boolean, tileHeight: Dp, onChange: (List<String>) -> Unit) {
    val scroll = rememberScrollState()
    Box(modifier = Modifier.fillMaxWidth()) {
        // The list must be a new immutable instance per change: ReorderableRow keys its offsets on the instance.
        ReorderableRow(
            list = order,
            onSettle = { from, to -> if (from != to) onChange(order.toMutableList().apply { add(to, removeAt(from)) }) },
            modifier = Modifier.fillMaxWidth().fadingEdges(scroll).wheelScrollsRow(scroll).horizontalScroll(scroll).padding(horizontal = OPTION_SIDE_INSET, vertical = BLOCK_LIFT_ROOM),
            horizontalArrangement = Arrangement.spacedBy(BLOCK_TILE_SPACING, Alignment.CenterHorizontally),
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

// Scrolls the item picked when its row first shows into view, with some neighbours; a pick made in the row never moves it from under the finger.
@Composable
internal fun Modifier.revealWhenSelected(selected: Boolean): Modifier {
    val requester = remember { BringIntoViewRequester() }
    val pickedAtOpen = remember { selected }
    var width by remember { mutableIntStateOf(0) }
    LaunchedEffect(pickedAtOpen && width > 0) {
        if (pickedAtOpen && width > 0) requester.bringIntoView(Rect(-width * REVEAL_MARGIN, 0f, width * (1 + REVEAL_MARGIN), 1f))
    }
    return bringIntoViewRequester(requester).onSizeChanged { width = it.width }
}

@Composable
internal fun ScrollableChoiceRow(
    modifier: Modifier = Modifier,
    contentPadding: Dp = 0.dp,
    horizontalArrangement: Arrangement.Horizontal = Arrangement.Start,
    verticalAlignment: Alignment.Vertical = Alignment.Top,
    content: @Composable RowScope.() -> Unit,
) {
    if (LocalWrapChoices.current) {
        FlowRow(
            modifier = modifier.padding(horizontal = contentPadding).selectableGroup(),
            horizontalArrangement = horizontalArrangement,
            verticalArrangement = Arrangement.spacedBy(maxOf(horizontalArrangement.spacing, WRAPPED_ROW_GAP)),
            itemVerticalAlignment = verticalAlignment,
            content = content,
        )
        return
    }
    val scroll = rememberScrollState()
    Row(
        modifier = modifier
            .fadingEdges(scroll)
            .wheelScrollsRow(scroll)
            .horizontalScroll(scroll)
            .padding(horizontal = contentPadding)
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

private data class PanelTool(val key: String, val icon: ImageVector, val label: StringResource, val description: StringResource, val options: List<CardOption> = emptyList())

private val LAYOUT_TOOL = PanelTool("design", Icons.Outlined.Dashboard, MR.string.profile_card_tool_layout, MR.string.profile_card_option_layout)
private val THEMES_TOOL = PanelTool("themes", Icons.Outlined.AutoAwesome, MR.string.profile_card_tool_themes, MR.string.profile_card_option_themes)
private val PALETTE_TOOL = PanelTool("presets", Icons.Outlined.Palette, MR.string.profile_card_tool_palette, MR.string.profile_card_option_presets)

// After Palette: Photo (size, with the shape row under it), Background, Style, then the rest one tab each in their usual order.
private val TAB_GROUPS = listOf(
    listOf(CardOption.PORTRAIT_SIZE, CardOption.PORTRAIT_SHAPE, CardOption.HEADER_LAYOUT, CardOption.HEADER_SOURCE),
    listOf(CardOption.BACKGROUND),
    listOf(CardOption.BLOCK_STYLE, CardOption.BUTTON_FILL, CardOption.BUTTON_CORNERS, CardOption.BUTTON_SHADOW),
)


// The tab keeps the size row's name; the header rows still come first, as the card draws them.
private val HEADER_ROWS = setOf(CardOption.HEADER_LAYOUT, CardOption.HEADER_SOURCE)

// The cover and an own photo only where the card can show them; a stored choice always shows.
internal fun bannerSourceChoices(all: List<String?>, coverAvailable: Boolean, ownAvailable: Boolean, stored: String?, imageBackground: Boolean): List<String?> =
    all.filter {
        !(imageBackground && it == CardHeaders.PHOTO) && (it == stored || when (it) {
            CardHeaders.COVER -> coverAvailable
            CardHeaders.OWN -> ownAvailable
            else -> true
        })
    }

// The web draws no banner from the profile photo over an image background, so there it reads as None; the stored value stays for when the background changes.
internal fun bannerSourceShown(source: String?, imageBackground: Boolean): String? =
    if (imageBackground && source == CardHeaders.PHOTO) CardHeaders.NONE else source

// A hero draws no portrait to size or shape.
private fun CardOverrides.showsRow(option: CardOption, design: String): Boolean = when (option) {
    CardOption.HEADER_SOURCE -> header != null || design in CardDesign.BANNER_DESIGNS
    CardOption.PORTRAIT_SIZE, CardOption.PORTRAIT_SHAPE -> header?.layout != CardHeaders.HERO
    else -> true
}

private fun headerLayoutLabel(layout: String): StringResource = when (layout) {
    CardHeaders.HERO -> MR.string.profile_card_header_hero
    CardHeaders.BANNER -> MR.string.profile_card_header_banner
    else -> MR.string.profile_card_header_classic
}

@Composable
private fun OwnPhotoLead(own: OwnPhotoUi) {
    val lead = Modifier.size(18.dp)
    when {
        own.uploading -> CircularProgressIndicator(modifier = lead, strokeWidth = 2.dp, color = LocalContentColor.current)
        !own.uploaded -> Icon(Icons.Outlined.AddPhotoAlternate, contentDescription = null, modifier = lead)
        own.image != null -> HomebaseImage(imageData = own.image, modifier = lead.clip(CircleShape), contentScale = ContentScale.Crop)
        else -> return
    }
    Spacer(Modifier.width(SIZE_GLYPH_GAP))
}

private fun headerSourceLabel(source: String, ownUploaded: Boolean): StringResource = when (source) {
    CardHeaders.COVER -> MR.string.profile_card_header_source_cover
    CardHeaders.NONE -> MR.string.profile_card_header_source_none
    CardHeaders.OWN -> if (ownUploaded) MR.string.profile_card_background_photo else MR.string.profile_card_own_photo_upload
    else -> MR.string.profile_card_header_source_photo
}

private fun optionLabel(option: CardOption): StringResource = when (option) {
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
    CardOption.BLOCK_STYLE, CardOption.BUTTON_FILL, CardOption.BUTTON_CORNERS, CardOption.BUTTON_SHADOW -> MR.string.profile_card_option_block_style
}

private fun toolLabel(option: CardOption): StringResource = when (option) {
    CardOption.COLOURS -> MR.string.profile_card_option_colours
    CardOption.BACKGROUND -> MR.string.profile_card_tool_background
    CardOption.ACCENT -> MR.string.profile_card_tool_accent
    CardOption.DISPLAY_FONT -> MR.string.profile_card_tool_heading
    CardOption.TEXT_FONT -> MR.string.profile_card_tool_body
    CardOption.PORTRAIT_SHAPE -> MR.string.profile_card_tool_portrait
    CardOption.PORTRAIT_SIZE, CardOption.HEADER_LAYOUT, CardOption.HEADER_SOURCE -> MR.string.profile_card_tool_photo
    CardOption.SOCIALS_STYLE -> MR.string.profile_card_tool_socials
    CardOption.BLOCK_ORDER -> MR.string.profile_card_tool_order
    CardOption.BLOCK_STYLE, CardOption.BUTTON_FILL, CardOption.BUTTON_CORNERS, CardOption.BUTTON_SHADOW -> MR.string.profile_card_tool_style
}

private fun optionIcon(option: CardOption): ImageVector = when (option) {
    CardOption.COLOURS -> Icons.Outlined.Palette
    CardOption.BACKGROUND -> Icons.Outlined.Texture
    CardOption.ACCENT -> Icons.Outlined.Colorize
    CardOption.DISPLAY_FONT -> Icons.Outlined.Title
    CardOption.TEXT_FONT -> Icons.Outlined.FormatSize
    CardOption.PORTRAIT_SHAPE, CardOption.PORTRAIT_SIZE, CardOption.HEADER_LAYOUT, CardOption.HEADER_SOURCE -> Icons.Outlined.AccountCircle
    CardOption.SOCIALS_STYLE -> Icons.Outlined.AlternateEmail
    CardOption.BLOCK_ORDER -> Icons.Outlined.ViewAgenda
    CardOption.BLOCK_STYLE, CardOption.BUTTON_FILL, CardOption.BUTTON_CORNERS, CardOption.BUTTON_SHADOW -> Icons.Outlined.Style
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

private fun buttonFillLabel(fill: String): StringResource = when (fill) {
    "glass" -> MR.string.profile_card_button_fill_glass
    "outline" -> MR.string.profile_card_button_fill_outline
    else -> MR.string.profile_card_button_fill_solid
}

private fun buttonCornersLabel(corners: String): StringResource = when (corners) {
    "square" -> MR.string.profile_card_button_corners_square
    "slight" -> MR.string.profile_card_button_corners_slight
    "rounded" -> MR.string.profile_card_button_corners_rounded
    else -> MR.string.profile_card_button_corners_pill
}

private fun buttonShadowLabel(shadow: String): StringResource = when (shadow) {
    "soft" -> MR.string.profile_card_button_shadow_soft
    "strong" -> MR.string.profile_card_button_shadow_strong
    "hard" -> MR.string.profile_card_button_shadow_hard
    else -> MR.string.profile_card_button_shadow_none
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
    "fern" -> MR.string.profile_card_colours_fern
    "amber" -> MR.string.profile_card_colours_amber
    "press" -> MR.string.profile_card_colours_press
    "runway" -> MR.string.profile_card_colours_runway
    "redeye" -> MR.string.profile_card_colours_redeye
    "archive" -> MR.string.profile_card_colours_archive
    "folio" -> MR.string.profile_card_colours_folio
    "ember" -> MR.string.profile_card_colours_ember
    "vellum" -> MR.string.profile_card_colours_vellum
    "noir" -> MR.string.profile_card_colours_noir
    "matcha" -> MR.string.profile_card_colours_matcha
    "custard" -> MR.string.profile_card_colours_custard
    "nori" -> MR.string.profile_card_colours_nori
    "sesame" -> MR.string.profile_card_colours_sesame
    "evening" -> MR.string.profile_card_colours_evening
    "blossom" -> MR.string.profile_card_colours_blossom
    "morning" -> MR.string.profile_card_colours_morning
    "claret" -> MR.string.profile_card_colours_claret
    "gloss" -> MR.string.profile_card_colours_gloss
    "lagoon" -> MR.string.profile_card_colours_lagoon
    "sunrise" -> MR.string.profile_card_colours_sunrise
    "altitude" -> MR.string.profile_card_colours_altitude
    "tarmac" -> MR.string.profile_card_colours_tarmac
    "manila" -> MR.string.profile_card_colours_manila
    "memo" -> MR.string.profile_card_colours_memo
    "cabinet" -> MR.string.profile_card_colours_cabinet
    "drawer" -> MR.string.profile_card_colours_drawer
    "cloth" -> MR.string.profile_card_colours_cloth
    "parchment" -> MR.string.profile_card_colours_parchment
    "indigo" -> MR.string.profile_card_colours_indigo
    "binding" -> MR.string.profile_card_colours_binding
    "petal" -> MR.string.profile_card_colours_petal
    "wisteria" -> MR.string.profile_card_colours_wisteria
    "velour" -> MR.string.profile_card_colours_velour
    "pewter" -> MR.string.profile_card_colours_pewter
    else -> MR.string.profile_card_colours_midnight
}
