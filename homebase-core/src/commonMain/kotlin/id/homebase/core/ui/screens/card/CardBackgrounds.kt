package id.homebase.core.ui.screens.card

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.interaction.MutableInteractionSource
import id.homebase.resources.MR
import id.homebase.resources.profile_card_background_blobs
import id.homebase.resources.profile_card_background_circles
import id.homebase.resources.profile_card_background_dots
import id.homebase.resources.profile_card_background_gradient
import id.homebase.resources.profile_card_background_photo
import id.homebase.resources.profile_card_background_wallpaper
import id.homebase.resources.profile_card_background_lines
import id.homebase.resources.profile_card_background_none
import id.homebase.resources.profile_card_background_waves
import id.homebase.resources.profile_card_background_rings
import id.homebase.resources.profile_card_background_grid
import id.homebase.resources.profile_card_background_checker
import id.homebase.resources.profile_card_background_zigzag
import id.homebase.resources.profile_card_background_confetti
import id.homebase.resources.profile_card_background_contours
import id.homebase.resources.profile_card_background_halftone
import id.homebase.resources.profile_card_background_sparkles
import id.homebase.resources.profile_card_background_speckle
import id.homebase.resources.profile_card_background_soft_dots
import id.homebase.resources.profile_card_background_halftone_camo
import id.homebase.resources.profile_card_background_bold_blobs
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import org.jetbrains.compose.resources.StringResource

object CardBackgrounds {
    const val NONE = "none"
    const val GRADIENT = "gradient"
    const val PHOTO = "photo"
    const val WALLPAPER = "wallpaper"
    val BACKDROPS = listOf(GRADIENT, PHOTO, WALLPAPER)
    val DIRECTIONS = listOf("down", "diagonal", "across", "glow")
    const val HEADER = "header"
    val SOURCES = listOf(PHOTO, HEADER)
    val DIMS get() = PHOTO_DIM.keys.toList()
    const val DEFAULT_DIRECTION = "down"
    const val DEFAULT_DIM = "medium"
    const val MIN_STRENGTH = 0.1
    const val DEFAULT_STRENGTH = 0.3
    // A card saved with a name draws as it did.
    private val NAMED_STRENGTHS = mapOf("subtle" to DEFAULT_STRENGTH, "medium" to 0.6, "bold" to 1.0)

    /** The web's patternStrength: a number clamped to 0.1..1 at 2 decimals, or a legacy name. */
    fun strengthOf(value: JsonPrimitive): Double? =
        if (value.isString) NAMED_STRENGTHS[value.content] else value.doubleOrNull?.takeIf { it.isFinite() }?.let(::roundedStrength)

    fun roundedStrength(value: Double): Double = (value.coerceIn(MIN_STRENGTH, 1.0) * 100).roundToInt() / 100.0

    fun isPattern(id: String?): Boolean = id != null && id != NONE && id !in BACKDROPS

    /** In the ground and its [statementShade], whole at bold (their default) and toned down below it. */
    val STATEMENTS = listOf("soft-dots", "halftone-camo", "bold-blobs")

    fun takesStrength(id: String?, design: String): Boolean = isPattern(id) && id != presetFor(design)

    fun defaultStrength(id: String?): Double = if (id in STATEMENTS) 1.0 else DEFAULT_STRENGTH
    private val SHARED = listOf("dots", "waves", "lines", "rings", "grid", "checker", "zigzag", "confetti", "contours", "halftone", "sparkles")
    private val EXTRA = mapOf(
        CardDesign.BOARD to "circles",
        CardDesign.COLLAGE to "blobs",
        CardDesign.POSTER to "circles",
        CardDesign.DOSSIER to "lines",
        CardDesign.LINKS to "blobs",
    )

    private val PRESET = mapOf(CardDesign.BOARD to "circles", CardDesign.COLLAGE to "speckle")

    /** What the web preset draws with no override (odin-js cards/presets.ts ground.art). */
    fun presetFor(design: String): String = PRESET[design] ?: NONE

    /** What a design offers, the preset's own first; Poster's ground is already a photo, so it takes no backdrop. */
    fun variantsFor(design: String): List<String> =
        (listOf(presetFor(design)) + STATEMENTS + BACKDROPS.takeIf { design != CardDesign.POSTER }.orEmpty() + listOfNotNull(EXTRA[design]) + SHARED + NONE).distinct()

