package id.homebase.chat.conversationlist

import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.auth.OwnerSession
import id.homebase.api.client.auth.OwnerSessionRepository
import id.homebase.api.client.auth.synthesizeOwnerSession
import id.homebase.api.client.connections.RedactedIdentityConnectionRegistration
import id.homebase.api.common.OdinId
import id.homebase.chat.data.ConversationState
import id.homebase.chat.data.ConversationUiModel
import id.homebase.chat.services.convo.ConversationEnricher
import id.homebase.chat.services.convo.ConversationStream
import id.homebase.chat.services.convo.EnrichedConversationUiModel
import id.homebase.core.contacts.ConnectionRequestService
import id.homebase.core.contacts.ConnectionService
import id.homebase.core.contacts.ConnectionState
import id.homebase.core.contacts.ContactService
import id.homebase.core.contacts.ContactUiModel
import id.homebase.core.contacts.IncomingConnectionRequestUiModel
import id.homebase.core.contacts.OutgoingConnectionRequestUiModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

enum class RecipientOrder {
    /** Note to self, the five most recent 1:1 chats, contacts, then groups by name. */
    Forward,

    /** Note to self, the most recent chats, 1:1 and groups, then contacts, then the other groups by name. */
    RecentChats,
}

/** [conversations] newest activity first; [enrich] runs only on the chats the list shows. */
internal fun recipientGroups(
    conversations: List<ConversationUiModel>,
    contacts: List<ContactUiModel>,
    order: RecipientOrder,
    enrich: (ConversationUiModel) -> EnrichedConversationUiModel,
): List<RecipientGroupModel> {
    val self = conversations.firstOrNull { it.isWithSelf }
    val others = conversations.filter { !it.isWithSelf }
    val recents = when (order) {
        RecipientOrder.Forward -> others.filter { !it.isGroupConversation }.take(FORWARD_RECENTS)
        RecipientOrder.RecentChats -> others.take(RECENT_CHATS)
    }
    val recentIds = recents.mapTo(HashSet()) { it.id }
    val groups = others.filter { it.isGroupConversation && it.id !in recentIds }.map(enrich).sortedBy { it.getDisplayName().lowercase() }
    return buildList {
        if (self != null) add(RecipientGroupModel(RecipientType.You, listOf(RecipientModel.Conversation(enrich(self)))))
        if (recents.isNotEmpty()) add(RecipientGroupModel(RecipientType.Recents, recents.map { RecipientModel.Conversation(enrich(it)) }))
        if (contacts.isNotEmpty()) add(RecipientGroupModel(RecipientType.Contacts, contacts.sortedBy { it.name.lowercase() }.map { RecipientModel.Contact(it) }))
        if (groups.isNotEmpty()) add(RecipientGroupModel(RecipientType.Groups, groups.map { RecipientModel.Conversation(it) }))
    }
}

/** The chat list's own, already enriched and newest first. */
internal fun List<EnrichedConversationUiModel>.forwardRecipients(contacts: List<ContactUiModel>): List<RecipientGroupModel> {
    val byId = associateBy { it.conversation.id }
    return recipientGroups(map { it.conversation }, contacts, RecipientOrder.Forward) { byId.getValue(it.id) }
}

/** The recipients whose name, identity or chat title holds [query]; groups left empty go. */
fun List<RecipientGroupModel>.matching(query: String, youLabel: String): List<RecipientGroupModel> {
    if (query.isEmpty()) return this
    return mapNotNull { group ->
        val hits = group.recipients.filter { recipient ->
            when (recipient) {
                is RecipientModel.Contact ->
                    recipient.contact.name.contains(query, ignoreCase = true) ||
                        recipient.contact.odinId.domainName.contains(query, ignoreCase = true)
                is RecipientModel.Conversation -> recipient.conversation.getDisplayName(youLabel = youLabel).contains(query, ignoreCase = true)
            }
        }
        if (hits.isEmpty()) null else group.copy(recipients = hits)
    }
}

