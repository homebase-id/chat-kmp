package id.homebase.core.ui.screens.card

import androidx.compose.ui.graphics.Color
import id.homebase.resources.MR
import id.homebase.resources.profile_card_theme_aurora
import id.homebase.resources.profile_card_theme_blueprint
import id.homebase.resources.profile_card_theme_broadsheet
import id.homebase.resources.profile_card_theme_clay
import id.homebase.resources.profile_card_theme_cloud
import id.homebase.resources.profile_card_theme_concrete
import id.homebase.resources.profile_card_theme_court
import id.homebase.resources.profile_card_theme_dusk
import id.homebase.resources.profile_card_theme_jungle
import id.homebase.resources.profile_card_theme_lantern
import id.homebase.resources.profile_card_theme_neon
import id.homebase.resources.profile_card_theme_orchard
import id.homebase.resources.profile_card_theme_paper
import id.homebase.resources.profile_card_theme_pastel
import id.homebase.resources.profile_card_theme_pastry
import id.homebase.resources.profile_card_theme_pitch
import id.homebase.resources.profile_card_theme_poolside
import id.homebase.resources.profile_card_theme_ridge
import id.homebase.resources.profile_card_theme_scrapbook
import id.homebase.resources.profile_card_theme_track
import id.homebase.resources.profile_card_theme_velvet
import id.homebase.resources.profile_card_theme_lunchbox
import id.homebase.resources.profile_card_theme_headline
import id.homebase.resources.profile_card_theme_departure
import id.homebase.resources.profile_card_theme_ledger
import id.homebase.resources.profile_card_theme_bookshelf
import id.homebase.resources.profile_card_theme_signet
import kotlin.random.Random
import org.jetbrains.compose.resources.StringResource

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

private fun wallpaper(id: String, dim: String) = wallpaperOf(id)!!.backdrop(dim)

private fun scheme(design: String, id: String, accent: String? = null): CardPalette =
    CardDesignSpecs.of(design)!!.schemes.first { it.id == id }.applyTo(null).copy(accent = accent)

