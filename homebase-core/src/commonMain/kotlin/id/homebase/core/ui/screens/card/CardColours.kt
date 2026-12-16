package id.homebase.core.ui.screens.card

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import id.homebase.resources.MR
import id.homebase.resources.profile_card_fix_colours
import id.homebase.resources.profile_card_fix_dark_text
import id.homebase.resources.profile_card_fix_darker_accent
import id.homebase.resources.profile_card_fix_lighter_accent
import id.homebase.resources.profile_card_fix_white_text
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import org.jetbrains.compose.resources.StringResource

internal const val READABLE_CONTRAST = 4.5

// WCAG's bar for graphics and large text, which an accent is.
internal const val ACCENT_CONTRAST = 3.0

// Poster sets its writing section on this paper in the ground mixed into it (odin-js PosterPage.tsx).
private const val POSTER_PAPER = "#F3EFE8"
private const val POSTER_PAPER_BODY = 0.72

internal fun contrastRatio(a: String, b: String): Double {
    val (light, dark) = listOf(luminance(a), luminance(b)).sortedDescending()
    return (light + 0.05) / (dark + 0.05)
}

private fun luminance(hex: String): Double {
    val (r, g, b) = channels(hex).map { (it / 255.0).let { s -> if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4) } }
    return 0.2126 * r + 0.7152 * g + 0.0722 * b
}

internal fun channels(hex: String): List<Int> = hexToArgb(hex).let { argb -> listOf(16, 8, 0).map { argb shr it and 0xFF } }

// CSS color-mix(in srgb), not Compose's lerp, which blends in Oklab.
private fun mix(a: String, b: String, weight: Double): String {
    val mixed = channels(a).zip(channels(b)) { x, y -> (x * weight + y * (1 - weight)).roundToInt() }
    return argbToHex((mixed[0] shl 16) or (mixed[1] shl 8) or mixed[2])
}

// Poster's preset surface is its ink at 28% over the ground (odin-js presets.ts).
internal fun posterPresetSurface(ground: String): String = mix(argbToHex(CardDesign.inkArgb(CardDesign.POSTER)), ground, 0.28)

// A statement pattern's second tone: the ground 30% towards black, or on a dark ground towards white (odin-js statementShade).
internal fun statementShade(ground: String): String =
    mix(if (contrastRatio(ground, "#000000") > contrastRatio(ground, "#FFFFFF")) "#000000" else "#FFFFFF", ground, 0.3)

internal fun mutedFor(ink: String, ground: String): String =
    (14..20).map { mix(ink, ground, it / 20.0) }.firstOrNull { contrastRatio(it, ground) >= READABLE_CONTRAST } ?: ink

internal fun CardColourScheme.readsOn(design: String): Boolean =
    (design != CardDesign.POSTER || posterTakes(ground)) &&
        contrastRatio(ink, ground) >= READABLE_CONTRAST && contrastRatio(surfaceInk, surface) >= READABLE_CONTRAST

internal fun posterTakes(ground: String): Boolean =
    contrastRatio(mix(ground, POSTER_PAPER, POSTER_PAPER_BODY), POSTER_PAPER) >= READABLE_CONTRAST

// Black and white bound the search, so a text colour always finds a readable shade.
internal fun nearestShade(colour: String, passes: (String) -> Boolean): String? {
    if (passes(colour)) return colour
    val (h, s, l) = toHsl(colour)
    for (step in 1..200) {
        val delta = step / 200.0
        for (lightness in listOf(l - delta, l + delta)) {
            if (lightness !in 0.0..1.0) continue
            val shade = argbToHex(Color.hsl(h.toFloat(), s.toFloat(), lightness.toFloat()).toArgb())
            if (passes(shade)) return shade
        }
    }
    return null
}

/** What the text and accent sit on: the gradient's stops, else the ground; a photo or wallpaper brings its own ink, so nothing. */
internal fun CardOverrides.textGrounds(design: String): List<String> = when (background) {
    CardBackgrounds.PHOTO, CardBackgrounds.WALLPAPER -> emptyList()
    CardBackgrounds.GRADIENT -> backdrop?.gradientStops().orEmpty()
    else -> listOf(pickedColours(design).ground!!)
}

internal fun CardOverrides.checkedAccent(design: String): String? =
    shownAccent(design)?.takeIf { CardOption.ACCENT in CardDesignSpecs.of(design)?.options.orEmpty() }

internal data class ColourFix(val ink: String?, val accent: String?, val label: StringResource)

/** The ground the text, and the one the accent, reads worst on where it falls short; and the fix, if one reads. */
internal data class Faintness(val inkOn: String?, val accentOn: String?, val fix: ColourFix?)

