package id.homebase.core.avatars

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.Crossfade
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.ImageLoader
import coil3.compose.AsyncImagePainter
import coil3.compose.SubcomposeAsyncImage
import coil3.compose.SubcomposeAsyncImageContent
import id.homebase.api.common.OdinId
import id.homebase.api.image.ImageSize
import id.homebase.api.image.aspectRatio
import id.homebase.core.media.subsample.FlightEnd
import id.homebase.core.media.subsample.SubSamplingImageSource
import id.homebase.core.media.subsample.avatarSharedElementKey
import id.homebase.core.media.subsample.fullScreenImageSharedBounds
import id.homebase.resources.MR
import id.homebase.resources.avatar_public
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun PublicAvatar(
    odinId: OdinId,
    initials: String?,
    options: AvatarOptions,
    modifier: Modifier = Modifier,
    onOpenImage: ((SubSamplingImageSource) -> Unit)? = null,
    /**
     * Supply both to morph this avatar into (and back out of) the full-screen viewer opened by
     * [options] `onClick`. Keyed on the identity, so it pairs with a
     * [id.homebase.core.media.subsample.SubSamplingImageSource.Avatar] for the same one.
     */
    sharedTransitionScope: SharedTransitionScope? = null,
    animatedVisibilityScope: AnimatedVisibilityScope? = null,
) {
    val imageUrl = rememberPublicAvatarUrl(odinId)

    // Defense in depth. SingletonImageLoader is also rewired to this
    // instance in AppModule.{android,desktop,native}.kt, so a caller that
    // forgets `imageLoader=` still lands on the configured loader. Passing
    // explicitly here mirrors HomebaseImage.kt:82,146 and survives any
    // future Coil upgrade that changes singleton resolution semantics.
    val imageLoader: ImageLoader = koinInject()

    // Opening the photo needs a loaded image, so an initials fallback stays inert; a navigating tap always works.
    val containerClick = options.onClick?.takeIf { onOpenImage == null }
    // Saveable: the screen leaves composition while the viewer is open, and the tile must still know it on the way back.
    var loadedAspect by rememberSaveable(odinId) { mutableStateOf<Float?>(null) }
    val imageClick = remember(odinId, onOpenImage, loadedAspect) {
        onOpenImage?.let { open -> { open(SubSamplingImageSource.Avatar(odinId, loadedAspect)) } }
    }

    var containerModifier =
        if (containerClick != null) {
            modifier
                .size(options.size)
                .clip(CircleShape)
                .clickable(onClick = containerClick)
        } else {
            modifier
                .size(options.size)
                .clip(CircleShape)
        }

    containerModifier = containerModifier.fullScreenImageSharedBounds(
        avatarSharedElementKey(odinId), sharedTransitionScope, animatedVisibilityScope, FlightEnd.ofTile(loadedAspect),
    )

    SubcomposeAsyncImage(
        model = imageUrl,
        imageLoader = imageLoader,
        contentDescription = stringResource(MR.string.avatar_public),
        contentScale = options.contentScale,
        modifier = containerModifier,
    ) {

        val state by painter.state.collectAsStateWithLifecycle()
        if (onOpenImage != null) {
            (state as? AsyncImagePainter.State.Success)?.result?.image
                ?.let { ImageSize(it.width, it.height).aspectRatio }
                ?.let { SideEffect { loadedAspect = it } }
        }

        Crossfade(
            targetState = state is AsyncImagePainter.State.Success,
            animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
            label = "publicAvatar",
        ) { loaded ->
            if (loaded) {
                SubcomposeAsyncImageContent(
                    modifier = Modifier.fillMaxSize().then(if (imageClick != null) Modifier.clickable(onClick = imageClick) else Modifier)
                )
            } else {
                FallbackAvatar(
                    initials = initials,
                    options = if (imageClick != null) options.copy(onClick = null) else options,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}