    /** An unknown value falls back to the preset's pattern. */
    internal fun known(value: String?): String? = value?.takeIf { v -> v == NONE || v in STATEMENTS || v in SHARED || v in EXTRA.values || v in BACKDROPS }
}

internal fun backgroundLabel(id: String): StringResource = when (id) {
    "circles" -> MR.string.profile_card_background_circles
    "waves" -> MR.string.profile_card_background_waves
    "dots" -> MR.string.profile_card_background_dots
    "blobs" -> MR.string.profile_card_background_blobs
    "lines" -> MR.string.profile_card_background_lines
    "rings" -> MR.string.profile_card_background_rings
    "grid" -> MR.string.profile_card_background_grid
    "checker" -> MR.string.profile_card_background_checker
    "zigzag" -> MR.string.profile_card_background_zigzag
    "confetti" -> MR.string.profile_card_background_confetti
    "contours" -> MR.string.profile_card_background_contours
    "halftone" -> MR.string.profile_card_background_halftone
    "sparkles" -> MR.string.profile_card_background_sparkles
    "speckle" -> MR.string.profile_card_background_speckle
    "soft-dots" -> MR.string.profile_card_background_soft_dots
    "halftone-camo" -> MR.string.profile_card_background_halftone_camo
    "bold-blobs" -> MR.string.profile_card_background_bold_blobs
    CardBackgrounds.GRADIENT -> MR.string.profile_card_background_gradient
    CardBackgrounds.PHOTO -> MR.string.profile_card_background_photo
    CardBackgrounds.WALLPAPER -> MR.string.profile_card_background_wallpaper
    else -> MR.string.profile_card_background_none
}

internal fun DrawScope.backgroundPattern(id: String, color: Color) {
    val w = size.width
    val h = size.height
    when (id) {
        "circles" -> {
            drawCircle(color, radius = w * 0.34f, center = Offset(w * 0.85f, h * 0.15f))
            drawCircle(color, radius = w * 0.22f, center = Offset(w * 0.1f, h * 0.9f))
            drawCircle(color, radius = w * 0.45f, center = Offset(w * 0.85f, h * 0.15f), style = Stroke(w * 0.03f))
        }
        "waves" -> {
            val stroke = Stroke(h * 0.045f)
            for (row in 0 until 3) {
                val y = h * (0.3f + row * 0.22f)
                val path = Path().apply {
                    moveTo(0f, y)
                    cubicTo(w * 0.25f, y - h * 0.12f, w * 0.25f, y - h * 0.12f, w * 0.5f, y)
                    cubicTo(w * 0.75f, y + h * 0.12f, w * 0.75f, y + h * 0.12f, w, y)
                }
                drawPath(path, color, style = stroke)
            }
        }
        "dots" -> for (c in 0 until 5) for (r in 0 until 5) {
            drawCircle(color, radius = w * 0.04f, center = Offset(w * (0.12f + c * 0.19f), h * (0.12f + r * 0.19f)))
        }
        "blobs" -> {
            val path = Path().apply {
                moveTo(w * 0.55f, h * 0.05f)
                cubicTo(w * 1.05f, h * 0.0f, w * 1.0f, h * 0.55f, w * 0.7f, h * 0.55f)
                cubicTo(w * 0.4f, h * 0.55f, w * 0.2f, h * 0.15f, w * 0.55f, h * 0.05f)
                close()
            }
            drawPath(path, color)
            drawCircle(color, radius = w * 0.2f, center = Offset(w * 0.2f, h * 0.82f))
        }
        "lines" -> {
            for (i in 0 until 6) {
                val x = w * (i * 0.25f - 0.2f)
                drawLine(color, Offset(x, h), Offset(x + w * 0.6f, 0f), strokeWidth = h * 0.04f)
            }
        }
        "rings" -> for (k in 1..4) {
            drawCircle(color, radius = w * 0.25f * k, center = Offset(w * 0.15f, h * 0.85f), style = Stroke(w * 0.03f))
        }
        "grid" -> {
            for (i in 1..4) drawLine(color, Offset(w * i / 5f, 0f), Offset(w * i / 5f, h), strokeWidth = w * 0.015f)
            for (j in 1..7) drawLine(color, Offset(0f, h * j / 8f), Offset(w, h * j / 8f), strokeWidth = w * 0.015f)
        }
        "checker" -> {
            val side = w / 5f
            for (c in 0 until 5) for (r in 0 until 8) {
                if ((c + r) % 2 == 0) drawRect(color, Offset(c * side, r * h / 8f), Size(side, h / 8f))
            }
        }
        "zigzag" -> for (k in 0 until 5) {
            val y = h * (0.15f + k * 0.18f)
            val path = Path().apply {
                moveTo(0f, y)
                for (i in 1..4) lineTo(w * i / 4f, if (i % 2 == 0) y else y + h * 0.06f)
            }
            drawPath(path, color, style = Stroke(h * 0.025f))
        }
        "confetti" -> CONFETTI.forEach { (cx, cy) ->
            val t = w * 0.07f
            val path = Path().apply {
                moveTo(w * cx, h * cy - t)
                lineTo(w * cx + t, h * cy + t)
                lineTo(w * cx - t, h * cy + t)
                close()
            }
            drawPath(path, color)
        }
        "contours" -> {
            for (k in 1..4) contour(color, Offset(w * 0.7f, h * 0.35f), Size(w * 0.15f * k, h * 0.08f * k))
            for (k in 1..3) contour(color, Offset(w * 0.2f, h * 0.8f), Size(w * 0.15f * k, h * 0.08f * k))
        }
        "halftone" -> for (c in 0 until 6) for (r in 0 until 10) {
            drawCircle(color, radius = w * (0.01f + r * 0.007f), center = Offset(w * (0.08f + c * 0.168f), h * (0.05f + r * 0.1f)))
        }
        "speckle" -> for (c in 0 until 9) for (r in 0 until 14) {
            drawCircle(color, radius = w * 0.008f, center = Offset(w * (0.06f + c * 0.11f + (r % 3) * 0.03f), h * (0.04f + r * 0.07f)))
        }
        "sparkles" -> SPARKLES.forEach { (cx, cy, size) ->
            val x = w * cx
            val y = h * cy
            val t = w * size
            val path = Path().apply {
                moveTo(x, y - t)
                quadraticTo(x, y, x + t, y)
                quadraticTo(x, y, x, y + t)
                quadraticTo(x, y, x - t, y)
                quadraticTo(x, y, x, y - t)
                close()
            }
            drawPath(path, color)
        }
    }
}

