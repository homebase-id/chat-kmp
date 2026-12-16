package id.homebase.core.ui.screens.card

/**
 * A preset: one of a design's schemes with its first accent. Presets set colours only; the layout fields are filled only on the custom tile.
 * The default one is the design's built-in look (odin-js presets.ts), ahead of the schemes; applying it clears the colours and accent.
 */
internal data class ResolvedCardStyle(
    val id: String,
    val ground: String,
    val ink: String,
    val accent: String?,
    val portrait: String? = null,
    val socials: String? = null,
    val blocks: String? = null,
    val preset: CardPalette? = null,
    val surface: String? = null,
    val surfaceInk: String? = null,
) {
    val isDefault: Boolean get() = id == DEFAULT_STYLE_ID
}

internal const val CUSTOM_STYLE_ID = "custom"
internal const val DEFAULT_STYLE_ID = "default"

internal fun cardStylesFor(design: String): List<ResolvedCardStyle> =
    CardDesignSpecs.of(design)?.let(::cardStylesFor).orEmpty()

internal fun cardStylesFor(spec: CardDesignSpec): List<ResolvedCardStyle> {
    if (CardOption.COLOURS !in spec.options) return emptyList()
    val preset = CardDesign.presetColours(spec.design)
    val default = ResolvedCardStyle(DEFAULT_STYLE_ID, preset.ground!!, preset.ink!!, accent = null, preset = preset, surface = preset.surface, surfaceInk = preset.surfaceInk)
    // Every design's colour sets, the design's own first; another design's only where it reads on this one.
    val others = CardDesign.all.filter { it != spec.design }.flatMap { CardDesignSpecs.of(it)?.schemes.orEmpty() }.filter { it.readsOn(spec.design) }
    return listOf(default) + (spec.schemes + others).distinctBy { it.id }.map { scheme ->
        ResolvedCardStyle(scheme.id, scheme.ground, scheme.ink, scheme.accents.firstOrNull()?.takeIf { CardOption.ACCENT in spec.options }, surface = scheme.surface, surfaceInk = scheme.surfaceInk)
    }
}

internal fun CardOverrides.withStyle(style: ResolvedCardStyle, design: String): CardOverrides {
    if (style.isDefault) return with(CardOption.COLOURS, null, design = design).with(CardOption.ACCENT, null).prunedAfter(this, design)
    val coloured = with(CardOption.COLOURS, style.ground, design = design)
    return (style.accent?.let { coloured.with(CardOption.ACCENT, it) } ?: coloured).prunedAfter(this, design)
}

internal fun CardOverrides.withPalettePick(style: ResolvedCardStyle, design: String): CardOverrides = withStyle(style, design).plainIfOver(background, design)

internal fun String?.coversColours() = this == CardBackgrounds.WALLPAPER || this == CardBackgrounds.PHOTO

// The web draws a wallpaper's or photo's own colours over the ground and text colour, so picking either there takes the card back to Plain.
internal fun CardOverrides.plainIfOver(before: String?, design: String): CardOverrides =
    if (before.coversColours()) withBackground(CardBackgrounds.NONE, design) else this

// The accent is its own chip, so a colour set stays the one in use whatever accent is picked over it.
internal fun ResolvedCardStyle.matches(overrides: CardOverrides): Boolean {
    val palette = overrides.palette ?: CardPalette()
    if (preset != null) return palette.agreesWith(preset, withMuted = false)
    return palette.scheme()?.ground.equals(ground, ignoreCase = true)
}

/** The card's own colours as a tile, when a colour or accent is set but no style in [styles] matches them, so the row shows why none is chosen. */
internal fun customStyle(styles: List<ResolvedCardStyle>, overrides: CardOverrides, design: String): ResolvedCardStyle? {
    if (overrides.valueOf(CardOption.COLOURS) == null && overrides.valueOf(CardOption.ACCENT) == null) return null
    if (styles.any { it.matches(overrides) }) return null
    return customTile(overrides, design)
}

internal fun customTile(overrides: CardOverrides, design: String): ResolvedCardStyle {
    val colours = overrides.pickedColours(design)
    return ResolvedCardStyle(
        id = CUSTOM_STYLE_ID,
        ground = colours.ground!!,
        ink = colours.ink!!,
        accent = overrides.valueOf(CardOption.ACCENT),
        portrait = overrides.valueOf(CardOption.PORTRAIT_SHAPE),
        socials = overrides.valueOf(CardOption.SOCIALS_STYLE),
        blocks = overrides.valueOf(CardOption.BLOCK_STYLE),
    )
}
