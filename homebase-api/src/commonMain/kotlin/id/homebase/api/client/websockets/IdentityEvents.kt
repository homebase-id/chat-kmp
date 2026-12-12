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
        when (notification.notificationType) {
            ClientNotificationType.introductionsReceived -> {
                val d = OdinSystemSerializer.deserialize<IntroductionReceivedNotification>(
                    notification.data
                )
                eventBus.emit(
                    BackendEvent.CircleNetworkEvent.IntroductionsReceived(
                        introducerOdinId = d.introducerOdinId,
                        introduction = d.introduction
                    )
                )
            }

            ClientNotificationType.introductionAccepted -> {
                val d = OdinSystemSerializer.deserialize<IntroductionAcceptedNotification>(
                    notification.data
                )

                eventBus.emit(
                    BackendEvent.CircleNetworkEvent.IntroductionAccepted(
                        introducerOdinId = d.introducerOdinId,
                        recipient = d.recipient
                    )
                )
            }

            ClientNotificationType.connectionRequestReceived -> {
                val d = OdinSystemSerializer.deserialize<ConnectionRequestReceivedNotification>(
                    notification.data
                )

                eventBus.emit(
                    BackendEvent.CircleNetworkEvent.ConnectionRequestReceived(
                        sender = d.sender
                    )
                )
            }

            ClientNotificationType.connectionRequestAccepted -> {
                val d = OdinSystemSerializer.deserialize<ConnectionRequestAcceptedNotification>(
                    notification.data
                )

                eventBus.emit(
                    BackendEvent.CircleNetworkEvent.ConnectionRequestAccepted(
                        acceptedBy = d.sender
                    )
                )
            }

            ClientNotificationType.connectionFinalized -> {

                val d = OdinSystemSerializer.deserialize<ConnectionRequestFinalizedNotification>(
                    notification.data
                )

                eventBus.emit(
                    BackendEvent.CircleNetworkEvent.ConnectionRequestFinalized(
                        identity = d.identity
                    )
                )
            }

            ClientNotificationType.newFollower -> {
                val d = OdinSystemSerializer.deserialize<NewFollowerNotification>(
                    notification.data
                )

                eventBus.emit(
                    BackendEvent.CircleNetworkEvent.NewFollower(
                        identity = d.sender
                    )
                )
            }


            ClientNotificationType.connectionChanged -> {
                val d = OdinSystemSerializer.deserialize<ConnectionChangedNotification>(
                    notification.data
                )
                eventBus.emit(
                    BackendEvent.CircleNetworkEvent.ConnectionChanged(
                        identity = d.identity,
                        change = d.change,
                        circleId = d.circleId,
                    )
                )
            }

            ClientNotificationType.circleDefinitionChanged -> {
                val d = OdinSystemSerializer.deserialize<CircleDefinitionChangedNotification>(
                    notification.data
                )
                eventBus.emit(
                    BackendEvent.CircleNetworkEvent.CircleDefinitionChanged(
                        circleId = d.circleId,
                        change = d.change,
                    )
                )
            }

            ClientNotificationType.publicProfileContentPublished -> {
                val d = OdinSystemSerializer.deserialize<PublicProfileContentPublishedNotification>(
                    notification.data
                )
                eventBus.emit(BackendEvent.PublicProfileContentPublished(d.artifact))
            }

            ClientNotificationType.liveRelay -> handleLiveRelay(notification)

            ClientNotificationType.peerSendResult ->
                eventBus.emit(BackendEvent.PeerSendResult(OdinSystemSerializer.deserialize<PeerSendResultNotification>(notification.data)))

            else -> return false
        }
        return true
    }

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