// x, y pairs of a closed curve through their midpoints, as fractions of the card. Mirrored in odin-js cards/parts/Background.tsx.
private val BOLD_BLOBS = listOf(
    floatArrayOf(-0.1f, -0.1f, 0.5f, -0.1f, 0.55f, 0.05f, 0.42f, 0.1f, 0.48f, 0.2f, 0.3f, 0.24f, 0.18f, 0.17f, 0.05f, 0.26f, -0.1f, 0.22f),
    floatArrayOf(0.7f, 0.08f, 0.88f, 0.02f, 1.1f, 0.05f, 1.1f, 0.45f, 0.95f, 0.42f, 0.9f, 0.3f, 0.75f, 0.34f, 0.66f, 0.22f, 0.78f, 0.16f),
    floatArrayOf(0f, 0.4f, 0.22f, 0.33f, 0.4f, 0.38f, 0.5f, 0.5f, 0.38f, 0.56f, 0.42f, 0.66f, 0.22f, 0.68f, 0.12f, 0.58f, -0.1f, 0.62f, -0.1f, 0.42f),
    floatArrayOf(0.62f, 0.55f, 0.8f, 0.5f, 1.1f, 0.58f, 1.1f, 0.78f, 0.88f, 0.74f, 0.78f, 0.82f, 0.6f, 0.72f),
    floatArrayOf(-0.1f, 0.8f, 0.15f, 0.76f, 0.3f, 0.84f, 0.5f, 0.82f, 0.6f, 0.95f, 0.45f, 1.1f, -0.1f, 1.1f),
)
private val CAMO = listOf(
    floatArrayOf(-0.1f, -0.1f, 0.6f, -0.1f, 0.7f, 0.08f, 0.5f, 0.14f, 0.55f, 0.28f, 0.3f, 0.32f, 0.2f, 0.22f, -0.1f, 0.3f),
    floatArrayOf(0.62f, 0.2f, 0.9f, 0.15f, 1.1f, 0.2f, 1.1f, 0.6f, 0.85f, 0.55f, 0.78f, 0.45f, 0.58f, 0.42f, 0.68f, 0.32f),
    floatArrayOf(-0.1f, 0.45f, 0.2f, 0.4f, 0.45f, 0.5f, 0.5f, 0.65f, 0.3f, 0.7f, 0.22f, 0.82f, -0.1f, 0.8f),
    floatArrayOf(0.45f, 0.78f, 0.7f, 0.68f, 0.95f, 0.72f, 1.1f, 0.85f, 1.1f, 1.1f, 0.4f, 1.1f, 0.5f, 0.95f),
)
private const val CAMO_CORE = 0.6f

