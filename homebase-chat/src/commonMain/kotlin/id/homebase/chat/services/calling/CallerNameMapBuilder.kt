package id.homebase.chat.services.calling

import id.homebase.api.client.contacts.Contact
import id.homebase.api.client.contacts.resolveDisplayName

/** Builds an odinId-to-display-name map for contacts that have both. */
fun buildCallerNameMap(contacts: List<Contact>): Map<String, String> =
    contacts.mapNotNull { c ->
        val odinId = c.content.odinId ?: return@mapNotNull null
        val name = c.content.name.resolveDisplayName() ?: return@mapNotNull null
        if (name == odinId) return@mapNotNull null
        odinId to name
    }.toMap()
