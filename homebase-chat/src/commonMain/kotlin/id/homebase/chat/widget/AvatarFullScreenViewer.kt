package id.homebase.chat.widget

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import id.homebase.core.media.subsample.SubSamplingImageSource
import id.homebase.core.media.subsample.FlightEnd
import id.homebase.core.media.subsample.ZoomableSubSamplingImage
import id.homebase.core.image.uprightAspect
import id.homebase.core.media.subsample.landed
import id.homebase.core.media.subsample.sharedElementKey
import id.homebase.core.ui.ViewerHost
import id.homebase.resources.MR
import id.homebase.resources.avatar_conversation
import id.homebase.resources.menu_back
import org.jetbrains.compose.resources.stringResource

/** A screen whose profile photo opens full-screen: [avatar] is the open photo, null while closed. */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun AvatarViewerHost(
    avatar: SubSamplingImageSource?,
    title: String,
    onClose: () -> Unit,
    screen: @Composable (SharedTransitionScope, AnimatedVisibilityScope) -> Unit,
) = ViewerHost(
    open = avatar,
    onClose = onClose,
    modifier = Modifier.fillMaxSize(),
    viewer = { source, sharedTransitionScope, animatedVisibilityScope ->
        AvatarFullScreenViewer(source, title, onClose, sharedTransitionScope, animatedVisibilityScope)
    },
    screen = screen,
)

/**
 * Full-screen, pinch-zoomable viewer for a conversation's profile photo — the group photo in group
 * settings, the contact's photo in 1:1 settings. Deliberately not [ChatMediaFullScreenHost]: a
 * profile image is not a chat attachment and has no save/share/jump-to-message actions.
 */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalMaterial3Api::class, ExperimentalSharedTransitionApi::class)
@Composable
private fun AvatarFullScreenViewer(
    source: SubSamplingImageSource,
    title: String,
    onDismiss: () -> Unit,
    sharedTransitionScope: SharedTransitionScope,
    animatedVisibilityScope: AnimatedVisibilityScope,
) {
    val sharedContentStateKey = source.sharedElementKey()
    val aspect = remember(source) {
        when (source) {
            is SubSamplingImageSource.Remote -> source.imageData.uprightAspect()
            is SubSamplingImageSource.Avatar -> source.aspect
            is SubSamplingImageSource.LocalFile -> null
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            // Its bar always shows: the photo viewer's backdrop for shown chrome, on which the system's bars read.
            .background(viewerBackdrop(showUI = true)),
        contentAlignment = Alignment.Center,
    ) {
        ZoomableSubSamplingImage(
            source = source,
            contentDescription = stringResource(MR.string.avatar_conversation),
            modifier = Modifier.fillMaxSize(),
            sharedTransitionScope = sharedTransitionScope,
            animatedVisibilityScope = animatedVisibilityScope,
            sharedContentStateKey = sharedContentStateKey,
            heroContentAspect = aspect,
            flightEnd = FlightEnd.ofViewer(aspect),
            roundTile = true,
        )

        ViewerBar(visible = true, waiting = !animatedVisibilityScope.landed, modifier = Modifier.align(Alignment.TopCenter)) {
            TopAppBar(
                title = {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(MR.string.menu_back),
                        )
                    }
                },
                colors = viewerTopBarColors(),
            )
        }
    }
}