private fun DrawScope.blobPath(blob: FloatArray, k: Float = 1f): Path {
    val n = blob.size / 2
    val cx = (0 until n).sumOf { blob[it * 2].toDouble() }.toFloat() / n
    val cy = (0 until n).sumOf { blob[it * 2 + 1].toDouble() }.toFloat() / n
    val points = List(n) { Offset((cx + (blob[it * 2] - cx) * k) * size.width, (cy + (blob[it * 2 + 1] - cy) * k) * size.height) }
    fun mid(i: Int) = (points[i % n] + points[(i + 1) % n]) / 2f
    return Path().apply {
        mid(n - 1).let { moveTo(it.x, it.y) }
        for (i in 0 until n) mid(i).let { quadraticTo(points[i].x, points[i].y, it.x, it.y) }
        close()
    }
}

/** The statement patterns in their shade over the ground, as odin-js draws them. */
private fun DrawScope.statementPattern(id: String, shade: Color) {
    val w = size.width
    when (id) {
        "soft-dots" -> {
            val step = w / 8f
            val centre = Offset(step / 2, step / 2)
            val dot = Brush.radialGradient(0.3f to shade, 1f to shade.copy(alpha = 0f), center = centre, radius = step * 0.45f)
            for (c in 0 until 8) for (r in 0..(size.height / step).toInt()) {
                translate(c * step, r * step) { drawCircle(dot, radius = step * 0.45f, center = centre) }
            }
        }
        "halftone-camo" -> {
            val step = w / 25f
            val dots = List(25 * ((size.height / step).toInt() + 1)) { Offset(step * (it % 25 + 0.5f), step * (it / 25 + 0.5f)) }
            CAMO.forEach { blob ->
                clipPath(blobPath(blob)) { drawPoints(dots, PointMode.Points, shade, strokeWidth = step * 0.64f, cap = StrokeCap.Round) }
                drawPath(blobPath(blob, CAMO_CORE), shade)
            }
        }
        "bold-blobs" -> BOLD_BLOBS.forEach { drawPath(blobPath(it), shade) }
    }
}

// Mirrored in odin-js cards/parts/Background.tsx.
private val CONFETTI = listOf(0.15f to 0.1f, 0.7f to 0.18f, 0.4f to 0.32f, 0.85f to 0.45f, 0.2f to 0.55f, 0.6f to 0.68f, 0.3f to 0.85f, 0.8f to 0.9f)
private val SPARKLES = listOf(
    Triple(0.2f, 0.15f, 0.08f),
    Triple(0.75f, 0.3f, 0.12f),
    Triple(0.35f, 0.55f, 0.06f),
    Triple(0.8f, 0.7f, 0.09f),
    Triple(0.15f, 0.85f, 0.1f),
)

private fun DrawScope.contour(color: Color, center: Offset, radii: Size) =
    drawOval(color, Offset(center.x - radii.width, center.y - radii.height), Size(radii.width * 2, radii.height * 2), style = Stroke(size.width * 0.02f))

// Light pairs carry dark ink, dark pairs light ink. Append only: the golden backgrounds fixture samples the first ones.
internal val GRADIENTS = listOf(
    "#FBD3C4" to "#F6B6CF",
    "#FDE7B0" to "#F8C6A0",
    "#CDEBDF" to "#BFD9F6",
    "#E3DAF7" to "#F7D7E8",
    "#EDE6DA" to "#D9E4EC",
    "#FF8A65" to "#C2185B",
    "#2E6FB5" to "#1F7A70",
    "#14213D" to "#5A3FB5",
    "#1F4E3D" to "#0E1E16",
    "#3A1708" to "#9A3B26",
    "#1B1F24" to "#4A505E",
    "#FFF3B0" to "#FFC8A2",
    "#D4F5E9" to "#9EE0C8",
    "#CFE8FF" to "#9CCBF2",
    "#FFD6E0" to "#CDB8FF",
    "#F9D976" to "#F39F86",
    "#0F2027" to "#2C5364",
    "#41295A" to "#2F0743",
    "#0B0B1E" to "#2A2A6B",
)

