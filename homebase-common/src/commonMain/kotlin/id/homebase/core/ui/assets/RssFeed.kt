package id.homebase.core.ui.assets

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.group
import androidx.compose.ui.unit.dp

private const val RssPath = "M6.18 15.64a2.18 2.18 0 1 1 0 4.36a2.18 2.18 0 1 1 0-4.36zM4 4.44v2.83c7.03 0 12.73 5.7 12.73 12.73h2.83c0-8.59-6.97-15.56-15.56-15.56zM4 10.1v2.83c3.9 0 7.07 3.17 7.07 7.07h2.83c0-5.47-4.43-9.9-9.9-9.9z"

/** Material's RSS glyph cropped to fill the same live area as the other tab icons. */
val HomebaseIcons.RssFeed: ImageVector
    get() {
        _RssFeed?.let { return it }
        return ImageVector.Builder(
            name = "RssFeed",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 20f,
            viewportHeight = 20f,
        ).apply {
            group(translationX = -1.78f, translationY = -2.22f) {
                addPath(pathData = addPathNodes(RssPath), fill = SolidColor(Color.Black))
            }
        }.build().also { _RssFeed = it }
    }

// The same glyph in 1.5 lines, outer edges where the filled one's are: a hollow dot alone doesn't read at tab size.
private const val RssOutline = "M4 5.19A14.81 14.81 0 0 1 18.81 20M4 10.85A9.15 9.15 0 0 1 13.15 20" +
    "M4.75 17.82a1.43 1.43 0 1 1 2.86 0a1.43 1.43 0 1 1 -2.86 0Z"

val HomebaseIcons.RssFeedOutlined: ImageVector
    get() {
        _RssFeedOutlined?.let { return it }
        return ImageVector.Builder(
            name = "RssFeedOutlined",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 20f,
            viewportHeight = 20f,
        ).apply {
            group(translationX = -1.78f, translationY = -2.22f) {
                addPath(pathData = addPathNodes(RssOutline), stroke = SolidColor(Color.Black), strokeLineWidth = 1.5f)
            }
        }.build().also { _RssFeedOutlined = it }
    }

@Suppress("ObjectPropertyName")
private var _RssFeed: ImageVector? = null

@Suppress("ObjectPropertyName")
private var _RssFeedOutlined: ImageVector? = null
