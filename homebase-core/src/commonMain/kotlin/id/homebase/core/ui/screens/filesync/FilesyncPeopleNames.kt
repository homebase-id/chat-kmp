package id.homebase.core.ui.screens.filesync

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.api.common.OdinId
import id.homebase.chat.services.convo.contact.ContactService
import org.koin.compose.koinInject

@Immutable
internal data class PeopleNames(private val byId: Map<OdinId, String>) {
    operator fun get(odinId: OdinId): String = byId[odinId] ?: odinId.domainName

    operator fun get(audience: FilesyncAudience): String = when (audience) {
        is FilesyncAudience.Person -> get(audience.odinId)
        is FilesyncAudience.Group -> audience.name
    }

    fun matches(odinId: OdinId, query: String): Boolean =
        query.isEmpty() || get(odinId).contains(query, ignoreCase = true) || odinId.domainName.contains(query, ignoreCase = true)
}

/** Collect once per screen and pass it down. */
@Composable
internal fun rememberPeopleNames(): PeopleNames {
    val byId by koinInject<ContactService>().names.collectAsStateWithLifecycle()
    return remember(byId) { PeopleNames(byId) }
}
