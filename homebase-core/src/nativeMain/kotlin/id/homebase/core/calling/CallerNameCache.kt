package id.homebase.core.calling

import co.touchlab.kermit.Logger
import id.homebase.api.client.contacts.ContactRepository
import id.homebase.api.client.contacts.resolveDisplayName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import platform.Foundation.NSBundle
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.dataUsingEncoding
import platform.Foundation.writeToFile

private const val TAG = "CallerNameCache"
private const val CALLER_NAMES_FILE = "caller_names.json"

/**
 * Writes an odinId-to-displayName map to the App Group container so that
 * CallKitManager.swift can resolve the caller's name on an incoming VoIP
 * push without waiting for a cold-start contact lookup.
 */
class CallerNameCache(
    private val contactRepository: ContactRepository,
    private val scope: CoroutineScope,
) {
    private val json = Json { ignoreUnknownKeys = true }

    private val appGroupId: String = NSBundle.mainBundle.infoDictionary
        ?.get("AppGroupIdentifier") as? String ?: "group.id.homebase.feed"

    fun start() {
        scope.launch {
            contactRepository.contacts.collectLatest { contacts ->
                if (contacts.isEmpty()) return@collectLatest
                val map = mutableMapOf<String, String>()
                for (contact in contacts) {
                    val odinId = contact.content.odinId?.takeIf { it.isNotBlank() } ?: continue
                    val name = contact.content.name.resolveDisplayName() ?: continue
                    if (name == odinId) continue
                    map[odinId.lowercase()] = name
                }
                write(map)
            }
        }
    }

    private fun write(map: Map<String, String>) {
        try {
            val dir = NSFileManager.defaultManager
                .containerURLForSecurityApplicationGroupIdentifier(appGroupId)
                ?.path ?: return
            val encoded = json.encodeToString(map)
            val nsString = NSString.create(string = encoded)
            nsString.dataUsingEncoding(NSUTF8StringEncoding)
                ?.writeToFile("$dir/$CALLER_NAMES_FILE", atomically = true)
        } catch (e: Exception) {
            Logger.w(e, TAG) { "failed to write caller name cache" }
        }
    }
}