/** Text that fails goes white or near-black, an accent that fails its nearest shade that reads; null when both read. */
internal fun faintness(ink: String, accent: String?, grounds: List<String>): Faintness? {
    fun worst(colour: String, needed: Double) = grounds.map { it to contrastRatio(colour, it) }.minByOrNull { it.second }?.takeIf { it.second < needed }?.first
    val inkOn = worst(ink, READABLE_CONTRAST)
    val accentOn = accent?.let { worst(it, ACCENT_CONTRAST) }
    if (inkOn == null && accentOn == null) return null
    val fixedInk = inkOn?.let { TEXT_EXTREMES.filter { text -> grounds.all { contrastRatio(text, it) >= READABLE_CONTRAST } }.maxByOrNull { text -> grounds.minOf { contrastRatio(text, it) } } }
    val fixedAccent = accentOn?.let { nearestShade(accent!!) { shade -> grounds.all { contrastRatio(shade, it) >= ACCENT_CONTRAST } } }
    if ((inkOn != null && fixedInk == null) || (accentOn != null && fixedAccent == null)) return Faintness(inkOn, accentOn, null)
    val label = when {
        fixedInk != null && fixedAccent != null -> MR.string.profile_card_fix_colours
        fixedInk == TEXT_EXTREMES.first() -> MR.string.profile_card_fix_white_text
        fixedInk != null -> MR.string.profile_card_fix_dark_text
        toHsl(fixedAccent!!).third > toHsl(accent!!).third -> MR.string.profile_card_fix_lighter_accent
        else -> MR.string.profile_card_fix_darker_accent
    }
    return Faintness(inkOn, accentOn, ColourFix(fixedInk, fixedAccent, label))
}

internal fun CardOverrides.faintness(design: String): Faintness? = faintness(pickedColours(design).ink!!, checkedAccent(design), textGrounds(design))

internal fun readableButtonText(surface: String): String? =
    listOf("#FFFFFF", "#000000").filter { contrastRatio(it, surface) >= READABLE_CONTRAST }.maxByOrNull { contrastRatio(it, surface) }

private val TEXT_EXTREMES = listOf("#FFFFFF", "#111111")

private val HARMONY_TURNS = listOf(0.0, 30.0, -30.0, 180.0)
private val SUGGESTION_LIGHTNESS = (1..19).map { it / 20.0 }
private val TONE_STEPS = listOf(-0.24, -0.12, 0.12, 0.24)
private const val MAX_SUGGESTIONS = 12

/**
 * Colours for [target] that suit [colours]: the hues beside and opposite the ground and accent, then lighter and darker
 * tones of the colour now picked. Only colours that read on what they meet are kept: text at 4.5:1, the accent and the
 * ground's accent at 3:1.
 */
internal fun suggestedColours(target: ColourTarget, colours: CardPalette): List<String> {
    // A gradient's colour is held to the ground's bars, so the caller passes it as the ground; a pattern's, as the accent.
    val current = when (target) {
        ColourTarget.GRADIENT -> colours.ground!!
        ColourTarget.PATTERN -> colours.accent!!
        else -> colours.of(target)
    }
    val readable: (String) -> Boolean = { hex ->
        when (target) {
            ColourTarget.GROUND, ColourTarget.GRADIENT -> contrastRatio(colours.ink!!, hex) >= READABLE_CONTRAST &&
                (colours.accent == null || contrastRatio(colours.accent, hex) >= ACCENT_CONTRAST)
            ColourTarget.INK -> contrastRatio(hex, colours.ground!!) >= READABLE_CONTRAST
            ColourTarget.SURFACE -> contrastRatio(colours.surfaceInk!!, hex) >= READABLE_CONTRAST
            ColourTarget.SURFACE_INK -> contrastRatio(hex, colours.surface!!) >= READABLE_CONTRAST
            ColourTarget.ACCENT, ColourTarget.PATTERN -> contrastRatio(hex, colours.ground!!) >= ACCENT_CONTRAST
        }
    }
    val (currentHue, currentSaturation, lightness) = toHsl(current)
    val picked = listOf(current).filterTo(mutableListOf(), readable)
    fun offer(candidates: List<String>) {
        candidates.firstOrNull { readable(it) && picked.none { p -> looksLike(p, it) } }?.let(picked::add)
    }
    // The readable lightness nearest the colour now picked, so a suggestion keeps its place in the card.
    val byCloseness = SUGGESTION_LIGHTNESS.sortedBy { abs(it - lightness) }
    for (seed in listOfNotNull(colours.ground, colours.accent)) {
        val (hue, saturation, _) = toHsl(seed)
        for (turn in HARMONY_TURNS) offer(byCloseness.map { hsl((hue + turn).mod(360.0), saturation, it) })
    }
    for (step in TONE_STEPS) (lightness + step).takeIf { it in 0.0..1.0 }?.let { offer(listOf(hsl(currentHue, currentSaturation, it))) }
    return picked.take(MAX_SUGGESTIONS)
}

// Two swatches this close read as one.
internal fun looksLike(a: String, b: String): Boolean = channels(a).zip(channels(b)).all { (x, y) -> abs(x - y) <= 12 }

private fun hsl(hue: Double, saturation: Double, lightness: Double): String =
    argbToHex(Color.hsl(hue.toFloat(), saturation.toFloat().coerceIn(0f, 1f), lightness.toFloat()).toArgb())

