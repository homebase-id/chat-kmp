package id.homebase.core.ui.screens.card

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/** WCAG AA for body text. */
internal const val READABLE_CONTRAST = 4.5

// Poster sets its writing section on this paper in the ground mixed into it (odin-js PosterPage.tsx).
private const val POSTER_PAPER = "#F3EFE8"
private const val POSTER_PAPER_BODY = 0.72

/** The WCAG contrast ratio of two `#RRGGBB` colours, from 1 to 21. */
internal fun contrastRatio(a: String, b: String): Double {
    val (light, dark) = listOf(luminance(a), luminance(b)).sortedDescending()
    return (light + 0.05) / (dark + 0.05)
}

private fun luminance(hex: String): Double {
    val (r, g, b) = channels(hex).map { (it / 255.0).let { s -> if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4) } }
    return 0.2126 * r + 0.7152 * g + 0.0722 * b
}

private fun channels(hex: String): List<Int> = hexToArgb(hex).let { argb -> listOf(16, 8, 0).map { argb shr it and 0xFF } }

/** CSS `color-mix(in srgb, a weight, b)`. */
private fun mix(a: String, b: String, weight: Double): String {
    val mixed = channels(a).zip(channels(b)) { x, y -> (x * weight + y * (1 - weight)).roundToInt() }
    return argbToHex((mixed[0] shl 16) or (mixed[1] shl 8) or mixed[2])
}

/** Secondary text: the ink faded into the ground as far as it still reads, or the ink itself. */
internal fun mutedFor(ink: String, ground: String): String =
    (14..20).map { mix(ink, ground, it / 20.0) }.firstOrNull { contrastRatio(it, ground) >= READABLE_CONTRAST } ?: ink

/** Poster's paper section sets its body text in the ground mixed into the paper, so only a ground dark enough for that to read works there. */
internal fun posterTakes(ground: String): Boolean =
    contrastRatio(mix(ground, POSTER_PAPER, POSTER_PAPER_BODY), POSTER_PAPER) >= READABLE_CONTRAST

/** [colour] with its HSL lightness moved the least that makes [passes] true; black and white bound the search, so text always finds one. */
internal fun nearestShade(colour: String, passes: (String) -> Boolean): String? {
    if (passes(colour)) return colour
    val (h, s, l) = toHsl(colour)
    for (step in 1..200) {
        val delta = step / 200.0
        for (lightness in listOf(l - delta, l + delta)) {
            if (lightness !in 0.0..1.0) continue
            val shade = fromHsl(h, s, lightness)
            if (passes(shade)) return shade
        }
    }
    return null
}

private fun toHsl(hex: String): Triple<Double, Double, Double> {
    val (r, g, b) = channels(hex).map { it / 255.0 }
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val l = (max + min) / 2
    val d = max - min
    if (d == 0.0) return Triple(0.0, 0.0, l)
    val s = d / (1 - abs(2 * l - 1))
    val h = when (max) {
        r -> ((g - b) / d).mod(6.0)
        g -> (b - r) / d + 2
        else -> (r - g) / d + 4
    } * 60
    return Triple(h, s, l)
}

private fun fromHsl(h: Double, s: Double, l: Double): String {
    val c = (1 - abs(2 * l - 1)) * s
    val x = c * (1 - abs((h / 60).mod(2.0) - 1))
    val m = l - c / 2
    val (r, g, b) = when ((h / 60).toInt()) {
        0 -> Triple(c, x, 0.0)
        1 -> Triple(x, c, 0.0)
        2 -> Triple(0.0, c, x)
        3 -> Triple(0.0, x, c)
        4 -> Triple(x, 0.0, c)
        else -> Triple(c, 0.0, x)
    }
    val (ri, gi, bi) = listOf(r, g, b).map { ((it + m) * 255).roundToInt().coerceIn(0, 255) }
    return argbToHex((ri shl 16) or (gi shl 8) or bi)
}

/** A palette is a scheme pick when its ground is a scheme's and every other colour it sets is that scheme's. */
internal fun CardPalette.scheme(): CardColourScheme? =
    CardDesignSpecs.schemeByGround(ground)?.takeIf { s ->
        listOf(ink to s.ink, muted to s.muted, surface to s.surface, surfaceInk to s.surfaceInk).all { (own, its) -> own == null || own.equals(its, ignoreCase = true) }
    }

/** The owner's own colours when [this] sets all four and isn't a scheme; muted is always derived, never picked. */
internal fun CardPalette.customColours(): CardPalette? {
    if (scheme() != null) return null
    return CardPalette(ground ?: return null, ink ?: return null, mutedFor(ink, ground), surface = surface ?: return null, surfaceInk = surfaceInk ?: return null)
}

/** The four picked colours as [design] draws them: Poster's ground darkens until its paper section reads. */
fun CardOverrides.withCustomColours(colours: CardPalette, design: String): CardOverrides {
    val ground = colours.ground?.let { if (design == CardDesign.POSTER) nearestShade(it, ::posterTakes) else it }
    val picked = colours.copy(ground = ground)
    val applied = picked.scheme()?.applyTo(null) ?: picked.customColours() ?: return this
    return copy(palette = applied.copy(accent = palette?.accent))
}

/** The four colours the card draws with now, each the owner's own, else its scheme's, else the preset's. */
internal fun CardOverrides.pickedColours(design: String): CardPalette {
    val base = palette?.scheme()?.applyTo(null) ?: CardDesign.presetColours(design)
    return CardPalette(
        ground = palette?.ground ?: base.ground,
        ink = palette?.ink ?: base.ink,
        surface = palette?.surface ?: base.surface,
        surfaceInk = palette?.surfaceInk ?: base.surfaceInk,
    )
}
