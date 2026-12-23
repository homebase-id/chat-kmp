package id.homebase.chat.groodle

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.LockClock
import androidx.compose.material.icons.filled.QuestionMark
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import id.homebase.api.client.drives.files.ReactionSummary
import id.homebase.api.common.OdinId
import id.homebase.chat.event.EventDateChip
import id.homebase.chat.event.cityName
import id.homebase.chat.services.ChatMessageActionService
import id.homebase.core.avatars.AvatarOptions
import id.homebase.core.avatars.IdentityAvatar
import id.homebase.core.contacts.ContactService
import id.homebase.core.util.dayName
import id.homebase.core.util.formatTime
import id.homebase.core.util.formatUntilTime
import id.homebase.core.widget.AdaptiveSheet
import id.homebase.core.widget.connectedButtonShapes
import id.homebase.resources.MR
import id.homebase.resources.chat_groodle_answered
import id.homebase.resources.chat_groodle_answered_all
import id.homebase.resources.chat_groodle_closed
import id.homebase.resources.chat_groodle_closes_in
import id.homebase.resources.chat_groodle_no_votes
import id.homebase.resources.chat_groodle_organized_by_name
import id.homebase.resources.chat_groodle_tally
import id.homebase.resources.chat_groodle_time_in_zone
import id.homebase.resources.chat_groodle_time_range
import id.homebase.resources.chat_groodle_vote_maybe
import id.homebase.resources.chat_groodle_vote_no
import id.homebase.resources.chat_groodle_vote_yes
import id.homebase.resources.chat_groodle_winner
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

/**
 * The only place a Groodle's tally is shown; the in-stream bubble stays results-free. Voting writes
 * ordinary chat reactions ([GroodleVote] codes), one idempotent set-state per slot, and locks past the deadline.
 */
@OptIn(ExperimentalUuidApi::class)
@Composable
fun GroodleDetailDialog(
    descriptor: GroodleDescriptor,
    messageId: Uuid,
    conversationId: Uuid,
    ownReactions: ImmutableList<String>,
    reactionSummary: ReactionSummary?,
    organizer: OdinId?,
    onDismiss: () -> Unit,
) {
    AdaptiveSheet(onDismiss = onDismiss, expandFully = true) {
        GroodleDetailContent(
            descriptor = descriptor,
            messageId = messageId,
            conversationId = conversationId,
            ownReactions = ownReactions,
            reactionSummary = reactionSummary,
            organizer = organizer,
        )
    }
}

@OptIn(ExperimentalUuidApi::class)
@Composable
private fun GroodleDetailContent(
    descriptor: GroodleDescriptor,
    messageId: Uuid,
    conversationId: Uuid,
    ownReactions: ImmutableList<String>,
    reactionSummary: ReactionSummary?,
    organizer: OdinId?,
) {
    val actionService: ChatMessageActionService = koinInject()
    val scope = rememberCoroutineScope()

    val slotCount = descriptor.slots.size
    val myVotes = remember(ownReactions, slotCount, descriptor.allowMaybe) {
        GroodleVote.myVotes(ownReactions, slotCount, descriptor.allowMaybe)
    }
    val counts = remember(reactionSummary, slotCount, descriptor.allowMaybe) {
        GroodleVote.counts(reactionSummary, slotCount, descriptor.allowMaybe)
    }
    // Every slot tied for the best score leads; none does before the first vote.
    val leadingSlots = remember(counts) {
        val best = counts.values.maxOfOrNull { it.score } ?: 0
        if (best == 0) emptySet() else counts.filterValues { it.score == best }.keys
    }
    val isClosed = remember(descriptor.deadlineUtcMs) {
        descriptor.deadlineUtcMs != null && Clock.System.now().toEpochMilliseconds() >= descriptor.deadlineUtcMs
    }

    Column(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp),
        ) {
            Header(descriptor = descriptor, organizer = organizer, isClosed = isClosed)
            Spacer(Modifier.height(24.dp))
            descriptor.slots.forEachIndexed { i, slot ->
                val slotIndex = i + 1
                SlotCard(
                    slot = slot,
                    authoredZoneId = descriptor.timezone,
                    counts = counts[slotIndex] ?: GroodleVote.SlotCounts(0, 0, 0),
                    myChoice = myVotes[slotIndex],
                    allowMaybe = descriptor.allowMaybe,
                    isLeading = slotIndex in leadingSlots,
                    isClosed = isClosed,
                    onVote = { choice ->
                        scope.launch {
                            actionService.setReactions(
                                conversationId,
                                messageId,
                                GroodleVote.change(slotIndex, myVotes[slotIndex], choice, descriptor.allowMaybe),
                            )
                        }
                    },
                )
                Spacer(Modifier.height(12.dp))
            }
            Spacer(Modifier.height(12.dp))
        }
        Footer(answered = myVotes.size, slotCount = slotCount, isClosed = isClosed)
    }
}

