package id.homebase.core.ui.screens.filesync

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.api.common.OdinId
import id.homebase.chat.services.convo.contact.ContactService
import org.koin.compose.koinInject

/** People's names from the contacts drive, through [ContactService]; anyone who isn't a contact reads as their Homebase ID. */
@Immutable
internal class PeopleNames(private val byId: Map<OdinId, String>) {
    operator fun get(odinId: OdinId): String = byId[odinId]?.takeIf { it.isNotBlank() } ?: odinId.domainName

    operator fun get(audience: FilesyncAudience): String = when (audience) {
        is FilesyncAudience.Person -> get(audience.odinId)
        is FilesyncAudience.Group -> audience.name
    }

    fun matches(odinId: OdinId, query: String): Boolean =
        query.isEmpty() || get(odinId).contains(query, ignoreCase = true) || odinId.domainName.contains(query, ignoreCase = true)
}

@Composable
internal fun rememberPeopleNames(): PeopleNames {
    val contacts by koinInject<ContactService>().contacts.collectAsStateWithLifecycle()
    return remember(contacts) { PeopleNames(contacts.associate { it.odinId to it.name }) }
}