internal data class ConnectionStatusContext(
    val connectionMap: Map<OdinId, RedactedIdentityConnectionRegistration>,
    val incomingSenders: Set<OdinId>,
    val outgoingRecipients: Set<OdinId>,
    val statusKnown: Boolean,
)

private fun connectionStatusOf(
    connections: ConnectionState,
    incoming: List<IncomingConnectionRequestUiModel>,
    outgoing: List<OutgoingConnectionRequestUiModel>,
    requestsLoaded: Boolean,
) = ConnectionStatusContext(
    connectionMap = connections.map,
    incomingSenders = incoming.mapTo(HashSet()) { it.senderOdinId },
    outgoingRecipients = outgoing.mapTo(HashSet()) { it.recipientOdinId },
    // Known once both sources have produced a snapshot, from the cache or the network.
    statusKnown = connections.isLoaded && requestsLoaded,
)

internal fun connectionStatus(connections: ConnectionService, requests: ConnectionRequestService): Flow<ConnectionStatusContext> = combine(
    connections.connections,
    requests.incomingRequests,
    requests.outgoingRequests,
    requests.isLoaded,
) { state, incoming, outgoing, loaded -> connectionStatusOf(state, incoming, outgoing, loaded) }.distinctUntilChanged()

internal fun ConversationEnricher.enrich(
    convo: ConversationUiModel,
    contactMap: Map<OdinId, ContactUiModel>,
    session: OwnerSession,
    status: ConnectionStatusContext,
): EnrichedConversationUiModel = enrich(
    convo = convo,
    contactMap = contactMap,
    ownerSession = session,
    connectionMap = status.connectionMap,
    incomingRequestSenders = status.incomingSenders,
    outgoingRequestRecipients = status.outgoingRecipients,
    connectionStatusKnown = status.statusKnown,
)

/** The chats and contacts to send to, for a picker outside the chat list, enriched as the chat list enriches them. */
class ChatRecipients(
    private val conversationStream: ConversationStream,
    private val contactService: ContactService,
    private val ownerSessionRepository: OwnerSessionRepository,
    private val credentialsManager: CredentialsManager,
    private val connectionService: ConnectionService,
    private val connectionRequestService: ConnectionRequestService,
) {
    /**
     * Rebuilt as chats, contacts and connection status arrive, without waiting for the chats' sync; null when there
     * is no session to list them for.
     */
    fun groups(order: RecipientOrder): Flow<List<RecipientGroupModel>?> = flow {
        contactService.start()
        conversationStream.start()
        connectionService.start()
        connectionRequestService.start()
        emitAll(
            recipientGroupsOf(
                conversationStream.conversations.map { it.items },
                contactService.contacts,
                connectionStatus(connectionService, connectionRequestService),
                combine(ownerSessionRepository.user, credentialsManager.credentialsFlow, ::synthesizeOwnerSession),
                order,
            ).flowOn(Dispatchers.Default),
        )
    }
}

internal fun recipientGroupsOf(
    conversations: Flow<List<ConversationUiModel>>,
    contacts: Flow<List<ContactUiModel>>,
    status: Flow<ConnectionStatusContext>,
    session: Flow<OwnerSession?>,
    order: RecipientOrder,
    enricher: ConversationEnricher = ConversationEnricher(),
): Flow<List<RecipientGroupModel>?> = combine(conversations, contacts, status, session) { chats, contacts, status, session ->
    if (session == null) return@combine null
    val byId = contacts.associateBy { it.odinId }
    recipientGroups(chats.sendable(), contacts, order) { enricher.enrich(it, byId, session, status) }
}

/** Chats a message can go to, newest first: not one the user has left or been removed from. */
internal fun List<ConversationUiModel>.sendable(): List<ConversationUiModel> =
    filter { it.conversationState == ConversationState.Active || it.conversationState == ConversationState.Archived }
        .sortedByDescending { it.latestMessageTimestamp }

private const val FORWARD_RECENTS = 5
private const val RECENT_CHATS = 8
