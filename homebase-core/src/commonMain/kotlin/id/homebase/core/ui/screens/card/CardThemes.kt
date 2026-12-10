package id.homebase.core.ui.screens.card

import androidx.compose.ui.graphics.Color
import id.homebase.resources.MR
import id.homebase.resources.profile_card_theme_aurora
import id.homebase.resources.profile_card_theme_blueprint
import id.homebase.resources.profile_card_theme_broadsheet
import id.homebase.resources.profile_card_theme_candy
import id.homebase.resources.profile_card_theme_citrus
import id.homebase.resources.profile_card_theme_forest
import id.homebase.resources.profile_card_theme_lantern
import id.homebase.resources.profile_card_theme_linen
import id.homebase.resources.profile_card_theme_noir
import id.homebase.resources.profile_card_theme_scrapbook
import id.homebase.resources.profile_card_theme_seaside
import id.homebase.resources.profile_card_theme_spotlight
import id.homebase.resources.profile_card_theme_sunset
import id.homebase.resources.profile_card_theme_terminal
import id.homebase.resources.profile_card_theme_velvet
import kotlin.random.Random
import org.jetbrains.compose.resources.StringResource

// Applying one keeps the card's fields, socials and section order.
internal data class CardTheme(val id: String, val label: StringResource, val design: String, val overrides: CardOverrides)

private fun theme(
    id: String,
    label: StringResource,
    design: String,
    palette: CardPalette?,
    fonts: Pair<String, String>,
    background: String? = null,
    backdrop: CardBackdrop? = null,
    buttons: CardButtons? = null,
    blockStyle: String? = null,
    portraitShape: String? = null,
    header: String? = null,
): CardTheme {
    val spec = CardDesignSpecs.of(design)!!
    val overrides = CardOverrides(
        palette = palette,
        type = CardTypeface(display = fonts.first, text = fonts.second),
        portraits = portraitShape?.let { shape -> List(maxOf(spec.portraitSlots, 1)) { if (it == 0) CardPortrait(shape = shape) else CardPortrait() } },
        background = background,
        backdrop = backdrop,
        buttons = buttons,
        header = CardHeader.of(header, null),
    )
    return CardTheme(id, label, design, overrides.with(CardOption.BLOCK_STYLE, blockStyle, spec.presetOrder, design))
}

private fun palette(ground: String, ink: String, muted: String, surface: String, surfaceInk: String, accent: String? = null) =
    CardPalette(ground = ground, ink = ink, muted = muted, accent = accent, surface = surface, surfaceInk = surfaceInk)

private fun scheme(design: String, id: String, accent: String? = null): CardPalette =
    CardDesignSpecs.of(design)!!.schemes.first { it.id == id }.applyTo(null).copy(accent = accent)

