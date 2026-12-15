package id.homebase.core.contactbook

import id.homebase.api.client.contacts.Contact
import id.homebase.api.client.contacts.toCanonicalAppId
import id.homebase.core.config.AppConfig
import id.homebase.core.config.CONTACTS_APP_ID
import kotlin.time.Clock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * What the owner saves about a contact sits in an app-data slot the server keys by the app whose token writes it:
 * Contacts' own, or Chat's for what was saved before Contacts had its own sign-in (and what a device without it still
 * saves). Every save is stamped, and a read takes the newest slot, so neither copy hides a later save.
 */
object ContactAppDataSlots {
    /** On a tie, Contacts' slot wins. */
    val reading: List<String> = listOf(CONTACTS_APP_ID, AppConfig.APP_ID).map { it.toCanonicalAppId() }

    fun inline(contact: Contact): String? = newest(reading.map { contact.content.appData?.get(it) })

    /** A blob saved before slots carried their time is older than any that does. */
    fun newest(blobs: List<String?>): String? {
        val saved = blobs.filterNotNull()
        return if (saved.size < 2) saved.firstOrNull() else saved.maxByOrNull(::savedAt)
    }

    fun stamped(blob: String, now: Long = Clock.System.now().toEpochMilliseconds()): String =
        JsonObject(Json.parseToJsonElement(blob).jsonObject + (SAVED_AT to JsonPrimitive(now))).toString()

    private fun savedAt(blob: String): Long =
        runCatching { Json.parseToJsonElement(blob).jsonObject[SAVED_AT]?.jsonPrimitive?.longOrNull }.getOrNull() ?: Long.MIN_VALUE

    private const val SAVED_AT = "savedAt"
}
