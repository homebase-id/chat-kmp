package id.homebase.core.ui.screens.card

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import id.homebase.resources.MR
import id.homebase.resources.profile_card_colours_hue
import id.homebase.resources.profile_card_colours_shade
import id.homebase.resources.profile_card_colours_shade_state
import kotlin.math.roundToInt
import org.jetbrains.compose.resources.stringResource

internal data class Hsv(val hue: Float, val saturation: Float, val value: Float) {
    fun toHex(): String = argbToHex(Color.hsv(hue, saturation, value).toArgb())

    companion object {
        fun of(hex: String): Hsv {
            val (r, g, b) = channels(hex).map { it / 255f }
            val max = maxOf(r, g, b)
            val d = max - minOf(r, g, b)
            val hue = when {
                d == 0f -> 0f
                max == r -> ((g - b) / d).mod(6f)
                max == g -> (b - r) / d + 2
                else -> (r - g) / d + 4
            } * 60
            return Hsv(hue, if (max == 0f) 0f else d / max, max)
        }
    }
}

private val HUES = List(7) { Color.hsv(it * 60f % 360f, 1f, 1f) }
private val SQUARE_HEIGHT = 168.dp
private val SQUARE_CORNER = 16.dp
private val MIN_TOUCH_TARGET = 48.dp
private val TRACK_HEIGHT = 16.dp
private val THUMB_RADIUS = 12.dp
private const val KEY_STEP = 0.02f
private val ARROWS = mapOf(Key.DirectionLeft to (-1 to 0), Key.DirectionRight to (1 to 0), Key.DirectionDown to (0 to -1), Key.DirectionUp to (0 to 1))

// Holds the HSV being dragged, since a grey, white or black hex has no hue to come back from, even once Poster darkens it.
@Composable
internal fun HsvColourPicker(hex: String, enabled: Boolean, onHex: (String) -> Unit, modifier: Modifier = Modifier, onDragging: (Boolean) -> Unit = {}) {
    var held by remember { mutableStateOf(Hsv.of(hex)) }
    val hsv = if (held.toHex().equals(hex, ignoreCase = true)) held else Hsv.of(hex).let { if (it.saturation == 0f) it.copy(hue = held.hue) else it }
    val set = { next: Hsv ->
        held = next
        onHex(next.toHex())
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ShadeSquare(hsv, enabled, onDragging) { s, v -> set(hsv.copy(saturation = s, value = v)) }
        HueSlider(hsv, enabled, onDragging) { set(hsv.copy(hue = it)) }
    }
}

@Composable
private fun ShadeSquare(hsv: Hsv, enabled: Boolean, onDragging: (Boolean) -> Unit, onShade: (Float, Float) -> Unit) {
    val description = stringResource(MR.string.profile_card_colours_shade)
    val state = stringResource(MR.string.profile_card_colours_shade_state, (hsv.saturation * 100).roundToInt(), (hsv.value * 100).roundToInt())
    ColourArea(
        enabled = enabled,
        shape = RoundedCornerShape(SQUARE_CORNER),
        onDragging = onDragging,
        onPoint = { x, y -> onShade(x, 1 - y) },
        onNudge = { dx, dy -> onShade((hsv.saturation + dx * KEY_STEP).coerceIn(0f, 1f), (hsv.value + dy * KEY_STEP).coerceIn(0f, 1f)) },
        modifier = Modifier.height(SQUARE_HEIGHT).semantics {
            contentDescription = description
            stateDescription = state
        },
    ) {
        val radius = CornerRadius(SQUARE_CORNER.toPx())
        drawRoundRect(Color.hsv(hsv.hue, 1f, 1f), cornerRadius = radius)
        drawRoundRect(Brush.horizontalGradient(listOf(Color.White, Color.White.copy(alpha = 0f))), cornerRadius = radius)
        drawRoundRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)), cornerRadius = radius)
        thumb(Offset(hsv.saturation * size.width, (1 - hsv.value) * size.height), Color.hsv(hsv.hue, hsv.saturation, hsv.value))
    }
}

@Composable
private fun HueSlider(hsv: Hsv, enabled: Boolean, onDragging: (Boolean) -> Unit, onHue: (Float) -> Unit) {
    val description = stringResource(MR.string.profile_card_colours_hue)
    ColourArea(
        enabled = enabled,
        shape = CircleShape,
        onDragging = onDragging,
        onPoint = { x, _ -> onHue(x * 360f) },
        onNudge = { dx, dy -> onHue((hsv.hue + (dx + dy) * 360f * KEY_STEP).coerceIn(0f, 360f)) },
        modifier = Modifier.height(MIN_TOUCH_TARGET).semantics {
            contentDescription = description
            progressBarRangeInfo = ProgressBarRangeInfo(hsv.hue, 0f..360f)
            if (enabled) setProgress { onHue(it.coerceIn(0f, 360f)); true }
        },
    ) {
        val track = TRACK_HEIGHT.toPx()
        drawRoundRect(
            Brush.horizontalGradient(HUES),
            topLeft = Offset(0f, (size.height - track) / 2),
            size = Size(size.width, track),
            cornerRadius = CornerRadius(track / 2),
        )
        thumb(Offset(hsv.hue / 360f * size.width, size.height / 2), Color.hsv(hsv.hue, 1f, 1f))
    }
}

// One gesture covers a tap and a drag, and consuming it from the down keeps the sheet from scrolling under the finger.
@Composable
private fun ColourArea(
    enabled: Boolean,
    shape: Shape,
    onDragging: (Boolean) -> Unit,
    onPoint: (Float, Float) -> Unit,
    onNudge: (dx: Int, dy: Int) -> Unit,
    modifier: Modifier,
    draw: DrawScope.() -> Unit,
) {
    val point by rememberUpdatedState(onPoint)
    val dragging by rememberUpdatedState(onDragging)
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    Canvas(
        modifier
            .fillMaxWidth()
            .focusRing(focused, shape, MaterialTheme.colorScheme.secondary, outset = 3.dp)
            .focusable(enabled, interactions)
            .onKeyEvent { event ->
                val (dx, dy) = ARROWS[event.key] ?: return@onKeyEvent false
                if (enabled && event.type == KeyEventType.KeyDown) onNudge(dx, dy)
                enabled
            }
            .handCursor(enabled)
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                fun report(at: Offset) = point((at.x / size.width).coerceIn(0f, 1f), (at.y / size.height).coerceIn(0f, 1f))
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    dragging(true)
                    try {
                        report(down.position)
                        drag(down.id) {
                            it.consume()
                            report(it.position)
                        }
                    } finally {
                        dragging(false)
                    }
                }
            },
        onDraw = draw,
    )
}

private fun DrawScope.thumb(center: Offset, fill: Color) {
    val radius = THUMB_RADIUS.toPx()
    drawCircle(Color.Black.copy(alpha = 0.18f), radius + 1.5.dp.toPx(), center)
    drawCircle(fill, radius, center)
    drawCircle(Color.White, radius - 1.5.dp.toPx(), center, style = Stroke(3.dp.toPx()))
}
