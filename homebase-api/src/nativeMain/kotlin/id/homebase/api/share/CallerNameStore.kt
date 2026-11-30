package id.homebase.api.share

import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import platform.Foundation.NSUserDefaults

/**
 * Writes an odinId-to-display-name map into App Group UserDefaults so the Swift PushKit handler
 * can resolve a caller's name before Kotlin is ready.
 */
object CallerNameStore {
    // Read by CallKitManager.swift — keep in sync.
    const val KEY = "caller_display_names"

    private val serializer = MapSerializer(String.serializer(), String.serializer())

    fun write(names: Map<String, String>) {
        NSUserDefaults(suiteName = APP_GROUP_ID).setObject(Json.encodeToString(serializer, names), forKey = KEY)
    }
}
