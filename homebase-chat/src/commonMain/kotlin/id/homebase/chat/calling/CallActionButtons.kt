package id.homebase.chat.calling

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.api.PlatformType
import id.homebase.api.common.OdinId
import id.homebase.api.getPlatform
import id.homebase.chat.services.calling.CallService
import id.homebase.chat.services.convo.EnrichedConversationUiModel
import id.homebase.chat.services.convo.OneOnOneConnectionStatus
import id.homebase.core.widget.AdaptiveSheet
import id.homebase.resources.MR
import id.homebase.resources.call_button_video
import id.homebase.resources.call_button_voice
import id.homebase.resources.call_confirm_call
import id.homebase.resources.call_confirm_voice
import id.homebase.resources.call_lobby_start
import id.homebase.resources.cancel
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import id.homebase.core.widget.HoverTooltip

/** The open conversation's [CallStarter], or null where its peer can't be called. */
val LocalCallStarter = compositionLocalOf<CallStarter?> { null }

data class CallStarter(val idle: Boolean, val start: (video: Boolean) -> Unit)

class PeerCallStarter(val idle: Boolean, val start: (peer: String, video: Boolean) -> Unit)

@Composable
fun rememberPeerCallStarter(): PeerCallStarter? {
    val service = koinInject<CallService>().takeIf { it.available } ?: return null
    val state = service.state.collectAsStateWithLifecycle()
    // Only idleness, so the conversation screen does not recompose on every call-state change.
    val idle by remember(state) { derivedStateOf { !state.value.isActive } }
    val gate = LocalCallPermissionGate.current
    val start = rememberConfirmedCall(busy = !idle) { peer, video ->
        gate.run(video = video) { granted -> service.startCall(peer, video = granted) }
    }
    return PeerCallStarter(idle = idle, start = start)
}

/** How Signal asks before a call you start, per platform. */
internal enum class CallAsk { Nothing, Confirm, Lobby }

internal fun callAsk(platform: PlatformType, video: Boolean): CallAsk = when (platform) {
    PlatformType.ANDROID -> if (video) CallAsk.Nothing else CallAsk.Confirm
    PlatformType.IOS -> CallAsk.Nothing
    else -> CallAsk.Lobby
}

@Composable
internal fun rememberConfirmedCall(
    busy: Boolean,
    platform: PlatformType = getPlatform().name,
    place: (peer: String, video: Boolean) -> Unit,
): (peer: String, video: Boolean) -> Unit {
    val asking = remember { mutableStateOf<CallRequest?>(null) }
    val currentPlace by rememberUpdatedState(place)
    val currentBusy by rememberUpdatedState(busy)
    // The call state machine drops a call placed during another, so asking for one would be a lie.
    LaunchedEffect(busy) { if (busy) asking.value = null }
    CallAskDialog(asking, place)
    return remember(platform) {
        { peer: String, video: Boolean ->
            when (val ask = callAsk(platform, video)) {
                CallAsk.Nothing -> currentPlace(peer, video)
                else -> if (!currentBusy) asking.value = CallRequest(peer, video, ask)
            }
        }
    }
}

// Its own scope, so opening the dialog doesn't recompose the screen that holds the starter.
@Composable
private fun CallAskDialog(
    asking: MutableState<CallRequest?>,
    place: (peer: String, video: Boolean) -> Unit,
) {
    val request = asking.value ?: return
    val name = rememberPeerName(request.peer)
    // PeerAvatar throws on a malformed id, which rememberPeerName shows as it came.
    val face: @Composable (Dp) -> Unit = { if (OdinId.isValid(request.peer)) PeerAvatar(request.peer, name, it) }
    val onCall = { asking.value = null; place(request.peer, request.video) }
    val onDismiss = { asking.value = null }
    if (request.ask == CallAsk.Lobby) {
        CallLobby(request.video, name, face, onCall, onDismiss)
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { face(64.dp) },
        title = { Text(name, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = { Text(stringResource(MR.string.call_confirm_voice), modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center) },
        confirmButton = { TextButton(onClick = onCall) { Text(stringResource(MR.string.call_confirm_call)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(MR.string.cancel)) } },
    )
}

/** Signal Desktop's pre-join lobby, without a self-preview: the camera only opens once the call does. */
@Composable
private fun CallLobby(video: Boolean, name: String, avatar: @Composable (Dp) -> Unit, onStart: () -> Unit, onDismiss: () -> Unit) {
    AdaptiveSheet(onDismiss = onDismiss) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(top = if (isDialog) 8.dp else 16.dp, bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            avatar(96.dp)
            Spacer(Modifier.height(16.dp))
            Text(name, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                stringResource(if (video) MR.string.call_button_video else MR.string.call_button_voice),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(24.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = { dismiss() }) { Text(stringResource(MR.string.cancel)) }
                Button(onClick = { dismiss(onStart) }) { Text(stringResource(MR.string.call_lobby_start)) }
            }
        }
    }
}

private data class CallRequest(val peer: String, val video: Boolean, val ask: CallAsk)

@Composable
fun rememberCallStarter(conversation: EnrichedConversationUiModel): CallStarter? {
    val status = conversation.oneOnOneConnectionStatus as? OneOnOneConnectionStatus.Connected ?: return null
    if (conversation.conversation.isGroupConversation || conversation.conversation.isWithSelf) return null
    val starter = rememberPeerCallStarter() ?: return null
    val peer = remember(status) { status.otherOdinId.domainName }
    // Remembered so CallStarter stays equal across recompositions and LocalCallStarter readers are not invalidated.
    val start = remember(starter.start, peer) { { video: Boolean -> starter.start(peer, video) } }
    return CallStarter(idle = starter.idle, start = start)
}

@Composable
fun CallActionButtons(starter: CallStarter?) {
    starter ?: return
    val voice = stringResource(MR.string.call_button_voice)
    HoverTooltip(voice) {
        IconButton(enabled = starter.idle, onClick = { starter.start(false) }) {
            Icon(Icons.Default.Call, contentDescription = voice)
        }
    }
    val video = stringResource(MR.string.call_button_video)
    HoverTooltip(video) {
        IconButton(enabled = starter.idle, onClick = { starter.start(true) }) {
            Icon(Icons.Default.Videocam, contentDescription = video)
        }
    }
}