internal val CARD_THEMES: List<CardTheme> = listOf(
    theme(
        "sunset", MR.string.profile_card_theme_sunset, CardDesign.LINKS,
        palette("#C2185B", "#FFFFFF", "#FFE3EA", "#FFFFFF", "#6A1B9A", accent = "#FFE08A"), "montserrat-alt" to "montserrat",
        CardBackgrounds.GRADIENT, CardBackdrop(from = "#6A1B9A", to = "#C2185B", direction = "diagonal"),
        CardButtons("solid", "pill", "soft"), blockStyle = "label",
    ),
    theme(
        "aurora", MR.string.profile_card_theme_aurora, CardDesign.LINKS,
        palette("#0E1A3A", "#FFFFFF", "#C8D2F0", "#FFFFFF", "#0E1A3A", accent = "#7FD4E8"), "montserrat" to "montserrat",
        CardBackgrounds.GRADIENT, CardBackdrop(from = "#2A4FA8", to = "#05091A", direction = "glow"),
        CardButtons("glass", "rounded", "none"), blockStyle = "label",
    ),
    theme(
        "spotlight", MR.string.profile_card_theme_spotlight, CardDesign.LINKS,
        null, "archivo-black" to "montserrat",
        CardBackgrounds.PHOTO, CardBackdrop(source = CardBackgrounds.PHOTO, dim = "strong"),
        CardButtons("glass", "pill", "none"), blockStyle = "label", header = CardHeaders.HERO,
    ),
    theme(
        "citrus", MR.string.profile_card_theme_citrus, CardDesign.LINKS,
        palette("#D8EE9A", "#111111", "#3A4220", "#FFFFFF", "#111111", accent = "#2E6B4A"), "archivo-black" to "space-mono",
        "dots", CardBackdrop(strength = "medium"), CardButtons("solid", "square", "hard"), blockStyle = "label", portraitShape = "square",
    ),
    theme(
        "linen", MR.string.profile_card_theme_linen, CardDesign.LINKS,
        palette("#F4F1EA", "#1C1B19", "#5E5A52", "#F4F1EA", "#1C1B19", accent = "#B4553A"), "newsreader" to "newsreader",
        CardBackgrounds.NONE, buttons = CardButtons("outline", "slight", "none"), blockStyle = "label",
    ),
    theme(
        "forest", MR.string.profile_card_theme_forest, CardDesign.BOARD,
        scheme(CardDesign.BOARD, "forest", accent = "#F2B84B"), "newsreader" to "montserrat",
        "waves", CardBackdrop(strength = "subtle"), CardButtons("solid", "rounded", "soft"),
    ),
    theme(
        "blueprint", MR.string.profile_card_theme_blueprint, CardDesign.BOARD,
        palette("#12355B", "#EAF2FB", "#A3BBD4", "#1E4A78", "#EAF2FB", accent = "#F2B84B"), "space-mono" to "space-mono",
        "grid", CardBackdrop(strength = "medium"), CardButtons("outline", "square", "none"), portraitShape = "square", header = CardHeaders.BANNER,
    ),
    theme(
        "candy", MR.string.profile_card_theme_candy, CardDesign.BOARD,
        palette("#F7C6D6", "#4A1820", "#6E2F3A", "#FFFFFF", "#4A1820", accent = "#B02A47"), "caveat" to "montserrat",
        CardBackgrounds.GRADIENT, CardBackdrop(from = "#FBD3C4", to = "#F6B6CF", direction = "down"),
        CardButtons("solid", "pill", "soft"), blockStyle = "button",
    ),
    theme(
        "scrapbook", MR.string.profile_card_theme_scrapbook, CardDesign.COLLAGE,
        scheme(CardDesign.COLLAGE, "kraft", accent = "#6B2A14"), "caveat" to "montserrat",
        buttons = CardButtons("solid", "slight", "hard"),
    ),
    theme(
        "seaside", MR.string.profile_card_theme_seaside, CardDesign.COLLAGE,
        scheme(CardDesign.COLLAGE, "mist", accent = "#2E6FB5"), "newsreader" to "montserrat",
        "waves", CardBackdrop(strength = "medium"), CardButtons("solid", "rounded", "soft"), portraitShape = "rounded",
    ),
    theme(
        "lantern", MR.string.profile_card_theme_lantern, CardDesign.COLLAGE,
        scheme(CardDesign.COLLAGE, "night", accent = "#F2B84B"), "caveat" to "montserrat",
        "confetti", CardBackdrop(strength = "subtle"), CardButtons("glass", "pill", "none"),
    ),
    theme(
        "terminal", MR.string.profile_card_theme_terminal, CardDesign.DOSSIER,
        scheme(CardDesign.DOSSIER, "moss", accent = "#6BCB77"), "space-mono" to "space-mono",
        "grid", CardBackdrop(strength = "subtle"), CardButtons("outline", "square", "none"), blockStyle = "boxed",
    ),
    theme(
        "broadsheet", MR.string.profile_card_theme_broadsheet, CardDesign.DOSSIER,
        scheme(CardDesign.DOSSIER, "paper", accent = "#B4553A"), "newsreader" to "newsreader",
        "lines", CardBackdrop(strength = "subtle"), CardButtons("solid", "square", "hard"), blockStyle = "boxed",
    ),
    theme(
        "noir", MR.string.profile_card_theme_noir, CardDesign.POSTER,
        scheme(CardDesign.POSTER, "slate"), "archivo-black" to "montserrat",
        buttons = CardButtons("outline", "pill", "none"), blockStyle = "button",
    ),
    theme("velvet", MR.string.profile_card_theme_velvet, CardDesign.POSTER, scheme(CardDesign.POSTER, "wine"), "newsreader" to "newsreader"),
)

internal fun CardOverrides.withTheme(theme: CardTheme): CardOverrides =
    theme.overrides.copy(fields = fields, socials = socials).let { if (blocks == null) it else it.withBlockOrder(blockOrder()) }.prunedFor(theme.design)

internal val CardTheme.needsPhoto: Boolean get() = overrides.background == CardBackgrounds.PHOTO || overrides.header?.layout == CardHeaders.HERO

internal fun CardOverrides.isTheme(theme: CardTheme, design: String): Boolean = design == theme.design && withTheme(theme) == this

