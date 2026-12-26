package id.homebase.chat.widget.video

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.abs

/** What [VideoPlayback]'s commands reach: the player of the surface it is attached to. */
interface VideoPlaybackDriver {
    fun play()
    fun pause()
    fun seekTo(positionMs: Long)

    /** 1 plays, 0 pauses, ±2 scans (iOS only); false when the player can't take [rate], and nothing changed. */
    fun setRate(rate: Float): Boolean = when (rate) {
        0f -> { pause(); true }
        1f -> { play(); true }
        else -> false
    }
}

/**
 * The playing video's state and commands, for controls the app draws instead of the platform's player.
 *
 * A surface given one ([VideoPlayerSurface], [LocalVideoPlayerSurface]) must, on Android, iOS and desktop alike:
 * - draw no playback controls of its own and leave every touch to the caller;
 * - [attach] a driver once it has a player and [detach] it when it leaves composition;
 * - [publish] at least every 100 ms while attached: [positionMs] in `0..durationMs`, [durationMs] 0 until known,
 *   [isPlaying] true while playback is wanted (buffering included, false once paused or ended), [isBuffering]
 *   true while it waits for data;
 * - play at [speed] with the pitch kept, by calling [FollowSpeed] while it has a player.
 *
 * [play] at the end restarts from 0. Commands with no driver attached are dropped. Web has none of this: its `<video>` keeps the browser's own
 * controls ([platformVideoControlsStyle] is null there), and its surfaces follow only the [speed] and [isCovered] of the
 * playback they are given.
 * Main thread only.
 */
@Stable
class VideoPlayback {
    var positionMs by mutableLongStateOf(0L)
        private set
    var durationMs by mutableLongStateOf(0L)
        private set
    var isPlaying by mutableStateOf(false)
        private set
    var isBuffering by mutableStateOf(false)
        private set

    var speed by mutableFloatStateOf(1f)
        private set

    /** Whether there is a player that follows [speed]. */
    var takesSpeed by mutableStateOf(false)
        private set

    /** A menu is open over the video. For web, whose `<video>` lies over all the app draws. */
    var isCovered by mutableStateOf(false)
        internal set

    val isSlow: Boolean get() = speed < 1f

    fun toggleSlowMotion() {
        speed = if (isSlow) 1f else SLOW_MOTION
    }

    /** For a surface: keeps [player] at [speed], from the start and through every change. */
    @Composable
    internal fun FollowSpeed(player: Any, apply: (Float) -> Unit) {
        DisposableEffect(this, player) {
            takesSpeed = true
            onDispose { takesSpeed = false }
        }
        LaunchedEffect(this, player, speed) { apply(speed) }
    }

    private var driver: VideoPlaybackDriver? = null

    fun attach(driver: VideoPlaybackDriver) {
        this.driver = driver
    }

    fun detach(driver: VideoPlaybackDriver) {
        if (this.driver === driver) this.driver = null
    }

    // While scrubbing, the finger owns the position: a player still seeking would publish the old one.
    internal var isScrubbing = false

    // A player reports its old time for a few polls after a seek; without this a quick second skip starts from there.
    private var seekTargetMs: Long? = null
    private var stalePublishes = 0

    fun publish(positionMs: Long, durationMs: Long, isPlaying: Boolean, isBuffering: Boolean) {
        this.durationMs = durationMs.coerceAtLeast(0L)
        val target = seekTargetMs
        // ponytail: gives up after MAX_STALE_PUBLISHES polls (about 0.3-1 s) in case a player lands elsewhere.
        val stale = target != null && abs(positionMs - target) > SEEK_SETTLED_MS && stalePublishes++ < MAX_STALE_PUBLISHES
        if (!stale) seekTargetMs = null
        if (!isScrubbing && !stale) this.positionMs = positionMs.coerceIn(0L, this.durationMs)
        this.isPlaying = isPlaying
        this.isBuffering = isBuffering
    }

    // Set now rather than at the next publish, so a quick second tap or scrub sees the new state.
    fun play() {
        val d = driver ?: return
        isPlaying = true
        d.play()
    }

    fun pause() {
        val d = driver ?: return
        isPlaying = false
        d.pause()
    }

    fun seekTo(positionMs: Long) {
        val d = driver ?: return
        val target = positionMs.coerceIn(0L, durationMs)
        this.positionMs = target
        seekTargetMs = target
        stalePublishes = 0
        d.seekTo(target)
    }

    fun skipBy(deltaMs: Long) = seekTo(positionMs + deltaMs)

    fun setRate(rate: Float): Boolean = driver?.setRate(rate) ?: false
}

/** Resumes on release only if it was playing when the drag began, as both Signal apps do. */
class ScrubSession(private val playback: VideoPlayback) {
    private var wasPlaying = false

    fun start(positionMs: Long) {
        wasPlaying = playback.isPlaying
        playback.isScrubbing = true
        playback.pause()
        playback.seekTo(positionMs)
    }

    fun move(positionMs: Long) = playback.seekTo(positionMs)

    fun stop(positionMs: Long) {
        playback.seekTo(positionMs)
        playback.isScrubbing = false
        if (wasPlaying) playback.play()
    }
}

/** Both Signal apps show ±15 s only for clips longer than 30 s. */
const val SKIP_INTERVAL_MS = 15_000L
private const val SLOW_MOTION = 0.5f
private const val SEEK_SETTLED_MS = 1_000L
private const val MAX_STALE_PUBLISHES = 10
private const val MIN_DURATION_FOR_SKIP_MS = 30_000L

fun showsSkipButtons(durationMs: Long): Boolean = durationMs > MIN_DURATION_FOR_SKIP_MS