internal val CARD_THEMES: List<CardTheme> = listOf(
    theme(
        "orchard", MR.string.profile_card_theme_orchard, CardDesign.LINKS,
        palette("#5F6B4B", "#FFFFFF", "#E6EADB", "#DCDBD1", "#1F2416", accent = "#F2D27A"), "montserrat" to "montserrat",
        CardBackgrounds.NONE, null, CardButtons("solid", "pill", "none"), blockStyle = "label",
    ),
    theme(
        "poolside", MR.string.profile_card_theme_poolside, CardDesign.LINKS,
        palette("#1E5660", "#FFFFFF", "#DDEFF0", "#FFFFFF", "#141414"), "montserrat-alt" to "montserrat",
        CardBackgrounds.WALLPAPER, wallpaper("pool", "medium"), CardButtons("solid", "pill", "soft"), blockStyle = "label",
    ),
    theme(
        "clay", MR.string.profile_card_theme_clay, CardDesign.LINKS,
        palette("#4A3D36", "#FFFFFF", "#E8DDD6", "#E9A983", "#3A1F12", accent = "#E9A983"), "montserrat-alt" to "montserrat",
        CardBackgrounds.WALLPAPER, wallpaper("dunes", "light"), CardButtons("solid", "square", "none"), blockStyle = "label",
    ),
    theme(
        "track", MR.string.profile_card_theme_track, CardDesign.LINKS,
        palette("#1A56B8", "#FFFFFF", "#DCE6FA", "#FFFFFF", "#0E2A5C", accent = "#FFFFFF"), "montserrat-alt" to "montserrat",
        "lines", CardBackdrop(strength = 1.0), CardButtons("solid", "square", "none"), blockStyle = "label",
    ),
    theme(
        "concrete", MR.string.profile_card_theme_concrete, CardDesign.LINKS,
        palette("#3C3C3C", "#FFFFFF", "#E2E2E2", "#FFFFFF", "#141414"), "montserrat" to "montserrat",
        CardBackgrounds.WALLPAPER, wallpaper("concrete", "medium"), CardButtons("solid", "rounded", "none"), blockStyle = "label",
    ),
    theme(
        "pastry", MR.string.profile_card_theme_pastry, CardDesign.LINKS,
        palette("#9A4A26", "#FFFFFF", "#FBE3D2", "#FBEBDD", "#B3261E", accent = "#FFD6A5"), "montserrat" to "montserrat",
        CardBackgrounds.GRADIENT, CardBackdrop(from = "#A04E28", to = "#7A3418", direction = "diagonal"), CardButtons("solid", "slight", "soft"), blockStyle = "label",
    ),
    theme(
        "paper", MR.string.profile_card_theme_paper, CardDesign.LINKS,
        palette("#E9E8E4", "#111111", "#4A4A46", "#FFFFFF", "#111111", accent = "#111111"), "newsreader" to "newsreader",
        CardBackgrounds.WALLPAPER, wallpaper("paper", "light"), CardButtons("solid", "square", "soft"), blockStyle = "label",
    ),
    theme(
        "dusk", MR.string.profile_card_theme_dusk, CardDesign.LINKS,
        palette("#7A3A6A", "#FFFFFF", "#F3DDE8", "#FFFFFF", "#1F2E3A", accent = "#FFD6A5"), "montserrat-alt" to "montserrat",
        CardBackgrounds.WALLPAPER, wallpaper("sunset", "medium"), CardButtons("solid", "pill", "none"), blockStyle = "label",
    ),
    theme(
        "court", MR.string.profile_card_theme_court, CardDesign.LINKS,
        palette("#1268AE", "#FFFFFF", "#DDEBF7", "#FFFFFF", "#0B3A5C", accent = "#FFD27A"), "montserrat-alt" to "montserrat",
        "rings", CardBackdrop(strength = 0.3), CardButtons("solid", "pill", "soft"), blockStyle = "label",
    ),
    theme(
        "neon", MR.string.profile_card_theme_neon, CardDesign.LINKS,
        palette("#2A0F4A", "#FFFFFF", "#E8D8F2", "#B84A28", "#FFFFFF", accent = "#FF9A6B"), "montserrat-alt" to "montserrat",
        CardBackgrounds.WALLPAPER, wallpaper("bridge", "light"), CardButtons("solid", "slight", "none"), blockStyle = "label",
    ),
    theme(
        "jungle", MR.string.profile_card_theme_jungle, CardDesign.LINKS,
        palette("#2B751C", "#FFFFFF", "#E6F3E0", "#FFFFFF", "#1B3A12", accent = "#D8F26B"), "newsreader" to "newsreader",
        CardBackgrounds.WALLPAPER, wallpaper("palms", "medium"), CardButtons("solid", "square", "none"), blockStyle = "label",
    ),
    theme(
        "cloud", MR.string.profile_card_theme_cloud, CardDesign.LINKS,
        palette("#F5F7FD", "#2F3FB0", "#4A56A8", "#F5F7FD", "#2F3FB0", accent = "#2F3FB0"), "montserrat" to "montserrat",
        "contours", CardBackdrop(strength = 0.3), CardButtons("outline", "pill", "none"), blockStyle = "label",
    ),
    theme(
        "pastel", MR.string.profile_card_theme_pastel, CardDesign.LINKS,
        palette("#DCCFD8", "#141414", "#3A3A3A", "#FFFFFF", "#141414", accent = "#3A55A0"), "montserrat" to "montserrat",
        CardBackgrounds.WALLPAPER, wallpaper("pastel", "light"), CardButtons("solid", "slight", "hard"), blockStyle = "label",
    ),
    theme(
        "ridge", MR.string.profile_card_theme_ridge, CardDesign.LINKS,
        null, "space-mono" to "space-mono",
        CardBackgrounds.WALLPAPER, wallpaper("ridge", "medium"), CardButtons("glass", "pill", "none"), blockStyle = "label",
    ),
    theme(
        "aurora", MR.string.profile_card_theme_aurora, CardDesign.LINKS,
        palette("#2A1F8A", "#FFFFFF", "#DCD4F2", "#FF8A1F", "#2A1050", accent = "#FF8A1F"), "space-mono" to "montserrat",
        CardBackgrounds.WALLPAPER, wallpaper("ember", "light"), CardButtons("solid", "pill", "none"), blockStyle = "label",
    ),
    theme(
        "pitch", MR.string.profile_card_theme_pitch, CardDesign.LINKS,
        palette("#1E4A2C", "#FFFFFF", "#CFE0D4", "#EDEDED", "#111111", accent = "#9BE3B8"), "montserrat-alt" to "montserrat",
        CardBackgrounds.WALLPAPER, wallpaper("grass", "strong"), CardButtons("solid", "pill", "none"), blockStyle = "label",
    ),
    theme(
        "blueprint", MR.string.profile_card_theme_blueprint, CardDesign.BOARD,
        palette("#12365B", "#EAF2FB", "#A3BBD4", "#1E4A78", "#EAF2FB", accent = "#F2B84B"), "space-mono" to "space-mono",
        "grid", CardBackdrop(strength = 0.6), CardButtons("outline", "square", "none"), portraitShape = "square", header = CardHeaders.BANNER,
    ),
    theme(
        "scrapbook", MR.string.profile_card_theme_scrapbook, CardDesign.COLLAGE,
        scheme(CardDesign.COLLAGE, "kraft", accent = "#6B2A14"), "caveat" to "montserrat",
        buttons = CardButtons("solid", "slight", "hard"),
    ),
    theme(
        "lantern", MR.string.profile_card_theme_lantern, CardDesign.COLLAGE,
        scheme(CardDesign.COLLAGE, "night", accent = "#F2B84B").copy(surface = "#3A332C", surfaceInk = "#F0E8DC"), "caveat" to "montserrat",
        "confetti", CardBackdrop(strength = 0.3), CardButtons("glass", "pill", "none"),
    ),
    theme(
        "broadsheet", MR.string.profile_card_theme_broadsheet, CardDesign.DOSSIER,
        scheme(CardDesign.DOSSIER, "paper", accent = "#B4553A"), "newsreader" to "newsreader",
        "lines", CardBackdrop(strength = 0.3), CardButtons("solid", "square", "hard"), blockStyle = "boxed",
    ),
    theme("velvet", MR.string.profile_card_theme_velvet, CardDesign.POSTER, scheme(CardDesign.POSTER, "wine"), "newsreader" to "newsreader"),
    theme("lunchbox", MR.string.profile_card_theme_lunchbox, CardDesign.BENTO, scheme(CardDesign.BENTO, "amber", accent = "#E8B04B"), "montserrat-alt" to "montserrat"),
    theme("headline", MR.string.profile_card_theme_headline, CardDesign.COVER, scheme(CardDesign.COVER, "evening", accent = "#F2C14E"), "archivo-black" to "newsreader"),
    theme("departure", MR.string.profile_card_theme_departure, CardDesign.PASS, scheme(CardDesign.PASS, "redeye", accent = "#7FD4C1"), "montserrat" to "montserrat"),
    theme("ledger", MR.string.profile_card_theme_ledger, CardDesign.TABS, scheme(CardDesign.TABS, "archive", accent = "#9BD17A"), "montserrat-alt" to "montserrat"),
    theme("bookshelf", MR.string.profile_card_theme_bookshelf, CardDesign.SPINE, scheme(CardDesign.SPINE, "ember", accent = "#E36A3D"), "montserrat" to "montserrat"),
    theme("signet", MR.string.profile_card_theme_signet, CardDesign.MONO, scheme(CardDesign.MONO, "noir", accent = "#C9A96E"), "newsreader" to "montserrat"),
)

