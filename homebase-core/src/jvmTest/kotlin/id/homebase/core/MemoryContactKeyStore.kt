package id.homebase.core

import id.homebase.api.client.contacts.ContactKeyStore
import id.homebase.api.sync.database.ContactKey
import kotlin.uuid.Uuid

/** The device's keys of contacts, in memory: what [ContactKeyStore] keeps on the database. */
internal class MemoryContactKeyStore : ContactKeyStore {
    private val keys = mutableMapOf<Pair<Uuid, String>, List<ContactKey>>()
    private val versionTags = mutableMapOf<Pair<Uuid, String>, Uuid?>()

    override suspend fun driveKeys(identityId: Uuid, odinIds: Collection<String>, appSlug: String, driveSlug: String) =
        odinIds.flatMap { keys[identityId to it].orEmpty() }
            .filter { it.kind == "driveWriteOnly" && it.appSlug == appSlug && it.driveSlug == driveSlug }

    override suspend fun held(identityId: Uuid, odinIds: Collection<String>) = odinIds.filter { (identityId to it) in versionTags }.toSet()

    override suspend fun versionTag(identityId: Uuid, odinId: String) = versionTags[identityId to odinId]

    override suspend fun replace(identityId: Uuid, odinId: String, fileVersionTag: Uuid?, fetched: Long, keys: List<ContactKey>) {
        this.keys[identityId to odinId] = keys
        versionTags[identityId to odinId] = fileVersionTag
    }

    override suspend fun delete(identityId: Uuid, odinId: String) {
        keys.remove(identityId to odinId)
        versionTags.remove(identityId to odinId)
    }
}
