package id.homebase.core.widget

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.PagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import id.homebase.resources.MR
import id.homebase.resources.media_carousel_next
import id.homebase.resources.media_carousel_previous
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/** A round button at a pager's side that turns to the page before or after. */
@Composable
fun PageArrow(
    icon: ImageVector,
    contentDescription: String,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    FilledTonalIconButton(onClick = onClick, modifier = modifier.padding(horizontal = 8.dp)) {
        Icon(imageVector = icon, contentDescription = contentDescription)
    }
}

/** The two [PageArrow]s over a pager that fills the same box. Not focusable: the arrow keys stay with the pager. */
@Composable
fun PageArrows(pagerState: PagerState, visible: () -> Boolean) {
    val scope = rememberCoroutineScope()
    val turn = { step: Int -> scope.launch { pagerState.animateScrollToPage(pagerState.targetPage + step) } }
    val unfocused = Modifier.focusProperties { canFocus = false }
    AnimatedVisibility(visible(), Modifier.fillMaxSize(), enter = fadeIn(), exit = fadeOut()) {
        Box {
            if (pagerState.targetPage > 0) {
                PageArrow(Icons.AutoMirrored.Filled.KeyboardArrowLeft, stringResource(MR.string.media_carousel_previous), unfocused.align(Alignment.CenterStart)) { turn(-1) }
            }
            if (pagerState.targetPage < pagerState.pageCount - 1) {
                PageArrow(Icons.AutoMirrored.Filled.KeyboardArrowRight, stringResource(MR.string.media_carousel_next), unfocused.align(Alignment.CenterEnd)) { turn(1) }
            }
        }
    }
}
