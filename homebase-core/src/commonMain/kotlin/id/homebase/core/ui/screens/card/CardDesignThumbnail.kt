package id.homebase.core.ui.screens.card

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate

internal const val CARD_THUMB_ASPECT = 0.66f

/** The accent the card's page draws its links and highlights with: the chosen one, else the design's own. */
internal fun cardAccentArgb(design: String, overrides: CardOverrides): Int =
    overrides.palette?.accent?.let(::hexToArgb) ?: thumbnailAccentArgb(design).toInt()

// The accent each page draws with none set (odin-js cards/presets.ts), so a Default tile shows the card it gives; Poster's is its ink.
private fun thumbnailAccentArgb(design: String): Long = when (design) {
    CardDesign.POSTER -> 0xFFF4F0EA
    CardDesign.COLLAGE -> 0xFFB4553A
    CardDesign.DOSSIER -> 0xFF7FD4E8
    CardDesign.LINKS -> 0xFF1A66D6
    CardDesign.BENTO -> 0xFF2F6B4F
    CardDesign.COVER -> 0xFFB33A27
    CardDesign.PASS -> 0xFFB4472A
    CardDesign.TABS -> 0xFFC46A1E
    CardDesign.SPINE -> 0xFF2445C9
    CardDesign.MONO -> 0xFF846536
    else -> 0xFF4FD1C5
}

/** A schematic of the design's layout, so picking reads as picking a look rather than a word. */
@Composable
internal fun CardDesignThumbnail(
    design: String,
    modifier: Modifier = Modifier,
    groundOverride: Color? = null,
    inkOverride: Color? = null,
    accentOverride: Color? = null,
) {
    val base = groundOverride ?: Color(CardDesign.baseArgb(design))
    val ink = inkOverride ?: Color(CardDesign.inkArgb(design))
    val accent = accentOverride ?: Color(thumbnailAccentArgb(design))
    Canvas(modifier = modifier) {
        drawRect(base)
        when (design) {
            CardDesign.POSTER -> poster(ink, accent)
            CardDesign.COLLAGE -> collage(ink, accent)
            CardDesign.DOSSIER -> dossier(ink, accent)
            CardDesign.LINKS -> links(ink, accent)
            CardDesign.BENTO -> bento(ink, accent)
            CardDesign.COVER -> cover(ink, accent)
            CardDesign.PASS -> pass(ink, accent)
            CardDesign.TABS -> tabs(ink, accent)
            CardDesign.SPINE -> spine(ink, accent)
            CardDesign.MONO -> mono(ink, accent)
            else -> board(ink, accent)
        }
    }
}

private fun DrawScope.bar(x: Float, y: Float, w: Float, h: Float, color: Color) {
    drawRoundRect(
        color = color,
        topLeft = Offset(size.width * x, size.height * y),
        size = Size(size.width * w, size.height * h),
        cornerRadius = CornerRadius(size.height * h / 2),
    )
}

private fun DrawScope.poster(ink: Color, accent: Color) {
    bar(0.12f, 0.12f, 0.18f, 0.03f, ink.copy(alpha = 0.5f))
    bar(0.12f, 0.56f, 0.72f, 0.09f, ink)
    bar(0.12f, 0.68f, 0.52f, 0.09f, ink)
    bar(0.12f, 0.82f, 0.30f, 0.035f, accent)
}

private fun DrawScope.board(ink: Color, accent: Color) {
    val r = size.width * 0.17f
    drawCircle(ink, radius = r + size.width * 0.03f, center = Offset(size.width / 2, size.height * 0.24f))
    drawCircle(accent, radius = r, center = Offset(size.width / 2, size.height * 0.24f))
    bar(0.26f, 0.44f, 0.48f, 0.04f, ink)
    listOf(0.56f, 0.68f, 0.80f).forEach { y -> bar(0.14f, y, 0.72f, 0.08f, ink.copy(alpha = 0.35f)) }
}

private fun DrawScope.collage(ink: Color, accent: Color) {
    rotate(-8f, pivot = Offset(size.width * 0.36f, size.height * 0.28f)) {
        drawRect(ink.copy(alpha = 0.8f), Offset(size.width * 0.12f, size.height * 0.12f), Size(size.width * 0.46f, size.height * 0.32f))
    }
    rotate(7f, pivot = Offset(size.width * 0.62f, size.height * 0.42f)) {
        drawRect(accent, Offset(size.width * 0.40f, size.height * 0.28f), Size(size.width * 0.46f, size.height * 0.30f))
    }
    bar(0.14f, 0.70f, 0.62f, 0.07f, ink)
    bar(0.14f, 0.82f, 0.42f, 0.035f, ink.copy(alpha = 0.55f))
}

private fun DrawScope.dossier(ink: Color, accent: Color) {
    drawRect(ink.copy(alpha = 0.75f), Offset(size.width * 0.12f, size.height * 0.10f), Size(size.width * 0.30f, size.width * 0.30f))
    bar(0.50f, 0.12f, 0.36f, 0.035f, accent)
    bar(0.50f, 0.20f, 0.28f, 0.03f, ink.copy(alpha = 0.5f))
    listOf(0.40f, 0.48f, 0.56f, 0.64f, 0.72f).forEachIndexed { i, y ->
        bar(0.12f, y, if (i % 2 == 0) 0.76f else 0.58f, 0.025f, ink.copy(alpha = 0.45f))
    }
    bar(0.12f, 0.84f, 0.22f, 0.035f, accent)
}

