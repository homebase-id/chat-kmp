package id.homebase.core.ui.screens.feed.widget

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import id.homebase.api.client.FailureKind
import id.homebase.api.common.OdinId
import id.homebase.core.avatars.AvatarOptions
import id.homebase.core.avatars.IdentityAvatar
import id.homebase.core.avatars.OwnerAvatar
import id.homebase.core.ui.theme.withEmojiFont
import id.homebase.core.ui.screens.feed.ReactorsFailure
import id.homebase.core.util.initials
import id.homebase.core.util.isExpandedLayout
import id.homebase.core.widget.ReactionDisplayItem
import id.homebase.resources.MR
import id.homebase.resources.chat_reactions_all
import id.homebase.resources.chat_reactions_title
import id.homebase.resources.error_unknown
import id.homebase.resources.feed_reactions_chip
import id.homebase.resources.feed_reactors_busy
import id.homebase.resources.feed_reactors_failed
import id.homebase.resources.feed_reactors_no_access
import id.homebase.resources.feed_reactors_retry
import id.homebase.resources.feed_reactors_sign_in
import id.homebase.resources.feed_reactors_unreachable
import id.homebase.resources.you
import org.jetbrains.compose.resources.stringResource

// Who reacted to a post: a dialog on wide windows, a bottom sheet on compact ones.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PostReactionsSheet(
    reactions: List<ReactionDisplayItem>,
    isLoading: Boolean,
    ownerOdinId: String?,
    summaryCounts: Map<String, Int>?,
    failure: ReactorsFailure?,
    displayNames: Map<OdinId, String>,
    onContactClick: (odinId: String) -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    // Closed first: a dialog would stay over the profile while it slides in.
    val openProfile: (String) -> Unit = {
        onDismiss()
        onContactClick(it)
    }
    val body: @Composable ColumnScope.(Dp) -> Unit = { inset ->
        if (failure != null) {
            ReactorsFailed(failure, onRetry, inset)
        } else {
            PostReactions(reactions, isLoading, ownerOdinId, summaryCounts, displayNames, openProfile, inset)
        }
    }
    if (isExpandedLayout()) {
        FeedDialog(
            title = stringResource(MR.string.chat_reactions_title),
            onDismiss = onDismiss,
            maxWidth = 520.dp,
            maxHeightFraction = 0.8f,
        ) {
            body(16.dp)
        }
    } else {
        ModalBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = rememberBottomSheetState(SheetValue.Hidden),
            sheetMaxWidth = 640.dp,
        ) {
            Column(Modifier.fillMaxWidth().fillMaxHeight(0.87f).padding(horizontal = 16.dp)) {
                Text(
                    text = stringResource(MR.string.chat_reactions_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(12.dp))
                body(0.dp)
            }
        }
    }
}

@Composable
private fun ReactorsFailed(failure: ReactorsFailure, onRetry: () -> Unit, horizontalInset: Dp) {
    val message = when (failure.kind) {
        FailureKind.Network -> stringResource(MR.string.feed_reactors_unreachable)
        FailureKind.Server -> stringResource(MR.string.feed_reactors_busy)
        FailureKind.SessionExpired, FailureKind.NoDriveKey -> stringResource(MR.string.feed_reactors_sign_in)
        FailureKind.PermissionDenied -> stringResource(MR.string.feed_reactors_no_access)
        else -> stringResource(MR.string.feed_reactors_failed, failure.reason ?: stringResource(MR.string.error_unknown))
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = horizontalInset, vertical = 8.dp)) {
        Text(
            message,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (failure.kind.clearsUpByItself) {
            TextButton(onClick = onRetry, modifier = Modifier.align(Alignment.End)) {
                Text(stringResource(MR.string.feed_reactors_retry))
            }
        }
    }
}

private data class Reactor(val odinId: String, val displayName: String, val emojis: List<String>)

@Composable
internal fun ColumnScope.PostReactions(
    reactions: List<ReactionDisplayItem>,
    isLoading: Boolean,
    ownerOdinId: String?,
    summaryCounts: Map<String, Int>?,
    displayNames: Map<OdinId, String>,
    onContactClick: (odinId: String) -> Unit,
    horizontalInset: Dp = 0.dp,
) {
    // "_"-prefixed codes are machine reactions (poll votes), shown by their own bubble.
    val shown = remember(reactions) { reactions.filterNot { it.emoji.startsWith('_') } }
    val people = remember(shown, ownerOdinId) {
        shown.groupBy { it.odinId }
            .map { (odinId, own) -> Reactor(odinId, own.first().displayName, own.map { it.emoji }.distinct()) }
            .sortedByDescending { it.odinId == ownerOdinId }
    }
    // The header's tallies are exact; the roster read is capped.
    val counts = remember(shown, summaryCounts) {
        summaryCounts?.takeIf { it.isNotEmpty() } ?: shown.groupingBy { it.emoji }.eachCount()
    }
    var filter by remember { mutableStateOf<String?>(null) }
    val visible = remember(people, filter) { people.filter { filter == null || filter in it.emojis } }

    // Only grows, so a chip tap or a late roster doesn't resize the centred dialog under the pointer.
    var listMinHeight by remember { mutableStateOf(0.dp) }
    val density = LocalDensity.current

    if (isLoading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = horizontalInset, vertical = 4.dp))
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = horizontalInset),
    ) {
        FilterChip(
            selected = filter == null,
            onClick = { filter = null },
            label = { Text(stringResource(MR.string.chat_reactions_all)) },
        )
        counts.forEach { (emoji, count) ->
            FilterChip(
                selected = filter == emoji,
                onClick = { filter = emoji },
                label = { Text(stringResource(MR.string.feed_reactions_chip, emoji, count).withEmojiFont()) },
            )
        }
    }
    LazyColumn(
        modifier = Modifier
            .weight(1f, fill = false)
            .heightIn(min = listMinHeight)
            .onSizeChanged { size -> with(density) { listMinHeight = maxOf(listMinHeight, size.height.toDp()) } },
        contentPadding = PaddingValues(top = 8.dp, bottom = 8.dp),
    ) {
        items(visible, key = { it.odinId }) { reactor ->
            val id = remember(reactor.odinId) { OdinId(reactor.odinId) }
            val person = displayNames[id]?.let { reactor.copy(displayName = it) } ?: reactor
            ReactorRow(person, isOwner = person.odinId == ownerOdinId, onClick = { onContactClick(person.odinId) }, horizontalInset)
        }
    }
}

@Composable
private fun ReactorRow(person: Reactor, isOwner: Boolean, onClick: () -> Unit, horizontalInset: Dp) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .then(if (isOwner) Modifier else Modifier.clickable(onClick = onClick))
            // Inside the click target, so the hover band spans the dialog's full width.
            .padding(horizontal = horizontalInset, vertical = 10.dp),
    ) {
        val options = AvatarOptions(size = 40.dp)
        if (isOwner) {
            OwnerAvatar(
                odinId = OdinId(person.odinId),
                profileImageData = null,
                initials = person.displayName.initials(),
                options = options,
                sharedTransitionScope = null,
                animatedVisibilityScope = null,
            )
        } else {
            IdentityAvatar(odinId = OdinId(person.odinId), displayName = person.displayName, options = options)
        }
        Spacer(Modifier.width(12.dp))
        Text(
            text = (if (isOwner) stringResource(MR.string.you) else person.displayName).withEmojiFont(),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = person.emojis.joinToString(" ").withEmojiFont(),
            style = MaterialTheme.typography.titleLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 8.dp).widthIn(max = 160.dp),
        )
    }
}
