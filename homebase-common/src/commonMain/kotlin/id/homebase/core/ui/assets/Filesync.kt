package id.homebase.core.ui.assets

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** The Filesync logo in one colour: a cloud with the Homebase dot, the desktop app's `menu-bar.svg` cropped to an icon's live area. */
val HomebaseIcons.Filesync: ImageVector
    get() {
        _Filesync?.let { return it }
        return ImageVector.Builder(
            name = "Filesync",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 80f,
            viewportHeight = 80f,
        ).apply {
            path(fill = SolidColor(Color.Black)) {
                moveTo(18.55f, 45.75f)
                horizontalLineTo(49.9f)
                arcTo(11.55f, 11.55f, 0f, isMoreThanHalf = false, isPositiveArc = true, 49.9f, 68.85f)
                horizontalLineTo(18.55f)
                arcTo(11.55f, 11.55f, 0f, isMoreThanHalf = false, isPositiveArc = true, 18.55f, 45.75f)
                close()
            }
            path(fill = SolidColor(Color.Black)) { circle(21.85f, 47.4f, 11.55f) }
            path(fill = SolidColor(Color.Black)) { circle(38.35f, 40.8f, 16.5f) }
            path(fill = SolidColor(Color.Black)) { circle(51.55f, 50.7f, 9.9f) }
            path(fill = SolidColor(Color.Black)) { circle(63.925f, 20.175f, 9.075f) }
        }.build().also { _Filesync = it }
    }

// The filled cloud's silhouette, drawn 3 inside it so a 6 stroke ends where the filled one does.
private const val CloudOutline = "M18.55 65.85A8.55 8.55 0 0 1 13.77 50.21A8.55 8.55 0 0 1 24.92 39.42A13.5 13.5 0 1 1 51.51 43.8" +
    "A6.9 6.9 0 0 1 57.71 53.81A8.55 8.55 0 0 1 49.9 65.85L18.55 65.85Z"

val HomebaseIcons.FilesyncOutlined: ImageVector
    get() {
        _FilesyncOutlined?.let { return it }
        return ImageVector.Builder(
            name = "FilesyncOutlined",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 80f,
            viewportHeight = 80f,
        ).apply {
            addPath(addPathNodes(CloudOutline), stroke = SolidColor(Color.Black), strokeLineWidth = 6f, strokeLineJoin = StrokeJoin.Round)
            // A thinner ring, so the dot still shows a hole at 24 dp.
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 5f) { circle(63.925f, 20.175f, 6.575f) }
        }.build().also { _FilesyncOutlined = it }
    }

private fun PathBuilder.circle(cx: Float, cy: Float, r: Float) {
    moveTo(cx - r, cy)
    arcToRelative(r, r, 0f, isMoreThanHalf = true, isPositiveArc = true, 2 * r, 0f)
    arcToRelative(r, r, 0f, isMoreThanHalf = true, isPositiveArc = true, -2 * r, 0f)
    close()
}

@Suppress("ObjectPropertyName")
private var _Filesync: ImageVector? = null

@Suppress("ObjectPropertyName")
private var _FilesyncOutlined: ImageVector? = null
