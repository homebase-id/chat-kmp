package id.homebase.chat.widget

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.video.VideoPreloader
import id.homebase.chat.conversationlist.FullScreenOverlay
import id.homebase.chat.services.LocalAttachmentContext
import id.homebase.chat.widget.video.MotionClipPlayer
import id.homebase.chat.widget.video.playsMotionClips
import id.homebase.chat.widget.video.toVideoData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

/** One opening of a Live or motion photo (THUMBNAILS.md, "Live and motion photos"). */
internal class MotionState(val clip: FullScreenOverlay.VideoPlayerData, play: Boolean) {
    var playing by mutableStateOf(play)
        private set
    var visible by mutableStateOf(false)
        private set
    var preloaded by mutableStateOf(false)
    /** Whether the viewer has landed once; a native video view can't follow its flight. */
    var arrived by mutableStateOf(false)
    val alpha = Animatable(0f)
    val shown by derivedStateOf { playing || alpha.value > 0f }
    val mounted get() = shown && preloaded && arrived

    fun onFirstFrame() {
        if (playing) visible = true
    }

    fun stop() {
        playing = false
        visible = false
    }
}

internal fun FullScreenOverlay.ViewMessageData.motionPlayer(clip: PayloadDescriptor) = FullScreenOverlay.VideoPlayerData(
    fileId = fileId,
    driveId = driveId,
    payloadKey = clip.key,
    // A public post's payload can have an IV, and is plaintext all the same.
    keyHeader = if (isEncrypted) clip.keyHeaderIn(keyHeader) else KeyHeader.empty(),
    payload = clip,
    isEncrypted = isEncrypted,
    peer = peer,
)

/** The player for [payload] as a page of this viewer; null for a photo, and for a video not uploaded yet that isn't on this device. */
internal fun FullScreenOverlay.ViewMessageData.videoPlayer(payload: PayloadDescriptor, local: LocalAttachmentContext?): FullScreenOverlay.VideoPlayerData? {
    val localFile = (local as? LocalAttachmentContext.Video)?.localFilePath
    if (!payload.isVideo() || (isEncrypted && payload.iv == null && localFile == null)) return null
    return motionPlayer(payload).copy(
        localFilePath = localFile,
        uploadMessageId = messageId.takeIf { localFile != null },
        messageId = messageId,
        title = title,
        userDate = userDate,
        caption = content,
    )
}

@Composable
internal fun rememberMotionState(viewer: FullScreenOverlay.ViewMessageData, clip: PayloadDescriptor?, settled: Boolean, replay: Int = 0, landed: Boolean = true): MotionState? {
    if (clip == null || !playsMotionClips) return null
    val motion = remember(viewer, clip, settled, replay) { MotionState(viewer.motionPlayer(clip), play = settled) }
    if (landed) SideEffect { motion.arrived = true }
    if (settled) {
        val preloader = koinInject<VideoPreloader>()
        // Played from the payload cache once this is done, so an opening downloads it once; swiping away cancels it.
        LaunchedEffect(motion) {
            withContext(Dispatchers.Default) { preloader.preload(motion.clip.toVideoData()) }
            motion.preloaded = true
        }
    }
    LaunchedEffect(motion) {
        snapshotFlow { motion.visible }.collectLatest { motion.alpha.animateTo(if (it) 1f else 0f, tween(MOTION_FADE_MS)) }
    }
    return motion
}

/** Seen before the photo's own gestures and not consumed, so the touch that stops the clip zooms or swipes the photo too. */
internal fun Modifier.stopsMotionOnTouch(motion: MotionState?): Modifier =
    if (motion == null) this else pointerInput(motion) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            motion.stop()
        }
    }

@Composable
internal fun MotionClipUnderPhoto(motion: MotionState, modifier: Modifier) {
    // A new player per opening: onFirstFrame fires once per mount.
    key(motion) {
        MotionClipPlayer(
            data = motion.clip,
            modifier = modifier,
            onFirstFrame = motion::onFirstFrame,
            onEnded = motion::stop,
            onError = motion::stop,
        )
    }
}

private const val MOTION_FADE_MS = 300