private fun DrawScope.links(ink: Color, accent: Color) {
    drawCircle(accent, radius = size.width * 0.12f, center = Offset(size.width / 2, size.height * 0.17f))
    bar(0.32f, 0.33f, 0.36f, 0.035f, ink)
    listOf(0.44f, 0.56f, 0.68f).forEach { y ->
        drawRoundRect(
            color = Color.White,
            topLeft = Offset(size.width * 0.12f, size.height * y),
            size = Size(size.width * 0.76f, size.height * 0.085f),
            cornerRadius = CornerRadius(size.height * 0.03f),
        )
        drawCircle(accent.copy(alpha = 0.8f), radius = size.height * 0.02f, center = Offset(size.width * 0.19f, size.height * (y + 0.0425f)))
        bar(0.26f, y + 0.032f, 0.46f, 0.02f, ink.copy(alpha = 0.55f))
    }
    listOf(0.38f, 0.5f, 0.62f).forEach { x -> drawCircle(ink.copy(alpha = 0.6f), radius = size.width * 0.03f, center = Offset(size.width * x, size.height * 0.88f)) }
}

private fun DrawScope.box(x: Float, y: Float, w: Float, h: Float, color: Color, corner: Float = 0.03f) = drawRoundRect(
    color = color,
    topLeft = Offset(size.width * x, size.height * y),
    size = Size(size.width * w, size.height * h),
    cornerRadius = CornerRadius(size.width * corner),
)

private fun DrawScope.bento(ink: Color, accent: Color) {
    box(0.10f, 0.08f, 0.80f, 0.20f, ink.copy(alpha = 0.25f))
    drawCircle(accent, radius = size.width * 0.09f, center = Offset(size.width * 0.24f, size.height * 0.30f))
    box(0.10f, 0.42f, 0.38f, 0.22f, Color.White)
    box(0.52f, 0.42f, 0.38f, 0.10f, accent.copy(alpha = 0.8f))
    box(0.52f, 0.54f, 0.38f, 0.10f, Color.White)
    box(0.10f, 0.68f, 0.80f, 0.20f, Color.White)
}

private fun DrawScope.cover(ink: Color, accent: Color) {
    box(0f, 0f, 1f, 0.46f, ink.copy(alpha = 0.3f), 0f)
    bar(0.10f, 0.08f, 0.40f, 0.05f, accent)
    bar(0.10f, 0.52f, 0.76f, 0.07f, ink)
    bar(0.10f, 0.62f, 0.52f, 0.07f, ink)
    listOf(0.76f, 0.84f).forEach { y -> bar(0.10f, y, 0.80f, 0.02f, ink.copy(alpha = 0.4f)) }
}

private fun DrawScope.pass(ink: Color, accent: Color) {
    box(0.10f, 0.08f, 0.80f, 0.84f, Color.White, 0.06f)
    box(0.10f, 0.08f, 0.80f, 0.18f, accent, 0.06f)
    bar(0.18f, 0.34f, 0.22f, 0.05f, ink)
    bar(0.60f, 0.34f, 0.22f, 0.05f, ink)
    drawLine(ink.copy(alpha = 0.4f), Offset(size.width * 0.14f, size.height * 0.52f), Offset(size.width * 0.86f, size.height * 0.52f), size.width * 0.01f)
    listOf(0.60f, 0.70f, 0.80f).forEach { y -> bar(0.18f, y, 0.64f, 0.025f, ink.copy(alpha = 0.45f)) }
}

private fun DrawScope.tabs(ink: Color, accent: Color) {
    listOf(0.10f, 0.36f, 0.62f).forEachIndexed { i, x -> box(x, 0.30f + i * 0.02f, 0.26f, 0.10f, if (i == 0) accent else ink.copy(alpha = 0.2f + i * 0.1f)) }
    box(0.08f, 0.38f, 0.84f, 0.54f, Color.White)
    drawCircle(accent, radius = size.width * 0.08f, center = Offset(size.width / 2, size.height * 0.16f))
    listOf(0.48f, 0.58f, 0.68f, 0.78f).forEach { y -> bar(0.16f, y, 0.66f, 0.025f, ink.copy(alpha = 0.45f)) }
}

private fun DrawScope.spine(ink: Color, accent: Color) {
    box(0f, 0f, 0.24f, 1f, accent, 0f)
    rotate(-90f, pivot = Offset(size.width * 0.12f, size.height * 0.5f)) {
        bar(-0.18f, 0.48f, 0.60f, 0.04f, Color.White)
    }
    bar(0.34f, 0.12f, 0.40f, 0.05f, ink)
    listOf(0.30f, 0.42f, 0.54f, 0.66f, 0.78f).forEach { y -> bar(0.34f, y, 0.54f, 0.025f, ink.copy(alpha = 0.45f)) }
}

private fun DrawScope.mono(ink: Color, accent: Color) {
    val center = Offset(size.width / 2, size.height * 0.24f)
    drawCircle(accent, radius = size.width * 0.17f, center = center, style = Stroke(size.width * 0.02f))
    bar(0.42f, 0.22f, 0.16f, 0.05f, accent)
    bar(0.26f, 0.44f, 0.48f, 0.04f, ink)
    listOf(0.56f, 0.66f, 0.76f).forEach { y ->
        bar(0.14f, y, 0.72f, 0.02f, ink.copy(alpha = 0.45f))
        drawLine(ink.copy(alpha = 0.2f), Offset(size.width * 0.14f, size.height * (y + 0.05f)), Offset(size.width * 0.86f, size.height * (y + 0.05f)), size.width * 0.005f)
    }
}
