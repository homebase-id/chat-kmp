package id.homebase.chat.widget

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.homebase.chat.moments.MomentsStrip
import id.homebase.chat.moments.MomentsStripPerson
import id.homebase.core.avatars.AvatarOptions
import id.homebase.core.avatars.IdentityAvatar
import id.homebase.core.ui.theme.withEmojiFont
import id.homebase.resources.MR
import id.homebase.resources.chat_moments_strip_avatar
import id.homebase.resources.chat_moments_strip_names_three
import id.homebase.resources.chat_moments_strip_names_two
import id.homebase.resources.chat_moments_strip_new
import id.homebase.resources.chat_moments_strip_open
import id.homebase.resources.moments_label
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt

/**
 * How far the strip is slid up. Scrolling the list back slides it up pixel for pixel, as a Material 3 top app
 * bar's scroll behaviour does; it lies over the list, so the list never resizes and messages don't move.
 */
@Stable
internal class MomentsStripScroll {
    var heightPx by mutableFloatStateOf(0f)
    var collapsedPx by mutableFloatStateOf(Float.MAX_VALUE)

    val visiblePx: Float get() = (heightPx - collapsedPx).coerceAtLeast(0f)

    val connection = object : NestedScrollConnection {
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (consumed.y > 0f) collapsedPx = (collapsedPx.coerceAtMost(heightPx) + consumed.y).coerceAtMost(heightPx)
            return Offset.Zero
        }
    }
}

/** Brings the strip back once [shown] and [list] is still, and takes it away when not shown. */
@Composable
internal fun rememberMomentsStripScroll(shown: Boolean, list: ScrollableState): MomentsStripScroll {
    val scroll = remember { MomentsStripScroll() }
    val spec: FiniteAnimationSpec<Float> = MaterialTheme.motionScheme.defaultSpatialSpec()
    LaunchedEffect(shown, list) {
        snapshotFlow { list.isScrollInProgress }.collectLatest { scrolling ->
            if (scrolling && shown) return@collectLatest
            val height = snapshotFlow { scroll.heightPx }.first { it > 0f }
            val target = if (shown) 0f else height
            animate(scroll.collapsedPx.coerceAtMost(height), target, animationSpec = spec) { value, _ ->
                scroll.collapsedPx = value
            }
        }
    }
    return scroll
}

/** The strip at the top of the message list: who has new moments, how many, and the way to them. */
@Composable
internal fun MomentsStripOverlay(
    strip: MomentsStrip?,
    scroll: MomentsStripScroll,
    isGroup: Boolean,
    onOpen: (MomentsStrip) -> Unit,
    modifier: Modifier = Modifier,
) {
    // Held through the slide away once the chat's last moment goes.
    val held = remember { mutableStateOf(strip) }
    SideEffect { if (strip != null) held.value = strip }
    val shownStrip = strip ?: held.value ?: return
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clipToBounds()
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
                val visible = scroll.visiblePx.roundToInt().coerceAtMost(placeable.height)
                layout(placeable.width, visible) { placeable.place(0, visible - placeable.height) }
            },
    ) {
        MomentsStripBar(
            strip = shownStrip,
            isGroup = isGroup,
            onOpen = { onOpen(shownStrip) },
            modifier = Modifier.onSizeChanged { scroll.heightPx = it.height.toFloat() },
        )
    }
}

@Composable
internal fun MomentsStripBar(
    strip: MomentsStrip,
    isGroup: Boolean,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val title = if (strip.unseenCount > 0) {
        pluralStringResource(MR.plurals.chat_moments_strip_new, strip.unseenCount, strip.unseenCount)
    } else {
        stringResource(MR.string.moments_label)
    }
    val names = if (isGroup) peopleNames(strip.people) else null
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .clickable(onClick = onOpen)
                .padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (strip.people.isEmpty()) {
                Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Outlined.AutoAwesome,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            } else {
                Box {
                    strip.people.forEachIndexed { index, person ->
                        RingedAvatar(person, Modifier.padding(start = (index * AvatarStep).dp))
                    }
                }
            }
            Column(modifier = Modifier.weight(1f).padding(start = 12.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = if (strip.unseenCount > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                )
                if (names != null) {
                    Text(
                        text = names.withEmojiFont(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = stringResource(MR.string.chat_moments_strip_open),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        HorizontalDivider()
    }
}

private const val AvatarStep = 22

@Composable
private fun RingedAvatar(person: MomentsStripPerson, modifier: Modifier = Modifier) {
    val description = stringResource(MR.string.chat_moments_strip_avatar, person.name)
    Box(
        modifier = modifier
            .size(36.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape)
            .border(2.dp, MaterialTheme.colorScheme.primary, CircleShape)
            .padding(4.dp)
            .clearAndSetSemantics { contentDescription = description },
    ) {
        IdentityAvatar(
            odinId = person.odinId,
            displayName = person.name,
            options = AvatarOptions(size = 28.dp, fontSize = 11.sp),
        )
    }
}

@Composable
private fun peopleNames(people: List<MomentsStripPerson>): String? = when (people.size) {
    0 -> null
    1 -> people[0].name
    2 -> stringResource(MR.string.chat_moments_strip_names_two, people[0].name, people[1].name)
    else -> stringResource(MR.string.chat_moments_strip_names_three, people[0].name, people[1].name, people[2].name)
}
