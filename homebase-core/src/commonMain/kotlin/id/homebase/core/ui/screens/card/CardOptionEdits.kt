package id.homebase.core.ui.screens.card

/** The value [option] currently holds; null means the design's preset applies. */
fun CardOverrides.valueOf(option: CardOption): String? = when (option) {
    CardOption.COLOURS -> palette?.ground
    CardOption.BACKGROUND -> background
    CardOption.ACCENT -> palette?.accent
    CardOption.DISPLAY_FONT -> type?.display
    CardOption.TEXT_FONT -> type?.text
    CardOption.PORTRAIT_SHAPE -> portraits?.firstOrNull()?.shape
    CardOption.PORTRAIT_SIZE -> portraits?.firstOrNull()?.size
    CardOption.SOCIALS_STYLE -> socials
    CardOption.BLOCK_ORDER -> null
    CardOption.BLOCK_STYLE -> blocks?.map { it.presentation }?.distinct()?.singleOrNull()
}

/** Orderable sections in effect; posts rides with moments. */
fun CardOverrides.blockOrder(): List<String> = completeOrder(blocks?.map { it.kind }.orEmpty())

private fun completeOrder(kinds: List<String>): List<String> {
    val chosen = kinds.filter { it in CardDesignSpecs.ORDERED_KINDS }.distinct()
    return chosen + CardDesignSpecs.ORDERED_KINDS.filter { it !in chosen }
}

/** Sets a single-valued [option] to [value], or back to the preset for null. */
fun CardOverrides.with(
    option: CardOption,
    value: String?,
    presetOrder: List<String> = CardDesignSpecs.ORDERED_KINDS,
    design: String? = null,
): CardOverrides = when (option) {
    CardOption.COLOURS -> {
        val scheme = CardDesignSpecs.schemeByGround(value)
        val accent = palette?.accent?.let { saved ->
            val offered = if (scheme == null) design?.let { CardDesignSpecs.accentsFor(it, null) }.orEmpty() else scheme.accents
            if (offered.any { it.equals(saved, ignoreCase = true) }) saved else if (scheme == null) null else scheme.accents.first()
        }
        copy(palette = (scheme?.applyTo(palette)?.copy(accent = accent) ?: CardPalette(accent = accent)).takeUnless { it == CardPalette() })
    }
    CardOption.BACKGROUND -> copy(background = CardBackgrounds.known(value))
    CardOption.ACCENT -> copy(palette = (palette ?: CardPalette()).copy(accent = value).takeUnless { it == CardPalette() })
    CardOption.DISPLAY_FONT -> copy(type = (type ?: CardTypeface()).copy(display = value).takeUnless { it == CardTypeface() })
    CardOption.TEXT_FONT -> copy(type = (type ?: CardTypeface()).copy(text = value).takeUnless { it == CardTypeface() })
    CardOption.PORTRAIT_SHAPE -> withPortrait { it.copy(shape = value) }
    CardOption.PORTRAIT_SIZE -> withPortrait { it.copy(size = value?.takeUnless { v -> v == CardDesignSpecs.DEFAULT_PORTRAIT_SIZE }) }
    CardOption.SOCIALS_STYLE -> copy(socials = value)
    CardOption.BLOCK_ORDER -> this
    CardOption.BLOCK_STYLE -> withBlockStyle(value, presetOrder)
}

/** A photo draws on a near-black ground (odin-js PHOTO_PALETTE), so an accent too dark to read there is swapped for a light one now, in the editor, not by the renderer. */
fun CardOverrides.withBackdrop(kind: String, backdrop: CardBackdrop, design: String? = null): CardOverrides {
    val set = copy(background = kind, backdrop = backdrop)
    val accent = palette?.accent ?: design?.let { CardDesignSpecs.of(it)?.accent }?.takeIf { it.isNotEmpty() }
    if (kind != CardBackgrounds.PHOTO || accent == null || readsOnPhoto(accent)) return set
    val light = CardDesignSpecs.accentsFor(design ?: return set, null).firstOrNull { readsOnPhoto(it) } ?: PHOTO_ACCENT
    return set.with(CardOption.ACCENT, light)
}

private fun CardOverrides.withPortrait(edit: (CardPortrait) -> CardPortrait): CardOverrides {
    val all = portraits.orEmpty()
    val edited = listOf(edit(all.firstOrNull() ?: CardPortrait())) + all.drop(1)
    return copy(portraits = edited.takeUnless { list -> list.all { it == CardPortrait() } })
}

fun CardOverrides.withBlockOrder(kinds: List<String>?): CardOverrides {
    val styles = blocks.orEmpty().associate { it.kind to it.presentation }
    return copy(
        blocks = kinds?.let { completeOrder(it) }?.flatMap { if (it == "moments") listOf(it, "posts") else listOf(it) }
            ?.map { CardBlock(it, styles[it] ?: if (it == "posts") styles["moments"] else null) },
    )
}

/** Applies a new order of just the [kinds] a design shows, leaving the hidden kinds where they were. */
fun CardOverrides.withShownBlockOrder(kinds: List<String>, shown: List<String>): CardOverrides {
    val queue = shown.iterator()
    return withBlockOrder(blockOrder().map { if (it in kinds) queue.next() else it })
}

private fun CardOverrides.withBlockStyle(value: String?, presetOrder: List<String>): CardOverrides {
    if (blocks == null && value == null) return this
    val ordered = if (blocks == null) withBlockOrder(presetOrder) else this
    val styled = ordered.blocks.orEmpty().map { it.copy(presentation = value) }
    val unchanged = value == null && ordered.blockOrder() == completeOrder(presetOrder)
    return copy(blocks = styled.takeUnless { unchanged })
}
