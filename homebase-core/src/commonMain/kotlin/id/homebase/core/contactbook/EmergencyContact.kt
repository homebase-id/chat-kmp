@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.core.contactbook

import id.homebase.core.config.CONTACTS_APP_ID
import id.homebase.api.common.OdinId
import id.homebase.api.client.contacts.Contact
import id.homebase.api.client.contacts.ContactRepository
import id.homebase.api.client.contacts.ContactWriteResponse
import id.homebase.api.serialization.OdinSystemSerializer
import kotlinx.serialization.Serializable
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * The owner's flags on a contact, in its inline app-data slot ([ContactAppDataSlots]), not on the shared
 * [id.homebase.api.client.contacts.ContactContent], whose field merge can't clear a boolean. Add new flags here.
 */
@Serializable
data class ChatContactAppData(
    /**
     * Whether *we* can locate this contact in an emergency — i.e. they added us to their emergency
     * circle, granting our identity `ConditionalTemporalRead` on their location drive. Set on receipt
     * of their `EmergencyContactDesignated` status message; this flag is the cheap reactive cache,
     * the authoritative check is a temporal-access preflight against the peer.
     */
    val iCanLocate: Boolean = false,
)

/** Whether we can locate this contact (the cached [ChatContactAppData.iCanLocate] flag). */
fun Contact.iCanLocate(): Boolean = chatAppData()?.iCanLocate == true

/**
 * Filters to contacts carrying the `iCanLocate` flag, then dedups by normalized odinId: the same
 * person can hold two [Contact] rows with different `uniqueId`s (e.g. a manual contact created before
 * an identity link, later joined by a second, identity-keyed row) — [ContactRepository.contacts] only
 * dedups by `uniqueId`, so both rows can independently end up flagged. Assumes `NewestFirst` order
 * (mirroring [ContactRepository.contacts]'s own order), so `distinctBy` keeps the freshest row.
 */
internal fun List<Contact>.filterLocatable(): List<Contact> =
    filter { it.iCanLocate() }.distinctBy { it.content.odinId?.trim()?.lowercase() }

internal fun Contact.odinIdOrNull(): OdinId? = content.odinId?.takeIf { it.isNotBlank() }?.let(::OdinId)

private fun Contact.chatAppData(): ChatContactAppData? =
    ContactAppDataSlots.inline(this)?.let {
        runCatching { OdinSystemSerializer.deserialize<ChatContactAppData>(it) }.getOrNull()
    }

/**
 * Marks that we can locate the contact in our app-data slot — a minimal-delta write that merges onto
 * any existing blob ([ContactRepository.setAppData]). Returns the write response, or null on failure;
 * rethrows the same exceptions as [ContactRepository.setAppData].
 */
suspend fun ContactRepository.setICanLocate(uniqueId: Uuid, versionTag: Uuid): ContactWriteResponse? =
    writeICanLocateFlag(uniqueId, versionTag, canLocate = true)

/** Clears the can-locate flag in our app-data slot. */
suspend fun ContactRepository.clearICanLocate(uniqueId: Uuid, versionTag: Uuid): ContactWriteResponse? =
    writeICanLocateFlag(uniqueId, versionTag, canLocate = false)

private suspend fun ContactRepository.writeICanLocateFlag(
    uniqueId: Uuid,
    versionTag: Uuid,
    canLocate: Boolean,
): ContactWriteResponse? {
    val contact = contacts.value.firstOrNull { it.uniqueId == uniqueId }
    val updated = (contact?.chatAppData() ?: ChatContactAppData()).copy(iCanLocate = canLocate)
    val slots = contact?.let(ContactAppDataSlots::inlineBlobs).orEmpty()
    // Saved even when all default: deleting the slot would bring back an older slot's flags.
    return setAppData(uniqueId, CONTACTS_APP_ID, ContactAppDataSlots.stamped(OdinSystemSerializer.serialize(updated), slots), versionTag)
}
