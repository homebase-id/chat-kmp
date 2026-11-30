package id.homebase.core.ui.assets

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

// Material ships Sd and Hd but no badge for Original: Filled.Hd's badge and letter grid, with O and G cut out.
private const val OgBadge = "M19 3H5c-1.11 0-2 .9-2 2v14c0 1.1.89 2 2 2h14c1.1 0 2-.9 2-2V5c0-1.1-.9-2-2-2z" +
    "M7 9h3c.55 0 1 .45 1 1v4c0 .55-.45 1-1 1H7c-.55 0-1-.45-1-1v-4c0-.55.45-1 1-1zM7.5 10.5v3h2v-3z" +
    "M14 9h4v1.5h-3.5v3h2v-.5h-1.25v-1.25H18V14c0 .55-.45 1-1 1h-3c-.55 0-1-.45-1-1v-4c0-.55.45-1 1-1z"

val HomebaseIcons.Og: ImageVector
    get() = _Og ?: ImageVector.Builder(name = "Og", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .apply { addPath(addPathNodes(OgBadge), pathFillType = PathFillType.EvenOdd, fill = SolidColor(Color.Black)) }
        .build().also { _Og = it }

@Suppress("ObjectPropertyName")
private var _Og: ImageVector? = null