internal fun CardOverrides.withTheme(theme: CardTheme, design: String): CardOverrides {
    val presetOrder = CardDesignSpecs.of(design)?.presetOrder ?: CardDesignSpecs.ORDERED_KINDS
    val themed = theme.overrides.copy(fields = fields, socials = socials, blocks = null, ownPhoto = ownPhoto)
        .with(CardOption.BLOCK_STYLE, theme.overrides.valueOf(CardOption.BLOCK_STYLE), presetOrder, design)
        .with(CardOption.PORTRAIT_SIZE, valueOf(CardOption.PORTRAIT_SIZE))
        .with(CardOption.HEADER_SOURCE, header?.source, presetOrder, design)
        .let { if (blocks == null) it else it.withBlockOrder(blockOrder()) }.prunedFor(design)
        .let { if (showsButtons(design, it)) it else it.copy(buttons = null) }
    return themed.readableOn(design)
}

/** This look, or without its colours, then without its background, whichever first reads on [design]. */
internal fun CardOverrides.readableOn(design: String): CardOverrides {
    val plainColours = copy(palette = null)
    return listOf(this, plainColours, plainColours.copy(background = null, backdrop = null)).firstOrNull { it.isReadable(design) } ?: this
}

internal fun CardOverrides.isTheme(theme: CardTheme, design: String): Boolean = withTheme(theme, design) == this