internal const val READABLE = 4.5f
private const val READABLE_GRAPHIC = 3f

internal fun contrast(a: Color, b: Color): Float {
    val light = maxOf(a.luminance(), b.luminance())
    val dark = minOf(a.luminance(), b.luminance())
    return (light + 0.05f) / (dark + 0.05f)
}

/** A ready-made mesh: a blend of its stops in [direction] under soft glows of all but the first (odin-js parts/Background.tsx). */
internal class MeshGradient(val stops: List<String>, val direction: String)

// Append only, as GRADIENTS.
internal val MESH_GRADIENTS = listOf(
    MeshGradient(listOf("#C8B6FF", "#E7C6FF", "#FFC8DD", "#FFD6A5"), "diagonal"),
    MeshGradient(listOf("#FFD6A5", "#FFADAD", "#FFC6FF"), "glow"),
    MeshGradient(listOf("#CDEAE5", "#9ED8DB", "#B8E0D2", "#EAF4F4"), "across"),
    MeshGradient(listOf("#0B1E3F", "#1B998B", "#7F5AF0", "#2CB67D"), "down"),
    MeshGradient(listOf("#FFB4A2", "#E5989B", "#B5838D", "#FFCDB2"), "down"),
    MeshGradient(listOf("#FFF3B0", "#FFD166", "#F4A261"), "diagonal"),
    MeshGradient(listOf("#3C0D3E", "#8E2C6E", "#F15BB5", "#6A0572"), "glow"),
    MeshGradient(listOf("#E0FBFC", "#C2F0E4", "#B9FBC0"), "across"),
    MeshGradient(listOf("#1F1D36", "#3F3351", "#864879"), "down"),
    MeshGradient(listOf("#0D0628", "#240046", "#5A189A", "#9D4EDD"), "glow"),
    MeshGradient(listOf("#F5EBE0", "#E3D5CA", "#D5BDAF", "#FFF1E6"), "diagonal"),
    MeshGradient(listOf("#FFCDB2", "#FF8C69", "#FFB4A2", "#FFE5D9"), "across"),
)

/** The web needs from and to beside the stops, as the first and last, so an older reader draws a two-colour gradient. */
internal fun MeshGradient.backdrop(kept: CardBackdrop) = kept.copy(from = stops.first(), to = stops.last(), direction = direction, stops = stops)

internal fun CardBackdrop.gradientStops(): List<String> = stops ?: listOfNotNull(from, to)

internal fun List<String>.sameColours(other: List<String>) = size == other.size && zip(other).all { (a, b) -> a.equals(b, ignoreCase = true) }

internal fun CardBackdrop.isMesh(mesh: MeshGradient) = stops?.sameColours(mesh.stops) == true

internal fun CardBackdrop.readableWith(ink: Color, accent: Color?): CardBackdrop? {
    if (readsOn(ink, accent, *gradientStops().toTypedArray())) return this
    return gradientsReadableWith(ink, accent).firstOrNull()?.let { (f, t) -> copy(from = f, to = t, stops = null) }
}

internal fun isPresetGradient(pair: Pair<String, String>) = GRADIENTS.any { it.toList().sameColours(pair.toList()) }

internal fun CardBackdrop.isPresetGradient(): Boolean = from != null && to != null &&
    if (stops != null) MESH_GRADIENTS.any(::isMesh) else isPresetGradient(from to to)

internal fun gradientsReadableWith(ink: Color, accent: Color? = null): List<Pair<String, String>> =
    GRADIENTS.filter { (from, to) -> readsOn(ink, accent, from, to) }

internal fun readsOn(ink: Color, accent: Color?, vararg stops: String) = stops.map { Color(hexToArgb(it)) }.all {
    contrast(ink, it) >= READABLE && (accent == null || contrast(accent, it) >= READABLE_GRAPHIC)
}