private fun toHsl(hex: String): Triple<Double, Double, Double> {
    val (r, g, b) = channels(hex).map { it / 255.0 }
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val l = (max + min) / 2
    val d = max - min
    if (d == 0.0) return Triple(0.0, 0.0, l)
    return Triple(Hsv.of(hex).hue.toDouble(), d / (1 - abs(2 * l - 1)), l)
}

internal fun CardPalette.agreesWith(other: CardPalette, withMuted: Boolean = true): Boolean =
    listOfNotNull(ground to other.ground, ink to other.ink, (muted to other.muted).takeIf { withMuted }, surface to other.surface, surfaceInk to other.surfaceInk)
        .all { (own, its) -> own == null || own.equals(its, ignoreCase = true) }

internal fun CardPalette.scheme(): CardColourScheme? =
    CardDesignSpecs.schemeByGround(ground)?.takeIf { agreesWith(it.applyTo(null)) }

// Muted is never picked: a stored one is kept, a missing one derived.
internal fun CardPalette.customColours(): CardPalette? {
    if (scheme() != null) return null
    return CardPalette(ground ?: return null, ink ?: return null, muted ?: mutedFor(ink, ground), surface = surface ?: return null, surfaceInk = surfaceInk ?: return null)
}

fun CardOverrides.withCustomColours(colours: CardPalette, design: String): CardOverrides {
    val poster = design == CardDesign.POSTER
    val ground = colours.ground?.let { if (poster) nearestShade(it, ::posterTakes) else it }
    // Poster's translucent preset palette surface follows the ground.
    val current = pickedColours(design)
    val ownSurface = current.surface!!
    val untouched = ownSurface.equals(posterPresetSurface(current.ground!!), ignoreCase = true) || ownSurface.equals(palette?.scheme()?.surface, ignoreCase = true)
    val groundKept = ground.equals(current.ground, ignoreCase = true)
    val followsGround = poster && !groundKept && colours.surface == ownSurface && untouched
    val surface = if (followsGround && ground != null) posterPresetSurface(ground) else colours.surface
    val muted = palette?.muted?.takeIf { groundKept && colours.ink.equals(current.ink, ignoreCase = true) }
    return copy(palette = colours.copy(ground = ground, muted = muted, surface = surface, accent = palette?.accent)).prunedAfter(this, design)
}

/** What the web draws a pattern's marks in: the owner's colour, else the accent. */
internal fun CardOverrides.patternColour(design: String): String = backdrop?.colour ?: shownAccent(design) ?: pickedColours(design).ink!!

internal fun CardOverrides.shownAccent(design: String): String? = palette?.accent ?: CardDesignSpecs.presetAccent(design)

internal fun CardOverrides.pickedColours(design: String): CardPalette {
    val base = palette?.scheme()?.applyTo(null) ?: CardDesign.presetColours(design)
    return CardPalette(
        ground = palette?.ground ?: base.ground,
        ink = palette?.ink ?: base.ink,
        surface = palette?.surface ?: base.surface,
        surfaceInk = palette?.surfaceInk ?: base.surfaceInk,
    )
}

internal fun CardOverrides.buttonColours(design: String): CardPalette =
    pickedColours(design).let { it.copy(surface = buttons?.colour ?: it.surface, surfaceInk = buttons?.textColour ?: it.surfaceInk) }

// Only the colour picked is set: the other keeps following the fill and backdrop.
fun CardOverrides.withButtonColours(colours: CardPalette, design: String): CardOverrides {
    val shown = buttonColours(design)
    return copy(
        buttons = (buttons ?: CardButtons()).copy(
            colour = colours.surface?.takeUnless { it.equals(shown.surface, ignoreCase = true) } ?: buttons?.colour,
            textColour = colours.surfaceInk?.takeUnless { it.equals(shown.surfaceInk, ignoreCase = true) } ?: buttons?.textColour,
        ),
    )
}

// One colour makes the gradient: the end is its hue a step darker, or lighter on a dark colour, as far as the text and accent still read.
internal fun gradientEndFor(from: String, ink: String, accent: String?): String {
    val (h, s, l) = toHsl(from)
    val way = if (l < DARK_LIGHTNESS) 1 else -1
    val shades = (GRADIENT_SPREAD downTo 1).map { hsl(h, s, (l + way * it / 100.0).coerceIn(0.0, 1.0)) }
    return shades.firstOrNull { contrastRatio(ink, it) >= READABLE_CONTRAST && (accent == null || contrastRatio(accent, it) >= ACCENT_CONTRAST) } ?: shades.first()
}

internal fun CardOverrides.customGradient(design: String, from: String): CardBackdrop {
    val kept = backdrop?.takeIf { background == CardBackgrounds.GRADIENT } ?: CardBackdrop()
    return kept.copy(
        from = from,
        to = gradientEndFor(from, pickedColours(design).ink!!, shownAccent(design)),
        direction = kept.direction ?: CardBackgrounds.DEFAULT_DIRECTION,
        stops = null,
    )
}

private const val DARK_LIGHTNESS = 0.35
private const val GRADIENT_SPREAD = 14