@Composable
private fun Header(descriptor: GroodleDescriptor, organizer: OdinId?, isClosed: Boolean) {
    val contactService: ContactService = koinInject()
    Text(
        text = descriptor.title,
        style = MaterialTheme.typography.headlineSmall.copy(lineBreak = LineBreak.Heading),
        color = MaterialTheme.colorScheme.onSurface,
    )
    organizer?.let { host ->
        val name = contactService.resolveByOdinId(host).name
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            IdentityAvatar(odinId = host, displayName = name, options = AvatarOptions(size = 24.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(MR.string.chat_groodle_organized_by_name, name),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    descriptor.deadlineUtcMs?.let { deadline ->
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = if (isClosed) Icons.Default.LockClock else Icons.Default.Schedule,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 2.dp).size(20.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = if (isClosed) {
                    stringResource(MR.string.chat_groodle_closed)
                } else {
                    stringResource(MR.string.chat_groodle_closes_in, formatUntilTime(Instant.fromEpochMilliseconds(deadline)))
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    if (descriptor.description.isNotBlank()) {
        Spacer(Modifier.height(16.dp))
        Text(
            text = descriptor.description,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SlotCard(
    slot: GroodleSlot,
    authoredZoneId: String,
    counts: GroodleVote.SlotCounts,
    myChoice: GroodleVote.Choice?,
    allowMaybe: Boolean,
    isLeading: Boolean,
    isClosed: Boolean,
    onVote: (GroodleVote.Choice) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val effects = MaterialTheme.motionScheme.defaultEffectsSpec<Color>()
    val container by animateColorAsState(if (isLeading) colors.primaryContainer else colors.surfaceContainerHigh, effects)
    val content by animateColorAsState(if (isLeading) colors.onPrimaryContainer else colors.onSurface, effects)
    val times = rememberSlotTimes(slot, authoredZoneId)

    Surface(color = container, contentColor = content, shape = MaterialTheme.shapes.large) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                EventDateChip(
                    local = times.viewerStartLocal,
                    containerColor = if (isLeading) colors.primary else colors.secondaryContainer,
                    contentColor = if (isLeading) colors.onPrimary else colors.onSecondaryContainer,
                    shape = MaterialTheme.shapes.medium,
                )
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = dayName(times.viewerStartLocal.dayOfWeek),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(text = slotTimeRange(slot), style = MaterialTheme.typography.bodyLarge)
                    organizerTime(slot, times)?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.bodySmall,
                            color = content.copy(alpha = 0.72f),
                        )
                    }
                }
                if (isLeading) {
                    Spacer(Modifier.width(8.dp))
                    LeadingBadge()
                }
            }
            Spacer(Modifier.height(16.dp))
            Tally(counts = counts, allowMaybe = allowMaybe, trackColor = content.copy(alpha = 0.12f))
            Spacer(Modifier.height(16.dp))
            VoteButtons(myChoice = myChoice, allowMaybe = allowMaybe, enabled = !isClosed, onVote = onVote)
        }
    }
}

@Composable
private fun LeadingBadge() {
    Row(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.primary, CircleShape)
            .padding(start = 8.dp, end = 10.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Default.Star,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(4.dp))
        Text(
            text = stringResource(MR.string.chat_groodle_winner),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onPrimary,
        )
    }
}

@Composable
private fun Tally(counts: GroodleVote.SlotCounts, allowMaybe: Boolean, trackColor: Color) {
    val colors = MaterialTheme.colorScheme
    val spatial = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    val yes by animateFloatAsState(counts.yes.toFloat(), spatial)
    val maybe by animateFloatAsState(counts.maybe.toFloat(), spatial)
    val no by animateFloatAsState(counts.no.toFloat(), spatial)
    val tally = stringResource(MR.string.chat_groodle_tally, counts.yes, counts.maybe, counts.no)
    val maybeColor = colors.primary.copy(alpha = 0.4f)

    Column(Modifier.clearAndSetSemantics { contentDescription = tally }) {
        Canvas(Modifier.fillMaxWidth().height(8.dp).clip(CircleShape).background(trackColor)) {
            val total = yes + maybe + no
            if (total <= 0f) return@Canvas
            var x = 0f
            fun segment(value: Float, color: Color) {
                val w = size.width * value / total
                drawRect(color, Offset(x, 0f), Size(w, size.height))
                x += w
            }
            segment(yes, colors.primary)
            segment(maybe, maybeColor)
            segment(no, colors.outline)
        }
        Spacer(Modifier.height(8.dp))
        if (counts.total == 0) {
            Text(
                text = stringResource(MR.string.chat_groodle_no_votes),
                style = MaterialTheme.typography.labelLarge,
                color = LocalContentColor.current.copy(alpha = 0.72f),
            )
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                TallyCount(GroodleVote.Choice.YES.icon, counts.yes)
                if (allowMaybe) TallyCount(GroodleVote.Choice.MAYBE.icon, counts.maybe)
                TallyCount(GroodleVote.Choice.NO.icon, counts.no)
            }
        }
    }
}

