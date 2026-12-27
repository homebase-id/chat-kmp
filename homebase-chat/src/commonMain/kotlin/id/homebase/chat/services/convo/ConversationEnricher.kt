package id.homebase.chat.services.convo

import id.homebase.core.contacts.RequestDirection
import id.homebase.core.contacts.pendingRequestDirection
import co.touchlab.kermit.Logger
import id.homebase.api.client.auth.OwnerSession
import id.homebase.api.client.auth.initials
import id.homebase.api.client.connections.ConnectionStatus
import id.homebase.api.client.connections.RedactedIdentityConnectionRegistration
import id.homebase.api.common.OdinId
import id.homebase.chat.data.*
import id.homebase.core.contacts.ContactUiModel
import id.homebase.core.contacts.ContactConnectionState
import id.homebase.core.avatars.ConversationAvatarModel

class ConversationEnricher {

    /**
     * Enriches a basic [ConversationUiModel] with resolved contact/
     * connection data for display.
     *
     * Empty `contactMap` / `connectionMap` inputs are tolerated —
     * display names fall back to `odinId.domainName` at the UI layer.
     */
    fun enrich(
        convo: ConversationUiModel,
        contactMap: Map<OdinId, ContactUiModel>,
        ownerSession: OwnerSession,
        connectionMap: Map<OdinId, RedactedIdentityConnectionRegistration> = emptyMap(),
        incomingRequestSenders: Set<OdinId> = emptySet(),
        outgoingRequestRecipients: Set<OdinId> = emptySet(),
        connectionStatusKnown: Boolean = true,
    ): EnrichedConversationUiModel {

        val currentUser = ownerSession.odinId
        val lastMessageIsMine = convo.lastMessageFrom == currentUser

        if (convo.isWithSelf) {
            return EnrichedConversationUiModel(
                conversation = convo.withOwnerProfileAvatar(ownerSession),
                participants = emptyList(),
                missingConnections = emptyList(),
                lastMessageIsMine = lastMessageIsMine,
            )
        }

        val otherParticipants = convo.participants.filter { it != currentUser }

        val participants = otherParticipants.mapNotNull { odinId ->
            contactMap[odinId]
        }

        val missingConnections =
            if (otherParticipants.size > 1) {
                otherParticipants.filter { odinId ->
                    val contact = contactMap[odinId]

                    contact == null ||
                            contact.connectionState != ContactConnectionState.Connected
                }
            } else {
                emptyList()
            }

        val oneOnOneConnectionStatus = if (otherParticipants.size == 1) {
            val other = otherParticipants.first()
            val connection = connectionMap[other]
            val connected = connection?.status == ConnectionStatus.Connected
            val direction = pendingRequestDirection(
                connection?.status,
                hasIncoming = other in incomingRequestSenders,
                hasOutgoing = other in outgoingRequestRecipients,
            )

            val status = when {
                connected -> OneOnOneConnectionStatus.Connected(other)
                direction == RequestDirection.INCOMING ->
                    OneOnOneConnectionStatus.IncomingRequestPending(other)
                direction == RequestDirection.OUTGOING ->
                    OneOnOneConnectionStatus.OutgoingRequestPending(other)
                !connectionStatusKnown -> OneOnOneConnectionStatus.Unknown(other)
                else -> OneOnOneConnectionStatus.NotConnected(other)
            }
            if (status !is OneOnOneConnectionStatus.Connected) {
                Logger.d(tag = "ConversationEnricher") {
                    "1:1 convo=${convo.id} other=$other " +
                            "connectionStatus=${connection?.status} " +
                            "inIncoming=${incomingRequestSenders.contains(other)} " +
                            "inOutgoing=${outgoingRequestRecipients.contains(other)} " +
                            "incomingSet=$incomingRequestSenders " +
                            "outgoingSet=$outgoingRequestRecipients " +
                            "-> $status"
                }
            }
            status
        } else null

        return EnrichedConversationUiModel(
            conversation = convo,
            participants = participants,
            missingConnections = missingConnections,
            oneOnOneConnectionStatus = oneOnOneConnectionStatus,
            lastMessageIsMine = lastMessageIsMine,
        )
    }
}

/**
 * Patches the note-to-self conversation's [ConversationAvatarModel] with the owner's initials.
 *
 * imageData is deliberately left null so [id.homebase.core.avatars.OwnerAvatar] falls through to
 * [id.homebase.core.avatars.PublicAvatar]: attaching the tiny base64
 * [OwnerSession.profileImagePreviewThumbnail] here instead blew a 20px preview up into the avatar
 * circle. Initials remain the fallback until the photo loads.
 */
internal fun ConversationUiModel.withOwnerProfileAvatar(
    ownerSession: OwnerSession,
): ConversationUiModel {
    if (avatarModel.type != ConversationAvatarModel.Type.Owner) return this
    return copy(avatarModel = avatarModel.copy(initials = ownerSession.initials()))
}
