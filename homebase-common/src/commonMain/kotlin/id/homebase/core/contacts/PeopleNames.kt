package id.homebase.core.contacts

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.api.common.OdinId
import org.koin.compose.koinInject

/** Saved contacts' names from [ContactService.names]; anyone else is their Homebase ID. */
@Immutable
data class PeopleNames(private val byId: Map<OdinId, String>) {
    operator fun get(odinId: OdinId): String = byId[odinId] ?: odinId.domainName

    fun matches(odinId: OdinId, query: String): Boolean =
        query.isEmpty() || get(odinId).contains(query, ignoreCase = true) || odinId.domainName.contains(query, ignoreCase = true)

    /** By name; the Homebase ID keeps two of the same name in one place. */
    val personOrder: Comparator<OdinId> = compareBy<OdinId> { get(it).lowercase() }.thenBy { it.domainName }

    /** [people] as their names, in name order. */
    fun of(people: List<OdinId>): String = people.sortedWith(personOrder).joinToString(transform = ::get)

    fun sorted(people: List<OdinId>): List<OdinId> = people.sortedWith(personOrder)
}

/** The names a screen shows; [ProvidePeopleNames] collects them once at its root. */
val LocalPeopleNames = compositionLocalOf { PeopleNames(emptyMap()) }

@Composable
fun ProvidePeopleNames(content: @Composable () -> Unit) {
    val byId by koinInject<ContactService>().names.collectAsStateWithLifecycle()
    val names = remember(byId) { PeopleNames(byId) }
    CompositionLocalProvider(LocalPeopleNames provides names, content = content)
}
