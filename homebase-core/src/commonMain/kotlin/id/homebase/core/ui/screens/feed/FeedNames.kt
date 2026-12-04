package id.homebase.core.ui.screens.feed

import id.homebase.api.client.auth.OwnerSessionRepository
import id.homebase.api.client.auth.ownName
import id.homebase.api.common.OdinId
import id.homebase.core.contacts.ContactService
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

// You aren't in your own contacts: without your own name, your posts would show your Homebase ID.
internal fun namesWithYou(contacts: ContactService, ownerSession: OwnerSessionRepository): Flow<Map<OdinId, String>> =
    combine(contacts.names, ownerSession.user) { names, you -> you?.ownName?.let { names + (you.odinId to it) } ?: names }