/** Mirrors odin-js parts/Background.tsx: what the web draws for each direction, with a mesh's glows over the blend. */
internal fun DrawScope.drawGradient(stops: List<Color>, direction: String, mesh: Boolean = false) {
    val w = size.width
    val h = size.height
    when (direction) {
        // CSS radial-gradient(130% 90% at 50% 0%) is an ellipse: a circle of the x radius squashed on y.
        "glow" -> ellipse(Offset(w / 2f, 0f), w * 1.3f, h * 0.9f) { center, radius -> Brush.radialGradient(stops, center, radius) }
        "diagonal" -> drawRect(Brush.linearGradient(stops, start = Offset.Zero, end = Offset(w, h)))
        "across" -> drawRect(Brush.horizontalGradient(stops))
        else -> drawRect(Brush.verticalGradient(stops))
    }
    if (!mesh) return
    // CSS paints the first layer on top, so the glows go down last to first; each fades to its own colour at no alpha.
    val glows = MESH_GLOWS[direction] ?: MESH_GLOWS.getValue(CardBackgrounds.DEFAULT_DIRECTION)
    stops.drop(1).zip(glows).asReversed().forEach { (colour, at) ->
        ellipse(Offset(w * at.x, h * at.y), w * 0.6f, h * 0.5f) { center, radius ->
            Brush.radialGradient(0f to colour, 0.7f to colour.copy(alpha = 0f), center = center, radius = radius)
        }
    }
}

private fun DrawScope.ellipse(center: Offset, rx: Float, ry: Float, brush: (Offset, Float) -> Brush) =
    scale(1f, ry / rx, pivot = center) {
        val top = center.y - center.y * rx / ry
        drawRect(brush(center, rx), topLeft = Offset(0f, top), size = Size(size.width, size.height * rx / ry))
    }

private val MESH_GLOWS = mapOf(
    "down" to listOf(Offset(0.15f, 0.18f), Offset(0.85f, 0.52f), Offset(0.25f, 0.88f)),
    "diagonal" to listOf(Offset(0.88f, 0.12f), Offset(0.12f, 0.58f), Offset(0.72f, 0.92f)),
    "across" to listOf(Offset(0.22f, 0.82f), Offset(0.58f, 0.14f), Offset(0.94f, 0.68f)),
    "glow" to listOf(Offset(0.18f, 0.12f), Offset(0.84f, 0.28f), Offset(0.5f, 0.86f)),
)

internal val BACKGROUND_TILE_HEIGHT = 72.dp

internal val PHOTO_DIM = mapOf("light" to 0.25f, "medium" to 0.45f, "strong" to 0.65f)

// The tiles draw patterns in the ink, stronger than the card's accent wash, so the strength reads at tile size: 0.22 at 0.3, 0.42 at 0.6, 0.7 at 1.
internal fun patternPreviewAlpha(strength: Double?): Float {
    val s = (strength ?: CardBackgrounds.DEFAULT_STRENGTH).toFloat()
    return when {
        s >= 0.6f -> 0.42f + (s - 0.6f) * 0.7f
        s >= 0.3f -> 0.22f + (s - 0.3f) * 2f / 3f
        else -> s * 0.22f / 0.3f
    }
}

@Composable
internal fun BackgroundTileFrame(
    selected: Boolean,
    enabled: Boolean,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    val ring = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
    val interactions = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .size(width = 56.dp, height = BACKGROUND_TILE_HEIGHT)
            .clip(shape)
            .border(if (selected) 2.5.dp else 1.dp, ring, shape)
            .selectable(selected, interactions, LocalIndication.current, enabled, Role.RadioButton, onClick)
            .semantics { contentDescription = description },
        content = content,
    )
}

@Composable
internal fun BackgroundTile(
    id: String,
    selected: Boolean,
    enabled: Boolean,
    ground: Color,
    ink: Color,
    description: String,
    strength: Double? = null,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) = BackgroundTileFrame(selected, enabled, description, onClick, modifier) {
    val shade = remember(ground) { Color(hexToArgb(statementShade(argbToHex(ground.toArgb())))) }
    Canvas(Modifier.fillMaxSize()) {
        drawRect(ground)
        when (id) {
            in CardBackgrounds.STATEMENTS -> statementPattern(id, shade.copy(alpha = (strength ?: CardBackgrounds.defaultStrength(id)).toFloat()))
            CardBackgrounds.NONE -> drawLine(ink.copy(alpha = 0.5f), Offset(size.width * 0.2f, size.height * 0.8f), Offset(size.width * 0.8f, size.height * 0.2f), strokeWidth = 3f)
            else -> backgroundPattern(id, ink.copy(alpha = patternPreviewAlpha(strength)))
        }
    }
}
