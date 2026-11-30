package id.homebase.chat.services.calling

import id.homebase.api.client.contacts.Contact
import id.homebase.api.client.contacts.resolveDisplayName
import kotlinx.coroutines.flow.Flow

/** Names for the CallKit ring that is shown before the app process has loaded contacts; keys are lowercased odinIds. */
fun interface CallerNameStore {
    fun replace(names: Map<String, String>)
}

fun List<Contact>.callerNames(): Map<String, String> = buildMap {
    for (contact in this@callerNames) {
        val odinId = contact.content.odinId?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: continue
        contact.content.name.resolveDisplayName()?.let { put(odinId, it) }
    }
}

suspend fun mirrorCallerNames(contacts: Flow<List<Contact>>, store: CallerNameStore) {
    contacts.collect { store.replace(it.callerNames()) }
}