@Composable
private fun TallyCount(icon: ImageVector, count: Int) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = LocalContentColor.current.copy(alpha = 0.72f),
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(4.dp))
        Text(text = count.toString(), style = MaterialTheme.typography.labelLarge)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun VoteButtons(
    myChoice: GroodleVote.Choice?,
    allowMaybe: Boolean,
    enabled: Boolean,
    onVote: (GroodleVote.Choice) -> Unit,
) {
    val choices = if (allowMaybe) {
        listOf(GroodleVote.Choice.YES, GroodleVote.Choice.MAYBE, GroodleVote.Choice.NO)
    } else {
        listOf(GroodleVote.Choice.YES, GroodleVote.Choice.NO)
    }
    // Disabled ToggleButtons all look alike, so a closed poll would hide the reader's own answers.
    val closedPick = ToggleButtonDefaults.colors(
        disabledContainerColor = MaterialTheme.colorScheme.secondaryContainer,
        disabledContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        choices.forEachIndexed { index, choice ->
            val label = when (choice) {
                GroodleVote.Choice.YES -> MR.string.chat_groodle_vote_yes
                GroodleVote.Choice.MAYBE -> MR.string.chat_groodle_vote_maybe
                GroodleVote.Choice.NO -> MR.string.chat_groodle_vote_no
            }
            ToggleButton(
                checked = myChoice == choice,
                onCheckedChange = { onVote(choice) },
                enabled = enabled,
                shapes = connectedButtonShapes(index, choices.size),
                colors = if (myChoice == choice) closedPick else ToggleButtonDefaults.colors(),
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            ) {
                Icon(imageVector = choice.icon, contentDescription = null, modifier = Modifier.size(ToggleButtonDefaults.IconSize))
                Spacer(Modifier.width(ToggleButtonDefaults.IconSpacing))
                Text(stringResource(label))
            }
        }
    }
}

@Composable
private fun Footer(answered: Int, slotCount: Int, isClosed: Boolean) {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    val done = answered == slotCount
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = when {
                isClosed -> Icons.Default.LockClock
                done -> Icons.Default.CheckCircle
                else -> Icons.Default.Schedule
            },
            contentDescription = null,
            tint = if (done && !isClosed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = when {
                isClosed -> stringResource(MR.string.chat_groodle_closed)
                done -> stringResource(MR.string.chat_groodle_answered_all)
                else -> stringResource(MR.string.chat_groodle_answered, answered, slotCount)
            },
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

private val GroodleVote.Choice.icon: ImageVector
    get() = when (this) {
        GroodleVote.Choice.YES -> Icons.Default.Check
        GroodleVote.Choice.MAYBE -> Icons.Default.QuestionMark
        GroodleVote.Choice.NO -> Icons.Default.Close
    }

@Composable
private fun slotTimeRange(slot: GroodleSlot): String {
    val start = remember(slot.startUtcMs) { formatTime(Instant.fromEpochMilliseconds(slot.startUtcMs)) }
    val end = remember(slot.endUtcMs) { slot.endUtcMs?.let { formatTime(Instant.fromEpochMilliseconds(it)) } }
    return if (end == null) start else stringResource(MR.string.chat_groodle_time_range, start, end)
}

/** The organizer's wall clock, when their zone isn't the reader's: "10:00 in Oslo", with the day when it differs. */
@Composable
private fun organizerTime(slot: GroodleSlot, times: GroodleSlotTimes): String? {
    val authored = times.authoredStartLocal ?: return null
    val zoneId = times.authoredTzId ?: return null
    val time = remember(slot.startUtcMs, zoneId) {
        formatTime(Instant.fromEpochMilliseconds(slot.startUtcMs), TimeZone.of(zoneId))
    }
    val clock = if (authored.date == times.viewerStartLocal.date) time else "${dayName(authored.dayOfWeek)} $time"
    return stringResource(MR.string.chat_groodle_time_in_zone, clock, cityName(zoneId))
}
