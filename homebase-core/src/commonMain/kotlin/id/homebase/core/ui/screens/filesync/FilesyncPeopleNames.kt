package id.homebase.core.ui.screens.filesync

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.CompositionLocalProvider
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


    /** By name; the Homebase ID keeps two of the same name in one place. */
    val personOrder: Comparator<OdinId> = compareBy<OdinId> { get(it).lowercase() }.thenBy { it.domainName }

    /** [people] as their names, in name order. */
    fun of(people: List<OdinId>): String = people.sortedWith(personOrder).joinToString(transform = ::get)

    /** Groups first, then people, each by name. */
    val audienceOrder: Comparator<FilesyncAudience> = compareBy<FilesyncAudience> { it is FilesyncAudience.Person }
        .thenBy { get(it).lowercase() }
        .thenBy { (it as? FilesyncAudience.Person)?.odinId?.domainName }

    /** [sharers] by name. */
    fun sorted(sharers: List<OdinId>): List<OdinId> = sharers.sortedWith(personOrder)
}

/** The names a Drive screen shows; [ProvidePeopleNames] collects them once at its root. */
internal val LocalPeopleNames = compositionLocalOf { PeopleNames(emptyMap()) }

@Composable
internal fun ProvidePeopleNames(content: @Composable () -> Unit) {
    val byId by koinInject<ContactService>().names.collectAsStateWithLifecycle()
    val names = remember(byId) { PeopleNames(byId) }
    CompositionLocalProvider(LocalPeopleNames provides names, content = content)
}
