package id.homebase.api.share

import platform.Foundation.NSUserDefaults

/**
 * Writes an odinId-to-display-name map into App Group UserDefaults so the Swift PushKit handler
 * can resolve a caller's name before Kotlin is ready.
 */
object CallerNameStore {
    // Read by CallKitManager.swift — keep in sync.
    const val KEY = "caller_display_names"

    fun write(names: Map<String, String>) {
        val json = buildString {
            append('{')
            var first = true
            for ((k, v) in names) {
                if (!first) append(',')
                first = false
                append('"'); appendJsonEscaped(k); append("\":\""); appendJsonEscaped(v); append('"')
            }
            append('}')
        }
        NSUserDefaults(suiteName = APP_GROUP_ID).setObject(json, forKey = KEY)
    }
}

private fun StringBuilder.appendJsonEscaped(s: String) {
    for (c in s) {
        when (c) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> append(c)
        }
    }
}
