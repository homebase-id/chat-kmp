package id.homebase.api.client.websockets

import co.touchlab.kermit.Logger
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.diagnostics.BgTrace
import id.homebase.api.serialization.OdinSystemSerializer

/** The identity's own news (connections, introductions, followers, live relay, sends' results) onto the event bus. */
internal class IdentityEvents(
    private val eventBus: EventBus,
    private val isInForeground: () -> Boolean,
) {
    /** False for what isn't the identity's news. */
    suspend fun addressed(notification: ClientNotificationPayload): Boolean {
        val event = when (notification.notificationType) {
            ClientNotificationType.introductionsReceived -> decode<IntroductionReceivedNotification>(notification)
                .let { BackendEvent.CircleNetworkEvent.IntroductionsReceived(introducerOdinId = it.introducerOdinId, introduction = it.introduction) }
            ClientNotificationType.introductionAccepted -> decode<IntroductionAcceptedNotification>(notification)
                .let { BackendEvent.CircleNetworkEvent.IntroductionAccepted(introducerOdinId = it.introducerOdinId, recipient = it.recipient) }
            ClientNotificationType.connectionRequestReceived -> decode<ConnectionRequestReceivedNotification>(notification)
                .let { BackendEvent.CircleNetworkEvent.ConnectionRequestReceived(sender = it.sender) }
            ClientNotificationType.connectionRequestAccepted -> decode<ConnectionRequestAcceptedNotification>(notification)
                .let { BackendEvent.CircleNetworkEvent.ConnectionRequestAccepted(acceptedBy = it.recipient) }
            ClientNotificationType.connectionFinalized -> decode<ConnectionRequestFinalizedNotification>(notification)
                .let { BackendEvent.CircleNetworkEvent.ConnectionRequestFinalized(identity = it.identity) }
            ClientNotificationType.newFollower -> decode<NewFollowerNotification>(notification)
                .let { BackendEvent.CircleNetworkEvent.NewFollower(identity = it.sender) }
            ClientNotificationType.connectionChanged -> decode<ConnectionChangedNotification>(notification)
                .let { BackendEvent.CircleNetworkEvent.ConnectionChanged(identity = it.identity, change = it.change, circleId = it.circleId) }
            ClientNotificationType.circleDefinitionChanged -> decode<CircleDefinitionChangedNotification>(notification)
                .let { BackendEvent.CircleNetworkEvent.CircleDefinitionChanged(circleId = it.circleId, change = it.change) }
            ClientNotificationType.publicProfileContentPublished ->
                BackendEvent.PublicProfileContentPublished(decode<PublicProfileContentPublishedNotification>(notification).artifact)
            ClientNotificationType.peerSendResult -> BackendEvent.PeerSendResult(decode<PeerSendResultNotification>(notification))
            ClientNotificationType.liveRelay -> {
                handleLiveRelay(notification)
                return true
            }
            else -> return false
        }
        eventBus.emit(event)
        return true
    }

    private inline fun <reified T> decode(notification: ClientNotificationPayload): T =
        OdinSystemSerializer.deserialize<T>(notification.data)

    private suspend fun handleLiveRelay(notification: ClientNotificationPayload) {
        val d = OdinSystemSerializer.deserialize<LiveRelayReceivedNotification>(
            notification.data
        )
        Logger.i(tag = "LiveRelay") {
            "RECV from=${d.senderOdinId.domainName} ch=${d.channelKey} " +
                "bytes=${d.blob.length} receivedAt=${d.receivedAt}"
        }
        // Which background wakes the socket caused, as against FCM, location or a live-share send.
        if (!isInForeground()) {
            BgTrace.log(BgTrace.wake("ws-recv", "from=${d.senderOdinId.domainName} ch=${d.channelKey}"))
        }
        eventBus.emit(
            BackendEvent.LiveRelayReceived(
                senderOdinId = d.senderOdinId,
                channelKey = d.channelKey,
                blob = d.blob,
                receivedAt = d.receivedAt,
            )
        )
    }
}
