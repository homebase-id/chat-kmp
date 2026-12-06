package id.homebase.chat.widget.video

import android.content.Context
import android.view.LayoutInflater
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.media3.ui.PlayerView
import id.homebase.chat.R

/**
 * ExoPlayer draws the first frame stretched to the whole view until PlayerView fits it: the surface stays transparent,
 * and the first frame unreported, until it is both rendered ([FittedFirstFrame.rendered]) and fitted.
 */
internal class FittedSurface(onFirstFrame: () -> Unit) {
    var painted by mutableStateOf(false)
        private set
    private var view: PlayerView? = null
    val firstFrame = FittedFirstFrame {
        painted = true
        // Here, not in the AndroidView's update: that is posted, a frame after the caller has dropped its still.
        view?.let(::show)
        onFirstFrame()
    }

    /** The TextureView layout: a SurfaceView ignores the alpha that hides the first frame. */
    fun inflate(context: Context): PlayerView =
        (LayoutInflater.from(context).inflate(R.layout.homebase_video_player_view, null) as PlayerView)
            .apply { setAspectRatioListener { _, _, _ -> firstFrame.fitted() } }
            .also { view = it }

    // The TextureView stays opaque: some Adreno/Mali drivers read uninitialised warm-up memory as alpha.
    fun show(view: PlayerView) {
        view.videoSurfaceView?.alpha = if (painted) 1f else 0f
    }

    fun release(view: PlayerView?) {
        firstFrame.close()
        view?.setAspectRatioListener(null)
        this.view = null
    }
}

@Composable
internal fun rememberFittedSurface(key: Any?, onFirstFrame: (() -> Unit)?): FittedSurface {
    val report by rememberUpdatedState(onFirstFrame)
    return remember(key) { FittedSurface { report?.invoke() } }
}
