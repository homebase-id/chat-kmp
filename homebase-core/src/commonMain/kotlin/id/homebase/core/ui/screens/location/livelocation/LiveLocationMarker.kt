package id.homebase.core.ui.screens.location.livelocation

import androidx.compose.foundation.background
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import id.homebase.core.avatars.IdentityAvatar
import id.homebase.core.avatars.AvatarOptions
import id.homebase.core.avatars.FallbackAvatar
import id.homebase.resources.MR
import id.homebase.resources.live_location_age_minutes
import id.homebase.resources.live_location_marker_cd
import id.homebase.resources.live_location_you
import org.jetbrains.compose.resources.stringResource

/** Diameter of a live-location avatar dot. */
val LiveMarkerSize = 40.dp

/**
 * One map dot: a ringed avatar (self gets a primary-color ring, others a white ring for contrast
 * over tiles) plus, when the position is older than [AGE_LABEL_AFTER_MS], a small "Nm" age pill.
 */
@Composable
fun LiveLocationMarker(marker: LiveMarker, modifier: Modifier = Modifier) {
    val ringColor = if (marker.isSelf) MaterialTheme.colorScheme.primary else Color.White
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val pulseColor = MaterialTheme.colorScheme.primary
        val pulse = if (marker.isSelf) {
            rememberInfiniteTransition().animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(tween(PULSE_MS, easing = LinearOutSlowInEasing)),
            )
        } else {
            null
        }
        val ringModifier = Modifier
            .graphicsLayer() // keeps the pulse from redrawing the map under it every frame
            .drawBehind {
                val t = pulse?.value ?: return@drawBehind
                drawCircle(pulseColor.copy(alpha = 0.35f * (1f - t)), radius = size.minDimension / 2 * (1f + t))
            }
            .border(2.dp, ringColor, CircleShape)
            .clip(CircleShape)
        val avatarOptions = AvatarOptions(size = LiveMarkerSize)
        val odinId = marker.odinId
        if (odinId != null) {
            IdentityAvatar(
                odinId = odinId,
                options = avatarOptions,
                modifier = ringModifier,
            )
        } else {
            FallbackAvatar(
                initials = marker.initials,
                options = avatarOptions,
                modifier = ringModifier,
            )
        }
        val ageMinutes = (marker.ageMs / 60_000L).toInt()
        if (marker.ageMs > AGE_LABEL_AFTER_MS && ageMinutes >= 1) {
            Text(
                text = stringResource(MR.string.live_location_age_minutes, ageMinutes),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
    }
}

private const val PULSE_MS = 2_000

/** contentDescription for a marker — "You" for self, "<name>'s live location" otherwise. */
@Composable
fun liveMarkerContentDescription(marker: LiveMarker): String =
    if (marker.isSelf) stringResource(MR.string.live_location_you)
    else stringResource(MR.string.live_location_marker_cd, marker.key)
