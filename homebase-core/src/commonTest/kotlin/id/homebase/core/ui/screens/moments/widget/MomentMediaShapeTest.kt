package id.homebase.core.ui.screens.moments.widget

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class MomentMediaShapeTest {

    private fun shapedIn(width: Dp, height: Dp, photoAspect: Float): DpRect {
        var bounds: DpRect? = null
        runComposeUiTest {
            setContent {
                Box(Modifier.size(width, height)) {
                    Box(Modifier.fillMaxSize().mediaShape(photoAspect).testTag(TAG))
                }
            }
            bounds = onNodeWithTag(TAG).getBoundsInRoot()
        }
        return bounds!!
    }

    private fun assertRect(expected: DpRect, actual: DpRect) = assertTrue(
        listOf(expected.left - actual.left, expected.top - actual.top, expected.right - actual.right, expected.bottom - actual.bottom)
            .all { abs(it.value) < 1f },
        "expected $expected, was $actual",
    )

    @Test
    fun aLandscapePhotoFitsAWiderWindowWithoutBeingCut() =
        assertRect(DpRect(66.67.dp, 0.dp, 733.33.dp, 500.dp), shapedIn(800.dp, 500.dp, 4f / 3f))

    @Test
    fun aPortraitPhotoFitsAWideWindow() =
        assertRect(DpRect(212.5.dp, 0.dp, 587.5.dp, 500.dp), shapedIn(800.dp, 500.dp, 3f / 4f))

    @Test
    fun aLandscapePhotoOnAPhoneFillsTheWidthCentred() =
        assertRect(DpRect(0.dp, 235.dp, 360.dp, 505.dp), shapedIn(360.dp, 740.dp, 4f / 3f))

    @Test
    fun aPhotoTallerThanThePhoneFitsItsHeight() =
        assertRect(DpRect(21.43.dp, 0.dp, 338.57.dp, 740.dp), shapedIn(360.dp, 740.dp, 9f / 21f))

    private companion object {
        const val TAG = "media"
    }
}