// A photo or wallpaper brings its own readable ink; only the buttons stay the palette's.
internal fun CardOverrides.isReadable(design: String): Boolean {
    val spec = CardDesignSpecs.of(design) ?: return false
    if (background == CardBackgrounds.PHOTO) return true
    val colours = pickedColours(design)
    if (background == CardBackgrounds.WALLPAPER) {
        val ink = backdrop?.id?.let(::wallpaperOf)?.ink
        return contrastRatio(colours.surfaceInk!!, colours.surface!!) >= READABLE_CONTRAST &&
            (design != CardDesign.COLLAGE || ink == null || contrast(ink, Color(hexToArgb(colours.surface!!))) >= ACCENT_CONTRAST)
    }
    val grounds = if (background == CardBackgrounds.GRADIENT) backdrop?.gradientStops().orEmpty() else listOf(colours.ground!!)
    val accent = (palette?.accent ?: spec.accent).takeIf { CardOption.ACCENT in spec.options && it.isNotEmpty() }
    val muted = palette?.muted
    return grounds.all { ground ->
        contrastRatio(colours.ink!!, ground) >= READABLE_CONTRAST &&
            (muted == null || contrastRatio(muted, ground) >= READABLE_CONTRAST) &&
            (accent == null || contrastRatio(accent, ground) >= ACCENT_CONTRAST)
    } && contrastRatio(colours.surfaceInk!!, colours.surface!!) >= READABLE_CONTRAST &&
        // Collage sets its big name across the photo's print, which is drawn in the surface colour.
        (design != CardDesign.COLLAGE || contrastRatio(colours.ink!!, colours.surface!!) >= ACCENT_CONTRAST)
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
private val SHUFFLE_STRENGTHS = listOf(CardBackgrounds.DEFAULT_STRENGTH, 0.6)

// The preset is stored as no background, as the Background row stores it.
internal fun CardOverrides.withBackground(kind: String, design: String) =
    with(CardOption.BACKGROUND, kind.takeIf { it != CardBackgrounds.presetFor(design) })

/** Rolls every visual choice, the layout included; only the content and an own photo already in use as the backdrop stay. Every roll reads. */
internal fun CardOverrides.shuffled(design: String, random: Random = Random, coverAvailable: Boolean = false): Pair<String, CardOverrides> {
    // The owner's own photo stays the backdrop; a preset's own art (Collage's speckle) isn't a value the web accepts back.
    val keepsPhoto = background == CardBackgrounds.PHOTO
    repeat(SHUFFLE_TRIES) {
        val rolled = CardDesign.all.filter { !keepsPhoto || CardBackgrounds.PHOTO in CardBackgrounds.variantsFor(it) }.random(random)
        val spec = CardDesignSpecs.of(rolled) ?: return@repeat
        fun has(option: CardOption) = option in spec.options
        var next = CardOverrides(fields = fields, socials = socials, blocks = blocks, header = header?.takeIf { has(CardOption.HEADER_LAYOUT) || has(CardOption.HEADER_SOURCE) }, ownPhoto = ownPhoto)
        if (keepsPhoto) next = next.withBackdrop(CardBackgrounds.PHOTO, backdrop ?: CardBackdrop())
        next = cardStylesFor(spec).randomOrNull(random)?.let { next.withStyle(it, rolled) } ?: next
        val backgrounds = CardBackgrounds.variantsFor(rolled).filter { CardBackgrounds.known(it) != null } - CardBackgrounds.PHOTO
        if (has(CardOption.BACKGROUND) && !keepsPhoto) {
            val kind = backgrounds.random(random)
            next = when {
                kind == CardBackgrounds.GRADIENT -> {
                    val colours = next.pickedColours(rolled)
                    val accent = (next.palette?.accent ?: spec.accent).takeIf { it.isNotEmpty() }?.let { Color(hexToArgb(it)) }
                    val gradient = gradientsReadableWith(Color(hexToArgb(colours.ink!!)), accent).randomOrNull(random)
                    if (gradient == null) next.withBackground(CardBackgrounds.NONE, rolled)
                    else next.withBackdrop(kind, CardBackdrop(from = gradient.first, to = gradient.second, direction = CardBackgrounds.DIRECTIONS.random(random)))
                }
                kind == CardBackgrounds.WALLPAPER -> CARD_WALLPAPERS.random(random).let { next.withBackdrop(kind, it.backdrop(it.readableDims.randomOrNull(random))) }
                CardBackgrounds.isPattern(kind) && kind != CardBackgrounds.presetFor(rolled) -> next.withBackdrop(kind, CardBackdrop(strength = SHUFFLE_STRENGTHS.random(random)))
                else -> next.withBackground(kind, rolled)
            }
        }
        val (display, text) = FONT_PAIRS.random(random)
        next = next.with(CardOption.DISPLAY_FONT, display).with(CardOption.TEXT_FONT, text)
        // The owner's banner image stays; without one, a banner takes the one a first banner would.
        if (has(CardOption.HEADER_LAYOUT)) next = next.with(CardOption.HEADER_LAYOUT, CardHeaders.LAYOUTS.random(random))
            .with(CardOption.HEADER_SOURCE, header?.source ?: CardHeaders.COVER.takeIf { coverAvailable })
        else if (has(CardOption.HEADER_SOURCE)) next = next.with(CardOption.HEADER_SOURCE, header?.source ?: CardHeaders.PHOTO.takeUnless { coverAvailable }, design = rolled)
        if (has(CardOption.PORTRAIT_SIZE)) next = next.with(CardOption.PORTRAIT_SIZE, CardDesignSpecs.PORTRAIT_SIZES.random(random))
        if (has(CardOption.PORTRAIT_SHAPE)) next = next.with(CardOption.PORTRAIT_SHAPE, CardDesignSpecs.PORTRAIT_SHAPES.random(random))
        if (has(CardOption.BLOCK_STYLE)) next = next.with(CardOption.BLOCK_STYLE, CardDesignSpecs.BUTTON_PRESENTATIONS.random(random), spec.presetOrder, rolled)
        if (showsButtons(rolled, next)) next = next.with(CardOption.BUTTON_FILL, CardDesignSpecs.BUTTON_FILLS.random(random))
            .with(CardOption.BUTTON_CORNERS, CardDesignSpecs.BUTTON_CORNERS.random(random))
            .with(CardOption.BUTTON_SHADOW, CardDesignSpecs.BUTTON_SHADOWS.random(random))
        next = next.prunedFor(rolled)
        if ((rolled to next) != (design to this) && next.isReadable(rolled)) return rolled to next
    }
    return design to this
}