// A photo backdrop brings its own readable palette (odin-js PHOTO_PALETTE).
internal fun CardOverrides.isReadable(design: String): Boolean {
    val spec = CardDesignSpecs.of(design) ?: return false
    if (background == CardBackgrounds.PHOTO) return true
    val colours = pickedColours(design)
    val grounds = if (background == CardBackgrounds.GRADIENT) listOfNotNull(backdrop?.from, backdrop?.to) else listOf(colours.ground!!)
    val accent = (palette?.accent ?: spec.accent).takeIf { CardOption.ACCENT in spec.options && it.isNotEmpty() }
    val muted = palette?.muted
    return grounds.all { ground ->
        contrastRatio(colours.ink!!, ground) >= READABLE_CONTRAST &&
            (muted == null || contrastRatio(muted, ground) >= READABLE_CONTRAST) &&
            (accent == null || contrastRatio(accent, ground) >= ACCENT_CONTRAST)
    } && contrastRatio(colours.surfaceInk!!, colours.surface!!) >= READABLE_CONTRAST
}

private val FONT_PAIRS = listOf(
    "montserrat-alt" to "montserrat",
    "montserrat" to "montserrat",
    "newsreader" to "newsreader",
    "newsreader" to "montserrat",
    "archivo-black" to "montserrat",
    "archivo-black" to "space-mono",
    "space-mono" to "space-mono",
    "caveat" to "montserrat",
)

private const val SHUFFLE_TRIES = 50

// A bold pattern runs through the writing, so only a theme picks it.
private val SHUFFLE_STRENGTHS = CardBackgrounds.STRENGTHS - "bold"

// The card's fields, socials and section order stay.
internal fun CardOverrides.shuffled(design: String, random: Random = Random): CardOverrides {
    val spec = CardDesignSpecs.of(design) ?: return this
    fun has(option: CardOption) = option in spec.options
    // A photo backdrop and a hero are left out: the card may have no photo to show.
    // A preset's own art (Collage's speckle) isn't a value the web accepts back.
    val backgrounds = CardBackgrounds.variantsFor(design).filter { CardBackgrounds.known(it) != null } - CardBackgrounds.PHOTO
    repeat(SHUFFLE_TRIES) {
        var next = CardOverrides(fields = fields, socials = socials, blocks = blocks)
        if (has(CardOption.COLOURS)) {
            val scheme = spec.schemes.random(random)
            next = next.with(CardOption.COLOURS, scheme.ground, design = design)
            if (has(CardOption.ACCENT)) next = next.with(CardOption.ACCENT, scheme.accents.random(random))
        }
        if (has(CardOption.BACKGROUND)) {
            val kind = backgrounds.random(random)
            next = when {
                kind == CardBackgrounds.GRADIENT -> {
                    val colours = next.pickedColours(design)
                    val accent = (next.palette?.accent ?: spec.accent).takeIf { it.isNotEmpty() }?.let { Color(hexToArgb(it)) }
                    val gradient = gradientsReadableWith(Color(hexToArgb(colours.ink!!)), accent).randomOrNull(random)
                    if (gradient == null) next.with(CardOption.BACKGROUND, CardBackgrounds.NONE)
                    else next.withBackdrop(kind, CardBackdrop(from = gradient.first, to = gradient.second, direction = CardBackgrounds.DIRECTIONS.random(random)))
                }
                CardBackgrounds.isPattern(kind) -> next.withBackdrop(kind, CardBackdrop(strength = SHUFFLE_STRENGTHS.random(random)))
                else -> next.with(CardOption.BACKGROUND, kind)
            }
        }
        val (display, text) = FONT_PAIRS.random(random)
        next = next.with(CardOption.DISPLAY_FONT, display).with(CardOption.TEXT_FONT, text)
        if (has(CardOption.PORTRAIT_SHAPE)) next = next.with(CardOption.PORTRAIT_SHAPE, CardDesignSpecs.PORTRAIT_SHAPES.random(random))
        if (has(CardOption.HEADER_LAYOUT)) next = next.with(CardOption.HEADER_LAYOUT, (CardHeaders.LAYOUTS - CardHeaders.HERO).random(random))
        if (has(CardOption.BLOCK_STYLE)) next = next.with(CardOption.BLOCK_STYLE, CardDesignSpecs.BUTTON_PRESENTATIONS.random(random), spec.presetOrder, design)
        next = next.with(CardOption.BUTTON_FILL, CardDesignSpecs.BUTTON_FILLS.random(random))
            .with(CardOption.BUTTON_CORNERS, CardDesignSpecs.BUTTON_CORNERS.random(random))
            .with(CardOption.BUTTON_SHADOW, CardDesignSpecs.BUTTON_SHADOWS.random(random))
            .prunedFor(design)
        if (next != this && next.isReadable(design)) return next
    }
    return this
}
